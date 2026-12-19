package com.yhchat.oldchat.api

import org.json.JSONObject

internal data class FriendRequestNotice(
    val id: Long, val userId: Long, val name: String, val code: String,
    val avatar: String, val title: String, val titleColor: String
)

internal data class MomentNotice(
    val id: Long, val momentId: Long, val kind: String, val actorId: Long,
    val name: String, val avatar: String, val title: String, val titleColor: String,
    val snippet: String, val preview: String, val thumbnail: String,
    val timeMs: Long, val read: Boolean, val deleted: Boolean
)

internal data class MomentNoticePage(val items: List<MomentNotice>, val more: Boolean, val unread: Int)

internal suspend fun OldAccess.friendRequestNoticeCount(): Int = call("friends.requests").rows("requests")
    .count { it.optInt("status") == 0 && it.optLong("id") > 0 }

internal suspend fun OldAccess.friendRequestNotices(): List<FriendRequestNotice> = run { api, session ->
    val rows = api.rpc.call("friends.requests", JSONObject(), session.token).rows("requests")
        .filter { it.optInt("status") == 0 }
    val refs = rows.map { it.optJSONObject("from_user")?.avatarRef().orEmpty().ifBlank { it.avatarRef() } }
    val urls = api.avatars(session, refs)
    rows.mapIndexedNotNull { index, row ->
        val id = row.optLong("id").takeIf { it > 0 } ?: return@mapIndexedNotNull null
        val user = row.optJSONObject("from_user")
        val uid = user?.optLong("user_id")?.takeIf { it > 0 } ?: row.optLong("from_uid")
        FriendRequestNotice(id, uid,
            user?.name().orEmpty().ifBlank { row.text("from_display_name") }
                .ifBlank { row.text("from_username") }.ifBlank { uid.toString() },
            user?.text("uid_code").orEmpty().ifBlank { row.text("from_ncuid") }, urls[refs[index]].orEmpty(),
            user?.text("title").orEmpty().ifBlank { row.text("from_title") }, user?.text("title_color").orEmpty())
    }.distinctBy { it.id }
}

internal suspend fun OldAccess.respondToFriendRequest(id: Long, accept: Boolean) = run { api, session ->
    require(id > 0)
    api.rpc.call("friends.respond", JSONObject().put("request_id", id).put("accept", accept), session.token)
    session.friendSnapshot = null
    Unit
}

internal suspend fun OldAccess.momentNoticeUnread(): Int =
    call("moments.notifications.unread").optInt("unread_count").coerceAtLeast(0)

internal suspend fun OldAccess.momentNotices(before: Long = 0): MomentNoticePage = run { api, session ->
    val params = JSONObject().put("limit", 30)
    if (before > 0) params.put("before_id", before)
    val result = api.rpc.call("moments.notifications", params, session.token)
    val rows = result.rows("items").filter { it.optLong("id") > 0 && (before <= 0 || it.optLong("id") < before) }
    val refs = rows.flatMap { listOf(it.optJSONObject("actor")?.avatarRef().orEmpty(), it.text("moment_thumb")) }
    val urls = api.avatars(session, refs)
    val notices = rows.map { row ->
        val actor = row.optJSONObject("actor") ?: JSONObject()
        val time = row.optLong("created_at")
        MomentNotice(row.optLong("id"), row.optLong("moment_id"), row.text("kind"), actor.optLong("user_id"),
            actor.name().ifBlank { "用户" }, urls[actor.avatarRef()].orEmpty(), actor.text("title"), actor.text("title_color"),
            row.text("snippet"), row.text("moment_preview"), urls[row.text("moment_thumb")].orEmpty(),
            if (time in 1..9999999999L) time * 1000 else time, row.optBoolean("read", true), row.optBoolean("moment_deleted"))
    }.distinctBy { it.id }
    MomentNoticePage(notices, result.optBoolean("has_more"), result.optInt("unread_count").coerceAtLeast(0))
}

internal suspend fun OldAccess.readMomentNotices(upTo: Long): Int {
    require(upTo > 0)
    return call("moments.notifications.read", JSONObject().put("up_to_id", upTo))
        .optInt("unread_count").coerceAtLeast(0)
}

internal suspend fun OldAccess.notificationMoment(id: Long): Moment = run { api, session ->
    require(id > 0)
    val row = api.rpc.call("moments.get", JSONObject().put("moment_id", id), session.token).optJSONObject("moment")
        ?: error("动态不存在或无权查看")
    check(row.optLong("id") == id) { "动态不存在或已删除" }
    val author = row.optJSONObject("author") ?: row
    val comments = row.rows("comments").map { comment ->
        val from = comment.optJSONObject("author") ?: comment
        MomentComment(from.optLong("user_id"), from.name().ifBlank { comment.text("author_name") }.ifBlank { "用户" },
            comment.text("reply_to_name"), comment.text("body"))
    }
    val photos = row.optJSONArray("media_urls")
    val mediaIds = row.optJSONArray("media_ids")
    val images = if (photos != null && photos.length() > 0) List(photos.length()) { photos.optString(it) }
        else if (mediaIds != null) List(mediaIds.length()) { "ocmedia://pub/${mediaIds.optLong(it)}/orig" }
        else emptyList()
    val video = row.momentVideo()
    val authorName = author.name().ifBlank { "用户" }
    val miniApp = row.optJSONObject("miniapp")?.let { raw ->
        parseMiniAppCard(raw)?.let { app ->
            app.copy(
                sharerUid = app.sharerUid.ifBlank { author.optLong("user_id", row.optLong("user_id")).toString() },
                sharerName = app.sharerName.ifBlank { authorName }
            )
        }
    }
    val urls = api.avatars(session, images + author.avatarRef() + listOfNotNull(
        video?.url, video?.thumbnail, miniApp?.icon, miniApp?.image
    ))
    val time = row.optLong("created_at")
    Moment(id, author.optLong("user_id", row.optLong("user_id")), authorName,
        author.avatarRef(), row.text("body").ifBlank {
            when {
                row.has("video") -> "[视频]"
                miniApp != null -> "[小程序] ${miniApp.displayTitle}"
                row.has("miniapp") -> "[小程序]"
                else -> ""
            }
        }, images, if (time in 1..9999999999L) time * 1000 else time,
        row.optInt("visibility"), row.optBoolean("liked"), row.optInt("like_count"),
        row.optInt("comment_count", comments.size), comments, video, miniApp)
        .resolveMomentMedia(urls)
}

internal suspend fun OldAccess.findFriendUser(query: String): Long = run { api, session ->
    require(query.isNotBlank()) { "请输入账号或 UID" }
    // The original Add Friend path always looks up q, including all-numeric display accounts.
    val result = api.rpc.call("users.profile", JSONObject().put("q", query.trim()), session.token)
    val user = result.optJSONObject("user") ?: result
    user.optLong("user_id", user.optLong("uid")).takeIf { it > 0 } ?: error("未找到该用户")
}
