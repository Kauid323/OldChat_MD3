package com.yhchat.oldchat.miniapp

import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.suspendCancellableCoroutine
import org.luaj.vm2.LuaTable
import org.luaj.vm2.LuaValue
import kotlin.coroutines.resume
import kotlin.math.ceil
import kotlin.math.floor

// Snapshot all arguments on the Lua worker. The drawing thread never reads Lua tables.
internal class MiniDraw(val op: String, val args: List<Any?>) {
    fun n(i: Int, default: Float = 0f) = (args.getOrNull(i) as? Number)?.toFloat()?.takeIf { it.isFinite() }?.coerceIn(-100000f, 100000f) ?: default
    fun text(i: Int) = args.getOrNull(i)?.toString().orEmpty()
}

internal fun readFrame(rows: LuaTable): List<MiniDraw> {
    require(rows.length() <= 4096) { "画布指令过多" }
    var remaining = 131072
    var textBudget = 2_000_000
    var triangleBudget = 131072
    fun snapshot(value: LuaValue, depth: Int = 0): Any? {
        require(depth <= 8 && --remaining >= 0) { "画布参数过多" }
        return when (value.type()) {
            LuaValue.TNIL -> null
            LuaValue.TBOOLEAN -> value.toboolean()
            LuaValue.TNUMBER -> value.todouble().also { require(it.isFinite()) { "画布坐标必须是有限数值" } }
            LuaValue.TSTRING -> value.tojstring().take(32768).also {
                textBudget -= it.length
                require(textBudget >= 0) { "画布文字参数过大" }
            }
            LuaValue.TTABLE -> {
                val table = value.checktable()
                val keys = table.keys()
                require(keys.size <= 8192) { "画布数组过大" }
                if (keys.all { it.isint() && it.toint() in 1..table.length() })
                    List(table.length()) { snapshot(table.rawget(it + 1), depth + 1) }
                else keys.associate { it.tojstring() to snapshot(table.get(it), depth + 1) }
            }
            else -> throw IllegalArgumentException("画布参数类型不支持")
        }
    }
    return List(rows.length()) { index ->
        val row = rows.get(index + 1).checktable()
        val op = row.get(1).checkjstring()
        val count = row.get("n").optint(row.length()) - 1
        require(count in 0..8192)
        if (op == "triangles") {
            val triangles = MiniCanvasTriangles.snapshot(List(count) { row.get(it + 2) })
            triangleBudget -= triangles.triangleCount
            require(triangleBudget >= 0) { "单帧三角形过多" }
            MiniDraw(op, listOf(triangles))
        } else MiniDraw(op, List(count) { snapshot(row.get(it + 2)) })
    }
}

private fun canvasColor(value: Any?, colors: ColorScheme, palette: Map<String, Int>?, fallback: Int): Int {
    if (value is Number) return value.toLong().toInt()
    if (value is String) palette?.get(miniThemeColorName(value))?.let { return it }
    return when (val text = value?.toString()?.removePrefix("@")?.lowercase()) {
        null -> fallback
        "none", "transparent", "false" -> android.graphics.Color.TRANSPARENT
        "bg", "surface", "dialog_bg", "row" -> colors.surface.toArgb()
        "card", "topbar", "topbar_bg", "tabbar", "bubble_in", "bubble_in_bg" -> colors.surfaceContainer.toArgb()
        "surface_alt", "input", "input_bg", "chip", "button" -> colors.surfaceContainerHigh.toArgb()
        "text", "text_primary", "topbar_text", "input_text", "bubble_in_text" -> colors.onSurface.toArgb()
        "text2", "text_secondary", "hint", "text_hint" -> colors.onSurfaceVariant.toArgb()
        "accent", "primary", "mention" -> colors.primary.toArgb()
        "accent_text", "on_accent" -> colors.onPrimary.toArgb()
        "bubble_out", "bubble_out_bg" -> colors.primaryContainer.toArgb()
        "bubble_out_text" -> colors.onPrimaryContainer.toArgb()
        "divider", "border" -> colors.outlineVariant.toArgb()
        "danger", "badge", "badge_bg" -> colors.error.toArgb()
        "badge_text" -> colors.onError.toArgb()
        "success" -> 0xff258653.toInt()
        "warn", "warning" -> 0xffbc7200.toInt()
        else -> runCatching {
            val expanded = if (text.startsWith('#') && text.length in 4..5)
                "#" + text.drop(1).map { "$it$it" }.joinToString("") else text
            android.graphics.Color.parseColor(expanded)
        }.getOrDefault(fallback)
    }
}

private fun drawCanvasImage(canvas: android.graphics.Canvas, command: MiniDraw, image: MiniCanvasImage, paint: Paint, density: Float) {
    val bitmap = image.bitmap
    if (bitmap.isRecycled) return
    val originalW = image.originalWidth.toFloat()
    val originalH = image.originalHeight.toFloat()
    var sx = 0f; var sy = 0f; var sw = originalW; var sh = originalH
    var dx: Float; var dy: Float; var dw: Float; var dh: Float
    if (command.op == "tile") {
        val columns = command.n(1, 1f).toInt().coerceIn(1, 65536)
        val rows = command.n(2, 1f).toInt().coerceIn(1, 65536)
        val index = (command.n(3, 1f).toInt() - 1).coerceAtLeast(0)
        sw = originalW / columns; sh = originalH / rows
        sx = (index % columns) * sw; sy = (index / columns).coerceAtMost(rows - 1) * sh
        dx = command.n(4); dy = command.n(5); dw = command.n(6, sw / density); dh = command.n(7, sh / density)
    } else if (command.op == "sprite" || command.args.size >= 9) {
        sx = command.n(1); sy = command.n(2); sw = command.n(3); sh = command.n(4)
        dx = command.n(5); dy = command.n(6); dw = command.n(7, sw / density); dh = command.n(8, sh / density)
    } else {
        dx = command.n(1); dy = command.n(2); dw = command.n(3, originalW / density); dh = command.n(4, originalH / density)
        val crop = command.args.getOrNull(5)
        fun component(key: String, index: Int, fallback: Float) = widgetNumber(when (crop) {
            is Map<*, *> -> crop[key] ?: crop[(index + 1).toString()]
            is List<*> -> crop.getOrNull(index)
            else -> null
        }, fallback)
        if (crop is List<*> || crop is Map<*, *>) {
            sx = component("x", 0, 0f); sy = component("y", 1, 0f)
            sw = component("w", 2, originalW); sh = component("h", 3, originalH)
        }
    }
    if (sw <= 0f || sh <= 0f || dw <= 0f || dh <= 0f) return
    val left = sx.coerceIn(0f, originalW); val top = sy.coerceIn(0f, originalH)
    val right = (sx + sw).coerceIn(0f, originalW); val bottom = (sy + sh).coerceIn(0f, originalH)
    if (right <= left || bottom <= top) return
    val target = RectF(dx + (left - sx) / sw * dw, dy + (top - sy) / sh * dh,
        dx + (right - sx) / sw * dw, dy + (bottom - sy) / sh * dh)
    val source = Rect(floor(left / originalW * bitmap.width).toInt(), floor(top / originalH * bitmap.height).toInt(),
        ceil(right / originalW * bitmap.width).toInt().coerceAtMost(bitmap.width), ceil(bottom / originalH * bitmap.height).toInt().coerceAtMost(bitmap.height))
    canvas.drawBitmap(bitmap, source, target, paint)
}

@Composable
internal fun MiniNode.Drawing(modifier: Modifier) {
    val node = this
    val dpi = LocalDensity.current.density
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    var bounds by remember { mutableStateOf(IntSize.Zero) }
    var assetVersion by remember { mutableIntStateOf(0) }
    val assets = remember(node, context) { MiniCanvasAssets(context, node) { assetVersion++ } }
    val frame = props["_frame"] as? List<*> ?: emptyList<Any>()
    val frameSources = frame.mapNotNull { entry ->
        val command = entry as? MiniDraw ?: return@mapNotNull null
        when (command.op) {
            "image", "sprite", "tile" -> command.text(0)
            "triangles" -> (command.args.firstOrNull() as? MiniCanvasTriangles)?.image
            else -> null
        }
    }.distinct()
    SideEffect { assets.setFrameSources(frameSources) }
    DisposableEffect(assets) {
        props["_canvasAssets"] = assets
        onDispose {
            if (props["_canvasAssets"] === assets) props.remove("_canvasAssets")
            assets.close()
        }
    }
    val colors = MaterialTheme.colorScheme
    val palette = LocalMiniTheme.current?.colors
    val fps = widgetNumber(props["fps"]).toInt().coerceIn(0, 120)
    val frameClock = remember { longArrayOf(0L) }
    LaunchedEffect(bounds, dpi, props["_invalidate"], props["on_draw"], colors, palette, fps, assetVersion, owner) {
        if (bounds.width <= 0 || bounds.height <= 0 || props["on_draw"] != true) return@LaunchedEffect
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            var lastTick = 0L
            while (true) {
                val now = withFrameNanos { it }
                if (lastTick != 0L && fps > 0 && now - lastTick < 1_000_000_000L / fps) continue
                val dt = if (frameClock[0] == 0L) 0.0 else ((now - frameClock[0]) / 1e9).coerceIn(0.0, 0.25)
                frameClock[0] = now
                lastTick = now
                // Wait for the worker to finish this frame instead of queuing unbounded draw calls.
                suspendCancellableCoroutine<Unit> { continuation ->
                    request("_draw", arrayOf<Any?>(bounds.width / dpi, bounds.height / dpi, dt)) {
                        if (continuation.isActive) continuation.resume(Unit)
                    }
                }
                if (fps == 0) awaitCancellation()
            }
        }
    }
    var m = modifier
    if (props["height"] == null && widgetNumber(props["weight"]) <= 0f) m = m.height(200.dp)
    Canvas(m.heightIn(max = 4096.dp).clipToBounds().onSizeChanged { bounds = it }.pointerInput(dpi, props["on_touch"], props["enabled"]) {
        if (props["on_touch"] != true || props["enabled"] == false) return@pointerInput
        var pressed = false
        var lastX = 0f
        var lastY = 0f
        try {
            awaitPointerEventScope {
                while (true) {
                    val change = awaitPointerEvent().changes.firstOrNull() ?: continue
                    val action = when {
                        !change.previousPressed && change.pressed -> "down"
                        change.previousPressed && !change.pressed -> "up"
                        change.pressed -> "move"
                        else -> continue
                    }
                    pressed = change.pressed
                    lastX = change.position.x / dpi; lastY = change.position.y / dpi
                    change.consume()
                    event("_touch", action, lastX, lastY, size.width / dpi, size.height / dpi, change.uptimeMillis)
                }
            }
        } catch (cancel: CancellationException) {
            if (pressed) event("_touch", "cancel", lastX, lastY, size.width / dpi, size.height / dpi, SystemClock.uptimeMillis())
            throw cancel
        }
    }) {
        assetVersion // Read during draw: arriving bitmaps invalidate the native canvas.
        val canvas = drawContext.canvas.nativeCanvas
        val save = canvas.save()
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.BLACK }
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.BLACK; textSize = 14f }
        val imagePaint = Paint(Paint.FILTER_BITMAP_FLAG)
        val meshPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        try {
            canvas.scale(dpi, dpi)
            var depth = 0
            for (entry in frame) {
                val cmd = entry as? MiniDraw ?: continue
                val x = cmd.n(0); val y = cmd.n(1); val w = cmd.n(2); val h = cmd.n(3)
                when (cmd.op) {
                    "clear" -> canvas.drawColor(canvasColor(cmd.args.firstOrNull(), colors, palette, android.graphics.Color.TRANSPARENT))
                    "save" -> if (depth < 64) { canvas.save(); depth++ }
                    "restore" -> if (depth > 0) { canvas.restore(); depth-- }
                    "translate" -> canvas.translate(x, y)
                    "rotate" -> if (cmd.args.size < 3) canvas.rotate(x) else canvas.rotate(x, y, w)
                    "scale" -> canvas.scale(x, cmd.n(1, x))
                    "color" -> {
                        val color = canvasColor(cmd.args.firstOrNull(), colors, palette, android.graphics.Color.BLACK)
                        paint.color = color; textPaint.color = color
                    }
                    "alpha" -> {
                        val alpha = (cmd.n(0, 1f).coerceIn(0f, 1f) * 255f).toInt()
                        paint.alpha = alpha; textPaint.alpha = alpha
                    }
                    "fill" -> {
                        paint.style = Paint.Style.FILL
                        if (cmd.args.firstOrNull() != null) paint.color = canvasColor(cmd.args[0], colors, palette, paint.color)
                    }
                    "stroke" -> {
                        paint.style = Paint.Style.STROKE
                        paint.strokeWidth = cmd.n(0, 1f).coerceIn(0f, 512f)
                        if (cmd.args.getOrNull(1) != null) paint.color = canvasColor(cmd.args[1], colors, palette, paint.color)
                    }
                    "line_cap" -> paint.strokeCap = when (cmd.text(0)) {
                        "round" -> Paint.Cap.ROUND
                        "square" -> Paint.Cap.SQUARE
                        else -> Paint.Cap.BUTT
                    }
                    "line" -> {
                        val style = paint.style
                        paint.style = Paint.Style.STROKE
                        if (paint.strokeWidth <= 0f) paint.strokeWidth = 1f
                        canvas.drawLine(x, y, w, h, paint)
                        paint.style = style
                    }
                    "rect" -> canvas.drawRoundRect(x, y, x + w, y + h, cmd.n(4).coerceAtLeast(0f), cmd.n(4).coerceAtLeast(0f), paint)
                    "circle" -> canvas.drawCircle(x, y, w.coerceAtLeast(0f), paint)
                    "oval" -> canvas.drawOval(x, y, x + w, y + h, paint)
                    "arc" -> canvas.drawArc(x, y, x + w, y + h, cmd.n(4), cmd.n(5), cmd.args.getOrNull(6) == true, paint)
                    "poly" -> {
                        val points = cmd.args.firstOrNull() as? List<*> ?: cmd.args
                        fun coordinate(index: Int) = widgetNumber(points.getOrNull(index)).coerceIn(-100000f, 100000f)
                        if (points.size >= 2) {
                            val path = Path()
                            path.moveTo(coordinate(0), coordinate(1))
                            for (i in 2 until points.lastIndex step 2) path.lineTo(coordinate(i), coordinate(i + 1))
                            if (cmd.args.firstOrNull() !is List<*> || cmd.args.getOrNull(1) != false) path.close()
                            canvas.drawPath(path, paint)
                        }
                    }
                    "text" -> {
                        textPaint.textSize = cmd.n(3, 14f).coerceIn(1f, 512f)
                        textPaint.isFakeBoldText = cmd.args.getOrNull(5) == true
                        textPaint.textAlign = when (cmd.text(4)) { "center" -> Paint.Align.CENTER; "right" -> Paint.Align.RIGHT; else -> Paint.Align.LEFT }
                        canvas.drawText(cmd.text(0), cmd.n(1), cmd.n(2) - textPaint.ascent(), textPaint)
                    }
                    "pixelated", "smooth" -> {
                        val enabled = cmd.args.firstOrNull() != false
                        val smooth = if (cmd.op == "pixelated") !enabled else enabled
                        imagePaint.isFilterBitmap = smooth; imagePaint.isDither = smooth
                    }
                    "image", "sprite", "tile" -> assets.get(cmd.text(0), forFrame = true)?.let { image ->
                        imagePaint.alpha = paint.alpha
                        drawCanvasImage(canvas, cmd, image, imagePaint, dpi)
                    }
                    "triangles" -> (cmd.args.firstOrNull() as? MiniCanvasTriangles)?.let { triangles ->
                        val bitmap = triangles.image?.let { assets.get(it, forFrame = true) }?.bitmap
                        meshPaint.color = paint.color
                        meshPaint.alpha = paint.alpha
                        triangles.draw(canvas, meshPaint, bitmap)
                    }
                }
            }
        } finally { canvas.restoreToCount(save) }
    }
}
