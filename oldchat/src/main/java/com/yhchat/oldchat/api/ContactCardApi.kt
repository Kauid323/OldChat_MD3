package com.yhchat.oldchat.api

import org.json.JSONObject

internal suspend fun OldAccess.contactCardUser(card: ContactCard): Long = run { api, session ->
    require(!card.isGroup)
    val id = card.id.toLongOrNull()?.takeIf { it > 0 }
    val params = JSONObject().apply {
        when {
            id != null -> put("user_id", id)
            card.ncuid.isNotBlank() -> put("uid_code", card.ncuid)
            else -> put("q", card.id)
        }
    }
    val result = api.rpc.call("users.profile", params, session.token)
    val user = result.optJSONObject("user") ?: result
    val resolved = user.optLong("user_id", user.optLong("uid"))
    require(resolved > 0 && (id == null || resolved == id)) { "名片资料不存在或响应不匹配" }
    resolved
}

internal data class ContactGroupPreview(
    val id: Long, val name: String, val avatar: String, val memberCount: Int, val approval: Boolean,
    val member: Boolean, val pending: Boolean, val dissolved: Boolean
)

internal suspend fun OldAccess.contactGroupPreview(card: ContactCard): ContactGroupPreview = run { api, session ->
    val id = card.id.toLongOrNull()?.takeIf { card.isGroup && it > 0 } ?: error("群名片缺少有效群号")
    val row = api.rpc.call("chats.preview", JSONObject().put("chat_id", id), session.token)
    require(row.optLong("chat_id", id) == id && listOf("name", "is_member", "dissolved").any(row::has)) {
        "群资料不存在或响应不匹配"
    }
    val avatar = row.avatarRef().ifBlank { card.avatar }
    ContactGroupPreview(id, row.text("name").ifBlank { card.displayName }, api.avatars(session, listOf(avatar))[avatar].orEmpty(),
        row.optInt("member_count").coerceAtLeast(0), row.optBoolean("join_approval"), row.optBoolean("is_member"),
        row.optBoolean("join_pending"), row.optBoolean("dissolved"))
}

internal suspend fun OldAccess.respondContactInvite(card: ContactCard, accept: Boolean): Long = run { api, session ->
    require(card.isInvite && card.inviteId > 0 && card.status == 0 && card.inviteeId == session.userId.toString()) {
        "这份邀请不能由当前账号处理"
    }
    val result = api.rpc.call("chats.invites.respond", JSONObject().put("invite_id", card.inviteId).put("accept", accept), session.token)
    result.optLong("chat_id").takeIf { it > 0 } ?: card.id.toLongOrNull()?.takeIf { it > 0 } ?: 0L
}
