package com.yhchat.oldchat.miniapp

import com.yhchat.oldchat.wire.OLDCHAT_ORIGIN
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.RequestBody.Companion.toRequestBody
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.luaj.vm2.*
import org.luaj.vm2.lib.VarArgFunction
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit.MILLISECONDS
import java.util.concurrent.atomic.AtomicBoolean

/** Per-player client. Only immutable bytes and strings cross the Lua worker boundary. */
internal class MiniNetwork(private val enqueue: (() -> Unit) -> Unit, private val client: OkHttpClient = OkHttpClient()) {
    private val sockets = ConcurrentHashMap.newKeySet<WebSocket>()
    @Volatile private var closed = false

    fun close() {
        closed = true
        client.dispatcher.cancelAll()
        sockets.forEach { it.cancel() }
        sockets.clear()
    }

    private fun LuaTable.fn(key: String, block: (Varargs) -> Varargs) {
        set(key, object : VarArgFunction() { override fun invoke(args: Varargs) = block(args) })
    }

    fun install(host: LuaTable) {
        host.fn("encode_uri") { LuaValue.valueOf(URLEncoder.encode(it.checkjstring(1), "UTF-8")) }
        host.fn("request") { args ->
            val done = args.checkfunction(2)
            try { request(args.checktable(1), done) }
            catch (e: Exception) { done.call(LuaValue.NIL, LuaValue.valueOf(e.message ?: "请求参数错误")) }
            LuaValue.NONE
        }
        host.fn("connect") { connect(it.checkjstring(1), it.checktable(2), it.checkfunction(3)) }
    }

    private fun requestBuilder(url: String, opts: LuaTable): Request.Builder {
        check(!closed) { "小程序已关闭" }
        val builder = Request.Builder().url(if (url.startsWith('/')) OLDCHAT_ORIGIN + url else url)
        opts.get("headers").opttable(null)?.let { headers ->
            for (key in headers.keys()) builder.header(key.tojstring(), headers.get(key).tojstring())
        }
        return builder
    }

    private fun request(opts: LuaTable, done: LuaValue) {
        val builder = requestBuilder(opts.get("url").checkjstring(), opts)
        val method = opts.get("method").optjstring("GET").uppercase()
        val form = opts.get("form").opttable(null)
        val raw = opts.get("body")
        val body = when {
            method == "GET" || method == "HEAD" -> null
            form != null -> FormBody.Builder().apply {
                for (k in form.keys()) add(k.tojstring(), form.get(k).tojstring())
            }.build()
            else -> {
                val bytes = if (raw.isnil()) byteArrayOf() else raw.checkstring().toInputStream().readBytes()
                val mime = if (opts.get("encoded").toboolean()) "application/json; charset=utf-8" else null
                bytes.toRequestBody(mime?.toMediaTypeOrNull())
            }
        }
        val timeout = opts.get("timeout").optlong(20000).coerceIn(1000L, 120000L)
        val call = client.newBuilder().followRedirects(opts.get("follow_redirects").optboolean(true))
            .callTimeout(timeout, MILLISECONDS).readTimeout(timeout, MILLISECONDS).build()
            .newCall(builder.method(method, body).build())
        check(client.dispatcher.queuedCallsCount() < 32) { "并发请求过多" }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = enqueue {
                done.call(LuaValue.NIL, LuaValue.valueOf(e.message ?: "网络错误"))
            }
            override fun onResponse(call: Call, response: Response) {
                try {
                    val bytes = response.use {
                        val source = it.body?.source() ?: return@use byteArrayOf()
                        if (source.request(16L * 1024 * 1024 + 1)) throw IOException("响应超过 16 MB")
                        source.readByteArray()
                    }
                    enqueue {
                        val headers = LuaTable()
                        for (key in response.headers.names()) headers.set(key.lowercase(), response.header(key).orEmpty())
                        val result = LuaTable().apply {
                            set("ok", LuaValue.valueOf(response.isSuccessful)); set("status", response.code)
                            set("headers", headers); set("body", LuaString.valueOf(bytes))
                        }
                        done.call(result, LuaValue.NIL)
                    }
                } catch (e: IOException) { onFailure(call, e) }
            }
        })
        if (closed) call.cancel()
    }

    private fun connect(url: String, opts: LuaTable, dispatch: LuaValue): LuaTable {
        check(sockets.size < 4) { "连接过多" }
        val ready = AtomicBoolean()
        val request = requestBuilder(url, opts).build()
        val socket = client.newBuilder().pingInterval(opts.get("ping_interval").optlong(0).coerceIn(0, 120000), MILLISECONDS)
            .readTimeout(0, MILLISECONDS).build().newWebSocket(request, object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    ready.set(true)
                    enqueue { dispatch.call(LuaValue.valueOf("on_open")) }
                }
                override fun onMessage(webSocket: WebSocket, text: String) = enqueue {
                    dispatch.call(LuaValue.valueOf("on_message"), LuaValue.valueOf(text))
                }
                override fun onMessage(webSocket: WebSocket, bytes: ByteString) = enqueue {
                    dispatch.call(LuaValue.valueOf("on_binary"), LuaString.valueOf(bytes.toByteArray()))
                }
                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null) }
                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    ready.set(false); sockets.remove(webSocket)
                    enqueue { dispatch.call(LuaValue.valueOf("on_close"), LuaValue.valueOf(code), LuaValue.valueOf(reason)) }
                }
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    ready.set(false); sockets.remove(webSocket)
                    enqueue { dispatch.call(LuaValue.valueOf("on_error"), LuaValue.valueOf(t.message ?: "连接失败")) }
                }
            })
        sockets.add(socket)
        if (closed) socket.cancel()
        return LuaTable().apply {
            fn("send") { LuaValue.valueOf(socket.send(it.checkjstring(1))) }
            fn("binary") { LuaValue.valueOf(socket.send(it.checkstring(1).toInputStream().readBytes().toByteString())) }
            fn("open") { LuaValue.valueOf(ready.get()) }
            fn("close") { ready.set(false); LuaValue.valueOf(socket.close(1000, null)) }
        }
    }
}
