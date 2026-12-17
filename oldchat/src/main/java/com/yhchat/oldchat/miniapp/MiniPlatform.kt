package com.yhchat.oldchat.miniapp

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import com.yhchat.canary.messaging.AttachmentKind
import com.yhchat.canary.messaging.ChatProvider
import com.yhchat.canary.messaging.withUploadFile
import com.yhchat.canary.ui.chat.ChatActivity
import com.yhchat.canary.ui.chat.ChatDetailsActivity
import com.yhchat.oldchat.SettingsActivity
import com.yhchat.oldchat.RpcException
import com.yhchat.oldchat.api.*
import com.yhchat.oldchat.cache.Reads
import com.yhchat.oldchat.cache.Timeline
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import org.luaj.vm2.*
import org.luaj.vm2.lib.VarArgFunction
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** Account-bound oc bridge. Only install/read/callback delivery may touch Lua values.
 * IO publishes immutable JSON snapshots; synchronous reads never enter provider/network code.
 * requestConfirm is always called on Android's main thread and must fail closed.
 */
internal class MiniPlatform(
    private val context: Context,
    private val provider: ChatProvider,
    private val owner: String,
    private val pkgId: String,
    private val enqueue: (() -> Unit) -> Unit,
    private val requestConfirm: (String, String, (Boolean) -> Unit) -> Unit,
    private val emit: (String, Varargs) -> Unit,
    private val resolveLocal: (String) -> Uri = { throw UnsupportedOperationException("宿主未配置本地资源访问") },
    /** Called on main. Index is zero-based; null means user cancellation. */
    private val requestChoose: (String, List<String>, (Int?) -> Unit) -> Unit = { _, _, _ ->
        throw UnsupportedOperationException("宿主未配置选择聊天")
    },
    private val appName: String = pkgId
) : Closeable {
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val refreshLock = Mutex()
    private val pending = AtomicInteger()
    private val refreshing = AtomicBoolean()
    private val localRequested = AtomicBoolean()
    private val watched = ConcurrentHashMap.newKeySet<Chat>()
    private val requestedUsers = ConcurrentHashMap.newKeySet<Long>()
    private val staging = ConcurrentHashMap.newKeySet<PreparedAttachment>()
    private val stagingCount = AtomicInteger()
    private val activeLock = Any()
    @Volatile private var foreground = true
    @Volatile private var closed = false
    @Volatile private var snapshot = Snapshot()
    @Volatile private var syncing = false
    @Volatile private var activeChat: Chat? = null
    private var installed = false

    private data class Chat(val type: String, val id: Long)
    private data class PreparedAttachment(val uri: Uri, val file: File, val name: String, val size: Long)
    private data class Snapshot(
        val conversations: JSONArray = JSONArray(), val friends: JSONArray = JSONArray(),
        val groups: JSONArray = JSONArray(), val me: JSONObject? = null,
        val users: Map<Long, JSONObject> = emptyMap(),
        val messages: Map<Chat, JSONArray> = emptyMap(), val unread: Long = 0
    )

    private fun loggedIn() = !closed && owner.isNotBlank() && provider.account.value == owner
    private fun requireOwner() { if (!loggedIn()) throw RpcException("UNAUTHORIZED", "未登录") }

    /** Host lifecycle hook. Clear effective activity before pause callbacks can run.
     * Preserve the page's declaration for resume, unless Lua explicitly clears it.
     */
    fun setForeground(visible: Boolean) = synchronized(activeLock) {
        foreground = visible
        if (loggedIn()) activeChat?.let {
            if (visible) provider.setActiveChat("$owner:${it.id}") else provider.clearActiveChat("$owner:${it.id}")
        }
    }

    fun install(host: LuaTable) {
        check(!installed && !closed)
        installed = true
        host.set("platform", LuaTable().apply {
            set("read", object : VarArgFunction() {
                override fun invoke(args: Varargs): Varargs = read(args)
            })
            set("call", object : VarArgFunction() {
                override fun invoke(args: Varargs): Varargs {
                    val op = args.checkjstring(1)
                    var params = objectParams(args.arg(2))
                    val callback = args.checkfunction(3)
                    if (op in setOf("oauth", "pay")) {
                        val encoded = params.getString("options_json")
                        if (encoded.length > 65536) throw LuaError("授权或支付参数过大")
                        params = try { JSONObject(encoded) } catch (_: org.json.JSONException) {
                            throw LuaError("参数必须是表（对象）")
                        }
                    }
                    // Validate RPC names before any login/confirmation/IO work.
                    if (op == "rpc") {
                        validateMethod(params.getString("method"))
                        if (params.has("params_json")) {
                            val encoded = params.getString("params_json")
                            if (encoded.length > 4 * 1024 * 1024) throw LuaError("RPC 参数过大")
                            val decoded = try { JSONObject(encoded) } catch (_: org.json.JSONException) {
                                throw LuaError("参数必须是表（对象）")
                            }
                            params.remove("params_json")
                            params.put("params", decoded)
                        }
                        if (!params.isNull("params") && params.opt("params") !is JSONObject) throw LuaError("参数必须是表（对象）")
                    }
                    if (op in loginRequired && !loggedIn()) throw LuaError("未登录")
                    start(op, params, callback)
                    return LuaValue.NONE
                }
            })
        })
        scope.launch {
            try {
                provider.updates(owner).collect {
                    if (loggedIn()) refreshLocal() else snapshot = Snapshot()
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { /* Explicit sync/load calls surface transport errors. */ }
        }
        scope.launch {
            provider.connectionOnline.collect { online ->
                enqueue { if (!closed) emit("connection", values(loggedIn() && online)) }
            }
        }
        kickLocal()
    }

    /** Optional startup barrier. Call after install; ready is always delivered by enqueue.
     * This lets the entry render cached conversations/me immediately, without blocking Lua.
     * Messages for a newly watched chat are published by the subsequent messages event.
     */
    fun prepare(ready: () -> Unit) {
        if (closed) return
        scope.launch {
            try { if (loggedIn()) refreshLocal() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { }
            enqueue { if (!closed) ready() }
        }
    }

    private fun read(args: Varargs): Varargs {
        val op = args.checkjstring(1)
        if (op == "logged_in") return LuaValue.valueOf(loggedIn())
        if (!loggedIn()) return when (op) {
            "conversations", "friends", "groups", "messages" -> LuaTable()
            "unread_total" -> LuaValue.ZERO
            "syncing", "connected" -> LuaValue.FALSE
            else -> LuaValue.NIL
        }
        val saved = snapshot
        return when (op) {
            "conversations" -> toLua(saved.conversations)
            "friends" -> toLua(saved.friends)
            "groups" -> toLua(saved.groups)
            "me" -> toLua(saved.me)
            "unread_total" -> LuaValue.valueOf(saved.unread.toDouble())
            "syncing" -> LuaValue.valueOf(syncing)
            "connected" -> LuaValue.valueOf(provider.connectionOnline.value)
            "banner" -> if (provider.connectionOnline.value) LuaValue.NIL else LuaValue.valueOf("正在连接旧聊…")
            "typing_text" -> {
                val chat = chat(args.checkjstring(2), args.checkjstring(3))
                toLua(provider.typingText("$owner:${chat.id}"))
            }
            "user" -> {
                val uid = positive(args.checkjstring(2), "用户 UID")
                if (uid !in saved.users && requestedUsers.size < 512 && requestedUsers.add(uid)) kickLocal()
                toLua(saved.users[uid])
            }
            "messages" -> {
                val chat = chat(args.checkjstring(2), args.checkjstring(3))
                if (chat !in watched && watched.size >= 32) throw LuaError("同时读取的会话过多")
                if (watched.add(chat)) kickLocal()
                toLua(saved.messages[chat] ?: JSONArray())
            }
            else -> values(null, "不支持 oc.$op", "UNSUPPORTED")
        }
    }

    private fun kickLocal() {
        localRequested.set(true)
        if (!loggedIn() || !refreshing.compareAndSet(false, true)) return
        scope.launch {
            try {
                do {
                    localRequested.set(false)
                    refreshLocal()
                } while (localRequested.get() && loggedIn())
            }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { }
            finally {
                refreshing.set(false)
                if (localRequested.get() && loggedIn()) kickLocal()
            }
        }
    }

    private suspend fun refreshLocal() = refreshLock.withLock {
        requireOwner()
        val next = Reads.localOnly {
            provider.access(owner).run { api, session ->
                requireOwner()
                fun local(method: String, p: JSONObject = JSONObject()): JSONObject? =
                    try { api.rpc.call(method, p, session.token) } catch (_: Reads.Missing) { null }
                val rawDialogs = local("dialogs.get")?.rows("dialogs").orEmpty()
                val rawFriends = local("friends.list")?.rows("friends").orEmpty()
                val users = linkedMapOf<Long, JSONObject>()
                fun remember(raw: JSONObject): JSONObject {
                    val user = userJson(raw)
                    user.optString("uid").toLongOrNull()?.takeIf { it > 0 }?.let { users[it] = user }
                    return user
                }
                val friends = JSONArray()
                for (row in rawFriends) {
                    val raw = row.optJSONObject("user") ?: row
                    if (raw.optLong("user_id", raw.optLong("uid")) <= 0) continue
                    val user = remember(raw)
                    val name = row.text("remark").ifBlank { user.text("name") }
                    friends.put(JSONObject(user.toString()).put("chat_id", row.text("chat_id"))
                        .put("name", name).put("display_name", user.text("name"))
                        .put("remark", row.text("remark")).put("online", row.optBoolean("online", raw.optBoolean("online")))
                        .put("presence", row.text("presence")))
                }
                val rawMe = local("users.me")
                val me = rawMe?.let { remember(it.optJSONObject("user") ?: it) }
                // Local profiles only: never turn oc.user into a users.profile network request.
                val ids = (requestedUsers.toList() + session.cache.store.keys("profile").mapNotNull { it.toLongOrNull() }).distinct().take(1024)
                for (uid in ids) local("users.profile", JSONObject().put("user_id", uid))?.let {
                    remember(it.optJSONObject("user") ?: it)
                }
                val conversations = JSONArray()
                val groups = JSONArray()
                var unread = 0L
                for (row in rawDialogs.sortedWith(compareByDescending<JSONObject> { it.optBoolean("pinned") }.thenByDescending { it.optLong("activity_ms") })) {
                    val id = row.optLong("chat_id")
                    if (id <= 0 || row.optBoolean("left") || row.optBoolean("deleted")) continue
                    val group = row.optInt("type") == 2
                    val type = if (group) "group" else "direct"
                    val peer = row.optLong("peer_user_id")
                    val user = users[peer]
                    val preview = row.text("last_preview")
                    val count = row.optInt("unread").coerceAtLeast(0)
                    unread += count
                    conversations.put(JSONObject().put("type", type).put("id", id.toString()).put("key", "$type:$id")
                        .put("peer_uid", peer.takeIf { it > 0 }?.toString().orEmpty()).put("ncuid", user?.text("ncuid").orEmpty())
                        .put("title", row.text("title").ifBlank { id.toString() }).put("user_title", user?.text("title").orEmpty())
                        .put("avatar", row.avatarRef()).put("preview", preview.quoteBody()?.text("text") ?: preview)
                        .put("time", seconds(row.optLong("activity_ms"))).put("unread", count).put("mentions", row.optInt("mentions"))
                        .put("pinned", row.optBoolean("pinned")).put("muted", row.optBoolean("muted")).put("folded", row.optBoolean("folded")))
                    if (group) {
                        val info = local("chats.getInfo", JSONObject().put("chat_id", id))
                        val detail = info?.optJSONObject("chat") ?: info ?: row
                        val ext = detail.optJSONObject("ext") ?: detail
                        groups.put(JSONObject().put("id", id.toString()).put("name", row.text("title"))
                            .put("avatar", row.avatarRef()).put("announcement", ext.text("announcement"))
                            .put("member_count", detail.optInt("member_count", row.optInt("member_count")))
                            .put("role", info?.optInt("my_role", info.optJSONObject("my_member")?.optInt("role") ?: 0) ?: 0)
                            .put("official", detail.optBoolean("official", ext.optBoolean("official")))
                            .put("muted", ext.optBoolean("global_mute", row.optBoolean("muted"))))
                    }
                }
                val messages = linkedMapOf<Chat, JSONArray>()
                for (chat in watched.toList()) {
                    val page = Timeline(session.cache.store, "history/${chat.id}", chat.id).page(0, MAX_MESSAGES)
                    val result = JSONArray()
                    if (page != null) {
                        page.rows("users").forEach { remember(it) }
                        val raw = page.rows("messages").associateBy { (it.optJSONObject("message") ?: it).optLong("seq") }
                        for (message in api.parsePage(session, chat.id, page).sortedBy { it.seq }) {
                            val source = raw[message.seq]?.let { it.optJSONObject("message") ?: it }
                            result.put(messageJson(chat, message, source, session.userId, users[message.senderId]))
                        }
                    }
                    messages[chat] = result
                }
                Snapshot(conversations, friends, groups, me, users.toMap(), messages.toMap(), unread)
            }
        } ?: Snapshot()
        requireOwner()
        snapshot = next
        enqueue {
            if (loggedIn()) {
                emit("store", LuaValue.NONE)
                emit("conversations", LuaValue.NONE)
                for (chat in next.messages.keys) emit("messages", values(chat.type, chat.id.toString()))
            }
        }
    }

    private fun start(op: String, params: JSONObject, callback: LuaValue) {
        val finished = AtomicBoolean()
        var attachment: PreparedAttachment? = null
        fun done(result: List<Any?>) {
            if (!finished.compareAndSet(false, true)) return
            attachment?.let { release(it) }
            pending.decrementAndGet()
            enqueue {
                if (!closed) {
                    val safe = if (op != "open_login" && !loggedIn()) failure(op, "未登录", "UNAUTHORIZED") else result
                    callback.invoke(values(*safe.toTypedArray()))
                }
            }
        }
        if (pending.incrementAndGet() > 64) { done(failure(op, "平台任务过多", "BUSY")); return }
        fun execute() {
            if (closed) { done(failure(op, "小程序已关闭", "CLOSED")); return }
            scope.launch {
                try {
                    if (op != "open_login") requireOwner()
                    done(perform(op, params, attachment))
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { done(failure(op, e.message ?: "操作失败", errorCode(e))) }
            }
        }
        if (op != "open_login" && !loggedIn()) { done(failure(op, "未登录", "UNAUTHORIZED")); return }
        fun confirmOrExecute() {
            val method = if (op == "rpc") params.optString("method") else ""
            val needsConfirm = confirmMethods.any { it.equals(method, ignoreCase = true) } || op in sendOperations || op == "recall"
            if (!needsConfirm) { execute(); return }
            main.post {
                if (!loggedIn()) { done(failure(op, "未登录", "UNAUTHORIZED")); return@post }
                val answered = AtomicBoolean()
                try {
                    val preview = if (op in sendOperations) {
                        val content = attachment?.let { "[附件] ${it.name} (${it.size} 字节)\n" }.orEmpty()
                        "向 ${params.optString("type")}:${params.optString("id")} 发送：\n$content${params.optString("text")}"
                    } else "$op ${if (method.isBlank()) "" else method}\n$params"
                    requestConfirm("小程序请求操作", "$pkgId\n${preview.take(3500)}") { approved ->
                        if (answered.compareAndSet(false, true)) {
                            if (approved) execute() else done(failure(op, "用户拒绝", "USER_DENIED"))
                        }
                    }
                } catch (e: Exception) { done(failure(op, e.message ?: "确认失败", "CONFIRM_FAILED")) }
            }
        }
        fun prepareAndConfirm() {
            if (op in sendOperations) {
                try { chat(params.getString("type"), params.getString("id")) }
                catch (e: Exception) { done(failure(op, e.message ?: "会话无效", "INVALID_ARGUMENT")); return }
            }
            val uri = when (op) {
                "send_image", "send_voice", "send_file", "upload_image", "share_file" -> params.optString("uri")
                "send_message" -> params.optString("image")
                else -> ""
            }
            if (op in attachmentOperations || (op == "send_message" && uri.isNotBlank())) {
                scope.launch {
                    try {
                        requireOwner()
                        require(uri.isNotBlank()) { "附件 URI 不能为空" }
                        attachment = prepareAttachment(uri, params.optString("name"))
                        if (closed) done(failure(op, "小程序已关闭", "CLOSED")) else confirmOrExecute()
                    } catch (e: CancellationException) { attachment?.let { release(it) }; throw e }
                    catch (e: Exception) { done(failure(op, e.message ?: "无法读取附件", errorCode(e))) }
                }
            } else {
                try {
                    if (op in sendOperations) require(params.optString("text").isNotBlank()) { "消息文字不能为空" }
                    confirmOrExecute()
                } catch (e: Exception) { done(failure(op, e.message ?: "参数无效", errorCode(e))) }
            }
        }
        if (op in setOf("send_message", "share_file") && params.optString("id").isBlank()) {
            scope.launch {
                try {
                    requireOwner()
                    val dialogs = provider.access(owner).run { api, session -> requireOwner(); api.dialogs(session) }.take(200)
                    if (dialogs.isEmpty()) { done(failure(op, "暂无可选择的会话", "NO_TARGET")); return@launch }
                    main.post {
                        if (!loggedIn()) { done(failure(op, "未登录", "UNAUTHORIZED")); return@post }
                        val answered = AtomicBoolean()
                        try {
                            requestChoose("选择聊天", dialogs.map { "${if (it.group) "群聊" else "私聊"} · ${it.title} (${it.id})" }) { index ->
                                if (answered.compareAndSet(false, true)) {
                                    val selected = index?.let { dialogs.getOrNull(it) }
                                    if (selected == null) done(failure(op, "用户取消", "USER_DENIED"))
                                    else {
                                        params.put("type", if (selected.group) "group" else "direct")
                                            .put("id", selected.id.toString())
                                        prepareAndConfirm()
                                    }
                                }
                            }
                        } catch (e: Exception) { done(failure(op, e.message ?: "无法选择聊天", errorCode(e))) }
                    }
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { done(failure(op, e.message ?: "加载会话失败", errorCode(e))) }
            }
        } else {
            prepareAndConfirm()
        }
    }

    private suspend fun perform(op: String, p: JSONObject, attachment: PreparedAttachment?): List<Any?> {
        if (op.startsWith("open_")) return open(op, p)
        if (op == "set_active_chat") {
            val next = if (p.optString("id").isBlank()) null else chat(p.getString("type"), p.getString("id"))
            synchronized(activeLock) {
                requireOwner()
                val previous = activeChat
                activeChat = next
                if (foreground && next != null) provider.setActiveChat("$owner:${next.id}")
                else previous?.let { provider.clearActiveChat("$owner:${it.id}") }
            }
            if (next != null) {
                if (watched.size < 32) watched.add(next)
                refreshAfterWrite()
            }
            return listOf(true, null)
        }
        if (op == "typing") {
            val chat = chat(p.getString("type"), p.getString("id"))
            requireOwner()
            provider.typing("$owner:${chat.id}", p.optBoolean("on", true))
            return listOf(true, null)
        }
        if (op == "oauth" || op == "pay") {
            val grants = MiniPlatformGrants(provider, owner, pkgId, appName, ::requireOwner) { title, message ->
                suspendCancellableCoroutine { continuation ->
                    main.post {
                        if (!continuation.isActive) return@post
                        if (!loggedIn()) {
                            continuation.resumeWith(Result.failure(RpcException("UNAUTHORIZED", "未登录")))
                            return@post
                        }
                        val answered = AtomicBoolean()
                        try {
                            requestConfirm(title, message) { approved ->
                                if (answered.compareAndSet(false, true) && continuation.isActive) {
                                    if (!loggedIn()) continuation.resumeWith(Result.failure(RpcException("UNAUTHORIZED", "未登录")))
                                    else continuation.resumeWith(Result.success(approved))
                                }
                            }
                        } catch (e: Exception) {
                            if (answered.compareAndSet(false, true) && continuation.isActive) continuation.resumeWith(Result.failure(e))
                        }
                    }
                }
            }
            return listOf(if (op == "oauth") grants.authorize(p) else grants.pay(p), null, null)
        }
        if (op == "upload_image") {
            val source = requireNotNull(attachment)
            val current = currentCoroutineContext()
            val result = provider.access(owner).run { api, session ->
                var uploaded: JSONObject? = null
                fun checkActive() { current.ensureActive(); requireOwner() }
                checkActive()
                withUploadFile(context, source.uri, AttachmentKind.IMAGE, ::checkActive) { file, image ->
                    uploaded = api.uploadPhoto(session, file, image, ::checkActive)
                }
                requireNotNull(uploaded)
            }
            return listOf(result, null)
        }
        if (op in attachmentOperations || op == "send_message") {
            val chat = chat(p.getString("type"), p.getString("id"))
            if (attachment == null) {
                val text = p.getString("text")
                require(text.isNotBlank() && text.length <= 65536) { "消息文字为空或过长" }
                provider.access(owner).run { api, session -> requireOwner(); api.send(session, chat.id, text) }
            } else {
                val kind = when (op) {
                    "send_voice" -> AttachmentKind.VOICE
                    "send_file", "share_file" -> AttachmentKind.FILE
                    else -> AttachmentKind.IMAGE
                }
                provider.sendAttachment("$owner:${chat.id}", attachment.uri, kind) { progress ->
                    enqueue { if (loggedIn()) emit("upload_progress", values(chat.type, chat.id.toString(), progress.coerceIn(0f, 1f))) }
                }
            }
            refreshAfterWrite()
            refreshHistoryLater(chat)
            return if (op in setOf("send_message", "share_file")) listOf(true, 1, null) else listOf(true, null)
        }
        if (op == "rpc") {
            val method = p.getString("method")
            validateMethod(method)
            val params = p.optJSONObject("params") ?: JSONObject()
            val result = provider.access(owner).run { api, session ->
                requireOwner()
                api.rpc.call(method, params, session.token)
            }
            // Server success remains success even if a subsequent local refresh fails.
            refreshAfterWrite()
            return listOf(result, null, null)
        }
        if (op == "sync") {
            syncing = true
            try {
                Reads.force {
                    provider.access(owner).run { api, session ->
                        requireOwner(); api.dialogs(session)
                        requireOwner(); api.friends(session)
                        requireOwner(); api.rpc.call("users.me", JSONObject(), session.token)
                        for (chat in watched.toList()) {
                            requireOwner(); api.history(session, chat.id)
                        }
                    }
                }
                refreshLocal()
            } finally { syncing = false }
            return listOf(true, null)
        }
        if (op == "media_url") {
            val ref = p.getString("ref")
            require(ref.length <= 8192)
            val result = provider.access(owner).run { api, session ->
                requireOwner(); api.avatars(session, listOf(ref))[ref]?.takeIf { it.isNotBlank() }
            }
            return if (result != null) listOf(result, null) else listOf(null, "媒体地址不可用", "NOT_FOUND")
        }
        if (op !in chatOperations) return listOf(null, "当前宿主不支持 oc.$op", "UNSUPPORTED")
        val chat = chat(p.getString("type"), p.getString("id"))
        if (watched.size >= 32 && chat !in watched) throw IllegalArgumentException("同时读取的会话过多")
        watched.add(chat)
        when (op) {
            "load_messages" -> {
                Reads.force { provider.access(owner).run { api, session -> requireOwner(); api.history(session, chat.id) } }
                refreshLocal()
            }
            "load_older" -> {
                val result = provider.access(owner).run { api, session ->
                    requireOwner()
                    val timeline = Timeline(session.cache.store, "history/${chat.id}", chat.id)
                    val old = timeline.page(0, MAX_MESSAGES)
                    val oldSeqs = old?.let { timeline.rows(it) }?.map { (it.optJSONObject("message") ?: it).optLong("seq") }.orEmpty().toSet()
                    if (oldSeqs.size >= MAX_MESSAGES) throw RpcException("HISTORY_LIMIT", "小程序本地消息窗口已达 $MAX_MESSAGES 条")
                    val anchor = oldSeqs.minOrNull() ?: 0L
                    api.history(session, chat.id, anchor)
                    val page = timeline.page(anchor, OldChatApi.PAGE_SIZE)
                    val added = page?.let { timeline.rows(it) }?.count { (it.optJSONObject("message") ?: it).optLong("seq") !in oldSeqs } ?: 0
                    added to (page?.optBoolean("_end") != true)
                }
                refreshLocal()
                return listOf(true, result.first, result.second, null)
            }
            "send_text" -> {
                val text = p.getString("text")
                require(text.isNotBlank() && text.length <= 65536) { "消息文字为空或过长" }
                provider.access(owner).run { api, session -> requireOwner(); api.send(session, chat.id, text) }
                refreshAfterWrite()
                // Delivery is already committed. Refresh asynchronously without delaying success
                // or making a failed history request look like a failed send.
                refreshHistoryLater(chat)
            }
            "recall" -> {
                val rawId = p.getString("msg_id")
                val seq = rawId.substringAfterLast(':').toLongOrNull()?.takeIf { it > 0 } ?: error("消息 ID 无效")
                require(!rawId.contains(':') || rawId.substringBeforeLast(':') == chat.id.toString()) { "消息不属于此会话" }
                provider.access(owner).run { api, session -> requireOwner(); api.recall(session, chat.id, seq) }
                refreshAfterWrite()
            }
            "mark_read" -> {
                provider.markConversationRead("$owner:${chat.id}")
                refreshAfterWrite()
            }
        }
        return listOf(true, null)
    }

    private suspend fun refreshAfterWrite() {
        try { refreshLocal() }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { /* Do not turn a committed write into a retryable failure. */ }
    }

    private fun refreshHistoryLater(chat: Chat) {
        if (watched.size < 32) watched.add(chat)
        scope.launch {
            try {
                Reads.force { provider.access(owner).run { api, session -> requireOwner(); api.history(session, chat.id) } }
                refreshLocal()
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { }
        }
    }

    /** Snapshot validated resources before confirmation, so the bytes/name/size being approved
     * remain stable until send. Only our own UUID staging directory is ever deleted.
     */
    private suspend fun prepareAttachment(value: String, desiredName: String): PreparedAttachment {
        require(value.length <= 8192) { "附件路径过长" }
        val source = resolveLocal(value)
        require(source.scheme in setOf("content", "file")) { "只能发送已授权的本地附件" }
        if (stagingCount.incrementAndGet() > 4) {
            stagingCount.decrementAndGet()
            throw RpcException("BUSY", "同时准备的附件过多")
        }
        var directory: File? = null
        try {
            requireOwner()
            val suggested = if (source.scheme == "file") source.lastPathSegment else {
                context.contentResolver.query(source, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                    if (it.moveToFirst()) it.getString(0) else null
                }
            }
            val name = desiredName.ifBlank { suggested.orEmpty() }.substringAfterLast('/').substringAfterLast('\\')
                .filterNot { it.isISOControl() }.take(160).trim().takeUnless { it.isBlank() || it == "." || it == ".." } ?: "attachment"
            val root = File(context.cacheDir, "viewer-share").canonicalFile
            require(root.isDirectory || root.mkdirs()) { "无法创建附件缓存" }
            directory = File(root, "mini-${UUID.randomUUID()}").canonicalFile
            check(directory.parentFile == root && directory.mkdir()) { "无法创建附件快照" }
            val file = File(directory, name)
            val input = if (source.scheme == "file") File(requireNotNull(source.path)).inputStream()
                else context.contentResolver.openInputStream(source) ?: error("无法读取附件")
            input.use { stream ->
                file.outputStream().use { output ->
                    val buffer = ByteArray(65536)
                    var bytes = 0L
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        requireOwner()
                        val count = stream.read(buffer)
                        if (count < 0) break
                        bytes += count
                        require(bytes <= MAX_ATTACHMENT) { "附件不能超过 64 MiB" }
                        output.write(buffer, 0, count)
                    }
                    require(bytes > 0) { "附件不能为空" }
                }
            }
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            return PreparedAttachment(uri, file, name, file.length()).also { staging.add(it) }
        } catch (e: Exception) {
            directory?.let { dir -> dir.listFiles()?.forEach { it.delete() }; dir.delete() }
            stagingCount.decrementAndGet()
            throw e
        }
    }

    private fun release(attachment: PreparedAttachment) {
        if (staging.remove(attachment)) {
            attachment.file.delete()
            attachment.file.parentFile?.delete()
            stagingCount.decrementAndGet()
        }
    }

    private suspend fun open(op: String, p: JSONObject): List<Any?> {
        val intent = when (op) {
            "open_login" -> {
                check(!closed && (provider.account.value == null || provider.account.value == owner)) { "旧聊账号已切换" }
                context.packageManager.getLaunchIntentForPackage(context.packageName) ?: error("找不到登录入口")
            }
            "open_settings" -> Intent(context, SettingsActivity::class.java).putExtra("owner", owner)
            "open_profile" -> ChatDetailsActivity.profile(context, owner, positive(p.getString("uid"), "用户 UID"))
            "open_group" -> {
                val id = positive(p.getString("id"), "群聊 ID")
                ChatDetailsActivity.group(context, owner, "$owner:$id", p.optString("name"))
            }
            "open_moments" -> Intent(context, MiniMomentsActivity::class.java).putExtra("owner", owner)
                .putExtra("peer", p.optString("uid").takeIf { it.isNotBlank() }?.let { positive(it, "用户 UID") } ?: 0L)
            "open_image" -> {
                val reference = p.getString("url")
                require(reference.length <= 8192) { "图片地址过长" }
                val uri = Uri.parse(reference)
                val url = when (uri.scheme?.lowercase()) {
                    "http", "https" -> reference
                    "ocmedia" -> provider.access(owner).run { api, session ->
                        requireOwner(); api.avatars(session, listOf(reference))[reference]?.takeIf { it.isNotBlank() } ?: error("图片地址不可用")
                    }
                    else -> resolveLocal(reference).toString()
                }
                Intent(context, MiniImageActivity::class.java).putExtra("owner", owner)
                    .putExtra("url", url).putExtra("title", p.optString("title"))
            }
            "open_chat" -> {
                val type = normalizedType(p.getString("type"))
                val id = positive(p.getString("id"), "会话 ID")
                val dialog = provider.access(owner).run { api, session ->
                    requireOwner()
                    if (type == "direct") {
                        val friend = api.friends(session).firstOrNull { it.id == id } ?: error("对方尚不是好友")
                        requireOwner(); api.openDirect(session, friend)
                    } else api.dialogs(session).firstOrNull { it.group && it.id == id } ?: error("尚未加入该群聊")
                }
                Intent(context, ChatActivity::class.java).putExtra("userId", owner).putExtra("chatId", "$owner:${dialog.id}")
                    .putExtra("chatType", if (type == "group") 2 else 1)
                    .putExtra("chatName", p.optString("title").ifBlank { dialog.title }).putExtra("avatarUrl", dialog.avatar)
            }
            else -> return listOf(null, "当前宿主不支持 oc.$op", "UNSUPPORTED")
        }
        withContext(Dispatchers.Main.immediate) {
            if (op == "open_login") check(!closed && (provider.account.value == null || provider.account.value == owner)) { "旧聊账号已切换" }
            else requireOwner()
            if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        }
        return listOf(true, null)
    }

    override fun close() {
        synchronized(activeLock) {
            if (foreground && provider.account.value == owner) activeChat?.let { chat ->
                runCatching { provider.clearActiveChat("$owner:${chat.id}") }
            }
            activeChat = null
            foreground = false
            closed = true
        }
        scope.cancel()
        snapshot = Snapshot()
        watched.clear()
        requestedUsers.clear()
        staging.toList().forEach { release(it) }
    }

    private fun userJson(raw: JSONObject): JSONObject {
        val id = raw.optLong("user_id", raw.optLong("uid"))
        return JSONObject().put("uid", id.toString()).put("user_id", id.toString())
            .put("ncuid", raw.text("ncuid").ifBlank { raw.text("uid_code") }).put("username", raw.text("username"))
            .put("name", raw.name().ifBlank { id.toString() }).put("title", raw.text("title").ifBlank { raw.text("user_title") })
            .put("title_color", raw.text("title_color")).put("avatar", raw.avatarRef())
            .put("cover", raw.text("cover_url").ifBlank { raw.text("cover") })
            .put("signature", raw.text("signature").ifBlank { raw.text("bio") })
    }

    private fun messageJson(chat: Chat, m: Message, raw: JSONObject?, self: Long, user: JSONObject?): JSONObject {
        val media = m.media
        val ref = if (media != null && media.id > 0) "ocmedia://${chat.id}/${media.id}/orig" else media?.url.orEmpty()
        val thumb = if (media != null && media.thumbId > 0) "ocmedia://${chat.id}/${media.thumbId}/orig" else media?.thumbUrl.orEmpty()
        val kind = if (m.deleted) "recall" else when (m.type) {
            1, 6 -> "text"; 2 -> "image"; 3 -> "voice"; 4 -> "file"; 5 -> "red_packet"; 7 -> "card"; 8 -> "miniapp"; 9 -> "video"; else -> "unknown"
        }
        return JSONObject().put("id", "${chat.id}:${m.seq}").put("local_id", "").put("state", "ok").put("progress", 1)
            .put("chat_type", chat.type).put("chat_id", chat.id.toString()).put("from_uid", m.senderId.toString())
            .put("from_ncuid", user?.text("ncuid").orEmpty()).put("from_name", m.name).put("from_title", m.title)
            .put("from_avatar", m.avatar).put("type", kind).put("body", if (m.deleted) "" else raw?.text("body") ?: m.body)
            .put("text", m.displayText).put("media", if (m.deleted) "" else ref).put("original", if (m.deleted) "" else ref)
            .put("thumb", if (m.deleted) "" else thumb).put("duration", media?.durationMs ?: 0)
            .put("recalled", m.deleted).put("time", seconds(m.createdMs)).put("seq", m.seq.toString()).put("mine", m.senderId == self)
    }

    private fun chat(type: String, id: String) = Chat(normalizedType(type), positive(id, "会话 ID"))
    private fun normalizedType(type: String) = when (type) {
        "direct", "user" -> "direct"
        "group", "g" -> "group"
        else -> throw LuaError("聊天类型必须是 direct 或 group")
    }
    private fun positive(value: String, label: String) = value.toLongOrNull()?.takeIf { it > 0 } ?: throw LuaError("$label 无效")
    private fun seconds(ms: Long) = ms / 1000L
    private fun errorCode(error: Exception) = when (error) {
        is RpcException -> error.code
        is IOException -> "NETWORK"
        is IllegalArgumentException, is LuaError, is org.json.JSONException -> "INVALID_ARGUMENT"
        is UnsupportedOperationException -> "UNSUPPORTED"
        else -> "ERROR"
    }
    private fun failure(op: String, error: String, code: String): List<Any?> = when (op) {
        "load_older" -> listOf(false, 0, false, error, code)
        "send_message", "share_file" -> listOf(false, 0, error, code)
        in chatOperations, in sendOperations, "sync" -> listOf(false, error, code)
        else -> listOf(null, error, code)
    }
    private fun validateMethod(method: String) {
        if (method.isBlank() || method.length > 160 || method.any { it.isWhitespace() || it.isISOControl() }) throw LuaError("RPC 方法名无效")
        if (forbiddenPrefixes.any { method.startsWith(it, ignoreCase = true) } || method.equals("users.bindEmail", true)) throw LuaError("小程序禁止调用 $method")
    }

    private fun objectParams(value: LuaValue): JSONObject {
        if (value.isnil()) return JSONObject()
        if (!value.istable()) throw LuaError("参数必须是表（对象）")
        return toJson(value, 0, true) as? JSONObject ?: throw LuaError("参数必须是表（对象）")
    }
    private fun toJson(value: LuaValue, depth: Int, forceObject: Boolean = false): Any {
        if (depth > 48) throw LuaError("表嵌套过深（或有循环引用）")
        return when {
            value.isnil() -> JSONObject.NULL
            value.isboolean() -> value.toboolean()
            value.type() == LuaValue.TNUMBER -> {
                val number = value.todouble()
                if (!number.isFinite()) throw LuaError("JSON 数字无效")
                if (number == Math.rint(number) && kotlin.math.abs(number) < 9.0e15) number.toLong() else number
            }
            value.type() == LuaValue.TSTRING -> value.tojstring()
            value.istable() -> {
                val table = value.checktable()
                val entries = mutableListOf<Pair<LuaValue, LuaValue>>()
                var key: LuaValue = LuaValue.NIL
                while (true) {
                    val item = table.next(key)
                    key = item.arg1()
                    if (key.isnil()) break
                    if (entries.size >= 10000) throw LuaError("参数表过大")
                    entries += key to item.arg(2)
                }
                val array = !forceObject && entries.isNotEmpty() && entries.all { it.first.isint() && it.first.toint() in 1..entries.size }
                if (array) JSONArray().apply { for (i in 1..entries.size) put(toJson(table.rawget(i), depth + 1)) }
                else JSONObject().apply {
                    for ((k, v) in entries) {
                        if (k.type() != LuaValue.TSTRING) throw LuaError("参数必须是表（对象），键必须是字符串")
                        put(k.tojstring(), toJson(v, depth + 1))
                    }
                }
            }
            else -> throw LuaError("参数只能包含 JSON 数据")
        }
    }
    private fun toLua(value: Any?, depth: Int = 0): LuaValue {
        if (depth > 48) throw LuaError("JSON 嵌套过深")
        return when (value) {
            null, JSONObject.NULL -> LuaValue.NIL
            is Boolean -> LuaValue.valueOf(value)
            is Number -> LuaValue.valueOf(value.toDouble())
            is String -> LuaValue.valueOf(value)
            is JSONObject -> LuaTable().apply {
                for (key in value.keys()) set(key, toLua(value.opt(key), depth + 1))
            }
            is JSONArray -> LuaTable().apply {
                for (i in 0 until value.length()) set(i + 1, toLua(value.opt(i), depth + 1))
            }
            else -> LuaValue.NIL
        }
    }
    private fun values(vararg items: Any?): Varargs = LuaValue.varargsOf(items.map { toLua(it) }.toTypedArray())

    private companion object {
        const val MAX_MESSAGES = 2000
        const val MAX_ATTACHMENT = 64L * 1024 * 1024
        val forbiddenPrefixes = listOf("auth.", "sys.", "oauth.", "open.", "pay.")
        val confirmMethods = setOf("redpacket.send", "chats.dissolve", "chats.transferOwner", "friends.delete", "titles.unlock", "titles.createCustom", "users.updateProfile", "chats.leave", "messages.send", "messages.delete", "moments.create")
        val chatOperations = setOf("load_messages", "load_older", "send_text", "recall", "mark_read")
        val sendOperations = setOf("send_text", "send_image", "send_voice", "send_file", "send_message", "share_file")
        val attachmentOperations = setOf("send_image", "send_voice", "send_file", "share_file", "upload_image")
        val loginRequired = setOf("load_messages", "load_older", "send_text", "send_image", "send_voice", "send_file", "recall")
    }
}
