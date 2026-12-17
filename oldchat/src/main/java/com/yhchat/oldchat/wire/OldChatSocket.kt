package com.yhchat.oldchat.wire

import com.yhchat.oldchat.RpcException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/** A null invalidation requests an authoritative refresh, including after every hello. */
class OldChatSocket {
    private val transport = OldChatTransport()
    private val client = OkHttpClient.Builder().followRedirects(false)
        .pingInterval(25, TimeUnit.SECONDS).build()
    private val sendLock = Any()
    private class Connection(val token: String, val noise: NoiseSession) {
        var socket: WebSocket? = null
        var ready = false
    }
    private var connection: Connection? = null

    /** Invalidate the account-bound sender immediately, before flow cancellation completes. */
    fun disconnect() = synchronized(sendLock) {
        connection?.socket?.cancel()
        connection = null
    }

    fun sendTyping(token: String, chat: Long): Boolean = synchronized(sendLock) {
        val current = connection ?: return@synchronized false
        if (current.token != token || !current.ready || chat <= 0 ||
            System.currentTimeMillis() >= current.noise.expiresAt) return@synchronized false
        val payload = JSONObject().put("type", "typing").put("chat_id", chat)
        current.socket?.send(current.noise.seal(payload.toString().encodeToByteArray()).toByteString()) == true
    }

    fun events(token: String, pts: Long = 0L): Flow<JSONObject> = callbackFlow<JSONObject> {
        val noise = transport.socketSession()
        ensureActive()
        val current = Connection(token, noise)
        synchronized(sendLock) { connection = current }
        val ready = CompletableDeferred<Unit>()
        val hello = JSONObject().put("type", "hello").put("token", token)
            .put("pts", pts.coerceAtLeast(0L)).put("foreground", true)
        val greeting = noise.seal(hello.toString().encodeToByteArray()).toByteString()
        val request = Request.Builder().url("$OLDCHAT_ORIGIN/v3/ws").build()
        val socket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                val sent = synchronized(sendLock) {
                    if (connection !== current) false else {
                        current.socket = webSocket
                        webSocket.send(greeting)
                    }
                }
                if (!sent) close(IOException("旧聊握手失败"))
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                try {
                    require(bytes.size <= 8 * 1024 * 1024)
                    val frame = JSONObject(noise.open(bytes.toByteArray()).decodeToString())
                    when (frame.optString("type")) {
                        "hello_ok" -> {
                            synchronized(sendLock) {
                                if (connection !== current) return
                                current.ready = true
                            }
                            ready.complete(Unit)
                        }
                        "error" -> throw RpcException(frame.optString("err"), "旧聊实时连接失败")
                        "upd", "msg", "msg_edit", "msg_delete", "chat", "typing", "presence", "presence_batch" -> Unit
                        else -> return
                    }
                    if (ready.isCompleted && trySend(frame).isFailure) close()
                } catch (e: Exception) {
                    close(e)
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { close(t) }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { close() }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { close() }
        })
        val heartbeat = launch {
            if (withTimeoutOrNull(12_000L) { ready.await() } == null) {
                close(IOException("旧聊握手超时"))
                return@launch
            }
            while (isActive) {
                delay(25_000L)
                val sent = synchronized(sendLock) {
                    connection === current && System.currentTimeMillis() < noise.expiresAt &&
                        socket.send(noise.seal("""{"type":"ping"}""".encodeToByteArray()).toByteString())
                }
                if (!sent) {
                    close()
                    break
                }
            }
        }
        awaitClose {
            synchronized(sendLock) { if (connection === current) connection = null }
            heartbeat.cancel()
            socket.cancel()
        }
    }.flowOn(Dispatchers.IO)
}
