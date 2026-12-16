package com.yhchat.oldchat.miniapp

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import kotlinx.coroutines.delay

private data class MiniVideoProgress(val source: Any?, val position: Long)

/** The Lua worker publishes commands; the Android player and its callbacks stay on main. */
@Composable
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun MiniVideo(node: MiniNode, modifier: Modifier) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val uri = node.props["_videoUri"] as? String ?: ""
    val sourceVersion = node.props["_sourceVersion"]
    fun currentSource() = node.props["_videoUri"] == uri && node.props["_sourceVersion"] == sourceVersion
    val poster = node.props["_posterUri"] as? String
    val released = node.props["_released"] == true
    val controls = node.props["controls"] != false
    val fullscreen = node.props["_fullscreen"] == true && !released
    val headers = (node.props["headers"] as? Map<*, *>)?.entries?.associate { it.key.toString() to it.value.toString() }.orEmpty()
    val player = remember(node, uri, sourceVersion, headers, released) {
        if (released || uri.isBlank()) null else {
            val http = DefaultHttpDataSource.Factory().setDefaultRequestProperties(headers)
            ExoPlayer.Builder(context).setMediaSourceFactory(DefaultMediaSourceFactory(DefaultDataSource.Factory(context, http))).build().apply {
                val saved = (node.props["_videoProgress"] as? MiniVideoProgress)?.takeIf { it.source == sourceVersion }
                setMediaItem(MediaItem.fromUri(uri), saved?.position?.coerceAtLeast(0) ?: 0)
                playWhenReady = node.props["_playWhenReady"] as? Boolean ?: (node.props["autoplay"] == true)
            }
        }
    }
    var failure by remember(player) { mutableStateOf<String?>(null) }
    var rendered by remember(player) { mutableStateOf(false) }
    var buffering by remember(player) { mutableStateOf(false) }
    DisposableEffect(player, lifecycle) {
        val listener = object : Player.Listener {
            private var ready = false
            override fun onPlaybackStateChanged(state: Int) {
                if (!currentSource()) return
                buffering = state == Player.STATE_BUFFERING
                if (state == Player.STATE_READY && !ready) {
                    ready = true
                    val duration = player?.duration?.coerceAtLeast(0) ?: 0
                    node.props["duration"] = duration
                    node.event("on_ready", duration, player?.videoSize?.width ?: 0, player?.videoSize?.height ?: 0)
                }
                if (state == Player.STATE_ENDED) node.event("on_end")
            }
            override fun onRenderedFirstFrame() { if (currentSource()) rendered = true }
            override fun onIsPlayingChanged(isPlaying: Boolean) { if (currentSource()) node.props["playing"] = isPlaying }
            override fun onPlayerError(error: PlaybackException) {
                if (!currentSource()) return
                failure = "视频播放失败 · ${error.errorCodeName}"
                node.props["playing"] = false
                node.event("on_error", failure)
            }
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) player?.pause()
        }
        player?.addListener(listener)
        lifecycle.addObserver(observer)
        player?.prepare()
        onDispose {
            lifecycle.removeObserver(observer)
            player?.let {
                if (currentSource()) {
                    node.props["_videoProgress"] = MiniVideoProgress(sourceVersion, it.currentPosition.coerceAtLeast(0))
                    node.props["position"] = it.currentPosition.coerceAtLeast(0)
                    node.props["playing"] = false
                }
                it.removeListener(listener)
                it.release()
            }
        }
    }
    SideEffect {
        player?.repeatMode = if (node.props["loop"] == true) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        player?.volume = if (node.props["muted"] == true) 0f else 1f
    }
    LaunchedEffect(player, node.props["_playWhenReady"], node.props["_playVersion"], node.props["autoplay"]) {
        player?.playWhenReady = node.props["_playWhenReady"] as? Boolean ?: (node.props["autoplay"] == true)
    }
    LaunchedEffect(player, node.props["_seekVersion"]) {
        if (player != null) (node.props.remove("_seekMs") as? Number)?.toLong()?.let {
            player.seekTo(it.coerceAtLeast(0))
        }
    }
    LaunchedEffect(player) {
        while (player != null) {
            if (currentSource()) {
                node.props["_videoProgress"] = MiniVideoProgress(sourceVersion, player.currentPosition.coerceAtLeast(0))
                node.props["position"] = player.currentPosition.coerceAtLeast(0)
                node.props["duration"] = player.duration.coerceAtLeast(0)
            }
            delay(250)
        }
    }
    val area = if (node.props["height"] == null && node.props["weight"] == null) modifier.height(200.dp) else modifier
    Box(area.background(Color.Black), contentAlignment = Alignment.Center) {
        if (!rendered && !poster.isNullOrBlank()) AsyncImage(poster, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
        if (!fullscreen) VideoSurface(player, controls, Modifier.matchParentSize())
        if (buffering) CircularProgressIndicator(color = Color.White)
        failure?.let { Text(it, color = Color.White, modifier = Modifier.padding(16.dp)) }
        if (controls && player != null && !fullscreen) IconButton({ node.props["_fullscreen"] = true }, Modifier.align(Alignment.TopEnd)) {
            Icon(Icons.Default.Fullscreen, "全屏播放", tint = Color.White)
        }
    }
    if (fullscreen) Dialog(onDismissRequest = { node.props["_fullscreen"] = false },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Box(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding()) {
            VideoSurface(player, controls, Modifier.fillMaxSize())
            IconButton({ node.props["_fullscreen"] = false }, Modifier.align(Alignment.TopStart)) {
                Icon(Icons.Default.Close, "退出全屏", tint = Color.White)
            }
        }
    }
}

@Composable
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private fun VideoSurface(engine: ExoPlayer?, controls: Boolean, modifier: Modifier) {
    AndroidView(factory = { PlayerView(it).apply {
        setShowBuffering(PlayerView.SHOW_BUFFERING_ALWAYS)
        setShowNextButton(false)
        setShowPreviousButton(false)
    } }, modifier = modifier, update = {
        it.player = engine
        it.useController = controls
        it.keepScreenOn = engine?.isPlaying == true
    }, onRelease = { it.player = null })
}
