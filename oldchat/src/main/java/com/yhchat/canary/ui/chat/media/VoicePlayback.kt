package com.yhchat.canary.ui.chat.media

import android.media.AudioAttributes
import android.media.MediaPlayer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.yhchat.oldchat.cache.MediaCache
import kotlinx.coroutines.*

/** At most one voice note can own the player. All callbacks run on the main thread. */
internal class VoicePlayback {
    enum class State { Idle, Loading, Playing, Paused }

    var state by mutableStateOf(State.Idle)
        private set
    private var player: MediaPlayer? = null
    private var preparing: Job? = null

    fun toggle(url: String, onError: (String) -> Unit) {
        fun fail() {
            release()
            onError("语音播放失败，请稍后重试")
        }
        try {
            when (state) {
                State.Playing -> {
                    player?.pause()
                    state = State.Paused
                }
                State.Paused -> {
                    player?.start()
                    state = State.Playing
                }
                State.Loading -> release()
                State.Idle -> {
                    active?.release()
                    active = this
                    state = State.Loading
                    val next = MediaPlayer()
                    player = next
                    next.setAudioAttributes(AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                    next.setOnPreparedListener {
                        if (player === it) {
                            try {
                                it.start()
                                state = State.Playing
                            } catch (_: IllegalStateException) { fail() }
                        }
                    }
                    next.setOnCompletionListener { if (player === it) release() }
                    next.setOnErrorListener { source, _, _ ->
                        if (player === source) fail()
                        true
                    }
                    val resources = MediaCache.current()
                    preparing = CoroutineScope(Dispatchers.Main).launch {
                        try {
                            val file = withContext(Dispatchers.IO) { resources.load(url).file }
                            if (player === next && MediaCache.active === resources) {
                                next.setDataSource(file.absolutePath)
                                next.prepareAsync()
                            }
                        } catch (e: CancellationException) { throw e }
                        catch (_: Exception) { if (player === next) fail() }
                    }
                }
            }
        } catch (_: Exception) { fail() }
    }

    fun release() {
        preparing?.cancel()
        preparing = null
        if (active === this) active = null
        val previous = player
        player = null
        state = State.Idle
        previous?.release()
    }

    companion object {
        private var active: VoicePlayback? = null
        fun stopActive() { active?.release() }
    }
}
