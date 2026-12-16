package com.yhchat.oldchat.miniapp

import com.yhchat.canary.messaging.ChatProvider
import com.yhchat.oldchat.RpcException
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject

/** Dedicated native OAuth/cashier flow, based on MiniAppOAuthHelper/MiniAppPayHelper.
 * These four fixed RPCs are deliberately unavailable through oc.rpc.
 * Never expose Session.token or retry a confirm_order after an uncertain response.
 */
internal class MiniPlatformGrants(
    private val provider: ChatProvider,
    private val owner: String,
    private val pkgId: String,
    private val appName: String,
    private val checkOwner: () -> Unit,
    private val consent: suspend (String, String) -> Boolean
) {
    private suspend fun appInfo(params: JSONObject) = provider.access(owner).run { api, session ->
        checkOwner(); api.rpc.call("oauth.app_info", params, session.token)
    }
    private suspend fun issueGrant(params: JSONObject) = provider.access(owner).run { api, session ->
        checkOwner(); api.rpc.call("oauth.authorize", params, session.token)
    }
    private suspend fun prepareOrder(params: JSONObject) = provider.access(owner).run { api, session ->
        checkOwner(); api.rpc.call("pay.prepare", params, session.token)
    }
    private suspend fun confirmOrder(prepayId: String) = provider.access(owner).run { api, session ->
        checkOwner(); api.rpc.call("pay.confirm_order", JSONObject().put("prepay_id", prepayId), session.token)
    }

    suspend fun authorize(options: JSONObject): JSONObject {
        checkOwner()
        // The native consent only describes public profile; do not silently grant other scopes.
        options.opt("scope")?.takeUnless { it == JSONObject.NULL }?.let {
            if (it !is String || it.split(Regex("[ ,]+")).filter(String::isNotBlank).any { scope -> scope != "profile" }) {
                throw RpcException("UNSUPPORTED_SCOPE", "当前宿主仅支持 profile 公开身份授权")
            }
        }
        options.opt("scopes")?.takeUnless { it == JSONObject.NULL }?.let { raw ->
            val scopes = when (raw) {
                is JSONArray -> (0 until raw.length()).map { raw.opt(it) }
                is String -> raw.split(Regex("[ ,]+")).filter(String::isNotBlank)
                else -> throw RpcException("UNSUPPORTED_SCOPE", "scopes 必须是 profile 数组或字符串")
            }
            if (scopes.any { it != "profile" }) throw RpcException("UNSUPPORTED_SCOPE", "当前宿主仅支持 profile 公开身份授权")
        }
        var client = options.optString("client_id").trim()
        var name = appName
        val query = JSONObject().put("app_id", pkgId).put("app_name", appName)
        if (client.isNotEmpty()) query.put("client_id", client)
        try {
            val info = appInfo(query)
            name = info.optString("app_name").ifBlank { appName }
            client = info.optString("client_id").ifBlank { client }
        } catch (e: CancellationException) { throw e }
        catch (e: RpcException) {
            if (e.code == "UNAUTHORIZED") throw e
            if (e.code.startsWith("HTTP_") || e.code in setOf("SESSION_REQUIRED", "FRAME_LIMIT", "NETWORK")) {
                throw RpcException("NETWORK", e.message ?: "网络请求失败")
            }
            if (client.isNotBlank()) throw RpcException("INVALID_CLIENT", e.message ?: "无效的 client_id")
        }
        // Unlike the original helper, a network exception is surfaced, never silently ignored.
        checkOwner()
        val approved = consent("旧聊开放授权", "「${name.take(240)}」申请获取以下权限：\n\n读取公开身份资料（OpenID、UID、昵称、头像、称号）。\n\n应用：$pkgId\n独立身份令牌不能读取聊天记录、好友或群聊信息。")
        checkOwner()
        if (!approved) throw RpcException("USER_DENIED", "用户拒绝授权")
        val request = JSONObject().put("app_id", pkgId).put("app_name", name)
        if (client.isNotBlank()) request.put("client_id", client)
        if (options.has("scopes")) request.put("scopes", options.opt("scopes"))
        if (options.has("scope")) request.put("scope", options.optString("scope", "profile"))
        val grant = try { issueGrant(request) }
        catch (e: RpcException) {
            if (e.code == "UNAUTHORIZED") throw e
            throw RpcException("OAUTH_FAILED", e.message ?: "授权失败")
        }
        checkOwner()
        if (options.has("state")) grant.put("state", options.optString("state", ""))
        return grant
    }

    suspend fun pay(options: JSONObject): JSONObject {
        checkOwner()
        val prepay = options.optString("prepay_id").trim()
        val request = if (prepay.isNotBlank()) JSONObject().put("prepay_id", prepay) else {
            val amount = exactPositive(options.opt("amount"), "金额")
            JSONObject().put("client_id", options.optString("client_id"))
                .put("app_id", pkgId).put("app_name", appName)
                .put("out_trade_no", options.optString("out_trade_no"))
                .put("to_uid", options.optLong("to_uid", 0L)).put("amount", amount)
                .put("title", options.optString("title")).put("attach", options.optString("attach"))
        }
        val prepared = try { prepareOrder(request) }
        catch (e: RpcException) {
            if (e.code == "UNAUTHORIZED") throw e
            throw RpcException("ORDER_ERROR", e.message ?: "获取订单失败")
        }
        checkOwner()
        val order = prepared.optJSONObject("order") ?: throw RpcException("ORDER_ERROR", "订单数据无效")
        when (order.optString("status", "pending")) {
            "paid" -> return order
            "expired" -> throw RpcException("ORDER_EXPIRED", "支付订单已过期，请重新发起")
            "pending" -> Unit
            else -> throw RpcException("ORDER_ERROR", "订单状态不可支付")
        }
        val id = order.optString("prepay_id").trim().takeIf { it.isNotBlank() }
            ?: throw RpcException("ORDER_ERROR", "订单缺少 prepay_id")
        val amount = exactPositive(order.opt("amount"), "服务器订单金额")
        val coinsValue = prepared.opt("my_coins") as? Number ?: throw RpcException("ORDER_ERROR", "余额数据无效")
        val coins = coinsValue.toLong()
        if (coins < 0 || coinsValue.toDouble() != coins.toDouble()) throw RpcException("ORDER_ERROR", "余额数据无效")
        val message = "商品：${order.optString("title", "商品购买").take(400)}\n商户：${order.optString("app_name", appName).take(240)}\n收款：${order.optString("payee_name", "开发者").take(240)}\n应付金额：$amount 旧币\n当前余额：$coins 旧币\n商户单号：${order.optString("out_trade_no").take(240)}\n\n确认支付 $amount 旧币"
        if (coins < amount) {
            consent("旧币收银台 · 余额不足", "$message\n\n余额不足，无法完成本次支付。")
            throw RpcException("INSUFFICIENT_COINS", "旧币余额不足")
        }
        val approved = consent("旧币收银台", message)
        checkOwner()
        if (!approved) throw RpcException("USER_CANCELLED", "用户取消支付")
        // Only the immutable server prepay_id is submitted after user consent.
        val result = try { confirmOrder(id) }
        catch (e: RpcException) {
            if (e.code == "UNAUTHORIZED") throw e
            throw RpcException("PAY_FAILED", e.message ?: "支付失败")
        }
        checkOwner()
        val paid = result.optJSONObject("order") ?: throw RpcException("PAY_FAILED", "支付结果不完整，请用原 prepay_id 查单")
        if (paid.optString("prepay_id") != id || paid.optString("status") != "paid") {
            throw RpcException("PAY_FAILED", "支付状态尚未确认，请用原 prepay_id 查单")
        }
        return paid.put("ok", true).put("balance", result.optLong("balance", 0L))
    }

    private fun exactPositive(value: Any?, label: String): Long {
        val number = value as? Number ?: throw RpcException("BAD_PARAMS", "$label 必须是整数")
        val amount = number.toLong()
        if (amount !in 1..10_000_000L || number.toDouble() != amount.toDouble()) throw RpcException("BAD_PARAMS", "$label 必须是 1 至 10000000 的整数")
        return amount
    }
}
