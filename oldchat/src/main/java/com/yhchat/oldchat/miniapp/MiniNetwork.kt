package com.yhchat.oldchat.miniapp

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import com.yhchat.oldchat.wire.OLDCHAT_ORIGIN
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.RequestBody.Companion.toRequestBody
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import org.luaj.vm2.*
import org.luaj.vm2.lib.VarArgFunction
import java.io.File
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit.MILLISECONDS
import java.util.concurrent.atomic.AtomicInteger

/** Per-player client. Network listeners carry IDs and plain data, never Lua values. */
internal class MiniNetwork(private val enqueue: (() -> Unit) -> Unit, private val client: OkHttpClient = OkHttpClient()) {
    private val sockets = ConcurrentHashMap<Int, Connection>()
    private val calls = ConcurrentHashMap.newKeySet<Call>()
    // Only the Lua worker reads or invokes these values. close() only drops references.
    private val callbacks = ConcurrentHashMap<Int, LuaValue>()
    private val serial = AtomicInteger()
    private val filesLock = Any()
    private val temporaryFiles = ConcurrentHashMap<File, Long>()
    @Volatile private var downloadRoot: File? = null
    @Volatile private var closed = false
    private var userAgent = "OldChatNext-MiniApp/unknown"

    private class Connection(val id: Int) {
        val state = AtomicInteger(CONNECTING)
        @Volatile var socket: WebSocket? = null
    }

    /** Same private root as installMiniStorage; its data/ child contains Lua-visible files. */
    fun configureStorage(root: File) {
        synchronized(filesLock) {
            check(!closed)
            val canonical = root.canonicalFile
            require(canonical.isDirectory) { "小程序数据目录不存在" }
            val data = File(canonical, "data")
            checkFile(data)
            require(data.isDirectory) { "小程序文件目录不存在" }
            downloadRoot = canonical
        }
    }

    fun close() {
        closed = true
        callbacks.clear()
        calls.forEach { it.cancel() }
        calls.clear()
        sockets.values.forEach { it.state.set(CLOSED); it.socket?.cancel() }
        sockets.clear()
        synchronized(filesLock) {
            temporaryFiles.keys.forEach { it.delete() }
            temporaryFiles.clear()
        }
    }

    private fun LuaTable.fn(key: String, block: (Varargs) -> Varargs) {
        set(key, object : VarArgFunction() {
            override fun invoke(args: Varargs): Varargs = try { block(args) }
            catch (e: LuaError) { throw e }
            catch (e: Exception) { throw LuaError(error(e)) }
        })
    }

    fun install(host: LuaTable) {
        userAgent = "OldChatNext-MiniApp/" + host.get("app").get("id").optjstring("unknown")
        host.fn("encode_uri") { LuaValue.valueOf(URLEncoder.encode(it.checkjstring(1), "UTF-8")) }
        host.fn("request") { args ->
            val done = args.checkfunction(2)
            // Do not catch exceptions raised by the user's eventual completion callback.
            val failure = try { request(args.checktable(1), done); null }
            catch (e: Exception) { error(e) }
            if (failure != null && !closed) done.call(LuaValue.NIL, LuaValue.valueOf(failure))
            LuaValue.NONE
        }
        host.fn("connect") { connect(it.checkjstring(1), it.checktable(2), it.checkfunction(3)) }
        host.fn("close_all") {
            sockets.values.toList().forEach { closeSocket(it, 1000, "closed") }
            LuaValue.NONE
        }
    }

    private fun requestBuilder(url: String, opts: LuaTable): Request.Builder {
        check(!closed) { "小程序已关闭" }
        val builder = Request.Builder().url(if (url.startsWith('/')) OLDCHAT_ORIGIN + url else url)
            .header("User-Agent", userAgent)
        opts.get("headers").opttable(null)?.let { headers ->
            for (key in headers.keys()) builder.header(key.tojstring(), headers.get(key).tojstring())
        }
        return builder
    }

    private fun request(opts: LuaTable, done: LuaValue) {
        check(calls.size < 32) { "并发请求过多" }
        val builder = requestBuilder(opts.get("url").checkjstring(), opts)
        val method = opts.get("method").optjstring("GET").uppercase(Locale.US)
        val form = opts.get("form").opttable(null)
        val raw = opts.get("body")
        val body = if (method == "GET" || method == "HEAD") null else {
            val defaultType: String?
            val bytes: ByteArray
            if (form != null) {
                bytes = form.keys().joinToString("&") { key ->
                    URLEncoder.encode(key.tojstring(), "UTF-8") + "=" + URLEncoder.encode(form.get(key).tojstring(), "UTF-8")
                }.toByteArray(Charsets.UTF_8)
                defaultType = "application/x-www-form-urlencoded"
            } else {
                // The Lua wrapper snapshots table bodies through the public JSON encoder.
                bytes = if (raw.isnil()) byteArrayOf() else raw.checkstring().toInputStream().readBytes()
                defaultType = if (opts.get("encoded").toboolean()) "application/json; charset=utf-8" else null
            }
            val contentType = builder.build().header("Content-Type") ?: defaultType
            bytes.toRequestBody(contentType?.toMediaTypeOrNull())
        }
        val timeout = opts.get("timeout").optlong(20000)
        require(timeout in 0..Int.MAX_VALUE.toLong()) { "timeout 必须是非负毫秒数" }
        val redirects = opts.get("follow_redirects").optboolean(true)
        val forceJson = opts.get("json").optboolean(false)
        val saveTo = opts.get("save_to").optjstring(null)
        val root = downloadRoot
        if (saveTo != null && root != null) downloadTarget(root, saveTo)
        val call = client.newBuilder().followRedirects(redirects).followSslRedirects(redirects)
            .connectTimeout(timeout, MILLISECONDS).readTimeout(timeout, MILLISECONDS)
            .writeTimeout(timeout, MILLISECONDS).callTimeout(0, MILLISECONDS).build()
            .newCall(builder.method(method, body).build())
        val id = serial.incrementAndGet()
        callbacks[id] = done
        calls.add(call)
        if (closed) { callbacks.remove(id); calls.remove(call); call.cancel(); return }
        try {
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    calls.remove(call)
                    finishRequest(id, null, error(e))
                }
                override fun onResponse(call: Call, response: Response) {
                    var download: Download? = null
                    try {
                        val result = response.use {
                            val source = it.body?.source()
                            val bytes = if (saveTo != null && root != null && it.code < 400) {
                                val output = synchronized(filesLock) {
                                    check(!closed) { "小程序已关闭" }
                                    val temp = File.createTempFile(".network-", ".tmp", root)
                                    temporaryFiles[temp] = 0L
                                    download = Download(root, temp, saveTo)
                                    // Open while holding the cleanup lock, so exit cannot delete then reopen it.
                                    temp.outputStream()
                                }
                                output.use {
                                    val buffer = ByteArray(8192)
                                    var size = 0L
                                    while (source != null) {
                                        val count = source.read(buffer)
                                        if (count == -1) break
                                        size += count
                                        require(size <= MAX_RESPONSE) { "下载文件超过 16 MiB" }
                                        synchronized(filesLock) {
                                            check(!closed) { "小程序已关闭" }
                                            val temp = requireNotNull(download).temporary
                                            val previous = checkNotNull(temporaryFiles[temp])
                                            require(temporaryFiles.values.sum() - previous + size <= 48L * 1024 * 1024) {
                                                "并行下载暂存文件超过 48 MiB"
                                            }
                                            temporaryFiles[temp] = size
                                        }
                                        it.write(buffer, 0, count)
                                    }
                                }
                                byteArrayOf()
                            } else {
                                if (source?.request(MAX_RESPONSE + 1) == true) throw IOException("响应超过 16 MiB")
                                source?.readByteArray() ?: byteArrayOf()
                            }
                            val headers = it.headers.names().associate { name -> name.lowercase(Locale.US) to it.headers.values(name).first() }
                            val contentType = it.body?.contentType()
                            HttpResult(it.code, bytes, headers,
                                forceJson || contentType?.toString()?.contains("json", ignoreCase = true) == true,
                                contentType?.charset(Charsets.UTF_8) ?: Charsets.UTF_8, download)
                        }
                        finishRequest(id, result, null)
                    } catch (e: Exception) {
                        download?.let { discard(it) }
                        finishRequest(id, null, error(e))
                    }
                    finally { calls.remove(call) }
                }
            })
        } catch (e: Exception) {
            calls.remove(call)
            callbacks.remove(id)
            throw e
        }
        if (closed) { callbacks.remove(id); call.cancel() }
    }

    private class Download(val root: File, val temporary: File, val path: String)

    private class HttpResult(val status: Int, val bytes: ByteArray, val headers: Map<String, String>,
        val json: Boolean, val charset: java.nio.charset.Charset, val download: Download?)

    private fun checkFile(file: File) {
        try {
            val mode = Os.lstat(file.path).st_mode
            require(OsConstants.S_ISREG(mode) || OsConstants.S_ISDIR(mode)) { "不支持的文件类型" }
        } catch (e: ErrnoException) {
            if (e.errno != OsConstants.ENOENT) throw e
        }
    }

    private fun downloadTarget(root: File, path: String): File {
        require(path.length in 1..1024 && '\u0000' !in path && '\\' !in path && ".." !in path) { "无效路径" }
        val parts = path.split('/')
        require(parts.size <= 32 && parts.all { it.isNotEmpty() && it != "." }) { "无效路径" }
        val data = File(root, "data")
        checkFile(data)
        var file = data
        for (part in parts) { file = File(file, part); checkFile(file) }
        require(file.canonicalPath.startsWith(data.path + File.separator)) { "无效路径" }
        require(!file.isDirectory) { "目标是目录" }
        return file
    }

    /** Commit only on the Lua worker, so storage and other completed downloads cannot race quotas. */
    private fun commit(download: Download) = synchronized(filesLock) {
        check(!closed) { "小程序已关闭" }
        val target = downloadTarget(download.root, download.path)
        val data = File(download.root, "data")
        var count = 0
        var used = 0L
        fun scan(dir: File) {
            for (child in checkNotNull(dir.listFiles())) {
                checkFile(child)
                count++
                if (child.isDirectory) scan(child) else if (child != target) used += child.length()
            }
        }
        scan(data)
        var entry = target
        while (!entry.exists()) { count++; entry = checkNotNull(entry.parentFile) }
        require(count <= 4096 && download.temporary.length() <= MAX_RESPONSE &&
            used + download.temporary.length() <= 48L * 1024 * 1024) { "文件存储配额已满" }
        val parent = checkNotNull(target.parentFile)
        require(parent.mkdirs() || parent.isDirectory) { "无法创建目录" }
        downloadTarget(download.root, download.path)
        check(download.temporary.renameTo(target)) { "无法保存下载文件" }
        temporaryFiles.remove(download.temporary)
    }

    private fun discard(download: Download) {
        synchronized(filesLock) {
            download.temporary.delete()
            temporaryFiles.remove(download.temporary)
        }
    }

    private fun finishRequest(id: Int, response: HttpResult?, failure: String?) {
        if (closed) { response?.download?.let { discard(it) }; return }
        enqueue {
            if (!closed) {
                val done = callbacks.remove(id)
                if (done != null) {
                    if (response == null) done.call(LuaValue.NIL, LuaValue.valueOf(failure ?: "网络错误"))
                    else {
                        val saveFailure = try { response.download?.let { commit(it) }; null }
                        catch (e: Exception) { error(e) }
                        finally { response.download?.let { discard(it) } }
                        if (saveFailure != null) {
                            done.call(LuaValue.NIL, LuaValue.valueOf(saveFailure))
                            return@enqueue
                        }
                        val result = LuaTable().apply {
                            set("status", response.status)
                            set("ok", LuaValue.valueOf(response.status in 200..299))
                            set("body", LuaString.valueOf(response.bytes))
                            set("headers", LuaTable().apply { response.headers.forEach { (key, value) -> set(key, value) } })
                            response.download?.let { set("path", it.path) }
                            if (response.json && response.bytes.isNotEmpty()) {
                                set("json", decodeJson(response.bytes.toString(response.charset)))
                            }
                        }
                        done.call(result, LuaValue.NIL)
                    }
                }
            }
        }
    }

    /** Called only on the Lua worker; malformed or excessive JSON is an absent resp.json. */
    private fun decodeJson(text: String): LuaValue = try {
        var remaining = 100_000
        fun convert(value: Any?, depth: Int): LuaValue {
            require(--remaining >= 0 && depth <= 64)
            return when (value) {
                null, JSONObject.NULL -> LuaValue.NIL
                is JSONObject -> LuaTable().apply {
                    val keys = value.keys()
                    while (keys.hasNext()) { val key = keys.next(); set(key, convert(value.get(key), depth + 1)) }
                }
                is JSONArray -> LuaTable().apply { for (i in 0 until value.length()) set(i + 1, convert(value.get(i), depth + 1)) }
                is Boolean -> LuaValue.valueOf(value)
                is Number -> LuaValue.valueOf(value.toDouble().also { require(it.isFinite()) })
                is String -> LuaValue.valueOf(value)
                else -> LuaValue.NIL
            }
        }
        val tokener = JSONTokener(text)
        val value = tokener.nextValue()
        require(tokener.nextClean() == '\u0000')
        convert(value, 0)
    } catch (_: Exception) { LuaValue.NIL }
    catch (_: StackOverflowError) { LuaValue.NIL }

    private fun connect(url: String, opts: LuaTable, dispatch: LuaValue): LuaTable {
        check(!closed) { "小程序已关闭" }
        check(sockets.values.count { it.state.get() != CLOSED } < 8) { "WebSocket 连接数已达上限（最多 8 条）" }
        val uri = URI(url.trim())
        require(uri.scheme?.lowercase(Locale.US) in listOf("ws", "wss") && !uri.host.isNullOrEmpty()) {
            "WebSocket 地址必须以 ws:// 或 wss:// 开头"
        }
        val builder = requestBuilder(url.trim(), opts)
        val protocols = opts.get("protocols")
        val protocolHeader = when {
            protocols.isnil() -> null
            protocols.istable() -> (1..protocols.length()).joinToString(", ") { protocols.get(it).checkjstring() }
            else -> protocols.checkjstring()
        }
        if (!protocolHeader.isNullOrEmpty()) builder.header("Sec-WebSocket-Protocol", protocolHeader)
        val request = builder.build()
        val offeredProtocols = request.header("Sec-WebSocket-Protocol")?.split(',')?.map { it.trim() }.orEmpty()
        require(offeredProtocols.all { it.isNotEmpty() && it.all { ch -> ch.code in 33..126 && ch !in "()<>@,;:\\\"/[]?={} " } }
            && offeredProtocols.distinct().size == offeredProtocols.size) { "非法或重复的 WebSocket protocols" }
        val timeout = opts.get("timeout").optlong(15000).coerceIn(2000, 60000)
        val ping = opts.get("ping_interval").optlong(25000).let { if (it <= 0) 0L else it.coerceAtLeast(5000) }
        require(ping <= Int.MAX_VALUE.toLong()) { "ping_interval 过大" }
        val conn = Connection(serial.incrementAndGet())
        sockets[conn.id] = conn
        callbacks[conn.id] = dispatch
        try {
            conn.socket = client.newBuilder().connectTimeout(timeout, MILLISECONDS)
                // Read timeout also bounds the HTTP upgrade; OkHttp removes it once upgraded.
                .readTimeout(timeout, MILLISECONDS).writeTimeout(timeout, MILLISECONDS)
                .callTimeout(0, MILLISECONDS).pingInterval(ping, MILLISECONDS).build()
                .newWebSocket(request, object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        val selected = response.header("Sec-WebSocket-Protocol")
                        if (selected != null && selected !in offeredProtocols) {
                            webSocket.cancel()
                            terminate(conn, "服务器选择了未请求的 WebSocket 子协议", 1006, "protocol negotiation failed")
                        } else if (!closed && conn.state.compareAndSet(CONNECTING, OPEN)) {
                            event(conn, "on_open")
                        } else webSocket.close(1000, "closed")
                    }
                    override fun onMessage(webSocket: WebSocket, text: String) {
                        if (conn.state.get() == OPEN) event(conn, "on_message", text)
                    }
                    override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                        if (conn.state.get() == OPEN) event(conn, "on_binary", bytes.toByteArray())
                    }
                    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                        conn.state.set(CLOSED)
                        webSocket.close(if (code == 1005) 1000 else code, reason)
                    }
                    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                        terminate(conn, null, code, reason)
                    }
                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                        response?.close()
                        terminate(conn, error(t), 1006, t.message.orEmpty())
                    }
                })
        } catch (e: Exception) {
            sockets.remove(conn.id)
            callbacks.remove(conn.id)
            conn.state.set(CLOSED)
            throw e
        }
        if (closed) { callbacks.remove(conn.id); sockets.remove(conn.id); conn.state.set(CLOSED); conn.socket?.cancel() }
        return LuaTable().apply {
            fn("send") { LuaValue.valueOf(!closed && conn.state.get() == OPEN && conn.socket?.send(it.checkjstring(1)) == true) }
            fn("binary") {
                LuaValue.valueOf(!closed && conn.state.get() == OPEN &&
                    conn.socket?.send(it.checkstring(1).toInputStream().readBytes().toByteString()) == true)
            }
            fn("open") { LuaValue.valueOf(!closed && conn.state.get() == OPEN) }
            fn("state") { LuaValue.valueOf(when { closed || conn.state.get() == CLOSED -> "closed"; conn.state.get() == OPEN -> "open"; else -> "connecting" }) }
            fn("close") { LuaValue.valueOf(closeSocket(conn, it.optint(1, 1000), it.optjstring(2, ""))) }
            // OkHttp's public WebSocket API has no manual Ping operation. Never send a text substitute.
            fn("ping") { LuaValue.varargsOf(arrayOf(LuaValue.FALSE, LuaValue.valueOf("当前 OkHttp 后端不支持手动 Ping；可使用 ping_interval 自动心跳"))) }
        }
    }

    private fun closeSocket(conn: Connection, code: Int, reason: String): Boolean {
        require(code in 1000..4999 && code !in 1004..1006 && code !in 1015..2999) { "无效的 WebSocket close code" }
        require(reason.toByteArray(Charsets.UTF_8).size <= 123) { "WebSocket close reason 超过 123 字节" }
        if (closed || conn.state.getAndSet(CLOSED) == CLOSED) return false
        return conn.socket?.close(code, reason) == true
    }

    private fun event(conn: Connection, kind: String, payload: Any? = null) {
        if (closed) return
        enqueue {
            if (!closed) callbacks[conn.id]?.let { dispatch ->
                val value = when (payload) {
                    is ByteArray -> LuaString.valueOf(payload)
                    is String -> LuaValue.valueOf(payload)
                    else -> LuaValue.NIL
                }
                if (payload == null) dispatch.call(LuaValue.valueOf(kind))
                else dispatch.call(LuaValue.valueOf(kind), value)
            }
        }
    }

    private fun terminate(conn: Connection, failure: String?, code: Int, reason: String) {
        conn.state.set(CLOSED)
        // Network callbacks can race, but only one terminal delivery owns the callback.
        if (sockets.remove(conn.id) == null || closed) return
        enqueue {
            val dispatch = callbacks.remove(conn.id)
            if (!closed && dispatch != null) {
                try { if (failure != null) dispatch.call(LuaValue.valueOf("on_error"), LuaValue.valueOf(failure)) }
                finally { dispatch.invoke(LuaValue.varargsOf(arrayOf(LuaValue.valueOf("on_close"), LuaValue.valueOf(code), LuaValue.valueOf(reason)))) }
            }
        }
    }

    private fun error(t: Throwable) = "${t.javaClass.simpleName}: ${t.message.orEmpty()}"

    private companion object {
        const val CONNECTING = 0
        const val OPEN = 1
        const val CLOSED = 2
        const val MAX_RESPONSE = 16L * 1024 * 1024
    }
}
