package com.yhchat.oldchat.cache

import com.yhchat.oldchat.Rpc
import com.yhchat.oldchat.RpcException
import com.yhchat.oldchat.api.rows
import java.io.IOException
import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal object Reads {
    enum class Mode { Local, Refresh }
    private val mode = ThreadLocal<Mode>()
    val local get() = mode.get() == Mode.Local
    val refresh get() = mode.get() == Mode.Refresh
    suspend fun <T> localOnly(block: suspend () -> T): T? = try {
        withContext(mode.asContextElement(Mode.Local)) { block() }
    } catch (_: Missing) { null }
    suspend fun <T> force(block: suspend () -> T): T = withContext(mode.asContextElement(Mode.Refresh)) { block() }
    class Missing : IOException("本地尚无记录")
}

internal const val ACCOUNT_TTL = 15 * 60_000L
internal fun rewardDay(time: Long) = (time + 8 * 3600_000L) / 86_400_000L

/** One instance per authenticated account. The transport already serializes RPC. Local-only
 * rendering must never wait behind an outstanding network call. Credentials stay in Session. */
internal class AccountCache(
    val store: LocalStore, private val network: Rpc, private val now: () -> Long = System::currentTimeMillis
) : Rpc {
    val resources = Resources(store)
    private val lock = Any()
    private val retryAfter = mutableMapOf<String, Long>()
    @Volatile var profileRevision = 0L
        private set
    private fun history(chat: Long) = Timeline(store, "history/$chat", chat)
    private fun feed(scope: String) = Timeline(store, "posts/$scope")
    private fun stamp(key: String) = "timestamps/$key"
    private fun mark(key: String) { store.save(stamp(key), JSONObject().put("time", now())) }
    private fun dirty(key: String) { store.remove(stamp(key)); retryAfter.remove(key) }
    private fun fresh(key: String, ttl: Long): Boolean {
        val time = store.read(stamp(key))?.optLong("time") ?: return false
        val current = now()
        if ((key == "me" || key == "me.scratch.status") && rewardDay(time) != rewardDay(current)) return false
        return current - time in 0 until ttl
    }

    private fun read(key: String, ttl: Long, saved: JSONObject?, force: Boolean = false, sync: () -> JSONObject): JSONObject {
        if (Reads.local) return saved ?: throw Reads.Missing()
        if (saved != null && !force && !Reads.refresh && (fresh(key, ttl) || (retryAfter[key] ?: 0L) > now())) return saved
        return try {
            sync().also { mark(key); retryAfter.remove(key) }
        } catch (e: IOException) {
            // Access revocation, invalid sessions and business errors must be surfaced.
            if (e is RpcException && !e.code.startsWith("HTTP_5") && e.code != "FLOOD_WAIT") throw e
            if (saved == null) throw e
            retryAfter[key] = now() + if (e is RpcException) 60_000L else 10_000L
            saved
        }
    }

    override fun call(method: String, params: JSONObject, token: String?): JSONObject {
        if (Reads.local) return dispatch(method, params, token)
        return synchronized(lock) { dispatch(method, params, token) }
    }

    private fun dispatch(method: String, p: JSONObject, token: String?): JSONObject {
        val chat = p.optLong("chat_id")
        fun remote(args: JSONObject = p): JSONObject {
            if (Reads.local) throw Reads.Missing()
            return network.call(method, args, token)
        }
        fun snapshot(key: String, ttl: Long) = read(key, ttl, store.read(key)) {
            remote().also { store.save(key, it) }
        }
        return when (method) {
            "dialogs.get" -> {
                val old = store.read("dialogs")
                read("dialogs", 12_000, old) {
                    val cursor = old?.optLong("_cursor") ?: 0L
                    val delta = remote(JSONObject(p.toString()).put("since_ms", cursor))
                    val merged = old?.rows("dialogs").orEmpty().associateByTo(linkedMapOf()) { it.optLong("chat_id") }
                    var next = cursor
                    for (row in delta.rows("dialogs")) {
                        val id = row.optLong("chat_id")
                        if (id <= 0) continue
                        next = maxOf(next, row.optLong("activity_ms"))
                        if (row.optBoolean("deleted") || row.optBoolean("left")) {
                            merged.remove(id)
                            revoke(id)
                        } else {
                            val prev = merged[id]
                            if (row.optLong("top_seq") > (prev?.optLong("top_seq") ?: 0L)) dirty("history/$id")
                            if (row.optInt("member_count") != prev?.optInt("member_count")) dirty("members/$id")
                            merged[id] = row
                        }
                    }
                    JSONObject().put("dialogs", JSONArray(merged.values)).put("_cursor", next).also {
                        if (old == null || delta.rows("dialogs").isNotEmpty()) store.save("dialogs", it)
                    }
                }
            }
            "chat.members.diff" -> {
                val key = "members/$chat"
                val old = store.read(key)
                val cursor = old?.optLong("next_ver") ?: 0L
                val more = p.optLong("since_ver") > 0 && old?.optBoolean("has_more") == true
                read(key, 120_000L, old, more) {
                    val delta = remote(JSONObject(p.toString()).put("since_ver", cursor))
                    val reset = delta.optBoolean("reset") || delta.optBoolean("full")
                    fun merge(field: String): MutableMap<Long, JSONObject> {
                        val prior = if (reset) emptyList() else old?.rows(field).orEmpty()
                        val rows = prior.associateByTo(linkedMapOf()) { it.optLong("user_id") }
                        for (row in delta.rows(field)) {
                            val id = row.optLong("user_id")
                            if (id <= 0) continue
                            if (row.optBoolean("left") || row.optBoolean("deleted")) rows.remove(id)
                            else rows[id] = row
                        }
                        return rows
                    }
                    val members = merge("members")
                    val users = merge("users").filterKeys { it in members }
                    val next = delta.optLong("next_ver", cursor)
                    JSONObject().put("members", JSONArray(members.values)).put("users", JSONArray(users.values))
                        .put("next_ver", if (reset) next else maxOf(cursor, next))
                        .put("has_more", delta.optBoolean("has_more") && (reset || next > cursor))
                        .also { store.save(key, it) }
                }
            }
            "messages.getHistory", "moments.feed", "moments.user" -> {
                val messages = method == "messages.getHistory"
                val timeline = if (messages) history(chat) else feed(if (method == "moments.user") "user-${p.getLong("user_id")}"
                    else if (p.optString("scope") == "friends") "friends" else "all")
                val before = p.optLong(if (messages) "anchor_seq" else "before_id")
                val limit = p.getInt("limit")
                val saved = timeline.page(before, limit)
                if (before > 0 && saved != null) {
                    if (messages || Reads.local || saved.optBoolean("_end") || timeline.rows(saved).size >= limit) return saved
                    val boundary = timeline.rows(saved).lastOrNull()?.optLong("id") ?: before
                    if (boundary < before) return read("${timeline.folder}/$boundary", 0, saved) {
                        timeline.put(boundary, remote(JSONObject(p.toString()).put("before_id", boundary)), limit)
                        timeline.page(before, limit) ?: saved
                    }
                }
                val key = timeline.folder
                read(key + if (before > 0) "/$before" else "", if (messages) 12_000 else 90_000, saved) {
                    var anchor = if (messages && before == 0L) timeline.max(saved) else 0L
                    if (anchor > 0) {
                        // Each page commits its own high-water mark. A disconnect resumes at the last committed row.
                        for (i in 0 until 10) {
                            val after = JSONObject(p.toString()).put("dir", "after").put("anchor_seq", anchor).put("limit", 100)
                            val delta = remote(after)
                            val next = timeline.max(delta)
                            if (next <= anchor) break
                            timeline.put(0, delta, limit, appendNew = true)
                            anchor = next
                            if (!delta.optBoolean("has_more", timeline.rows(delta).size >= 100)) break
                        }
                    } else {
                        val page = remote()
                        timeline.put(before, page, limit)
                    }
                    timeline.page(before, limit) ?: JSONObject()
                }
            }
            "messages.search" -> snapshot("queries/$chat/${digest(method + p)}", 300_000)
            "miniapp.store", "emoji.plaza" -> snapshot("catalog/$method/${digest(p.toString())}",
                if (p.optInt("offset") == 0) 600_000 else 86_400_000)
            "chats.discover" -> snapshot("discover/${digest(p.toString())}", 300_000)
            "messages.listFiles" -> {
                val before = p.optLong("before_seq")
                val key = "files/$chat/$before-${digest(method + p)}"
                snapshot(key, if (before == 0L) 300_000L else 86_400_000L)
            }
            "friends.list" -> snapshot("friends", 600_000)
            "users.profile" -> snapshot("profile/${p.getLong("user_id")}", 600_000)
            "users.me" -> snapshot("me", ACCOUNT_TTL)
            "chats.getInfo" -> snapshot("info/$chat", 120_000)
            "me.scratch.status" -> snapshot(method, ACCOUNT_TTL)
            "titles.catalog" -> snapshot(method, 180_000)
            "messages.read" -> {
                val seq = p.getLong("max_seq")
                val key = "read/$chat"
                if ((store.read(key)?.optLong("seq") ?: 0L) >= seq) return JSONObject()
                remote().also { afterWrite {
                    store.save(key, JSONObject().put("seq", seq))
                    dialog(chat) { if (it.optLong("top_seq") <= seq) it.put("unread", 0).put("mentions", 0) }
                } }
            }
            else -> remote().also { result -> afterWrite { changed(method, p, result) } }
        }
    }

    // A local I/O failure after the server committed must never turn into a duplicate send.
    private inline fun afterWrite(action: () -> Unit) {
        try { action() } catch (_: IOException) { } catch (_: org.json.JSONException) { }
    }

    private fun dialog(chat: Long, change: (JSONObject) -> Unit) {
        val old = store.read("dialogs") ?: return
        val row = old.rows("dialogs").firstOrNull { it.optLong("chat_id") == chat } ?: return
        change(row)
        store.save("dialogs", old)
    }

    private fun clearFolder(folder: String) { store.keys(folder).forEach { store.remove("$folder/$it") } }
    private fun newFile(chat: Long) {
        for (key in store.keys("files/$chat")) if (key.startsWith("0-")) dirty("files/$chat/$key")
    }
    private fun revoke(chat: Long) {
        store.remove("members/$chat")
        store.remove("info/$chat")
        clearFolder("history/$chat")
        clearFolder("queries/$chat")
        clearFolder("files/$chat")
        store.remove("read/$chat")
    }
    private fun scopes() = store.keys("timestamps/posts").toSet() + setOf("all", "friends", "user-${store.owner}")
    private fun changeMoment(method: String, p: JSONObject, result: JSONObject) {
        for (scope in scopes()) {
            if (method == "moments.create") { dirty("posts/$scope"); continue }
            feed(scope).change(p.optLong("moment_id")) { row ->
                when (method) {
                    "moments.like" -> {
                        val was = row.optBoolean("liked")
                        val liked = result.optBoolean("liked", !was)
                        val delta = if (was == liked) 0 else if (liked) 1 else -1
                        row.put("liked", liked).put("like_count", result.optInt("like_count", row.optInt("like_count") + delta).coerceAtLeast(0))
                    }
                    "moments.comment" -> {
                        val comments = row.optJSONArray("comments") ?: JSONArray()
                        row.put("comment_count", row.optInt("comment_count", comments.length()) + 1)
                        row.put("comments", comments.put(result.optJSONObject("comment") ?: JSONObject().put("user_id", store.owner)
                            .put("author_name", "我").put("body", p.optString("body"))))
                    }
                }
                method != "moments.delete"
            }
        }
    }
    private fun changed(method: String, p: JSONObject, result: JSONObject) {
        val chat = p.optLong("chat_id")
        if (method in setOf("chats.join", "chats.leave", "chats.dissolve")) {
            val pending = method == "chats.join" && result.optString("status").equals("pending", true)
            for (key in store.keys("discover")) {
                val page = store.read("discover/$key") ?: continue
                val item = page.rows("items").firstOrNull { it.optLong("chat_id") == chat } ?: continue
                item.put("is_member", method == "chats.join" && !pending).put("join_pending", pending)
                store.save("discover/$key", page)
            }
        }
        when {
            method.startsWith("moments.") -> changeMoment(method, p, result)
            method == "messages.send" -> {
                dirty("dialogs"); dirty("history/$chat"); clearFolder("queries/$chat")
                if (p.optInt("type") == 4) newFile(chat)
            }
            method == "messages.delete" -> edit(chat, p, true)
            method == "dialogs.setSettings" -> dialog(chat) { it.put("folded", p.optBoolean("folded")).put("muted", p.optBoolean("muted")) }
            method == "chats.leave" || method == "chats.dissolve" -> {
                val old = store.read("dialogs")
                if (old != null) store.save("dialogs", old.put("dialogs", JSONArray(old.rows("dialogs").filterNot { it.optLong("chat_id") == chat })))
                revoke(chat)
            }
            method.startsWith("chats.") -> {
                dirty("dialogs"); dirty("info/$chat"); dirty("members/$chat")
                if (method == "chats.updateGroup") dialog(chat) { row ->
                    for (k in listOf("title", "avatar_url")) if (p.has(k)) row.put(k, p.get(k))
                }
            }
            method.startsWith("friends.") -> { dirty("friends"); dirty("profile/${p.optLong("to_user_id")}") }
            method.startsWith("users.") || method.startsWith("me.") || method == "titles.equip" -> {
                dirty("me"); dirty("titles.catalog"); dirty("me.scratch.status")
                profileRevision++
            }
        }
    }

    private fun edit(chat: Long, p: JSONObject, deleted: Boolean) {
        val seq = p.optLong("seq")
        history(chat).change(seq) { row ->
            val message = row.message()
            if (deleted) {
                message.put("deleted", true).put("body", "")
                message.remove("media_id")
            } else if (!message.optBoolean("deleted")) message.put("body", p.optString("body"))
            true
        }
        clearFolder("queries/$chat")
        if (deleted) for (key in store.keys("files/$chat")) {
            val page = store.read("files/$chat/$key") ?: continue
            val files = page.rows("files")
            if (files.any { it.optLong("seq") == seq }) {
                store.save("files/$chat/$key", page.put("files", JSONArray(files.filterNot { it.optLong("seq") == seq })))
                dirty("files/$chat/$key")
            }
        }
        dialog(chat) { if (it.optLong("top_seq") == seq) it.put("last_preview", if (deleted) "[消息已撤回]" else p.optString("body")) }
    }

    fun event(frame: JSONObject) = synchronized(lock) {
        afterWrite {
            val chat = frame.optLong("chat_id")
            when (frame.optString("type")) {
                "msg_edit", "msg_delete" -> edit(chat, frame, frame.optString("type") == "msg_delete")
                "msg", "chat" -> incoming(chat, frame)
                "upd" -> for (event in frame.rows("events")) {
                    val data = event.optJSONObject("payload") ?: continue
                    val id = event.optLong("chat_id").takeIf { it > 0 } ?: data.optLong("chat_id", data.message().optLong("chat_id"))
                    when (event.optInt("kind")) {
                        1 -> incoming(id, data)
                        6 -> changed("chats.leave", JSONObject().put("chat_id", id), JSONObject())
                        7 -> if (data.optString("src") == "dialog_settings") changed("dialogs.setSettings", data.put("chat_id", id), JSONObject())
                        8 -> when (data.optString("event")) {
                            "moment_notify" -> scopes().forEach { dirty("posts/$it") }
                            "friend_request", "friend_accepted" -> dirty("friends")
                            else -> { dirty("members/$id"); dirty("info/$id"); dirty("dialogs") }
                        }
                    }
                }
            }
        }
    }
    private fun incoming(chat: Long, frame: JSONObject) {
        dirty("dialogs")
        if (chat <= 0) return
        val messages = history(chat)
        val high = messages.max(messages.head())
        val item = frame.optJSONObject("message")
        val seq = item?.optLong("seq") ?: frame.optLong("top_seq")
        if (high > 0 && seq == high + 1 && item != null && item.optLong("chat_id", chat) == chat) {
            val row = JSONObject().put("message", item).put("sender", frame.optJSONObject("sender"))
            messages.put(0, JSONObject().put("messages", JSONArray().put(row)), 30, true)
            mark(messages.folder)
        } else if (seq > high || seq == 0L) dirty(messages.folder)
        if (item?.optInt("type") == 4) newFile(chat)
        clearFolder("queries/$chat")
    }
}
