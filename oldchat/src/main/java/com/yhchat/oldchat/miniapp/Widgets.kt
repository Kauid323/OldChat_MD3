@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.yhchat.oldchat.miniapp

import androidx.compose.foundation.*
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.fromHtml
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.CachePolicy
import coil.request.ImageRequest
import kotlin.math.round

private fun Any?.number(default: Float = 0f): Float = when (this) {
    is Number -> toFloat()
    is String -> removeSuffix("dp").toFloatOrNull()
    else -> null
}?.takeIf { it.isFinite() } ?: default

private fun MiniNode.num(key: String, default: Float = 0f) = props[key].number(default)
private fun MiniNode.str(key: String, default: String = "") = props[key]?.toString() ?: default
private fun MiniNode.flag(key: String, default: Boolean = false) = props[key] as? Boolean ?: default
private fun MiniNode.bound(key: String) = props[key] != null && props[key] != false
private val MiniNode.shown get() = flag("visible", true) && str("visibility") != "gone" &&
    (kind != "badge" || num("count") > 0)
private val MiniNode.active get() = flag("enabled", true) && str("visibility") != "invisible"
private val MiniNode.square get() = kind in setOf("image", "avatar", "icon", "spacer")
private val MiniNode.layoutAlign get() = str("layout_align", if (kind in setOf("text", "label", "button", "input")) "" else str("align"))
private val MiniNode.autoWidth get() = props["width"] == null && !(square && props["size"] != null) &&
    kind !in setOf("badge", "tag", "bubble", "avatar", "icon", "loading_view")

private fun MiniNode.weightFor(axis: String): Float {
    if (props[axis] != null || (square && props["size"] != null)) return 0f
    val spacer = kind == "spacer" && props["width"] == null && props["height"] == null
    return num("weight", if (spacer) 1f else 0f).coerceIn(0f, 10000f)
}

private fun MiniNode.insets(name: String, default: Int = 0): PaddingValues {
    val v = props[name]
    fun side(side: String, index: Int): androidx.compose.ui.unit.Dp {
        val axis = if (index % 2 == 0) "y" else "x"
        val base = when (v) {
            is List<*> -> v.getOrNull(if (v.size == 2) index % 2 else index)
            is Map<*, *> -> v[side] ?: v[side.take(1)] ?: v[axis]
            else -> v
        }
        return (props["${name}_$side"] ?: base).number(default.toFloat()).coerceIn(0f, 4096f).dp
    }
    return PaddingValues(side("left", 3), side("top", 0), side("right", 1), side("bottom", 2))
}

private fun Modifier.dimension(value: Any?, horizontal: Boolean): Modifier {
    val n = value.number(-2f)
    return when {
        n == -1f || value in listOf("match", "fill", "match_parent", "100%") -> if (horizontal) fillMaxWidth() else fillMaxHeight()
        n >= 0 -> if (horizontal) width(n.coerceAtMost(8192f).dp) else height(n.coerceAtMost(8192f).dp)
        else -> this
    }
}

private fun String.horizontal() = when {
    contains("right") -> Alignment.End
    contains("center_horizontal") || split('|', ',').contains("center") -> Alignment.CenterHorizontally
    else -> Alignment.Start
}
private fun String.vertical(row: Boolean = false) = when {
    contains("bottom") -> Alignment.Bottom
    contains("top") -> Alignment.Top
    row || contains("center_vertical") || split('|', ',').contains("center") -> Alignment.CenterVertically
    else -> Alignment.Top
}
private fun String.anchor(): Alignment = when (vertical()) {
    Alignment.Bottom -> when (horizontal()) {
        Alignment.End -> Alignment.BottomEnd
        Alignment.Start -> Alignment.BottomStart
        else -> Alignment.BottomCenter
    }
    Alignment.Top -> when (horizontal()) {
        Alignment.End -> Alignment.TopEnd
        Alignment.Start -> Alignment.TopStart
        else -> Alignment.TopCenter
    }
    else -> when (horizontal()) {
        Alignment.End -> Alignment.CenterEnd
        Alignment.Start -> Alignment.CenterStart
        else -> Alignment.Center
    }
}

@Composable
internal fun miniWidgetPalette(value: Any?, fallback: Color): Color {
    val c = MaterialTheme.colorScheme
    if (value is Number) return Color(value.toLong().toInt())
    if (value is String) LocalMiniTheme.current?.colors?.get(miniThemeColorName(value))?.let { return Color(it) }
    return when (val text = value?.toString()?.removePrefix("@")?.lowercase()) {
        null -> fallback
        "none", "false", "transparent" -> Color.Transparent
        "bg", "surface", "dialog_bg", "row" -> c.surface
        "card", "topbar", "topbar_bg", "tabbar", "bubble_in", "bubble_in_bg" -> c.surfaceContainer
        "surface_alt", "input", "input_bg", "chip", "button" -> c.surfaceContainerHigh
        "text", "text_primary", "topbar_text", "input_text", "bubble_in_text" -> c.onSurface
        "text2", "text_secondary" -> c.onSurfaceVariant
        "text_hint", "hint" -> c.onSurfaceVariant.copy(alpha = 0.7f)
        "accent", "primary", "mention" -> c.primary
        "accent_text", "on_accent" -> c.onPrimary
        "bubble_out", "bubble_out_bg" -> c.primaryContainer
        "bubble_out_text" -> c.onPrimaryContainer
        "border", "divider" -> c.outlineVariant
        "danger", "badge", "badge_bg" -> c.error
        "badge_text" -> c.onError
        "success" -> Color(0xff258653)
        "warn", "warning" -> Color(0xffbc7200)
        else -> runCatching {
            val hex = if (text.startsWith('#') && text.length in 4..5)
                "#" + text.drop(1).map { "$it$it" }.joinToString("") else text
            Color(android.graphics.Color.parseColor(hex))
        }.getOrDefault(fallback)
    }
}

@Composable
private fun palette(value: Any?, fallback: Color): Color = miniWidgetPalette(value, fallback)

@Composable
internal fun MiniWidget(node: MiniNode, modifier: Modifier = Modifier) {
    if (!node.shown) return
    key(node) { node.Widget(modifier) }
}

@Composable
private fun MiniNode.Widget(modifier: Modifier) {
    val c = MaterialTheme.colorScheme
    val button = kind == "button"
    val style = str("style")
    val card = kind == "card" || kind == "section"
    val size = if (square) props["size"] ?: when (kind) { "avatar" -> 40; "icon" -> 22; else -> null } else null
    val rounded = when {
        button || kind == "tag" || kind == "badge" -> 50f
        card || kind == "bubble" -> 16f
        kind == "avatar" && str("shape") == "rounded" -> 8f
        else -> 0f
    }
    val radius = num("radius", rounded).coerceIn(0f, 4096f)
    val shape = if (kind == "avatar" && str("shape", "circle") == "circle") CircleShape else RoundedCornerShape(radius.dp)
    val fill = when {
        button -> when (style) {
            "primary" -> c.primary
            "danger" -> c.error
            "flat", "link", "text" -> Color.Transparent
            else -> c.secondaryContainer
        }
        kind == "bubble" -> if (flag("mine")) c.primaryContainer else c.surfaceContainer
        card -> c.surfaceContainer
        kind == "tag" -> if (flag("gold")) Color(0xffffdf93) else c.secondaryContainer
        kind == "badge" -> c.error
        else -> Color.Transparent
    }
    val background = palette(props["bg"] ?: props["background"], fill)
    val stroke = num("border", if (props["border_color"] != null) 1f else 0f).coerceIn(0f, 256f)
    var m = modifier.padding(insets("margin"))
        .dimension(props["width"] ?: size, true).dimension(props["height"] ?: size, false)
        .sizeIn(minWidth = num("min_width").coerceIn(0f, 4096f).dp,
            minHeight = num("min_height", if (button) 38f else 0f).coerceIn(0f, 4096f).dp)
    if (str("visibility") == "invisible") m = m.clearAndSetSemantics { }
    m = miniWidgetPresentation(this, m)
    if (radius > 0 || kind == "avatar") m = m.clip(shape)
    if (background != Color.Transparent) m = m.background(background)
    if (stroke > 0) m = m.border(stroke.dp, palette(props["border_color"], c.outlineVariant), shape)
    if (flag("clickable", button || bound("on_click") || bound("on_long_click"))) {
        m = m.combinedClickable(
            enabled = active, role = if (button || kind == "icon") Role.Button else null,
            onLongClick = if (bound("on_long_click")) ({ event("on_long_click", this) }) else null,
            onClick = { event("on_click", this) }
        )
    }
    if (kind !in setOf("scroll", "hscroll", "page")) {
        val pad = when { card -> 12; kind == "bubble" -> 10; kind == "cell" -> 12; else -> 0 }
        m = m.padding(insets("padding", pad))
    }
    when (kind) {
        "canvas" -> Drawing(m)
        "gl_canvas" -> {
            val session = props["_glSession"] as? MiniGlSession
            if (session != null) {
                SideEffect { session.fps = num("fps", 60f).toInt() }
                MiniGlCanvas(session, if (props["height"] == null && num("weight") <= 0f) m.height(240.dp) else m)
            } else Text("OpenGL 画布尚未初始化", m, color = c.onSurfaceVariant)
        }
        "video" -> MiniVideo(this, m)
        "web" -> MiniWeb(this, m)
        "lyrics" -> MiniLyrics(this, m)
        "page" -> Page(m)
        "column", "vbox", "list", "row", "hbox", "scroll", "hscroll", "card", "section", "bubble" -> Linear(m)
        "grid" -> Grid(m)
        "navigator" -> MiniTransition(children.lastOrNull(), children.size, m, flag("animate", true))
        "frame", "stack" -> Box(m) {
            children.forEach { child ->
                val align = child.layoutAlign
                var childMod = Modifier.align(align.anchor())
                if (align.isBlank() && child.autoWidth) childMod = childMod.fillMaxWidth()
                MiniWidget(child, childMod)
            }
        }
        "input" -> Input(m)
        "checkbox", "switch" -> Toggle(m)
        "tabs", "select", "segmented", "radio" -> Choice(m)
        "slider", "progress" -> Progress(m)
        "loading_view" -> CircularProgressIndicator(m.size(if (str("size") == "large") 48.dp else 24.dp))
        "listview" -> Listing(m)
        "image", "icon", "avatar" -> Picture(m)
        "cell" -> Cell(m)
        "divider" -> if (flag("vertical")) VerticalDivider(m, thickness = 0.6.dp) else HorizontalDivider(m, thickness = 0.6.dp)
        "spacer" -> Spacer(m)
        "text", "label", "button", "tag", "badge" -> {
            val color = when {
                button && style == "primary" -> c.onPrimary
                button && style == "danger" || kind == "badge" -> c.onError
                button && style in setOf("flat", "text", "link") -> c.primary
                kind == "tag" && flag("gold") -> Color(0xff553100)
                button || kind == "tag" -> c.onSecondaryContainer
                else -> c.onSurface
            }
            val text = if (kind == "badge") badgeLabel(num("count").toInt()) else str("text")
            if (button || kind == "tag" || kind == "badge") {
                Box(m.padding(horizontal = if (button) 14.dp else 7.dp, vertical = if (button) 6.dp else 2.dp), contentAlignment = Alignment.Center) {
                    Label(text, Modifier, color)
                }
            } else Label(text, m, color)
        }
        else -> if (children.isNotEmpty()) Linear(m) else Text("暂不支持控件 $kind", m, color = c.onSurfaceVariant)
    }
}

@Composable
private fun MiniNode.Page(modifier: Modifier) {
    val tabs = props["tabs"] as? List<*>
    val body = props["body"] as? MiniNode ?: if (flag("body")) children.firstOrNull() else null
    Column(modifier.fillMaxSize()) {
        val area = Modifier.fillMaxWidth().weight(1f)
        when {
            !tabs.isNullOrEmpty() -> TabPages(area, tabs, true)
            body != null -> MiniWidget(body, area)
            else -> Linear(area)
        }
        if (tabs.isNullOrEmpty()) (props["bottom"] as? MiniNode)?.let { MiniWidget(it, Modifier.fillMaxWidth()) }
    }
}

// Bound scrollable descendants when the parent itself was measured with an infinite axis.
private fun Modifier.viewport(horizontal: Boolean) = if (horizontal) widthIn(max = 4096.dp) else heightIn(max = 4096.dp)

@Composable
private fun MiniNode.Linear(modifier: Modifier) {
    val page = kind == "page"
    val row = str("orientation", if (kind in setOf("row", "hbox", "hscroll")) "row" else "column") in listOf("horizontal", "row")
    val scroll = kind == "scroll" || kind == "hscroll" || (page && flag("scroll", true))
    val spacing = num("spacing", if (page) 8f else 0f).coerceIn(0f, 4096f).dp
    val gravity = str("gravity")
    var m = modifier
    if (scroll) {
        val node = this
        val state = rememberScrollState(scrollOffset)
        DisposableEffect(state) { onDispose { scrollOffset = state.value } }
        val density = LocalDensity.current.density
        LaunchedEffect(state, row, density) {
            snapshotFlow { pendingWidgetCommands("scroll_to", "scroll_to_top", "scroll_to_bottom") }.collect { commands ->
                for (command in commands) {
                    val position = when (command.name) {
                        "scroll_to_top" -> 0
                        "scroll_to_bottom" -> state.maxValue
                        else -> (widgetNumber(command.args.getOrNull(if (row) 0 else 1)) * density).toInt().coerceIn(0, state.maxValue)
                    }
                    val smooth = if (command.name == "scroll_to_bottom") command.args.firstOrNull() == true else command.args.getOrNull(2) == true
                    if (smooth && !row) state.animateScrollTo(position) else state.scrollTo(position)
                    finishWidgetCommands(listOf(command))
                }
            }
        }
        LaunchedEffect(state, row, density) {
            var nearEnd = false
            snapshotFlow { Triple(state.value, state.maxValue, state.viewportSize) }.collect { (value, max, viewport) ->
                if (viewport <= 0) return@collect
                node.scrollX = if (row) value / density else 0f
                node.scrollY = if (row) 0f else value / density
                if (bound("on_scroll")) event("on_scroll", if (row) value / density else 0f, if (row) 0f else value / density)
                val next = max - value <= viewport / 4
                if (next && !nearEnd) event("on_reach_bottom", this@Linear)
                nearEnd = next
            }
        }
        m = if (row) m.viewport(true).horizontalScroll(state) else m.viewport(false).verticalScroll(state)
    }
    if (scroll || page) m = m.padding(insets("padding", if (page) 12 else 0))
    if (row) {
        Row(m, horizontalArrangement = Arrangement.spacedBy(spacing, gravity.horizontal()), verticalAlignment = gravity.vertical(true)) {
            for (child in children) {
                val weight = child.weightFor("width")
                var cm = if (weight > 0) Modifier.weight(weight) else Modifier
                if (child.layoutAlign.isNotEmpty()) cm = cm.align(child.layoutAlign.vertical(true))
                MiniWidget(child, cm)
            }
        }
    } else {
        Column(m, verticalArrangement = Arrangement.spacedBy(spacing, gravity.vertical()), horizontalAlignment = gravity.horizontal()) {
            if (kind == "section") Row(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                Text(str("title"), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                Text(str("right"), style = MaterialTheme.typography.labelMedium)
            }
            if (kind == "bubble" && children.isEmpty()) Text(str("text"))
            for (child in children) {
                val weight = child.weightFor("height")
                var cm = if (weight > 0) Modifier.weight(weight) else Modifier
                if (child.autoWidth) cm = cm.fillMaxWidth()
                if (child.layoutAlign.isNotEmpty()) cm = cm.align(child.layoutAlign.horizontal())
                MiniWidget(child, cm)
            }
        }
    }
}

@Composable
private fun MiniNode.Grid(modifier: Modifier) {
    val columns = num("columns", 3f).toInt().coerceIn(1, 64)
    val gap = num("spacing").coerceIn(0f, 512f)
    Column(modifier, verticalArrangement = Arrangement.spacedBy(num("row_spacing", gap).coerceIn(0f, 512f).dp)) {
        for (group in children.filter { it.shown }.chunked(columns)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap.dp)) {
                for (child in group) MiniWidget(child, Modifier.weight(1f))
                repeat(columns - group.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun MiniNode.Label(value: String, modifier: Modifier, defaultColor: Color) {
    val gravity = str("align", str("gravity"))
    val align = when {
        flag("center") || gravity.horizontal() == Alignment.CenterHorizontally -> TextAlign.Center
        gravity.horizontal() == Alignment.End -> TextAlign.End
        else -> TextAlign.Start
    }
    val lines = num("lines").toInt().coerceIn(0, 10000)
    val limit = when {
        flag("single_line") || str("ellipsize") == "marquee" -> 1
        lines > 0 -> lines
        else -> num("max_lines", Int.MAX_VALUE.toFloat()).toInt().coerceAtLeast(1)
    }
    val content: @Composable () -> Unit = {
        Text(
            text = if (props["html"] != null) AnnotatedString.fromHtml(str("html")) else AnnotatedString(value),
            modifier = modifier, textAlign = align,
            color = palette(props["color"] ?: props["text_color"], defaultColor),
            fontSize = num("size", num("text_size", if (kind in setOf("badge", "tag")) 12f else 15f)).coerceIn(1f, 512f).sp,
            fontWeight = if (flag("bold")) FontWeight.Bold else null,
            fontStyle = if (flag("italic")) FontStyle.Italic else null,
            fontFamily = miniHostFontFamily(props["font"] as? String),
            textDecoration = when {
                flag("underline") -> TextDecoration.Underline
                flag("strike") -> TextDecoration.LineThrough
                else -> null
            },
            minLines = num("min_lines", lines.toFloat()).toInt().coerceIn(1, minOf(limit, 10000)), maxLines = limit,
            overflow = if (str("ellipsize") == "none") TextOverflow.Clip else TextOverflow.Ellipsis
        )
    }
    if (flag("selectable")) SelectionContainer(content = content) else content()
}

@Composable
private fun MiniNode.Input(modifier: Modifier) {
    val type = str("input_type")
    val single = flag("single_line", true) && type != "multiline"
    val limit = num("max_length").toInt()
    val text = str("text")
    var editor by remember { mutableStateOf(TextFieldValue(text, TextRange(text.length))) }
    LaunchedEffect(text) {
        if (editor.text != text) editor = TextFieldValue(text, TextRange(editor.selection.start.coerceIn(0, text.length), editor.selection.end.coerceIn(0, text.length)))
    }
    var focused by remember { mutableStateOf(false) }
    var keyboardOnFocus by remember { mutableStateOf(true) }
    val action = when (str("ime")) {
        "search" -> ImeAction.Search
        "go" -> ImeAction.Go
        "send" -> ImeAction.Send
        "next" -> ImeAction.Next
        else -> if (single) ImeAction.Done else ImeAction.Default
    }
    val keyboard = when (type) {
        "number" -> KeyboardType.Number
        "decimal" -> KeyboardType.Decimal
        "phone" -> KeyboardType.Phone
        "email" -> KeyboardType.Email
        "url", "uri" -> KeyboardType.Uri
        "password" -> KeyboardType.Password
        else -> KeyboardType.Text
    }
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    LaunchedEffect(props["_focus"]) { if (num("_focus") > 0 && active) focus.requestFocus() }
    LaunchedEffect(this, focus, focusManager, keyboardController) {
        snapshotFlow { pendingWidgetCommands("focus", "blur", "insert", "select_all") }.collect { commands ->
            for (command in commands) {
                when (command.name) {
                    "focus" -> if (active) {
                        keyboardOnFocus = command.args.firstOrNull() != false
                        // Apply the IME policy before asking the text field to gain focus.
                        withFrameNanos { }
                        withFrameNanos { }
                        focus.requestFocus()
                        if (keyboardOnFocus) keyboardController?.show() else keyboardController?.hide()
                    }
                    "blur" -> { focusManager.clearFocus(); keyboardController?.hide() }
                    "select_all" -> editor = editor.copy(selection = TextRange(0, editor.text.length))
                    "insert" -> {
                        val latest = str("text")
                        if (editor.text != latest) editor = TextFieldValue(latest, TextRange(editor.selection.start.coerceIn(0, latest.length), editor.selection.end.coerceIn(0, latest.length)))
                        val addition = command.args.firstOrNull()?.toString().orEmpty()
                        val start = editor.selection.min
                        val end = editor.selection.max
                        val currentLimit = num("max_length").toInt()
                        val room = if (currentLimit > 0) (currentLimit - editor.text.length + end - start).coerceAtLeast(0) else Int.MAX_VALUE
                        val inserted = addition.take(room)
                        val next = editor.text.replaceRange(start, end, inserted)
                        editor = TextFieldValue(next, TextRange(start + inserted.length))
                        // Programmatic edits do not fire user on_change, matching the original API.
                        change("text", next)
                    }
                }
                finishWidgetCommands(listOf(command))
            }
        }
    }
    OutlinedTextField(
        value = editor,
        onValueChange = { next ->
            val value = if (limit > 0) next.text.take(limit) else next.text
            editor = next.copy(text = value, selection = TextRange(next.selection.start.coerceIn(0, value.length), next.selection.end.coerceIn(0, value.length)))
            if (value != str("text")) {
                change("text", value)
                event("on_change", value)
            }
        },
        modifier = modifier.focusRequester(focus).onFocusChanged { state ->
            if (focused != state.isFocused) {
                focused = state.isFocused
                props["focused"] = focused
                event(if (focused) "on_focus" else "on_focus_lost", str("text"))
            }
        },
        placeholder = { Text(str("hint"), color = palette(props["hint_color"], MaterialTheme.colorScheme.onSurfaceVariant)) },
        textStyle = MaterialTheme.typography.bodyLarge.copy(
            color = palette(props["color"] ?: props["text_color"], MaterialTheme.colorScheme.onSurface),
            fontFamily = miniHostFontFamily(props["font"] as? String),
            fontSize = num("size", num("text_size", 15f)).coerceIn(1f, 512f).sp
        ),
        enabled = active, singleLine = single, minLines = if (single || props["height"] != null) 1 else 3,
        visualTransformation = if (type == "password") PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = keyboard, imeAction = action, showKeyboardOnFocus = keyboardOnFocus),
        keyboardActions = if (bound("on_submit")) KeyboardActions(
            onDone = { event("on_submit", text) }, onGo = { event("on_submit", text) },
            onNext = { event("on_submit", text) }, onSend = { event("on_submit", text) },
            onSearch = { event("on_submit", text) }
        ) else KeyboardActions.Default
    )
}

@Composable
private fun MiniNode.Toggle(modifier: Modifier) {
    val checked = flag("checked")
    val switch = kind == "switch"
    Row(modifier.clickable(enabled = active, role = if (switch) Role.Switch else Role.Checkbox) {
        change("checked", !checked)
        event("on_change", !checked)
    }.heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (switch) Switch(checked, onCheckedChange = null, enabled = active)
        else Checkbox(checked, onCheckedChange = null, enabled = active)
        if (str("text").isNotEmpty()) Text(str("text"))
    }
}

@Composable
private fun MiniNode.Progress(modifier: Modifier) {
    if (kind == "progress") {
        val m = modifier.height(6.dp)
        if (flag("indeterminate")) LinearProgressIndicator(m)
        else LinearProgressIndicator(progress = { (num("value") / num("max", 100f).coerceAtLeast(0.00001f)).coerceIn(0f, 1f) }, modifier = m)
        return
    }
    val min = num("min").coerceIn(-1e10f, 1e10f)
    val max = num("max", 100f).coerceIn(min, 1e10f)
    val step = num("step", 1f).coerceAtLeast(0.000001f)
    Slider(
        value = num("value", min).coerceIn(min, max), valueRange = min..max,
        modifier = modifier, enabled = active && min < max,
        onValueChange = { raw ->
            val next = (min + round((raw - min) / step) * step).coerceIn(min, max)
            if (next != num("value", min)) {
                change("value", next)
                event("on_change", next, true)
            }
        },
        onValueChangeFinished = { event("on_release", num("value", min)) }
    )
}

private fun Any?.caption(): String = when (this) {
    is Map<*, *> -> (this["title"] ?: this["text"])?.toString().orEmpty()
    is MiniNode -> str("title", str("text"))
    else -> this?.toString().orEmpty()
}

@Composable
private fun MiniNode.Choice(modifier: Modifier) {
    val items = props["items"] as? List<*> ?: emptyList<Any?>()
    val selected = num("selected", if (kind in setOf("segmented", "tabs")) 1f else 0f).toInt()
    val selectedText = items.getOrNull(selected - 1)?.caption().orEmpty()
    SideEffect {
        if (props["selected"] == null) props["selected"] = selected
        if (kind == "select" && props["text"] != selectedText) props["text"] = selectedText
    }
    fun choose(index: Int) {
        if (!active || index !in items.indices) return
        val number = index + 1
        change("selected", number)
        if (kind == "select") {
            val text = items[index].caption()
            change("text", text)
            event("on_change", number, text)
        } else if (number != selected) event("on_change", number)
    }
    when (kind) {
        "tabs" -> TabPages(modifier, items, false)
        "segmented" -> ConnectedChoices(modifier, items, selected - 1, ::choose)
        "select" -> {
            var open by remember { mutableStateOf(false) }
            Box(modifier) {
                OutlinedButton(onClick = { open = true }, enabled = active && items.isNotEmpty(),
                    modifier = Modifier.fillMaxWidth()) {
                    Text(items.getOrNull(selected - 1)?.caption() ?: str("hint", "请选择"),
                        Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Start,
                        color = palette(props["color"] ?: props["text_color"], LocalContentColor.current))
                    Icon(Icons.Default.ArrowDropDown, null)
                }
                DropdownMenu(expanded = open && active, onDismissRequest = { open = false }) {
                    items.forEachIndexed { i, item -> DropdownMenuItem(text = { Text(item.caption()) },
                        enabled = active, onClick = { open = false; choose(i) }) }
                }
            }
        }
        else -> {
            val options: @Composable RowScope.() -> Unit = {
                items.forEachIndexed { i, item ->
                    val picked = selected == i + 1
                    Row(Modifier.weight(1f).clickable(enabled = active, role = Role.RadioButton) { choose(i) }.padding(8.dp),
                        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = picked, onClick = null, enabled = active)
                        Text(item.caption(), Modifier.padding(start = 6.dp), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            if (flag("horizontal")) {
                BoxWithConstraints(modifier.viewport(true)) {
                    Row(Modifier.horizontalScroll(rememberScrollState()).width(maxOf(maxWidth, (items.size * 120).dp))
                        .selectableGroup(), content = options)
                }
            } else Column(modifier.selectableGroup()) {
                items.forEachIndexed { i, item ->
                    Row(Modifier.fillMaxWidth().clickable(enabled = active, role = Role.RadioButton) { choose(i) }.padding(8.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = selected == i + 1, onClick = null, enabled = active)
                        Text(item.caption(), Modifier.padding(start = 6.dp))
                    }
                }
            }
        }
    }
}

/** Tabs and segmented choices share the original equal-width, connected header. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MiniNode.ConnectedChoices(modifier: Modifier, items: List<*>, selected: Int, choose: (Int) -> Unit) {
    if (items.isEmpty()) return
    BoxWithConstraints(modifier.viewport(true)) {
        // Keep short groups symmetric; scroll the whole connected strip on narrow screens.
        val stripWidth = maxOf(maxWidth, (items.size * 80).dp)
        SingleChoiceSegmentedButtonRow(Modifier.horizontalScroll(rememberScrollState()).width(stripWidth)) {
            items.forEachIndexed { i, item ->
                SegmentedButton(selected = selected == i, onClick = { choose(i) },
                    shape = SegmentedButtonDefaults.itemShape(i, items.size), enabled = active,
                    modifier = Modifier.weight(1f), icon = { }) {
                    Text(item.caption(), maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
                        color = palette(props["color"] ?: props["text_color"], LocalContentColor.current))
                }
            }
        }
    }
}

@Composable
internal fun MiniTransition(node: MiniNode?, depth: Int, modifier: Modifier, animate: Boolean = true) {
    if (!animate) {
        Box(modifier) { node?.let { MiniWidget(it, Modifier.fillMaxSize()) } }
        return
    }
    AnimatedContent(node to depth, modifier.clipToBounds(), contentKey = { it.first }, label = "miniPage",
        transitionSpec = {
            val direction = targetState.second.compareTo(initialState.second)
            val enter = fadeIn(tween(225)) + slideInHorizontally(tween(270)) { direction * it / 12 }
            val exit = fadeOut(tween(150)) + slideOutHorizontally(tween(205)) { -direction * it / 16 }
            (enter togetherWith exit).using(null)
        }) { (view, _) ->
        if (view != null) MiniWidget(view, Modifier.fillMaxSize())
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MiniNode.TabPages(modifier: Modifier, items: List<*>, page: Boolean) {
    if (items.isEmpty()) return
    val index = (num("selected", 1f).toInt() - 1).coerceIn(items.indices)
    fun select(i: Int) {
        if (!active || i !in items.indices) return
        change("selected", i + 1)
        if (page) event("on_tab", i + 1, i == index) else if (index != i) event("on_change", i + 1)
    }
    Column(modifier) {
        if (!page) ConnectedChoices(Modifier.fillMaxWidth().padding(bottom = 8.dp), items, index, ::select)
        val view = (items[index] as? Map<*, *>)?.get("view") as? MiniNode ?: items[index] as? MiniNode ?: children.getOrNull(index)
        MiniTransition(view, index, Modifier.fillMaxWidth().weight(1f), flag("animate", true))
        if (page) {
            (props["bottom"] as? MiniNode)?.let { MiniWidget(it, Modifier.fillMaxWidth()) }
            val scroll = rememberScrollState()
            NavigationBar(windowInsets = WindowInsets(0, 0, 0, 0), containerColor = MaterialTheme.colorScheme.surfaceContainer,
                modifier = if (items.size <= 5) Modifier else Modifier.horizontalScroll(scroll).width((items.size * 80).dp)) {
                items.forEachIndexed { i, item ->
                    val spec = item as? Map<*, *>
                    val title = item.caption()
                    val count = spec?.get("badge").number().toInt()
                    val icon = spec?.get("icon")?.toString().orEmpty().ifBlank { title }
                    NavigationBarItem(selected = i == index, enabled = active, onClick = { select(i) }, icon = {
                        BadgedBox(badge = {
                            if (count > 0) Badge { Text(badgeLabel(count)) }
                        }) { Icon(miniIcon(icon), if (title.isBlank()) "标签 ${i + 1}" else null) }
                    }, label = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        fontWeight = if (index == i) FontWeight.Bold else FontWeight.Normal) })
                }
            }
        }
    }
}

@Composable
private fun MiniNode.Listing(modifier: Modifier) {
    val node = this
    val rows = props["items"] as? List<*>
    val count = maxOf(children.size, rows?.size ?: num("count").toInt().coerceIn(0, 1000000))
    val list = rememberLazyListState(listIndex, scrollOffset)
    LaunchedEffect(list) {
        snapshotFlow { pendingWidgetCommands("scroll_to", "scroll_to_top", "scroll_to_bottom") }.collect { commands ->
            for (command in commands) {
                val total = maxOf(children.size, (props["items"] as? List<*>)?.size ?: num("count").toInt())
                if (total > 0) {
                    val index = when (command.name) {
                        "scroll_to_top" -> 0
                        "scroll_to_bottom" -> total - 1
                        else -> (widgetNumber(command.args.firstOrNull(), 1f).toInt() - 1).coerceIn(0, total - 1)
                    }
                    val smooth = if (command.name == "scroll_to_bottom") command.args.firstOrNull() == true else command.args.getOrNull(1) == true
                    if (smooth) list.animateScrollToItem(index) else list.scrollToItem(index)
                }
                finishWidgetCommands(listOf(command))
            }
        }
    }
    DisposableEffect(list) { onDispose {
        listIndex = list.firstVisibleItemIndex
        scrollOffset = list.firstVisibleItemScrollOffset
    } }
    val divider = props["divider"]
    LaunchedEffect(list) {
        var atTop = false
        var atBottom = false
        var moving = false
        snapshotFlow { list.layoutInfo to list.isScrollInProgress }.collect { (layout, scrolling) ->
            if (layout.viewportSize.height <= 0) return@collect
            val first = layout.visibleItemsInfo.firstOrNull()?.index ?: 0
            val top = !list.canScrollBackward
            val bottom = !list.canScrollForward
            node.firstVisible = layout.visibleItemsInfo.firstOrNull()?.index?.plus(1) ?: 0
            node.lastVisible = layout.visibleItemsInfo.lastOrNull()?.index?.plus(1) ?: 0
            node.atBottom = bottom
            if (bound("on_scroll")) event("on_scroll", first + 1, layout.visibleItemsInfo.size, layout.totalItemsCount)
            if (top && !atTop) event("on_reach_top", this@Listing)
            if (bottom && !atBottom) event("on_reach_bottom", this@Listing)
            if (!scrolling && moving) event("on_scroll_idle", this@Listing)
            atTop = top
            atBottom = bottom
            moving = scrolling
        }
    }
    val command = props["_invalidate"]
    LaunchedEffect(command) {
        if (command == lastScrollCommand) return@LaunchedEffect
        lastScrollCommand = command
        val pos = num("_position").toInt()
        if (count > 0 && pos != 0) {
            val index = (if (pos < 0) list.firstVisibleItemIndex - pos else pos - 1).coerceIn(0, count - 1)
            if (pos < 0) list.scrollToItem(index, list.firstVisibleItemScrollOffset)
            else if (flag("_smooth")) list.animateScrollToItem(index) else list.scrollToItem(index)
        }
    }
    LaunchedEffect(count) {
        val mode = str("auto_scroll")
        if (count > 0 && (mode == "always" || (mode in listOf("normal", "true") && !list.canScrollForward))) list.scrollToItem(count - 1)
    }
    LazyColumn(modifier.viewport(false), state = list, verticalArrangement = if (flag("stack_from_bottom")) Arrangement.Bottom else Arrangement.Top) {
        items(count) { index ->
            val row = children.getOrNull(index)
            val item = rows?.getOrNull(index) ?: index + 1
            val m = Modifier.fillMaxWidth().combinedClickable(
                enabled = active,
                onClick = { event("on_item_click", item, index + 1) },
                onLongClick = if (bound("on_item_long_click")) ({ event("on_item_long_click", item, index + 1) }) else null
            )
            Box(m) {
                if (row != null) MiniWidget(row, Modifier.fillMaxWidth())
                else Text(item.caption(), Modifier.padding(12.dp))
            }
            if (divider != null && divider != false && index + 1 < count) HorizontalDivider(color = palette(divider, MaterialTheme.colorScheme.outlineVariant))
        }
    }
}

private fun badgeLabel(value: Int) = if (value > 99) "99+" else value.toString()

@Composable
private fun MiniNode.Cell(modifier: Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (props["imageFile"] != null || props["imageData"] != null || props["image"] != null ||
            props["icon"] != null) Picture(Modifier.size(32.dp))
        Column(Modifier.weight(1f)) {
            Text(str("title"), style = MaterialTheme.typography.bodyLarge)
            val subtitle = str("subtitle", str("sub"))
            if (subtitle.isNotBlank()) Text(subtitle, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        }
        if (str("value").isNotBlank()) Text(str("value"), color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (num("badge") > 0) Badge { Text(badgeLabel(num("badge").toInt())) }
        if (flag("chevron", bound("on_click"))) Icon(Icons.Default.ChevronRight, null)
    }
}

@Composable
private fun MiniNode.Picture(modifier: Modifier) {
    val context = LocalContext.current
    val source = str("src", str("image", str("url")))
    val tint = props["tint"] ?: props["color"]
    if (kind == "icon" || source.startsWith("icon:") || source.startsWith("slot:") ||
        (kind == "cell" && source.isEmpty() && props["imageFile"] == null && props["imageData"] == null)) {
        val name = str("name", str("icon", source))
        val icon = miniMaterialIcon(name)
        val description = str("description").ifBlank {
            if (bound("on_click") || bound("on_long_click")) icon?.description ?: name else ""
        }.ifBlank { null }
        Icon(icon?.image ?: miniIcon(name), description, modifier, tint = palette(tint, MaterialTheme.colorScheme.onSurface))
    } else {
        // The host resolves package resources. Never let a script give Coil a host file path.
        val file = props["imageFile"] as? java.io.File
        val bytes = props["imageData"] as? ByteArray
        val url = source.takeIf { it.startsWith("https://") || it.startsWith("http://") }
        val model = file ?: bytes ?: url
        val request = remember(model, source) {
            when {
                file != null -> ImageRequest.Builder(context)
                    .data(file)
                    .memoryCacheKey("miniapp-file:${file.absolutePath}:${file.lastModified()}:${file.length()}")
                    .diskCachePolicy(CachePolicy.DISABLED)
                    .crossfade(false)
                    .build()
                bytes != null -> ImageRequest.Builder(context)
                    .data(bytes)
                    .memoryCacheKey("miniapp-bytes:$source:${bytes.size}")
                    .diskCachePolicy(CachePolicy.DISABLED)
                    .crossfade(false)
                    .build()
                url != null -> ImageRequest.Builder(context)
                    .data(url)
                    // Keep repeated rows/screens on the decoded bitmap when Coil's
                    // interceptor re-resolves the same media URL on a page rebuild.
                    .memoryCacheKey("miniapp-url:$url")
                    .crossfade(false)
                    .build()
                else -> null
            }
        }
        AsyncImage(
            model = request, contentDescription = str("description").ifEmpty { null }, modifier = modifier,
            colorFilter = if (tint == null || tint == "none") null else ColorFilter.tint(palette(tint, Color.Unspecified)),
            contentScale = when (str("fit", str("scale"))) {
                "fit", "contain" -> ContentScale.Fit
                "stretch", "fill" -> ContentScale.FillBounds
                "center" -> ContentScale.None
                else -> ContentScale.Crop
            }
        )
    }
}
