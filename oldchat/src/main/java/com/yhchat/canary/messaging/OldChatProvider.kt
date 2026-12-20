package com.yhchat.canary.messaging

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.net.Uri
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import com.yhchat.oldchat.wire.OldChatTransport
import com.yhchat.oldchat.cache.AccountCache
import com.yhchat.oldchat.cache.LocalStore
import com.yhchat.canary.messaging.notifications.ChatNotifications
import com.yhchat.oldchat.api.Moment
import com.yhchat.canary.data.model.ChatMessage
import com.yhchat.canary.data.model.Conversation
import com.yhchat.canary.data.model.Contact
import com.yhchat.oldchat.RpcException
import com.yhchat.oldchat.api.Friend
import com.yhchat.oldchat.api.OldChatApi
import com.yhchat.oldchat.api.requireMediaId
import com.yhchat.oldchat.api.uploadMedia
import com.yhchat.oldchat.api.Session
import com.yhchat.oldchat.api.Quote
import com.yhchat.oldchat.api.Message
import com.yhchat.oldchat.api.groupRoles
import com.yhchat.oldchat.api.rows
import com.yhchat.oldchat.api.avatarRef
import com.yhchat.oldchat.api.name as profileName
import org.json.JSONObject
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import com.yhchat.oldchat.wire.OldChatSocket
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object MessagingModule {
    @Provides @Singleton
    fun provideChatProvider(@ApplicationContext context: Context, notifications: ChatNotifications): ChatProvider =
        OldChatProvider(OldChatTransport(), OldChatSessionStore(context), context, notifications)
}

internal class OldChatProvider(
    private val transport: OldChatTransport,
    private val store: OldChatSessionStore,
    private val context: Context,
    private val notifications: ChatNotifications = ChatNotifications(context)
) : ChatProvider {
    private val active = MutableStateFlow<String?>(null)
    override val account = active.asStateFlow()
    private val lock = Mutex()
    private val sessions = MutableStateFlow<Session?>(null)
    private val session get() = sessions.value
    private val socket = OldChatSocket()
    private val connected = MutableStateFlow<Session?>(null)
    private val providerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    override val connectionOnline = combine(connected, sessions) { connection, current ->
        connection != null && connection === current
    }.stateIn(providerScope, SharingStarted.Eagerly, false)
    private class Update(val owner: Session, val chat: Long?)
    private class TypingUser(var name: String, val expires: Long, val group: Boolean, var avatarUrl: String = "")
    private val typingLock = Any()
    private val typingUsers = linkedMapOf<String, LinkedHashMap<Long, TypingUser>>()
    private val liveOnlineUsers = MutableStateFlow<Set<String>>(emptySet())
    override val onlineUsers = liveOnlineUsers.asStateFlow()
    private val liveTypingParticipants = MutableStateFlow<Map<String, List<TypingParticipant>>>(emptyMap())
    override val typingParticipants = liveTypingParticipants.asStateFlow()
    private val typingUpdates = MutableSharedFlow<Update>(extraBufferCapacity = 32)
    @Volatile private var activeChat: String? = null
    private class ActiveRead(val owner: Session, val chat: String) {
        var pending = 0L
        var attempted = 0L
        var running = false
    }
    private var activeRead: ActiveRead? = null

    // One account-bound connection shared by the UI and the background receiving service.
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val changes = sessions.flatMapLatest { current ->
        if (current == null) emptyFlow<Update>() else channelFlow<Update> {
            val sync = AccountMessageSync()
            val syncRequests = Channel<Unit>(Channel.CONFLATED)
            val syncContext = currentCoroutineContext()
            fun initialBaseline(): Boolean {
                val cursor = current.cache.store.read("sync/pts")
                return cursor == null || cursor.optBoolean("initial_baseline", false)
            }
            val baseline = AtomicBoolean(initialBaseline())
            fun checkSyncActive() {
                syncContext.ensureActive()
                check(session === current) { "旧聊账号已切换" }
            }
            fun persisted(frame: JSONObject, notify: Boolean) {
                checkSyncActive()
                current.cache.event(frame)
                synchronized(typingLock) {
                    if (notify && session === current) notifications.receivedFrame(current.key, current.userId, frame, current.cache.store)
                }
                updateTyping(current, frame)
                updatePresence(current, frame)
                if (notify) readActiveIncoming(current, frame)
            }
            launch {
                for (ignored in syncRequests) {
                    try {
                        checkSyncActive()
                        if (current.cache.store.read("dialogs") == null || notifications.hasPendingDialogs(current.key)) {
                            com.yhchat.oldchat.cache.Reads.force { current.api.dialogs(current) }
                            checkSyncActive()
                            synchronized(typingLock) {
                                if (session === current) notifications.onDialogsChanged(current.key, current.cache.store)
                            }
                        }
                        val result = sync.catchUp(current, ::checkSyncActive, ::persisted) { notify ->
                            // A server-trimmed update log must be recovered before committing its new pts.
                            val dialogs = com.yhchat.oldchat.cache.Reads.strictRefresh { current.api.dialogs(current) }
                            for (dialog in dialogs.filter { it.unread > 0 }) {
                                checkSyncActive()
                                val page = current.cache.refreshHistoryHead(dialog.id, current.token, checkActive = ::checkSyncActive)
                                if (notify) for (row in page.rows("messages").sortedBy { (it.optJSONObject("message") ?: it).optLong("seq") }) {
                                    val frame = JSONObject().put("type", "msg").put("chat_id", dialog.id)
                                        .put("message", row.optJSONObject("message") ?: row)
                                        .put("sender", row.optJSONObject("sender"))
                                    synchronized(typingLock) {
                                        if (session === current) notifications.receivedFrame(current.key, current.userId, frame, current.cache.store)
                                    }
                                }
                            }
                            checkSyncActive()
                            synchronized(typingLock) {
                                if (session === current) notifications.onDialogsChanged(current.key, current.cache.store)
                            }
                        }
                        baseline.set(initialBaseline())
                        if (session === current) send(Update(current, null))
                        if (result.hasMore) {
                            delay(1_000L)
                            syncRequests.trySend(Unit)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: RpcException) {
                        if (e.code == "UNAUTHORIZED") expire(current)
                    } catch (_: Exception) {
                        // The durable pts stays at the last committed batch. The next tick retries reads.
                    }
                }
            }
            launch {
                while (isActive) { delay(60_000L); syncRequests.trySend(Unit) }
            }
            var backoff = 1_000L
            try {
                while (currentCoroutineContext().isActive && session === current) {
                    try {
                        socket.events(current.token, sync.cursor(current)).catch { error ->
                            if (error is RpcException && error.code == "UNAUTHORIZED") expire(current)
                            else if (error !is Exception || error is CancellationException) throw error
                        }.collect { frame ->
                            if (session !== current) return@collect
                            // First-login WS replay follows the same silent baseline as RPC replay.
                            persisted(frame, !baseline.get())
                            if (frame.optString("type") in setOf("hello_ok", "upd") || notifications.hasPendingDialogs(current.key)) {
                                syncRequests.trySend(Unit)
                            }
                            val chat = frame.optLong("chat_id").takeIf { it > 0 && frame.optString("type") != "upd" }
                            connected.value = current
                            backoff = 1_000L
                            if (frame.optString("type") !in setOf("typing", "presence", "presence_batch")) send(Update(current, chat))
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: RpcException) {
                        if (e.code == "UNAUTHORIZED") expire(current)
                    } catch (_: Exception) {
                        // Disk/network failure: reconnect from the durable cursor instead of losing the receiver.
                    } finally {
                        connected.compareAndSet(current, null)
                        clearRealtime(current)
                    }
                    delay(backoff)
                    backoff = (backoff * 2).coerceAtMost(30_000L)
                }
            } finally {
                syncRequests.close()
                connected.compareAndSet(current, null)
                clearRealtime(current)
            }
        }
    }.shareIn(providerScope, SharingStarted.WhileSubscribed(1_500L))

    override fun updates(target: String): Flow<Unit> = channelFlow {
        val current = session ?: return@channelFlow
        val isList = target == current.key
        if (!isList && !target.startsWith("${current.key}:")) return@channelFlow
        val listener = launch {
            changes.collect { event ->
                if (event.owner === current && (isList || event.chat == null || target == "${current.key}:${event.chat}")) {
                    send(Unit)
                }
            }
        }
        val typingListener = launch {
            typingUpdates.collect { event ->
                if (event.owner === current && (isList || target == "${current.key}:${event.chat}")) send(Unit)
            }
        }
        send(Unit)
        val interval = 15_000L
        var elapsed = 0L
        while (isActive && current === session) {
            delay(interval)
            elapsed += interval
            if (connected.value !== current || elapsed >= 60_000L) {
                send(Unit)
                elapsed = 0L
            }
        }
        listener.cancel()
        typingListener.cancel()
    }.conflate()

    override suspend fun typing(chat: String, on: Boolean) = withContext(Dispatchers.IO) {
        lock.withLock {
            val current = session ?: error("请先登录旧聊")
            requireChat(current, chat)
            // The protocol has no typing-off frame; peers expire the last typing pulse.
            if (on && connected.value === current) socket.sendTyping(current.token, chat.numericId())
            Unit
        }
    }

    override fun typingText(chat: String): String? = synchronized(typingLock) {
        val current = session ?: return@synchronized null
        if (!validChat(current, chat)) return@synchronized null
        val users = typingUsers[chat] ?: return@synchronized null
        val now = SystemClock.elapsedRealtime()
        val expired = users.entries.removeAll { it.value.expires <= now }
        if (users.isEmpty()) { typingUsers.remove(chat); publishTypingLocked(); return@synchronized null }
        if (expired) publishTypingLocked()
        val active = users.values.toList()
        if (!active.first().group) "对方正在输入" else when (active.size) {
            1 -> "${active[0].name} 正在输入"
            2 -> "${active[0].name}、${active[1].name} 正在输入"
            else -> "${active[0].name}、${active[1].name} 等${active.size}人正在输入"
        }
    }

    override fun setActiveChat(chat: String?) = synchronized(typingLock) {
        val current = session
        if (chat != null) requireChat(current ?: error("请先登录旧聊"), chat)
        // Declaring a visible chat alone never marks its pre-existing history as read.
        if (chat != activeChat) activeRead = if (chat == null || current == null) null else ActiveRead(current, chat)
        activeChat = chat
        notifications.setActiveChat(chat)
    }

    override fun clearActiveChat(chat: String) = synchronized(typingLock) {
        if (activeChat == chat) setActiveChat(null)
    }

    private fun readActiveIncoming(current: Session, frame: JSONObject) {
        fun received(id: Long, message: JSONObject?) {
            if (id <= 0 || message == null || message.optLong("sender_id") == current.userId) return
            val seq = message.optLong("seq")
            if (seq <= 0) return
            val state = synchronized(typingLock) {
                val candidate = activeRead ?: return
                if (session !== current || candidate.owner !== current ||
                    activeChat != "${current.key}:$id" || candidate.chat != activeChat) return
                candidate.pending = maxOf(candidate.pending, seq)
                if (candidate.running || candidate.pending <= candidate.attempted) return
                candidate.running = true
                candidate
            }
            providerScope.launch {
                while (true) {
                    val target = synchronized(typingLock) {
                        if (session !== current || activeRead !== state || activeChat != state.chat ||
                            state.pending <= state.attempted) {
                            state.running = false
                            return@launch
                        }
                        state.pending.also { state.attempted = it }
                    }
                    try {
                        // Use only this event's Session/token, never a newly selected account.
                        // AccountCache serializes read watermarks and skips already read seqs.
                        val visible = synchronized(typingLock) {
                            session === current && activeRead === state && activeChat == state.chat
                        }
                        if (!visible) return@launch
                        current.api.read(current, id, target)
                        if (session === current && activeChat == state.chat) typingUpdates.tryEmit(Update(current, id))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: RpcException) {
                        if (e.code == "UNAUTHORIZED") expire(current)
                    } catch (_: Exception) {
                        // Do not replay an ambiguous read. A newer received seq can advance it.
                    }
                }
            }
        }
        when (frame.optString("type")) {
            "msg" -> {
                val message = frame.optJSONObject("message")
                received(frame.optLong("chat_id").takeIf { it > 0 } ?: message?.optLong("chat_id") ?: 0L, message)
            }
            "upd" -> for (event in frame.rows("events")) {
                if (event.optInt("kind") != 1) continue
                val message = event.optJSONObject("payload")?.optJSONObject("message")
                received(event.optLong("chat_id").takeIf { it > 0 } ?: message?.optLong("chat_id") ?: 0L, message)
            }
        }
    }

    private fun validChat(current: Session, chat: String) = chat.startsWith("${current.key}:") &&
        chat.removePrefix("${current.key}:").toLongOrNull()?.let { it > 0 } == true

    private fun requireChat(current: Session, chat: String) {
        require(validChat(current, chat)) { "旧聊账号或会话无效" }
    }

    /** All these snapshots are ephemeral. Never infer a green dot from cached friends/messages. */
    private fun updatePresence(current: Session, frame: JSONObject) = synchronized(typingLock) {
        if (session !== current) return@synchronized
        val type = frame.optString("type")
        val presences = when (type) {
            "hello_ok" -> frame.optJSONArray("friend_presences")
            "presence_batch" -> frame.optJSONArray("presences")
            else -> null
        }
        val ids = when (type) {
            "hello_ok" -> frame.optJSONArray("online_friends")
            "presence_batch" -> frame.optJSONArray("online_ids")
            else -> null
        }
        fun online(row: JSONObject, default: Boolean): Boolean {
            val present = row.optBoolean("online", default)
            val status = row.optString("status", if (present) "online" else "offline").trim().lowercase()
            return present && status !in setOf("offline", "invisible", "busy")
        }
        when (type) {
            "presence" -> {
                val id = frame.optLong("user_id").takeIf { it > 0 } ?: return@synchronized
                val key = "oldchat:$id"
                liveOnlineUsers.value = if (online(frame, false)) liveOnlineUsers.value + key else liveOnlineUsers.value - key
            }
            "hello_ok", "presence_batch" -> {
                if (type == "presence_batch" && presences == null && ids == null) return@synchronized
                val next = linkedSetOf<String>()
                if (presences != null) for (index in 0 until presences.length()) {
                    val row = presences.optJSONObject(index) ?: continue
                    val id = row.optLong("user_id")
                    if (id > 0 && online(row, true)) next += "oldchat:$id"
                } else if (ids != null) for (index in 0 until ids.length()) {
                    val id = ids.optLong(index)
                    if (id > 0) next += "oldchat:$id"
                }
                liveOnlineUsers.value = next
            }
            else -> Unit
        }
    }

    private fun publishTypingLocked() {
        val now = SystemClock.elapsedRealtime()
        liveTypingParticipants.value = typingUsers.mapNotNull { (chat, users) ->
            val visible = users.entries.filter { it.value.expires > now }.map { (uid, user) ->
                TypingParticipant("oldchat:$uid", user.name, user.avatarUrl)
            }
            if (visible.isEmpty()) null else chat to visible
        }.toMap()
    }

    private fun clearRealtime(current: Session) = synchronized(typingLock) {
        if (session !== current) return@synchronized
        liveOnlineUsers.value = emptySet()
        typingUsers.clear()
        publishTypingLocked()
    }

    private fun updateTyping(current: Session, frame: JSONObject) {
        val chat = frame.optLong("chat_id")
        if (frame.optString("type") == "typing") {
            val uid = frame.optLong("user_id")
            if (chat <= 0 || uid <= 0 || uid == current.userId) return
            val key = "${current.key}:$chat"
            // Resolve display names here on IO; synchronous typingText only reads memory.
            val store = current.cache.store
            val dialog = store.read("dialogs")?.rows("dialogs")?.firstOrNull { it.optLong("chat_id") == chat }
            val members = store.read("members/$chat")
            val member = members?.rows("members")?.firstOrNull { it.optLong("user_id") == uid }
            val user = members?.rows("users")?.firstOrNull { it.optLong("user_id") == uid }
                ?: store.read("profile/$uid")?.let { it.optJSONObject("user") ?: it }
                ?: store.read("friends")?.rows("friends")?.map { it.optJSONObject("user") ?: it }
                    ?.firstOrNull { it.optLong("user_id", it.optLong("uid")) == uid }
            val name = member?.optString("group_nick").orEmpty().ifBlank {
                user?.optString("nickname").orEmpty().ifBlank {
                    user?.optString("display_name").orEmpty().ifBlank { user?.optString("username").orEmpty() }
                }
            }.ifBlank { uid.toString() }.take(80)
            val record = TypingUser(name, SystemClock.elapsedRealtime() + 9500, dialog?.optInt("type") == 2)
            synchronized(typingLock) {
                if (session !== current) return
                if (typingUsers.size >= 64 && key !in typingUsers) typingUsers.remove(typingUsers.keys.first())
                val users = typingUsers.getOrPut(key) { linkedMapOf() }
                if (users.size >= 32 && uid !in users) users.remove(users.keys.first())
                users[uid]?.let { previous ->
                    record.avatarUrl = previous.avatarUrl
                    if (name == uid.toString()) record.name = previous.name
                }
                users[uid] = record
                publishTypingLocked()
            }
            // Avatar resolution must not block processing subsequent WS frames. Publish identity
            // immediately, then enrich only if this exact typing pulse still owns the record.
            providerScope.launch {
                try {
                    if (session !== current) return@launch
                    // Group typing pulses carry only IDs. Resolve missing metadata through the
                    // same account-scoped profile cache as normal user detail reads.
                    val details = user ?: current.api.rpc.call("users.profile", JSONObject().put("user_id", uid), current.token)
                        .let { it.optJSONObject("user") ?: it }
                        .takeIf { it.optLong("user_id", it.optLong("uid")) == uid }
                    val ref = details?.avatarRef().orEmpty()
                    val avatar = if (ref.isBlank()) "" else current.api.avatars(current, listOf(ref))[ref].orEmpty()
                    synchronized(typingLock) {
                        if (session === current && typingUsers[key]?.get(uid) === record && record.expires > SystemClock.elapsedRealtime()) {
                            if (name == uid.toString()) record.name = details?.profileName().orEmpty().ifBlank { name }.take(80)
                            record.avatarUrl = avatar
                            publishTypingLocked()
                        }
                    }
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { /* Placeholder avatar remains; presence is never guessed. */ }
            }
            providerScope.launch {
                delay(9500)
                synchronized(typingLock) {
                    val users = typingUsers[key]
                    if (session === current && users != null && users[uid] === record) {
                        users.remove(uid)
                        if (users.isEmpty()) typingUsers.remove(key)
                        publishTypingLocked()
                        true
                    } else false
                }
            }
        } else {
            fun clear(id: Long, message: JSONObject?) {
                if (id <= 0 || message == null) return
                val uid = message.optLong("sender_id")
                synchronized(typingLock) {
                    if (session !== current) false else {
                        val removed = typingUsers["${current.key}:$id"]?.remove(uid) != null
                        if (removed) publishTypingLocked()
                        removed
                    }
                }
            }
            if (frame.optString("type") == "msg") {
                val message = frame.optJSONObject("message")
                clear(chat.takeIf { it > 0 } ?: message?.optLong("chat_id") ?: 0L, message)
            }
            if (frame.optString("type") == "upd") for (event in frame.rows("events")) {
                if (event.optInt("kind") != 1) continue
                val message = event.optJSONObject("payload")?.optJSONObject("message")
                clear(event.optLong("chat_id").takeIf { it > 0 } ?: message?.optLong("chat_id") ?: 0L, message)
            }
        }
    }

    private suspend fun expire(current: Session) = lock.withLock {
        if (session === current) {
            val next = runCatching { store.remove(current.userId) }.getOrNull()
            publish(next)
        }
    }
    private val Session.key get() = "oldchat:$userId"
    override fun owns(id: String) = id.startsWith("oldchat:")

    private fun publish(value: Session?) {
        socket.disconnect()
        if (value != null) {
            val disk = LocalStore(context.noBackupFilesDir, value.userId)
            value.cache = AccountCache(disk, transport)
            value.api = OldChatApi(value.cache)
        }
        com.yhchat.oldchat.cache.MediaCache.active = value?.cache?.resources?.also { resources ->
            resources.downloadAvailable = { key ->
                com.yhchat.canary.ui.chat.media.AttachmentDownload(context).available(resources, key)
            }
        }
        com.yhchat.oldchat.home.ImageUtils.install(context)
        synchronized(typingLock) {
            typingUsers.clear()
            liveOnlineUsers.value = emptySet()
            liveTypingParticipants.value = emptyMap()
            activeChat = null
            activeRead = null
            sessions.value = value
            notifications.accountChanged(value?.key)
        }
        active.value = value?.key
    }

    override suspend fun restore() = withContext(Dispatchers.IO) {
        lock.withLock {
            if (session == null) publish(runCatching { store.load() }.getOrNull())
        }
    }

    override suspend fun login(identifier: String, password: String) = withContext(Dispatchers.IO) {
        lock.withLock {
            val result = OldChatApi(transport).login(identifier, password, Build.MODEL, "Android ${Build.VERSION.RELEASE}")
            store.save(result)
            publish(result)
        }
    }

    override suspend fun register(identifier: String, password: String, nickname: String,
                                  email: String, emailCode: String) = withContext(Dispatchers.IO) {
        lock.withLock {
            val result = OldChatApi(transport).register(identifier, password, nickname, email, emailCode,
                Build.MODEL, "Android ${Build.VERSION.RELEASE}")
            store.save(result)
            publish(result)
        }
    }

    override suspend fun sendEmailCode(email: String, purpose: String) = withContext(Dispatchers.IO) {
        OldChatApi(transport).sendEmailCode(email, purpose)
    }

    override suspend fun localAccounts(): List<LocalAccount> = withContext(Dispatchers.IO) {
        store.accounts()
    }

    override suspend fun localAccountAvatars(): Map<Long, String> = withContext(Dispatchers.IO) {
        val saved = store.sessions()
        if (saved.isEmpty()) return@withContext emptyMap()
        val api = OldChatApi(transport)
        coroutineScope {
            saved.map { savedSession ->
                async {
                    savedSession.userId to runCatching {
                        api.social.profile(savedSession, savedSession.userId).avatar
                    }.getOrDefault("")
                }
            }.awaitAll().filter { it.second.isNotBlank() }.toMap()
        }
    }

    override suspend fun switchAccount(userId: Long) = withContext(Dispatchers.IO) {
        lock.withLock {
            if (session?.userId != userId) {
                val next = store.activate(userId) ?: throw IllegalStateException("本机未保存该账号，请重新登录")
                publish(next)
            }
        }
    }

    override suspend fun startAddAccount() = withContext(Dispatchers.IO) {
        lock.withLock { publish(null) }
    }

    override suspend fun logout() = withContext(Dispatchers.IO) {
        val previous: Session? = lock.withLock {
            val old = session ?: return@withLock null
            val next = runCatching { store.remove(old.userId) }.getOrNull()
            publish(next)
            old
        }
        if (previous != null) runCatching { previous.api.logout(previous) }
        Unit
    }

    // Chat keys include the owning account. A restored activity must never use another login.
    private suspend fun <T> request(id: String, call: (Session) -> T): T = withContext(Dispatchers.IO) {
        val current = lock.withLock { session } ?: throw IllegalStateException("请先登录旧聊")
        check(id == current.key || (id.startsWith("${current.key}:") &&
            id.removePrefix("${current.key}:").toLongOrNull()?.let { it > 0 } == true)) { "旧聊账号或会话无效" }
        try {
            val result = call(current)
            check(lock.withLock { current === session }) { "旧聊账号已切换" }
            result
        } catch (error: RpcException) {
            if (error.code == "UNAUTHORIZED") expire(current)
            throw error
        }
    }

    override fun access(owner: String) = object : com.yhchat.oldchat.api.OldAccess {
        override suspend fun <T> run(block: (OldChatApi, Session) -> T): T = request(owner) { block(it.api, it) }
        override suspend fun upload(uri: Uri): String {
            var id = 0L
            withPhotos(owner, listOf(uri), false) { _, photos -> id = photos.single().requireMediaId() }
            return id.toString()
        }
    }

    override suspend fun profile(user: String, target: Long) = request(user) { it.api.social.profile(it, target) }

    private suspend fun withPhotos(user: String, photos: List<Uri>, avatar: Boolean, moment: Boolean = false,
                                   send: (Session, List<org.json.JSONObject>) -> Unit) {
        val job = currentCoroutineContext()
        request(user) { account ->
            fun checkActive() {
                job.ensureActive()
                check(session === account) { "旧聊账号已切换" }
            }
            val results = mutableListOf<org.json.JSONObject>()
            for (uri in photos) {
                withUploadFile(context, uri, AttachmentKind.IMAGE, ::checkActive) { file, image ->
                    require(!avatar || file.length() <= 5L * 1024 * 1024) { "头像不能超过 5 MB" }
                    val ready = if (moment) prepareMomentPhoto(file, image) else image
                    checkActive()
                    results += account.api.uploadPhoto(account, file, ready, ::checkActive)
                }
            }
            checkActive()
            send(account, results)
        }
    }

    override suspend fun editProfile(user: String, name: String?, bio: String?, avatar: Uri?) =
        withPhotos(user, listOfNotNull(avatar), true) { account, photos -> account.api.social.edit(account, name, bio, photos.firstOrNull()?.requireMediaId()) }

    override suspend fun moments(user: String, target: Long?, before: Long?, friendsOnly: Boolean) =
        request(user) { it.api.social.moments(it, target, before, friendsOnly) }

    override suspend fun post(user: String, body: String, photos: List<Uri>, visibility: Int) =
        withPhotos(user, photos, false, moment = true) { account, results -> account.api.social.post(account, body, results, visibility) }

    override suspend fun postVideo(user: String, body: String, video: Uri, visibility: Int, progress: (Float) -> Unit) {
        require(visibility in 0..2)
        val job = currentCoroutineContext()
        request(user) { account ->
            fun checkActive() {
                job.ensureActive()
                check(session === account) { "旧聊账号已切换" }
            }
            withUploadFile(context, video, AttachmentKind.VIDEO, ::checkActive, maxBytes = 25L * 1024 * 1024) { file, media ->
                require(media.width > 0 && media.height > 0) { "请选择可读取的视频文件" }
                withMomentVideoThumbnail(file) { cover, coverMedia ->
                    checkActive()
                    val thumbnailId = if (cover != null && coverMedia != null) {
                        account.api.uploadPhoto(account, cover, coverMedia, ::checkActive).requireMediaId()
                    } else 0L
                    checkActive()
                    val result = account.api.rpc.uploadMedia(account, file, media) { value ->
                        checkActive(); progress(.08f + .87f * value)
                    }
                    val id = result.requireMediaId()
                    checkActive()
                    val payload = org.json.JSONObject().put("media_id", id).put("duration_ms", media.durationMs)
                        .put("width", media.width).put("height", media.height).put("size", file.length())
                    if (thumbnailId > 0) payload.put("thumb_media_id", thumbnailId)
                    progress(.98f)
                    account.api.social.postVideo(account, body, payload, visibility)
                    progress(1f)
                }
            }
        }
    }

    override suspend fun like(user: String, moment: Moment) = request(user) { it.api.social.like(it, moment) }
    override suspend fun comment(user: String, id: Long, body: String, replyTo: Long?) =
        request(user) { it.api.social.comment(it, id, body, replyTo) }
    override suspend fun removeMoment(user: String, moment: Moment) = request(user) { it.api.social.remove(it, moment) }

    override suspend fun conversations(user: String) = request(user) { account ->
        val api = account.api
        val dialogs = api.dialogs(account)
        val friends = if (dialogs.any { !it.group }) api.dialogFriends(account) else emptyList()
        val byId = friends.associateBy { it.id }
        val byChat = friends.filter { it.chatId > 0 }.associateBy { it.chatId }
        val avatars = api.avatars(account, dialogs.map { it.avatar } + friends.map { it.avatar })
        dialogs.map { dialog ->
            val peer = if (dialog.group) null else byId[dialog.peer] ?: byChat[dialog.id]
            Conversation(chatId = "$user:${dialog.id}", chatType = if (dialog.group) 2 else 1,
                name = dialog.title, chatContent = dialog.preview, timestampMs = dialog.activityMs,
                timestamp = dialog.activityMs / 1000, unreadMessage = dialog.unread,
                at = if (dialog.mentioned) 1 else 0, avatarUrl = avatars[dialog.avatar].orEmpty().ifBlank { avatars[peer?.avatar.orEmpty()].orEmpty() },
                displayTag = peer?.takeIf { it.title.isNotBlank() }?.let {
                    com.yhchat.canary.data.model.MessageTag(it.id, it.title, it.color)
                },
                doNotDisturb = if (dialog.muted) 1 else 0,
                peerId = if (dialog.group) null else (dialog.peer.takeIf { it > 0 } ?: peer?.id)?.let { "oldchat:$it" })
        }
    }

    override suspend fun chatOpenInfo(chat: String): ChatOpenInfo? = withContext(Dispatchers.IO) {
        val current = session ?: return@withContext null
        if (!validChat(current, chat)) return@withContext null
        val id = chat.substringAfterLast(':').toLongOrNull() ?: return@withContext null
        val row = current.cache.store.read("dialogs")?.rows("dialogs")
            ?.firstOrNull { it.optLong("chat_id") == id } ?: return@withContext null
        ChatOpenInfo(row.optInt("unread").coerceIn(0, 9999), row.optInt("mentions").coerceAtLeast(0))
    }

    override suspend fun createGroup(user: String, name: String, isPublic: Boolean) = request(user) { account ->
        account.api.createGroup(account, name, isPublic)?.let { "$user:$it" }
    }

    override suspend fun contacts(user: String) = request(user) { account ->
        val api = account.api
        val people = api.friends(account)
        val groups = api.dialogs(account).filter { it.group }
        val avatars = api.avatars(account, people.map { it.avatar } + groups.map { it.avatar })
        val friends = people.map {
            val target = if (it.chatId > 0) "$user:${it.chatId}" else "$user:peer:${it.id}"
            Contact(target, it.name, avatars[it.avatar].orEmpty(), providerPeer = it.id)
        }
        friends + groups.map {
            Contact("$user:${it.id}", it.title, avatars[it.avatar].orEmpty(), chatType = 2)
        }
    }

    override suspend fun resolveChat(user: String, contact: Contact) = request(user) { account ->
        if (!contact.chatId.startsWith("$user:peer:")) contact.chatId else {
            val friend = Friend(contact.chatId.numericId(), contact.name, contact.avatarUrl, 0)
            "$user:${account.api.openDirect(account, friend).id}"
        }
    }

    private fun List<Message>.toChatMessages(chat: String, type: Int, account: Session): List<ChatMessage> {
        val avatars = account.api.avatars(account, map { it.avatar })
        return map { it.toChatMessage(chat, type, account.userId, avatars[it.avatar].orEmpty()) }
    }

    private fun String.sequenceIn(chat: String): Long {
        val seq = numericId()
        require(seq > 0 && this == "$chat:$seq") { "消息不属于当前会话" }
        return seq
    }

    override suspend fun groupRoles(chat: String) = request(chat) { account ->
        account.api.groupRoles(account, chat.numericId()).mapKeys { (id, _) -> "oldchat:$id" }
    }

    override suspend fun history(chat: String, type: Int, before: String?) = request(chat) { account ->
        val anchor = before?.sequenceIn(chat) ?: 0L
        account.api.history(account, chat.numericId(), anchor).filter { anchor == 0L || it.seq < anchor }
            .toChatMessages(chat, type, account)
    }

    override suspend fun refreshHistoryHead(chat: String, type: Int): List<ChatMessage> = withContext(Dispatchers.IO) {
        val current = lock.withLock { session } ?: error("请先登录旧聊")
        requireChat(current, chat)
        val job = currentCoroutineContext()
        fun checkActive() {
            job.ensureActive()
            check(session === current) { "旧聊账号已切换" }
        }
        try {
            val page = current.cache.refreshHistoryHead(chat.numericId(), current.token, checkActive = ::checkActive)
            checkActive()
            val messages = current.api.parsePage(current, chat.numericId(), page).toChatMessages(chat, type, current)
            checkActive()
            messages
        } catch (e: RpcException) {
            if (e.code == "UNAUTHORIZED") expire(current)
            throw e
        }
    }

    override suspend fun warmHistory(chat: String) = withContext(Dispatchers.IO) {
        val current = lock.withLock { session } ?: return@withContext
        requireChat(current, chat)
        val job = currentCoroutineContext()
        try {
            current.cache.warmHistory(chat.numericId(), current.token, checkActive = {
                job.ensureActive()
                check(session === current) { "旧聊账号已切换" }
            })
        } catch (e: RpcException) {
            if (e.code == "UNAUTHORIZED") expire(current)
            throw e
        }
    }

    override suspend fun refreshAttachments(chat: String, type: Int, sequences: List<Long>) = request(chat) { account ->
        account.api.refreshMedia(account, chat.numericId(), sequences).toChatMessages(chat, type, account)
    }

    override suspend fun findMessage(chat: String, type: Int, messageId: String) = request(chat) { account ->
        val seq = messageId.sequenceIn(chat)
        require(seq < Long.MAX_VALUE)
        account.api.history(account, chat.numericId(), seq + 1).filter { it.seq == seq }
            .toChatMessages(chat, type, account).firstOrNull()
    }

    override suspend fun send(chat: String, text: String, quote: ChatMessage?, mentions: List<String>) = request(chat) { account ->
        val ref = quote?.let {
            require(it.chatId == chat && it.msgDeleteTime == null) { "原消息不可引用" }
            val kind = when (it.contentType) {
                1 -> "text"
                2 -> "image"
                4 -> "resource"
                10 -> "video"
                11 -> "voice"
                else -> error("原消息不可引用")
            }
            Quote(it.msgId.sequenceIn(chat), it.sender.chatId.sequenceIn("oldchat"), it.sender.name,
                it.attachmentPreview(), kind)
        }
        account.api.send(account, chat.numericId(), text, ref, mentions.map { it.sequenceIn("oldchat") })
    }

    override suspend fun forward(sourceChat: String, destinationChat: String, message: ChatMessage) = request(destinationChat) { account ->
        require(sourceChat.startsWith("${account.key}:") && message.chatId == sourceChat && message.msgDeleteTime == null) {
            "只能转发当前旧聊账号中的有效消息"
        }
        val sourceSeq = message.msgId.sequenceIn(sourceChat)
        account.api.forward(account, destinationChat.numericId(), sourceChat.numericId(), sourceSeq)
    }

    override suspend fun sendAttachment(chat: String, uri: android.net.Uri, kind: AttachmentKind, progress: (Float) -> Unit) {
        val job = currentCoroutineContext()
        request(chat) { account ->
            fun checkActive() {
                job.ensureActive()
                check(session === account) { "旧聊账号已切换" }
            }
            withUploadFile(context, uri, kind, ::checkActive) { file, upload ->
                checkActive()
                account.api.sendMedia(account, chat.numericId(), file, upload) { fraction ->
                    checkActive()
                    progress(fraction)
                }
            }
        }
    }

    override suspend fun recall(chat: String, message: ChatMessage) = request(chat) { account ->
        require(message.chatId == chat && message.sender.chatId == account.key && message.msgDeleteTime == null) {
            "只能撤回自己在当前会话发送的消息"
        }
        account.api.recall(account, chat.numericId(), message.msgId.sequenceIn(chat))
    }

    override suspend fun setMuted(chat: String, muted: Boolean) = request(chat) { account ->
        val api = account.api
        // setSettings writes folded too. Preserve the current setting from the server.
        val dialog = api.dialogs(account).firstOrNull { it.id == chat.numericId() } ?: error("会话不存在")
        api.setMuted(account, dialog, muted)
        if (muted) notifications.cancelChat(chat)
    }

    override suspend fun markConversationRead(chat: String) = request(chat) { account ->
        val api = account.api
        val id = chat.numericId()
        val top = api.dialogs(account).firstOrNull { it.id == id }?.topSeq?.takeIf { it > 0 }
            ?: api.history(account, id).firstOrNull()?.seq ?: error("未找到可读消息")
        api.read(account, id, top)
        notifications.cancelThrough(chat, top)
    }

    override suspend fun markRead(chat: String, sequence: Long) = request(chat) {
        it.api.read(it, chat.numericId(), sequence)
        notifications.cancelThrough(chat, sequence)
    }

    private fun String.numericId() = substringAfterLast(':').toLong()
}
