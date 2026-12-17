package com.yhchat.canary.messaging.notifications

import android.app.Service
import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import com.yhchat.canary.messaging.ChatProvider
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Keeps the existing singleton provider alive; this service never opens another WebSocket. */
@AndroidEntryPoint
class ChatNotificationService : Service() {
    @Inject lateinit var provider: ChatProvider
    @Inject lateinit var notifications: ChatNotifications
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var foregroundReady = false
    private var restored = false
    private var pendingReplies = 0
    private val prefs by lazy { getSharedPreferences(ChatNotifications.PREFERENCES, Context.MODE_PRIVATE) }

    override fun onCreate() {
        super.onCreate()
        try {
            val notification = notifications.connectionNotification(provider.connectionOnline.value)
            if (Build.VERSION.SDK_INT >= 34) startForeground(ChatNotifications.SERVICE_ID, notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            else startForeground(ChatNotifications.SERVICE_ID, notification)
            foregroundReady = true
            prefs.edit().remove("background_error").apply()
        } catch (_: IllegalStateException) {
            unavailable()
        } catch (_: SecurityException) {
            unavailable()
        }
    }

    private fun unavailable() {
        prefs.edit().putString("background_error", "系统未允许启动后台连接，请返回应用重试").apply()
        stopSelf()
    }

    private var observing = false

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!foregroundReady) {
            if (intent?.action == ACTION_REPLY || intent?.action == ACTION_READ) android.widget.Toast.makeText(this,
                "系统未允许处理通知操作，请打开旧聊重试", android.widget.Toast.LENGTH_LONG).show()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_STOP) {
            prefs.edit().putBoolean(ChatNotifications.BACKGROUND, false).apply()
            stopSelf()
            return START_NOT_STICKY
        }
        val read = intent?.action == ACTION_READ
        val target = if (intent != null && (intent.action == ACTION_REPLY || read)) ChatNotifications.Target.from(intent) else null
        val reply = if (target != null && intent != null && !read) RemoteInput.getResultsFromIntent(intent)
            ?.getCharSequence(ChatNotifications.REMOTE_REPLY)?.toString()?.trim() else null
        if (target != null && ((read && target.sequence > 0) || !reply.isNullOrBlank())) {
            pendingReplies++
            scope.launch {
                try {
                    provider.restore()
                    // Both checks are essential after process death or account switching.
                    if (provider.account.value != target.owner || !provider.owns(target.chat)) {
                        notifications.cancelChat(target.chat)
                        return@launch
                    }
                    if (read) {
                        provider.markRead(target.chat, target.sequence)
                        notifications.cancelThrough(target.chat, target.sequence)
                    } else {
                        val text = reply ?: return@launch
                        if (!notifications.beginReply(target)) return@launch
                        var sent = false
                        try {
                            provider.send(target.chat, text)
                            sent = true
                        } finally {
                            notifications.finishReply(target, text, sent)
                        }
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    // Includes restore failures. Never retry an ambiguous write automatically.
                    if (read) notifications.readFailed(target)
                    else notifications.finishReply(target, reply.orEmpty(), false)
                    if (provider.account.value == null) android.widget.Toast.makeText(this@ChatNotificationService,
                        "无法恢复登录状态，请打开旧聊后重试", android.widget.Toast.LENGTH_LONG).show()
                } finally {
                    pendingReplies--
                    stopIfNotNeeded()
                }
            }
        }
        if (!observing) {
            observing = true
            scope.launch {
                try {
                    provider.restore()
                    restored = true
                    provider.account.collectLatest { owner ->
                        if (owner == null) {
                            stopIfNotNeeded()
                        } else {
                            // shareIn in the singleton provider shares this with UI observers.
                            provider.updates(owner).collect { }
                        }
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    prefs.edit().putString("background_error", "恢复消息连接失败，请重新打开旧聊").apply()
                    stopSelf()
                }
            }
            scope.launch {
                provider.connectionOnline.collect { online ->
                    if (foregroundReady) try {
                        getSystemService(android.app.NotificationManager::class.java)
                            .notify(ChatNotifications.SERVICE_ID, notifications.connectionNotification(online))
                    } catch (_: SecurityException) { }
                }
            }
        }
        stopIfNotNeeded()
        // Android may restart an eligible killed sticky service. No intent/reply is redelivered.
        return if (prefs.getBoolean(ChatNotifications.BACKGROUND, true)) START_STICKY else START_NOT_STICKY
    }

    private fun stopIfNotNeeded() {
        if (pendingReplies == 0 && (!prefs.getBoolean(ChatNotifications.BACKGROUND, true) ||
                (restored && provider.account.value == null))) stopSelf()
    }

    override fun onDestroy() {
        foregroundReady = false
        scope.cancel()
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        internal const val ACTION_REPLY = "com.yhchat.oldchat.notification.REPLY"
        internal const val ACTION_READ = "com.yhchat.oldchat.notification.READ"
        internal const val ACTION_STOP = "com.yhchat.oldchat.notification.STOP"
    }
}

/** Swiping a notification away dismisses its presentation, and never marks a chat read. */
@AndroidEntryPoint
class ChatNotificationDismissReceiver : BroadcastReceiver() {
    @Inject lateinit var notifications: ChatNotifications

    override fun onReceive(context: Context, intent: Intent) {
        ChatNotifications.Target.from(intent)?.let(notifications::dismiss)
    }
}
