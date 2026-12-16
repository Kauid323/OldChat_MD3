package com.yhchat.oldchat.miniapp

import android.graphics.Color
import org.luaj.vm2.*
import kotlin.math.*

/** Column-major OpenGL matrices. Mutating transforms post-multiply, matching the original API. */
internal class MiniMat4(val values: FloatArray = MiniMath3d.identity()) : LuaUserdata(Any(), MiniMath3d.meta) {
    override fun tojstring(): String = "gfx3d.mat4"
}

internal object MiniMath3d {
    private const val MAX_VERTICES = 262144
    private const val MAX_TRIANGLES = 131072
    fun identity(): FloatArray = FloatArray(16) { if (it % 5 == 0) 1f else 0f }
    fun matrix(v: LuaValue): FloatArray = when (v) {
        is MiniMat4 -> v.values
        is MiniBuffer -> {
            if (v.byteLength < 64) throw LuaError("mat4 缓冲至少需要 64 字节")
            FloatArray(16) { v.f32(it) }
        }
        is LuaTable -> {
            if (v.length() < 16) throw LuaError("mat4 表至少需要 16 个数字")
            FloatArray(16) { v.rawget(it + 1).checkdouble().toFloat() }
        }
        else -> throw LuaError("需要 gfx3d.mat4、buf 或矩阵表")
    }
    private fun mat(v: LuaValue): MiniMat4 = v as? MiniMat4 ?: throw LuaError("需要 gfx3d.mat4 对象")
    private fun mul(a: FloatArray, b: FloatArray): FloatArray = FloatArray(16) { i ->
        val r = i % 4; val c = i / 4
        a[r] * b[c * 4] + a[4 + r] * b[c * 4 + 1] + a[8 + r] * b[c * 4 + 2] + a[12 + r] * b[c * 4 + 3]
    }
    private fun inverse(a: FloatArray): FloatArray? {
        // Pivoted Gauss-Jordan in double precision; input is never changed on failure.
        val rows = Array(4) { r -> DoubleArray(8) { c -> if (c < 4) a[c * 4 + r].toDouble() else if (c - 4 == r) 1.0 else 0.0 } }
        for (c in 0..3) {
            val p = (c..3).maxByOrNull { abs(rows[it][c]) } ?: return null
            if (!rows[p][c].isFinite() || abs(rows[p][c]) < 1e-12) return null
            val row = rows[c]; rows[c] = rows[p]; rows[p] = row
            val pivot = rows[c][c]
            for (j in 0..7) rows[c][j] /= pivot
            for (r in 0..3) if (r != c) {
                val factor = rows[r][c]
                for (j in 0..7) rows[r][j] -= factor * rows[c][j]
            }
        }
        return FloatArray(16) { rows[it % 4][4 + it / 4].toFloat() }
    }
    private fun transpose(a: FloatArray): FloatArray = FloatArray(16) { a[(it % 4) * 4 + it / 4] }
    private fun out(v: LuaValue, data: FloatArray): MiniMat4 = (v as? MiniMat4 ?: MiniMat4()).also { data.copyInto(it.values) }
    private fun finite(n: Double): Float {
        if (!n.isFinite() || abs(n) > Float.MAX_VALUE) throw LuaError("gfx3d 参数需要有限数字")
        return n.toFloat()
    }
    private fun n(a: Varargs, i: Int): Float = finite(a.checkdouble(i))
    private val operations: LuaTable by lazy {
        LuaTable().apply {
            set("mul", miniComputeFn { out(it.arg(3), mul(matrix(it.arg1()), matrix(it.arg(2)))) })
            set("invert", miniComputeFn { a -> inverse(matrix(a.arg1()))?.let { out(a.arg(2), it) } ?: LuaValue.NIL })
            set("transpose", miniComputeFn { out(it.arg(2), transpose(matrix(it.arg1()))) })
            set("identity", miniComputeFn { mat(it.arg1()).also { m -> identity().copyInto(m.values) } })
            set("clone", miniComputeFn { MiniMat4(matrix(it.arg1()).copyOf()) })
            set("translate", miniComputeFn { a ->
                val m = mat(a.arg1()); val t = identity()
                t[12] = n(a, 2); t[13] = n(a, 3); t[14] = finite(a.optdouble(4, 0.0))
                mul(m.values, t).copyInto(m.values); m
            })
            set("scale", miniComputeFn { a ->
                val m = mat(a.arg1()); val s = n(a, 2); val t = identity()
                t[0] = s; t[5] = finite(a.optdouble(3, s.toDouble())); t[10] = finite(a.optdouble(4, s.toDouble()))
                mul(m.values, t).copyInto(m.values); m
            })
            set("rotate", miniComputeFn { a ->
                val m = mat(a.arg1()); val angle = Math.toRadians(a.checkdouble(2))
                var x = n(a, 3); var y = n(a, 4); var z = n(a, 5)
                val length = sqrt(x*x + y*y + z*z)
                if (!angle.isFinite() || !length.isFinite() || length < 1e-8f) throw LuaError("无效旋转轴或角度")
                x /= length; y /= length; z /= length
                val c = cos(angle).toFloat(); val s = sin(angle).toFloat(); val t = 1f-c
                val r = floatArrayOf(t*x*x+c, t*x*y+s*z, t*x*z-s*y, 0f,
                    t*x*y-s*z, t*y*y+c, t*y*z+s*x, 0f,
                    t*x*z+s*y, t*y*z-s*x, t*z*z+c, 0f, 0f,0f,0f,1f)
                mul(m.values, r).copyInto(m.values); m
            })
            set("transform_point", miniComputeFn { a ->
                val m = matrix(a.arg1()); val x = n(a,2); val y = n(a,3); val z = n(a,4); val w = finite(a.optdouble(5,1.0))
                LuaValue.varargsOf(Array<LuaValue>(4) { r -> LuaValue.valueOf((m[r]*x+m[4+r]*y+m[8+r]*z+m[12+r]*w).toDouble()) })
            })
            set("to_buf", miniComputeFn { a ->
                val m = matrix(a.arg1()); val b = MiniBuffer.alloc(64); val nio = b.store.nio()
                for (i in 0..15) nio.putFloat(i*4, m[i]); b
            })
        }
    }
    val meta: LuaTable by lazy {
        LuaTable().apply {
            set(LuaValue.INDEX, operations)
            set(LuaValue.MUL, operations.get("mul"))
            set(LuaValue.METATABLE, LuaValue.valueOf("gfx3d.mat4"))
        }
    }
    fun library(): LuaTable = LuaTable().apply {
        for (key in operations.keys()) set(key, operations.get(key))
        set("mat4", miniComputeFn { if (it.arg1().isnil()) MiniMat4() else MiniMat4(matrix(it.arg1()).copyOf()) })
        set("perspective", miniComputeFn { a ->
            val fov = n(a,1); val aspect = n(a,2); val near = n(a,3); val far = n(a,4)
            if (fov <= 0f || fov >= 180f || aspect <= 0f || near <= 0f || far <= near) throw LuaError("无效透视投影参数")
            val t = (1.0 / tan(Math.toRadians(fov.toDouble()) / 2)).toFloat()
            MiniMat4(FloatArray(16).apply { this[0]=t/aspect; this[5]=t; this[10]=(far+near)/(near-far); this[11]=-1f; this[14]=2f*far*near/(near-far) })
        })
        set("ortho", miniComputeFn { a ->
            val l=n(a,1); val r=n(a,2); val b=n(a,3); val t=n(a,4); val near=n(a,5); val far=n(a,6)
            if (l==r || b==t || near==far) throw LuaError("正交投影范围不能为零")
            MiniMat4(identity().apply { this[0]=2f/(r-l); this[5]=2f/(t-b); this[10]=-2f/(far-near); this[12]=-(r+l)/(r-l); this[13]=-(t+b)/(t-b); this[14]=-(far+near)/(far-near) })
        })
        set("look_at", miniComputeFn { a ->
            val ex=n(a,1); val ey=n(a,2); val ez=n(a,3)
            var fx=n(a,4)-ex; var fy=n(a,5)-ey; var fz=n(a,6)-ez
            val ux=finite(a.optdouble(7,0.0)); val uy=finite(a.optdouble(8,1.0)); val uz=finite(a.optdouble(9,0.0))
            val fl=sqrt(fx*fx+fy*fy+fz*fz)
            if (!fl.isFinite() || fl<1e-8f) throw LuaError("look_at 视点与目标不能重合")
            fx/=fl; fy/=fl; fz/=fl
            var sx=fy*uz-fz*uy; var sy=fz*ux-fx*uz; var sz=fx*uy-fy*ux
            val sl=sqrt(sx*sx+sy*sy+sz*sz)
            if (!sl.isFinite() || sl<1e-8f) throw LuaError("look_at up 不能平行视线")
            sx/=sl; sy/=sl; sz/=sl
            val vx=sy*fz-sz*fy; val vy=sz*fx-sx*fz; val vz=sx*fy-sy*fx
            MiniMat4(floatArrayOf(sx,vx,-fx,0f, sy,vy,-fy,0f, sz,vz,-fz,0f,
                -(sx*ex+sy*ey+sz*ez), -(vx*ex+vy*ey+vz*ez), fx*ex+fy*ey+fz*ez,1f))
        })
        set("project_mesh", miniComputeFn { project(it.checktable(1)) })
    }

    private fun color(v: LuaValue, fallback: Int): Int {
        if (v.isnil()) return fallback
        if (v.isnumber()) return v.tolong().toInt()
        return try { Color.parseColor(v.checkjstring()) } catch (_: IllegalArgumentException) { throw LuaError("无效颜色") }
    }
    private fun field(t: LuaValue, first: String, second: String?, index: Int, default: Double): Float {
        var v=t.get(first)
        if (v.isnil() && second!=null) v=t.get(second)
        if (v.isnil()) v=t.get(index)
        return finite(v.optdouble(default))
    }
    private fun project(p: LuaTable): LuaTable {
        val vertices=MiniBuffer.floats(p.get("vertices"))
        if (vertices.size%3!=0 || vertices.size/3>MAX_VERTICES) throw LuaError("vertices 需要有界的 xyz 三元组")
        val count=vertices.size/3
        val mvp=matrix(p.get("mvp"))
        val rawIndices=p.get("indices")
        val indices: IntArray = when (rawIndices) {
            is MiniBuffer -> {
                if (rawIndices.byteLength%2!=0 || rawIndices.byteLength/2>MAX_TRIANGLES*3) throw LuaError("indices 缓冲过大或长度不齐")
                val base=miniComputeInt(p.get("index_base"),0)
                if (base !in 0..1) throw LuaError("index_base 需要为 0 或 1")
                IntArray(rawIndices.byteLength/2) { (rawIndices.store.nio().getShort(rawIndices.range(it*2,2)).toInt() and 65535)-base }
            }
            is LuaTable -> {
                if (rawIndices.length()>MAX_TRIANGLES*3) throw LuaError("indices 数组过大")
                val data=IntArray(rawIndices.length()) { miniComputeInt(rawIndices.rawget(it+1)) }
                val base=miniComputeInt(p.get("index_base"),if (data.any { it==0 }) 0 else 1)
                if (base !in 0..1) throw LuaError("index_base 需要为 0 或 1")
                for (i in data.indices) data[i]-=base
                data
            }
            else -> if (rawIndices.isnil()) IntArray(count) { it } else throw LuaError("indices 必须为 buf 或数组")
        }
        if (indices.size%3!=0 || indices.size/3>MAX_TRIANGLES) throw LuaError("indices 需要三角形三元组")
        if (indices.any { it<0 || it>=count }) throw LuaError("网格索引越界")
        val triangles=indices.size/3
        val viewport=p.get("viewport")
        val width=if (viewport.istable()) field(viewport,"w","width",1,320.0) else finite(p.get("width").optdouble(320.0))
        val height=if (viewport.istable()) field(viewport,"h","height",2,240.0) else finite(p.get("height").optdouble(240.0))
        if (width<=0f || height<=0f) throw LuaError("viewport 大小必须为正")
        val near=finite(p.get("near").optdouble(0.001))
        if (near<=0f) throw LuaError("near 必须为正")
        val xy=FloatArray(count*2); val depths=FloatArray(count); val valid=BooleanArray(count)
        for (v in 0 until count) {
            val x=vertices[v*3]; val y=vertices[v*3+1]; val z=vertices[v*3+2]
            val w=mvp[3]*x+mvp[7]*y+mvp[11]*z+mvp[15]
            if (w>near && w.isFinite()) {
                xy[v*2]=((mvp[0]*x+mvp[4]*y+mvp[8]*z+mvp[12])/w+1f)*width/2f
                xy[v*2+1]=(1f-(mvp[1]*x+mvp[5]*y+mvp[9]*z+mvp[13])/w)*height/2f
                depths[v]=(mvp[2]*x+mvp[6]*y+mvp[10]*z+mvp[14])/w
                valid[v]=xy[v*2].isFinite() && xy[v*2+1].isFinite() && depths[v].isFinite()
            }
        }
        val cull=p.get("cull_back").optboolean(true)
        val kept=ArrayList<Int>()
        val triDepth=FloatArray(triangles)
        for (t in 0 until triangles) {
            val a=indices[t*3]; val b=indices[t*3+1]; val c=indices[t*3+2]
            if (!valid[a] || !valid[b] || !valid[c]) continue
            val area=(xy[b*2]-xy[a*2])*(xy[c*2+1]-xy[a*2+1])-(xy[c*2]-xy[a*2])*(xy[b*2+1]-xy[a*2+1])
            if (area==0f || (cull && area>=0f)) continue
            kept.add(t); triDepth[t]=(depths[a]+depths[b]+depths[c])/3f
        }
        if (p.get("sort_depth").optboolean(true)) kept.sortByDescending { triDepth[it] }
        val normals=if (p.get("normals").isnil()) null else MiniBuffer.floats(p.get("normals"))
        if (normals!=null && normals.size<count*3) throw LuaError("normals 数量不足")
        val uvs=if (p.get("uvs").isnil()) null else MiniBuffer.floats(p.get("uvs"))
        if (uvs!=null && uvs.size<count*2) throw LuaError("uvs 数量不足")
        val colors=p.get("colors")
        val colorArray: IntArray? = when (colors) {
            is MiniBuffer -> {
                if (colors.byteLength%4!=0) throw LuaError("colors 缓冲长度不齐")
                IntArray(colors.byteLength/4) { colors.store.nio().getInt(colors.range(it*4,4)) }
            }
            is LuaTable -> {
                if (colors.length()>MAX_VERTICES) throw LuaError("colors 数组过大")
                IntArray(colors.length()) { color(colors.rawget(it+1),-1) }
            }
            else -> if (colors.isnil()) null else throw LuaError("colors 必须为 buf 或数组")
        }
        val faceColors=colorArray!=null && colorArray.size==triangles && colorArray.size<count
        val baseColor=color(p.get("base_color"),-1)
        val light=p.get("light_dir")
        var lx=0f; var ly=0f; var lz=0f
        if (light.istable()) {
            lx=field(light,"x",null,1,0.0); ly=field(light,"y",null,2,1.0); lz=field(light,"z",null,3,0.0)
            val len=sqrt(lx*lx+ly*ly+lz*lz)
            if (len>1e-8f && len.isFinite()) { lx/=len; ly/=len; lz/=len } else { lx=0f; ly=0f; lz=0f }
        }
        val hasLight=lx!=0f || ly!=0f || lz!=0f
        val ambient=finite(p.get("ambient").optdouble(0.35)).coerceIn(0f,1f)
        // Inverse transpose is necessary for normals under non-uniform model scaling.
        val normalMatrix=if (p.get("model").isnil()) null else transpose(inverse(matrix(p.get("model"))) ?: throw LuaError("model 法线矩阵不可逆"))
        fun shade(col: Int, nx: Float, ny: Float, nz: Float): Int {
            var x=nx; var y=ny; var z=nz
            if (normalMatrix!=null) {
                x=normalMatrix[0]*nx+normalMatrix[4]*ny+normalMatrix[8]*nz
                y=normalMatrix[1]*nx+normalMatrix[5]*ny+normalMatrix[9]*nz
                z=normalMatrix[2]*nx+normalMatrix[6]*ny+normalMatrix[10]*nz
            }
            val len=sqrt(x*x+y*y+z*z)
            val diffuse=if (len>1e-8f) max(0f,(x*lx+y*ly+z*lz)/len) else 0f
            val brightness=(ambient+(1f-ambient)*diffuse).coerceIn(0f,1f)
            fun channel(shift: Int)=(((col ushr shift and 255)*brightness+0.5f).toInt().coerceIn(0,255)) shl shift
            return (col and -0x1000000) or channel(16) or channel(8) or channel(0)
        }
        val outXY=MiniBuffer.alloc(kept.size*24); val outColors=MiniBuffer.alloc(kept.size*12)
        val outUV=if (uvs==null) null else MiniBuffer.alloc(kept.size*24)
        for ((outIndex,t) in kept.withIndex()) {
            val a=indices[t*3]; val b=indices[t*3+1]; val c=indices[t*3+2]
            val ax=vertices[b*3]-vertices[a*3]; val ay=vertices[b*3+1]-vertices[a*3+1]; val az=vertices[b*3+2]-vertices[a*3+2]
            val bx=vertices[c*3]-vertices[a*3]; val by=vertices[c*3+1]-vertices[a*3+1]; val bz=vertices[c*3+2]-vertices[a*3+2]
            for (j in 0..2) {
                val v=indices[t*3+j]; val outVertex=outIndex*3+j
                outXY.store.nio().putFloat(outVertex*8,xy[v*2]); outXY.store.nio().putFloat(outVertex*8+4,xy[v*2+1])
                var col=if (colorArray==null) baseColor else colorArray.getOrElse(if (faceColors) t else v) { baseColor }
                if (hasLight) col=if (normals!=null) shade(col,normals[v*3],normals[v*3+1],normals[v*3+2]) else shade(col,ay*bz-az*by,az*bx-ax*bz,ax*by-ay*bx)
                outColors.store.nio().putInt(outVertex*4,col)
                if (outUV!=null && uvs!=null) { outUV.store.nio().putFloat(outVertex*8,uvs[v*2]); outUV.store.nio().putFloat(outVertex*8+4,uvs[v*2+1]) }
            }
        }
        return LuaTable().apply { set("count",kept.size); set("xy",outXY); set("colors",outColors); if (outUV!=null) set("uvs",outUV) }
    }
}
