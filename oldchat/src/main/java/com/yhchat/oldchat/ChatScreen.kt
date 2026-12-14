@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package com.yhchat.oldchat

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import coil.compose.AsyncImage
import com.yhchat.canary.data.model.ChatMessage
import com.yhchat.canary.messaging.*
import com.yhchat.oldchat.api.ResolveChatPeer
import com.yhchat.oldchat.api.TitleLabel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun ChatScreen(provider: ChatProvider, account: String, chat: String, type: Int, title: String,
    onBack: () -> Unit, onGroup: () -> Unit, onUser: (Long) -> Unit) {
    val scope = rememberCoroutineScope()
    val owner = LocalLifecycleOwner.current
    val access = remember(chat) { provider.access(chat) }
    val list = rememberLazyListState()
    val clipboard = LocalClipboardManager.current
    var messages by remember { mutableStateOf(emptyList<ChatMessage>()) }
    var text by rememberSaveable(chat) { mutableStateOf("") }
    var quote by remember { mutableStateOf<ChatMessage?>(null) }
    var selected by remember { mutableStateOf<ChatMessage?>(null) }
    var image by remember { mutableStateOf<String?>(null) }
    var attachments by remember { mutableStateOf(false) }
    var pendingKind by rememberSaveable { mutableStateOf(AttachmentKind.FILE) }
    var resolving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var more by remember { mutableStateOf(true) }
    var reload by remember { mutableIntStateOf(0) }
    var read by remember { mutableLongStateOf(0L) }
    LaunchedEffect(owner, chat, reload) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            provider.updates(chat).collect {
                try {
                    val page = provider.history(chat, type, null)
                    messages = (page + messages).distinctBy { it.msgId }.sortedByDescending { it.msgSeq }
                    val top = messages.firstOrNull()?.msgSeq ?: 0L
                    if (top > read) { provider.markRead(chat, top); read = top }
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { error = e.message ?: "加载消息失败" }
            }
        }
    }
    fun runAction(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = e.message ?: "操作失败" }
            finally { busy = false }
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) runAction { provider.sendAttachment(chat, uri, pendingKind) { }; reload++ }
    }
    val details: () -> Unit = { if (type == 2) onGroup() else resolving = true }
    if (resolving) ResolveChatPeer(access, chat.substringAfterLast(':').toLong(), { resolving = false }, onUser)
    image?.let { OldImageViewer(listOf(it), 0) { image = null } }
    Scaffold(topBar = {
        TopAppBar(title = { Text(title, Modifier.clickable(onClick = details), maxLines = 1, overflow = TextOverflow.Ellipsis) },
            navigationIcon = { IconButton(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") } },
            actions = { IconButton(details) { Icon(Icons.Default.Info, "详情") } })
    }, bottomBar = {
        Column {
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            error?.let { TextButton({ error = null; reload++ }) { Text("$it · 点击刷新", color = MaterialTheme.colorScheme.error) } }
            quote?.let { QuotedMessageBar("${it.sender.name}：${it.attachmentPreview()}", { quote = null }) }
            Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton({ attachments = true }, enabled = !busy) { Icon(Icons.Default.Add, "附件") }
                DropdownMenu(attachments, { attachments = false }) {
                    listOf(AttachmentKind.IMAGE to "图片", AttachmentKind.VIDEO to "视频", AttachmentKind.VOICE to "语音", AttachmentKind.FILE to "文件").forEach { (kind, name) ->
                        DropdownMenuItem({ Text(name) }, {
                            pendingKind = kind
                            attachments = false
                            picker.launch(when (kind) {
                                AttachmentKind.IMAGE -> "image/*"
                                AttachmentKind.VIDEO -> "video/*"
                                AttachmentKind.VOICE -> "audio/*"
                                AttachmentKind.FILE -> "*/*"
                            })
                        })
                    }
                }
                OutlinedTextField(text, { text = it }, Modifier.weight(1f), maxLines = 5, placeholder = { Text("输入消息") })
                IconButton(onClick = {
                    val body = text
                    val reply = quote
                    runAction {
                        provider.send(chat, body, reply)
                        if (body == text && reply == quote) { text = ""; quote = null }
                        reload++
                        list.scrollToItem(0)
                    }
                }, enabled = text.isNotBlank() && !busy) { Icon(Icons.AutoMirrored.Filled.Send, "发送") }
            }
        }
    }) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            LazyColumn(Modifier.fillMaxSize(), state = list, reverseLayout = true, contentPadding = PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(messages, key = { it.msgId }) { msg ->
                    MessageItem(msg, msg.sender.chatId == account, onUser, { selected = msg }, { image = it }, { error = it })
                }
                if (more && messages.isNotEmpty()) item {
                    TextButton(enabled = !busy, onClick = {
                        val before = messages.last().msgId
                        runAction {
                            val older = provider.history(chat, type, before)
                            more = older.isNotEmpty()
                            messages = (messages + older).distinctBy { it.msgId }
                        }
                    }) { Text("加载更早消息") }
                }
            }
            ScrollToBottomButton(list.firstVisibleItemIndex > 1, { scope.launch { list.animateScrollToItem(0) } },
                Modifier.align(Alignment.BottomEnd).padding(16.dp))
        }
    }
    selected?.let { msg ->
        ModalBottomSheet({ selected = null }) {
            TextButton({ clipboard.setText(AnnotatedString(msg.attachmentPreview())); selected = null }) { Text("复制") }
            TextButton({ quote = msg; selected = null }) { Text("引用") }
            if (msg.sender.chatId == account) TextButton({
                selected = null
                runAction { provider.recall(chat, msg); messages = messages.filterNot { it.msgId == msg.msgId }; reload++ }
            }) { Text("撤回", color = MaterialTheme.colorScheme.error) }
        }
    }
}

@Composable
private fun MessageItem(msg: ChatMessage, mine: Boolean, onUser: (Long) -> Unit, menu: () -> Unit,
    onImage: (String) -> Unit, onError: (String) -> Unit) {
    val uri = LocalUriHandler.current
    val sender = msg.sender
    val content = msg.content
    val avatar: @Composable () -> Unit = {
        AsyncImage(sender.avatarUrl, sender.name, Modifier.size(40.dp).clip(CircleShape).clickable {
            sender.chatId.substringAfterLast(':').toLongOrNull()?.let(onUser)
        }, contentScale = ContentScale.Crop)
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, if (mine) Alignment.End else Alignment.Start)) {
        if (!mine) avatar()
        Column(Modifier.weight(1f, fill = false), horizontalAlignment = if (mine) Alignment.End else Alignment.Start) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(sender.name, Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelMedium)
                sender.tag.orEmpty().forEach { TitleLabel(it.text, it.color) }
            }
            val url = content.audioUrl ?: content.videoUrl ?: content.fileUrl
            Surface(Modifier.combinedClickable(onLongClick = menu, onClick = {
                when {
                    msg.msgDeleteTime != null -> Unit
                    content.imageUrl != null -> onImage(content.imageUrl)
                    url != null -> runCatching { uri.openUri(url) }.onFailure { onError("没有可打开此附件的应用") }
                    else -> menu()
                }
            }), shape = MaterialTheme.shapes.medium,
                color = if (mine) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant) {
                Column(Modifier.padding(10.dp)) {
                    if (msg.msgDeleteTime != null) Text("消息已撤回") else {
                        content.quoteMsgText?.let { Text(it, maxLines = 2, style = MaterialTheme.typography.labelSmall) }
                        if (content.imageUrl != null) AsyncImage(content.imageUrl, "图片", Modifier.sizeIn(maxWidth = 220.dp, maxHeight = 260.dp))
                        else Text(msg.attachmentPreview())
                    }
                }
            }
            Text(remember(msg.sendTime) { formatTimestamp(msg.sendTime) }, style = MaterialTheme.typography.labelSmall)
        }
        if (mine) avatar()
    }
}
