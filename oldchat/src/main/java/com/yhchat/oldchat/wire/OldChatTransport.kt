package com.yhchat.oldchat.wire

import com.yhchat.oldchat.Rpc
import com.yhchat.oldchat.RpcException
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

internal const val OLDCHAT_ORIGIN = "http://39.106.204.155"
private const val ENDPOINT = "$OLDCHAT_ORIGIN/v3/rpc"
private const val MAX_FRAME = 8L * 1024 * 1024

class OldChatTransport : Rpc {
    private val client = OkHttpClient.Builder()
        .followRedirects(false).retryOnConnectionFailure(false)
        .callTimeout(35, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()
    private class Channel {
        var session: NoiseSession? = null
        var nextId = 0L
    }
    private val foreground = Channel()
    private val latest = Channel()
    private val history = Array(2) { Channel() }

    override fun call(method: String, params: JSONObject, token: String?): JSONObject =
        call(if (method == "messages.getHistory") latest else foreground, method, params, token)

    internal fun history(worker: Int, params: JSONObject, token: String?): JSONObject =
        call(history[worker], "messages.getHistory", params, token)

    // A channel owns its Noise keys and nonce counter. Keep the complete exchange
    // serialized within it; different channels never share a NoiseSession.
    private fun call(channel: Channel, method: String, params: JSONObject, token: String?): JSONObject = synchronized(channel) {
        val id = ++channel.nextId
        val call = JSONObject().put("id", id).put("m", method).put("p", params)
        val payload = JSONObject().put("token", token).put("calls", JSONArray().put(call)).toString().toByteArray()
        // Retry only an explicitly expired transport session, never an ambiguous send.
        repeat(2) { attempt ->
            val current = channel.session?.takeIf { it.expiresAt > System.currentTimeMillis() + 5000 }
                ?: NoiseSession.connect(::post).also { channel.session = it }
            try {
                val response = current.open(post(current.seal(payload)))
                return@synchronized decodeResult(id, JSONObject(response.decodeToString()))
            } catch (error: RpcException) {
                if (error.code != "SESSION_REQUIRED" || attempt != 0) throw error
                channel.session = null
            }
        }
        error("unreachable")
    }

    // Keep WebSocket counters and session expiry independent from serialized RPC calls.
    internal fun socketSession() = NoiseSession.connect(::post)

    private fun post(frame: ByteArray): ByteArray {
        val request = Request.Builder().url(ENDPOINT)
            .post(frame.toRequestBody("application/octet-stream".toMediaType())).build()
        return client.newCall(request).execute().use { response ->
            if (response.code == 429) throw RpcException("FLOOD_WAIT", "操作过于频繁，请稍后重试")
            if (!response.isSuccessful) {
                if (response.code in setOf(401, 403) && response.peekBody(256).string().contains("SESSION_REQUIRED")) {
                    throw RpcException("SESSION_REQUIRED", "旧聊加密会话已过期")
                }
                throw RpcException("HTTP_${response.code}", "旧聊服务器返回 HTTP ${response.code}")
            }
            val source = checkNotNull(response.body).source()
            if (source.request(MAX_FRAME + 1)) throw RpcException("FRAME_LIMIT", "旧聊响应过大")
            source.readByteArray()
        }
    }
}

internal fun decodeResult(id: Long, response: JSONObject): JSONObject {
    val results = response.getJSONArray("results")
    for (index in 0 until results.length()) {
        val result = results.getJSONObject(index)
        if (result.optLong("id") != id) continue
        if (result.getBoolean("ok")) return result.optJSONObject("r") ?: JSONObject()
        val code = result.optString("err", "RPC_ERROR")
        val message = when {
            code.startsWith("FLOOD_WAIT_") -> "操作过于频繁，${code.removePrefix("FLOOD_WAIT_")} 秒后再试"
            code == "INVALID_CREDENTIALS" -> "旧聊账号或密码错误"
            code == "UNAUTHORIZED" -> "旧聊登录已失效，请重新登录"
            code == "GROUP_MUTED" -> "群聊已开启全员禁言"
            code == "NOT_FRIEND" -> "请先添加对方为好友"
            code == "ACCOUNT_BANNED" -> "旧聊账号已被封禁"
            code == "USER_EXISTS" -> "该用户名已被注册"
            code == "INVALID_USERNAME" -> "用户名需为 2~32 位且不能包含空格"
            code == "INVALID_PASSWORD" -> "密码长度需为 6~128 位"
            code == "INVALID_NICKNAME" -> "昵称不能为空"
            code == "USER_NOT_FOUND" -> "未找到该用户"
            code == "EMAIL_EXISTS" -> "该邮箱已被注册或绑定"
            code == "EMAIL_NOT_FOUND" -> "该邮箱尚未绑定任何账号"
            code == "INVALID_EMAIL" -> "请输入有效的邮箱地址"
            code == "EMAIL_DOMAIN_NOT_ALLOWED" -> "仅支持 QQ / Gmail 邮箱"
            code == "EMAIL_NOT_BOUND" -> "当前账号尚未绑定邮箱，请先绑定邮箱"
            code == "INVALID_EMAIL_CODE" -> "邮箱验证码无效或已过期"
            code == "EMAIL_REQUIRED" -> "注册需要填写邮箱"
            code == "CODE_TOO_FREQUENT" -> "验证码发送过于频繁，请稍后再试"
            code == "EMAIL_SEND_FAILED" -> "验证码发送失败，请稍后重试"
            code == "EMAIL_NOT_CONFIGURED" -> "服务器暂未开放邮箱功能"
            else -> result.optString("msg").ifBlank { "旧聊请求失败（$code）" }
        }
        throw RpcException(code, message)
    }
    throw RpcException("MISSING_RESULT", "未收到对应的旧聊响应")
}
