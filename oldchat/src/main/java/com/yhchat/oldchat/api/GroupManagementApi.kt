package com.yhchat.oldchat.api

import com.yhchat.oldchat.cache.Reads
import org.json.JSONArray
import org.json.JSONObject

/** All requests retain the account binding and before/after IO checks of OldAccess. */
internal suspend fun OldAccess.groupInviteCandidates(chat: Long): List<Friend> = Reads.strictRefresh {
    val friends = run { api, session -> api.friends(session) }
    var cursor = 0L
    var pageCount = 0
    var memberIds: Set<Long>
    while (true) {
        val page = call("chat.members.diff", JSONObject().put("chat_id", chat)
            .put("since_ver", cursor).put("limit", 200))
        // AccountCache returns the entire merged snapshot, including removals.
        memberIds = page.rows("members").filterNot { it.optBoolean("left") || it.optBoolean("deleted") }
            .map { it.optLong("user_id") }.toSet()
        if (!page.optBoolean("has_more")) break
        val next = page.optLong("next_ver")
        check(next > cursor || (page.optBoolean("reset") && next > 0 && next != cursor)) {
            "群成员分页未前进，请重新加载好友列表"
        }
        cursor = next
        check(++pageCount < 100) { "群成员尚未加载完成，请重试" }
    }
    val candidates = friends.filterNot { it.id in memberIds }
    val urls = run { api, session -> api.avatars(session, candidates.map { it.avatar }) }
    candidates.map { it.copy(avatar = urls[it.avatar].orEmpty()) }.sortedBy { it.name.lowercase() }
}

internal suspend fun OldAccess.inviteGroupFriends(chat: Long, ids: Set<Long>): JSONObject {
    require(ids.isNotEmpty() && ids.all { it > 0 }) { "请选择好友" }
    return call("chats.invite", JSONObject().put("chat_id", chat).put("user_ids", JSONArray(ids.toList())))
}

internal data class GroupJoinRequest(
    val id: Long, val user: Long, val name: String, val avatar: String, val reason: String, val createdAt: Long
)

internal suspend fun OldAccess.groupJoinRequests(chat: Long): List<GroupJoinRequest> = Reads.strictRefresh {
    val result = call("chats.joinRequests", JSONObject().put("chat_id", chat))
    val rows = result.rows("requests")
    val urls = run { api, session -> api.avatars(session, rows.map { it.avatarRef() }) }
    rows.mapNotNull { row ->
        val id = row.optLong("request_id").takeIf { it > 0 } ?: return@mapNotNull null
        GroupJoinRequest(id, row.optLong("user_id"), row.name().ifBlank { row.text("user_id") },
            urls[row.avatarRef()].orEmpty(), row.text("reason"), row.optLong("created_at"))
    }.distinctBy { it.id }
}

internal suspend fun OldAccess.reviewGroupJoinRequest(request: Long, accept: Boolean) {
    require(request > 0)
    call("chats.reviewJoinRequest", JSONObject().put("request_id", request).put("accept", accept))
}
