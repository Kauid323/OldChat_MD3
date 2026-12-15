@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package com.yhchat.oldchat

import android.text.format.Formatter
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.yhchat.canary.ui.chat.media.AttachmentDownload
import com.yhchat.oldchat.api.*
import com.yhchat.oldchat.cache.Reads
import com.yhchat.oldchat.cache.digest
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.*
import org.json.JSONObject

internal enum class FileCategory(val label: String) {
    All("全部"), Document("文档"), Archive("压缩包"), Package("安装包"), Media("音视频"), Image("图片"), Other("其他"), Downloaded("已下载");

    companion object {
        fun classify(name: String, mime: String): FileCategory {
            val type = mime.substringBefore(';').lowercase()
            return when (name.trim().substringAfterLast('.', "").lowercase()) {
                "doc", "docx", "xls", "xlsx", "pdf", "ppt", "pptx", "txt", "md", "csv", "rtf", "odt", "epub" -> Document
                "apk", "apks", "xapk", "exe", "msi", "dmg", "ipa", "cip" -> Package
                "zip", "rar", "7z", "tar", "tgz", "gz", "xz", "bz2", "zst" -> Archive
                "mp3", "mp4", "mov", "mkv", "wav", "flac", "m4a", "aac", "avi", "ogg", "opus", "webm", "amr" -> Media
                "jpg", "jpeg", "png", "gif", "webp", "bmp", "avif", "heic", "svg" -> Image
                else -> when {
                    type.startsWith("image/") -> Image
                    type.startsWith("audio/") || type.startsWith("video/") -> Media
                    type.startsWith("text/") || type == "application/pdf" || "officedocument" in type -> Document
                    type == "application/vnd.android.package-archive" -> Package
                    "zip" in type || "rar" in type -> Archive
                    else -> Other
                }
            }
        }
    }
}

private data class GroupFile(val seq: Long, val media: Long, val name: String, val bytes: Long,
    val category: FileCategory, val downloaded: Boolean)

@AndroidEntryPoint
class GroupFilesActivity : AccountActivity() {
    @Composable override fun Content(owner: String) {
        val chat = intent.getLongExtra("chat", 0)
        if (chat <= 0) { LaunchedEffect(Unit) { finish() }; return }
        GroupFiles(remember { provider.access("$owner:$chat") }, chat) { finish() }
    }
}

@Composable
private fun GroupFiles(access: OldAccess, chat: Long, back: () -> Unit) {
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    var filter by rememberSaveable { mutableStateOf(FileCategory.All) }
    var input by rememberSaveable { mutableStateOf("") }
    var keyword by rememberSaveable { mutableStateOf("") }
    var refreshFor by remember { mutableStateOf<String?>(null) }
    var version by remember { mutableIntStateOf(0) }
    LaunchedEffect(input) {
        if (input.isNotBlank()) delay(400)
        if (keyword != input.trim()) refreshFor = null
        keyword = input.trim()
    }
    Scaffold(Modifier.nestedScroll(scroll.nestedScrollConnection), containerColor = MaterialTheme.colorScheme.surfaceContainer,
        topBar = { LargeTopAppBar(title = { Text("群文件") }, scrollBehavior = scroll,
            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            navigationIcon = { IconButton(back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") } },
            actions = { IconButton({ refreshFor = keyword; version++ }) { Icon(Icons.Default.Refresh, "刷新文件") } }) }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            OutlinedTextField(input, { input = it }, Modifier.padding(horizontal = 16.dp).fillMaxWidth(),
                singleLine = true, placeholder = { Text("搜索群文件名") }, shape = MaterialTheme.shapes.extraLarge,
                leadingIcon = { Icon(Icons.Default.Search, null) }, trailingIcon = {
                    if (input.isNotBlank()) IconButton({ input = "" }) { Icon(Icons.Default.Close, "清空搜索") }
                })
            LazyRow(contentPadding = PaddingValues(16.dp, 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(FileCategory.entries, key = { it.name }) { value ->
                    FilterChip(filter == value, { filter = value }, label = { Text(value.label) },
                        leadingIcon = if (filter == value) ({ Icon(Icons.Default.Check, null, Modifier.size(18.dp)) }) else null)
                }
            }
            key(keyword, version) { FileResults(access, chat, keyword, filter, refreshFor == keyword) }
        }
    }
}

@Composable
private fun FileResults(access: OldAccess, chat: Long, keyword: String, filter: FileCategory, forceRefresh: Boolean) {
    val context = LocalContext.current
    val download = remember { AttachmentDownload(context.applicationContext) }
    val scope = rememberCoroutineScope()
    var files by remember { mutableStateOf(emptyList<GroupFile>()) }
    var cursor by remember { mutableLongStateOf(0) }
    var more by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf("") }
    var opening by remember { mutableStateOf<Long?>(null) }
    val list = rememberLazyListState()
    suspend fun fetch(before: Long) {
        val (rows, hasMore) = access.run { api, session ->
            val page = api.rpc.call("messages.listFiles", JSONObject().put("chat_id", chat).put("keyword", keyword)
                .put("before_seq", before).put("limit", 30).put("include_expired", false), session.token)
            val batch = page.rows("files").mapNotNull { row ->
                val seq = row.optLong("seq")
                if (seq <= 0 || before > 0 && seq >= before) return@mapNotNull null
                val media = row.optLong("media_id")
                val name = row.text("name").ifBlank { "未命名文件" }
                GroupFile(seq, media, name, row.optLong("size"), FileCategory.classify(name, row.text("mime")),
                    download.completed(session.cache.resources, digest(MediaKey(chat, media).identity)))
            }.sortedByDescending { it.seq }
            batch to (batch.isNotEmpty() && page.optBoolean("has_more", batch.size >= 30))
        }
        files = (if (before == 0L) rows else files + rows).distinctBy { it.seq }
        cursor = rows.lastOrNull()?.seq ?: 0L
        more = hasMore
    }
    suspend fun load(before: Long, force: Boolean = false) {
        error = ""; loading = true
        try {
            if (before == 0L && files.isEmpty()) Reads.localOnly { fetch(0) }
            if (force) Reads.force { fetch(before) } else fetch(before)
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = e.message ?: "文件加载失败" }
        finally { loading = false }
    }
    LaunchedEffect(Unit) { load(0, forceRefresh) }
    LaunchedEffect(filter) { list.scrollToItem(0) }
    val visible = remember(files, filter) { files.filter { filter == FileCategory.All || it.category == filter ||
        (filter == FileCategory.Downloaded && it.downloaded) } }
    LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(16.dp, 4.dp, 16.dp, 24.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)) {
        itemsIndexed(visible, key = { _, file -> file.seq }) { i, file ->
            val top = if (i == 0) 24.dp else 5.dp
            val bottom = if (i == visible.lastIndex) 24.dp else 5.dp
            Surface(shape = RoundedCornerShape(top, top, bottom, bottom), color = MaterialTheme.colorScheme.surfaceContainerHigh,
                onClick = {
                    if (opening != null) return@Surface
                    opening = file.seq
                    scope.launch {
                        try {
                            val ref = "ocmedia://$chat/${file.media}/orig"
                            val url = access.run { api, session -> api.avatars(session, listOf(ref))[ref] }
                            check(!url.isNullOrBlank())
                            download.openOrDownload(url, file.name)
                            files = files.map { if (it.media == file.media) it.copy(downloaded = true) else it }
                        } catch (e: CancellationException) { throw e }
                        catch (_: Exception) { android.widget.Toast.makeText(context, "无法打开文件，请检查有效期或打开方式", android.widget.Toast.LENGTH_SHORT).show() }
                        finally { opening = null }
                    }
                }) {
                Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.secondaryContainer) {
                        Icon(when (file.category) {
                            FileCategory.Image -> Icons.Default.Image
                            FileCategory.Media -> Icons.Default.PlayCircle
                            FileCategory.Archive -> Icons.Default.FolderZip
                            FileCategory.Package -> Icons.Default.Apps
                            else -> Icons.Default.Description
                        }, null, Modifier.padding(12.dp))
                    }
                    Column(Modifier.weight(1f)) {
                        Text(file.name, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                        Text("${file.category.label} · ${Formatter.formatShortFileSize(context, file.bytes)}", style = MaterialTheme.typography.bodySmall)
                    }
                    if (opening == file.seq) LoadingIndicator(Modifier.size(24.dp))
                    else if (file.downloaded) Icon(Icons.Default.CheckCircle, "已下载，点击打开", tint = MaterialTheme.colorScheme.primary)
                    else Icon(Icons.Default.Download, "下载并打开")
                }
            }
        }
        item("page") {
            when {
                loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                error.isNotBlank() -> Column {
                    Text(error, color = MaterialTheme.colorScheme.error)
                    TextButton({ scope.launch { load(if (more) cursor else 0, true) } }) { Text("重试") }
                }
                more -> LaunchedEffect(cursor) { scope.launch { load(cursor) } }
                visible.isEmpty() -> Box(Modifier.fillMaxWidth().padding(36.dp), contentAlignment = Alignment.Center) { Text("没有符合条件的文件") }
            }
        }
    }
}
