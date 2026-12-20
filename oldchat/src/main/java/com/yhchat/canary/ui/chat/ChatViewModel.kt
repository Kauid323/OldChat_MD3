package com.yhchat.canary.ui.chat

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import androidx.compose.runtime.mutableStateListOf
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.cachedIn
import com.yhchat.canary.data.model.ChatMessage
import com.yhchat.canary.data.model.MessageContent
import com.yhchat.canary.messaging.AttachmentKind
import com.yhchat.canary.messaging.ChatProvider
import com.yhchat.canary.messaging.ProviderHistorySource
import com.yhchat.oldchat.api.call
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONObject

data class ChatUiState(
    val error: String? = null,
    val newMessageReceived: Boolean = false,
    val chatBackgroundUrl: String? = null,
    val uploadProgress: Float? = null,
    val scrollToMsgId: String? = null,
    val groupRoles: Map<String, Int> = emptyMap(),
    val groupMemberCount: Int = 0,
    val unreadAtOpen: Int = 0,
    val mentionAtOpen: Int = 0
)

@HiltViewModel
class ChatViewModel @Inject constructor(
    @param:ApplicationContext context: Context,
    private val provider: ChatProvider
) : ViewModel() {
    private val state = MutableStateFlow(ChatUiState())
    val uiState = state.asStateFlow()
    val providerAccount = provider.account
    val onlineUsers = provider.onlineUsers
    val typingParticipants = provider.typingParticipants
    suspend fun sendTyping(chatId: String) {
        val chat = current?.takeIf { it.id == chatId && it.active() } ?: return
        try { provider.typing(chat.id, true) }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { /* An ephemeral hint must not fail message composition. */ }
    }
    suspend fun peerForChat(chatId: String): String? {
        val chat = current?.takeIf { it.id == chatId && it.type == 1 && it.active() } ?: return null
        val peer = provider.conversations(chat.user).firstOrNull { it.chatId == chatId }?.peerId
        return peer.takeIf { chat.active() }
    }
    fun usesProvider(chatId: String) = provider.owns(chatId)
    fun detailAccess(chat: String) = provider.access(chat)

    // Each visit has its own identity, even when switching from A to B and back to A.
    private class Chat(val id: String, val type: Int, val user: String) {
        val headReady = CompletableDeferred<Unit>()
    }
    private var current: Chat? = null
    private fun Chat.active() = current === this && providerAccount.value == user
    private val pagingChat = MutableStateFlow<Chat?>(null)
    @Volatile private var pagingSource: ProviderHistorySource? = null
    private val loaded = MutableStateFlow<List<ChatMessage>>(emptyList())
    val loadedPagedMessages = loaded.asStateFlow()
    private val live = mutableStateListOf<ChatMessage>()
    val messages: List<ChatMessage> = live
    val deletedMessageIds = mutableStateListOf<String>()
    val collapsedMessageIds = mutableStateListOf<String>()
    private val expanded = mutableSetOf<String>()
    private val confirmedRecalls = mutableSetOf<String>()
    private var latestSequence = 0L
    private var readSequence = 0L
    private var sendingText: Job? = null
    private var uploadJob: Job? = null
    private var messageJumpJob: Job? = null
    private var jumpTarget: Pair<String, Long>? = null
    private var jumpOverlayId: String? = null
    private val drafts = context.getSharedPreferences("oldchat_drafts", Context.MODE_PRIVATE)
    private val chatPrefs = context.getSharedPreferences("chat_settings", Context.MODE_PRIVATE)
    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "auto_collapse_long_messages") {
            collapsedMessageIds.clear()
            expanded.clear()
            autoCollapse(loaded.value + live)
        }
    }

    init {
        chatPrefs.registerOnSharedPreferenceChangeListener(prefsListener)
    }

    override fun onCleared() {
        chatPrefs.unregisterOnSharedPreferenceChangeListener(prefsListener)
        super.onCleared()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    val pagedMessages = pagingChat.filterNotNull().flatMapLatest { chat ->
        var initialWindow = true
        Pager(
            config = PagingConfig(
                pageSize = 20,
                initialLoadSize = 20,
                prefetchDistance = 1,
                enablePlaceholders = false,
                maxSize = 100
            ),
            pagingSourceFactory = {
                ProviderHistorySource(provider, chat.id, chat.type, initialWindow) { chat.headReady.await() }.also {
                    initialWindow = false
                    if (pagingChat.value === chat) pagingSource = it
                }
            }
        ).flow
    }.cachedIn(viewModelScope)

    suspend fun initChat(chatId: String, chatType: Int, userId: String) {
        if (current?.let { it.id == chatId && it.type == chatType && it.user == userId } == true) return
        cancelUpload()
        sendingText?.cancel()
        messageJumpJob?.cancel()
        jumpTarget = null
        jumpOverlayId = null
        latestSequence = 0L
        readSequence = 0L
        confirmedRecalls.clear()
        expanded.clear()
        collapsedMessageIds.clear()
        deletedMessageIds.clear()
        loaded.value = emptyList()
        live.clear()
        state.value = ChatUiState()
        val chat = Chat(chatId, chatType, userId)
        current = chat
        pagingSource = null
        pagingChat.value = chat
        val info = try {
            provider.chatOpenInfo(chatId)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        if (chat.active()) {
            state.update {
                it.copy(
                    unreadAtOpen = info?.unread?.coerceAtLeast(0) ?: 0,
                    mentionAtOpen = info?.mentions?.coerceAtLeast(0) ?: 0
                )
            }
        }
    }

    fun refreshLatestMessages() {
        pagingSource?.invalidate()
    }

    fun setChatVisible(chatId: String, visible: Boolean) {
        if (!visible) {
            provider.clearActiveChat(chatId)
            return
        }
        val chat = current?.takeIf { it.id == chatId } ?: return
        if (chat.active()) provider.setActiveChat(chatId)
    }

    fun updateLoadedPagedMessages(messages: List<ChatMessage>, clearIfEmpty: Boolean = false) {
        val chat = current ?: return
        // Keep the last window while Paging publishes a transient empty refresh.
        if (messages.isEmpty() && !clearIfEmpty) return
        if (messages.any { it.chatId != chat.id || it.chatType != chat.type }) return
        loaded.value = messages.toList()
        val byId = messages.associateBy { it.msgId }
        live.removeAll { byId[it.msgId] == it && it.msgId !in confirmedRecalls }
        if (jumpOverlayId in byId.keys) jumpOverlayId = null
        latestSequence = maxOf(latestSequence, messages.maxOfOrNull { it.msgSeq ?: 0L } ?: 0L)
        autoCollapse(messages)
    }

    private fun loadedMessage(id: String) = live.firstOrNull { it.msgId == id }
        ?: loaded.value.firstOrNull { it.msgId == id }

    private fun updateMessageOverlay(message: ChatMessage) {
        val id = message.msgId
        if (message.msgDeleteTime == null && id in confirmedRecalls) return
        if (message.msgDeleteTime != null) confirmedRecalls.add(id)
        val index = live.indexOfFirst { it.msgId == id }
        when {
            id !in confirmedRecalls && loaded.value.any { it == message } -> {
                if (index >= 0) live.removeAt(index)
            }
            index < 0 -> live.add(message)
            live[index] != message -> live[index] = message
        }
    }

    /** Collected by ChatScreen only while the conversation is resumed. */
    suspend fun observeGroupRoles(chatId: String, chatType: Int) {
        val chat = current?.takeIf { it.id == chatId && it.type == chatType && it.type == 2 } ?: return
        suspend fun refresh() {
            try {
                val roles = provider.groupRoles(chatId)
                if (chat.active()) state.update { it.copy(groupRoles = roles) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) { }
        }
        suspend fun refreshGroupMemberCount() {
            try {
                val numericChatId = chatId.substringAfterLast(':').toLongOrNull() ?: return
                val info = provider.access(chatId).call(
                    "chats.getInfo",
                    JSONObject().put("chat_id", numericChatId)
                )
                val count = (info.optJSONObject("chat") ?: info).optInt("member_count", 0)
                if (chat.active() && count > 0) {
                    state.update { it.copy(groupMemberCount = count) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) { }
        }
        // Load roles independently from message state; transient failures keep the last known roles.
        com.yhchat.oldchat.cache.Reads.localOnly {
            refresh()
            refreshGroupMemberCount()
        }
        // A cold group-members request must not occupy the newest-message RPC channel first.
        chat.headReady.await()
        refreshGroupMemberCount()
        provider.updates(chatId).collect {
            if (!chat.active()) return@collect
            refresh()
        }
    }

    /** Collected by ChatScreen only while the conversation is resumed. */
    suspend fun observeProvider(chatId: String, chatType: Int, visibleRows: () -> List<ChatMessage>) {
        val chat = current?.takeIf { it.id == chatId && it.type == chatType } ?: return
        var newestFirst = true
        var backfill: Job? = null
        try {
        provider.updates(chatId).collect {
            if (!chat.active()) return@collect
            try {
                val page = if (newestFirst) provider.refreshHistoryHead(chatId, chatType)
                    else provider.history(chatId, chatType, null)
                newestFirst = false
                if (!chat.active()) return@collect
                val latest = page.maxOfOrNull { it.msgSeq ?: 0L } ?: 0L
                val previous = latestSequence
                if (latest > previous && previous > 0L && page.none { it.msgSeq == previous }) {
                    // More than one page arrived while paused. Rebuild the history cursor.
                    refreshLatestMessages()
                }
                for (message in page) {
                    if (message.msgId == jumpOverlayId) jumpOverlayId = null
                    updateMessageOverlay(message)
                }
                if (latest > previous) {
                    latestSequence = latest
                    autoCollapse(page)
                    state.update { it.copy(newMessageReceived = true) }
                }
                chat.headReady.complete(Unit)
                // Publish the newest window before independent IO workers fill disk history.
                if (backfill == null) backfill = viewModelScope.launch {
                    try { provider.warmHistory(chatId) }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { /* Saved history remains usable; scrolling can retry a missing page. */ }
                }
                if (latest > readSequence) {
                    provider.markRead(chatId, latest)
                    if (!chat.active()) return@collect
                    readSequence = latest
                }
                // Older visible media can outlive their signed download URLs.
                val older = visibleRows().mapNotNull { row ->
                    row.msgSeq?.takeIf {
                        row.chatId == chatId && row.msgDeleteTime == null &&
                            row.contentType in setOf(0, 2, 4, 10, 11) &&
                            page.none { fresh -> fresh.msgId == row.msgId }
                    }
                }.distinct()
                if (older.isNotEmpty()) {
                    val refreshed = provider.refreshAttachments(chatId, chatType, older)
                    if (!chat.active()) return@collect
                    for (item in refreshed) {
                        val original = loadedMessage(item.msgId) ?: continue
                        if (original.msgDeleteTime == null && original != item) updateMessageOverlay(item)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                chat.headReady.complete(Unit)
                if (chat.active()) state.update { it.copy(error = e.message ?: "接收消息失败") }
            }
        }
        } finally {
            backfill?.cancel()
        }
    }

    fun saveCurrentReadPosition() {
        val chat = current ?: return
        val latest = latestSequence
        if (!chat.active() || latest <= readSequence) return
        viewModelScope.launch {
            try {
                provider.markRead(chat.id, latest)
                if (chat.active()) readSequence = maxOf(readSequence, latest)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (chat.active()) state.update { it.copy(error = e.message ?: "同步已读失败") }
            }
        }
    }

    fun isMyMessage(message: ChatMessage) = message.sender.chatId == current?.user

    // OldChat builds quotes from the source message. Never send preview strings or signed URLs.
    @Suppress("UNUSED_PARAMETER")
    fun sendMessage(
        text: String,
        quoteMsgId: String? = null,
        quoteMsgText: String? = null,
        quoteImageUrl: String? = null,
        quoteImageName: String? = null,
        quoteVideoUrl: String? = null,
        quoteVideoTime: Long? = null,
        mentionedIds: List<String>? = null,
        onSuccess: () -> Unit = {},
        onError: (String) -> Unit = {},
        isSendTextAllowEmptySetting: Boolean = false
    ) {
        val chat = current ?: return
        if (!chat.active() || sendingText?.isActive == true || text.isBlank()) return
        sendingText = viewModelScope.launch {
            try {
                val quote = quoteMsgId?.takeIf { it.isNotBlank() }?.let { id ->
                    val source = loadedMessage(id) ?: provider.findMessage(chat.id, chat.type, id)
                    source?.takeIf { it.msgDeleteTime == null && id !in confirmedRecalls }
                        ?: error("原消息已不可用，请取消引用后重试")
                }
                if (!chat.active()) return@launch
                provider.send(chat.id, text, quote, if (chat.type == 2) mentionedIds.orEmpty() else emptyList())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (chat.active()) {
                    val reason = e.message ?: "消息发送失败"
                    state.update { it.copy(error = reason) }
                    onError(reason)
                }
                return@launch
            }
            if (!chat.active()) return@launch
            refreshLatestMessages()
            onSuccess()
        }
    }

    fun recallMessage(msgId: String, originalMessage: ChatMessage? = null) {
        val chat = current ?: return
        val source = loadedMessage(msgId) ?: originalMessage?.takeIf { it.msgId == msgId } ?: return
        if (!chat.active() || source.msgDeleteTime != null || msgId in confirmedRecalls) return
        viewModelScope.launch {
            try {
                provider.recall(chat.id, source)
                if (!chat.active()) return@launch
                updateMessageOverlay(source.copy(
                    msgDeleteTime = System.currentTimeMillis(),
                    quoteMsgId = null,
                    content = MessageContent(text = "[消息已撤回]")
                ))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (chat.active()) state.update { it.copy(error = e.message ?: "撤回失败") }
            }
        }
    }

    fun forwardMessage(destinationChat: String, message: ChatMessage, onSuccess: () -> Unit = {}) {
        val chat = current ?: return
        if (!chat.active() || !usesProvider(chat.id) || destinationChat == chat.id || message.msgDeleteTime != null) return
        viewModelScope.launch {
            try {
                provider.forward(chat.id, destinationChat, message)
                if (chat.active()) onSuccess()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (chat.active()) state.update { it.copy(error = e.message ?: "转发失败") }
            }
        }
    }

    fun loadMessageByIdAndScroll(quoteMsgId: String, targetMsgSeq: Long? = null) {
        val chat = current ?: return
        if (!chat.active()) return
        val target = quoteMsgId to (targetMsgSeq ?: -1L)
        if (jumpTarget == target && messageJumpJob?.isActive == true) return
        messageJumpJob?.cancel()
        jumpTarget = target
        state.update { it.copy(scrollToMsgId = null) }
        messageJumpJob = viewModelScope.launch {
            try {
                val source = loadedMessage(quoteMsgId) ?: provider.findMessage(chat.id, chat.type, quoteMsgId)
                coroutineContext.ensureActive()
                if (!chat.active()) return@launch
                if (source == null || source.msgDeleteTime != null || quoteMsgId in confirmedRecalls) {
                    state.update { it.copy(error = "原消息已撤回或不可用") }
                    return@launch
                }
                if (loadedMessage(quoteMsgId) == null) {
                    jumpOverlayId?.let { previous ->
                        if (previous !in confirmedRecalls) live.removeAll { it.msgId == previous }
                    }
                    updateMessageOverlay(source)
                    autoCollapse(listOf(source))
                    jumpOverlayId = quoteMsgId
                }
                state.update { it.copy(scrollToMsgId = quoteMsgId) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (chat.active()) state.update { it.copy(error = e.message ?: "无法定位消息") }
            }
        }
    }

    private fun ChatMessage.isUnreadCandidate(chat: Chat): Boolean =
        msgDeleteTime == null && content.systemNotice == null && sender.chatId != chat.user

    /** Find the first unread incoming message, loading older history pages if needed. */
    suspend fun findUnreadTarget(count: Int): ChatMessage? {
        val chat = current?.takeIf { it.active() } ?: return null
        if (count <= 0) return null
        var remaining = count
        val seen = mutableSetOf<String>()
        fun consume(rows: List<ChatMessage>): ChatMessage? {
            for (message in rows.sortedByDescending { it.msgSeq ?: it.sendTime }) {
                if (message.msgId.isBlank() || !seen.add(message.msgId)) continue
                if (!message.isUnreadCandidate(chat)) continue
                remaining--
                if (remaining == 0) return message
            }
            return null
        }
        consume(loaded.value + live)?.let { return it }
        var before: String? = null
        // No page cap: a large unread count (thousands of messages in an inactive
        // chat) must still be reachable. The loop itself terminates once history
        // runs out (empty page) or stops advancing (repeated anchor).
        while (remaining > 0) {
            if (!chat.active()) return null
            val page = provider.history(chat.id, chat.type, before)
            if (page.isEmpty()) break
            consume(page)?.let { return it }
            val next = page.lastOrNull()?.msgId ?: break
            if (next == before) break
            before = next
        }
        return null
    }

    /** Find an incoming @ message, skipping any mentions already handled by the UI. */
    suspend fun findMentionTarget(excludeIds: Set<String>): ChatMessage? {
        val chat = current?.takeIf { it.active() } ?: return null
        fun ChatMessage.isCandidate() =
            mentionsMe && msgId !in excludeIds && isUnreadCandidate(chat)
        (loaded.value + live).sortedBy { it.msgSeq ?: it.sendTime }
            .firstOrNull { it.isCandidate() }?.let { return it }
        var before: String? = null
        // No page cap, same reasoning as findUnreadTarget above.
        while (true) {
            if (!chat.active()) return null
            val page = provider.history(chat.id, chat.type, before)
            if (page.isEmpty()) break
            page.filter { it.isCandidate() }.minByOrNull { it.msgSeq ?: it.sendTime }?.let { return it }
            val next = page.lastOrNull()?.msgId ?: break
            if (next == before) break
            before = next
        }
        return null
    }

    // Only text supports quoting. Leave the pending quote in the composer for the next text.
    @Suppress("UNUSED_PARAMETER")
    fun uploadAndSendImage(
        context: Context, imageUri: Uri, quoteMsgId: String? = null, quoteMsgText: String? = null,
        quoteImageUrl: String? = null, quoteImageName: String? = null,
        quoteVideoUrl: String? = null, quoteVideoTime: Long? = null
    ): Job = startAttachmentUpload(imageUri, AttachmentKind.IMAGE)

    @Suppress("UNUSED_PARAMETER")
    fun uploadAndSendFile(
        context: Context, fileUri: Uri, quoteMsgId: String? = null, quoteMsgText: String? = null,
        quoteImageUrl: String? = null, quoteImageName: String? = null,
        quoteVideoUrl: String? = null, quoteVideoTime: Long? = null
    ): Job = startAttachmentUpload(fileUri, AttachmentKind.FILE)

    @Suppress("UNUSED_PARAMETER")
    fun uploadAndSendVideo(
        context: Context, videoUri: Uri, quoteMsgId: String? = null, quoteMsgText: String? = null,
        quoteImageUrl: String? = null, quoteImageName: String? = null,
        quoteVideoUrl: String? = null, quoteVideoTime: Long? = null
    ): Job = startAttachmentUpload(videoUri, AttachmentKind.VIDEO)

    fun sendVoiceAttachment(chat: String, uri: Uri) {
        if (current?.id == chat) startAttachmentUpload(uri, AttachmentKind.VOICE)
    }

    private fun startAttachmentUpload(uri: Uri, kind: AttachmentKind): Job {
        val chat = current
        cancelUpload()
        return viewModelScope.launch(start = CoroutineStart.LAZY) {
            val owner = coroutineContext[Job]
            if (uploadJob !== owner) return@launch
            val progress = Channel<Float>(Channel.CONFLATED)
            val collector = launch {
                for (fraction in progress) {
                    if (uploadJob === owner) state.update { it.copy(uploadProgress = fraction.coerceIn(0f, 1f)) }
                }
            }
            try {
                check(chat != null && chat.active()) { "聊天未初始化或账号已切换" }
                state.update { it.copy(uploadProgress = 0f) }
                provider.sendAttachment(chat.id, uri, kind) { progress.trySend(it) }
                coroutineContext.ensureActive()
                if (chat.active() && uploadJob === owner) refreshLatestMessages()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (uploadJob === owner) state.update { it.copy(error = e.message ?: "发送附件失败") }
            } finally {
                progress.cancel()
                collector.cancel()
                if (uploadJob === owner) {
                    uploadJob = null
                    state.update { it.copy(uploadProgress = null) }
                }
            }
        }.also {
            uploadJob = it
            it.start()
        }
    }

    fun cancelUpload() {
        uploadJob?.cancel()
        uploadJob = null
        state.update { it.copy(uploadProgress = null) }
    }

    // Provider chat IDs include the owning account. Drafts stay local to this installation.
    fun saveDraft(content: String) {
        val chat = current ?: return
        drafts.edit().putString("${chat.type}:${chat.id}", content).apply()
    }

    fun getDraft(chatId: String, chatType: Int): String? = drafts.getString("$chatType:$chatId", null)

    fun clearDraft() {
        val chat = current ?: return
        drafts.edit().remove("${chat.type}:${chat.id}").apply()
    }

    fun loadChatBackground(context: Context, chatId: String) {
        if (current?.id != chatId) return
        val backgrounds = context.getSharedPreferences("chat_backgrounds", Context.MODE_PRIVATE)
        val url = backgrounds.getString(chatId, null) ?: backgrounds.getString("all", null)
        state.update { it.copy(chatBackgroundUrl = url) }
    }

    fun toggleMessageCollapse(msgId: String) {
        if (collapsedMessageIds.remove(msgId)) {
            expanded.add(msgId)
        } else {
            expanded.remove(msgId)
            collapsedMessageIds.add(msgId)
        }
    }

    private fun autoCollapse(messages: List<ChatMessage>) {
        if (!chatPrefs.getBoolean("auto_collapse_long_messages", true)) return
        for (message in messages) {
            if (message.content.forward != null) continue
            val threshold = when (message.contentType) {
                1, 3 -> 800
                8 -> 1500
                else -> continue
            }
            val id = message.msgId
            if (message.content.text.orEmpty().length >= threshold && id !in expanded && id !in collapsedMessageIds) {
                collapsedMessageIds.add(id)
            }
        }
    }

    fun resetNewMessageFlag() = state.update { it.copy(newMessageReceived = false) }
    fun clearScrollToMsgId() = state.update { it.copy(scrollToMsgId = null) }
    fun clearError() = state.update { it.copy(error = null) }
}
