package com.yhchat.canary.ui.chat.ChatComponents
import com.yhchat.canary.ui.components.imageViewerThumbnail
import com.yhchat.oldchat.destination
import com.yhchat.oldchat.ForwardDetailActivity

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.util.Patterns
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BrokenImage
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.yhchat.canary.data.model.ChatMessage
import com.yhchat.canary.data.model.MessageContent
import com.yhchat.canary.ui.chat.buildStableMessageIdentity
import com.yhchat.canary.ui.chat.chatBubbleContentColor
import com.yhchat.canary.ui.chat.chatBubbleLinkColor
import com.yhchat.canary.ui.chat.media.VoiceTrack
import com.yhchat.canary.ui.components.MessageSelectionContainer
import com.yhchat.oldchat.home.ImageUtils

// A refreshed signed URL must still control the same message in the playback queue.
internal fun ChatMessage.voiceTrack(audioUrl: String, durationSeconds: Long) = VoiceTrack(
    chatId = chatId.orEmpty(),
    messageId = msgId.ifBlank { buildStableMessageIdentity(this) },
    url = audioUrl,
    title = sender.name.trim().take(64).let { if (it.isEmpty()) "语音消息" else "${it}的语音" },
    durationMs = durationSeconds.coerceIn(0L, Long.MAX_VALUE / 1000L) * 1000L,
    chatType = chatType ?: 1
)

/** OldChat supplies resolved attachment URLs separately from the message body. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun MessageContentView(
    message: ChatMessage,
    content: MessageContent = message.content,
    contentType: Int = message.contentType,
    isMyMessage: Boolean,
    modifier: Modifier = Modifier,
    enableHardware: Boolean = true,
    onImageClick: (String) -> Unit = {},
    onLongClick: () -> Unit = {},
    onQuoteMessageClick: (String) -> Unit = {},
    onQuote: (String, String) -> Unit = { _, _ -> },
    onRecall: (String) -> Unit = {},
    onPlusOne: (ChatMessage) -> Unit = {},
    onError: (String) -> Unit = {},
    openNested: (() -> Unit)? = null
) {
    val textColor = chatBubbleContentColor(isMyMessage)
    if (message.msgDeleteTime != null) {
        Text("消息已撤回", modifier, color = textColor, style = MaterialTheme.typography.bodyMedium)
        return
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        when {
            content.redPacket != null -> RedPacketMessageCard(message, content.redPacket, onLongClick, onError)
            content.miniApp != null -> MiniAppMessageCard(message, content.miniApp, onLongClick, onError)
            content.contactCard != null -> ContactMessageCard(message, content.contactCard, onLongClick, onError)
            content.forward != null -> {
                val record = content.forward
                val context = LocalContext.current
                val open: () -> Unit = openNested ?: {
                    message.chatId?.let { key ->
                        context.startActivity(context.destination<ForwardDetailActivity>(key.substringBeforeLast(':'))
                            .putExtra("chat", key.substringAfterLast(':').toLong()).putExtra("seq", message.msgSeq ?: 0L)
                            .putExtra("type", message.chatType ?: 1))
                    }
                }
                Column(Modifier.widthIn(min = 148.dp, max = 272.dp).combinedClickable(onClick = open, onLongClick = onLongClick),
                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(record.title, color = textColor, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    record.lines.take(3).forEach { (_, row) ->
                        Text("${row.name}：${row.displayText}", style = MaterialTheme.typography.bodySmall, color = textColor.copy(alpha = .8f),
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    androidx.compose.material3.HorizontalDivider(color = textColor.copy(alpha = .2f))
                    Text("查看 ${record.lines.size} 条聊天记录  ›", color = textColor, style = MaterialTheme.typography.labelMedium)
                }
            }
            contentType == 2 && !content.imageUrl.isNullOrBlank() -> {
                ImageMessageThumbnail(
                    content.imageUrl, enableHardware, onImageClick, onLongClick,
                    Modifier.size(70.dp, 120.dp)
                )
                content.text?.takeIf { it.isNotBlank() }?.let {
                    Text(it, color = textColor, style = MaterialTheme.typography.bodyMedium)
                }
            }
            contentType == 4 && !content.fileUrl.isNullOrBlank() -> FileMessageView(
                message.msgId, content.fileUrl, content.fileName.orEmpty().ifBlank { "文件" },
                content.fileSize, textColor, onLongClick, onError
            )
            contentType == 10 && !content.videoUrl.isNullOrBlank() -> VideoMessageView(
                content.videoUrl, content.audioTime ?: 0L, textColor, onLongClick, onError, content.videoThumb, content.width, content.height
            )
            contentType == 11 && !content.audioUrl.isNullOrBlank() -> AudioMessageView(
                message.voiceTrack(content.audioUrl, content.audioTime ?: 0L), textColor, onLongClick, onError
            )
            else -> {
                val context = LocalContext.current
                val text = content.text?.takeIf { it.isNotBlank() } ?: "[暂时无法显示此消息]"
                MessageSelectionContainer(
                    onCopyAll = {
                        context.getSystemService(ClipboardManager::class.java)
                            ?.setPrimaryClip(ClipData.newPlainText("message", text))
                    },
                    onQuote = if (contentType == 1) ({ onQuote(message.msgId, text) }) else null,
                    onDelete = if (isMyMessage) ({ onRecall(message.msgId) }) else null,
                    onPlusOne = if (contentType == 1) ({ onPlusOne(message) }) else null,
                    onExternalShare = { selected ->
                        val share = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, selected?.takeIf { it.isNotBlank() } ?: text)
                        }
                        runCatching { context.startActivity(Intent.createChooser(share, "分享消息")) }
                            .onFailure { onError("没有可分享文字的应用") }
                    }
                ) {
                    MessageText(text, textColor, chatBubbleLinkColor(isMyMessage), onError)
                }
            }
        }
        if (content.quoteMsgText != null || !message.quoteMsgId.isNullOrBlank()) {
            QuotePreview(content, message.quoteMsgId, isMyMessage, textColor, enableHardware,
                onImageClick, onQuoteMessageClick)
        }
    }
}

@Composable
private fun MessageText(text: String, textColor: Color, linkColor: Color, onError: (String) -> Unit) {
    val handler = LocalUriHandler.current
    val annotated = remember(text, linkColor, handler, onError) {
        buildAnnotatedString {
            append(text)
            val matches = Patterns.WEB_URL.matcher(text)
            val styles = TextLinkStyles(style = SpanStyle(color = linkColor))
            while (matches.find()) {
                if (matches.start() > 0 && text[matches.start() - 1] == '@') continue
                val match = matches.group()
                val url = when {
                    match.startsWith("https://", true) || match.startsWith("http://", true) -> match
                    "://" in match -> continue
                    else -> "https://$match"
                }
                val link = LinkAnnotation.Url(url, styles) {
                    runCatching { handler.openUri(url) }.onFailure { onError("无法打开链接") }
                }
                addLink(link, matches.start(), matches.end())
            }
        }
    }
    Text(annotated, color = textColor, style = MaterialTheme.typography.bodyMedium)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ImageMessageThumbnail(
    url: String, enableHardware: Boolean, onImageClick: (String) -> Unit, onLongClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val request = remember(context, url, enableHardware) {
        ImageUtils.createImageRequest(context, url, enableHardware)
    }
    var failed by remember(request) { mutableStateOf(false) }
    Box(
        modifier.imageViewerThumbnail(url).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceVariant)
            .combinedClickable(onClick = { onImageClick(url) }, onLongClick = onLongClick),
        contentAlignment = Alignment.Center
    ) {
        AsyncImage(
            model = request, contentDescription = "图片", modifier = Modifier.matchParentSize(),
            contentScale = ContentScale.Crop, onError = { failed = true }, onSuccess = { failed = false }
        )
        if (failed) Icon(Icons.Default.BrokenImage, "缩略图不可用", tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun QuotePreview(
    content: MessageContent, quoteId: String?, isMyMessage: Boolean, textColor: Color,
    enableHardware: Boolean, onImageClick: (String) -> Unit, onQuoteMessageClick: (String) -> Unit
) {
    val shape = remember(isMyMessage) {
        RoundedCornerShape(
            topStart = if (isMyMessage) 16.dp else 4.dp,
            topEnd = if (isMyMessage) 4.dp else 16.dp,
            bottomStart = 16.dp, bottomEnd = 16.dp
        )
    }
    val navigate: () -> Unit = { if (!quoteId.isNullOrBlank()) onQuoteMessageClick(quoteId) }
    Surface(
        modifier = Modifier.widthIn(max = 280.dp).clip(shape).combinedClickable(
            enabled = !quoteId.isNullOrBlank(), onClick = navigate, onLongClick = navigate
        ),
        color = textColor.copy(alpha = 0.1f), shape = shape
    ) {
        Row(Modifier.padding(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            when {
                !content.quoteVideoUrl.isNullOrBlank() -> Box(
                    Modifier.size(48.dp).background(textColor.copy(alpha = 0.2f), RoundedCornerShape(6.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Default.PlayArrow, "引用视频", tint = textColor)
                    content.quoteVideoTime?.takeIf { it > 0 }?.let {
                        Text(formatAudioDuration(it / 1000), Modifier.align(Alignment.BottomEnd),
                            style = MaterialTheme.typography.labelSmall, color = textColor)
                    }
                }
                !content.quoteImageUrl.isNullOrBlank() -> ImageMessageThumbnail(
                    content.quoteImageUrl, enableHardware, onImageClick, navigate, Modifier.size(48.dp)
                )
            }
            Column(Modifier.widthIn(max = 240.dp)) {
                Text(content.quoteMsgText.orEmpty().ifBlank { "[引用消息]" }, color = textColor.copy(alpha = 0.8f),
                    style = MaterialTheme.typography.labelMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (!quoteId.isNullOrBlank()) Text("点击跳转", color = textColor.copy(alpha = 0.5f),
                    style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}
