package com.yhchat.oldchat.miniapp

import android.graphics.Paint
import android.graphics.Path
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import org.luaj.vm2.LuaTable
import org.luaj.vm2.LuaValue

// Snapshot all arguments on the Lua worker. The drawing thread never reads Lua tables.
internal class MiniDraw(val op: String, val args: List<Any?>) {
    fun n(i: Int, default: Float = 0f) = (args.getOrNull(i) as? Number)?.toFloat()?.takeIf { it.isFinite() }?.coerceIn(-100000f, 100000f) ?: default
    fun text(i: Int) = args.getOrNull(i)?.toString().orEmpty()
}

internal fun readFrame(rows: LuaTable): List<MiniDraw> {
    require(rows.length() <= 4096)
    var remaining = 32768
    return List(rows.length()) { index ->
        val row = rows.get(index + 1).checktable()
        val count = row.length() - 1
        remaining -= count
        require(count >= 0 && remaining >= 0)
        MiniDraw(row.get(1).checkjstring(), List(count) { i ->
            val value = row.get(i + 2)
            when (value.type()) {
                LuaValue.TNUMBER -> value.todouble()
                LuaValue.TBOOLEAN -> value.toboolean()
                else -> value.tojstring().take(2048)
            }
        })
    }
}

@Composable
internal fun MiniNode.Drawing(modifier: Modifier) {
    val dpi = LocalDensity.current.density
    var bounds by remember { mutableStateOf(IntSize.Zero) }
    val colors = MaterialTheme.colorScheme
    LaunchedEffect(bounds, dpi, props["_invalidate"], colors) {
        if (bounds.width > 0 && bounds.height > 0) event("_draw", bounds.width / dpi, bounds.height / dpi)
    }
    Canvas(modifier.heightIn(min = 100.dp).clipToBounds().onSizeChanged { bounds = it }.pointerInput(dpi, props["on_touch"]) {
        if (props["on_touch"] != true) return@pointerInput
        awaitPointerEventScope {
            while (true) {
                val change = awaitPointerEvent().changes.firstOrNull() ?: continue
                val action = when {
                    !change.previousPressed && change.pressed -> "down"
                    change.previousPressed && !change.pressed -> "up"
                    change.pressed -> "move"
                    else -> continue
                }
                change.consume()
                event("_touch", action, change.position.x / dpi, change.position.y / dpi)
            }
        }
    }) {
        val canvas = drawContext.canvas.nativeCanvas
        val save = canvas.save()
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        fun color(v: Any?): Int = when (v) {
            is Number -> v.toLong().toInt()
            "accent" -> colors.primary.toArgb()
            "surface_alt" -> colors.surfaceContainerHigh.toArgb()
            "surface", "bg" -> colors.surface.toArgb()
            "divider" -> colors.outlineVariant.toArgb()
            "hint", "text2" -> colors.onSurfaceVariant.toArgb()
            else -> runCatching { android.graphics.Color.parseColor(v.toString()) }.getOrDefault(colors.onSurface.toArgb())
        }
        try {
            canvas.scale(dpi, dpi)
            var depth = 0
            for (entry in props["_frame"] as? List<*> ?: emptyList<Any>()) {
                val cmd = entry as? MiniDraw ?: continue
                val x = cmd.n(0); val y = cmd.n(1); val w = cmd.n(2); val h = cmd.n(3)
                when (cmd.op) {
                    "clear" -> canvas.drawColor(color(cmd.args.firstOrNull()))
                    "save" -> if (depth < 64) { canvas.save(); depth++ }
                    "restore" -> if (depth > 0) { canvas.restore(); depth-- }
                    "translate" -> canvas.translate(x, y)
                    "rotate" -> if (cmd.args.size < 3) canvas.rotate(x) else canvas.rotate(x, y, w)
                    "scale" -> canvas.scale(x, cmd.n(1, x))
                    "fill", "color" -> {
                        if (cmd.op == "fill") paint.style = Paint.Style.FILL
                        paint.color = color(cmd.args.firstOrNull())
                    }
                    "stroke" -> {
                        paint.style = Paint.Style.STROKE
                        paint.strokeWidth = x.coerceIn(0f, 512f)
                        if (cmd.args.size > 1) paint.color = color(cmd.args[1])
                    }
                    "line_cap" -> paint.strokeCap = when (cmd.text(0)) {
                        "round" -> Paint.Cap.ROUND
                        "square" -> Paint.Cap.SQUARE
                        else -> Paint.Cap.BUTT
                    }
                    "line" -> canvas.drawLine(x, y, w, h, paint)
                    "rect" -> canvas.drawRoundRect(x, y, x+w, y+h, cmd.n(4), cmd.n(4), paint)
                    "circle" -> canvas.drawCircle(x, y, w.coerceAtLeast(0f), paint)
                    "oval" -> canvas.drawOval(x, y, x+w, y+h, paint)
                    "arc" -> canvas.drawArc(x, y, x+w, y+h, cmd.n(4), cmd.n(5), cmd.args.getOrNull(6) == true, paint)
                    "poly" -> {
                        val path = Path()
                        path.moveTo(x, y)
                        for (i in 2 until cmd.args.lastIndex step 2) path.lineTo(cmd.n(i), cmd.n(i+1))
                        path.close()
                        canvas.drawPath(path, paint)
                    }
                    "text" -> {
                        val style = paint.style
                        paint.style = Paint.Style.FILL
                        paint.textSize = cmd.n(3, 14f).coerceIn(1f, 512f)
                        canvas.drawText(cmd.text(0), cmd.n(1), cmd.n(2) - paint.ascent(), paint)
                        paint.style = style
                    }
                }
            }
        } finally { canvas.restoreToCount(save) }
    }
}
