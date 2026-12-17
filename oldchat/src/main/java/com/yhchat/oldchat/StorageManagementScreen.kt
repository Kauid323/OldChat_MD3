@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package com.yhchat.oldchat

import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import coil.imageLoader
import com.yhchat.oldchat.api.OldAccess
import com.yhchat.oldchat.api.clearStorage
import com.yhchat.oldchat.api.storageSnapshot
import com.yhchat.oldchat.api.ConversationStorage
import com.yhchat.oldchat.api.StorageCategory
import com.yhchat.oldchat.api.StorageSnapshot
import com.yhchat.oldchat.api.StorageUsage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private data class StorageAction(val categories: List<StorageCategory>, val chatId: Long? = null, val name: String = "")

@Composable
internal fun StorageManagementScreen(access: OldAccess, onBack: () -> Unit, onFavorites: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var snapshot by remember(access) { mutableStateOf<StorageSnapshot?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var conversations by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var selected by remember { mutableStateOf<ConversationStorage?>(null) }
    var pending by remember { mutableStateOf<StorageAction?>(null) }
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    fun size(bytes: Long) = Formatter.formatFileSize(context, bytes)
    fun refresh() {
        if (busy) return
        busy = true
        scope.launch {
            try { snapshot = access.storageSnapshot(); error = null }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = e.message ?: "无法读取存储占用" }
            finally { busy = false }
        }
    }
    androidx.lifecycle.compose.LifecycleResumeEffect(access) { refresh(); onPauseOrDispose { } }
    BackHandler(conversations) { conversations = false; query = "" }
    Scaffold(modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            LargeTopAppBar(title = { Text(if (conversations) "聊天记录" else "存储空间", fontWeight = FontWeight.SemiBold) },
                navigationIcon = { IconButton({ if (conversations) { conversations = false; query = "" } else onBack() }) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回")
                } },
                actions = { IconButton(::refresh, enabled = !busy) { Icon(Icons.Default.Refresh, "重新统计") } },
                scrollBehavior = scroll,
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surfaceContainer,
                    scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer))
        }) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (busy) item { LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) }
            error?.let { message -> item {
                Text(message, Modifier.padding(horizontal = 24.dp, vertical = 8.dp), color = MaterialTheme.colorScheme.error)
            } }
            val data = snapshot
            if (data != null && !conversations) {
                item {
                    Surface(Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                        shape = RoundedCornerShape(topStart = 48.dp, topEnd = 24.dp, bottomEnd = 48.dp, bottomStart = 24.dp),
                        color = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer) {
                        Column(Modifier.padding(28.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Icon(Icons.Default.Storage, null, Modifier.size(36.dp))
                            Text("当前账号缓存", style = MaterialTheme.typography.titleMedium)
                            Text(size(data.totalBytes), style = MaterialTheme.typography.displayMedium, fontWeight = FontWeight.Bold)
                            StorageBreakdown(data)
                            Text("包含聊天记录、资源文件与本地索引，按实际文件大小统计。",
                                style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
                item {
                    StorageRow(Icons.Default.Forum, "按会话管理", "${data.conversations.size} 个会话 · 单独清理消息和图片", "",
                        enabled = !busy, onClick = { conversations = true })
                }
                item { StorageHeading("按类别管理") }
                items(StorageCategory.entries.toList(), key = { it.name }) { category ->
                    val usage = data.categories[category] ?: StorageUsage(0, 0)
                    StorageRow(category.icon(), category.title(), "${usage.files} 个缓存文件 · ${category.summary()}", size(usage.bytes),
                        enabled = !busy && usage.files > 0,
                        onClick = { pending = StorageAction(listOf(category)) })
                }
                item {
                    StorageRow(Icons.Default.FavoriteBorder, "管理收藏表情", "查看、预览与取消收藏；普通缓存清理会保留收藏原图", "",
                        enabled = !busy, onClick = onFavorites)
                }
                item {
                    Text("保留的收藏、同步与控制数据：${size(data.retainedBytes)}。\n这里只管理当前账号的本地缓存；系统下载、导出文件、草稿、登录信息及小程序数据不计入此处。",
                        Modifier.padding(horizontal = 24.dp, vertical = 12.dp), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (data != null && conversations) {
                item {
                    OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                        label = { Text("搜索会话名称或 ID") }, singleLine = true,
                        leadingIcon = { Icon(Icons.Default.Search, null) }, shape = MaterialTheme.shapes.extraLarge)
                }
                item {
                    Text("清理仅移除本地副本。再次打开聊天时，仍可从服务器获取的记录和图片会重新缓存；服务器已不可用的内容可能无法恢复。共享图片只占一份磁盘空间，可能出现在多个会话中。",
                        Modifier.padding(horizontal = 24.dp, vertical = 8.dp), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                val filtered = data.conversations.filter { it.name.contains(query.trim(), true) || it.chatId.toString().contains(query.trim()) }
                if (filtered.isEmpty()) item {
                    Text(if (query.isBlank()) "暂无已缓存的聊天记录" else "没有匹配的会话", Modifier.padding(24.dp))
                }
                items(filtered, key = { it.chatId }) { chat ->
                    StorageRow(Icons.Default.ChatBubble, chat.name,
                        "${chat.messageCount} 条消息 · 图片 ${size(chat.images.bytes)} · ID ${chat.chatId}",
                        size(chat.messages.bytes + chat.images.bytes), enabled = !busy,
                        onClick = { selected = chat })
                }
            }
        }
    }
    selected?.let { chat ->
        var messages by remember(chat.chatId) { mutableStateOf(false) }
        var images by remember(chat.chatId) { mutableStateOf(false) }
        ModalBottomSheet(onDismissRequest = { selected = null }) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(chat.name, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                Text("选择要清理的本地内容", style = MaterialTheme.typography.bodyMedium)
                StorageOption("消息记录", "${chat.messageCount} 条 · ${size(chat.messages.bytes)}", messages,
                    chat.messages.files > 0) { messages = it }
                StorageOption("图片缓存", "${chat.images.files} 个文件 · ${size(chat.images.bytes)}", images,
                    chat.images.files > 0) { images = it }
                Button(onClick = {
                    pending = StorageAction(buildList {
                        if (messages) add(StorageCategory.MESSAGES)
                        if (images) add(StorageCategory.IMAGES)
                    }, chat.chatId, chat.name)
                    selected = null
                }, enabled = !busy && (messages || images), modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.DeleteOutline, null); Spacer(Modifier.width(8.dp)); Text("清理所选内容")
                }
            }
        }
    }
    pending?.let { action ->
        val labels = action.categories.joinToString("、") { it.title() }
        AlertDialog(onDismissRequest = { pending = null }, icon = { Icon(Icons.Default.DeleteOutline, null) },
            title = { Text("清理$labels？") },
            text = { Text((if (action.chatId == null) "将清理当前账号的$labels。" else "将清理「${action.name}」的$labels。") +
                "\n\n这会移除本地副本，不会向服务器发送删除请求。后续查看时可能重新下载；服务器已不可用的内容可能无法恢复。收藏表情原图会保留。") },
            confirmButton = { TextButton(enabled = !busy, onClick = {
                pending = null
                busy = true
                scope.launch {
                    var receipt: String? = null
                    try {
                        var freed = 0L
                        var failed = 0
                        for (category in action.categories) {
                            val result = access.clearStorage(category, action.chatId)
                            freed += result.freedBytes; failed += result.failedFiles
                            context.imageLoader.memoryCache?.clear()
                        }
                        snapshot = access.storageSnapshot()
                        error = null
                        receipt = "已释放 ${size(freed)}" + if (failed > 0) "，$failed 个文件未能清理，请重新统计后核对" else ""
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { error = (e.message ?: "清理未完成") + "；请重新统计核对当前占用" }
                    finally { busy = false }
                    receipt?.let { snackbar.showSnackbar(it) }
                }
            }) { Text("清理") } },
            dismissButton = { TextButton({ pending = null }) { Text("取消") } })
    }
}

@Composable
private fun StorageBreakdown(data: StorageSnapshot) {
    Row(Modifier.fillMaxWidth().height(12.dp).clip(CircleShape)) {
        for (category in StorageCategory.entries) {
            val bytes = data.categories[category]?.bytes ?: 0L
            if (bytes > 0) Box(Modifier.weight((bytes.toDouble() / data.totalBytes.coerceAtLeast(1)).toFloat().coerceAtLeast(.001f))
                .fillMaxHeight().background(category.color()))
        }
        if (data.retainedBytes > 0) Box(Modifier.weight((data.retainedBytes.toDouble() / data.totalBytes.coerceAtLeast(1)).toFloat().coerceAtLeast(.001f))
            .fillMaxHeight().background(MaterialTheme.colorScheme.outlineVariant))
        if (data.totalBytes == 0L) Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.outlineVariant))
    }
}

@Composable
private fun StorageHeading(text: String) {
    Text(text, Modifier.padding(start = 28.dp, top = 12.dp, bottom = 4.dp),
        style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
}

@Composable
private fun StorageRow(icon: ImageVector, title: String, subtitle: String, size: String,
    enabled: Boolean, onClick: () -> Unit) {
    Surface(onClick = onClick, enabled = enabled, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Row(Modifier.padding(18.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer) {
                Icon(icon, null, Modifier.padding(12.dp).size(24.dp))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (size.isNotBlank()) Text(size, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            }
            Icon(Icons.Default.ChevronRight, null, Modifier.size(20.dp))
        }
    }
}

@Composable
private fun StorageOption(title: String, detail: String, checked: Boolean, enabled: Boolean, onChecked: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp))
        .clickable(enabled = enabled) { onChecked(!checked) }.padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked, onCheckedChange = null, enabled = enabled)
        Spacer(Modifier.width(12.dp))
        Column { Text(title, style = MaterialTheme.typography.titleMedium); Text(detail, style = MaterialTheme.typography.bodySmall) }
    }
}

private fun StorageCategory.title() = when (this) {
    StorageCategory.MESSAGES -> "消息记录"
    StorageCategory.IMAGES -> "图片"
    StorageCategory.AVATARS -> "用户头像"
    StorageCategory.DIALOGS -> "会话列表"
    StorageCategory.STICKERS -> "表情包"
    StorageCategory.OTHER -> "其他缓存"
}
private fun StorageCategory.summary() = when (this) {
    StorageCategory.MESSAGES -> "本地聊天记录与查询缓存"
    StorageCategory.IMAGES -> "已缓存的聊天图片与缩略图"
    StorageCategory.AVATARS -> "用户及群头像图片"
    StorageCategory.DIALOGS -> "会话目录与最新消息摘要"
    StorageCategory.STICKERS -> "未收藏的表情图片与商店目录"
    StorageCategory.OTHER -> "其他资源与可重新获取的数据"
}
private fun StorageCategory.icon(): ImageVector = when (this) {
    StorageCategory.MESSAGES -> Icons.Default.Forum
    StorageCategory.IMAGES -> Icons.Default.Image
    StorageCategory.AVATARS -> Icons.Default.AccountCircle
    StorageCategory.DIALOGS -> Icons.Default.List
    StorageCategory.STICKERS -> Icons.Default.EmojiEmotions
    StorageCategory.OTHER -> Icons.Default.Folder
}
@Composable
private fun StorageCategory.color(): Color = when (this) {
    StorageCategory.MESSAGES -> MaterialTheme.colorScheme.primary
    StorageCategory.IMAGES -> MaterialTheme.colorScheme.tertiary
    StorageCategory.AVATARS -> MaterialTheme.colorScheme.secondary
    StorageCategory.DIALOGS -> MaterialTheme.colorScheme.primaryContainer
    StorageCategory.STICKERS -> MaterialTheme.colorScheme.tertiaryContainer
    StorageCategory.OTHER -> MaterialTheme.colorScheme.secondaryContainer
}
