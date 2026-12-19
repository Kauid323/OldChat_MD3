package com.yhchat.canary.ui.chat.ChatComponents

import android.content.Intent
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.yhchat.canary.ui.chat.chatWallpaperTextColor
import androidx.compose.ui.graphics.Color
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import com.yhchat.oldchat.home.ImageUtils

/**
 * 聊天界面顶部应用栏
 */
@Composable
fun ChatTopAppBar(
    chatType: Int,
    chatName: String,
    avatarUrl: String? = null,
    groupMemberCount: Int = 0,
    showRefreshButton: Boolean,
    onBackClick: () -> Unit,
    onRefreshClick: () -> Unit,
    onSearch: () -> Unit,
    modifier: Modifier = Modifier,
    onProviderDetails: () -> Unit,
    online: Boolean = false
) {
    val context = LocalContext.current
    val safeChatName = chatName.ifBlank { "聊天" }
    val avatarModel = remember(context, avatarUrl, chatType) {
        avatarUrl?.takeIf { it.isNotBlank() }?.let { url ->
                ImageUtils.createAvatarImageRequest(context, url)
        }
    }
    val topBarContainerColor = Color.Transparent
    val topBarContentColor = chatWallpaperTextColor(MaterialTheme.colorScheme.onSurface)

    Surface(
        color = topBarContainerColor,
            contentColor = topBarContentColor,
        shadowElevation = 0.dp,
        modifier = modifier
            .statusBarsPadding()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBackClick) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "返回"
                )
            }

            Row(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(onClick = onProviderDetails)
                    .padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box {
                AsyncImage(
                    model = avatarModel,
                    contentDescription = "会话头像",
                    modifier = Modifier
                        .size(36.dp)
                        .clip(androidx.compose.foundation.shape.CircleShape),
                    contentScale = ContentScale.Crop,
                    error = painterResource(id = com.yhchat.oldchat.R.drawable.ic_person)
                )
                com.yhchat.canary.ui.components.OnlineIndicator(online && chatType == 1, Modifier.align(Alignment.BottomEnd))
                }

                Spacer(modifier = Modifier.width(10.dp))

                Column(modifier = Modifier.weight(1f, fill = false)) {
                    Text(
                        text = safeChatName,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (chatType == 2 && groupMemberCount > 0) {
                        Text(
                            text = "$groupMemberCount 人",
                            fontSize = 12.sp,
                            color = topBarContentColor.copy(alpha = 0.72f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

            }

            IconButton(onClick = onSearch) { Icon(Icons.Default.Search, "搜索聊天记录") }
            if (showRefreshButton) {
                IconButton(onClick = onRefreshClick) {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = "刷新消息"
                    )
                }
            }
            // 用户详情按钮（只在单聊时显示）
            if (chatType == 1) {
                IconButton(onClick = onProviderDetails) {
                    Icon(
                        imageVector = Icons.Default.MoreVert,
                        contentDescription = "用户详情"
                    )
                }
            }
            // 群聊信息菜单（只在群聊时显示）
            if (chatType == 2) {
                IconButton(onClick = onProviderDetails) {
                    Icon(
                        imageVector = Icons.Default.MoreVert,
                        contentDescription = "群聊详情"
                    )
                }
            }
        }
    }
}
