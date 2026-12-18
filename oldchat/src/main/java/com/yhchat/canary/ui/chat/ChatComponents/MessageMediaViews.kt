package com.yhchat.canary.ui.chat.ChatComponents

import android.content.ActivityNotFoundException
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.yhchat.canary.ui.chat.media.AttachmentDownload
import com.yhchat.canary.ui.chat.media.DownloadState
import com.yhchat.canary.ui.chat.media.VoicePlayback
import com.yhchat.canary.ui.chat.media.VoiceTrack
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

fun formatFileSize(bytes: Long): String = when {
    bytes < 1024 -> "${bytes}B"
    bytes < 1024 * 1024 -> "${bytes / 1024}KB"
    bytes < 1024 * 1024 * 1024 -> "${bytes / (1024 * 1024)}MB"
    else -> "${bytes / (1024 * 1024 * 1024)}GB"
}

fun formatAudioDuration(seconds: Long): String =
    "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"

internal fun voiceDurationLabel(ms: Long): String =
    if (ms > 0L) formatAudioDuration((ms - 1L) / 1000L + 1L) else "--:--"

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun FileMessageView(
    messageId: String, fileUrl: String, fileName: String, fileSize: Long?, textColor: Color,
    onLongClick: () -> Unit, onError: (String) -> Unit, modifier: Modifier = Modifier
) {
    val app = LocalContext.current.applicationContext
    val download = remember(app) { AttachmentDownload(app) }
    val scope = rememberCoroutineScope()
    // OldChat refreshes signed URLs in place. Preserve the OS transfer ID across a refresh.
    var id by rememberSaveable(messageId) { mutableLongStateOf(0L) }
    var state by remember(messageId) {
        mutableStateOf<DownloadState>(if (id == 0L) DownloadState.Idle else DownloadState.Downloading(null))
    }
    var busy by remember(messageId) { mutableStateOf(false) }
    LaunchedEffect(messageId, fileUrl, id) {
        val currentId = id
        try {
            if (currentId == 0L) {
                val restored = download.existing(fileUrl)
                if (restored != null && id == 0L && !busy) id = restored
                return@LaunchedEffect
            }
            do {
                val status = download.query(currentId)
                if (id != currentId) return@LaunchedEffect
                state = status
                if (status !is DownloadState.Downloading) break
                delay(600)
            } while (true)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            state = DownloadState.Error
        }
    }

    fun action(cancel: Boolean = false) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                if (cancel && state !is DownloadState.Downloading) return@launch
                when (val current = state) {
                    is DownloadState.Completed -> download.open(current)
                    is DownloadState.Downloading -> if (cancel && id > 0L) {
                        download.cancel(id)
                        id = 0L
                        state = DownloadState.Cancelled
                    }
                    else -> {
                        state = DownloadState.Downloading(null)
                        id = download.start(fileUrl, fileName)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: ActivityNotFoundException) {
                onError("没有可打开此文件的应用")
            } catch (_: Exception) {
                state = DownloadState.Error
                onError("文件不可用，请重新下载")
            } finally {
                busy = false
            }
        }
    }

    val current = state
    val shape = RoundedCornerShape(12.dp)
    Surface(
        modifier = modifier.clip(shape).combinedClickable(onClick = { action() }, onLongClick = onLongClick),
        shape = shape, color = textColor.copy(alpha = 0.1f)
    ) {
        Column {
            Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.AutoMirrored.Filled.Send, "文件", Modifier.size(24.dp), tint = textColor)
                Column(Modifier.weight(1f)) {
                    Text(fileName, color = textColor, style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    val status = when (current) {
                        is DownloadState.Downloading -> current.progress?.let { "${(it * 100).toInt()}%" } ?: "正在下载"
                        is DownloadState.Completed -> "已下载"
                        DownloadState.Error -> "下载失败，点击重试"
                        DownloadState.Cancelled -> "已取消"
                        DownloadState.Idle -> null
                    }
                    val label = listOfNotNull(fileSize?.let(::formatFileSize), status).joinToString(" • ")
                    if (label.isNotEmpty()) Text(label, style = MaterialTheme.typography.labelSmall,
                        color = if (current == DownloadState.Error) MaterialTheme.colorScheme.error else textColor.copy(alpha = 0.7f))
                }
                when (current) {
                    is DownloadState.Downloading -> IconButton(onClick = { action(cancel = true) },
                        enabled = !busy, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Default.Cancel, "取消下载", Modifier.size(16.dp), tint = MaterialTheme.colorScheme.error)
                    }
                    is DownloadState.Completed -> Icon(Icons.Default.CheckCircle, "打开文件", Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.primary)
                    DownloadState.Error -> Icon(Icons.Default.Error, "下载失败", Modifier.size(16.dp), tint = MaterialTheme.colorScheme.error)
                    else -> Icon(Icons.Default.Download, "下载", Modifier.size(16.dp), tint = textColor.copy(alpha = 0.7f))
                }
            }
            if (current is DownloadState.Downloading) {
                val bar = Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(bottom = 8.dp)
                val fraction = current.progress
                if (fraction != null) LinearProgressIndicator(progress = { fraction }, modifier = bar)
                else LinearProgressIndicator(modifier = bar)
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun AudioMessageView(
    track: VoiceTrack, textColor: Color, onLongClick: () -> Unit,
    onError: (String) -> Unit, modifier: Modifier = Modifier
) {
    val app = LocalContext.current.applicationContext
    val playback by VoicePlayback.status.collectAsStateWithLifecycle()
    val current = playback.current?.takeIf { it.key == track.key }
    val state = if (current != null) playback.state else VoicePlayback.State.Idle
    val playing = state == VoicePlayback.State.Playing
    val duration = current?.durationMs?.takeIf { it > 0 } ?: track.durationMs
    val shape = RoundedCornerShape(20.dp)
    Surface(
        modifier = modifier.clip(shape).combinedClickable(
            onClick = { VoicePlayback.toggle(app, track, onError) }, onLongClick = onLongClick
        ),
        shape = shape, color = textColor.copy(alpha = 0.1f)
    ) {
        Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            if (state == VoicePlayback.State.Loading) {
                CircularProgressIndicator(Modifier.size(24.dp), color = textColor, strokeWidth = 2.dp)
            } else {
                Icon(if (playing) Icons.Default.Pause else Icons.Default.PlayArrow,
                    if (playing) "暂停语音" else "播放语音", Modifier.size(24.dp), tint = textColor)
            }
            VoiceWaveform(current != null, duration, textColor)
            Text(voiceDurationLabel(duration), color = textColor,
                maxLines = 1, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun VoiceWaveform(active: Boolean, durationMs: Long, color: Color) {
    // Read the clock only in the current bubble's draw pass. Scrolling this composable
    // out of view stops observation without releasing the service-owned player.
    val position = if (active) VoicePlayback.positionMs.collectAsStateWithLifecycle() else null
    val heights = remember { floatArrayOf(.3f, .6f, .45f, .85f, .5f, .75f, .36f, .65f, .3f) }
    Canvas(Modifier.width(44.dp).height(20.dp)) {
        val progress = (position?.value ?: 0L).toFloat() / durationMs.coerceAtLeast(1L)
        val step = size.width / heights.size
        heights.forEachIndexed { index, amplitude ->
            val x = step * (index + .5f)
            val half = size.height * amplitude / 2
            drawLine(if (x <= size.width * progress) color else color.copy(alpha = if (active) .3f else .6f),
                Offset(x, center.y - half), Offset(x, center.y + half), strokeWidth = 2.5.dp.toPx(), cap = StrokeCap.Round)
        }
    }
}
