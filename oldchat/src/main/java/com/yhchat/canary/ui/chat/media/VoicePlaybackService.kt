package com.yhchat.canary.ui.chat.media

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import androidx.core.app.NotificationCompat
import androidx.media.app.NotificationCompat.MediaStyle
import com.yhchat.oldchat.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Foreground host for [VoicePlayback]. It keeps the process alive and provides the
 * MediaStyle notification, lock-screen metadata and headset/Bluetooth controls.
 */
class VoicePlaybackService : Service() {
    companion object {
        private const val CHANNEL_ID = "oldchat_voice_playback"
        private const val NOTIFICATION_ID = 0x4f4356
        internal const val ACTION_TOGGLE = "com.yhchat.oldchat.action.VOICE_TOGGLE"
        internal const val ACTION_PLAY = "com.yhchat.oldchat.action.VOICE_PLAY"
        internal const val ACTION_PAUSE = "com.yhchat.oldchat.action.VOICE_PAUSE"
        internal const val ACTION_STOP = "com.yhchat.oldchat.action.VOICE_STOP"
        internal const val ACTION_NEXT = "com.yhchat.oldchat.action.VOICE_NEXT"
        internal const val ACTION_PREV = "com.yhchat.oldchat.action.VOICE_PREV"
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var mediaSession: MediaSessionCompat
    private lateinit var manager: NotificationManager
    private var foreground = false
    private var destroyed = false

    override fun onCreate() {
        super.onCreate()
        VoicePlayback.init(this)
        manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        createChannel()
        mediaSession = MediaSessionCompat(this, "OldChatVoicePlayback").apply {
            @Suppress("DEPRECATION")
            setFlags(
                MediaSessionCompat.FLAG_HANDLES_MEDIA_BUTTONS or
                    MediaSessionCompat.FLAG_HANDLES_TRANSPORT_CONTROLS
            )
            setCallback(object : MediaSessionCompat.Callback() {
                override fun onPlay() = VoicePlayback.resume()
                override fun onPause() = VoicePlayback.pause()
                override fun onStop() = VoicePlayback.stopActive()
                override fun onSkipToNext() = VoicePlayback.next()
                override fun onSkipToPrevious() = VoicePlayback.previous()
                override fun onSeekTo(pos: Long) = VoicePlayback.seekTo(pos)
            })
            isActive = false
        }
        scope.launch {
            VoicePlayback.status.collect { status -> onStatusChanged(status) }
        }
        scope.launch {
            var lastNotificationSecond = -1L
            while (isActive) {
                delay(1_000L)
                val status = VoicePlayback.status.value
                if (status.current == null) {
                    lastNotificationSecond = -1L
                    continue
                }
                updateSessionState(status)
                val second = VoicePlayback.positionMs.value / 1_000L
                val changed = status.state == VoicePlayback.State.Playing || second != lastNotificationSecond
                if (foreground && status.state != VoicePlayback.State.Loading && changed) {
                    lastNotificationSecond = second
                    try {
                        manager.notify(NOTIFICATION_ID, buildNotification(status))
                    } catch (_: SecurityException) {
                        // The system can revoke notification permission while playing.
                    }
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_TOGGLE -> VoicePlayback.playPause()
            ACTION_PLAY -> VoicePlayback.resume()
            ACTION_PAUSE -> VoicePlayback.pause()
            ACTION_STOP -> VoicePlayback.stopActive()
            ACTION_NEXT -> VoicePlayback.next()
            ACTION_PREV -> VoicePlayback.previous()
        }
        val status = VoicePlayback.status.value
        if (status.current == null) {
            stopForegroundAndSelf()
        } else {
            updateSession(status)
            ensureForeground(status)
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    @Suppress("DEPRECATION")
    override fun onDestroy() {
        destroyed = true
        scope.cancel()
        if (VoicePlayback.status.value.current != null) VoicePlayback.stopActive()
        runCatching { mediaSession.isActive = false }
        runCatching { mediaSession.release() }
        if (foreground) {
            runCatching { stopForeground(true) }
            foreground = false
        }
        super.onDestroy()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "语音播放",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "语音消息后台播放与播放控制"
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            manager.createNotificationChannel(channel)
        }
    }

    private fun onStatusChanged(status: VoicePlayback.Status) {
        if (destroyed) return
        if (status.current == null) {
            mediaSession.isActive = false
            stopForegroundAndSelf()
            return
        }
        mediaSession.isActive = true
        updateSession(status)
        ensureForeground(status)
    }

    private fun updateSession(status: VoicePlayback.Status) {
        val track = status.current ?: return
        mediaSession.setMetadata(
            MediaMetadataCompat.Builder()
                .putString(MediaMetadataCompat.METADATA_KEY_TITLE, track.title.ifBlank { "语音消息" })
                .putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_TITLE, track.title.ifBlank { "语音消息" })
                .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, "语音消息")
                .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, track.durationMs.coerceAtLeast(0L))
                .build()
        )
        updateSessionState(status)
    }

    private fun updateSessionState(status: VoicePlayback.Status) {
        val state = when (status.state) {
            VoicePlayback.State.Playing -> PlaybackStateCompat.STATE_PLAYING
            VoicePlayback.State.Paused -> PlaybackStateCompat.STATE_PAUSED
            VoicePlayback.State.Loading -> PlaybackStateCompat.STATE_BUFFERING
            VoicePlayback.State.Idle -> PlaybackStateCompat.STATE_STOPPED
        }
        val actions = PlaybackStateCompat.ACTION_PLAY or
            PlaybackStateCompat.ACTION_PAUSE or
            PlaybackStateCompat.ACTION_PLAY_PAUSE or
            PlaybackStateCompat.ACTION_STOP or
            PlaybackStateCompat.ACTION_SEEK_TO or
            PlaybackStateCompat.ACTION_SKIP_TO_NEXT or
            PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS
        mediaSession.setPlaybackState(
            PlaybackStateCompat.Builder()
                .setActions(actions)
                .setState(
                    state,
                    VoicePlayback.positionMs.value.coerceAtLeast(0L),
                    if (status.state == VoicePlayback.State.Playing) 1f else 0f
                )
                .build()
        )
    }

    private fun ensureForeground(status: VoicePlayback.Status) {
        if (status.current == null || destroyed) return
        val notification = buildNotification(status)
        if (!foreground) {
            try {
                startForeground(NOTIFICATION_ID, notification)
                foreground = true
            } catch (_: Exception) {
                // Missing permission or a rejected FGS start: stay alive only while the
                // UI process is alive instead of crashing the player.
                foreground = false
            }
        } else {
            try {
                manager.notify(NOTIFICATION_ID, notification)
            } catch (_: SecurityException) {
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun stopForegroundAndSelf() {
        try {
            if (foreground) {
                stopForeground(true)
                foreground = false
            }
            manager.cancel(NOTIFICATION_ID)
        } catch (_: Exception) {
        }
        stopSelf()
    }

    private fun buildNotification(status: VoicePlayback.Status): Notification {
        val track = status.current ?: return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_voice_playback)
            .setContentTitle("语音播放")
            .setContentText("已停止")
            .build()
        val playing = status.state == VoicePlayback.State.Playing
        val content = when (status.state) {
            VoicePlayback.State.Playing -> "正在播放"
            VoicePlayback.State.Paused -> "已暂停"
            VoicePlayback.State.Loading -> "正在加载…"
            VoicePlayback.State.Idle -> "已停止"
        }
        fun action(code: Int, icon: Int, title: String, action: String): NotificationCompat.Action {
            val intent = Intent(this, VoicePlaybackService::class.java).setAction(action)
            val pending = PendingIntent.getService(
                this,
                code,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            return NotificationCompat.Action(icon, title, pending)
        }

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_voice_playback)
            .setContentTitle(track.title.ifBlank { "语音消息" })
            .setContentText(content)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .addAction(action(1, android.R.drawable.ic_media_previous, "上一条", ACTION_PREV))
            .addAction(
                if (playing) action(2, android.R.drawable.ic_media_pause, "暂停", ACTION_PAUSE)
                else action(2, android.R.drawable.ic_media_play, "播放", ACTION_PLAY)
            )
            .addAction(action(3, android.R.drawable.ic_menu_close_clear_cancel, "停止", ACTION_STOP))
            .addAction(action(4, android.R.drawable.ic_media_next, "下一条", ACTION_NEXT))
            .setStyle(
                MediaStyle()
                    .setMediaSession(mediaSession.sessionToken)
                    .setShowActionsInCompactView(0, 1, 3)
            )

        val launch = packageManager.getLaunchIntentForPackage(packageName)
        if (launch != null) {
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            val open = PendingIntent.getActivity(
                this,
                0,
                launch,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.setContentIntent(open)
        }
        val duration = track.durationMs.coerceAtLeast(0L)
        val position = VoicePlayback.positionMs.value.coerceIn(0L, duration.coerceAtLeast(0L))
        if (duration > 0L && status.state != VoicePlayback.State.Loading) {
            val max = duration.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            val progress = position.coerceAtMost(Int.MAX_VALUE.toLong()).toInt().coerceAtMost(max)
            builder.setProgress(max, progress, false)
        }
        return builder.build()
    }
}
