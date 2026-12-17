package com.yhchat.oldchat.cache

import com.yhchat.oldchat.Rpc
import com.yhchat.oldchat.RpcException
import com.yhchat.oldchat.api.rows
import com.yhchat.oldchat.wire.OldChatTransport
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal object Reads {
    enum class Mode { Local, Refresh, StrictRefresh }
    private val mode = ThreadLocal<Mode>()
    val local get() = mode.get() == Mode.Local
    val refresh get() = mode.get() == Mode.Refresh || mode.get() == Mode.StrictRefresh
    val strict get() = mode.get() == Mode.StrictRefresh
    suspend fun <T> localOnly(block: suspend () -> T): T? = try {
        withContext(mode.asContextElement(Mode.Local)) { block() }
    } catch (_: Missing) { null }
    suspend fun <T> force(block: suspend () -> T): T = withContext(mode.asContextElement(Mode.Refresh)) { block() }
    suspend fun <T> strictRefresh(block: suspend () -> T): T = withContext(mode.asContextElement(Mode.StrictRefresh)) { block() }
    class Missing : IOException("本地尚无记录")
}

internal const val ACCOUNT_TTL = 15 * 60_000L
internal fun rewardDay(time: Long) = (time + 8 * 3600_000L) / 86_400_000L

/** One instance per authenticated account. Request gates coalesce resource refreshes;
 * socket persistence never takes a request gate or waits for network I/O. */
internal class AccountCache(
    val store: LocalStore, private val network: Rpc, private val now: () -> Long = System::currentTimeMillis
) : Rpc {
    val resources = Resources(store)
    private val lock = Any()
    private val requestLocks = Array(64) { Any() }
    private val retryAfter = ConcurrentHashMap<String, Long>()
    private val revisions = ConcurrentHashMap<String, AtomicLong>()
    private val historyEpochs = ConcurrentHashMap<Long, AtomicLong>()
    private val warmLock = Mutex()
    @Volatile var profileRevision = 0L
        private set
    private fun history(chat: Long) = MessageTimeline(store, "history/$chat", chat)
    private fun feed(scope: String) = Timeline(store, "posts/$scope")
    private fun stamp(key: String) = "timestamps/$key"
    private fun mark(key: String) { store.save(stamp(key), JSONObject().put("time", now())) }
    private fun revision(key: String): Long {
        var path = ""
        return key.split('/').sumOf { part ->
            path = if (path.isEmpty()) part else "$path/$part"
            revisions[path]?.get() ?: 0L
        }
    }
    private fun dirty(key: String) {
        revisions.getOrPut(key) { AtomicLong() }.incrementAndGet()
        store.remove(stamp(key)); retryAfter.remove(key)
    }
    /** Disk-only storage administration. Never acquire requestLocks/warmLock:
     * those gates can be held by an RPC for the duration of a network request. */
    internal fun <T> storageTransaction(block: () -> T): T = synchronized(lock) { store.transaction(block) }

    internal fun invalidateStorage(chats: Set<Long>, paths: Set<String>) {
        for (chat in chats) historyEpochs.getOrPut(chat) { AtomicLong() }.incrementAndGet()
        paths.forEach { path ->
            revisions.getOrPut(path) { AtomicLong() }.incrementAndGet()
            retryAfter.remove(path)
        }
    }
    internal fun storageHistoryChats(): Set<Long> = historyEpochs.keys.toSet()
    private fun historyEpoch(chat: Long): Long = synchronized(lock) {
        historyEpochs.getOrPut(chat) { AtomicLong() }.get()
    }
    private fun fresh(key: String, ttl: Long): Boolean {
        val time = store.read(stamp(key))?.optLong("time") ?: return false
        val current = now()
        if ((key == "me" || key == "me.scratch.status") && rewardDay(time) != rewardDay(current)) return false
        return current - time in 0 until ttl
    }

    private fun read(key: String, ttl: Long, saved: JSONObject?, force: Boolean = false, sync: () -> JSONObject): JSONObject {
        if (Reads.local) return saved ?: throw Reads.Missing()
        if (saved != null && !force && !Reads.refresh && (fresh(key, ttl) || (retryAfter[key] ?: 0L) > now())) return saved
        val version = revision(key)
        return try {
            sync().also { synchronized(lock) {
                if (version == revision(key)) mark(key)
                retryAfter.remove(key)
            } }
        } catch (e: IOException) {
            if (e is Reads.Missing || Reads.strict) throw e
            // Access revocation, invalid sessions and business errors must be surfaced.
            if (e is RpcException && !e.code.startsWith("HTTP_5") && e.code != "FLOOD_WAIT") throw e
            if (saved == null) throw e
            retryAfter[key] = now() + if (e is RpcException) 60_000L else 10_000L
            saved
        }
    }

    override fun call(method: String, params: JSONObject, token: String?): JSONObject {
        if (Reads.local) return dispatch(method, params, token)
        val key = when (method) {
            "messages.getHistory" -> "history/${params.optLong("chat_id")}"
            "dialogs.get" -> "dialogs"
            "chat.members.diff" -> "members/${params.optLong("chat_id")}"
            else -> "$method/${digest(params.toString())}"
        }
        return synchronized(requestLocks[(key.hashCode() and Int.MAX_VALUE) % requestLocks.size]) { dispatch(method, params, token) }
    }

    private fun dispatch(method: String, p: JSONObject, token: String?): JSONObject {
        val chat = p.optLong("chat_id")
        fun remote(args: JSONObject = p): JSONObject {
            if (Reads.local) throw Reads.Missing()
            return network.call(method, args, token)
        }
        fun snapshot(key: String, ttl: Long): JSONObject {
            val version = revision(key)
            return read(key, ttl, store.read(key)) {
                remote().also { result -> synchronized(lock) {
                    if (version == revision(key)) store.save(key, result)
                } }
            }
        }
        return when (method) {
            "dialogs.get" -> {
                val (old, version) = synchronized(lock) { store.read("dialogs") to revision("dialogs") }
                read("dialogs", 12_000, old) {
                    // A forced refresh is also the recovery path after updates
                    // retention was exceeded: do not resume from the stale delta cursor.
                    val cursor = if (Reads.refresh) 0L else old?.optLong("_cursor") ?: 0L
                    val delta = remote(JSONObject(p.toString()).put("since_ms", cursor))
                    synchronized(lock) {
                    // An event/read/recall while this request was in flight wins. The
                    // invalidated timestamp makes the next read fetch another delta.
                    val current = store.read("dialogs")
                    if (version != revision("dialogs")) {
                        if (Reads.strict || current == null) throw Reads.Missing()
                        return@synchronized current
                    }
                    val merged = current?.rows("dialogs").orEmpty().associateByTo(linkedMapOf()) { it.optLong("chat_id") }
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
            }
            "chat.members.diff" -> {
                val key = "members/$chat"
                val (old, version) = synchronized(lock) { store.read(key) to revision(key) }
                val cursor = old?.optLong("next_ver") ?: 0L
                val more = p.optLong("since_ver") > 0 && old?.optBoolean("has_more") == true
                read(key, 120_000L, old, more) {
                    val delta = remote(JSONObject(p.toString()).put("since_ver", cursor))
                    synchronized(lock) {
                    if (version != revision(key)) return@synchronized (store.read(key) ?: throw Reads.Missing())
                    val reset = delta.optBoolean("reset") || delta.optBoolean("full")
                    val next = delta.optLong("next_ver", cursor)
                    val hasMore = delta.optBoolean("has_more")
                    if (hasMore && (if (reset) next <= 0 || next == cursor else next <= cursor)) {
                        throw IOException("群成员分页未前进，请重试")
                    }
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
                    JSONObject().put("members", JSONArray(members.values)).put("users", JSONArray(users.values))
                        .put("next_ver", if (reset) next else maxOf(cursor, next))
                        .put("reset", reset).put("has_more", hasMore)
                        .also { store.save(key, it) }
                    }
                }
            }
            "messages.getHistory" -> {
                val timeline = history(chat)
                val epoch = historyEpoch(chat)
                val editVersion = timeline.editVersion()
                val before = p.optLong("anchor_seq")
                val limit = p.getInt("limit")
                val saved = timeline.page(before, limit)
                if (before > 0 && saved?.optBoolean("_complete") == true) return saved
                val key = timeline.folder + if (before > 0) "/$before" else ""
                read(key, 12_000, saved, saved?.optBoolean("_complete") != true) {
                    // Always ask for the latest page first. Disconnected ranges and
                    // old history are filled separately after the caller renders it.
                    val args = JSONObject(p.toString()).put("dir", "before")
                    if (before == 0L) args.remove("anchor_seq")
                    val page = remote(args)
                    synchronized(lock) {
                        if ((historyEpochs[chat]?.get() ?: 0L) != epoch) throw Reads.Missing()
                        timeline.put(before, page, limit, editVersion)
                    }
                    timeline.page(before, limit) ?: page
                }
            }
            "moments.feed", "moments.user" -> {
                val timeline = feed(if (method == "moments.user") "user-${p.getLong("user_id")}"
                    else if (p.optString("scope") == "friends") "friends" else "all")
                val before = p.optLong("before_id")
                val limit = p.getInt("limit")
                val version = revision(timeline.folder)
                val saved = synchronized(lock) { timeline.page(before, limit) }
                if (before > 0 && saved != null) {
                    if (Reads.local || saved.optBoolean("_end") || timeline.rows(saved).size >= limit) return saved
                    val boundary = timeline.rows(saved).lastOrNull()?.optLong("id") ?: before
                    if (boundary < before) return read("${timeline.folder}/$boundary", 0, saved) {
                        val page = remote(JSONObject(p.toString()).put("before_id", boundary))
                        synchronized(lock) {
                            if (version == revision(timeline.folder)) timeline.put(boundary, page, limit)
                            timeline.page(before, limit) ?: saved
                        }
                    }
                }
                val key = timeline.folder
                read(key + if (before > 0) "/$before" else "", 90_000, saved) {
                    val page = remote()
                    synchronized(lock) {
                        if (version == revision(timeline.folder)) timeline.put(before, page, limit)
                        timeline.page(before, limit) ?: page
                    }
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
            "users.profile" -> snapshot(if (p.optLong("user_id") > 0) "profile/${p.getLong("user_id")}"
                else "profile/query-${digest(p.toString())}", 600_000)
            // These requests read live state; they must not invalidate account/profile
            // snapshots through the generic write hook below.
            "friends.requests", "users.find", "chats.joinRequests", "moments.notifications",
            "moments.notifications.unread", "moments.get", "redpacket.detail", "miniapp.get", "chats.preview" -> remote()
            "users.me" -> snapshot("me", ACCOUNT_TTL)
            "chats.getInfo" -> snapshot("info/$chat", 120_000)
            "me.scratch.status" -> snapshot(method, ACCOUNT_TTL)
            "titles.catalog" -> snapshot(method, 180_000)
            "messages.read" -> {
                val seq = p.getLong("max_seq")
                val key = "read/$chat"
                if ((store.read(key)?.optLong("seq") ?: 0L) >= seq) return JSONObject()
                remote().also { afterWrite {
                    store.save(key, JSONObject().put("seq", maxOf(seq, store.read(key)?.optLong("seq") ?: 0L)))
                    dirty("dialogs")
                    dialog(chat) { if (it.optLong("top_seq") <= seq) it.put("unread", 0).put("mentions", 0) }
                } }
            }
            else -> remote().also { result -> afterWrite { changed(method, p, result) } }
        }
    }

    // A local I/O failure after the server committed must never turn into a duplicate send.
    private inline fun afterWrite(action: () -> Unit) {
        try { synchronized(lock) { action() } } catch (_: IOException) { } catch (_: org.json.JSONException) { }
    }

    private fun dialog(chat: Long, change: (JSONObject) -> Unit) {
        val old = store.read("dialogs") ?: return
        val row = old.rows("dialogs").firstOrNull { it.optLong("chat_id") == chat } ?: return
        change(row)
        store.save("dialogs", old)
    }

    private fun clearFolder(folder: String) {
        dirty(folder)
        store.keys(folder).forEach { store.remove("$folder/$it") }
    }
    private fun newFile(chat: Long) {
        for (key in store.keys("files/$chat")) if (key.startsWith("0-")) dirty("files/$chat/$key")
    }
    private fun revoke(chat: Long) {
        historyEpochs.getOrPut(chat) { AtomicLong() }.incrementAndGet()
        dirty("history/$chat")
        store.remove("members/$chat")
        store.remove("info/$chat")
        store.transaction { clearFolder("history/$chat") }
        clearFolder("queries/$chat")
        clearFolder("files/$chat")
        store.remove("read/$chat")
        store.remove("outbox-read/$chat")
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
        val chat = if (method == "chats.invites.respond") result.optLong("chat_id") else p.optLong("chat_id")
        val acceptedInvite = method == "chats.invites.respond" && p.optBoolean("accept")
        if (method in setOf("chats.join", "chats.leave", "chats.dissolve") || (acceptedInvite && chat > 0)) {
            val pending = method == "chats.join" && result.optString("status").equals("pending", true)
            for (key in store.keys("discover")) {
                val page = store.read("discover/$key") ?: continue
                val item = page.rows("items").firstOrNull { it.optLong("chat_id") == chat } ?: continue
                item.put("is_member", acceptedInvite || (method == "chats.join" && !pending)).put("join_pending", pending)
                store.save("discover/$key", page)
            }
        }
        when {
            method.startsWith("moments.") -> changeMoment(method, p, result)
            method == "redpacket.send" -> {
                dirty("dialogs"); dirty("history/$chat"); clearFolder("queries/$chat")
                dirty("me")
                profileRevision++
            }
            method == "messages.send" -> {
                dirty("dialogs"); dirty("history/$chat"); clearFolder("queries/$chat")
                if (p.optInt("type") == 4) newFile(chat)
            }
            method == "messages.delete" -> edit(chat, p, true)
            method == "dialogs.setSettings" -> {
                dirty("dialogs")
                dialog(chat) { it.put("folded", p.optBoolean("folded")).put("muted", p.optBoolean("muted")) }
            }
            method == "chats.leave" || method == "chats.dissolve" -> {
                dirty("dialogs")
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
            method == "friends.respond" -> {
                dirty("friends")
                // This RPC identifies the request rather than its peer. Both numeric
                // and query-based profile snapshots may now contain stale friendship state.
                clearFolder("profile")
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
        history(chat).edit(seq, p.optString("body"), deleted)
        dirty("dialogs")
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
        // Replay's pts may advance only after this succeeds. Unlike a local cache
        // update after a committed send, event persistence errors must propagate.
        val chat = frame.optLong("chat_id").takeIf { it > 0 }
            ?: frame.optJSONObject("message")?.optLong("chat_id") ?: 0L
        when (frame.optString("type")) {
            "msg_edit", "msg_delete" -> edit(chat, frame, frame.optString("type") == "msg_delete")
            "msg", "chat" -> incoming(chat, frame)
            "upd" -> for (event in frame.rows("events")) {
                val data = event.optJSONObject("payload") ?: continue
                val id = event.optLong("chat_id").takeIf { it > 0 } ?: data.optLong("chat_id", data.message().optLong("chat_id"))
                when (event.optInt("kind")) {
                    1 -> incoming(id, data)
                    2 -> if (id > 0) {
                        // Our account read this conversation on another device.
                        // The original protocol need not attach a sequence at all.
                        val knownTop = store.read("dialogs")?.rows("dialogs")
                            ?.firstOrNull { it.optLong("chat_id") == id }?.optLong("top_seq") ?: 0L
                        val explicit = maxOf(data.optLong("read_seq"), data.optLong("max_seq"))
                        val seq = if (explicit > 0) explicit else knownTop
                        if (seq > 0) {
                            val key = "read/$id"
                            store.save(key, JSONObject().put("seq", maxOf(seq, store.read(key)?.optLong("seq") ?: 0L)))
                        }
                        dirty("dialogs")
                        dialog(id) { it.put("unread", 0).put("mentions", 0) }
                    }
                    3 -> if (id > 0 && data.optLong("read_seq") > 0) {
                        // The peer read our outbox; this must not clear our inbox.
                        val key = "outbox-read/$id"
                        store.save(key, JSONObject().put("seq", maxOf(data.optLong("read_seq"), store.read(key)?.optLong("seq") ?: 0L)))
                    }
                    6 -> changed("chats.leave", JSONObject().put("chat_id", id), JSONObject())
                    7 -> if (data.optString("src") == "dialog_settings") changed("dialogs.setSettings", data.put("chat_id", id), JSONObject())
                    8 -> when (data.optString("event")) {
                        "moment_notify" -> scopes().forEach { dirty("posts/$it") }
                        "friend_request", "friend_accepted" -> dirty("friends")
                        else -> { dirty("members/$id"); dirty("info/$id"); dirty("dialogs") }
                    }
                }
            }
            else -> Unit
        }
    }
    private fun incoming(chat: Long, frame: JSONObject) {
        dirty("dialogs")
        if (chat <= 0) return
        val messages = history(chat)
        val item = frame.optJSONObject("message") ?: frame.takeIf { it.optLong("seq") > 0 }
        val seq = item?.optLong("seq") ?: frame.optLong("top_seq")
        if (seq > 0 && item != null && item.optLong("chat_id", chat) == chat) {
            val row = JSONObject().put("message", item).put("sender", frame.optJSONObject("sender"))
            messages.incoming(row)
        }
        // A push says nothing about unseen messages between persisted islands and
        // does not make the latest-page network timestamp fresh.
        dirty(messages.folder)
        if (item?.optInt("type") == 4) newFile(chat)
        clearFolder("queries/$chat")
    }

    /** One forced latest-page request, independent of the background history channels.
     * Never parse media here; callers can publish/parse this raw page as usual. */
    suspend fun refreshHistoryHead(
        chat: Long, token: String, limit: Int = 30, checkActive: () -> Unit = {}
    ): JSONObject = withContext(Dispatchers.IO) {
        require(chat > 0)
        val size = limit.coerceIn(1, 100)
        currentCoroutineContext().ensureActive()
        checkActive()
        val epoch = historyEpoch(chat)
        val version = revision("history/$chat")
        val editVersion = history(chat).editVersion()
        val page = network.call("messages.getHistory", JSONObject().put("chat_id", chat)
            .put("dir", "before").put("limit", size), token)
        currentCoroutineContext().ensureActive()
        checkActive()
        synchronized(lock) {
            if ((historyEpochs[chat]?.get() ?: 0L) != epoch) throw Reads.Missing()
            history(chat).put(0, page, size, editVersion)
            if (version == revision("history/$chat")) mark("history/$chat")
        }
        history(chat).page(0, size) ?: page
    }

    /** Raw-page backfill only: no media resolution, no foreground request gate.
     * The caller starts this AFTER the latest page was delivered and supplies its
     * account/coroutine check. Two independent Noise channels bound network work. */
    suspend fun warmHistory(
        chat: Long, token: String, workers: Int = 2, maxPages: Int = 20,
        checkActive: () -> Unit = {}, onPage: suspend () -> Unit = {}
    ) = warmLock.withLock {
        require(chat > 0)
        val timeline = history(chat)
        val epoch = historyEpoch(chat)
        val planning = Any()
        val inFlight = mutableSetOf<Long>()
        val attempted = mutableSetOf<Long>()
        var remaining = maxPages.coerceAtLeast(0)
        coroutineScope {
            repeat(workers.coerceIn(1, 2)) { worker -> launch(Dispatchers.IO) {
                while (true) {
                    currentCoroutineContext().ensureActive()
                    checkActive()
                    val anchor = synchronized(planning) {
                        if (remaining <= 0) null else timeline.backfillAnchors()
                            .firstOrNull { it !in inFlight && it !in attempted }?.also {
                                inFlight += it; attempted += it; remaining--
                            }
                    } ?: break
                    try {
                        val args = JSONObject().put("chat_id", chat).put("dir", "before")
                            .put("anchor_seq", anchor).put("limit", 100)
                        val editVersion = timeline.editVersion()
                        val page = if (network is OldChatTransport) network.history(worker, args, token)
                            else network.call("messages.getHistory", args, token)
                        currentCoroutineContext().ensureActive()
                        checkActive()
                        synchronized(lock) {
                            checkActive()
                            if ((historyEpochs[chat]?.get() ?: 0L) != epoch) throw Reads.Missing()
                            timeline.put(anchor, page, 100, editVersion)
                        }
                        onPage()
                    } finally { synchronized(planning) { inFlight -= anchor } }
                }
            } }
        }
    }
}
