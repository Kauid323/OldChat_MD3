package com.yhchat.canary.ui.chat.ChatComponents

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AddCircle
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.CheckBox
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.FormatQuote
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.yhchat.canary.data.model.ChatMessage
import com.yhchat.canary.ui.components.rememberBooleanPreference
/** 气泡锚定的消息下拉菜单；子菜单在同一浮层内展开，返回时先收起子菜单。 */
@Composable
fun MessageContextMenu(
    message: ChatMessage,
    showRecall: Boolean,
    onDismiss: () -> Unit,
    onCopyAll: () -> Unit,
    onFreeCopy: () -> Unit,
    onQuote: (() -> Unit)?,
    onForward: (() -> Unit)?,
    onRecall: () -> Unit,
    onEdit: (() -> Unit)? = null,
    onAddExpression: (() -> Unit)? = null,
    onBlockUser: (() -> Unit)? = null,
    onSaveAudio: (() -> Unit)? = null,
    onAddToPlaylist: (() -> Unit)? = null,
    onSpeechToText: (() -> Unit)? = null,
    onPlusOne: (() -> Unit)? = null,
    onFavorite: (() -> Unit)? = null,
    onMultiSelect: (() -> Unit)? = null,
    onOpenInInternalBrowser: (() -> Unit)? = null,
    onExternalShare: (() -> Unit)? = null,
    onReport: (() -> Unit)? = null,
    onReportMiniApp: (() -> Unit)? = null,
    expanded: Boolean = true
) {
    val showAllMenuItems by rememberBooleanPreference(
        preferencesName = "chat_settings",
        key = "show_all_message_menu_items",
        defaultValue = false
    )
    var openedSection by remember(message.msgId, expanded, showAllMenuItems) { mutableStateOf<String?>(null) }
    val primary = MaterialTheme.colorScheme.primary
    val error = MaterialTheme.colorScheme.error
    val items = buildList {
        onQuote?.let { add(MessageMenuEntry("引用", Icons.Default.FormatQuote, it)) }
        onForward?.let { add(MessageMenuEntry("转发", Icons.AutoMirrored.Filled.Send, it)) }
        onReport?.let { add(MessageMenuEntry("举报消息", Icons.Default.Flag, it, error)) }
        onReportMiniApp?.let { add(MessageMenuEntry("举报小程序", Icons.Default.Flag, it, error)) }
        add(
            MessageMenuEntry(
                label = "复制与分享",
                icon = Icons.Default.ContentCopy,
                children = buildList {
                    add(MessageMenuEntry("复制全部", Icons.Default.ContentCopy, onCopyAll))
                    if (message.contentType in listOf(1, 3, 8, 14)) {
                        add(MessageMenuEntry("自由复制", Icons.Default.ContentPaste, onFreeCopy))
                    }
                    onExternalShare?.let { add(MessageMenuEntry("外部分享", Icons.Default.Share, it)) }
                }
            )
        )
        val managementActions = buildList {
            onPlusOne?.let { add(MessageMenuEntry("+1", Icons.Default.AddCircle, it, primary)) }
            onFavorite?.let { add(MessageMenuEntry("收藏", Icons.Default.Star, it)) }
            onMultiSelect?.let { add(MessageMenuEntry("多选", Icons.Default.CheckBox, it)) }
            if (message.contentType in listOf(1, 3, 8, 14)) {
                onEdit?.let { add(MessageMenuEntry("编辑", Icons.Default.Edit, it)) }
            }
            if (showRecall) add(MessageMenuEntry("撤回消息", Icons.Default.Delete, onRecall, error))
        }
        if (managementActions.isNotEmpty()) {
            add(MessageMenuEntry("消息管理", Icons.Default.MoreHoriz, children = managementActions))
        }
        val contentActions = buildList {
            if (message.contentType == 8) {
                onOpenInInternalBrowser?.let {
                    add(MessageMenuEntry("在内置浏览器中打开", Icons.Default.Language, it))
                }
            }
            if (message.contentType == 7) {
                onAddExpression?.let { add(MessageMenuEntry("添加表情", Icons.Default.AddCircle, it)) }
            }
            onBlockUser?.let { add(MessageMenuEntry("屏蔽用户", Icons.Default.Block, it, error)) }
        }
        if (contentActions.isNotEmpty()) {
            add(MessageMenuEntry("内容与用户", Icons.Default.MoreHoriz, children = contentActions))
        }
        if (message.contentType == 11) {
            val audioActions = buildList {
                onSaveAudio?.let { add(MessageMenuEntry("保存语音", Icons.Default.Download, it)) }
                onAddToPlaylist?.let { add(MessageMenuEntry("加入播放列表", Icons.AutoMirrored.Filled.QueueMusic, it)) }
                onSpeechToText?.let { add(MessageMenuEntry("语音转文字", Icons.Default.Edit, it)) }
            }
            if (audioActions.isNotEmpty()) {
                add(MessageMenuEntry("语音操作", Icons.AutoMirrored.Filled.QueueMusic, children = audioActions))
            }
        }
    }
    val visibleItems = if (showAllMenuItems) {
        items.flatMap { entry -> entry.children.ifEmpty { listOf(entry) } }
    } else {
        items
    }
    val section = visibleItems.firstOrNull { it.label == openedSection }

    DropdownMenu(
        expanded = expanded,
        onDismissRequest = {
            if (openedSection != null) openedSection = null else onDismiss()
        },
        shape = RoundedCornerShape(20.dp)
    ) {
        Column(
            modifier = Modifier
                .widthIn(min = 224.dp, max = 280.dp)
                .animateContentSize(tween(180))
        ) {
            if (section != null) {
                DropdownMenuItem(
                    text = { Text(section.label, style = MaterialTheme.typography.titleSmall) },
                    leadingIcon = {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回上一级")
                    },
                    onClick = { openedSection = null }
                )
                HorizontalDivider()
            }
            (section?.children ?: visibleItems).forEach { entry ->
                val tint = entry.tint ?: MaterialTheme.colorScheme.onSurface
                DropdownMenuItem(
                    text = { Text(entry.label, color = tint) },
                    leadingIcon = { Icon(entry.icon, contentDescription = null, tint = tint) },
                    trailingIcon = if (entry.children.isNotEmpty()) {
                        {
                            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "展开子菜单")
                        }
                    } else null,
                    onClick = {
                        if (entry.children.isNotEmpty()) {
                            openedSection = entry.label
                        } else {
                            onDismiss()
                            entry.action?.invoke()
                        }
                    }
                )
            }
        }
    }
}

private data class MessageMenuEntry(
    val label: String,
    val icon: ImageVector,
    val action: (() -> Unit)? = null,
    val tint: Color? = null,
    val children: List<MessageMenuEntry> = emptyList()
)
