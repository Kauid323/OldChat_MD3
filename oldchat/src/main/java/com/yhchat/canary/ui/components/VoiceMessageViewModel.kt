package com.yhchat.canary.ui.components

import android.content.Context
import android.media.MediaRecorder
import android.os.Build
import android.os.Environment
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

// 录音状态跟随当前会话，文件交给 OldChatProvider 上传。
internal class VoiceMessageViewModel {
    private val _voiceState = MutableStateFlow(VoiceState())
    val voiceState: StateFlow<VoiceState> = _voiceState.asStateFlow()

    data class VoiceState(
        val isRecording: Boolean = false,
        val isUploading: Boolean = false,
        val recordingTime: Long = 0L,
        val error: String? = null,
        val isProcessing: Boolean = false
    )
    private var mediaRecorder: MediaRecorder? = null
    private var recordingFile: File? = null

    /**
     * 开始录音
     */
    @Suppress("DEPRECATION")
    fun startRecording(context: Context): Boolean {
        if (mediaRecorder != null) return false
        return runCatching {
            val audioDir = File(context.getExternalFilesDir(Environment.DIRECTORY_MUSIC), "voice")
            if (!audioDir.exists()) {
                audioDir.mkdirs()
            }

            val fileName = "voice_${System.currentTimeMillis()}.m4a"
            recordingFile = File(audioDir, fileName)

            mediaRecorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(context)
            } else {
                MediaRecorder()
            }
            mediaRecorder!!.apply {
                setAudioSource(MediaRecorder.AudioSource.MIC)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                setOutputFile(recordingFile!!.absolutePath)
                prepare()
                start()
            }
            _voiceState.value = VoiceState(isRecording = true, recordingTime = android.os.SystemClock.elapsedRealtime())
            true
        }.getOrElse {
            cancelRecording()
            false
        }
    }

    fun cancelRecording() {
        runCatching { mediaRecorder?.stop() }
        runCatching { mediaRecorder?.release() }
        mediaRecorder = null
        recordingFile?.delete()
        recordingFile = null
        _voiceState.value = VoiceState()
    }

    fun stopRecordingOnly(context: Context, onResult: (File?) -> Unit) {
        val file = recordingFile
        val duration = android.os.SystemClock.elapsedRealtime() - _voiceState.value.recordingTime
        val stopped = runCatching { mediaRecorder?.stop() }.isSuccess
        runCatching { mediaRecorder?.release() }
        mediaRecorder = null
        recordingFile = null
        _voiceState.value = VoiceState()
        if (stopped && duration >= 1000 && file != null && file.length() > 0) onResult(file)
        else {
            file?.delete()
            onResult(null)
        }
    }
}
