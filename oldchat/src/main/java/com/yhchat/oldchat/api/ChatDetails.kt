package com.yhchat.oldchat.api

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.CancellationException
import java.text.DateFormat
import java.util.Date

@Composable
fun ResolveChatPeer(access: OldAccess, chat: Long, close: () -> Unit, openUser: (Long) -> Unit) {
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface {
            var error by remember { mutableStateOf<String?>(null) }
            LaunchedEffect(access, chat) {
                try {
                    val id = access.run { api, session ->
                        session.friendSnapshot?.second?.firstOrNull { it.chatId == chat }?.id
                            ?: api.dialogs(session).firstOrNull { it.id == chat && !it.group }?.peer?.takeIf { it > 0 }
                            ?: api.dialogFriends(session).firstOrNull { it.chatId == chat }?.id
                            ?: api.history(session, chat).firstOrNull { it.senderId > 0 && it.senderId != session.userId }?.senderId
                            ?: error("没有找到该会话的用户")
                    }
                    openUser(id)
                    close()
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { error = e.message ?: "加载用户失败" }
            }
            Column(Modifier.padding(24.dp)) {
                TextButton(onClick = close) { Text("返回") }
                if (error == null) CircularProgressIndicator() else Text(error.orEmpty())
            }
        }
    }
}

@Composable
fun TitleLabel(title: String, raw: String) {
    if (title.isBlank()) return
    val color = remember(raw) { raw.removePrefix("#").takeIf { it.length == 6 }?.toIntOrNull(16)?.let { Color(it or 0xff000000.toInt()) } }
        ?: MaterialTheme.colorScheme.primary
    Surface(shape = MaterialTheme.shapes.small, color = color.copy(alpha = .15f)) {
        Text(title, Modifier.padding(horizontal = 6.dp, vertical = 2.dp), color = color, style = MaterialTheme.typography.labelMedium)
    }
}
