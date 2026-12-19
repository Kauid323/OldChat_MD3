@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class
)

package com.yhchat.oldchat

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import coil.compose.AsyncImage
import com.yhchat.canary.data.model.ChatMessage
import com.yhchat.canary.data.model.Contact
import com.yhchat.canary.messaging.AttachmentKind
import com.yhchat.canary.messaging.ChatProvider
import com.yhchat.canary.messaging.attachmentPreview
import com.yhchat.oldchat.cache.MediaCache
import com.yhchat.oldchat.home.ImageUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

internal data class ShareContent(
    val title: String,
    val summary: String,
    val caption: String,
    val mediaUrl: String,
    val mediaKind: String,
    val fileName: String,
    val fileSize: Long,
    val previewUrl: String
) {
    val hasMedia: Boolean get() = mediaUrl.isNotBlank()
    val shareable: Boolean get() = hasMedia || summary.isNotBlank() || caption.isNotBlank()
}

internal fun ChatMessage.toShareContent(): ShareContent {
    val kind = when (contentType) {
        2 -> "image"
        4 -> "file"
        10 -> "video"
        11 -> "audio"
        else -> ""
    }
    val media = when (contentType) {
        2 -> content.imageUrl
        4 -> content.fileUrl
        10 -> content.videoUrl
        11 -> content.audioUrl
        else -> null
    }.orEmpty()
    val preview = when (contentType) {
        2 -> content.imageUrl
        10 -> content.videoThumb ?: content.videoUrl
        else -> null
    }.orEmpty()
    return ShareContent(
        title = sender.name.ifBlank { "分享内容" },
        summary = attachmentPreview(),
        caption = content.text.orEmpty().trim(),
        mediaUrl = media,
        mediaKind = kind,
        fileName = content.fileName.orEmpty().ifBlank { mediaLabel(kind) },
        fileSize = content.fileSize ?: 0L,
        previewUrl = preview
    )
}

internal fun Context.startShare(owner: String, message: ChatMessage) {
    val share = message.toShareContent()
    startActivity(Intent(this, ShareActivity::class.java).apply {
        putExtra("owner", owner)
        putExtra("shareTitle", share.title)
        putExtra("shareSummary", share.summary)
        putExtra("shareCaption", share.caption)
        putExtra("shareMediaUrl", share.mediaUrl)
        putExtra("shareMediaKind", share.mediaKind)
        putExtra("shareFileName", share.fileName)
        putExtra("shareFileSize", share.fileSize)
        putExtra("sharePreviewUrl", share.previewUrl)
    })
}

private enum class SharePickerKind { FRIEND, GROUP }

@Composable
internal fun ShareScreen(
    provider: ChatProvider,
    owner: String,
    content: ShareContent,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var picker by remember { mutableStateOf<SharePickerKind?>(null) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    fun shareToOtherApps() {
        if (busy || !content.shareable) return
        busy = true
        error = null
        status = "准备分享内容…"
        scope.launch {
            try {
                val intent = withContext(Dispatchers.IO) { buildExternalShareIntent(context, content) }
                context.startActivity(Intent.createChooser(intent, "分享"))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: "无法发起分享"
            } finally {
                busy = false
                status = ""
            }
        }
    }
    val currentPicker = picker
    if (currentPicker == null) {
        BackHandler(enabled = !busy) { onClose() }
    } else {
        ShareTargetPicker(
            provider = provider,
            owner = owner,
            kind = currentPicker,
            content = content,
            onBack = { picker = null },
            onSent = {
                picker = null
                onClose()
            }
        )
        return
    }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        topBar = {
            TopAppBar(
                title = { Text("分享", style = MaterialTheme.typography.headlineSmall) },
                navigationIcon = {
                    IconButton(onClick = onClose, enabled = !busy) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer
                )
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            SharePreviewCard(content)
            if (status.isNotBlank()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    LoadingIndicator(Modifier.size(18.dp))
                    Text(status, style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            error?.let { message ->
                Surface(
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(message, Modifier.padding(14.dp), style = MaterialTheme.typography.bodySmall)
                }
            }
            Text(
                "选择分享去向",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(top = 4.dp)
            )
            ShareOptionCard(
                icon = Icons.Default.Share,
                title = "分享到其他应用",
                subtitle = "通过系统分享发送到其他 App",
                enabled = !busy && content.shareable,
                onClick = { shareToOtherApps() }
            )
            ShareOptionCard(
                icon = Icons.Default.Person,
                title = "分享给旧聊好友",
                subtitle = "发送给私聊好友，支持多选",
                enabled = !busy,
                onClick = { picker = SharePickerKind.FRIEND }
            )
            ShareOptionCard(
                icon = Icons.Default.Groups,
                title = "分享到群聊",
                subtitle = "发送到已加入的群聊，支持多选",
                enabled = !busy,
                onClick = { picker = SharePickerKind.GROUP }
            )
            Text(
                "分享内容会在本机生成预览，确认分享前不会发送给其他人。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun SharePreviewCard(content: ShareContent) {
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    Surface(
        shape = MaterialTheme.shapes.extraLarge,
        color = colors.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    "分享内容",
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.primary
                )
                if (content.hasMedia) ShareKindBadge(content.mediaKind)
            }
            if (content.previewUrl.isNotBlank()) {
                AsyncImage(
                    model = ImageUtils.createImageRequest(context, content.previewUrl),
                    contentDescription = "分享内容预览",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(190.dp)
                        .clip(MaterialTheme.shapes.large)
                        .background(colors.surfaceContainerHighest)
                )
            } else if (content.hasMedia) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Surface(
                        shape = MaterialTheme.shapes.large,
                        color = colors.primaryContainer,
                        modifier = Modifier.size(64.dp)
                    ) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Icon(
                                mediaIcon(content.mediaKind),
                                contentDescription = null,
                                modifier = Modifier.size(30.dp),
                                tint = colors.onPrimaryContainer
                            )
                        }
                    }
                    Column(Modifier.weight(1f)) {
                        Text(
                            content.fileName.ifBlank { mediaLabel(content.mediaKind) },
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        val size = formatShareSize(content.fileSize)
                        Text(
                            listOf(size.takeIf { it.isNotBlank() }, "来自 ${content.title}")
                                .filterNotNull().joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
            Text(
                content.title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            val text = when {
                content.hasMedia && content.caption.isNotBlank() -> content.caption
                content.hasMedia && content.mediaKind == "image" -> "图片消息"
                content.hasMedia -> mediaLabel(content.mediaKind)
                else -> content.summary.ifBlank { content.caption.ifBlank { "（空内容）" } }
            }
            Text(
                text,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 8,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun ShareKindBadge(kind: String) {
    val colors = MaterialTheme.colorScheme
    Surface(shape = MaterialTheme.shapes.small, color = colors.secondaryContainer,
        contentColor = colors.onSecondaryContainer) {
        Text(
            mediaLabel(kind),
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold
        )
    }
}

@Composable
private fun ShareOptionCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    enabled: Boolean,
    onClick: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = MaterialTheme.shapes.extraLarge,
        color = colors.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Surface(
                shape = CircleShape,
                color = if (enabled) colors.primaryContainer else colors.surfaceContainerHighest,
                modifier = Modifier.size(46.dp)
            ) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Icon(
                        icon,
                        contentDescription = null,
                        modifier = Modifier.size(24.dp),
                        tint = if (enabled) colors.onPrimaryContainer else colors.onSurfaceVariant
                    )
                }
            }
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
            Icon(Icons.Default.ChevronRight, null, tint = colors.onSurfaceVariant)
        }
    }
}

@Composable
private fun ShareTargetPicker(
    provider: ChatProvider,
    owner: String,
    kind: SharePickerKind,
    content: ShareContent,
    onBack: () -> Unit,
    onSent: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme
    var contacts by remember { mutableStateOf<List<Contact>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    var selected by remember { mutableStateOf(setOf<String>()) }
    var sending by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf("") }
    BackHandler(enabled = !sending) { onBack() }
    LaunchedEffect(provider, owner, kind) {
        loading = true
        error = null
        try {
            contacts = provider.contacts(owner).filter {
                if (kind == SharePickerKind.FRIEND) it.chatType == 1 else it.chatType == 2
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: "无法读取会话列表"
        } finally {
            loading = false
        }
    }
    val filtered = remember(contacts, query) {
        val clean = query.trim()
        if (clean.isEmpty()) contacts else contacts.filter { it.name.contains(clean, ignoreCase = true) }
    }
    fun send() {
        if (sending || selected.isEmpty()) return
        val targets = contacts.filter { it.chatId in selected }
        if (targets.isEmpty()) return
        sending = true
        error = null
        progress = "准备分享内容…"
        scope.launch {
            try {
                val mediaUri = if (content.hasMedia) {
                    withContext(Dispatchers.IO) { prepareShareFile(context, content, content.mediaUrl) }
                } else null
                var lastChat: String? = null
                targets.forEachIndexed { index, contact ->
                    progress = "正在发送 ${index + 1}/${targets.size}…"
                    val chat = provider.resolveChat(owner, contact)
                    if (mediaUri == null) {
                        val body = content.summary.ifBlank { content.caption }
                        require(body.isNotBlank()) { "没有可分享的内容" }
                        provider.send(chat, body)
                    } else {
                        if (content.caption.isNotBlank()) provider.send(chat, content.caption)
                        provider.sendAttachment(chat, mediaUri, attachmentKind(content.mediaKind)) {}
                    }
                    lastChat = chat
                }
                Toast.makeText(context, "已发送至 ${targets.size} 个会话", Toast.LENGTH_SHORT).show()
                if (targets.size == 1) {
                    val target = targets.single()
                    val targetChat = lastChat.orEmpty()
                    if (targetChat.startsWith("$owner:")) {
                        com.yhchat.canary.ui.chat.ChatActivity.start(
                            context, owner, targetChat, target.chatType, target.name, target.avatarUrl
                        )
                    }
                }
                onSent()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: "发送失败"
                progress = ""
                sending = false
            }
        }
    }
    Scaffold(
        containerColor = colors.surfaceContainer,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        if (kind == SharePickerKind.FRIEND) "分享给好友" else "分享到群聊",
                        style = MaterialTheme.typography.headlineSmall
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack, enabled = !sending) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回")
                    }
                },
                actions = {
                    if (selected.isNotEmpty()) {
                        TextButton(onClick = { selected = emptySet() }, enabled = !sending) { Text("清空") }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = colors.surfaceContainer)
            )
        },
        bottomBar = {
            Surface(tonalElevation = 3.dp, color = colors.surfaceContainerHigh) {
                Button(
                    onClick = { send() },
                    enabled = selected.isNotEmpty() && !sending,
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 10.dp)
                        .heightIn(min = 50.dp)
                ) {
                    if (sending) {
                        LoadingIndicator(Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(
                        when {
                            sending -> progress.ifBlank { "正在发送…" }
                            selected.isEmpty() -> "选择会话"
                            else -> "发送给 ${selected.size} 个会话"
                        }
                    )
                }
            }
        }
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text(if (kind == SharePickerKind.FRIEND) "搜索好友" else "搜索群聊") },
                leadingIcon = { Icon(Icons.Default.Search, null) },
                singleLine = true,
                enabled = !sending,
                shape = MaterialTheme.shapes.extraLarge,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)
            )
            if (sending) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            error?.let { message ->
                Surface(
                    shape = MaterialTheme.shapes.large,
                    color = colors.errorContainer,
                    contentColor = colors.onErrorContainer,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)
                ) {
                    Text(message, Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall)
                }
            }
            Box(Modifier.fillMaxWidth().weight(1f)) {
                when {
                    loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        ContainedLoadingIndicator()
                    }
                    !loading && error != null && contacts.isEmpty() -> Box(
                        Modifier.fillMaxSize(), contentAlignment = Alignment.Center
                    ) {
                        Text("无法读取会话列表", style = MaterialTheme.typography.bodyMedium,
                            color = colors.onSurfaceVariant)
                    }
                    filtered.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            if (contacts.isEmpty()) {
                                if (kind == SharePickerKind.FRIEND) "暂无好友，先去添加好友吧" else "暂未加入群聊"
                            } else {
                                "没有找到匹配的会话"
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.onSurfaceVariant
                        )
                    }
                    else -> LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(filtered, key = { "${it.chatType}:${it.chatId}" }) { contact ->
                            val checked = contact.chatId in selected
                            Surface(
                                onClick = {
                                    if (!sending) {
                                        selected = if (checked) selected - contact.chatId else selected + contact.chatId
                                    }
                                },
                                enabled = !sending,
                                shape = MaterialTheme.shapes.large,
                                color = if (checked) colors.secondaryContainer else colors.surfaceContainerLow,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Checkbox(checked = checked, onCheckedChange = null, enabled = !sending)
                                    ShareAvatar(
                                        contact.avatarUrl,
                                        contact.name,
                                        if (kind == SharePickerKind.FRIEND) Icons.Default.Person else Icons.Default.Groups
                                    )
                                    Text(
                                        contact.name,
                                        modifier = Modifier.weight(1f),
                                        style = MaterialTheme.typography.titleMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ShareAvatar(url: String, name: String, fallback: ImageVector) {
    val colors = MaterialTheme.colorScheme
    Surface(shape = CircleShape, color = colors.secondaryContainer, modifier = Modifier.size(38.dp)) {
        if (url.isBlank()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Icon(fallback, name, Modifier.size(20.dp), tint = colors.onSecondaryContainer)
            }
        } else {
            AsyncImage(
                model = ImageUtils.createAvatarImageRequest(LocalContext.current, url),
                contentDescription = name,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop
            )
        }
    }
}

private fun buildExternalShareIntent(context: Context, content: ShareContent): Intent {
    val uri = if (content.hasMedia) prepareShareFile(context, content, content.mediaUrl) else null
    val text = if (uri != null) content.caption else content.summary.ifBlank { content.caption }
    require(uri != null || text.isNotBlank()) { "此消息没有可分享内容" }
    return Intent(Intent.ACTION_SEND).apply {
        if (uri != null) {
            type = when (content.mediaKind) {
                "image" -> "image/*"
                "video" -> "video/*"
                "audio" -> "audio/*"
                else -> context.contentResolver.getType(uri) ?: "*/*"
            }
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri(content.fileName.ifBlank { "分享内容" }, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } else {
            type = "text/plain"
        }
        if (text.isNotBlank()) putExtra(Intent.EXTRA_TEXT, text)
        if (content.title.isNotBlank()) putExtra(Intent.EXTRA_SUBJECT, content.title)
    }
}

private fun prepareShareFile(context: Context, content: ShareContent, url: String): Uri {
    val limit = when (content.mediaKind) {
        "video" -> 25L * 1024 * 1024
        else -> 100L * 1024 * 1024
    }
    val asset = MediaCache.current().load(url, limit)
    val directory = File(context.cacheDir, "viewer-share").apply { mkdirs() }
    val mime = asset.mime?.takeIf { it.isNotBlank() } ?: when (content.mediaKind) {
        "image" -> "image/*"
        "video" -> "video/*"
        "audio" -> "audio/*"
        else -> "*/*"
    }
    val extension = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)
        ?: when (content.mediaKind) {
            "image" -> "img"
            "video" -> "mp4"
            "audio" -> "m4a"
            else -> content.fileName.substringAfterLast('.', "").takeIf { it.isNotBlank() } ?: "bin"
        }
    val target = File(directory, "share_${System.currentTimeMillis()}.$extension")
    asset.file.inputStream().use { input ->
        target.outputStream().use { output -> input.copyTo(output) }
    }
    return FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", target)
}

private fun attachmentKind(kind: String): AttachmentKind = when (kind) {
    "image" -> AttachmentKind.IMAGE
    "video" -> AttachmentKind.VIDEO
    "audio" -> AttachmentKind.VOICE
    else -> AttachmentKind.FILE
}

private fun mediaLabel(kind: String): String = when (kind) {
    "image" -> "图片"
    "video" -> "视频"
    "audio" -> "语音"
    "file" -> "文件"
    else -> "内容"
}

private fun mediaIcon(kind: String): ImageVector = when (kind) {
    "image" -> Icons.Default.Image
    "video" -> Icons.Default.PlayCircle
    "audio" -> Icons.Default.Mic
    else -> Icons.Default.AttachFile
}

private fun formatShareSize(bytes: Long): String {
    if (bytes <= 0L) return ""
    return when {
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
        else -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
    }
}
