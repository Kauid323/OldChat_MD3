@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package com.yhchat.oldchat

import android.app.Activity
import android.content.Intent
import android.text.format.Formatter
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.yhchat.canary.ui.chat.ChatActivity
import com.yhchat.oldchat.api.*
import com.yhchat.oldchat.api.Entry
import com.yhchat.oldchat.cache.Reads
import com.yhchat.oldchat.miniapp.MiniAppPublishDialog
import com.yhchat.oldchat.miniapp.MiniPackage
import com.yhchat.oldchat.miniapp.MiniPackages
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.*

@AndroidEntryPoint
class MiniStoreActivity : AccountActivity() {
    @Composable override fun Content(owner: String) =
        Browse(owner, Catalog.Apps, intent.getIntExtra("tab", 0))
}

@AndroidEntryPoint
class EmojiStoreActivity : AccountActivity() {
    @Composable override fun Content(owner: String) = Browse(owner, Catalog.Emoji)
}

@AndroidEntryPoint
class GroupDiscoverActivity : AccountActivity() {
    @Composable override fun Content(owner: String) = Browse(owner, Catalog.Groups)
}

@Composable
private fun AccountActivity.Browse(owner: String, kind: Catalog, initialTab: Int = 0) {
    val access = remember(owner) { provider.access(owner) }
    val chat = intent.getStringExtra("chat")?.takeIf { it.substringBeforeLast(':') == owner }
        ?.substringAfterLast(':')?.toLongOrNull()?.takeIf { it > 0 }
    val packages = remember(owner) { MiniPackages(applicationContext, owner) }
    var installed by remember { mutableStateOf(emptyMap<String, Int>()) }
    var installedPackages by remember { mutableStateOf(emptyList<MiniPackage>()) }
    var saved by remember { mutableStateOf(emptyList<Entry>()) }
    var tab by rememberSaveable {
        mutableIntStateOf(when {
            kind == Catalog.Emoji && intent.getBooleanExtra("favorites", false) -> 1
            kind == Catalog.Apps -> initialTab.coerceIn(0, 2)
            else -> 0
        })
    }
    var input by rememberSaveable { mutableStateOf("") }
    var query by remember { mutableStateOf("") }
    var refresh by remember { mutableIntStateOf(0) }
    var seen by remember { mutableStateOf(emptyList<Long>()) }
    var exclude by remember { mutableStateOf(emptyList<Long>()) }
    var selected by remember { mutableStateOf<Entry?>(null) }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf("") }
    var joined by remember { mutableStateOf(emptyMap<String, Entry>()) }
    var showPublish by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val local = kind == Catalog.Emoji && tab == 1
    fun perform(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        problem = ""
        scope.launch {
            try { block() } catch (e: CancellationException) { throw e }
            catch (e: Exception) { problem = e.message ?: "操作失败" }
            finally { busy = false }
        }
    }
    LaunchedEffect(Unit) {
        perform {
            if (kind == Catalog.Apps) {
                installedPackages = withContext(Dispatchers.IO) { packages.installed() }
                installed = installedPackages.associate { it.id to it.version }
            }
            if (kind == Catalog.Emoji) {
                saved = access.favorites()
                if (chat != null && saved.isNotEmpty() && input.isEmpty()) tab = 1
            }
        }
    }
    LaunchedEffect(input) {
        if (input.isNotBlank()) delay(400)
        if (query != input.trim()) { exclude = emptyList(); refresh = 0; query = input.trim() }
    }
    val tabs = when (kind) {
        Catalog.Apps -> listOf("热门", "最新", "我发布的")
        Catalog.Emoji -> listOf("全站广场", "我的收藏")
        Catalog.Groups -> emptyList()
    }
    fun badge(row: Entry) = when (kind) {
        Catalog.Apps -> installed[row.appId]?.let { if (it >= row.version) "打开" else "更新" } ?: "安装"
        Catalog.Groups -> when { row.member -> "进入"; row.pending -> "待审核"; row.approval -> "申请加入"; else -> "加入" }
        Catalog.Emoji -> if (saved.any { it.id == row.id }) "已收藏" else ""
    }
    Scaffold(Modifier.nestedScroll(scroll.nestedScrollConnection), containerColor = MaterialTheme.colorScheme.surfaceContainer,
        topBar = {
            LargeTopAppBar(title = { Text(kind.title) }, scrollBehavior = scroll,
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                navigationIcon = { IconButton({ finish() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") } },
                actions = {
                    if (kind == Catalog.Apps && tab == 2) TextButton(enabled = !busy,
                        onClick = { showPublish = true }) { Text("上架小程序") }
                    if (kind == Catalog.Groups && query.isBlank()) TextButton(onClick = { joined = emptyMap(); exclude = seen; refresh++ }) { Text("换一批") }
                    else if (!local) IconButton({ joined = emptyMap(); refresh++ }) { Icon(Icons.Default.Refresh, "刷新") }
                })
        }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            OutlinedTextField(input, { input = it }, Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                placeholder = { Text(kind.hint) }, leadingIcon = { Icon(Icons.Default.Search, null) },
                trailingIcon = { if (input.isNotEmpty()) IconButton({ input = "" }) { Icon(Icons.Default.Close, "清空") } },
                shape = CircleShape, singleLine = true)
            if (tabs.isNotEmpty()) Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                tabs.forEachIndexed { index, title -> FilterChip(tab == index, { tab = index; refresh = 0 }, { Text(title) }) }
            }
            if (problem.isNotEmpty() && selected == null) Text(problem, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error)
            key(query, tab, refresh) {
                Results(access, kind, tab, query, exclude, refresh > 0, if (local) saved else null,
                    onSeen = { ids -> seen = (seen + ids).distinct().takeLast(60) }) { row ->
                    val item = joined[row.id] ?: row
                    StoreTile(kind, item, badge(item)) { if (!busy) { problem = ""; selected = item } }
                }
            }
        }
    }
    selected?.let { item ->
        var reason by remember(item) { mutableStateOf("") }
        val collected = saved.any { it.id == item.id }
        val action = badge(item)
        val open = kind == Catalog.Apps && action == "打开"
        val chatName = intent.getStringExtra("name").orEmpty().ifBlank { "当前会话" }
        val label = when {
            kind == Catalog.Emoji && chat != null -> "发送给 $chatName"
            kind == Catalog.Emoji -> if (collected) "取消收藏" else "收藏表情"
            else -> action
        }
        fun toggle() = perform {
            access.setFavorite(item, !collected)
            saved = access.favorites()
            selected = null
        }
        AlertDialog(onDismissRequest = { if (!busy) selected = null }, title = { Text(item.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
            text = {
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (kind == Catalog.Emoji) {
                        var image by remember(item) { mutableStateOf(item.image) }
                        LaunchedEffect(item) {
                            if (item.image !is java.io.File && item.media.isNotBlank()) try {
                                val url = access.run { api, s -> api.avatars(s, listOf(item.media))[item.media] }
                                if (!url.isNullOrBlank()) image = url
                            } catch (e: CancellationException) { throw e } catch (_: Exception) { /* keep preview */ }
                        }
                        AsyncImage(image, item.name, Modifier.fillMaxWidth().height(212.dp).clip(MaterialTheme.shapes.large))
                        item.raw.text("owner_name").takeIf { it.isNotBlank() }?.let { Text("来自 $it") }
                        if (chat != null) OutlinedButton(onClick = { toggle() }, enabled = !busy) { Text(if (collected) "取消收藏" else "收藏表情") }
                    } else if (kind == Catalog.Apps) {
                        Text("${item.appId} · ${item.versionLabel}")
                        item.raw.optLong("pkg_size").takeIf { it > 0 }?.let { Text(Formatter.formatShortFileSize(this@Browse, it)) }
                        Text(item.raw.text("description").ifBlank { "暂无简介" })
                        if (!open) Text("小程序可访问网络，请仅安装信任的作品。", color = MaterialTheme.colorScheme.primary)
                    } else {
                        Text("群号 ${item.id} · ${item.raw.optInt("member_count")} 人")
                        Text(item.raw.text("announcement").ifBlank { "暂无群公告" })
                        if (item.pending) Text("已提交入群申请，等待群主或管理员审核。")
                        else if (!item.member && item.approval) OutlinedTextField(reason, { reason = it }, label = { Text("申请理由（选填）") }, maxLines = 4)
                    }
                    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                    if (problem.isNotBlank()) Text(problem, color = MaterialTheme.colorScheme.error)
                }
            }, confirmButton = {
                Button(enabled = !busy && !(kind == Catalog.Groups && item.pending && !item.member), onClick = {
                    if (kind == Catalog.Emoji && chat == null) toggle() else perform {
                        when (kind) {
                            Catalog.Apps -> if (open) {
                                setResult(Activity.RESULT_OK, Intent().putExtra("open", item.appId)); finish()
                            } else {
                                val pkg = access.installApp(item, packages)
                                installed = installed + (pkg.id to pkg.version)
                            }
                            Catalog.Groups -> if (item.member) {
                                ChatActivity.start(this@Browse, owner, "$owner:${item.id}", 2, item.name, item.image as? String)
                                selected = null
                            } else {
                                val updated = access.join(item, reason)
                                joined = joined + (updated.id to updated)
                                selected = updated
                            }
                            Catalog.Emoji -> {
                                access.sendSticker(item, requireNotNull(chat))
                                setResult(Activity.RESULT_OK); finish()
                            }
                        }
                    }
                }) { Text(label, maxLines = 2, overflow = TextOverflow.Ellipsis) }
            }, dismissButton = { TextButton({ selected = null }, enabled = !busy) { Text("关闭") } })
    }
    if (showPublish) MiniAppPublishDialog(access, installedPackages, packages, initial = null,
        onClose = { showPublish = false }, onPublished = {
            scope.launch {
                installedPackages = withContext(Dispatchers.IO) { packages.installed() }
                installed = installedPackages.associate { it.id to it.version }
                refresh++
            }
        })
}

@Composable
private fun Results(access: OldAccess, kind: Catalog, tab: Int, query: String, exclude: List<Long>, force: Boolean,
    favorites: List<Entry>?, onSeen: (List<Long>) -> Unit, tile: @Composable (Entry) -> Unit) {
    val scope = rememberCoroutineScope()
    val gridState = rememberLazyGridState()
    var entries by remember { mutableStateOf(emptyList<Entry>()) }
    var loading by remember { mutableStateOf(favorites == null) }
    var error by remember { mutableStateOf("") }
    var offset by remember { mutableIntStateOf(0) }
    var more by remember { mutableStateOf(false) }
    var failedAt by remember { mutableIntStateOf(0) }
    suspend fun load(start: Int, manual: Boolean) {
        loading = true; error = ""
        val args = kind.request(query, tab, start, exclude)
        fun applyPage(page: Batch) {
            val previous = if (start == 0) emptyList() else entries
            // A fresh first page may reorder the cached rows. Keep the top only if the
            // user is still there, without interrupting a drag or a page append.
            if (start == 0 && entries.isNotEmpty() && entries.first().id != page.entries.firstOrNull()?.id &&
                !gridState.isScrollInProgress && !gridState.canScrollBackward) {
                gridState.requestScrollToItem(0)
            }
            entries = (previous + page.entries).distinctBy { it.id }
            offset = page.next
            more = page.more && entries.size > previous.size
            if (kind == Catalog.Groups && query.isEmpty()) onSeen(entries.map { it.id.toLong() })
        }
        try {
            if (start == 0) Reads.localOnly { applyPage(access.catalog(kind, args)) }
            applyPage(if (manual) Reads.force { access.catalog(kind, args) } else access.catalog(kind, args))
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { failedAt = start; error = e.message ?: "加载失败" }
        finally { loading = false }
    }
    LaunchedEffect(Unit) { if (favorites == null) load(0, force) }
    val shown = favorites?.filter { it.name.contains(query, true) } ?: entries
    LazyVerticalGrid(if (kind == Catalog.Emoji) GridCells.Adaptive(96.dp) else GridCells.Fixed(1),
        Modifier.fillMaxSize(), state = gridState, contentPadding = PaddingValues(16.dp, 10.dp, 16.dp, 24.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(shown, key = { "row-${it.id}" }) { tile(it) }
        // Use a positional key: the initial loading cell must not follow the footer
        // to the bottom when results are inserted before it.
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                when {
                    loading -> LoadingIndicator()
                    error.isNotBlank() -> {
                        Text(error, color = MaterialTheme.colorScheme.error)
                        TextButton({ scope.launch { load(failedAt, true) } }) { Text("重试") }
                    }
                    more -> LaunchedEffect(offset) { scope.launch { load(offset, false) } }
                    shown.isEmpty() -> Text(if (favorites != null && query.isEmpty()) "在全站广场点开表情即可收藏" else "没有找到内容", Modifier.padding(24.dp))
                }
            }
        }
    }
}

@Composable
private fun StoreTile(kind: Catalog, item: Entry, badge: String, click: () -> Unit) {
    val row = item.raw
    Surface(onClick = click, shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        if (kind == Catalog.Emoji) {
            Column(Modifier.padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Box {
                    AsyncImage(item.image, item.name, Modifier.fillMaxWidth().aspectRatio(1f).clip(MaterialTheme.shapes.medium))
                    if (badge.isNotBlank()) Icon(Icons.Default.Favorite, badge, Modifier.size(20.dp).align(Alignment.TopEnd), tint = MaterialTheme.colorScheme.primary)
                }
                Text(item.name, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        } else Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            val groups = kind == Catalog.Groups
            val shape = if (groups) CircleShape else MaterialTheme.shapes.large
            Surface(Modifier.size(54.dp), shape = shape, color = MaterialTheme.colorScheme.secondaryContainer) {
                if (item.image is String && item.image.isNotEmpty()) AsyncImage(item.image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                else Icon(if (groups) Icons.Default.Groups else Icons.Default.Apps, null, Modifier.padding(12.dp))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(item.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val detail = if (groups) "${row.optInt("member_count")} 人 · ${item.id}" + (if (row.optBoolean("is_official")) " · 官方" else "")
                    else listOf(row.text("author").ifBlank { row.text("owner_name") }, item.versionLabel, "${row.optLong("downloads")} 次下载").filter(String::isNotBlank).joinToString(" · ")
                Text(detail, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val about = row.text(if (groups) "announcement" else "description")
                if (about.isNotBlank()) Text(about, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primaryContainer) {
                Text(badge, Modifier.padding(horizontal = 12.dp, vertical = 8.dp), style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}
