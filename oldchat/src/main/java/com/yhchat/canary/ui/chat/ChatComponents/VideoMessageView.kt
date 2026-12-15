package com.yhchat.canary.ui.chat.ChatComponents

import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import com.yhchat.canary.ui.chat.media.VoicePlayback
import com.yhchat.oldchat.cache.MediaCache
import kotlinx.coroutines.*
import java.io.File

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun VideoMessageView(videoUrl: String, durationMs: Long, textColor: Color, onLongClick: () -> Unit,
    onError: (String) -> Unit, thumb: String?, width: Long?, height: Long?) {
    var playing by rememberSaveable(videoUrl) { mutableStateOf(false) }
    var failed by remember(thumb) { mutableStateOf(thumb.isNullOrBlank()) }
    val ratio = if (width != null && height != null && width > 0 && height > 0) (width.toFloat() / height).coerceIn(.6f, 2f) else 16f / 9
    Box(Modifier.width(if (ratio < 1) 156.dp else 248.dp).aspectRatio(ratio).clip(MaterialTheme.shapes.large)
        .background(textColor.copy(alpha = .18f)).combinedClickable(onClick = { VoicePlayback.stopActive(); playing = true }, onLongClick = onLongClick)) {
        if (!failed) AsyncImage(thumb, "视频封面", Modifier.matchParentSize(), contentScale = ContentScale.Crop, onError = { failed = true })
        else {
            val preview by produceState<android.graphics.Bitmap?>(null, videoUrl, playing) {
                if (!playing) value = withContext(Dispatchers.IO) {
                    val disk = MediaCache.active ?: return@withContext null
                    val file = disk.local(disk.key(videoUrl)) ?: return@withContext null
                    val retriever = MediaMetadataRetriever()
                    try {
                        retriever.setDataSource(file.path)
                        if (android.os.Build.VERSION.SDK_INT >= 27) retriever.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 480, (480 / ratio).toInt())
                        else retriever.frameAtTime
                    } catch (_: Exception) { null } finally { runCatching { retriever.release() } }
                }
            }
            preview?.let { Image(it.asImageBitmap(), "视频预览", Modifier.matchParentSize(), contentScale = ContentScale.Crop) }
        }
        Icon(Icons.Default.PlayArrow, "播放视频", Modifier.align(Alignment.Center).background(Color.Black.copy(alpha = .55f), CircleShape)
            .padding(8.dp).size(32.dp), tint = Color.White)
        Text(if (durationMs > 0) formatAudioDuration((durationMs + 999) / 1000) else "视频", Modifier.align(Alignment.BottomEnd)
            .padding(8.dp).background(Color.Black.copy(alpha = .65f), CircleShape).padding(horizontal = 8.dp, vertical = 3.dp),
            color = Color.White, style = MaterialTheme.typography.labelMedium)
    }
    if (playing) Dialog(onDismissRequest = { playing = false }, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        var file by remember(videoUrl) { mutableStateOf<File?>(null) }
        LaunchedEffect(videoUrl) {
            try {
                val disk = MediaCache.current()
                val local = withContext(Dispatchers.IO) { disk.load(videoUrl).file }
                if (disk === MediaCache.active) file = local else playing = false
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { playing = false; onError(e.message ?: "视频下载失败") }
        }
        Box(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding(), contentAlignment = Alignment.Center) {
            file?.let { VideoPlayer(it) { playing = false; onError(it) } } ?: CircularProgressIndicator(color = Color.White)
            IconButton({ playing = false }, Modifier.align(Alignment.TopStart)) { Icon(Icons.Default.Close, "关闭视频", tint = Color.White) }
        }
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
private fun VideoPlayer(file: File, error: (String) -> Unit) {
    val context = LocalContext.current
    var position by rememberSaveable { mutableLongStateOf(0L) }
    var play by rememberSaveable { mutableStateOf(true) }
    var speed by rememberSaveable { mutableFloatStateOf(1f) }
    var repeat by rememberSaveable { mutableStateOf(false) }
    var zoom by rememberSaveable { mutableStateOf(false) }
    var muted by rememberSaveable { mutableStateOf(false) }
    var player by remember { mutableStateOf<ExoPlayer?>(null) }
    LifecycleStartEffect(file) {
        val engine = ExoPlayer.Builder(context).setSeekBackIncrementMs(10000).setSeekForwardIncrementMs(10000).build()
        engine.addListener(object : Player.Listener {
            override fun onPlayerError(e: PlaybackException) { error("无法播放视频 · ${e.errorCodeName}") }
        })
        engine.setMediaItem(MediaItem.fromUri(Uri.fromFile(file)), position)
        engine.setPlaybackSpeed(speed)
        engine.repeatMode = if (repeat) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        engine.volume = if (muted) 0f else 1f
        engine.prepare(); engine.playWhenReady = play; player = engine
        onStopOrDispose {
            position = engine.currentPosition.coerceAtLeast(0); play = engine.playWhenReady
            player = null; engine.release()
        }
    }
    Column(Modifier.fillMaxSize()) {
        AndroidView(factory = { PlayerView(it).apply {
            setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
            setShowNextButton(false); setShowPreviousButton(false)
        } }, modifier = Modifier.weight(1f).fillMaxWidth(), update = {
            it.player = player; it.keepScreenOn = player != null
            it.resizeMode = if (zoom) AspectRatioFrameLayout.RESIZE_MODE_ZOOM else AspectRatioFrameLayout.RESIZE_MODE_FIT
        }, onRelease = { it.player = null })
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
            TextButton({
                val choices = listOf(.5f, .75f, 1f, 1.25f, 1.5f, 2f)
                speed = choices[(choices.indexOf(speed) + 1) % choices.size]; player?.setPlaybackSpeed(speed)
            }) { Text("$speed×", color = Color.White) }
            IconButton({ repeat = !repeat; player?.repeatMode = if (repeat) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF }) {
                Icon(if (repeat) Icons.Default.RepeatOne else Icons.Default.Repeat, "循环播放", tint = if (repeat) Color.Cyan else Color.White)
            }
            IconButton({ muted = !muted; player?.volume = if (muted) 0f else 1f }) {
                Icon(if (muted) Icons.Default.VolumeOff else Icons.Default.VolumeUp, "静音", tint = Color.White)
            }
            IconButton({ zoom = !zoom }) { Icon(if (zoom) Icons.Default.FullscreenExit else Icons.Default.Fullscreen, "切换适应和填充", tint = Color.White) }
        }
    }
}
