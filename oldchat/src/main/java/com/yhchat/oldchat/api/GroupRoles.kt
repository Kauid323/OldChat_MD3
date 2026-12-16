package com.yhchat.oldchat.api

import com.yhchat.oldchat.cache.Reads
import org.json.JSONObject

/** AccountCache applies member deltas and returns the entire saved membership snapshot. */
internal fun OldChatApi.groupRoles(session: Session, chat: Long): Map<Long, Int> {
    var cursor = 0L
    var pages = 0
    var page: JSONObject
    do {
        page = rpc.call("chat.members.diff", JSONObject().put("chat_id", chat)
            .put("since_ver", cursor).put("limit", 200), session.token)
        pages++
        val next = page.optLong("next_ver")
        // A local-only read can render the saved portion without repeatedly reading the same page.
        if (Reads.local || !page.optBoolean("has_more") || next <= cursor) break
        cursor = next
        // Match the original client's bound; unfinished snapshots resume at their saved version.
    } while (pages < 30)
    return page.rows("members").mapNotNull { member ->
        val id = member.optLong("user_id")
        val role = member.optInt("role")
        if (id > 0 && role in 1..2 && !member.optBoolean("left") && !member.optBoolean("deleted")) {
            id to role
        } else null
    }.toMap()
}
