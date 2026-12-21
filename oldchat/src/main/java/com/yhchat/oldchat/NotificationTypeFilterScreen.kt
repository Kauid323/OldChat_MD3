@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package com.yhchat.oldchat

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.yhchat.canary.messaging.notifications.ChatNotifications
import com.yhchat.canary.ui.components.rememberBooleanPreference
import com.yhchat.canary.ui.components.rememberSharedPreferences
import com.yhchat.oldchat.api.SettingsGroup

private data class NotificationTypeRow(val key: String, val icon: ImageVector, val title: String, val subtitle: String)

private val notificationTypeRows = listOf(
    NotificationTypeRow(ChatNotifications.TYPE_TEXT, Icons.Default.Chat, "普通消息", "只含文字内容的聊天消息"),
    NotificationTypeRow(ChatNotifications.TYPE_IMAGE, Icons.Default.Image, "图片消息", "对方发来的图片"),
    NotificationTypeRow(ChatNotifications.TYPE_STICKER, Icons.Default.EmojiEmotions, "表情消息", "表情包 / 贴纸类消息"),
    NotificationTypeRow(ChatNotifications.TYPE_RED_PACKET, Icons.Default.Redeem, "红包消息", "群聊或私聊中的红包"),
    NotificationTypeRow(ChatNotifications.TYPE_MINIAPP, Icons.Default.Apps, "小程序消息", "小程序分享卡片"),
    NotificationTypeRow(ChatNotifications.TYPE_VIDEO, Icons.Default.Videocam, "视频消息", "对方发来的视频"),
    NotificationTypeRow(ChatNotifications.TYPE_MENTION, Icons.Default.AlternateEmail, "@我的消息", "有人在消息中 @ 你；开启后优先于其他开关始终提醒"),
    NotificationTypeRow(ChatNotifications.TYPE_MERGE, Icons.Default.Forward, "合并转发消息", "转发的聊天记录合集")
)

@Composable
internal fun NotificationTypeFilterScreen(onBack: () -> Unit) {
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    rememberCoroutineScope()
    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        topBar = {
            LargeTopAppBar(
                title = { Text("通知消息类型", fontWeight = FontWeight.SemiBold) },
                navigationIcon = { IconButton(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") } },
                scrollBehavior = scroll,
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
                    scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer
                )
            )
        }
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(bottom = 28.dp)) {
            item {
                Text(
                    "关闭某一类型后，对应消息仍会正常收到并计入未读，只是不会弹出通知。",
                    Modifier.padding(horizontal = 24.dp, vertical = 12.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            item {
                SettingsGroup(items = notificationTypeRows.map<NotificationTypeRow, @Composable () -> Unit> { row ->
                    { NotificationTypeSwitchRow(row) }
                })
            }
        }
    }
}

@Composable
private fun NotificationTypeSwitchRow(row: NotificationTypeRow) {
    val prefs = rememberSharedPreferences(ChatNotifications.PREFERENCES)
    val value by rememberBooleanPreference(ChatNotifications.PREFERENCES, row.key, true)
    SettingsSwitchItem(row.icon, row.title, row.subtitle, value, { prefs.edit().putBoolean(row.key, it).apply() })
}
