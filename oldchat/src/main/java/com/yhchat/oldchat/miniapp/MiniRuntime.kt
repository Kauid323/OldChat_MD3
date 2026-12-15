package com.yhchat.oldchat.miniapp

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.widget.Toast
import androidx.compose.runtime.*
import org.luaj.vm2.*
import org.luaj.vm2.lib.*
import java.io.File
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit.MILLISECONDS

internal class MiniNode(val kind: String, private val dispatch: (String, Array<out Any?>) -> Unit) {
    val props = mutableStateMapOf<String, Any?>()
    val children = mutableStateListOf<MiniNode>()
    var scrollOffset = 0
    var listIndex = 0
    var lastScrollCommand: Any? = null
    fun event(name: String, vararg args: Any?) = dispatch(name, args)
    fun change(key: String, value: Any?) {
        props[key] = value
        event("_change", key, value)
    }
}

internal class MiniPrompt(val kind: String, val title: String, val message: String, val text: String,
    val hint: String, val max: Int, val choices: List<String>, val ok: String, val cancel: String, val answer: (Any?) -> Unit)

private fun LuaTable.bind(name: String, block: (Varargs) -> Varargs) {
    set(name, object : VarArgFunction() { override fun invoke(args: Varargs) = block(args) })
}

private fun lua(value: Any?): LuaValue = when (value) {
    is LuaValue -> value
    is Boolean -> LuaValue.valueOf(value)
    is Number -> LuaValue.valueOf(value.toDouble())
    is String -> LuaValue.valueOf(value)
    else -> LuaValue.NIL
}

private fun LuaValue.node() = checkuserdata(MiniNode::class.java) as MiniNode
private fun LuaValue.scalar(): Any? = when (type()) {
    LuaValue.TBOOLEAN -> toboolean()
    LuaValue.TNUMBER -> todouble().takeIf { it.isFinite() }
    LuaValue.TSTRING -> tojstring()
    LuaValue.TFUNCTION -> true
    LuaValue.TUSERDATA -> touserdata() as? MiniNode
    else -> null
}

internal class MiniRuntime(private val context: Context, private val pkg: MiniPackage, private val hideKeyboard: () -> Unit, private val exit: () -> Unit) {
    var page by mutableStateOf<MiniNode?>(null); private set
    var depth by mutableIntStateOf(0); private set
    var errorText by mutableStateOf<String?>(null); private set
    var prompt by mutableStateOf<MiniPrompt?>(null); private set
    private val data = File(pkg.dir.parentFile, ".data/${pkg.id}")
    private val main = Handler(Looper.getMainLooper())
    private val worker = ScheduledThreadPoolExecutor(1).apply { removeOnCancelPolicy = true }
    private val timers = mutableMapOf<Int, Future<*>>()
    private var serial = 0
    private var lifecycle: LuaValue = LuaValue.NIL
    private var deadline = 0L
    @Volatile private var closed = false
    private var cleaning = false
    private val globals = Globals()
    private val network = MiniNetwork(::enqueue)
    private val metrics = context.resources.displayMetrics

    private fun runScript(task: () -> Unit) {
        if (closed && !cleaning) return
        deadline = SystemClock.uptimeMillis() + 4000
        try { task() } catch (e: Throwable) {
            if (e is ThreadDeath || (e is VirtualMachineError && e !is StackOverflowError)) throw e
            val message = when (e) {
                is StackOverflowError -> "小程序调用层级过深"
                is ScriptStopped -> "小程序运行超时"
                else -> e.message?.take(1200) ?: e.javaClass.simpleName
            }
            main.post { if (!closed) errorText = message }
        }
    }
    private class ScriptStopped : Error()
    @Synchronized private fun enqueue(task: () -> Unit) {
        if (!closed) worker.execute { runScript(task) }
    }
    fun signal(name: String) = enqueue { if (lifecycle.isfunction()) lifecycle.call(lua(name)) }
    @Synchronized fun dispose() {
        if (closed) return
        closed = true
        network.close()
        prompt = null
        worker.queue.clear()
        worker.execute {
            cleaning = true
            try { runScript { if (lifecycle.isfunction()) lifecycle.call(lua("close")) } }
            finally { worker.shutdownNow() }
        }
    }
    private fun asset(name: String): File {
        val dir = if (name.startsWith("data/")) File(data, "data") else pkg.dir
        val path = name.removePrefix("data/").removePrefix("asset://")
        val file = File(dir, path).canonicalFile
        require(file.path.startsWith(dir.canonicalPath + File.separator) && file.isFile) { "找不到资源 $name" }
        return file
    }
    private fun picture(name: String): File {
        if (!name.startsWith("file://")) return asset(name)
        val root = File(data, "data").canonicalFile
        val uri = android.net.Uri.parse(name)
        require(uri.authority.isNullOrEmpty())
        val image = File(requireNotNull(uri.path)).canonicalFile
        require(image.path.startsWith(root.path + File.separator) && image.isFile)
        return image
    }
    private fun script(path: String): LuaValue {
        require(!path.startsWith("data/") && path.endsWith(".lua"))
        return asset(path).readBytes().inputStream().use { globals.load(it, "@$path", "t", globals) }
    }
    fun start() = enqueue {
        globals.prepareMiniLua {
            if ((closed && !cleaning) || SystemClock.uptimeMillis() > deadline) throw ScriptStopped()
        }
        globals.bind("print") { LuaValue.NONE }
        globals.set("theme", LuaTable().apply { set("mode", "inherit") })
        installMiniStorage(globals, data)
        lifecycle = context.assets.open("oldchat/runtime.lua").use { globals.load(it, "@runtime.lua", "t", globals) }.call(bridge())
        globals.launchEntry(script(pkg.entry))
    }

    private fun property(node: MiniNode, key: String, value: LuaValue) {
        val result = if (!value.istable()) value.scalar() else {
            require(value.length() <= 2000)
            List(value.length()) { i ->
                val item = value.get(i + 1)
                when {
                    node.kind == "listview" && key == "items" -> item
                    item.istable() -> listOf("text", "title", "icon", "view", "value", "badge").associateWith { item.get(it).scalar() }
                    else -> item.scalar()
                }
            }
        }
        node.props[key] = result
        if (key in listOf("src", "image", "url") && result is String) {
            node.props["imageData"] = runCatching { picture(result).takeIf { it.length() <= 4_194_304 }?.readBytes() }.getOrNull()
        }
    }
    private fun bridge() = LuaTable().apply {
        set("app", appApi())
        network.install(this)
        bind("hide_keyboard") { main.post { if (!closed) hideKeyboard() }; LuaValue.NONE }
        bind("measure") { a ->
            val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
            paint.textSize = a.checkdouble(2).toFloat().coerceIn(1f, 512f)
            lua(paint.measureText(a.checkjstring(1).take(2048)))
        }
        bind("frame") { a ->
            a.arg1().node().props["_frame"] = readFrame(a.checktable(2))
            LuaValue.NONE
        }
        bind("create") { a ->
            val callback = a.checkfunction(2)
            val node = MiniNode(a.checkjstring(1)) { name, args ->
                enqueue {
                    val values = arrayOf(lua(name), *args.map { lua(it) }.toTypedArray())
                    callback.invoke(LuaValue.varargsOf(values))
                }
            }
            LuaValue.userdataOf(node)
        }
        bind("prop") { a -> property(a.arg1().node(), a.checkjstring(2), a.arg(3)); LuaValue.NONE }
        bind("children") { a ->
            val parent = a.arg1().node()
            val list = a.checktable(2)
            require(list.length() <= 2000)
            val children = List(list.length()) { list.get(it + 1).node() }
            fun validate(child: MiniNode, depth: Int) {
                require(child !== parent && depth <= 64) { "控件嵌套无效" }
                child.children.forEach { validate(it, depth + 1) }
            }
            children.forEach { validate(it, 1) }
            androidx.compose.runtime.snapshots.Snapshot.withMutableSnapshot {
                parent.children.clear(); parent.children.addAll(children)
            }
            LuaValue.NONE
        }
        bind("show") { args ->
            val next = args.arg1().node()
            val level = args.optint(2, 1)
            main.post { if (!closed) { depth = level; page = next } }
            LuaValue.NONE
        }
        bind("close") { main.post { if (!closed) exit() }; LuaValue.NONE }
        bind("module") { a ->
            val name = a.checkjstring(1)
            require(!name.contains("..") && !name.startsWith('/'))
            script(if (name.endsWith(".lua")) name else name.replace('.', '/') + ".lua")
        }
        bind("dp") { lua((it.checkdouble(1) * metrics.density).toInt()) }
        bind("screen") { LuaValue.varargsOf(arrayOf(lua(metrics.widthPixels / metrics.density), lua(metrics.heightPixels / metrics.density), lua(metrics.density))) }
        bind("dialog") { a ->
            val opts = a.checktable(2)
            val items = opts.get("items")
            check(prompt == null) { "已有弹窗正在显示" }
            val callback = a.checkfunction(3)
            lateinit var request: MiniPrompt
            request = MiniPrompt(a.checkjstring(1), opts.get("title").optjstring(pkg.name), opts.get("message").optjstring(""),
                opts.get("text").optjstring(""), opts.get("hint").optjstring(""), opts.get("max_length").optint(8192).coerceIn(1, 65536),
                List(if (items.istable()) items.length().coerceAtMost(200) else 0) { i ->
                    val item = items.get(i + 1); if (item.istable()) item.get("text").optjstring("") else item.tojstring()
                }, opts.get("ok").optjstring("确定"), opts.get("cancel").optjstring("取消")) { result ->
                if (prompt === request) {
                    prompt = null
                    enqueue { callback.call(lua(result)) }
                }
            }
            prompt = request
            LuaValue.NONE
        }
    }

    private fun appApi() = LuaTable().apply {
        set("id", pkg.id); set("name", pkg.name); set("version", lua(pkg.version)); set("version_name", pkg.versionName)
        set("source", "local")
        bind("now") { lua(System.currentTimeMillis()) }
        bind("uptime") { lua(SystemClock.uptimeMillis()) }
        bind("toast") { a ->
            val message = a.arg1().tojstring().take(300)
            main.post { if (!closed) Toast.makeText(context, message, Toast.LENGTH_SHORT).show() }
            LuaValue.NONE
        }
        bind("read_asset") { LuaValue.valueOf(asset(it.checkjstring(1)).readBytes()) }
        bind("asset") { lua("asset://" + it.checkjstring(1)) }
        for (type in listOf("delay", "interval")) bind(type) { a ->
            require(timers.size < 128)
            val id = ++serial
            val delay = a.checklong(1).coerceIn(0L, 86400000L)
            val fn = a.checkfunction(2)
            val task = Runnable {
                if (type == "delay") timers.remove(id)
                runScript { fn.call() }
            }
            timers[id] = if (type == "delay") worker.schedule(task, delay, MILLISECONDS)
                else worker.scheduleWithFixedDelay(task, delay, delay.coerceAtLeast(16), MILLISECONDS)
            lua(id)
        }
        bind("cancel") { timers.remove(it.optint(1, -1))?.cancel(false); LuaValue.NONE }
    }
}
