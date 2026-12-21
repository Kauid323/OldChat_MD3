package com.yhchat.canary.messaging.notifications

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import com.yhchat.canary.ui.chat.ChatActivity
import com.yhchat.oldchat.api.Dialog
import com.yhchat.oldchat.api.Message
import com.yhchat.oldchat.api.messageType
import com.yhchat.oldchat.api.quoteBody
import com.yhchat.oldchat.api.rows
import com.yhchat.oldchat.cache.LocalStore
import dagger.hilt.android.qualifiers.ApplicationContext
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

/** Owns notification state only. It never owns a session, token, socket or network client. */
@Singleton
class ChatNotifications @Inject constructor(@ApplicationContext private val context: Context) {
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val prefs = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
    @Volatile internal var appVisible = false
    private var owner: String? = null
    private var activeChat: String? = null
    private val conversations = linkedMapOf<String, Snapshot>()
    private val replying = hashSetOf<String>()
    private val pending = linkedMapOf<String, Pair<Long, JSONObject>>()

    private data class Line(val sender: String, val text: String, val time: Long)
    private data class Snapshot(val target: Target, val lines: List<Line>)

    internal data class Target(
        val owner: String, val chat: String, val title: String, val type: Int,
        val avatar: String?, val sequence: Long
    ) {
        fun put(intent: Intent): Intent = intent.putExtra("userId", owner).putExtra("chatId", chat)
            .putExtra("chatName", title).putExtra("chatType", type).putExtra("avatarUrl", avatar)
            .putExtra("notificationSequence", sequence)

        companion object {
            fun from(intent: Intent): Target? {
                val owner = intent.getStringExtra("userId") ?: return null
                val chat = intent.getStringExtra("chatId") ?: return null
                if (!chat.startsWith("$owner:") || chat.removePrefix("$owner:").toLongOrNull()?.let { it > 0 } != true) return null
                return Target(owner, chat, intent.getStringExtra("chatName").orEmpty().take(200),
                    if (intent.getIntExtra("chatType", 1) == 2) 2 else 1,
                    intent.getStringExtra("avatarUrl"), intent.getLongExtra("notificationSequence", 0))
            }
        }
    }

    fun createChannels() {
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(NotificationChannel(MESSAGES, "聊天消息", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "私聊、群聊消息和通知栏快捷回复"
                lockscreenVisibility = Notification.VISIBILITY_PRIVATE
            })
            manager.createNotificationChannel(NotificationChannel(CONNECTION, "后台消息连接", NotificationManager.IMPORTANCE_LOW).apply {
                description = "保持旧聊消息连接；可在应用设置中关闭后台接收"
                setShowBadge(false)
            })
        }
    }

    fun canNotify(): Boolean = (Build.VERSION.SDK_INT < 33 ||
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) &&
        manager.areNotificationsEnabled()

    @Synchronized
    fun accountChanged(value: String?) {
        if (owner == value && value != null) return
        owner = value
        activeChat = null
        conversations.clear()
        replying.clear()
        pending.clear()
        // Includes notifications posted by a previous process; never leave another account's replies usable.
        manager.activeNotifications.filter { notification ->
            val notificationTag = notification.tag ?: return@filter false
            notificationTag.startsWith(TAG_PREFIX) &&
                (value == null || !notificationTag.startsWith("$TAG_PREFIX$value:"))
        }
            .forEach { manager.cancel(it.tag, it.id) }
    }

    @Synchronized
    fun setActiveChat(chat: String?) {
        activeChat = chat
        if (chat != null) cancelChat(chat)
    }

    @Synchronized
    fun cancelChat(chat: String) {
        conversations.remove(chat)
        pending.keys.filter { it.startsWith("$chat:") }.toList().forEach(pending::remove)
        manager.cancel(tag(chat), MESSAGE_ID)
    }

    @Synchronized
    fun cancelThrough(chat: String, sequence: Long) {
        pending.entries.filter { (key, value) -> key.startsWith("$chat:") &&
            (value.second.optJSONObject("message")?.optLong("seq") ?: 0) <= sequence }
            .map { it.key }.forEach(pending::remove)
        val displayed = conversations[chat]?.target?.sequence ?: manager.activeNotifications
            .firstOrNull { it.tag == tag(chat) && it.id == MESSAGE_ID }
            ?.notification?.extras?.getLong(SEQUENCE_EXTRA, 0) ?: 0
        if (displayed <= sequence) {
            conversations.remove(chat)
            manager.cancel(tag(chat), MESSAGE_ID)
        }
    }

    @Synchronized
    fun clearAccount(account: String) {
        conversations.keys.filter { it.startsWith("$account:") }.toList().forEach(::cancelChat)
        pending.keys.filter { it.startsWith("$account:") }.toList().forEach(pending::remove)
        manager.activeNotifications.filter { it.tag?.startsWith("$TAG_PREFIX$account:") == true }
            .forEach { manager.cancel(it.tag, it.id) }
    }

    fun cancelAllMessages() {
        synchronized(this) {
            conversations.clear()
            pending.clear()
            manager.activeNotifications.filter { it.tag?.startsWith(TAG_PREFIX) == true }
                .forEach { manager.cancel(it.tag, it.id) }
        }
    }

    // This is a notification watermark only. It never marks a conversation as read.
    private fun advanceWatermark(chat: String, sequence: Long): Boolean {
        val key = "seen/$chat"
        if (sequence <= prefs.getLong(key, 0)) return false
        prefs.edit().putLong(key, sequence).commit()
        return true
    }

    /** Called on provider IO only, after AccountCache committed the actual inbound message. */
    @Synchronized
    fun received(account: String, selfUserId: Long, chatId: Long, message: Message, dialog: Dialog?, alreadyRead: Boolean = false) {
        if (owner != account || chatId <= 0 || message.seq <= 0 || message.senderId <= 0 || dialog == null) return
        val chat = "$account:$chatId"
        // Persist even suppressed events so reconnecting/unmuting never replays an old alert.
        if (!advanceWatermark(chat, message.seq)) return
        if (appVisible || message.senderId == selfUserId || message.deleted || alreadyRead || dialog.muted ||
            activeChat == chat || !prefs.getBoolean(ENABLED, true) || !canNotify() || !typeAllowed(message)) return
        val target = Target(account, chat, dialog.title.ifBlank { chatId.toString() }.take(200),
            if (dialog.group) 2 else 1, dialog.avatar.takeIf(String::isNotBlank)?.take(2048), message.seq)
        val previous = conversations[chat]?.lines.orEmpty()
        val line = Line(message.name.ifBlank { message.senderId.toString() }.take(200), message.displayText.take(1800),
            message.createdMs.takeIf { it > 0 } ?: System.currentTimeMillis())
        val snapshot = Snapshot(target, (previous + line).takeLast(8))
        conversations[chat] = snapshot
        // Bound memory for long-running connections with many distinct conversations.
        while (conversations.size > 100) conversations.remove(conversations.keys.first())
        post(snapshot)
    }

    /**
     * Per-type notification gate. A mention always wins when its switch is on (so @ alerts still
     * arrive even with e.g. plain text notifications turned off); a forward/merged-history bundle
     * is judged solely by its own switch, never by the plain-text switch its body otherwise carries.
     * Types without a dedicated switch (voice, file, system) are never filtered here.
     */
    private fun typeAllowed(message: Message): Boolean {
        if (message.mentionsMe && prefs.getBoolean(TYPE_MENTION, true)) return true
        if (message.forward != null) return prefs.getBoolean(TYPE_MERGE, true)
        return when (message.type) {
            1 -> prefs.getBoolean(TYPE_TEXT, true)
            2 -> prefs.getBoolean(TYPE_IMAGE, true)
            5 -> prefs.getBoolean(TYPE_RED_PACKET, true)
            7 -> prefs.getBoolean(TYPE_STICKER, true)
            8 -> prefs.getBoolean(TYPE_MINIAPP, true)
            9 -> prefs.getBoolean(TYPE_VIDEO, true)
            else -> true
        }
    }

    /** Pure local projection: media links are deliberately never resolved for notifications. */
    @Synchronized
    internal fun receivedFrame(account: String, selfUserId: Long, frame: JSONObject, store: LocalStore) {
        if (owner != account || store.owner != selfUserId) return
        val visibleAtReceipt = appVisible
        val dialogs = store.read("dialogs")?.rows("dialogs").orEmpty().associateBy { it.optLong("chat_id") }
        fun incoming(chatId: Long, data: JSONObject) {
            if (chatId <= 0) return
            val item = data.optJSONObject("message") ?: data.takeIf { it.optLong("seq") > 0 } ?: return
            if (item.optLong("chat_id", chatId) != chatId) return
            val row = dialogs[chatId]
            val silent = visibleAtReceipt || appVisible
            if (silent) {
                if (item.optLong("sender_id") > 0) advanceWatermark("$account:$chatId", item.optLong("seq"))
                // Unknown chats still need the provider's pending-dialog refresh. Their
                // saved watermark suppresses the alert even if it finishes in background.
                if (row != null) return
            }
            if (row == null) {
                val seq = item.optLong("seq")
                if (seq <= 0 || item.optLong("sender_id") == selfUserId || item.optBoolean("deleted")) return
                if (activeChat == "$account:$chatId" || !prefs.getBoolean(ENABLED, true) ||
                    seq <= (store.read("read/$chatId")?.optLong("seq") ?: 0)) {
                    if (!silent) advanceWatermark("$account:$chatId", seq)
                    return
                }
                val message = JSONObject()
                listOf("seq", "chat_id", "sender_id", "created_at", "type", "deleted").forEach { key ->
                    if (item.has(key)) message.put(key, item.opt(key))
                }
                message.put("body", item.optString("body").take(5000))
                val dataCopy = JSONObject().put("message", message)
                data.optJSONObject("sender")?.let { sender ->
                    val copy = JSONObject()
                    listOf("nickname", "display_name", "username").forEach { copy.put(it, sender.optString(it).take(200)) }
                    dataCopy.put("sender", copy)
                }
                pending["$account:$chatId:$seq"] = chatId to dataCopy
                while (pending.size > 64) pending.remove(pending.keys.first())
                return
            }
            val dialog = row?.let { Dialog(chatId, it.optString("title"), it.optInt("type") == 2,
                avatar = it.optString("avatar_url"), muted = it.optBoolean("muted")) }
            val senderId = item.optLong("sender_id")
            val members = store.read("members/$chatId")
            val member = members?.rows("members")?.firstOrNull { it.optLong("user_id") == senderId }
            val sender = data.optJSONObject("sender") ?: item.optJSONObject("sender")
                ?: members?.rows("users")?.firstOrNull { it.optLong("user_id") == senderId }
            val name = member?.optString("group_nick").orEmpty().ifBlank {
                sender?.optString("nickname").orEmpty().ifBlank {
                    sender?.optString("display_name").orEmpty().ifBlank { sender?.optString("username").orEmpty() }
                }
            }.ifBlank { senderId.toString() }
            val raw = item.optString("body")
            val text = raw.quoteBody()?.optString("text") ?: raw
            val created = item.optLong("created_at")
            val seq = item.optLong("seq")
            received(account, selfUserId, chatId, Message(seq, senderId, name, "",
                if (created in 1..9_999_999_999L) created * 1000 else created,
                item.messageType(), text, item.optBoolean("deleted")), dialog,
                alreadyRead = seq <= (store.read("read/$chatId")?.optLong("seq") ?: 0))
        }
        when (frame.optString("type")) {
            "msg", "chat" -> incoming(frame.optLong("chat_id").takeIf { it > 0 }
                ?: frame.optJSONObject("message")?.optLong("chat_id") ?: 0L, frame)
            "upd" -> frame.rows("events").forEach { event ->
                val data = event.optJSONObject("payload") ?: return@forEach
                val chatId = event.optLong("chat_id").takeIf { it > 0 }
                    ?: data.optLong("chat_id", data.optJSONObject("message")?.optLong("chat_id") ?: 0)
                when (event.optInt("kind")) {
                    1 -> incoming(chatId, data)
                    2 -> if (chatId > 0) {
                        // AccountCache has already persisted our other device's read
                        // watermark. Never clear messages newer than that known sequence.
                        val read = store.read("read/$chatId")?.optLong("seq") ?: 0L
                        if (read > 0) cancelThrough("$account:$chatId", read)
                    }
                    6 -> cancelChat("$account:$chatId")
                    7 -> if (data.optString("src") == "dialog_settings" && data.optBoolean("muted")) cancelChat("$account:$chatId")
                }
            }
            "msg_delete" -> {
                val chat = "$account:${frame.optLong("chat_id")}"
                pending.remove("$chat:${frame.optLong("seq")}")
                if (conversations[chat]?.target?.sequence == frame.optLong("seq")) cancelChat(chat)
            }
        }
    }

    /** Retry bounded unknown-dialog messages only after the provider refreshes local dialogs. */
    @Synchronized
    internal fun hasPendingDialogs(account: String): Boolean = owner == account && pending.isNotEmpty()

    @Synchronized
    internal fun onDialogsChanged(account: String, store: LocalStore) {
        if (owner != account) return
        val waiting = pending.values.sortedBy { it.second.optJSONObject("message")?.optLong("seq") ?: 0 }
        pending.clear()
        waiting.forEach { (chat, data) ->
            receivedFrame(account, store.owner, JSONObject().put("type", "msg").put("chat_id", chat)
                .put("message", data.getJSONObject("message")).put("sender", data.optJSONObject("sender")), store)
        }
    }

    @Synchronized
    internal fun dismiss(target: Target) {
        if ((conversations[target.chat]?.target?.sequence ?: 0) <= target.sequence) conversations.remove(target.chat)
    }

    @Synchronized
    internal fun beginReply(target: Target): Boolean {
        if (owner != target.owner || !replying.add(target.chat)) return false
        post(conversations[target.chat] ?: Snapshot(target, emptyList()), "正在发送…", allowReply = false)
        return true
    }

    @Synchronized
    internal fun finishReply(target: Target, text: String, success: Boolean) {
        replying.remove(target.chat)
        if (owner != target.owner || activeChat == target.chat) return
        val snapshot = conversations[target.chat] ?: Snapshot(target, emptyList())
        val result = if (success) "已发送：${text.take(160)}" else "未能确认发送结果，请打开会话核实后重试"
        post(snapshot, result, allowReply = success, history = if (success) text else null)
    }

    @Synchronized
    internal fun readFailed(target: Target) {
        if (owner == target.owner && activeChat != target.chat) post(
            conversations[target.chat] ?: Snapshot(target, emptyList()), "标记已读失败，请打开会话重试")
    }

    private fun post(snapshot: Snapshot, status: String? = null, allowReply: Boolean = true, history: String? = null) {
        if (!prefs.getBoolean(ENABLED, true) || !canNotify()) return
        createChannels()
        val target = snapshot.target
        val open = target.put(Intent(context, ChatActivity::class.java)).apply {
            data = identity("open", target)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val content = PendingIntent.getActivity(context, 0, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val dismiss = PendingIntent.getBroadcast(context, 0,
            target.put(Intent(context, ChatNotificationDismissReceiver::class.java)).setData(identity("dismiss", target)),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val builder = builder(MESSAGES).setSmallIcon(com.yhchat.oldchat.R.drawable.ic_chat_notification)
            .setContentTitle(target.title).setContentText(status ?: snapshot.lines.lastOrNull()?.text.orEmpty())
            .setContentIntent(content).setDeleteIntent(dismiss).setAutoCancel(true)
            .setCategory(Notification.CATEGORY_MESSAGE).setVisibility(Notification.VISIBILITY_PRIVATE)
            .addExtras(Bundle().apply { putLong(SEQUENCE_EXTRA, target.sequence) })
            .setOnlyAlertOnce(status != null).setShowWhen(true)
            .setWhen(snapshot.lines.lastOrNull()?.time ?: System.currentTimeMillis())
            .setSubText(status ?: "旧聊消息")
        if (status == null && snapshot.lines.isNotEmpty()) {
            val style = Notification.MessagingStyle("我").setConversationTitle(target.title)
            snapshot.lines.forEach { style.addMessage(it.text, it.time, it.sender) }
            if (Build.VERSION.SDK_INT >= 28) style.setGroupConversation(target.type == 2)
            builder.setStyle(style)
        } else if (status != null) builder.setStyle(Notification.BigTextStyle().bigText(status))
        if (Build.VERSION.SDK_INT < 26) builder.setPriority(Notification.PRIORITY_HIGH)
        if (history != null) builder.setRemoteInputHistory(arrayOf(history.take(1800)))
        if (allowReply && target.chat !in replying) {
            val replyIntent = target.put(Intent(context, ChatNotificationService::class.java)).apply {
                action = ChatNotificationService.ACTION_REPLY
                data = identity("reply", target).buildUpon().appendPath(target.sequence.toString()).build()
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
            val reply = if (Build.VERSION.SDK_INT >= 26) PendingIntent.getForegroundService(context, 0, replyIntent, flags)
                else PendingIntent.getService(context, 0, replyIntent, flags)
            val action = Notification.Action.Builder(android.R.drawable.ic_menu_send, "回复", reply)
                .addRemoteInput(RemoteInput.Builder(REMOTE_REPLY).setLabel("回复 ${target.title}").build())
                .setAllowGeneratedReplies(true)
            if (Build.VERSION.SDK_INT >= 28) action.setSemanticAction(Notification.Action.SEMANTIC_ACTION_REPLY)
            if (Build.VERSION.SDK_INT >= 31) action.setAuthenticationRequired(true)
            builder.addAction(action.build())
        }
        if (target.sequence > 0) {
            val readIntent = target.put(Intent(context, ChatNotificationService::class.java)).apply {
                action = ChatNotificationService.ACTION_READ
                data = identity("read", target).buildUpon().appendPath(target.sequence.toString()).build()
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            val read = if (Build.VERSION.SDK_INT >= 26) PendingIntent.getForegroundService(context, 0, readIntent, flags)
                else PendingIntent.getService(context, 0, readIntent, flags)
            val action = Notification.Action.Builder(android.R.drawable.ic_menu_view, "标记已读", read)
            if (Build.VERSION.SDK_INT >= 28) action.setSemanticAction(Notification.Action.SEMANTIC_ACTION_MARK_AS_READ)
            if (Build.VERSION.SDK_INT >= 31) action.setAuthenticationRequired(true)
            builder.addAction(action.build())
        }
        // The UI may have opened while the notification was being built. Explicit
        // quick-reply and mark-read results still update their existing notifications.
        if (status == null && appVisible) return
        try { manager.notify(tag(target.chat), MESSAGE_ID, builder.build()) } catch (_: SecurityException) { }
    }

    internal fun connectionNotification(online: Boolean): Notification {
        createChannels()
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)
        val builder = builder(CONNECTION).setSmallIcon(com.yhchat.oldchat.R.drawable.ic_chat_notification)
            .setContentTitle("旧聊后台接收已开启")
            .setContentText(if (online) "消息连接正常 · 点按打开旧聊" else "正在连接服务器，暂不能保证实时接收")
            .setCategory(Notification.CATEGORY_SERVICE).setOnlyAlertOnce(true).setOngoing(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE).setShowWhen(false)
        if (launch != null) builder.setContentIntent(PendingIntent.getActivity(context, 0, launch,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
        val stop = PendingIntent.getService(context, 0,
            Intent(context, ChatNotificationService::class.java).setAction(ChatNotificationService.ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        builder.addAction(Notification.Action.Builder(android.R.drawable.ic_menu_close_clear_cancel, "关闭后台接收", stop).build())
        if (Build.VERSION.SDK_INT < 26) builder.setPriority(Notification.PRIORITY_LOW)
        return builder.build()
    }

    private fun builder(channel: String): Notification.Builder =
        if (Build.VERSION.SDK_INT >= 26) Notification.Builder(context, channel) else Notification.Builder(context)

    private fun tag(chat: String) = "$TAG_PREFIX$chat"
    private fun identity(action: String, target: Target): Uri = Uri.Builder().scheme("oldchat-notification")
        .authority(action).appendPath(target.owner).appendPath(target.chat).build()

    companion object {
        const val PREFERENCES = "chat_notifications"
        const val ENABLED = "messages_enabled"
        const val BACKGROUND = "background_enabled"
        // 按消息类型选择是否弹通知；未设置时一律按旧行为放行（默认 true）。
        const val TYPE_TEXT = "notify_type_text"
        const val TYPE_IMAGE = "notify_type_image"
        const val TYPE_STICKER = "notify_type_sticker"
        const val TYPE_RED_PACKET = "notify_type_red_packet"
        const val TYPE_MINIAPP = "notify_type_miniapp"
        const val TYPE_VIDEO = "notify_type_video"
        const val TYPE_MENTION = "notify_type_mention"
        const val TYPE_MERGE = "notify_type_merge"
        internal const val REMOTE_REPLY = "oldchat_reply_text"
        internal const val SERVICE_ID = 0x4f4348
        private const val MESSAGES = "oldchat_messages_v1"
        private const val CONNECTION = "oldchat_connection_v1"
        private const val TAG_PREFIX = "oldchat.message."
        private const val SEQUENCE_EXTRA = "com.yhchat.oldchat.notification.sequence"
        private const val MESSAGE_ID = 1
    }
}
