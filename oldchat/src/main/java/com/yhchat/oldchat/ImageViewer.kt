package com.yhchat.oldchat

import android.content.Context
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.rememberAsyncImagePainter
import coil.compose.AsyncImagePainter
import coil.request.ImageRequest
import coil.size.Precision
import kotlinx.coroutines.launch

@Composable
internal fun OldImageViewer(urls: List<String>, initial: Int, onDismiss: () -> Unit) {
    if (urls.isEmpty()) { LaunchedEffect(Unit) { onDismiss() }; return }
    Dialog(onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val pager = rememberPagerState(initial.coerceIn(urls.indices)) { urls.size }
        var zoomed by remember { mutableStateOf(false) }
        var locked by remember { mutableStateOf(false) }
        var drag by remember { mutableStateOf(Offset.Zero) }
        var controls by remember { mutableStateOf(true) }
        Box(Modifier.fillMaxSize().background(Color.Black).viewerDismissGesture(
            enabled = { !zoomed && !locked }, onDrag = { drag = it },
            onRelease = { if (it) onDismiss() else drag = Offset.Zero }
        )) {
            HorizontalPager(pager, Modifier.fillMaxSize().graphicsLayer {
                translationX = drag.x; translationY = drag.y
            }, userScrollEnabled = !locked && !zoomed) { index ->
                ZoomableImagePage(urls[index], active = index == pager.currentPage,
                    onToggleControls = { controls = !controls },
                    onZoomStateChange = { if (index == pager.currentPage) zoomed = it },
                    onGestureLockChange = { if (index == pager.currentPage) locked = it })
            }
            if (controls) Row(Modifier.fillMaxWidth().statusBarsPadding().padding(12.dp),
                horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("${pager.currentPage + 1} / ${urls.size}", color = Color.White)
                TextButton(onClick = onDismiss) { Text("关闭", color = Color.White) }
            }
        }
    }
}

@Composable
private fun ZoomableImagePage(
    imageUrl: String,
    reloadKey: Int = 0,
    active: Boolean = true,
    onToggleControls: () -> Unit,
    onZoomStateChange: (Boolean) -> Unit,
    onGestureLockChange: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val density = LocalDensity.current
    val requestWidth = with(density) { configuration.screenWidthDp.dp.roundToPx() * 2 }
    val requestHeight = with(density) { configuration.screenHeightDp.dp.roundToPx() * 2 }
    var scale by remember(imageUrl) { mutableFloatStateOf(1f) }
    var offsetX by remember(imageUrl) { mutableFloatStateOf(0f) }
    var offsetY by remember(imageUrl) { mutableFloatStateOf(0f) }
    var containerSize by remember(imageUrl) { mutableStateOf(Size.Zero) }
    val imageRequest = remember(context, imageUrl, requestWidth, requestHeight, reloadKey) {
        createViewerImageRequest(
            context = context,
            imageUrl = imageUrl,
            width = requestWidth,
            height = requestHeight
        ).newBuilder().apply {
            if (reloadKey > 0) {
                memoryCachePolicy(coil.request.CachePolicy.DISABLED)
                diskCachePolicy(coil.request.CachePolicy.DISABLED)
            }
        }.build()
    }
    val painter = rememberAsyncImagePainter(
        model = imageRequest
    )

    // 自适应计算原图在 Fit 模式下的显示分辨率、尺寸与位置
    val intrinsicSize = painter.intrinsicSize
    val hasIntrinsic = intrinsicSize.isSpecified && intrinsicSize.width > 0f && intrinsicSize.height > 0f
    val (fittedWidthDp, fittedHeightDp) = if (hasIntrinsic && containerSize.width > 0f && containerSize.height > 0f) {
        val imageAspect = intrinsicSize.width / intrinsicSize.height
        val containerAspect = containerSize.width / containerSize.height
        val (widthPx, heightPx) = if (imageAspect > containerAspect) {
            containerSize.width to (containerSize.width / imageAspect)
        } else {
            (containerSize.height * imageAspect) to containerSize.height
        }
        with(density) { widthPx.toDp() } to with(density) { heightPx.toDp() }
    } else {
        with(density) { containerSize.width.toDp() } to with(density) { containerSize.height.toDp() }
    }

    val fittedSize = with(density) { Size(fittedWidthDp.toPx(), fittedHeightDp.toPx()) }
    DisposableEffect(imageUrl) {
        onDispose { onZoomStateChange(false); onGestureLockChange(false) }
    }
    var zoomAnimation by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    LaunchedEffect(active, reloadKey) {
        zoomAnimation?.cancel()
        scale = 1f; offsetX = 0f; offsetY = 0f
        onGestureLockChange(false)
    }
    val pageScope = rememberCoroutineScope()
    fun toggleZoom(tap: Offset) {
        zoomAnimation?.cancel()
        val targetScale = if (kotlin.math.abs(scale - 1f) > 0.02f) 1f else 2.5f
        val centered = tap - Offset(containerSize.width / 2f, containerSize.height / 2f)
        val targetOffset = if (targetScale == 1f) Offset.Zero else boundImageOffset(
            containerSize, targetScale, fittedSize, centered * (1f - targetScale)
        )
        val fromScale = scale
        val fromOffset = Offset(offsetX, offsetY)
        onGestureLockChange(true)
        zoomAnimation = pageScope.launch {
            try {
                animate(0f, 1f, animationSpec = tween(220)) { fraction, _ ->
                    scale = fromScale + (targetScale - fromScale) * fraction
                    val offset = fromOffset + (targetOffset - fromOffset) * fraction
                    offsetX = offset.x
                    offsetY = offset.y
                }
            } finally { onGestureLockChange(false) }
        }
    }
    val transformableState = rememberTransformableState { zoomChange, panChange, _ ->
        zoomAnimation?.cancel()
        if (!zoomChange.isFinite() || zoomChange <= 0f) return@rememberTransformableState
        val newScale = (scale * zoomChange).coerceIn(1f, 5f)
        if (newScale <= 1f) {
            scale = newScale
            offsetX = 0f
            offsetY = 0f
            return@rememberTransformableState
        }

        val boundedOffset = boundImageOffset(
            containerSize = containerSize,
            contentSize = fittedSize,
            scale = newScale,
            desiredOffset = Offset(
                x = offsetX + panChange.x,
                y = offsetY + panChange.y
            )
        )

        scale = newScale
        offsetX = boundedOffset.x
        offsetY = boundedOffset.y
    }

    LaunchedEffect(scale) {
        onZoomStateChange(scale > 1.02f)
    }

    Box(
        modifier = Modifier.fillMaxSize().clipToBounds(),
        contentAlignment = Alignment.Center
    ) {
        Image(painter, "图片", contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize().onSizeChanged { containerSize = Size(it.width.toFloat(), it.height.toFloat()) }
                .transformable(transformableState, canPan = { scale > 1f })
                .pointerInput(imageUrl) { detectTapGestures(onTap = { onToggleControls() }, onDoubleTap = ::toggleZoom) }
                .graphicsLayer { scaleX = scale; scaleY = scale; translationX = offsetX; translationY = offsetY })
        when (painter.state) {
            is AsyncImagePainter.State.Loading -> CircularProgressIndicator()
            is AsyncImagePainter.State.Error -> Text("图片加载失败", color = Color.White)
            else -> Unit
        }
    }
}

private fun boundImageOffset(
    containerSize: Size,
    scale: Float,
    contentSize: Size = containerSize,
    desiredOffset: Offset
): Offset {
    val maxX = (((contentSize.width * scale) - containerSize.width) / 2f).coerceAtLeast(0f)
    val maxY = (((contentSize.height * scale) - containerSize.height) / 2f).coerceAtLeast(0f)
    return Offset(
        x = desiredOffset.x.coerceIn(-maxX, maxX),
        y = desiredOffset.y.coerceIn(-maxY, maxY)
    )
}

private fun createViewerImageRequest(
    context: Context,
    imageUrl: String,
    width: Int,
    height: Int
): ImageRequest {
    return ImageRequest.Builder(context)
        .data(imageUrl)
        .apply {
            if (imageUrl.contains(".jwznb.com")) {
                setHeader("Referer", "https://myapp.jwznb.com")
                setHeader("User-Agent", "Mozilla/5.0 (Linux; Android 10; Mobile) AppleWebKit/537.36")
            }
        }
        .size(width, height)
        .precision(Precision.INEXACT)
        .crossfade(false)
        .build()
}
