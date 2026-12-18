package com.yhchat.canary.ui.chat.ChatComponents

import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.yhchat.canary.ui.chat.LocalChatWallpaper
import com.yhchat.canary.ui.chat.chatChromeColor
import com.yhchat.canary.ui.chat.media.VoicePlayback
import com.yhchat.canary.ui.chat.media.VoiceTrack
import kotlin.math.roundToLong

/** Keep clock updates local to the time label and seek bar, outside ChatScreen's list state. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MiniAudioPlayerBar(owner: String) {
    val playback by VoicePlayback.status.collectAsStateWithLifecycle()
    val track = playback.current?.takeIf { it.chatId.startsWith("$owner:") } ?: return
    var expanded by remember(owner) { mutableStateOf(false) }
    val wallpaper = LocalChatWallpaper.current
    Surface(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
        color = chatChromeColor(MaterialTheme.colorScheme.surfaceContainerHigh, wallpaper),
        shape = MaterialTheme.shapes.large, shadowElevation = 2.dp) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            VoicePlayButton(playback.state)
            Column(Modifier.weight(1f).padding(horizontal = 6.dp, vertical = 6.dp)) {
                Text(track.title, style = MaterialTheme.typography.titleSmall,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                VoiceTimeLabel(track.durationMs)
            }
            IconButton(onClick = { expanded = true }) {
                Icon(Icons.AutoMirrored.Filled.QueueMusic, "播放队列")
            }
            IconButton(onClick = { VoicePlayback.stopActive() }) {
                Icon(Icons.Default.Close, "停止并关闭播放器")
            }
        }
    }

    if (expanded) {
        val app = LocalContext.current.applicationContext
        val queue = playback.queue.filter { it.chatId.startsWith("$owner:") }
        ModalBottomSheet(onDismissRequest = { expanded = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            // Include controls in the scroll area so they stay reachable in landscape and at large font scales.
            LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                item("controls") {
                    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(track.title, style = MaterialTheme.typography.titleLarge, maxLines = 2,
                            overflow = TextOverflow.Ellipsis)
                        key(track.key) { VoiceSeekBar(track, playback.state) }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly,
                            verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = { VoicePlayback.previous() }, enabled = queue.size > 1) {
                                Icon(Icons.Default.SkipPrevious, "上一条语音")
                            }
                            VoicePlayButton(playback.state)
                            IconButton(onClick = { VoicePlayback.next() }, enabled = queue.size > 1) {
                                Icon(Icons.Default.SkipNext, "下一条语音")
                            }
                        }
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween) {
                            TextButton(onClick = { VoicePlayback.cycleMode() }, modifier = Modifier.weight(1f, fill = false)) {
                                val icon = when (playback.mode) {
                                    VoicePlayback.Mode.Single -> Icons.Default.PlayCircle
                                    VoicePlayback.Mode.Sequential -> Icons.AutoMirrored.Filled.QueueMusic
                                    VoicePlayback.Mode.RepeatOne -> Icons.Default.RepeatOne
                                    VoicePlayback.Mode.RepeatAll -> Icons.Default.Repeat
                                    VoicePlayback.Mode.Shuffle -> Icons.Default.Shuffle
                                }
                                Icon(icon, "切换播放模式", Modifier.size(20.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(playback.mode.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            TextButton(onClick = { VoicePlayback.stopActive() }) {
                                Icon(Icons.Default.Stop, null, Modifier.size(20.dp))
                                Text("停止")
                            }
                        }
                    }
                }
                item("queue") {
                    Text("播放队列 · ${queue.size}", Modifier.padding(vertical = 6.dp),
                        style = MaterialTheme.typography.titleMedium)
                }
                itemsIndexed(queue, key = { _, item -> "voice:${item.key}" }) { index, item ->
                    val selected = item.key == track.key
                    Surface(onClick = {
                        VoicePlayback.toggle(app, item) { Toast.makeText(app, it, Toast.LENGTH_SHORT).show() }
                    }, shape = MaterialTheme.shapes.large, color = if (selected) MaterialTheme.colorScheme.secondaryContainer
                        else MaterialTheme.colorScheme.surfaceContainerLow) {
                        Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 4.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            if (selected) Icon(Icons.Default.VolumeUp, "当前语音", Modifier.size(20.dp))
                            else Text("${index + 1}", style = MaterialTheme.typography.labelMedium)
                            Column(Modifier.weight(1f).padding(vertical = 10.dp)) {
                                Text(item.title, style = MaterialTheme.typography.titleSmall,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(voiceDurationLabel(item.durationMs), style = MaterialTheme.typography.bodySmall)
                            }
                            IconButton(onClick = { VoicePlayback.remove(item) }) {
                                Icon(Icons.Default.Close, "从队列移除第 ${index + 1} 条语音")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VoicePlayButton(state: VoicePlayback.State) {
    val playing = state == VoicePlayback.State.Playing
    FilledIconButton(onClick = { VoicePlayback.playPause() }, enabled = state != VoicePlayback.State.Loading) {
        if (state == VoicePlayback.State.Loading) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        else Icon(if (playing) Icons.Default.Pause else Icons.Default.PlayArrow, if (playing) "暂停语音" else "播放语音")
    }
}

@Composable
private fun VoiceTimeLabel(durationMs: Long) {
    val position by VoicePlayback.positionMs.collectAsStateWithLifecycle()
    val seconds = position.coerceAtLeast(0L) / 1000L
    Text("${formatAudioDuration(seconds)} / ${voiceDurationLabel(durationMs)}",
        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun VoiceSeekBar(track: VoiceTrack, state: VoicePlayback.State) {
    val position by VoicePlayback.positionMs.collectAsStateWithLifecycle()
    val duration = track.durationMs.coerceAtLeast(0L)
    var drag by remember { mutableStateOf<Float?>(null) }
    val fraction = drag ?: (position.toFloat() / duration.coerceAtLeast(1L)).coerceIn(0f, 1f)
    Slider(value = fraction, onValueChange = { drag = it },
        enabled = duration > 0L && state != VoicePlayback.State.Loading,
        onValueChangeFinished = {
            val target = drag
            drag = null
            if (target != null && VoicePlayback.status.value.current?.key == track.key) {
                VoicePlayback.seekTo((duration * target.toDouble()).roundToLong().coerceIn(0L, duration))
            }
        })
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        val previewMs = drag?.let { (duration * it.toDouble()).roundToLong() } ?: position.coerceAtLeast(0L)
        Text(formatAudioDuration(previewMs / 1000L), style = MaterialTheme.typography.labelMedium)
        Text(voiceDurationLabel(duration), style = MaterialTheme.typography.labelMedium)
    }
}
