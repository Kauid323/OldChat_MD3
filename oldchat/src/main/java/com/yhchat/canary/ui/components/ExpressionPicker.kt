@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class)
package com.yhchat.canary.ui.components

import android.widget.Toast
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.pager.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.yhchat.oldchat.api.*
import com.yhchat.oldchat.EmojiStoreActivity
import com.yhchat.oldchat.destination
import kotlinx.coroutines.*

private val defaults = "😀 😃 😄 😁 😆 😅 😂 🤣 😊 😇 🙂 🙃 😉 😌 😍 🥰 😘 😋 😜 🤪 🤗 🤔 🤫 🤭 😐 😑 😶 😏 😒 🙄 😬 😮 😴 🤤 😷 🤒 😎 🤓 😕 🙁 😳 🥺 😨 😭 😱 😡 😤 🤯 😵 🥳 😸 😹 😻 🙈 🐶 🐱 🐧 🐼 🐰 🌸 🌹 🌞 🌙 ⭐ 🔥 ✨ 💯 ❤️ 💔 💕 👍 👎 👏 🙌 👋 ✌️ 👌 🤝 🙏 💪 🎉 🎂 🎁 ☕ 🍉 🍔 🍦 🍻 ⚽ 🚀 ✅ ❌ ❓".split(" ")

@Composable
internal fun ExpressionPicker(access: OldAccess, chat: String, sent: () -> Unit, insert: (String) -> Unit, onDismiss: () -> Unit,
    modifier: Modifier = Modifier, transparentBackground: Boolean = false) {
    val context = LocalContext.current
    var preview by remember { mutableStateOf<Entry?>(null) }
    var favorites by remember { mutableStateOf(emptyList<Entry>()) }
    var sending by remember { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    var input by rememberSaveable { mutableStateOf("") }
    val tabs = ExpressionPickerTab.entries
    val autoDismissAfterPick by rememberBooleanPreference(
        "display_settings",
        "auto_dismiss_expression_picker",
        true
    )
    var showSearch by rememberSaveable { mutableStateOf(false) }
    val totalTabs = tabs.size
    val pagerState = rememberPagerState(
        initialPage = 0,
        pageCount = { totalTabs }
    )
    val coroutineScope = androidx.compose.runtime.rememberCoroutineScope()

    fun action(block: suspend () -> Unit) {
        if (sending) return
        sending = true
        coroutineScope.launch {
            try { block() } catch (e: CancellationException) { throw e }
            catch (e: Exception) { Toast.makeText(context, e.message ?: "表情操作失败", Toast.LENGTH_SHORT).show() }
            finally { sending = false }
        }
    }
    fun send(entry: Entry) = action {
        access.sendSticker(entry, chat.substringAfterLast(':').toLong())
        sent(); preview = null; showSearch = false
        if (autoDismissAfterPick) onDismiss()
    }
    androidx.lifecycle.compose.LifecycleResumeEffect(access) { reload++; onPauseOrDispose { } }
    LaunchedEffect(reload) {
        try { favorites = access.favorites() } catch (e: CancellationException) { throw e }
        catch (e: Exception) { Toast.makeText(context, "读取收藏失败", Toast.LENGTH_SHORT).show() }
    }
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .height(300.dp),
        color = if (transparentBackground) androidx.compose.ui.graphics.Color.Transparent else MaterialTheme.colorScheme.surface,
        shadowElevation = if (transparentBackground) 0.dp else 2.dp
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Tab 切换
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = { context.startActivity(context.destination<EmojiStoreActivity>(chat.substringBeforeLast(':'))) }
                ) {
                    Icon(
                        imageVector = Icons.Default.Settings,
                        contentDescription = "表情包设置"
                    )
                }

                ExpressionPickerTabRow(
                    tabs = tabs,
                    selectedTabIndex = pagerState.currentPage,
                    onTabSelected = { index ->
                        coroutineScope.launch {
                            pagerState.animateScrollToPage(index)
                        }
                    },
                    modifier = Modifier.weight(1f)
                )

                IconButton(onClick = { showSearch = true }) {
                    Icon(
                        imageVector = Icons.Default.Search,
                        contentDescription = "搜索全部表情"
                    )
                }
            }
            if (sending) LinearProgressIndicator(Modifier.fillMaxWidth())
            HorizontalPager(state = pagerState, modifier = Modifier.fillMaxSize()) { page ->
                when (page) {
                    0 -> LazyVerticalGrid(columns = GridCells.Fixed(7), modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(8.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        items(defaults) { emoji -> Box(Modifier.aspectRatio(1f).clickable { insert(emoji); if (autoDismissAfterPick) onDismiss() },
                            contentAlignment = Alignment.Center) { Text(emoji, style = MaterialTheme.typography.headlineSmall) } }
                    }
                    1 -> StickerGrid(access, favorites, "", ::send) { preview = it }
                    else -> StickerGrid(access, null, "", ::send) { preview = it }
                }
            }
        }
    }
    if (showSearch) ModalBottomSheet(onDismissRequest = { showSearch = false }) {
        OutlinedTextField(input, { input = it }, Modifier.fillMaxWidth().padding(horizontal = 16.dp), singleLine = true,
            leadingIcon = { Icon(Icons.Default.Search, null) }, placeholder = { Text("搜索全部表情") }, shape = MaterialTheme.shapes.extraLarge)
        Box(Modifier.height(320.dp).imePadding()) { key(input) { StickerGrid(access, null, input, ::send) { preview = it } } }
    }
    preview?.let { entry ->
        val saved = favorites.any { it.id == entry.id }
        AlertDialog(onDismissRequest = { preview = null }, title = { Text(entry.name) }, text = {
            AsyncImage(entry.image, entry.name, Modifier.fillMaxWidth().height(220.dp), contentScale = ContentScale.Fit)
        }, confirmButton = { Button({ send(entry) }, enabled = !sending) { Text("发送") } }, dismissButton = {
            TextButton({ action { access.setFavorite(entry, !saved); favorites = access.favorites(); preview = null } }, enabled = !sending) {
                Text(if (saved) "取消收藏" else "收藏")
            }
        })
    }
}

@Composable
private fun StickerGrid(access: OldAccess, saved: List<Entry>?, query: String, send: (Entry) -> Unit, preview: (Entry) -> Unit) {
    var result by remember { mutableStateOf(emptyList<Entry>()) }
    var offset by remember { mutableIntStateOf(0) }
    var retry by remember { mutableIntStateOf(0) }
    var error by remember { mutableStateOf<String?>(null) }
    var more by remember { mutableStateOf(true) }
    val rows = saved ?: result
    LazyVerticalGrid(GridCells.Fixed(4), Modifier.fillMaxSize(), contentPadding = PaddingValues(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(rows, key = { it.id }) { item ->
            AsyncImage(item.image, item.name, Modifier.aspectRatio(1f).combinedClickable(onLongClickLabel = "预览表情",
                onLongClick = { preview(item) }, onClick = { send(item) }), contentScale = ContentScale.Fit)
        }
        item(span = { GridItemSpan(maxLineSpan) }) {
            if (saved == null && more) {
                if (error == null) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    LaunchedEffect(offset, retry) {
                        try {
                            if (offset == 0 && query.isNotEmpty()) delay(300)
                            val page = access.catalog(Catalog.Emoji, Catalog.Emoji.request(query, 0, offset, emptyList()))
                            result = (result + page.entries).distinctBy { it.id }
                            more = page.more && page.next > offset
                            offset = page.next
                        } catch (e: CancellationException) { throw e }
                        catch (e: Exception) { error = e.message ?: "加载失败" }
                    }
                } else TextButton({ error = null; retry++ }) { Text("$error · 重试") }
            } else if (rows.isEmpty()) Text(if (saved != null) "长按广场表情即可收藏" else "没有找到表情", Modifier.padding(16.dp))
        }
    }
}

private enum class ExpressionPickerTab { DefaultExpressions, FavoriteExpressions, Plaza }

@Composable
private fun ExpressionPickerTabRow(
    tabs: List<ExpressionPickerTab>,
    selectedTabIndex: Int,
    onTabSelected: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()

    LaunchedEffect(selectedTabIndex) {
        if (selectedTabIndex in tabs.indices) {
            // 简单的居中计算，或者至少滚动到该项
            listState.animateScrollToItem(selectedTabIndex, -100) // 稍微偏移以尽量居中
        }
    }

    LazyRow(
        state = listState,
        modifier = modifier
            .fillMaxWidth()
            .height(48.dp),
        contentPadding = PaddingValues(horizontal = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        itemsIndexed(tabs) { index, tab ->
            ExpressionPickerTabItem(
                tab = tab,
                selected = selectedTabIndex == index,
                onClick = { onTabSelected(index) }
            )
        }
    }
}

@Composable
private fun ExpressionPickerTabItem(
    tab: ExpressionPickerTab,
    selected: Boolean,
    onClick: () -> Unit
) {
    val containerColor = if (selected) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.62f)
    }
    val contentColor = if (selected) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }

    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(999.dp),
        color = containerColor,
        contentColor = contentColor,
        modifier = Modifier.height(40.dp)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            when (tab) {
                ExpressionPickerTab.DefaultExpressions -> {
                    Text(
                        text = "默认",
                        style = MaterialTheme.typography.labelLarge,
                        color = contentColor,
                        maxLines = 1
                    )
                }

                ExpressionPickerTab.FavoriteExpressions -> {
                    Text(
                        text = "收藏",
                        style = MaterialTheme.typography.labelLarge,
                        color = contentColor,
                        maxLines = 1
                    )
                }

                ExpressionPickerTab.Plaza -> Text("广场", style = MaterialTheme.typography.labelLarge, color = contentColor)
            }
        }
    }
}
