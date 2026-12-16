package com.yhchat.oldchat.miniapp

import java.util.concurrent.atomic.AtomicLong

/** UI commands contain Kotlin values only. Callbacks must enqueue Lua work, never execute Lua on UI. */
internal data class MiniWidgetCommand(
    val id: Long,
    val name: String,
    val args: List<Any?>,
    val onEnd: (() -> Unit)? = null
)

private val widgetCommandIds = AtomicLong()

internal fun MiniNode.pendingWidgetCommands(vararg names: String): List<MiniWidgetCommand> =
    (props["_widgetCommands"] as? List<*>)?.filterIsInstance<MiniWidgetCommand>()
        ?.filter { it.name in names } ?: emptyList()

internal fun MiniNode.finishWidgetCommands(commands: List<MiniWidgetCommand>) {
    if (commands.isEmpty()) return
    val ids = commands.map { it.id }.toSet()
    synchronized(this) {
        val remaining = (props["_widgetCommands"] as? List<*>)?.filterIsInstance<MiniWidgetCommand>()
            ?.filterNot { it.id in ids }.orEmpty()
        props["_widgetCommands"] = remaining
    }
}

internal fun widgetNumber(value: Any?, fallback: Float = 0f): Float = when (value) {
    is Number -> value.toFloat()
    is String -> value.removeSuffix("dp").toFloatOrNull()
    else -> null
}?.takeIf { it.isFinite() } ?: fallback

/**
 * Host bridge entry point. size/position return multiple dp values as a List; the host must
 * expand them to Lua varargs. Commands run when the node is mounted. go_back returns the
 * most recently published can-go-back state; actual navigation is asynchronous.
 *
 * For animate, convert the Lua options table to Map<String, Any?> and pass onEnd separately.
 * For set_lyrics, preserve the lrc/yrc/translation/tlyric/roman string keys in that Map.
 */
internal fun miniWidgetMethod(
    node: MiniNode,
    method: String,
    args: List<Any?> = emptyList(),
    onEnd: (() -> Unit)? = null
): Any? {
    when (method) {
        "size", "dimensions" -> return listOf(node.props["_measuredWidth"] ?: 0f, node.props["_measuredHeight"] ?: 0f)
        "position" -> return listOf(node.props["_screenX"] ?: 0f, node.props["_screenY"] ?: 0f)
        "first_visible" -> return node.props["_firstVisible"] ?: 0
        "last_visible" -> return node.props["_lastVisible"] ?: 0
        "at_bottom" -> return node.props["_atBottom"] ?: true
        "set_lyrics" -> {
            require(node.kind == "lyrics") { "需要歌词控件" }
            val source = args.firstOrNull()
            node.props["lyrics"] = source
            if (source == null) for (key in listOf("lrc", "yrc", "translation", "tlyric", "roman")) node.props.remove(key)
            // Return the real parsed count even before the view is mounted.
            return parseMiniLyrics(source).size
        }
        "set_time", "seek_to" -> {
            require(node.kind == "lyrics") { "需要歌词控件" }
            node.props["time"] = widgetNumber(args.firstOrNull()).coerceAtLeast(0f).toLong()
            if (args.getOrNull(1) is Boolean) node.props["playing"] = args[1]
            if (method == "set_time") return null
        }
        "load", "eval", "go_back" -> require(node.kind == "web") { "需要网页控件" }
        "post" -> Unit
        "focus", "blur", "insert", "select_all" -> require(node.kind == "input") { "需要输入框" }
        "scroll_to", "scroll_to_top", "scroll_to_bottom" -> require(node.kind in setOf("scroll", "hscroll", "page", "listview")) { "需要滚动控件" }
        "animate" -> {
            require(args.firstOrNull() is Map<*, *>) { "动画参数必须是属性表" }
            // Replacing this command cancels the previous property animation.
            node.props["_widgetAnimation"] = MiniWidgetCommand(widgetCommandIds.incrementAndGet(), method, args.toList(), onEnd)
            return null
        }
        else -> return null
    }
    val command = MiniWidgetCommand(widgetCommandIds.incrementAndGet(), method, args.toList(), onEnd)
    synchronized(node) {
        val pending = (node.props["_widgetCommands"] as? List<*>)?.filterIsInstance<MiniWidgetCommand>().orEmpty()
        require(pending.size < 256) { "待执行界面命令过多" }
        node.props["_widgetCommands"] = pending + command
    }
    return if (method == "go_back") node.props["_webCanGoBack"] == true else null
}
