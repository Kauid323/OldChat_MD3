package com.yhchat.oldchat.api

import org.json.JSONObject

/** Wire type 7. id is internal; ncuid is a public account code, even when numeric. */
data class ContactCard(
    val kind: String, val id: String, val ncuid: String, val name: String, val avatar: String,
    val subtitle: String, val memberCount: Int, val joinApproval: Boolean, val sharerName: String,
    val inviteId: Long, val inviterName: String, val inviteeId: String, val inviteeName: String, val status: Int
) {
    val isGroup get() = kind == "group" || kind == "group_invite"
    val isInvite get() = kind == "group_invite"
    val displayName get() = name.ifBlank { if (isGroup) "群聊" else "用户" }
    val label get() = when {
        isInvite -> when (status) { 1 -> "群聊邀请 · 已同意"; 2 -> "群聊邀请 · 已拒绝"; else -> "群聊邀请 · 待确认" }
        isGroup -> "群名片" + if (memberCount > 0) " · ${memberCount}人" else ""
        else -> "个人名片"
    }
    val description get() = when {
        isInvite -> "${inviterName.ifBlank { "好友" }} 邀请 ${inviteeName.ifBlank { "对方" }} 加入群聊"
        isGroup -> if (joinApproval) "加入需群主或管理员审核" else "点击查看并加入"
        else -> subtitle.ifBlank { ncuid.takeIf { it.isNotBlank() }?.let { "UID $it" } ?: "点击查看主页" }
    }
    val preview get() = "[${if (isInvite) "群聊邀请" else if (isGroup) "群名片" else "名片"}] $displayName"

    internal fun body(): String = JSONObject().put("card", JSONObject()
        .put("kind", kind).put("id", id).put("ncuid", ncuid).put("name", name).put("avatar", avatar)
        .put("subtitle", subtitle).put("member_count", memberCount).put("join_approval", joinApproval)
        .put("sharer_name", sharerName).put("invite_id", inviteId).put("inviter_name", inviterName)
        .put("invitee_id", inviteeId).put("invitee_name", inviteeName).put("status", status)).toString()
}

internal fun parseContactCard(body: String): ContactCard? {
    val row = body.cardObject()?.optJSONObject("card") ?: return null
    val id = row.identifier("id")
    val code = row.identifier("ncuid")
    if (id.isBlank() && code.isBlank()) return null
    val kind = row.text("kind").trim().takeIf { it == "group" || it == "group_invite" } ?: "user"
    return ContactCard(kind, id, code, row.text("name").trim(), row.text("avatar").trim(),
        row.text("subtitle").trim(), row.optInt("member_count").coerceAtLeast(0), row.optBoolean("join_approval"),
        row.text("sharer_name").trim(), row.identifier("invite_id").toLongOrNull()?.coerceAtLeast(0) ?: 0,
        row.text("inviter_name").trim(), row.identifier("invitee_id"), row.text("invitee_name").trim(), row.optInt("status"))
}

fun Message.contactCard(): ContactCard? = if (deleted || type != 7) null else parseContactCard(body)

/** Wire type 5: packet_id is an opaque identifier, not a chat/message sequence. */
data class RedPacketCard(val packetId: String, val title: String)

/** Wire type 8: the body contains a nested miniapp object. Keep query JSON lossless. */
data class MiniAppCard(
    val appId: String, val storeId: Long, val name: String, val icon: String,
    val author: String, val version: Int, val versionName: String, val page: String,
    val queryJson: String, val title: String, val description: String, val image: String,
    val sharerUid: String, val sharerName: String
) {
    val displayTitle get() = title.ifBlank { name }.ifBlank { appId }
    val label get() = if (name.isBlank()) "小程序" else "小程序 · $name"

    fun launch(chatType: Int, chatId: String, senderUid: String): JSONObject = JSONObject()
        .put("scene", "card").put("page", page).put("query", JSONObject(queryJson))
        .put("from", JSONObject().put("chat_type", if (chatType == 2) "group" else "direct")
            .put("chat_id", chatId).put("sender_uid", senderUid).put("sender_name", sharerName))

    /** Moment cards identify the source as chat_type "moment" and the moment id as chat_id. */
    fun launchFromMoment(momentId: Long, authorUid: String, authorName: String): JSONObject = JSONObject()
        .put("scene", "card").put("page", page).put("query", JSONObject(queryJson))
        .put("from", JSONObject().put("chat_type", "moment")
            .put("chat_id", momentId.toString()).put("sender_uid", authorUid)
            .put("sender_name", sharerName.ifBlank { authorName }))
}

private fun String.cardObject(): JSONObject? = if (!trimStart().startsWith('{')) null
    else try { JSONObject(this) } catch (_: org.json.JSONException) { null }

private fun JSONObject.identifier(key: String): String = when (val value = opt(key)) {
    is String -> value.trim()
    is Int, is Long -> value.toString()
    else -> ""
}

fun Message.redPacketCard(): RedPacketCard? {
    if (deleted || type != 5) return null
    val row = body.cardObject() ?: return null
    val id = row.identifier("packet_id").takeIf { it.isNotBlank() } ?: return null
    return RedPacketCard(id, row.text("text").trim().ifBlank { "恭喜发财，大吉大利" })
}

fun Message.miniAppCard(): MiniAppCard? {
    if (deleted || type != 8) return null
    val row = body.cardObject()?.optJSONObject("miniapp") ?: return null
    return parseMiniAppCard(row)
}

/** Shared by wire type 8 messages and `miniapp` fields embedded in moments. */
internal fun parseMiniAppCard(row: JSONObject): MiniAppCard? {
    val id = row.text("app_id").trim().takeIf { it.isNotBlank() } ?: return null
    // Preserve malformed/unknown payloads as original text rather than launching with discarded parameters.
    if (row.has("query") && !row.isNull("query") && row.optJSONObject("query") == null) return null
    return MiniAppCard(id, row.identifier("store_id").toLongOrNull()?.coerceAtLeast(0) ?: 0,
        row.text("name").trim(), row.text("icon").trim(), row.text("author").trim(),
        row.identifier("version").toIntOrNull()?.coerceAtLeast(0) ?: 0, row.text("version_name"), row.text("page").trim(),
        (row.optJSONObject("query") ?: JSONObject()).toString(), row.text("title").trim(),
        row.text("desc").trim(), row.text("image").trim(), row.identifier("sharer_uid"), row.text("sharer_name").trim())
}

data class RedPacketClaim(val uid: String, val name: String, val avatar: String, val amount: Long, val createdMs: Long)
data class RedPacketDetail(
    val title: String, val creatorUid: String, val creatorName: String,
    val totalAmount: Long?, val totalCount: Long?, val remainingAmount: Long?, val remainingCount: Long?,
    val status: String, val myClaimAmount: Long?, val canClaim: Boolean, val claims: List<RedPacketClaim>
) {
    val statusLabel get() = when {
        myClaimAmount != null && myClaimAmount > 0 -> "已领取"
        status.equals("expired", true) -> "已过期"
        status.equals("done", true) || remainingCount == 0L -> "已领完"
        canClaim -> "待领取"
        else -> "暂不可领取"
    }
}

// Integer coin balances must not pass through floating point (which can silently round IDs/amounts).
private fun JSONObject.coin(key: String): Long? = identifier(key).toLongOrNull()?.takeIf { it >= 0 }

internal suspend fun OldAccess.redPacketDetail(packetId: String): RedPacketDetail = run { api, s ->
    require(packetId.isNotBlank()) { "缺少红包编号" }
    val row = api.rpc.call("redpacket.detail", JSONObject().put("packet_id", packetId), s.token)
    require(listOf("status", "can_claim", "total_count", "claims").any(row::has)) { "红包详情响应不完整" }
    RedPacketDetail(row.text("title").ifBlank { "恭喜发财，大吉大利" }, row.identifier("creator_uid"),
        row.text("creator_name"), row.coin("total_amount"), row.coin("total_count"),
        row.coin("remaining_amount"), row.coin("remaining_count"), row.text("status"),
        row.coin("my_claim_amount"), row.optBoolean("can_claim", false), row.rows("claims").mapNotNull { claim ->
            val amount = claim.coin("amount") ?: return@mapNotNull null
            val time = claim.coin("created_at_ms") ?: claim.coin("created_ms") ?: claim.coin("created_at")?.let {
                if (it in 1..9_999_999_999L) it * 1000L else it
            } ?: 0L
            val uid = claim.identifier("uid")
            RedPacketClaim(uid, claim.text("display_name").ifBlank { uid }, claim.text("avatar_url"), amount, time)
        })
}

/** Called exactly once per user action; callers refresh detail after either success or an uncertain response. */
internal suspend fun OldAccess.claimRedPacket(packetId: String): Long? = run { api, s ->
    require(packetId.isNotBlank()) { "缺少红包编号" }
    api.rpc.call("redpacket.claim", JSONObject().put("packet_id", packetId), s.token).coin("amount")
}

internal suspend fun OldAccess.miniAppEntry(appId: String): Entry = run { api, s ->
    val item = api.rpc.call("miniapp.get", JSONObject().put("app_id", appId), s.token).optJSONObject("item")
        ?: error("小程序已下架或不存在")
    require(item.text("app_id") == appId && item.optLong("id") > 0) { "小程序商店响应不匹配" }
    Entry(item.getLong("id").toString(), item.text("name").ifBlank { appId }, null, item)
}
