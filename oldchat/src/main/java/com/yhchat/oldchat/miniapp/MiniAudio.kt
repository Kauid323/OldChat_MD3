package com.yhchat.oldchat.miniapp

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import org.luaj.vm2.LuaTable
import org.luaj.vm2.LuaValue
import org.luaj.vm2.Varargs
import org.luaj.vm2.lib.VarArgFunction
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask

/**
 * Lua parsing, table creation and callback invocation stay on the worker. Main receives
 * immutable options or Kotlin callbacks; players/recorders and ownership stay on main.
 * resolve must validate package/data paths and grants for content/file URIs for this app.
 */
@Suppress("DEPRECATION")
internal class MiniAudio(
    context: Context,
    private val dataDir: File,
    private val resolve: (String) -> String,
    private val enqueue: (() -> Unit) -> Unit,
    private val emit: (String, Varargs) -> Unit,
    private val requestRecordPermission: () -> Unit = {},
) {
    private val context = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var closed = false
    private val music = Player(true)
    private val voice = Player(false)
    private var voiceKey: String? = null
    private var recorder: MediaRecorder? = null
    private var recordFile: File? = null
    private var recordStart = 0L
    @Volatile private var recordGeneration = 0L
    private var tickTask: Runnable? = null
    private var limitTask: Runnable? = null

    fun install(host: LuaTable) {
        host.set("media", LuaTable().apply {
            bind("record_start", true) { a ->
                val callback = a.arg1().takeIf { it.isfunction() }
                onMain { startRecording(callback?.let { fn -> { seconds: Int, token: Long ->
                    enqueue {
                        if (!closed && token == recordGeneration) fn.call(LuaValue.valueOf(seconds))
                    }
                } }) }
                LuaValue.TRUE
            }
            bind("record_stop") { a ->
                val keep = a.optboolean(1, true)
                val result = onMain { finishRecording(keep) }
                when {
                    result.uri != null -> LuaValue.varargsOf(
                        LuaValue.valueOf(result.uri), LuaValue.valueOf(result.duration))
                    result.error != null -> failure(LuaValue.NIL, result.error)
                    else -> LuaValue.NIL
                }
            }
            bind("recording") { LuaValue.valueOf(onMain { recorder != null }) }
            bind("play", true) { a ->
                val key = a.checkjstring(1)
                require(key.length <= 1024) { "音频 key 过长" }
                // Resolve on the worker, before posting any player work to main.
                val uri = source(a.checkjstring(2))
                onMain {
                    if (voiceOwner === this@MiniAudio && voiceKey == key && voice.active()) {
                        stopVoice()
                    } else {
                        voiceOwner?.stopVoice()
                        voiceOwner = this@MiniAudio
                        voiceKey = key
                        voice.load(PlayOptions(uri))
                    }
                }
                LuaValue.TRUE
            }
            bind("stop") { onMain { if (voiceOwner === this@MiniAudio) stopVoice() }; LuaValue.NONE }
            bind("is_playing") { a ->
                val key = a.checkjstring(1)
                LuaValue.valueOf(onMain {
                    voiceOwner === this@MiniAudio && voiceKey == key && voice.state == "playing"
                })
            }
            bind("progress") { a ->
                val key = a.checkjstring(1)
                LuaValue.valueOf(onMain {
                    if (voiceOwner !== this@MiniAudio || voiceKey != key || voice.duration <= 0) 0.0
                    else (voice.position().toDouble() / voice.duration).coerceIn(0.0, 1.0)
                })
            }
        })
        host.set("music", LuaTable().apply {
            bind("play", true) { a ->
                val opts = options(a.arg1())
                onMain {
                    if (musicOwner !== this@MiniAudio) {
                        musicOwner?.music?.loseOwnership()
                        musicOwner = this@MiniAudio
                    }
                    music.load(opts)
                }
                LuaValue.TRUE
            }
            bind("pause", true) { LuaValue.valueOf(onMain { ownsMusic() && music.pause() }) }
            bind("resume", true) { LuaValue.valueOf(onMain { ownsMusic() && music.resume() }) }
            bind("toggle", true) { LuaValue.valueOf(onMain { ownsMusic() && music.toggle() }) }
            bind("seek") { a ->
                val ms = milliseconds(a.checkdouble(1))
                onMain { if (ownsMusic()) music.seek(ms) }
                LuaValue.NONE
            }
            bind("stop") { onMain { if (ownsMusic()) music.stop() }; LuaValue.NONE }
            bind("volume") { a ->
                val value = if (a.isnoneornil(1)) null else a.checkdouble(1).also {
                    require(it.isFinite()) { "音量必须是有限数字" }
                }.coerceIn(0.0, 1.0).toFloat()
                LuaValue.valueOf(onMain {
                    if (value != null && ownsMusic()) music.volume(value)
                    if (ownsMusic()) music.volume.toDouble() else 1.0
                })
            }
            bind("state") { onMain { if (ownsMusic()) music.snapshot() else Info() }.table() }
            bind("position") { LuaValue.valueOf(onMain { if (ownsMusic()) music.position() else 0 }) }
            bind("duration") { LuaValue.valueOf(onMain { if (ownsMusic()) music.duration else 0 }) }
            bind("playing") { LuaValue.valueOf(onMain { ownsMusic() && music.state == "playing" }) }
        })
    }

    /** Safe from main (Activity destruction) or the worker. Never joins the worker. */
    fun close() {
        closed = true
        mainCall {
            finishRecording(false)
            if (voiceOwner === this) stopVoice() else voice.release()
            music.loseOwnership()
            if (musicOwner === this) musicOwner = null
        }
    }

    /** Kotlin UI/lyrics bridge; safe on main and inert after runtime disposal. */
    fun musicPosition(): Long = mainCall {
        if (!closed && ownsMusic()) music.position().toLong() else 0L
    }

    fun musicPlaying(): Boolean = mainCall {
        !closed && ownsMusic() && music.playing()
    }

    fun seekMusic(ms: Long) = mainCall {
        if (!closed && ownsMusic()) music.seek(ms.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt())
    }

    private fun LuaTable.bind(name: String, falseOnError: Boolean = false, action: (Varargs) -> Varargs) {
        set(name, object : VarArgFunction() {
            override fun invoke(args: Varargs): Varargs = try {
                check(!closed) { "小程序音频已关闭" }
                action(args)
            } catch (e: Exception) {
                failure(if (falseOnError) LuaValue.FALSE else LuaValue.NIL,
                    e.message ?: "$name 失败（${e.javaClass.simpleName}）")
            }
        })
    }

    private fun failure(value: LuaValue, error: String): Varargs =
        LuaValue.varargsOf(value, LuaValue.valueOf(error.take(512)))

    private fun <T> onMain(action: () -> T): T = mainCall {
        check(!closed) { "小程序音频已关闭" }
        action()
    }

    private fun <T> mainCall(action: () -> T): T {
        if (Looper.myLooper() === Looper.getMainLooper()) return action()
        val task = FutureTask(Callable { action() })
        check(main.post(task)) { "主线程不可用" }
        try {
            return task.get()
        } catch (e: InterruptedException) {
            task.cancel(false) // Do not leave an unstarted audio operation queued after disposal.
            Thread.currentThread().interrupt()
            throw IllegalStateException("音频调用已取消", e)
        } catch (e: ExecutionException) {
            throw (e.cause ?: e)
        }
    }

    private fun source(value: String): String {
        val input = value.trim()
        require(input.isNotEmpty() && input.length <= 16384) { "缺少或无效的音频 url" }
        val result = resolve(input)
        val uri = Uri.parse(result)
        require(uri.scheme?.lowercase() in setOf("http", "https", "content", "file")) {
            "不支持的音频协议 ${uri.scheme?.take(64) ?: "(无)"}，需要 http(s)、content 或 file URI"
        }
        return result
    }

    private fun options(value: LuaValue): PlayOptions {
        if (!value.istable()) return PlayOptions(source(value.checkjstring()))
        val table = value.checktable()
        val headers = linkedMapOf<String, String>()
        val h = table.get("headers")
        if (!h.isnil()) {
            val ht = h.checktable()
            val keys = ht.keys()
            require(keys.size <= 128) { "请求头过多" }
            var size = 0
            for (key in keys) {
                require(key.type() == LuaValue.TSTRING) { "请求头名称必须为字符串" }
                val name = key.tojstring()
                val text = ht.get(key).checkjstring()
                require(name.matches(Regex("[!#$%&'*+.^_`|~0-9A-Za-z-]+")) &&
                    text.length <= 8192 && text.none { it == '\r' || it == '\n' || it == '\u0000' }) {
                    "无效的音频请求头"
                }
                size += name.length + text.length
                require(size <= 65536) { "请求头过大" }
                headers[name] = text
            }
        }
        return PlayOptions(source(table.get("url").checkjstring()), headers,
            table.get("title").optjstring("").take(4096),
            table.get("artist").optjstring("").take(4096),
            table.get("cover").optjstring("").take(16384),
            milliseconds(table.get("start").optdouble(0.0)),
            table.get("autoplay").optboolean(true))
    }

    private fun milliseconds(value: Double): Int {
        require(value.isFinite()) { "时间必须是有限数字" }
        return value.coerceIn(0.0, Int.MAX_VALUE.toDouble()).toInt()
    }

    private fun ownsMusic() = musicOwner === this

    private fun stopVoice() {
        voice.release()
        voiceKey = null
        if (voiceOwner === this) voiceOwner = null
    }

    private data class PlayOptions(
        val url: String,
        val headers: Map<String, String> = emptyMap(),
        val title: String = "",
        val artist: String = "",
        val cover: String = "",
        val start: Int = 0,
        val autoplay: Boolean = true,
    )

    private data class Info(
        val state: String = "idle", val playing: Boolean = false,
        val buffering: Boolean = false, val position: Int = 0, val duration: Int = 0,
        val buffered: Int = 0, val url: String = "", val title: String = "",
        val artist: String = "", val cover: String = "", val volume: Float = 1f,
    ) {
        // Called only on the Lua worker, including when delivering an event snapshot.
        fun table() = LuaTable().apply {
            set("state", state); set("playing", LuaValue.valueOf(playing))
            set("buffering", LuaValue.valueOf(buffering)); set("position", position)
            set("duration", duration); set("buffered", buffered); set("url", url)
            set("title", title); set("artist", artist); set("cover", cover)
            set("volume", LuaValue.valueOf(volume.toDouble()))
        }
    }

    private inner class Player(private val isMusic: Boolean) {
        private var player: MediaPlayer? = null
        var state = "idle"; private set
        var duration = 0; private set
        var volume = 1f; private set
        private var buffered = 0
        private var buffering = false
        private var opts = PlayOptions("")
        private var pendingSeek = 0
        private var ready = false
        private var playWhenReady = true
        private var focusResume = false
        private var hasFocus = false
        private var focusListener: AudioManager.OnAudioFocusChangeListener? = null
        private var focusRequest: AudioFocusRequest? = null
        private var focusEpoch = 0L
        @Volatile private var generation = 0L

        fun active() = player != null && state in setOf("preparing", "playing", "paused")
        fun playing() = state == "playing" && !buffering

        fun load(options: PlayOptions) {
            release()
            generation++
            opts = options
            pendingSeek = options.start
            playWhenReady = options.autoplay
            duration = 0
            buffered = 0
            state = "idle"
            try {
                val p = MediaPlayer()
                player = p
                p.setAudioAttributes(attributes())
                p.setVolume(volume, volume)
                p.setOnPreparedListener { prepared ->
                    if (player === prepared && !closed) {
                        try {
                            ready = true
                            duration = prepared.duration.coerceAtLeast(0)
                            pendingSeek = clampSeek(pendingSeek)
                            if (pendingSeek > 0) prepared.seekTo(pendingSeek)
                            if (isMusic) {
                                // Let the worker's prepared handler stop/seek/pause before autoplay.
                                event("prepared", duration.toString()) { finishPreparing(prepared) }
                            } else finishPreparing(prepared)
                        } catch (e: Exception) { fail("播放准备失败（${e.javaClass.simpleName}）") }
                    }
                }
                p.setOnCompletionListener { completed ->
                    if (player === completed && !closed) {
                        buffering = false
                        playWhenReady = false
                        focusResume = false
                        abandonFocus()
                        changeState("completed")
                        event("completed")
                        if (!isMusic) stopVoice()
                    }
                }
                p.setOnErrorListener { failed, what, extra ->
                    if (player === failed && !closed) fail("播放出错（$what,$extra）")
                    true
                }
                p.setOnBufferingUpdateListener { current, percent ->
                    if (player === current && !closed) {
                        val next = percent.coerceIn(0, 100)
                        if (next != buffered) { buffered = next; event("buffer", next.toString()) }
                    }
                }
                p.setOnSeekCompleteListener { current ->
                    if (player === current && !closed) event("seeked", position().toString())
                }
                p.setOnInfoListener { current, what, _ ->
                    if (player === current && !closed) {
                        when (what) {
                            MediaPlayer.MEDIA_INFO_BUFFERING_START -> { buffering = true; event("buffering", "1") }
                            MediaPlayer.MEDIA_INFO_BUFFERING_END -> { buffering = false; event("buffering", "0") }
                        }
                    }
                    false
                }
                // The Context overload accepts caller-supplied HTTP headers and granted content URIs.
                p.setDataSource(context, Uri.parse(options.url), options.headers)
                changeState("preparing")
                p.prepareAsync()
            } catch (e: Exception) {
                fail("无法打开音频（${e.javaClass.simpleName}）")
                throw IllegalStateException("无法打开音频（${e.javaClass.simpleName}）", e)
            }
        }

        private fun finishPreparing(prepared: MediaPlayer) {
            if (closed || player !== prepared || state != "preparing") return
            try {
                if (playWhenReady && requestFocus()) {
                    prepared.start()
                    changeState("playing")
                } else changeState("paused")
            } catch (e: Exception) { fail("播放准备失败（${e.javaClass.simpleName}）") }
        }

        fun pause(): Boolean {
            playWhenReady = false
            focusResume = false // An explicit pause cancels automatic interruption recovery.
            if (state == "preparing") return player != null
            val p = player ?: return false
            if (state != "playing") return false
            return try { p.pause(); changeState("paused"); true }
            catch (e: Exception) { fail("暂停失败（${e.javaClass.simpleName}）"); false }
        }

        fun resume(): Boolean {
            val p = player ?: return false
            focusResume = false
            playWhenReady = true
            if (state == "preparing") return true
            if (state == "playing") return true
            if (state !in setOf("paused", "completed") || !requestFocus()) return false
            return try {
                if (state == "completed") p.seekTo(0)
                p.start()
                changeState("playing")
                true
            } catch (e: Exception) { fail("播放失败（${e.javaClass.simpleName}）"); false }
        }

        fun toggle(): Boolean {
            if (state == "playing" || (state == "preparing" && playWhenReady)) {
                pause()
                return false
            }
            return resume()
        }

        fun seek(ms: Int) {
            val p = player ?: return
            if (state == "preparing" && !ready) { pendingSeek = ms; return }
            if (state !in setOf("preparing", "paused", "playing", "completed")) return
            pendingSeek = clampSeek(ms)
            try {
                p.seekTo(pendingSeek)
                if (state == "completed") changeState("paused")
            } catch (e: Exception) { fail("定位失败（${e.javaClass.simpleName}）") }
        }

        private fun clampSeek(ms: Int) = if (duration > 0) ms.coerceIn(0, duration) else ms.coerceAtLeast(0)

        fun position(): Int {
            if (state == "preparing") return pendingSeek
            if (state !in setOf("paused", "playing", "completed")) return 0
            return runCatching { player?.currentPosition?.coerceAtLeast(0) ?: 0 }.getOrDefault(0)
        }

        fun volume(value: Float) {
            volume = value.coerceIn(0f, 1f)
            player?.setVolume(volume, volume)
        }

        fun snapshot() = Info(state, state == "playing", buffering, position(), duration,
            buffered, opts.url, opts.title, opts.artist, opts.cover, volume)

        fun stop() { generation++; release(); changeState("stopped") }

        fun loseOwnership() {
            generation++ // Invalidate already queued events from the former owner/track.
            release()
            state = "idle"
            duration = 0
            buffered = 0
            opts = PlayOptions("")
        }

        fun release() {
            val previous = player
            player = null // Reject late callbacks before touching native resources.
            ready = false
            buffering = false
            focusResume = false
            playWhenReady = false
            previous?.let {
                runCatching {
                    it.setOnPreparedListener(null); it.setOnCompletionListener(null)
                    it.setOnErrorListener(null); it.setOnInfoListener(null)
                    it.setOnSeekCompleteListener(null); it.setOnBufferingUpdateListener(null)
                }
                runCatching { it.release() }
            }
            abandonFocus()
        }

        private fun fail(message: String) {
            release()
            changeState("error")
            event("error", message)
            if (!isMusic) {
                voiceKey = null
                if (voiceOwner === this@MiniAudio) voiceOwner = null
            }
        }

        private fun changeState(next: String) {
            if (state == next) return
            state = next
            event("state", next)
        }

        private fun event(name: String, detail: String? = null, after: (() -> Unit)? = null) {
            if (!isMusic || closed || !ownsMusic()) return
            val info = snapshot()
            val token = generation
            enqueue {
                if (!closed && token == generation) {
                    try {
                        emit("music", LuaValue.varargsOf(arrayOf(LuaValue.valueOf(name), info.table(),
                            detail?.let { LuaValue.valueOf(it) } ?: LuaValue.NIL)))
                    } finally {
                        if (after != null) main.post { if (!closed && token == generation) after() }
                    }
                }
            }
        }

        private fun attributes(): AudioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(if (isMusic) AudioAttributes.CONTENT_TYPE_MUSIC else AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()

        private fun audio() = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

        private fun requestFocus(): Boolean {
            if (hasFocus) return true
            val manager = audio() ?: return false
            if (focusListener == null) {
                val token = generation
                val focusToken = ++focusEpoch
                focusListener = AudioManager.OnAudioFocusChangeListener { change ->
                    main.post {
                        if (!closed && token == generation && focusToken == focusEpoch && player != null) {
                            focusChanged(change)
                        }
                    }
                }
            }
            val gain = if (isMusic) AudioManager.AUDIOFOCUS_GAIN else AudioManager.AUDIOFOCUS_GAIN_TRANSIENT
            return try {
                val result = if (Build.VERSION.SDK_INT >= 26) {
                    val request = focusRequest ?: AudioFocusRequest.Builder(gain)
                        .setAudioAttributes(attributes()).setWillPauseWhenDucked(true)
                        .setOnAudioFocusChangeListener(requireNotNull(focusListener), main).build()
                        .also { focusRequest = it }
                    manager.requestAudioFocus(request)
                } else manager.requestAudioFocus(focusListener, AudioManager.STREAM_MUSIC, gain)
                hasFocus = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
                hasFocus
            } catch (_: Exception) { false }
        }

        private fun abandonFocus() {
            focusEpoch++ // Ignore focus callbacks already posted for an abandoned request.
            val manager = audio()
            try {
                if (manager != null) {
                    if (Build.VERSION.SDK_INT >= 26) focusRequest?.let { manager.abandonAudioFocusRequest(it) }
                    else focusListener?.let { manager.abandonAudioFocus(it) }
                }
            } catch (_: Exception) { /* Resource release must continue even if AudioService is gone. */ }
            hasFocus = false
            focusRequest = null
            focusListener = null
        }

        private fun focusChanged(change: Int) {
            when (change) {
                AudioManager.AUDIOFOCUS_LOSS -> {
                    hasFocus = false
                    val active = state == "playing" || (state == "preparing" && playWhenReady)
                    pause()
                    abandonFocus()
                    if (active) event("interrupted", "loss")
                }
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                    hasFocus = false
                    val active = state == "playing" || (state == "preparing" && playWhenReady)
                    if (active) {
                        pause()
                        focusResume = true
                        event("interrupted", "transient")
                    }
                }
                AudioManager.AUDIOFOCUS_GAIN -> {
                    hasFocus = true
                    if (focusResume) { focusResume = false; resume() }
                }
            }
        }
    }

    private data class Recording(val uri: String? = null, val duration: Int = 0, val error: String? = null)

    private fun startRecording(onTick: ((Int, Long) -> Unit)?) {
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            // This Kotlin callback runs on main; the Activity owns the permission launcher.
            requestRecordPermission()
            throw IllegalStateException("请先授权麦克风后重试")
        }
        check(recorder == null) { "已经在录音" }
        val appRoot = dataDir.canonicalFile
        val root = File(appRoot, "data").canonicalFile
        val directory = File(root, "recordings").canonicalFile
        require(root.path.startsWith(appRoot.path + File.separator) &&
            directory.path.startsWith(root.path + File.separator)) { "录音目录无效" }
        check(directory.isDirectory || directory.mkdirs()) { "无法创建录音目录" }
        val file = File.createTempFile("voice_", ".m4a", directory)
        var candidate: MediaRecorder? = null
        try {
            val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(context) else MediaRecorder()
            candidate = r
            r.setAudioSource(MediaRecorder.AudioSource.MIC)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioChannels(1)
            r.setAudioSamplingRate(44100)
            r.setAudioEncodingBitRate(64000)
            r.setOutputFile(file.absolutePath)
            r.setMaxDuration(60000) // Native limit also applies if the UI looper is temporarily busy.
            r.setOnInfoListener { current, what, _ ->
                if (recorder === current && what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED) {
                    autoStopRecording(true)
                }
            }
            r.setOnErrorListener { current, what, extra ->
                if (recorder === current) {
                    finishRecording(false)
                    enqueue { if (!closed) emit("record_error", LuaValue.valueOf("录音出错（$what,$extra）")) }
                }
            }
            r.prepare()
            r.start()
            recorder = r
            recordFile = file
            recordStart = SystemClock.elapsedRealtime()
            val token = ++recordGeneration
            val tick = object : Runnable {
                override fun run() {
                    if (recorder !== r || token != recordGeneration || closed) return
                    val seconds = ((SystemClock.elapsedRealtime() - recordStart) / 1000).toInt().coerceIn(0, 60)
                    onTick?.invoke(seconds, token)
                    main.postDelayed(this, 1000)
                }
            }
            tickTask = tick
            limitTask = Runnable { if (recorder === r) autoStopRecording(false) }
            main.post(tick)
            main.postDelayed(requireNotNull(limitTask), 60000)
        } catch (e: Exception) {
            candidate?.let { runCatching { it.release() } }
            file.delete()
            throw IllegalStateException("无法开始录音（${e.javaClass.simpleName}）", e)
        }
    }

    private fun autoStopRecording(nativeLimit: Boolean) {
        val result = finishRecording(true, nativeLimit)
        enqueue {
            if (!closed) emit("record_auto_stopped", if (result.uri != null) LuaValue.varargsOf(
                LuaValue.valueOf(result.uri), LuaValue.valueOf(result.duration))
            else failure(LuaValue.NIL, result.error ?: "无法保存录音"))
        }
    }

    private fun finishRecording(keep: Boolean, nativeLimit: Boolean = false): Recording {
        tickTask?.let { main.removeCallbacks(it) }; tickTask = null
        limitTask?.let { main.removeCallbacks(it) }; limitTask = null
        val r = recorder ?: return Recording(error = "当前未录音")
        recorder = null
        recordGeneration++
        val file = recordFile
        recordFile = null
        val duration = (SystemClock.elapsedRealtime() - recordStart).coerceIn(0L, 60000L).toInt()
        var stopError = false
        try { r.stop() } catch (_: Exception) { stopError = !nativeLimit }
        finally {
            runCatching { r.setOnInfoListener(null); r.setOnErrorListener(null) }
            runCatching { r.release() }
        }
        val error = when {
            !keep -> null
            duration < 800 -> "录音太短（至少需要 0.8 秒）"
            stopError || file == null || !file.isFile || file.length() == 0L -> "录音失败，未保存无效音频"
            else -> return Recording(Uri.fromFile(file).toString(), duration)
        }
        file?.delete() // Only this recorder's freshly created temporary file is removed.
        return Recording(error = error)
    }

    private companion object {
        // Main-looper confinement makes replacement/ownership atomic across runtimes.
        var musicOwner: MiniAudio? = null
        var voiceOwner: MiniAudio? = null
    }
}
