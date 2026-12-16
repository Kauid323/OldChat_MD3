package com.yhchat.oldchat.miniapp

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlin.math.abs

internal data class MiniLyricWord(val start: Long, val end: Long, val from: Int, val to: Int)
internal data class MiniLyricLine(
    val time: Long,
    val text: String,
    val end: Long = -1,
    val words: List<MiniLyricWord> = emptyList(),
    val translation: String? = null,
    val roman: String? = null
)

private val lrcTag = Regex("\\[(\\d{1,5}):(\\d{2})(?:[.:](\\d{1,3}))?]")
private val lrcOffset = Regex("\\[offset:\\s*([+-]?\\d{1,9})]", RegexOption.IGNORE_CASE)
private val yrcRow = Regex("^\\[(\\d{1,10}),(\\d{1,10})](.*)$")
private val yrcWord = Regex("\\((\\d{1,10}),(\\d{1,10}),\\d{1,10}\\)")

private fun parseLrc(source: String?): List<MiniLyricLine> {
    if (source.isNullOrEmpty()) return emptyList()
    val bounded = source.take(2_000_000)
    val offset = lrcOffset.find(bounded)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
    val lines = ArrayList<MiniLyricLine>()
    for (raw in bounded.lineSequence().take(20000)) {
        val row = raw.trim()
        val times = ArrayList<Long>()
        var end = 0
        for (tag in lrcTag.findAll(row)) {
            if (tag.range.first != end || times.size >= 100) break
            val fraction = tag.groupValues[3].padEnd(3, '0').take(3).toLongOrNull() ?: 0L
            val time = tag.groupValues[1].toLong() * 60000L + tag.groupValues[2].toLong() * 1000L + fraction - offset
            times.add(time.coerceAtLeast(0L))
            end = tag.range.last + 1
        }
        val text = row.substring(end).trim()
        if (text.isNotEmpty()) times.forEach { lines.add(MiniLyricLine(it, text)) }
        if (lines.size >= 20000) break
    }
    return lines.sortedBy { it.time }
}

private fun parseYrc(source: String?): List<MiniLyricLine> {
    if (source.isNullOrEmpty()) return emptyList()
    val result = ArrayList<MiniLyricLine>()
    for (raw in source.take(2_000_000).lineSequence().take(20000)) {
        val row = yrcRow.matchEntire(raw.trim()) ?: continue
        val time = row.groupValues[1].toLong()
        val duration = row.groupValues[2].toLong()
        val body = row.groupValues[3]
        val tags = yrcWord.findAll(body).take(20000).toList()
        val text = StringBuilder()
        val words = ArrayList<MiniLyricWord>()
        tags.forEachIndexed { i, tag ->
            val value = body.substring(tag.range.last + 1, tags.getOrNull(i + 1)?.range?.first ?: body.length)
            val from = text.length
            text.append(value)
            val start = tag.groupValues[1].toLong()
            if (value.isNotBlank()) words.add(MiniLyricWord(start, start + tag.groupValues[2].toLong(), from, text.length))
        }
        if (text.isNotBlank()) result.add(MiniLyricLine(time, text.toString(),
            maxOf(time + duration, words.lastOrNull()?.end ?: time), words))
    }
    return result.sortedBy { it.time }
}

/** Mirrors the original parser: real YRC timings win, translations match within 160ms. */
internal fun parseMiniLyrics(source: Any?): List<MiniLyricLine> {
    val map = source as? Map<*, *>
    val lrc = parseLrc(if (source is String) source else map?.get("lrc") as? String)
    val yrc = parseYrc(map?.get("yrc") as? String)
    val translated = parseLrc((map?.get("translation") ?: map?.get("tlyric")) as? String)
    val roman = parseLrc(map?.get("roman") as? String)
    fun nearest(lines: List<MiniLyricLine>, time: Long, tolerance: Long): MiniLyricLine? {
        val index = activeMiniLyric(lines, time)
        return listOfNotNull(lines.getOrNull(index.coerceAtLeast(0)), lines.getOrNull(index + 1))
            .minByOrNull { abs(it.time - time) }?.takeIf { abs(it.time - time) <= tolerance }
    }
    return (yrc.ifEmpty { lrc }).map { line ->
        val fallback = nearest(lrc, line.time, 600)?.takeIf { it.text.trim() == line.text.trim() }
        fun attached(lines: List<MiniLyricLine>): String? =
            (nearest(lines, line.time, 160) ?: fallback?.let { nearest(lines, it.time, 160) })
                ?.text?.takeUnless { it.isBlank() || it.trim() == "//" }
        line.copy(translation = attached(translated), roman = attached(roman))
    }
}

private fun activeMiniLyric(lines: List<MiniLyricLine>, time: Long): Int {
    var low = 0
    var high = lines.lastIndex
    while (low <= high) {
        val middle = (low + high).ushr(1)
        if (lines[middle].time <= time) low = middle + 1 else high = middle - 1
    }
    return high
}

@Composable
internal fun MiniLyrics(node: MiniNode, modifier: Modifier) {
    // Named fields are also accepted for callers building a lyrics node without set_lyrics().
    val source = node.props["lyrics"] ?: mapOf("lrc" to node.props["lrc"], "yrc" to node.props["yrc"],
        "translation" to (node.props["translation"] ?: node.props["tlyric"]), "roman" to node.props["roman"])
    val lines = remember(source) { parseMiniLyrics(source) }
    val follow = (node.props["follow"] ?: node.props["follow_music"]) != false
    val musicTime = node.props["_musicTime"]
    val manualTime = node.props["time"]
    var time by remember(node) { mutableLongStateOf(0L) }
    var seekGeneration by remember(node) { mutableLongStateOf(0L) }
    LaunchedEffect(follow, musicTime, manualTime) {
        time = widgetNumber(if (follow) musicTime ?: manualTime else manualTime).coerceAtLeast(0f).toLong()
    }
    LaunchedEffect(node) {
        snapshotFlow { node.pendingWidgetCommands("seek_to") }.collect { commands ->
            commands.forEach {
                time = widgetNumber(it.args.firstOrNull()).coerceAtLeast(0f).toLong()
                seekGeneration = it.id
            }
            node.finishWidgetCommands(commands)
        }
    }
    val current = activeMiniLyric(lines, time)
    val list = rememberLazyListState(node.listIndex, node.scrollOffset)
    val dragging by list.interactionSource.collectIsDraggedAsState()
    var preview by remember { mutableStateOf(false) }
    LaunchedEffect(seekGeneration) { if (seekGeneration != 0L) preview = false }
    var viewport by remember { mutableIntStateOf(0) }
    val density = LocalDensity.current.density
    val anchor = widgetNumber(node.props["anchor"], 0.36f).coerceIn(0.1f, 0.9f)
    var lastScrollSeek by remember { mutableLongStateOf(0L) }
    LaunchedEffect(dragging) {
        if (dragging) preview = true
        else { delay(2800); preview = false }
    }
    LaunchedEffect(current, preview, lines, viewport, anchor, seekGeneration) {
        if (current >= 0 && !preview && viewport > 0) {
            if (seekGeneration != lastScrollSeek) {
                list.scrollToItem(current)
                lastScrollSeek = seekGeneration
            } else list.animateScrollToItem(current)
        }
    }
    DisposableEffect(list) { onDispose {
        node.listIndex = list.firstVisibleItemIndex
        node.scrollOffset = list.firstVisibleItemScrollOffset
    } }
    val baseColor = miniWidgetPalette(node.props["color"] ?: node.props["text_color"], MaterialTheme.colorScheme.onSurface)
    val size = widgetNumber(node.props["text_size"], 22f).coerceIn(1f, 160f)
    val centered = node.props["align"] == "center"
    val side = widgetNumber(node.props["side_padding"], 20f).coerceIn(0f, 512f)
    val m = modifier.fillMaxSize().heightIn(max = 4096.dp).onSizeChanged { viewport = it.height }
    if (lines.isEmpty()) {
        Box(m, contentAlignment = Alignment.Center) {
            Text(node.props["message"]?.toString() ?: "暂无歌词", color = baseColor.copy(alpha = 0.6f))
        }
        return
    }
    LazyColumn(m, state = list, contentPadding = PaddingValues(
        start = side.dp, end = side.dp, top = (viewport / density * anchor).dp,
        bottom = (viewport / density * (1f - anchor)).dp
    )) {
        itemsIndexed(lines) { index, line ->
            val active = index == current
            val color = baseColor.copy(alpha = if (active) baseColor.alpha else baseColor.alpha * 0.45f)
            Column(Modifier.fillMaxWidth().clickable(enabled = node.props["enabled"] != false) {
                time = line.time
                preview = false
                if (follow) {
                    @Suppress("UNCHECKED_CAST")
                    val seek = node.props["_musicSeek"] as? ((Long) -> Unit)
                    seek?.invoke(line.time)
                }
                node.event("on_seek", line.time)
            }.padding(vertical = 12.dp)) {
                val text = buildAnnotatedString {
                    append(line.text)
                    if (active && line.words.isNotEmpty()) {
                        addStyle(SpanStyle(color = baseColor.copy(alpha = baseColor.alpha * 0.45f)), 0, length)
                        for (word in line.words) {
                            val ratio = if (word.end <= word.start) if (time >= word.start) 1f else 0f
                                else ((time - word.start).toFloat() / (word.end - word.start)).coerceIn(0f, 1f)
                            val end = word.from + ((word.to - word.from) * ratio).toInt()
                            if (end > word.from) addStyle(SpanStyle(color = baseColor), word.from, end)
                        }
                    }
                }
                Text(text, Modifier.fillMaxWidth(), color = color, fontSize = size.sp,
                    fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                    textAlign = if (centered) TextAlign.Center else TextAlign.Start)
                listOfNotNull(line.translation, line.roman).forEach { secondary ->
                    Text(secondary, Modifier.fillMaxWidth().padding(top = 4.dp), color = color,
                        fontSize = (size * 0.59f).sp, textAlign = if (centered) TextAlign.Center else TextAlign.Start)
                }
            }
        }
    }
}
