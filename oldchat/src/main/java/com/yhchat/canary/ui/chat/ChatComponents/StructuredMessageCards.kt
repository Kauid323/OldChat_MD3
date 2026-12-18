package com.yhchat.canary.ui.chat.ChatComponents

import android.content.Context
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.CardGiftcard
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.yhchat.canary.data.model.ChatMessage
import com.yhchat.oldchat.MiniAppMessageActivity
import com.yhchat.oldchat.RedPacketActivity
import com.yhchat.oldchat.ContactCardActivity
import com.yhchat.oldchat.api.ContactCard
import com.yhchat.oldchat.api.MiniAppCard
import com.yhchat.oldchat.api.RedPacketCard
import com.yhchat.oldchat.destination

private fun ChatMessage.owner() = chatId?.substringBeforeLast(':')?.takeIf { it.isNotBlank() }
private fun Context.openCard(action: () -> Unit, onError: (String) -> Unit) {
    try { action() } catch (e: Exception) { onError(e.message ?: "无法打开消息详情") }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ContactMessageCard(message: ChatMessage, card: ContactCard, onLongClick: () -> Unit, onError: (String) -> Unit) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    Surface(shape = RoundedCornerShape(20.dp), color = colors.surfaceContainerHigh, contentColor = colors.onSurface,
        modifier = Modifier.widthIn(min = 184.dp, max = 236.dp).combinedClickable(onLongClick = onLongClick, onClick = {
            context.openCard({
                val owner = message.owner() ?: error("缺少消息账号信息")
                context.startActivity(context.destination<ContactCardActivity>(owner).putExtra("card", card.body()))
            }, onError)
        })) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Surface(shape = RoundedCornerShape(14.dp), color = colors.secondaryContainer, modifier = Modifier.size(44.dp)) {
                    val image = card.avatar.remoteImage()
                    Box(contentAlignment = Alignment.Center) {
                        Icon(if (card.isGroup) Icons.Default.Groups else Icons.Default.Person, null, tint = colors.onSecondaryContainer)
                        if (image != null) AsyncImage(image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    }
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(card.displayName, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(card.description, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            HorizontalDivider(color = colors.outlineVariant)
            Text(card.label, style = MaterialTheme.typography.labelSmall, color = colors.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun RedPacketMessageCard(message: ChatMessage, packet: RedPacketCard, onLongClick: () -> Unit, onError: (String) -> Unit) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    Surface(shape = RoundedCornerShape(20.dp), color = colors.tertiaryContainer, contentColor = colors.onTertiaryContainer,
        modifier = Modifier.widthIn(min = 184.dp, max = 236.dp).combinedClickable(onLongClick = onLongClick, onClick = {
            context.openCard({
                val owner = message.owner() ?: error("缺少消息账号信息")
                context.startActivity(context.destination<RedPacketActivity>(owner).putExtra("packet_id", packet.packetId))
            }, onError)
        })) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Surface(shape = RoundedCornerShape(12.dp), color = colors.tertiary, contentColor = colors.onTertiary) {
                    Icon(Icons.Default.CardGiftcard, null, Modifier.padding(10.dp).size(22.dp))
                }
                Text(packet.title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            HorizontalDivider(color = colors.onTertiaryContainer.copy(alpha = .15f))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("旧聊红包", style = MaterialTheme.typography.labelSmall)
                Text("查看详情 ›", style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

/** Message artwork is remote content; local paths and executable URI schemes are never loaded. */
private fun String.remoteImage(): String? = takeIf {
    val uri = android.net.Uri.parse(it)
    uri.scheme in listOf("http", "https") && !uri.host.isNullOrBlank()
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun MiniAppMessageCard(message: ChatMessage, app: MiniAppCard, onLongClick: () -> Unit, onError: (String) -> Unit) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    Surface(shape = RoundedCornerShape(20.dp), color = colors.surfaceContainerHigh, contentColor = colors.onSurface,
        modifier = Modifier.widthIn(min = 184.dp, max = 236.dp).combinedClickable(onLongClick = onLongClick, onClick = {
            context.openCard({
                val owner = message.owner() ?: error("缺少消息账号信息")
                val launch = app.launch(message.chatType ?: 1, message.chatId.orEmpty().substringAfterLast(':'),
                    message.sender.chatId.substringAfterLast(':'))
                context.startActivity(context.destination<MiniAppMessageActivity>(owner)
                    .putExtra("app_id", app.appId).putExtra("version", app.version)
                    .putExtra("name", app.name).putExtra("launch", launch.toString()))
            }, onError)
        })) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Surface(shape = RoundedCornerShape(10.dp), color = colors.secondaryContainer, modifier = Modifier.size(28.dp)) {
                    val icon = app.icon.remoteImage()
                    if (icon != null) AsyncImage(icon, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    else Box(contentAlignment = Alignment.Center) { Icon(Icons.Default.Apps, null, Modifier.size(20.dp), tint = colors.onSecondaryContainer) }
                }
                Text(app.name.ifBlank { "小程序" }, Modifier.weight(1f), style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text(app.displayTitle, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (app.description.isNotBlank()) Text(app.description, style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            app.image.remoteImage()?.let { image ->
                Surface(shape = RoundedCornerShape(12.dp)) {
                    AsyncImage(image, "小程序封面", Modifier.fillMaxWidth().height(92.dp), contentScale = ContentScale.Crop)
                }
            }
            HorizontalDivider(color = colors.outlineVariant)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("小程序", style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                Text("打开 ›", style = MaterialTheme.typography.labelSmall, color = colors.primary)
            }
        }
    }
}
