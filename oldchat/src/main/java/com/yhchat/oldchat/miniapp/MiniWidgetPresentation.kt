package com.yhchat.oldchat.miniapp

import android.view.animation.AccelerateInterpolator
import android.view.animation.BounceInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.view.animation.OvershootInterpolator
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.platform.LocalDensity
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

internal fun miniThemeColorName(value: String): String = when (val name = value.removePrefix("@").lowercase()) {
    "text_primary" -> "text"
    "text_secondary" -> "text2"
    "text_hint" -> "hint"
    "primary" -> "accent"
    "on_accent" -> "accent_text"
    "card", "row" -> "surface"
    "input" -> "input_bg"
    "button", "chip" -> "surface_alt"
    "topbar_bg", "tabbar" -> "topbar"
    "badge_bg" -> "badge"
    "bubble_in_bg" -> "bubble_in"
    "bubble_out_bg" -> "bubble_out"
    "warning" -> "warn"
    else -> name
}

/** Layout measurements and property animation shared by every Compose node. */
@Composable
internal fun miniWidgetPresentation(node: MiniNode, modifier: Modifier): Modifier {
    val density = LocalDensity.current.density
    var animated by remember(node) { mutableStateOf<Map<String, Float>?>(null) }
    val command = node.props["_widgetAnimation"] as? MiniWidgetCommand
    LaunchedEffect(node) {
        snapshotFlow { node.pendingWidgetCommands("post") }.collect { commands ->
            if (commands.isNotEmpty()) {
                // A node can receive post() before it has ever entered composition.
                snapshotFlow { node.props["_measuredWidth"] != null }.first { it }
                withFrameNanos { }
                withFrameNanos { }
                for (posted in commands) {
                    node.finishWidgetCommands(listOf(posted))
                    posted.onEnd?.invoke()
                }
            }
        }
    }
    fun value(key: String, default: Float = 0f): Float = animated?.get(key) ?: widgetNumber(node.props[key], default)
    LaunchedEffect(command?.id) {
        val request = command ?: return@LaunchedEffect
        if (node.props["_animationHandled"] == request.id) return@LaunchedEffect
        node.props["_animationHandled"] = request.id
        val options = request.args.firstOrNull() as? Map<*, *> ?: return@LaunchedEffect
        val from = mapOf(
            "alpha" to value("alpha", 1f), "rotation" to value("rotation"),
            "translation_x" to value("translation_x"), "translation_y" to value("translation_y"),
            "scale_x" to value("scale_x", value("scale", 1f)), "scale_y" to value("scale_y", value("scale", 1f))
        )
        val to = from.toMutableMap()
        for (key in from.keys) if (options.containsKey(key)) to[key] = widgetNumber(options[key], from.getValue(key))
        if (options.containsKey("x")) to["translation_x"] = widgetNumber(options["x"])
        if (options.containsKey("y")) to["translation_y"] = widgetNumber(options["y"])
        if (options.containsKey("scale")) {
            if (!options.containsKey("scale_x")) to["scale_x"] = widgetNumber(options["scale"], 1f)
            if (!options.containsKey("scale_y")) to["scale_y"] = widgetNumber(options["scale"], 1f)
        }
        to["alpha"] = to.getValue("alpha").coerceIn(0f, 1f)
        animated = from
        // The target survives unmounting; the coroutine and end callback do not.
        for (key in listOf("alpha", "rotation", "translation_x", "translation_y", "scale_x", "scale_y")) {
            if (options.containsKey(key) || key == "translation_x" && options.containsKey("x") || key == "translation_y" && options.containsKey("y")) {
                node.props[key] = to.getValue(key)
            }
        }
        if (options.containsKey("scale")) {
            node.props["scale"] = widgetNumber(options["scale"], 1f)
            if (!options.containsKey("scale_x")) node.props.remove("scale_x")
            if (!options.containsKey("scale_y")) node.props.remove("scale_y")
        }
        val interpolator = when (options["ease"]?.toString()) {
            "linear" -> LinearInterpolator()
            "accelerate" -> AccelerateInterpolator()
            "bounce" -> BounceInterpolator()
            "overshoot" -> OvershootInterpolator()
            else -> DecelerateInterpolator()
        }
        val duration = widgetNumber(options["duration"], 250f).toInt().coerceIn(0, 60000)
        delay(widgetNumber(options["delay"]).toLong().coerceIn(0L, 60000L))
        animate(0f, 1f, animationSpec = tween(durationMillis = duration, easing = Easing { interpolator.getInterpolation(it) })) { fraction, _ ->
            animated = from.mapValues { (key, start) -> start + (to.getValue(key) - start) * fraction }
        }
        animated = null
        request.onEnd?.invoke()
    }
    return modifier.onGloballyPositioned { coordinates ->
        val position = coordinates.positionOnScreen()
        node.props["_measuredWidth"] = coordinates.size.width / density
        node.props["_measuredHeight"] = coordinates.size.height / density
        node.props["_screenX"] = position.x / density
        node.props["_screenY"] = position.y / density
    }.graphicsLayer {
        alpha = when {
            node.props["visibility"] == "invisible" -> 0f
            node.props["enabled"] == false && node.kind in setOf("button", "input") -> 0.45f * value("alpha", 1f).coerceIn(0f, 1f)
            else -> value("alpha", 1f).coerceIn(0f, 1f)
        }
        rotationZ = value("rotation")
        scaleX = value("scale_x", value("scale", 1f))
        scaleY = value("scale_y", value("scale", 1f))
        translationX = value("translation_x") * density
        translationY = value("translation_y") * density
    }
}
