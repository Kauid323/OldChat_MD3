package com.yhchat.canary.messaging

import com.yhchat.canary.data.model.ChatMessage
import com.yhchat.canary.data.model.Conversation
import com.yhchat.canary.data.model.Contact
import kotlinx.coroutines.flow.StateFlow
import android.net.Uri
import com.yhchat.oldchat.api.Moment
import com.yhchat.oldchat.api.SocialProfile

enum class AttachmentKind { IMAGE, VIDEO, VOICE, FILE }

/** A login saved locally for quick switching; the token stays in the encrypted session store. */
data class LocalAccount(val userId: Long, val name: String)

/** Unread state captured before opening a chat; markRead clears the stored dialog counters. */
data class ChatOpenInfo(val unread: Int = 0, val mentions: Int = 0)

/** Safe for quotes and clipboard actions: never include temporary download URLs. */
fun ChatMessage.attachmentPreview(): String = when (contentType) {
    2 -> "[图片]"
    4 -> "[文件] ${content.fileName.orEmpty()}".trimEnd()
    5 -> content.redPacket?.let { "[红包] ${it.title}" } ?: "[红包]"
    7 -> content.contactCard?.preview ?: "[名片]"
    8 -> content.miniApp?.let { "[小程序] ${it.displayTitle}" } ?: "[小程序]"
    10 -> "[视频]"
    11 -> "[语音]"
    else -> content.text.orEmpty()
}

/** A secondary service owns its credentials and exposes only display models to the app. */
interface ChatProvider {
    fun access(owner: String): com.yhchat.oldchat.api.OldAccess
    val account: StateFlow<String?>
    val connectionOnline: StateFlow<Boolean>
    /** Authoritative live presence only, keyed by account-qualified user ID. Empty while disconnected. */
    val onlineUsers: StateFlow<Set<String>>
    /** Independent from history invalidations; typing pulses must not refetch message history. */
    val typingParticipants: StateFlow<Map<String, List<TypingParticipant>>>
    fun updates(target: String): kotlinx.coroutines.flow.Flow<Unit>
    suspend fun typing(chat: String, on: Boolean)
    /** Current local typing snapshot; null when nobody is typing. Never performs IO. */
    fun typingText(chat: String): String?
    /** Account-qualified chat key, or null to clear the foreground chat. */
    fun setActiveChat(chat: String?)
    /** Clear only this chat; an outgoing screen must not clear a newly resumed screen. */
    fun clearActiveChat(chat: String) { setActiveChat(null) }
    fun owns(id: String): Boolean
    suspend fun restore()
    suspend fun login(identifier: String, password: String)
    suspend fun register(identifier: String, password: String, nickname: String, email: String, emailCode: String) {
        throw UnsupportedOperationException("当前客户端不支持注册旧聊账号")
    }
    suspend fun sendEmailCode(email: String, purpose: String = "register") {
        throw UnsupportedOperationException("当前客户端不支持邮箱验证码")
    }
    suspend fun localAccounts(): List<LocalAccount> = emptyList()
    /** Current avatar URLs for saved local accounts, keyed by user ID. */
    suspend fun localAccountAvatars(): Map<Long, String> = emptyMap()
    suspend fun switchAccount(userId: Long) {
        throw UnsupportedOperationException("当前客户端不支持切换旧聊账号")
    }
    /** Show the login screen to add another account without removing saved accounts. */
    suspend fun startAddAccount() {
        throw UnsupportedOperationException("当前客户端不支持添加旧聊账号")
    }
    suspend fun logout()
    suspend fun profile(user: String, target: Long): SocialProfile
    suspend fun editProfile(user: String, name: String?, bio: String?, avatar: Uri?)
    suspend fun moments(user: String, target: Long?, before: Long?, friendsOnly: Boolean): List<Moment>
    suspend fun post(user: String, body: String, photos: List<Uri>, visibility: Int)
    suspend fun postVideo(user: String, body: String, video: Uri, visibility: Int, progress: (Float) -> Unit)
    suspend fun like(user: String, moment: Moment): Moment
    suspend fun comment(user: String, id: Long, body: String, replyTo: Long?)
    suspend fun removeMoment(user: String, moment: Moment)
    suspend fun conversations(user: String): List<Conversation>
    /** Local unread snapshot taken before the chat starts marking messages read. */
    suspend fun chatOpenInfo(chat: String): ChatOpenInfo? = null
    suspend fun createGroup(user: String, name: String, isPublic: Boolean): String?
    suspend fun contacts(user: String): List<Contact>
    suspend fun resolveChat(user: String, contact: Contact): String
    /** Current OldChat roles keyed by sender ID: 2 = owner, 1 = admin. */
    suspend fun groupRoles(chat: String): Map<String, Int>
    suspend fun history(chat: String, type: Int, before: String?): List<ChatMessage>
    /** Fetch one authoritative newest window before starting any historical backfill. */
    suspend fun refreshHistoryHead(chat: String, type: Int): List<ChatMessage> = history(chat, type, null)
    /** Bounded, cancellable disk prefetch. Does not move the visible history cursor. */
    suspend fun warmHistory(chat: String) {}
    suspend fun refreshAttachments(chat: String, type: Int, sequences: List<Long>): List<ChatMessage>
    suspend fun findMessage(chat: String, type: Int, messageId: String): ChatMessage?
    suspend fun send(chat: String, text: String, quote: ChatMessage? = null, mentions: List<String> = emptyList())
    suspend fun forward(sourceChat: String, destinationChat: String, message: ChatMessage)
    suspend fun sendAttachment(chat: String, uri: android.net.Uri, kind: AttachmentKind, progress: (Float) -> Unit)
    suspend fun recall(chat: String, message: ChatMessage)
    suspend fun setMuted(chat: String, muted: Boolean)
    suspend fun markConversationRead(chat: String)
    suspend fun markRead(chat: String, sequence: Long)
}
