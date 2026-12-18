package com.yhchat.canary.ui.chat.media

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.yhchat.oldchat.cache.MediaCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** One playable voice note. The key stays stable when a signed URL is refreshed. */
data class VoiceTrack(
    val chatId: String,
    val messageId: String,
    val url: String,
    val title: String,
    val durationMs: Long,
    val chatType: Int = 1
) {
    val key: String get() = "$chatId:$messageId"
    val owner: String get() = chatId.substringBeforeLast(':', chatId)
}

/**
 * Process-wide voice playback controller. Playback survives chat screens because the
 * foreground [VoicePlaybackService] owns the notification and MediaSession, while the
 * queue and the MediaPlayer live in this singleton shared by the UI and the service.
 */
object VoicePlayback {
    enum class State { Idle, Loading, Playing, Paused }

    enum class Mode(val label: String) {
        Single("单曲播放"),
        Sequential("顺序播放"),
        RepeatOne("单曲循环"),
        RepeatAll("列表循环"),
        Shuffle("随机播放")
    }

    data class Status(
        val current: VoiceTrack? = null,
        val state: State = State.Idle,
        val queue: List<VoiceTrack> = emptyList(),
        val mode: Mode = Mode.Sequential
    )

    private const val MAX_QUEUE_SIZE = 200
    private const val PREFERENCES = "voice_playback"
    private const val MODE_KEY = "mode"
    private const val PROGRESS_PREFIX = "progress:"

    private val _status = MutableStateFlow(Status())
    val status: StateFlow<Status> = _status.asStateFlow()

    private val _positionMs = MutableStateFlow(0L)
    val positionMs: StateFlow<Long> = _positionMs.asStateFlow()

    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var appContext: Context? = null
    private var prefs: SharedPreferences? = null
    private var audioManager: AudioManager? = null
    private var player: MediaPlayer? = null
    private var prepareJob: Job? = null
    private var tickerJob: Job? = null
    private var generation = 0
    private var hasAudioFocus = false
    private var focusRequest: AudioFocusRequest? = null
    private var serviceRunning = false
    private var errorCallback: ((String) -> Unit)? = null

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        if (change == AudioManager.AUDIOFOCUS_LOSS ||
            change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT ||
            change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK) {
            main.post { pauseInternal() }
        }
    }

    /** Called by the UI and by the foreground service before any other method. */
    fun init(context: Context) = onMain { ensureContext(context) }

    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else main.post(block)
    }

    private fun ensureContext(context: Context): Context {
        appContext?.let { return it }
        val app = context.applicationContext
        appContext = app
        prefs = app.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
        audioManager = app.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val saved = prefs?.getString(MODE_KEY, null)?.let { value ->
            runCatching { Mode.valueOf(value) }.getOrNull()
        }
        if (saved != null && saved != _status.value.mode) {
            _status.value = _status.value.copy(mode = saved)
        }
        return app
    }

    fun toggle(context: Context, track: VoiceTrack, onError: (String) -> Unit = {}) = onMain {
        ensureContext(context)
        errorCallback = onError
        val previous = _status.value.current
        if (previous?.key == track.key) {
            // A refreshed signed URL or newly resolved duration still belongs to this item.
            val updated = track.copy(durationMs = track.durationMs.takeIf { it > 0L } ?: previous.durationMs)
            replaceTrack(updated)
            _status.value = _status.value.copy(current = updated)
            when (_status.value.state) {
                State.Playing -> pauseInternal()
                State.Paused -> resumeInternal()
                State.Loading -> Unit
                State.Idle -> beginPlayback(updated)
            }
            return@onMain
        }
        rememberTrack(track)
        beginPlayback(track)
    }

    /** MediaSession and notification entry points. */
    fun playPause() = onMain {
        when (_status.value.state) {
            State.Playing -> pauseInternal()
            State.Paused -> resumeInternal()
            State.Loading -> Unit
            State.Idle -> _status.value.current?.let(::beginPlayback)
        }
    }

    fun pause() = onMain { pauseInternal() }

    fun resume() = onMain {
        when (_status.value.state) {
            State.Paused -> resumeInternal()
            State.Idle -> _status.value.current?.let(::beginPlayback)
            else -> Unit
        }
    }

    fun next() = onMain { moveToAdjacent(forward = true) }

    fun previous() = onMain { moveToAdjacent(forward = false) }

    fun cycleMode() = onMain {
        val modes = Mode.values()
        val next = modes[(modes.indexOf(_status.value.mode) + 1) % modes.size]
        _status.value = _status.value.copy(mode = next)
        prefs?.edit()?.putString(MODE_KEY, next.name)?.apply()
    }

    fun remove(track: VoiceTrack) = onMain {
        if (_status.value.current?.key == track.key) {
            stopInternal(clearCurrent = true)
        }
        _status.value = _status.value.copy(queue = _status.value.queue.filterNot { it.key == track.key })
    }

    fun seekTo(positionMs: Long) = onMain {
        val mp = player ?: return@onMain
        val status = _status.value
        if (status.state == State.Loading || status.state == State.Idle) return@onMain
        val duration = status.current?.durationMs?.takeIf { it > 0L }
            ?: runCatching { mp.duration.toLong() }.getOrDefault(0L)
        val target = if (duration > 0L) positionMs.coerceIn(0L, duration) else positionMs.coerceAtLeast(0L)
        runCatching { mp.seekTo(target.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()) }
        _positionMs.value = target
        saveProgress(status.current, target)
    }

    /** Stop voice before playing a video or from the mini player's close button. */
    fun stopActive() = onMain { stopInternal(clearCurrent = true) }

    private fun rememberTrack(track: VoiceTrack) {
        val existing = _status.value.queue.indexOfFirst { it.key == track.key }
        val queue = if (existing >= 0) {
            _status.value.queue.toMutableList().also { it[existing] = track }
        } else {
            (_status.value.queue + track).toMutableList()
        }
        while (queue.size > MAX_QUEUE_SIZE) {
            val removable = queue.indexOfFirst { it.key != track.key }
            if (removable < 0) break
            queue.removeAt(removable)
        }
        _status.value = _status.value.copy(queue = queue)
    }

    private fun replaceTrack(track: VoiceTrack) {
        val queue = _status.value.queue.map { if (it.key == track.key) track else it }
        _status.value = _status.value.copy(
            queue = queue,
            current = _status.value.current?.let { if (it.key == track.key) track else it }
        )
    }

    private fun beginPlayback(track: VoiceTrack) {
        val app = ensureContext(appContext ?: return)
        val queued = _status.value.queue.firstOrNull { it.key == track.key } ?: track
        releasePlayer()
        prepareJob?.cancel()
        prepareJob = null
        tickerJob?.cancel()
        tickerJob = null
        generation++
        val token = generation
        _positionMs.value = 0L
        _status.value = _status.value.copy(current = queued, state = State.Loading)
        ensureService(app)
        prepareJob = scope.launch {
            val local = resolveLocalFile(queued)
            if (token != generation) return@launch
            try {
                val next = MediaPlayer()
                player = next
                next.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                next.setOnPreparedListener { mp ->
                    if (token == generation && player === mp) onPrepared(mp, queued)
                }
                next.setOnCompletionListener { mp ->
                    if (token == generation && player === mp) onCompletion(mp, queued)
                }
                next.setOnErrorListener { mp, _, _ ->
                    if (token == generation && player === mp) fail("语音播放失败，请稍后重试")
                    true
                }
                when {
                    local != null && local.isFile && local.length() > 0L -> next.setDataSource(local.absolutePath)
                    queued.url.startsWith("content://") || queued.url.startsWith("file://") ->
                        next.setDataSource(app, Uri.parse(queued.url))
                    else -> next.setDataSource(app, Uri.parse(queued.url), streamHeaders(queued.url))
                }
                next.prepareAsync()
            } catch (_: Exception) {
                if (token == generation) fail("语音播放失败，请稍后重试")
            }
        }
    }

    private suspend fun resolveLocalFile(track: VoiceTrack): File? {
        if (track.url.startsWith("content://") || track.url.startsWith("file://")) return null
        return withContext(Dispatchers.IO) {
            try {
                MediaCache.current().load(track.url).file
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Fall back to streaming directly from the signed URL.
                null
            }
        }
    }

    private fun streamHeaders(url: String): Map<String, String> {
        val headers = linkedMapOf("User-Agent" to "Mozilla/5.0 (Linux; Android 10; Mobile) AppleWebKit/537.36")
        val host = runCatching { Uri.parse(url).host.orEmpty() }.getOrDefault("")
        if (host == "jwznb.com" || host.endsWith(".jwznb.com")) {
            headers["Referer"] = "https://myapp.jwznb.com"
        }
        return headers
    }

    private fun onPrepared(mp: MediaPlayer, track: VoiceTrack) {
        val actualDuration = runCatching { mp.duration.toLong() }.getOrDefault(0L).coerceAtLeast(0L)
        val updated = track.copy(durationMs = actualDuration.takeIf { it > 0L } ?: track.durationMs)
        replaceTrack(updated)
        _status.value = _status.value.copy(current = updated)
        if (!requestAudioFocus()) {
            fail("无法获取音频焦点，请稍后重试")
            return
        }
        val saved = savedProgress(updated)
        if (saved > 0L && updated.durationMs > 0L && saved < updated.durationMs - 500L) {
            runCatching { mp.seekTo(saved.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()) }
            _positionMs.value = saved
        } else {
            if (saved > 0L) saveProgress(updated, 0L)
            _positionMs.value = 0L
        }
        try {
            mp.start()
        } catch (_: IllegalStateException) {
            fail("语音播放失败，请稍后重试")
            return
        }
        _status.value = _status.value.copy(current = updated, state = State.Playing)
        startTicker()
    }

    private fun onCompletion(mp: MediaPlayer, track: VoiceTrack) {
        if (player !== mp) return
        val status = _status.value
        val mode = status.mode
        val active = status.current ?: track
        saveProgress(active, 0L)
        _positionMs.value = 0L
        val scoped = status.queue.filter { it.owner == active.owner }
        val index = scoped.indexOfFirst { it.key == active.key }
        val next = when (mode) {
            Mode.RepeatOne -> active
            Mode.Single -> null
            Mode.Sequential -> if (index >= 0 && index + 1 < scoped.size) scoped[index + 1] else null
            Mode.RepeatAll -> when {
                scoped.isEmpty() -> null
                scoped.size == 1 -> scoped[0]
                index < 0 -> scoped[0]
                else -> scoped[(index + 1) % scoped.size]
            }
            Mode.Shuffle -> if (scoped.size > 1) {
                var pick = index
                while (pick == index && scoped.size > 1) pick = kotlin.random.Random.nextInt(scoped.size)
                scoped[pick]
            } else null
        }
        if (next != null) {
            rememberTrack(next)
            beginPlayback(next)
        } else {
            finishPlayback()
        }
    }

    private fun moveToAdjacent(forward: Boolean) {
        val status = _status.value
        val current = status.current ?: return
        val scoped = status.queue.filter { it.owner == current.owner }
        if (scoped.size <= 1) return
        val index = scoped.indexOfFirst { it.key == current.key }
        if (index < 0) return
        val targetIndex = when {
            status.mode == Mode.Shuffle -> {
                var pick = index
                while (pick == index && scoped.size > 1) pick = kotlin.random.Random.nextInt(scoped.size)
                pick
            }
            forward -> (index + 1) % scoped.size
            else -> (index - 1 + scoped.size) % scoped.size
        }
        val next = scoped[targetIndex]
        rememberTrack(next)
        beginPlayback(next)
    }

    private fun pauseInternal() {
        val mp = player ?: return
        if (_status.value.state != State.Playing) return
        runCatching { if (mp.isPlaying) mp.pause() }
        tickerJob?.cancel()
        tickerJob = null
        val pos = runCatching { mp.currentPosition.toLong() }.getOrDefault(0L).coerceAtLeast(0L)
        _positionMs.value = pos
        saveProgress(_status.value.current, pos)
        _status.value = _status.value.copy(state = State.Paused)
        abandonAudioFocus()
    }

    private fun resumeInternal() {
        val mp = player
        if (mp == null) {
            _status.value.current?.let(::beginPlayback)
            return
        }
        if (_status.value.state != State.Paused) return
        if (!requestAudioFocus()) {
            errorCallback?.invoke("无法获取音频焦点，请稍后重试")
            errorCallback = null
            return
        }
        try {
            mp.start()
        } catch (_: IllegalStateException) {
            fail("语音播放失败，请稍后重试")
            return
        }
        _status.value = _status.value.copy(state = State.Playing)
        startTicker()
    }

    private fun startTicker() {
        tickerJob?.cancel()
        val token = generation
        tickerJob = scope.launch {
            var lastSavedSecond = -1L
            while (isActive) {
                val mp = player ?: break
                if (token != generation || _status.value.state != State.Playing) break
                val pos = runCatching { mp.currentPosition.toLong() }.getOrDefault(0L).coerceAtLeast(0L)
                _positionMs.value = pos
                if (pos / 1000L != lastSavedSecond) {
                    lastSavedSecond = pos / 1000L
                    saveProgress(_status.value.current, pos)
                }
                delay(250L)
            }
        }
    }

    private fun stopInternal(clearCurrent: Boolean) {
        generation++
        serviceRunning = false
        prepareJob?.cancel()
        prepareJob = null
        tickerJob?.cancel()
        tickerJob = null
        val current = _status.value.current
        val position = player?.let { mp ->
            runCatching { mp.currentPosition.toLong() }.getOrDefault(_positionMs.value)
        } ?: _positionMs.value
        releasePlayer()
        abandonAudioFocus()
        if (current != null) saveProgress(current, position.coerceAtLeast(0L))
        _positionMs.value = 0L
        _status.value = _status.value.copy(
            current = if (clearCurrent) null else current,
            state = State.Idle
        )
    }

    private fun finishPlayback() {
        generation++
        serviceRunning = false
        prepareJob?.cancel()
        prepareJob = null
        tickerJob?.cancel()
        tickerJob = null
        releasePlayer()
        abandonAudioFocus()
        _positionMs.value = 0L
        _status.value = _status.value.copy(current = null, state = State.Idle)
    }

    private fun fail(message: String) {
        generation++
        serviceRunning = false
        prepareJob?.cancel()
        prepareJob = null
        tickerJob?.cancel()
        tickerJob = null
        releasePlayer()
        abandonAudioFocus()
        _positionMs.value = 0L
        _status.value = _status.value.copy(current = null, state = State.Idle)
        val callback = errorCallback
        errorCallback = null
        callback?.invoke(message)
    }

    private fun releasePlayer() {
        val mp = player
        // Detach first: every callback verifies player identity and the generation.
        player = null
        if (mp != null) {
            runCatching { if (mp.isPlaying) mp.stop() }
            runCatching { mp.release() }
        }
    }

    private fun requestAudioFocus(): Boolean {
        val manager = audioManager ?: return true
        if (hasAudioFocus) return true
        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val granted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(attributes)
                .setAcceptsDelayedFocusGain(false)
                .setWillPauseWhenDucked(true)
                .setOnAudioFocusChangeListener(focusListener)
                .build()
            focusRequest = request
            manager.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        } else {
            @Suppress("DEPRECATION")
            manager.requestAudioFocus(
                focusListener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT
            ) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        }
        hasAudioFocus = granted
        return granted
    }

    private fun abandonAudioFocus() {
        val manager = audioManager
        if (manager != null) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                focusRequest?.let { manager.abandonAudioFocusRequest(it) }
            } else {
                @Suppress("DEPRECATION")
                manager.abandonAudioFocus(focusListener)
            }
        }
        focusRequest = null
        hasAudioFocus = false
    }

    private fun progressKey(track: VoiceTrack) = "$PROGRESS_PREFIX${track.key}"

    private fun savedProgress(track: VoiceTrack): Long =
        prefs?.getLong(progressKey(track), 0L)?.coerceAtLeast(0L) ?: 0L

    private fun saveProgress(track: VoiceTrack?, positionMs: Long) {
        val preferences = prefs ?: return
        val target = track ?: return
        preferences.edit().putLong(progressKey(target), positionMs.coerceAtLeast(0L)).apply()
    }

    private fun ensureService(app: Context) {
        if (serviceRunning) return
        try {
            val intent = Intent(app, VoicePlaybackService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) app.startForegroundService(intent)
            else app.startService(intent)
            serviceRunning = true
        } catch (_: Exception) {
            // The player still works while the app is visible; only background
            // persistence is unavailable when the platform rejects the FGS start.
        }
    }
}
