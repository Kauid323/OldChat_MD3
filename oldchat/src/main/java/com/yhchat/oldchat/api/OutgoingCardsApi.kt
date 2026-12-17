package com.yhchat.oldchat.api

import com.yhchat.oldchat.cache.Reads
import org.json.JSONObject
import java.security.SecureRandom

internal data class OutgoingCard(val kind: String, val id: Long, val name: String, val avatar: String, val code: String = "", val mine: Boolean = false) {
    val key get() = "$kind:$id"
    val label get() = if (kind == "group") "群名片" else if (mine) "我的名片" else "个人名片"
}

/** Validate both the canonical account prefix and numeric destination before any write. */
private fun Session.cardDestination(chat: String, type: Int): Long {
    require(type == 1 || type == 2) { "暂不支持在此会话发送" }
    val id = chat.substringAfterLast(':').toLongOrNull()?.takeIf { it > 0 } ?: error("会话编号无效")
    require(chat == "oldchat:$userId:$id") { "会话不属于当前账号" }
    return id
}

internal suspend fun OldAccess.redPacketBalance(): Long? = Reads.strictRefresh {
    run { api, session ->
        val row = api.rpc.call("users.me", JSONObject(), session.token)
        val value = row.opt("coin_balance") ?: row.optJSONObject("user")?.opt("coin_balance")
        when (value) { is Int, is Long, is String -> value.toString().toLongOrNull()?.takeIf { it >= 0 }; else -> null }
    }
}

/** redpacket.send itself creates the chat message; do not follow it with messages.send. */
internal suspend fun OldAccess.sendNewRedPacket(chat: String, type: Int, amount: Long, count: Int, title: String) = run { api, session ->
    val id = session.cardDestination(chat, type)
    require(amount in 1..Int.MAX_VALUE.toLong()) { "请输入有效的整数旧币数量" }
    require(count > 0 && (type == 2 || count == 1)) { "红包个数无效" }
    api.rpc.call("redpacket.send", JSONObject().put("chat_id", id).put("title", title.trim())
        .put("total_amount", amount).put("total_count", if (type == 2) count else 1), session.token)
    Unit
}

internal suspend fun OldAccess.outgoingCards(chat: String, type: Int): List<OutgoingCard> = Reads.strictRefresh {
    run { api, session ->
        val target = session.cardDestination(chat, type)
        val dialogs = api.dialogs(session)
        val peer = dialogs.firstOrNull { it.id == target && !it.group }?.peer ?: 0L
        val meResult = api.rpc.call("users.me", JSONObject(), session.token)
        val me = meResult.optJSONObject("user") ?: meResult
        val own = OutgoingCard("user", session.userId, me.name().ifBlank { session.name }, me.avatarRef(),
            me.text("uid_code").ifBlank { me.text("ncuid") }, true)
        val friends = api.friends(session).filterNot { type == 1 && it.id == peer }
            .map { OutgoingCard("user", it.id, it.name, it.avatar) }
        val groups = dialogs.filter { it.group && !(type == 2 && it.id == target) }
            .map { OutgoingCard("group", it.id, it.title, it.avatar) }
        val cards = (listOf(own) + friends + groups).distinctBy { it.key }
        val urls = api.avatars(session, cards.map { it.avatar })
        cards.map { it.copy(avatar = urls[it.avatar].orEmpty()) }
    }
}

internal fun outgoingCardRandomId(): Long = (SecureRandom().nextLong() and Long.MAX_VALUE).coerceAtLeast(1L)

/** Only identifiers are sent. The server builds current profile/group display fields. */
internal suspend fun OldAccess.sendNewContactCard(chat: String, type: Int, card: OutgoingCard, randomId: Long) = run { api, session ->
    val destination = session.cardDestination(chat, type)
    require(card.kind in setOf("user", "group") && card.id > 0 && randomId > 0) { "名片信息不完整" }
    val value = JSONObject().put("kind", card.kind).put("id", card.id.toString())
    if (card.code.isNotBlank()) value.put("ncuid", card.code)
    api.rpc.call("messages.send", JSONObject().put("chat_id", destination).put("random_id", randomId)
        .put("type", 7).put("body", JSONObject().put("card", value).toString()), session.token)
    Unit
}
