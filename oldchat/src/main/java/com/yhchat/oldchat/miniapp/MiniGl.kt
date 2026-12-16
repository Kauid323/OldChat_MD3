package com.yhchat.oldchat.miniapp

import android.content.Context
import android.graphics.BitmapFactory
import android.opengl.GLES20 as GL
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import android.view.MotionEvent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicBoolean
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import org.luaj.vm2.*

/**
 * ES 2.0 command bridge. Construct on the Lua worker. dispatch must serialize onto that same
 * worker and apply its normal deadline. onEvent/onError run only inside dispatch, never on GL/UI.
 * Logical resource handles return immediately; driver errors are delivered through onError.
 */
internal class MiniGlSession(
    private val dispatch: (() -> Unit) -> Unit,
    private val onEvent: (String, Varargs) -> Unit,
    private val resolveBytes: (String) -> ByteArray,
    private val onError: (String) -> Unit
) : AutoCloseable {
    private data class Resource(val kind: String, var data: ByteArray? = null, var bytes: Int = 0)
    private data class Attribute(val buffer: Int, val size: Int, val stride: Int, val offset: Int)
    private data class Command(val bytes: Int, val action: () -> Unit, val discard: () -> Unit)
    private val resources = HashMap<Int, Resource>() // worker only
    private val attributes = HashMap<Pair<Int, String>, Attribute>() // worker only
    private var program = 0
    private var nextHandle = 1
    private var resourceBytes = 0
    private val gpu = HashMap<Int, Int>() // GL thread only
    private val lock = Any()
    private val commands = ArrayDeque<Command>()
    private var pendingBytes = 0
    private val closed = AtomicBoolean(false)
    private val failed = AtomicBoolean(false)
    private val drawing = AtomicBoolean(false)
    @Volatile private var width = 0
    @Volatile private var height = 0
    @Volatile private var surfaceReady = false
    @Volatile private var epoch = 0
    @Volatile var fps: Int = 60
        set(value) { field = value.coerceIn(0, 60) }
    private var lastTick = 0L // GL thread only
    @Volatile private var view: GLSurfaceView? = null
    private var ticker: Runnable? = null // UI thread only
    @Volatile private var paused = false

    private fun enqueue(bytes: Int = 0, discard: () -> Unit = {}, action: () -> Unit) {
        if (closed.get() || failed.get()) { discard(); throw LuaError("gl_canvas 已关闭或发生渲染错误") }
        synchronized(lock) {
            if (commands.size >= 4096 || bytes < 0 || bytes > 32 * 1024 * 1024 - pendingBytes) {
                discard(); throw LuaError("gl_canvas 待渲染命令或内存超过上限")
            }
            commands.addLast(Command(bytes, action, discard)); pendingBytes += bytes
        }
        view?.requestRender()
    }
    private fun clearCommands() = synchronized(lock) {
        while (commands.isNotEmpty()) commands.removeFirst().discard()
        pendingBytes = 0
    }
    private fun error(message: String) {
        if (failed.compareAndSet(false, true)) {
            clearCommands()
            dispatch { if (!closed.get()) onError(message.take(4096)) }
        }
    }
    private fun res(id: Int, kind: String): Resource = resources[id]?.takeIf { it.kind == kind }
        ?: throw LuaError("无效的 GL $kind 句柄: $id")
    private fun newResource(kind: String, bytes: Int = 0, data: ByteArray? = null): Int {
        if (resources.size >= 256 || bytes > 64 * 1024 * 1024 - resourceBytes) throw LuaError("GL 资源超过上限")
        val id = nextHandle++
        resources[id] = Resource(kind, data, bytes); resourceBytes += bytes
        return id
    }
    private fun gpuId(id: Int): Int = gpu[id] ?: throw IllegalStateException("GL 资源尚未创建: $id")
    private fun float(value: LuaValue, default: Double? = null): Float {
        val n = if (default == null) value.checkdouble() else value.optdouble(default)
        if (!n.isFinite() || kotlin.math.abs(n) > Float.MAX_VALUE) throw LuaError("GL 参数需要有限数字")
        return n.toFloat()
    }
    private fun mode(value: LuaValue): Int = when (value.optjstring("triangles")) {
        "triangles" -> GL.GL_TRIANGLES
        "triangle_strip" -> GL.GL_TRIANGLE_STRIP
        "triangle_fan" -> GL.GL_TRIANGLE_FAN
        "lines" -> GL.GL_LINES
        "line_strip" -> GL.GL_LINE_STRIP
        "line_loop" -> GL.GL_LINE_LOOP
        "points" -> GL.GL_POINTS
        else -> throw LuaError("不支持的 GL 绘制模式")
    }
    private fun bufferBytes(value: LuaValue, index: Boolean): ByteArray {
        if (value is MiniBuffer) {
            if (index && value.byteLength % 2 != 0) throw LuaError("GL 索引缓冲长度必须为偶数")
            return value.bytes()
        }
        val t = value.checktable()
        val stride = if (index) 2 else 4
        if (t.length() > MiniBuffer.MAX_BYTES / stride) throw LuaError("GL 缓冲超过 16 MiB")
        val bytes = ByteArray(t.length() * stride)
        val nio = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val base = if (index && (1..t.length()).none { t.rawget(it).checkint() == 0 }) 1 else 0
        for (i in 0 until t.length()) {
            if (index) {
                val v = t.rawget(i + 1).checkint() - base
                if (v !in 0..65535) throw LuaError("GL u16 索引越界")
                nio.putShort(i * 2, v.toShort())
            } else nio.putFloat(i * 4, float(t.rawget(i + 1)))
        }
        return bytes
    }
    private fun direct(bytes: ByteArray): ByteBuffer = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.LITTLE_ENDIAN).apply { put(bytes); position(0) }
    private fun validateVertices(first: Int, count: Int) {
        if (first < 0 || count < 0 || count > 1048576) throw LuaError("GL 顶点范围越界")
        if (program == 0) throw LuaError("draw 前需要 gl:use(program)")
        val bindings = attributes.filterKeys { it.first == program }.values
        if (bindings.isEmpty() && count > 0) throw LuaError("draw 前需要 gl:attrib")
        for (a in bindings) {
            val r = resources[a.buffer] ?: throw LuaError("GL 顶点缓冲已删除")
            val step = if (a.stride == 0) a.size * 4 else a.stride
            val end = if (count == 0) 0L else a.offset.toLong() + (first.toLong() + count - 1) * step + a.size * 4L
            if (end > r.bytes) throw LuaError("GL 顶点读取超出缓冲")
        }
    }
    private fun snapshotAttributes(): List<Pair<String, Attribute>> = attributes.entries
        .filter { it.key.first == program }.map { it.key.second to it.value }
    private fun bindAttributes(id: Int, bindings: List<Pair<String, Attribute>>) {
        val p=gpuId(id)
        GL.glUseProgram(p)
        val maximum=IntArray(1)
        GL.glGetIntegerv(GL.GL_MAX_VERTEX_ATTRIBS,maximum,0)
        for (i in 0 until maximum[0]) GL.glDisableVertexAttribArray(i)
        for ((name,a) in bindings) {
            val location=GL.glGetAttribLocation(p,name)
            if (location>=0) {
                GL.glBindBuffer(GL.GL_ARRAY_BUFFER,gpuId(a.buffer))
                GL.glEnableVertexAttribArray(location)
                GL.glVertexAttribPointer(location,a.size,GL.GL_FLOAT,false,a.stride,a.offset)
            }
        }
    }

    val api: LuaTable = LuaTable().apply {
        fun method(name: String, body: (Varargs) -> Varargs) {
            set(name, miniComputeFn { a -> body(if (a.arg1() === this) a.subargs(2) else a) })
        }
        method("clear_color") { a ->
            val r=float(a.arg(1),0.0); val g=float(a.arg(2),0.0); val b=float(a.arg(3),0.0); val alpha=float(a.arg(4),1.0)
            enqueue { GL.glClearColor(r,g,b,alpha) }; LuaValue.NONE
        }
        method("clear") { a ->
            val mask=(if (a.optboolean(1,true)) GL.GL_COLOR_BUFFER_BIT else 0) or (if (a.optboolean(2,true)) GL.GL_DEPTH_BUFFER_BIT else 0)
            enqueue { GL.glClear(mask) }; LuaValue.NONE
        }
        method("viewport") { a ->
            val x=a.optint(1,0); val y=a.optint(2,0); val w=a.optint(3,width); val h=a.optint(4,height)
            if (w < 0 || h < 0 || w > 32768 || h > 32768) throw LuaError("GL viewport 大小越界")
            enqueue { GL.glViewport(x,y,w,h) }; LuaValue.NONE
        }
        method("depth_test") { a -> val enable=a.optboolean(1,true); enqueue { if (enable) GL.glEnable(GL.GL_DEPTH_TEST) else GL.glDisable(GL.GL_DEPTH_TEST) }; LuaValue.NONE }
        method("blend") { a ->
            val enable=a.optboolean(1,true)
            enqueue { if (enable) { GL.glEnable(GL.GL_BLEND); GL.glBlendFunc(GL.GL_SRC_ALPHA,GL.GL_ONE_MINUS_SRC_ALPHA) } else GL.glDisable(GL.GL_BLEND) }; LuaValue.NONE
        }
        method("cull_face") { a ->
            val value=a.arg1()
            val face=if (value.isboolean()) { if (value.toboolean()) GL.GL_BACK else 0 } else when (value.optjstring("back")) {
                "back" -> GL.GL_BACK; "front" -> GL.GL_FRONT; "front_and_back", "both" -> GL.GL_FRONT_AND_BACK
                else -> throw LuaError("无效的 cull_face")
            }
            enqueue { if (face==0) GL.glDisable(GL.GL_CULL_FACE) else { GL.glEnable(GL.GL_CULL_FACE); GL.glCullFace(face) } }; LuaValue.NONE
        }
        method("shader") { a ->
            val vertex=a.checkjstring(1); val fragment=a.checkjstring(2)
            if (vertex.length>131072 || fragment.length>131072) throw LuaError("GLSL 源码过大")
            val id=newResource("program")
            enqueue(vertex.length+fragment.length) { gpu[id]=link(vertex,fragment) }
            LuaValue.valueOf(id)
        }
        method("use") { a ->
            val id=a.optint(1,0); if (id!=0) res(id,"program"); program=id
            enqueue { GL.glUseProgram(if (id==0) 0 else gpuId(id)) }; LuaValue.NONE
        }
        method("buffer") { a ->
            val kind=a.optjstring(2,"array")
            if (kind !in listOf("array","vertex","index","element","elements")) throw LuaError("无效的 GL buffer 类型")
            val index=kind in listOf("index","element","elements")
            val bytes=bufferBytes(a.arg1(),index); val id=newResource(if (index) "index" else "array",bytes.size,if (index) bytes else null)
            enqueue(bytes.size) {
                val names=IntArray(1); GL.glGenBuffers(1,names,0); gpu[id]=names[0]
                val target=if (index) GL.GL_ELEMENT_ARRAY_BUFFER else GL.GL_ARRAY_BUFFER
                GL.glBindBuffer(target,names[0]); GL.glBufferData(target,bytes.size,direct(bytes),GL.GL_DYNAMIC_DRAW)
            }; LuaValue.valueOf(id)
        }
        method("update_buffer") { a ->
            val id=a.checkint(1); val r=resources[id]?.takeIf { it.kind=="index" || it.kind=="array" } ?: throw LuaError("无效 GL buffer")
            val bytes=bufferBytes(a.arg(2),r.kind=="index")
            if (bytes.size-r.bytes>64*1024*1024-resourceBytes) throw LuaError("GL 资源超过上限")
            resourceBytes+=bytes.size-r.bytes; r.bytes=bytes.size; r.data=if (r.kind=="index") bytes else null
            val target=if (r.kind=="index") GL.GL_ELEMENT_ARRAY_BUFFER else GL.GL_ARRAY_BUFFER
            enqueue(bytes.size) { GL.glBindBuffer(target,gpuId(id)); GL.glBufferData(target,bytes.size,direct(bytes),GL.GL_DYNAMIC_DRAW) }; LuaValue.NONE
        }
        method("delete_buffer") { a ->
            val id=a.checkint(1); val r=resources[id]?.takeIf { it.kind=="index" || it.kind=="array" } ?: throw LuaError("无效 GL buffer")
            resources.remove(id); resourceBytes-=r.bytes
            enqueue { gpu.remove(id)?.let { GL.glDeleteBuffers(1,intArrayOf(it),0) } }; LuaValue.NONE
        }
        method("texture") { a ->
            val bytes=resolveBytes(a.checkjstring(1))
            if (bytes.size>MiniBuffer.MAX_BYTES) throw LuaError("GL 纹理文件过大")
            val bounds=BitmapFactory.Options().apply { inJustDecodeBounds=true }
            BitmapFactory.decodeByteArray(bytes,0,bytes.size,bounds)
            if (bounds.outWidth<=0 || bounds.outHeight<=0 || bounds.outWidth>4096 || bounds.outHeight>4096 || bounds.outWidth.toLong()*bounds.outHeight>4194304)
                throw LuaError("GL 纹理尺寸非法或超过 16 MiB")
            val bitmap=BitmapFactory.decodeByteArray(bytes,0,bytes.size) ?: throw LuaError("GL 纹理解码失败")
            val id=try { newResource("texture",bitmap.allocationByteCount) } catch (e: Throwable) { bitmap.recycle(); throw e }
            enqueue(bitmap.allocationByteCount,{ bitmap.recycle() }) {
                try {
                    val names=IntArray(1); GL.glGenTextures(1,names,0); gpu[id]=names[0]; GL.glBindTexture(GL.GL_TEXTURE_2D,names[0])
                    GL.glTexParameteri(GL.GL_TEXTURE_2D,GL.GL_TEXTURE_MIN_FILTER,GL.GL_LINEAR)
                    GL.glTexParameteri(GL.GL_TEXTURE_2D,GL.GL_TEXTURE_MAG_FILTER,GL.GL_LINEAR)
                    GL.glTexParameteri(GL.GL_TEXTURE_2D,GL.GL_TEXTURE_WRAP_S,GL.GL_CLAMP_TO_EDGE)
                    GL.glTexParameteri(GL.GL_TEXTURE_2D,GL.GL_TEXTURE_WRAP_T,GL.GL_CLAMP_TO_EDGE)
                    GLUtils.texImage2D(GL.GL_TEXTURE_2D,0,bitmap,0)
                } finally { bitmap.recycle() }
            }; LuaValue.valueOf(id)
        }
        method("bind_texture") { a ->
            val id=a.optint(1,0); val unit=a.optint(2,0)
            if (unit !in 0..7) throw LuaError("GL texture unit 范围为 0..7")
            if (id!=0) res(id,"texture")
            enqueue { GL.glActiveTexture(GL.GL_TEXTURE0+unit); GL.glBindTexture(GL.GL_TEXTURE_2D,if (id==0) 0 else gpuId(id)) }; LuaValue.NONE
        }
        method("attrib") { a ->
            val id=miniComputeInt(a.arg(1)); res(id,"program"); val name=a.checkjstring(2); val buffer=miniComputeInt(a.arg(3)); val r=res(buffer,"array")
            val size=miniComputeInt(a.arg(4)); val stride=miniComputeInt(a.arg(5),0); val offset=miniComputeInt(a.arg(6),0)
            if (name.length>256 || size !in 1..4 || stride<0 || stride>255 || stride%4!=0 || offset<0 || offset%4!=0 || offset.toLong()+size*4>r.bytes)
                throw LuaError("GL attrib 参数越界")
            attributes[id to name]=Attribute(buffer,size,stride,offset)
            enqueue {
                val location=GL.glGetAttribLocation(gpuId(id),name)
                if (location>=0) { GL.glBindBuffer(GL.GL_ARRAY_BUFFER,gpuId(buffer)); GL.glEnableVertexAttribArray(location); GL.glVertexAttribPointer(location,size,GL.GL_FLOAT,false,stride,offset) }
            }; LuaValue.NONE
        }
        method("uniform") { a ->
            val id=a.checkint(1); res(id,"program"); val name=a.checkjstring(2)
            if (name.length>256 || a.narg()<3) throw LuaError("无效 GL uniform")
            val value=a.arg(3)
            val matrixLike=value is MiniMat4 || value is MiniBuffer && value.byteLength==64 || value is LuaTable && value.length()==16
            if (a.narg()==3 && matrixLike) {
                val m=MiniMath3d.matrix(value).copyOf()
                if (m.any { !it.isFinite() }) throw LuaError("GL 矩阵需要有限数字")
                enqueue(64) { val p=gpuId(id); GL.glUseProgram(p); val loc=GL.glGetUniformLocation(p,name); if (loc>=0) GL.glUniformMatrix4fv(loc,1,false,m,0) }
            } else {
                val count=a.narg()-2
                if (count !in 1..4) throw LuaError("GL uniform 需要 1..4 个数或 mat4")
                val values=FloatArray(count) { float(a.arg(it+3)) }
                enqueue(count*4) {
                    val p=gpuId(id); GL.glUseProgram(p); val loc=GL.glGetUniformLocation(p,name)
                    if (loc>=0) {
                        // Samplers and integer uniforms require glUniform1i, including Lua numeric units.
                        val type=uniformType(p,name)
                        if (count==1 && type in intArrayOf(GL.GL_SAMPLER_2D,GL.GL_SAMPLER_CUBE,GL.GL_INT,GL.GL_BOOL)) GL.glUniform1i(loc,values[0].toInt())
                        else if (count==2 && type in intArrayOf(GL.GL_INT_VEC2,GL.GL_BOOL_VEC2)) GL.glUniform2iv(loc,1,IntArray(count) { values[it].toInt() },0)
                        else if (count==3 && type in intArrayOf(GL.GL_INT_VEC3,GL.GL_BOOL_VEC3)) GL.glUniform3iv(loc,1,IntArray(count) { values[it].toInt() },0)
                        else if (count==4 && type in intArrayOf(GL.GL_INT_VEC4,GL.GL_BOOL_VEC4)) GL.glUniform4iv(loc,1,IntArray(count) { values[it].toInt() },0)
                        else when (count) { 1 -> GL.glUniform1f(loc,values[0]); 2 -> GL.glUniform2fv(loc,1,values,0); 3 -> GL.glUniform3fv(loc,1,values,0); 4 -> GL.glUniform4fv(loc,1,values,0) }
                    }
                }
            }
            // Uniform updates must not change the currently selected draw program.
            val selected=program
            enqueue { GL.glUseProgram(if (selected==0) 0 else gpuId(selected)) }
            LuaValue.NONE
        }
        method("draw_arrays") { a ->
            val mode=mode(a.arg1()); val first=miniComputeInt(a.arg(2),0); val count=miniComputeInt(a.arg(3))
            validateVertices(first,count)
            val selected=program; val bindings=snapshotAttributes()
            enqueue { bindAttributes(selected,bindings); GL.glDrawArrays(mode,first,count) }; LuaValue.NONE
        }
        method("draw_elements") { a ->
            val mode=mode(a.arg1()); val id=miniComputeInt(a.arg(2)); val r=res(id,"index"); val count=miniComputeInt(a.arg(3)); val offset=miniComputeInt(a.arg(4),0)
            if (count<0 || count>1048576 || offset<0 || offset%2!=0 || offset.toLong()+count*2L>r.bytes) throw LuaError("GL 索引读取超出缓冲")
            val bytes=r.data ?: throw LuaError("GL 索引缓冲不可用")
            var max=-1
            for (i in 0 until count) { val j=offset+i*2; max=maxOf(max,(bytes[j].toInt() and 255) or ((bytes[j+1].toInt() and 255) shl 8)) }
            validateVertices(0,max+1)
            val selected=program; val bindings=snapshotAttributes()
            enqueue { bindAttributes(selected,bindings); GL.glBindBuffer(GL.GL_ELEMENT_ARRAY_BUFFER,gpuId(id)); GL.glDrawElements(mode,count,GL.GL_UNSIGNED_SHORT,offset) }; LuaValue.NONE
        }
    }

    private fun compile(type: Int, source: String): Int {
        val id=GL.glCreateShader(type)
        if (id==0) throw IllegalStateException("GL shader 创建失败")
        GL.glShaderSource(id,source); GL.glCompileShader(id)
        val ok=IntArray(1); GL.glGetShaderiv(id,GL.GL_COMPILE_STATUS,ok,0)
        if (ok[0]==0) { val log=GL.glGetShaderInfoLog(id); GL.glDeleteShader(id); throw IllegalStateException("GLSL 编译失败: $log") }
        return id
    }
    private fun link(vertex: String, fragment: String): Int {
        val v=compile(GL.GL_VERTEX_SHADER,vertex)
        var f=0; var p=0
        try {
            f=compile(GL.GL_FRAGMENT_SHADER,fragment); p=GL.glCreateProgram()
            GL.glAttachShader(p,v); GL.glAttachShader(p,f); GL.glLinkProgram(p)
            val ok=IntArray(1); GL.glGetProgramiv(p,GL.GL_LINK_STATUS,ok,0)
            if (ok[0]==0) throw IllegalStateException("GL shader 链接失败: ${GL.glGetProgramInfoLog(p)}")
            return p
        } catch (e: Throwable) { if (p!=0) GL.glDeleteProgram(p); throw e }
        finally { GL.glDeleteShader(v); if (f!=0) GL.glDeleteShader(f) }
    }
    private fun uniformType(program: Int, name: String): Int {
        val count=IntArray(1); GL.glGetProgramiv(program,GL.GL_ACTIVE_UNIFORMS,count,0)
        val size=IntArray(1); val type=IntArray(1)
        for (i in 0 until count[0]) {
            val active=GL.glGetActiveUniform(program,i,size,0,type,0)
            if (active==name || active.removeSuffix("[0]")==name) return type[0]
        }
        return GL.GL_FLOAT
    }
    private fun emit(name: String, delta: Double = 0.0) {
        if (closed.get() || failed.get()) return
        val args=if (name=="on_draw") arrayOf<LuaValue>(api,LuaValue.valueOf(width),LuaValue.valueOf(height),LuaValue.valueOf(delta))
            else arrayOf<LuaValue>(api,LuaValue.valueOf(width),LuaValue.valueOf(height))
        onEvent(name,LuaValue.varargsOf(args))
    }
    fun createView(context: Context): GLSurfaceView {
        check(view==null) { "gl_canvas session 不能同时挂载多个 View" }
        return object : GLSurfaceView(context) {
            override fun onTouchEvent(event: MotionEvent): Boolean {
                val action=when (event.actionMasked) { MotionEvent.ACTION_DOWN -> "down"; MotionEvent.ACTION_MOVE -> "move"; MotionEvent.ACTION_UP -> "up"; MotionEvent.ACTION_CANCEL -> "cancel"; else -> return true }
                val density=context.resources.displayMetrics.density
                val x=event.x/density; val y=event.y/density
                val w=this.width/density; val h=this.height/density; val time=event.eventTime
                dispatch {
                    if (!closed.get()) onEvent("on_touch",LuaTable().apply { set("action",action); set("x",LuaValue.valueOf(x.toDouble())); set("y",LuaValue.valueOf(y.toDouble())); set("width",LuaValue.valueOf(w.toDouble())); set("height",LuaValue.valueOf(h.toDouble())); set("time",LuaValue.valueOf(time.toDouble())) })
                }
                return true
            }
        }.apply {
            setEGLContextClientVersion(2)
            setEGLConfigChooser(8,8,8,8,16,0)
            preserveEGLContextOnPause=true
            setRenderer(object : GLSurfaceView.Renderer {
                override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
                    epoch++; surfaceReady=false; gpu.clear(); clearCommands(); lastTick=0L; failed.set(false)
                    val generation=epoch
                    dispatch { if (!closed.get() && generation==epoch) {
                        clearCommands(); this@MiniGlSession.resources.clear(); attributes.clear(); resourceBytes=0; program=0
                    } }
                }
                override fun onSurfaceChanged(gl: GL10?, w: Int, h: Int) {
                    this@MiniGlSession.width=w; this@MiniGlSession.height=h; GL.glViewport(0,0,w,h)
                    val init=!surfaceReady; surfaceReady=true
                    val generation=epoch
                    dispatch { if (generation==epoch) { if (init) emit("on_init"); emit("on_resize") } }
                }
                override fun onDrawFrame(gl: GL10?) {
                    if (closed.get() || failed.get() || !surfaceReady) return
                    try {
                        var executed=0
                        while (executed++<4096) {
                            val cmd=synchronized(lock) { if (commands.isEmpty()) null else commands.removeFirst().also { pendingBytes-=it.bytes } } ?: break
                            cmd.action()
                            val err=GL.glGetError()
                            if (err!=GL.GL_NO_ERROR) throw IllegalStateException("OpenGL ES 错误: 0x${Integer.toHexString(err)}")
                        }
                        val now=System.nanoTime(); val rate=fps
                        if (rate>0 && (lastTick==0L || now-lastTick>=1_000_000_000L/rate) && drawing.compareAndSet(false,true)) {
                            val delta=if (lastTick==0L) 0.0 else ((now-lastTick)/1e9).coerceAtMost(1.0)
                            lastTick=now; val generation=epoch
                            dispatch { try { if (generation==epoch) emit("on_draw",delta) } finally { drawing.set(false) } }
                        }
                    } catch (e: Throwable) { error(e.message ?: "GL 渲染失败") }
                }
            })
            renderMode=GLSurfaceView.RENDERMODE_WHEN_DIRTY
            this@MiniGlSession.view=this
            val surface=this
            val tick=object : Runnable {
                private var lastRequest=0L
                override fun run() {
                    if (view !== surface || closed.get()) return
                    val rate=fps
                    val now=System.nanoTime()
                    if (!paused && !failed.get() && surfaceReady && rate>0 &&
                        (lastRequest==0L || now-lastRequest>=1_000_000_000L/rate)) {
                        lastRequest=now; surface.requestRender()
                    }
                    surface.postOnAnimation(this)
                }
            }
            ticker=tick
            postOnAnimation(tick)
        }
    }
    fun pause() { paused=true; view?.onPause() }
    fun resume() { if (!closed.get()) { paused=false; view?.onResume(); view?.requestRender() } }
    /** Navigation disposal is reversible; package/runtime disposal is permanent. */
    fun detach() {
        epoch++; surfaceReady=false; drawing.set(false)
        val previous=view
        view=null
        ticker?.let { previous?.removeCallbacks(it) }; ticker=null
        previous?.onPause()
        clearCommands()
    }
    override fun close() {
        if (closed.compareAndSet(false,true)) {
            // Runtime calls this on its owner/UI lifecycle; detach releases its surface.
            detach()
        }
    }
}

@Composable
internal fun MiniGlCanvas(session: MiniGlSession, modifier: Modifier = Modifier) {
    val owner=LocalLifecycleOwner.current
    DisposableEffect(session,owner) {
        val observer=LifecycleEventObserver { _, event ->
            when (event) { Lifecycle.Event.ON_RESUME -> session.resume(); Lifecycle.Event.ON_PAUSE -> session.pause(); else -> Unit }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer); session.detach() }
    }
    key(session) {
        AndroidView(factory = { session.createView(it) }, modifier = modifier)
    }
}
