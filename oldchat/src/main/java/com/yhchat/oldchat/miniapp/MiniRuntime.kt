package com.yhchat.oldchat.miniapp

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.widget.Toast
import androidx.compose.runtime.*
import kotlinx.coroutines.*
import org.luaj.vm2.*
import org.luaj.vm2.lib.*
import java.io.File
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit.MILLISECONDS

internal class MiniNode(val kind: String, private val dispatch: (String, Array<out Any?>, ((Any?) -> Unit)?) -> Unit) {
    val props = mutableStateMapOf<String, Any?>()
    val children = mutableStateListOf<MiniNode>()
    var scrollOffset = 0
    var listIndex = 0
    var lastScrollCommand: Any? = null
    // These change on every scroll frame. Keeping them out of the snapshot-backed
    // props map avoids invalidating every visible widget while scrolling.
    @Volatile var measuredWidth: Float? = null
    @Volatile var measuredHeight: Float? = null
    @Volatile var screenX: Float? = null
    @Volatile var screenY: Float? = null
    @Volatile var scrollX: Float? = null
    @Volatile var scrollY: Float? = null
    @Volatile var firstVisible: Int? = null
    @Volatile var lastVisible: Int? = null
    @Volatile var atBottom: Boolean? = null
    var measured by mutableStateOf(false)
    fun event(name: String, vararg args: Any?) = dispatch(name, args, null)
    fun request(name: String, args: Array<out Any?>, answer: (Any?) -> Unit) = dispatch(name, args, answer)
    fun change(key: String, value: Any?) {
        props[key] = value
        event("_change", key, value)
    }
}

internal class MiniPrompt(val kind: String, val title: String, val message: String, val text: String,
    val hint: String, val max: Int, val choices: List<String>, val ok: String, val cancel: String,
    val view: MiniNode? = null, val cancelable: Boolean = true, val buttons: List<String> = emptyList(), val answer: (Any?) -> Unit)

internal class MiniPick(val kind: String, val mime: String, val answer: (android.net.Uri?, String?) -> Unit)
internal class MiniAppLaunch(val request: MiniOpenRequest, val done: (Boolean, Any?, String?) -> Unit)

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

private fun LuaValue.hostValue(depth: Int = 0): Any? {
    require(depth <= 32) { "控件属性嵌套过深" }
    if (!istable()) return scalar()
    val table = checktable()
    val keys = table.keys()
    require(keys.size <= 2000) { "控件属性过多" }
    return if (keys.all { it.isint() && it.toint() in 1..table.length() }) {
        List(table.length()) { table.get(it + 1).hostValue(depth + 1) }
    } else keys.associate { it.tojstring() to table.get(it).hostValue(depth + 1) }
}

internal class MiniRuntime(private val context: Context, private val pkg: MiniPackage,
    private val provider: com.yhchat.canary.messaging.ChatProvider, private val owner: String,
    private val hideKeyboard: () -> Unit, private val exit: () -> Unit,
    launch: org.json.JSONObject = org.json.JSONObject(), private var onResult: ((Any?) -> Unit)? = null) {
    var page by mutableStateOf<MiniNode?>(null); private set
    var depth by mutableIntStateOf(0); private set
    var errorText by mutableStateOf<String?>(null); private set
    var prompt by mutableStateOf<MiniPrompt?>(null); private set
    var picker by mutableStateOf<MiniPick?>(null); private set
    var loading by mutableStateOf<String?>(null); private set
    var recordPermissionRequested by mutableStateOf(false)
    var reloadRequested by mutableStateOf(false); private set
    var openRequest by mutableStateOf<MiniAppLaunch?>(null); private set
    val logs = mutableStateListOf<String>()
    private val data = File(pkg.dir.parentFile, ".data/${pkg.id}")
    private val main = Handler(Looper.getMainLooper())
    private val worker = ScheduledThreadPoolExecutor(1).apply { removeOnCancelPolicy = true }
    private val mediaScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val timers = mutableMapOf<Int, Future<*>>()
    private var serial = 0
    private var lifecycle: LuaValue = LuaValue.NIL
    private var deadline = 0L
    @Volatile private var closed = false
    @Volatile private var started = false
    val isClosed get() = closed
    val isStarted get() = started
    private var cleaning = false
    private val globals = Globals()
    private val network = MiniNetwork(::enqueue)
    private val metrics = context.resources.displayMetrics
    private val pickedUris = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val cameraFiles = mutableListOf<File>()
    private var screenWindow: android.view.Window? = null
    private var screenWasOn = false
    private val nodes = mutableListOf<MiniNode>()
    private val services = MiniHostServices(context, pkg, provider, owner, ::enqueue,
        MiniHostCallbacks(openMiniApp = { request, done ->
            if (closed || openRequest != null) done(false, null, "已有小程序正在打开")
            else openRequest = MiniAppLaunch(request, done)
        }, reload = { main.post { if (!closed) reloadRequested = true } },
            emit = { name, args ->
                if (name == "theme" && lifecycle.isfunction()) lifecycle.call(lua(name))
                else globals.get("app").get("emit").invoke(LuaValue.varargsOf(lua(name), args))
            }), launch)
    val hostServices get() = services
    fun finishOpen(request: MiniAppLaunch, ok: Boolean, value: Any?, error: String?) {
        if (openRequest === request) { openRequest = null; request.done(ok, value, error) }
    }
    fun setResultCallback(callback: ((Any?) -> Unit)?) { onResult = callback }
    fun updateLaunch(launch: org.json.JSONObject) { services.updateLaunch(launch) }
    private val audio = MiniAudio(context, data, ::source, ::enqueue,
        emit = { name, args -> globals.get("app").get("emit").invoke(LuaValue.varargsOf(lua(name), args)) },
        requestRecordPermission = { recordPermissionRequested = true })
    private val platform = MiniPlatform(context, provider, owner, pkg.id, ::enqueue,
        requestConfirm = { title, message, done ->
            main.post {
                if (closed || prompt != null) done(false)
                else {
                    lateinit var request: MiniPrompt
                    request = MiniPrompt("confirm", title, message, "", "", 8192, emptyList(), "允许", "拒绝") { value ->
                        if (prompt === request) { prompt = null; done(value == true) }
                    }
                    prompt = request
                }
            }
        }, emit = { name, args -> globals.get("app").get("emit").invoke(LuaValue.varargsOf(lua(name), args)) },
        resolveLocal = { name ->
            val value = if (!name.contains(":") && !name.startsWith("data/") && runCatching { asset("data/$name") }.isSuccess) "data/$name" else name
            val uri = android.net.Uri.parse(source(value))
            require(uri.scheme in listOf("file", "content")) { "请选择或导入本地文件" }
            uri
        }, requestChoose = { title, choices, done ->
            main.post {
                if (closed || prompt != null) done(null)
                else {
                    lateinit var request: MiniPrompt
                    request = MiniPrompt("choose", title, "", "", "", 8192, choices, "确定", "取消") { value ->
                        if (prompt === request) { prompt = null; done((value as? Number)?.toInt()?.minus(1)) }
                    }
                    prompt = request
                }
            }
        }, appName = pkg.name)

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
            log(message)
            main.post { if (!closed) errorText = message }
        }
    }
    private class ScriptStopped : Error()
    @Synchronized private fun enqueue(task: () -> Unit) {
        if (!closed) worker.execute { runScript(task) }
    }
    fun signal(name: String) {
        when (name) {
            "pause" -> platform.setForeground(false)
            "resume" -> platform.setForeground(true)
        }
        enqueue { if (lifecycle.isfunction()) lifecycle.call(lua(name)) }
    }
    fun prepareCamera(): android.net.Uri {
        check(!closed)
        val directory = File(context.cacheDir, "chat-camera").apply { mkdirs() }.canonicalFile
        val file = File(directory, "mini-${java.util.UUID.randomUUID()}.jpg").apply { createNewFile() }
        cameraFiles.add(file)
        return androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    }
    private fun log(message: String) {
        val line = message.take(2000)
        main.post {
            if (!closed) {
                if (logs.size >= 400) logs.removeAt(0)
                logs.add(line)
            }
        }
    }
    @Synchronized fun dispose() {
        if (closed) return
        closed = true
        mediaScope.cancel()
        network.close()
        platform.close()
        services.close()
        audio.close()
        main.post {
            screenWindow?.let { window ->
                if (!screenWasOn) window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
            screenWindow = null
        }
        prompt = null
        picker = null
        loading = null
        worker.queue.clear()
        worker.execute {
            cleaning = true
            nodes.forEach { it.props["_released"] = true }
            val glSessions = nodes.mapNotNull { it.props["_glSession"] as? MiniGlSession }
            main.post { glSessions.forEach { it.close() } }
            cameraFiles.forEach { file ->
                if (file.canonicalFile.parentFile == File(context.cacheDir, "chat-camera").canonicalFile) file.delete()
            }
            try { runScript { if (lifecycle.isfunction()) lifecycle.call(lua("close")) } }
            finally { worker.shutdownNow() }
        }
    }
    private fun asset(name: String): File {
        val dir = if (name.startsWith("data/")) File(data, "data") else pkg.dir
        val path = name.removePrefix("data/").removePrefix("asset://")
        val direct = File(dir, path)
        val file = (if (!direct.isFile && dir == pkg.dir) File(dir, "assets/$path") else direct).canonicalFile
        require(file.path.startsWith(dir.canonicalPath + File.separator) && file.isFile) { "找不到资源 $name" }
        return file
    }
    private fun picture(name: String): File {
        if (!name.startsWith("file://")) return asset(name)
        val uri = android.net.Uri.parse(name)
        require(uri.authority.isNullOrEmpty())
        val image = File(requireNotNull(uri.path)).canonicalFile
        require(listOf(pkg.dir.canonicalFile, File(data, "data").canonicalFile).any {
            image.path.startsWith(it.path + File.separator)
        } && image.isFile)
        return image
    }
    private fun source(name: String): String {
        val uri = android.net.Uri.parse(name)
        return when (uri.scheme?.lowercase()) {
            "http", "https", "ocmedia" -> name
            "content" -> { require(name in pickedUris) { "请先通过文件选择器授权资源" }; name }
            else -> android.net.Uri.fromFile(picture(name)).toString()
        }
    }
    private fun resourceBytes(name: String): ByteArray {
        val uri = android.net.Uri.parse(source(name))
        val stream = when (uri.scheme) {
            "file" -> File(requireNotNull(uri.path)).inputStream()
            "content" -> checkNotNull(context.contentResolver.openInputStream(uri)) { "无法读取资源" }
            else -> error("此接口需要本包资源或已授权的本地文件")
        }
        return stream.use {
            val bytes = java.io.ByteArrayOutputStream()
            val block = ByteArray(8192)
            while (true) {
                val count = it.read(block)
                if (count < 0) break
                require(bytes.size() + count <= 16 * 1024 * 1024) { "资源超过 16 MiB" }
                bytes.write(block, 0, count)
            }
            bytes.toByteArray()
        }
    }
    private fun script(path: String): LuaValue {
        require(!path.startsWith("data/") && path.endsWith(".lua"))
        return asset(path).readBytes().inputStream().use { globals.load(it, "@$path", "t", globals) }
    }
    fun start() {
        if (started) return
        started = true
        enqueue {
        globals.prepareMiniLua {
            if ((closed && !cleaning) || SystemClock.uptimeMillis() > deadline) throw ScriptStopped()
        }
        globals.bind("print") { a -> log((1..a.narg()).joinToString("\t") { a.arg(it).tojstring() }); LuaValue.NONE }
        installMiniStorage(globals, data) { value ->
            value.takeIf { it in pickedUris }?.let { context.contentResolver.openInputStream(android.net.Uri.parse(it)) }
        }
        network.configureStorage(data)
        installMiniCompute(globals) { name -> resourceBytes(name) }
        val host = bridge()
        services.install(globals, host)
        lifecycle = context.assets.open("oldchat/runtime.lua").use { globals.load(it, "@runtime.lua", "t", globals) }.call(host)
        context.assets.open("oldchat/host.lua").use { globals.load(it, "@host.lua", "t", globals) }.call(host)
        context.assets.open("oldchat/network.lua").use { globals.load(it, "@network.lua", "t", globals) }.call(host)
        context.assets.open("oldchat/audio.lua").use { globals.load(it, "@audio.lua", "t", globals) }.call(host)
        context.assets.open("oldchat/platform.lua").use { globals.load(it, "@platform.lua", "t", globals) }.call(host)
        platform.prepare { globals.launchEntry(script(pkg.entry)) }
        worker.scheduleWithFixedDelay({
            if (!closed && nodes.any { it.kind == "lyrics" }) {
                val position = audio.musicPosition()
                nodes.filter { it.kind == "lyrics" }.forEach { it.props["_musicTime"] = position }
            }
        }, 0, 100, MILLISECONDS)
        }
    }


    private fun property(node: MiniNode, key: String, value: LuaValue) {
        val result = if (node.kind == "listview" && key == "items" && value.istable()) {
            require(value.length() <= 2000)
            List(value.length()) { value.get(it + 1) }
        } else value.hostValue()
        node.props[key] = result
        if (key == "scale") { node.props.remove("scale_x"); node.props.remove("scale_y") }
        if (node.kind == "lyrics") when (key) {
            "lrc" -> node.props["lyrics"] = result
            "message" -> { node.props.remove("lyrics"); node.props.remove("lrc"); node.props.remove("yrc") }
        }
        if (node.kind == "video" && key in listOf("url", "src", "source", "poster")) {
            val target = if (key == "poster") "_posterUri" else "_videoUri"
            val requested = if (result is String && result.isNotBlank()) source(result) else ""
            val requestKey = "${target}Request"
            androidx.compose.runtime.snapshots.Snapshot.withMutableSnapshot {
                if (target == "_videoUri") {
                    node.props["_sourceVersion"] = ++serial
                    node.props["position"] = 0L; node.props["duration"] = 0L
                    node.props.remove("_seekMs"); node.props.remove("_seekVersion")
                }
                node.props[requestKey] = requested
                node.props[target] = requested.takeUnless { it.startsWith("ocmedia://") }.orEmpty()
            }
            if (requested.startsWith("ocmedia://")) mediaScope.launch {
                val resolved = runCatching {
                    provider.access(owner).run { api, session -> api.avatars(session, listOf(requested))[requested] }
                        ?.takeIf { it.startsWith("https://") || it.startsWith("http://") }
                        ?: error("无法解析视频资源")
                }
                enqueue {
                    if (node.props[requestKey] == requested) resolved.fold(
                        onSuccess = { node.props[target] = it },
                        onFailure = { if (target == "_videoUri") node.event("on_error", it.message ?: "无法解析视频资源") })
                }
            }
        }
        if (key in listOf("src", "image", "url") && result is String) {
            // Keep a host-validated file for Coil so local images use its memory cache.
            // Reading the whole file into a ByteArray here made every rebuilt image node
            // decode again and copied up to 4 MiB per image on the Lua worker.
            val file = runCatching { picture(result) }.getOrNull()
                ?.takeIf { it.length() in 1L..4_194_304L }
            if (file != null) node.props["imageFile"] = file else node.props.remove("imageFile")
            node.props.remove("imageData")
        }
    }
    private fun bridge() = LuaTable().apply {
        set("app", appApi())
        network.install(this)
        audio.install(this)
        platform.install(this)
        bind("hide_keyboard") { main.post { if (!closed) hideKeyboard() }; LuaValue.NONE }
        bind("measure") { a ->
            val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
            paint.textSize = a.checkdouble(2).toFloat().coerceIn(1f, 512f)
            LuaValue.varargsOf(arrayOf(lua(paint.measureText(a.checkjstring(1).take(2048))), lua(paint.fontMetrics.let { it.descent - it.ascent })))
        }
        bind("canvas_image_size") { a -> LuaValue.varargsOf(miniCanvasImageSize(a.arg1().node(), a.checkjstring(2)).map { lua(it) }.toTypedArray()) }
        bind("gl") { a -> (a.arg1().node().props["_glSession"] as? MiniGlSession)?.api ?: LuaValue.NIL }
        bind("frame") { a ->
            a.arg1().node().props["_frame"] = readFrame(a.checktable(2))
            LuaValue.NONE
        }
        bind("create") { a ->
            val callback = a.checkfunction(2)
            val node = MiniNode(a.checkjstring(1)) { name, args, answer ->
                enqueue {
                    val values = arrayOf(lua(name), *args.map { lua(it) }.toTypedArray())
                    val result = callback.invoke(LuaValue.varargsOf(values)).arg1().scalar()
                    if (answer != null) main.post { if (!closed) answer(result) }
                }
            }
            node.props["_resolveSource"] = { name: String -> source(name) }
            val canvasSource: suspend (String) -> String = { name ->
                val requested = source(name)
                if (requested.startsWith("ocmedia://")) provider.access(owner).run { api, session ->
                    api.avatars(session, listOf(requested))[requested]?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
                        ?: error("无法解析图片资源")
                } else requested
            }
            node.props["_resolveCanvasSource"] = canvasSource
            node.props["_musicSeek"] = { ms: Long -> audio.seekMusic(ms) }
            if (node.kind == "gl_canvas") node.props["_glSession"] = MiniGlSession(::enqueue,
                onEvent = { name, args -> callback.invoke(LuaValue.varargsOf(lua(name), args)) },
                resolveBytes = ::resourceBytes, onError = { message ->
                    log(message); callback.invoke(LuaValue.varargsOf(arrayOf(lua("on_error"), lua(message))))
                })
            nodes.add(node)
            LuaValue.userdataOf(node)
        }
        bind("prop") { a -> property(a.arg1().node(), a.checkjstring(2), a.arg(3)); LuaValue.NONE }
        bind("get") { a ->
            val node = a.arg1().node()
            val key = a.checkjstring(2)
            lua(when (key) {
                "width" -> node.measuredWidth
                "height" -> node.measuredHeight
                "scroll_x" -> node.scrollX
                "scroll_y" -> node.scrollY
                "first_visible" -> node.firstVisible
                "last_visible" -> node.lastVisible
                "at_bottom" -> node.atBottom
                else -> node.props[key]
            })
        }
        bind("method") { a ->
            val node = a.arg1().node()
            val method = a.checkjstring(2)
            val callback = a.arg(if (method == "post") 3 else 4).takeIf { it.isfunction() }
            val args = (3..a.narg()).map { a.arg(it).hostValue() }
            val result = miniWidgetMethod(node, method, args, callback?.let { fn -> { enqueue { fn.call(LuaValue.userdataOf(node)) }; Unit } })
            if (result is List<*>) LuaValue.varargsOf(result.map { lua(it) }.toTypedArray()) else lua(result)
        }
        bind("log_error") { a -> log(a.arg1().tojstring()); LuaValue.NONE }
        bind("loading") { a -> loading = if (a.arg1().isnil() || a.arg1() == LuaValue.FALSE) null else a.arg1().tojstring(); LuaValue.NONE }
        bind("dismiss_dialog") { prompt?.takeIf { it.kind == "dialog" }?.answer?.invoke(null); LuaValue.NONE }
        bind("dialog_showing") { lua(prompt?.kind == "dialog") }
        bind("video") { a ->
            val node = a.arg1().node()
            require(node.kind == "video") { "需要视频控件" }
            when (a.checkjstring(2)) {
                "play", "pause" -> {
                    node.props["_playWhenReady"] = a.checkjstring(2) == "play"
                    node.props["_playVersion"] = ++serial
                }
                "seek" -> {
                    node.props["_seekMs"] = a.checklong(3).coerceAtLeast(0)
                    node.props["_seekVersion"] = ++serial
                }
                "fullscreen" -> node.props["_fullscreen"] = true
                "release" -> { node.props["_released"] = true; node.props["playing"] = false }
            }
            LuaValue.NONE
        }
        bind("pick") { a ->
            check(picker == null) { "文件选择器已打开" }
            val done = a.checkfunction(3)
            lateinit var request: MiniPick
            request = MiniPick(a.checkjstring(1), a.optjstring(2, "*/*")) { uri, failure ->
                if (picker === request) {
                    picker = null
                    uri?.toString()?.let(pickedUris::add)
                    enqueue {
                        var name: String? = null
                        var size = 0L
                        if (uri != null) runCatching {
                            context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME, android.provider.OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                                if (cursor.moveToFirst()) {
                                    name = cursor.getString(0)
                                    size = cursor.getLong(1).coerceAtLeast(0)
                                }
                            }
                        }
                        done.invoke(LuaValue.varargsOf(arrayOf(lua(uri?.toString()), lua(failure ?: if (uri == null) "已取消" else null), lua(name), lua(size))))
                    }
                }
            }
            picker = request
            LuaValue.NONE
        }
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
        bind("close") { a ->
            val result = org.json.JSONObject.wrap(a.arg1().hostValue())
            require(result == null || result.toString().toByteArray().size <= 65536) { "返回结果超过 64 KiB" }
            main.post { if (!closed) {
                platform.setForeground(false)
                val callback = onResult
                if (callback != null) callback.invoke(result) else exit()
            } }
            LuaValue.NONE
        }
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
                }, opts.get("ok").optjstring("确定"), opts.get("cancel").optjstring("取消"),
                view = opts.get("view").takeIf { it.isuserdata(MiniNode::class.java) }?.node(),
                cancelable = opts.get("cancelable").optboolean(true),
                buttons = opts.get("buttons").takeIf { it.istable() }?.let { buttons ->
                    List(buttons.length().coerceAtMost(3)) { i -> buttons.get(i + 1).tojstring() }
                }.orEmpty()) { result ->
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
        bind("asset") { a -> runCatching { lua(android.net.Uri.fromFile(asset(a.checkjstring(1))).toString()) }.getOrDefault(LuaValue.NIL) }
        fun launch(intent: android.content.Intent): Boolean = runCatching {
            context.startActivity(intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)); true
        }.getOrDefault(false)
        bind("open_url") { a ->
            val uri = android.net.Uri.parse(a.checkjstring(1))
            lua(uri.scheme?.lowercase() in listOf("https", "http", "mailto", "tel", "geo") && launch(android.content.Intent(android.content.Intent.ACTION_VIEW, uri)))
        }
        bind("share") { a ->
            launch(android.content.Intent.createChooser(android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                type = "text/plain"; putExtra(android.content.Intent.EXTRA_TEXT, a.checkjstring(1))
            }, a.optjstring(2, pkg.name))); LuaValue.NONE
        }
        bind("copy") { a ->
            val text = a.arg1().tojstring()
            main.post { (context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(android.content.ClipData.newPlainText(pkg.name, text)) }
            LuaValue.NONE
        }
        bind("paste") {
            lua((context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager).primaryClip?.getItemAt(0)?.coerceToText(context)?.toString())
        }
        set("clipboard_set", get("copy")); set("clipboard_get", get("paste"))
        bind("logs") { LuaTable().apply { logs.toList().forEachIndexed { i, line -> set(i + 1, line) } } }
        bind("device") { LuaTable().apply {
            set("sdk", android.os.Build.VERSION.SDK_INT); set("release", android.os.Build.VERSION.RELEASE)
            set("model", android.os.Build.MODEL); set("brand", android.os.Build.BRAND); set("manufacturer", android.os.Build.MANUFACTURER)
            set("width", lua(metrics.widthPixels / metrics.density)); set("height", lua(metrics.heightPixels / metrics.density)); set("density", lua(metrics.density))
            set("lang", java.util.Locale.getDefault().toLanguageTag())
            set("dark", LuaValue.valueOf(context.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK == android.content.res.Configuration.UI_MODE_NIGHT_YES))
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            set("host_version", info.versionName.orEmpty())
            set("host_version_code", lua(if (android.os.Build.VERSION.SDK_INT >= 28) info.longVersionCode else @Suppress("DEPRECATION") info.versionCode.toLong()))
            val connectivity = context.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
            set("online", LuaValue.valueOf(connectivity.activeNetwork != null))
        } }
        bind("reload") { reloadRequested = true; LuaValue.NONE }
        fun activity(): android.app.Activity? {
            var current = context
            repeat(16) {
                if (current is android.app.Activity) return current as android.app.Activity
                current = (current as? android.content.ContextWrapper)?.baseContext ?: return null
            }
            return null
        }
        bind("keep_screen_on") { a ->
            val keep = a.arg1().toboolean()
            main.post {
                if (!closed) activity()?.window?.let { window ->
                    if (screenWindow == null) {
                        screenWindow = window
                        screenWasOn = window.attributes.flags and android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON != 0
                    }
                    if (keep || screenWasOn) window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    else window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
            }
            LuaValue.NONE
        }
        bind("vibrate") { main.post { activity()?.window?.decorView?.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS) }; LuaValue.NONE }
        bind("notify") { a ->
            val title = a.checkjstring(1).take(120)
            val body = a.optjstring(2, "").take(1000)
            main.post {
                if (!closed && (android.os.Build.VERSION.SDK_INT < 33 || context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == android.content.pm.PackageManager.PERMISSION_GRANTED)) {
                    val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
                    val channel = "oldchat-miniapps"
                    if (android.os.Build.VERSION.SDK_INT >= 26) manager.createNotificationChannel(android.app.NotificationChannel(channel, "小程序通知", android.app.NotificationManager.IMPORTANCE_DEFAULT))
                    val notification = androidx.core.app.NotificationCompat.Builder(context, channel)
                        .setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle(title).setContentText(body).setAutoCancel(true).build()
                    manager.notify("mini:${pkg.id}", title.hashCode(), notification)
                }
            }
            LuaValue.NONE
        }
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
