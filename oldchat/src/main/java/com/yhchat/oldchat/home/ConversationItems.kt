package com.yhchat.oldchat.home

import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import coil.compose.AsyncImage
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import com.yhchat.canary.data.model.Conversation
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ConversationItem(
    conversation: Conversation,
    isSticky: Boolean = false,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
    online: Boolean = false
) {
    val previewLines = 1
    val avatarUrl72 = conversation.avatarUrl
    // 性能优化：remember时间格式化对象和结果，避免每次重组都创建新对象
    val timeText = remember(conversation.timestampMs) {
        val nowCal = Calendar.getInstance()
        val msgCal = Calendar.getInstance().apply { timeInMillis = conversation.timestampMs }
        val isSameYear = nowCal.get(Calendar.YEAR) == msgCal.get(Calendar.YEAR)

        val todayStart = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

        when {
            conversation.timestampMs >= todayStart -> {
                SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(conversation.timestampMs))
            }
            conversation.timestampMs >= todayStart - 86400000 -> {
                "昨天"
            }
            isSameYear -> {
                SimpleDateFormat("MM-dd", Locale.getDefault()).format(Date(conversation.timestampMs))
            }
            else -> {
                SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date(conversation.timestampMs))
            }
        }
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp, vertical = if (isSticky) 2.dp else 3.dp),
        color = if (isSticky) {
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f)
        } else {
            Color.Transparent
        },
        shadowElevation = 0.dp,
        shape = RoundedCornerShape(14.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .combinedClickable(
                    onClick = onClick,
                    onLongClick = onLongClick
                )
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // 头像 - 性能优化：remember ImageRequest避免重复构建
                Box {
                    val context = LocalContext.current
                    val avatarModel = remember(context, avatarUrl72) {
                        ImageUtils.createAvatarImageRequest(context, avatarUrl72.orEmpty())
                    }
                    AsyncImage(
                        model = avatarModel,
                        contentDescription = "头像",
                        modifier = Modifier
                            .size(44.dp)
                            .clip(CircleShape),
                        contentScale = ContentScale.Crop,
                        error = painterResource(id = com.yhchat.oldchat.R.drawable.ic_person)
                    )

                    com.yhchat.canary.ui.components.OnlineIndicator(online, Modifier.align(Alignment.BottomEnd))
                    // 未读消息徽章
                    UnreadBadge(
                        count = conversation.unreadMessage,
                        isDoNotDisturb = conversation.doNotDisturb == 1,
                        modifier = Modifier.align(Alignment.TopEnd)
                    )
                }

                Spacer(modifier = Modifier.width(12.dp))

                // 会话信息
                Column(
                    modifier = Modifier.weight(1f)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = conversation.name,
                                modifier = Modifier.weight(1f, fill = false),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )

                            conversation.displayTag?.let { tag ->
                                Spacer(Modifier.width(4.dp))
                                com.yhchat.oldchat.api.TitleLabel(tag.text, tag.color)
                            }
                            // 免打扰图标
                            if (conversation.doNotDisturb == 1) {
                                Spacer(modifier = Modifier.width(4.dp))
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.VolumeOff,
                                    contentDescription = "免打扰",
                                    modifier = Modifier.size(16.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        Text(
                            text = timeText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    Spacer(modifier = Modifier.height(2.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        // 性能优化：remember displayContent避免重复计算
                        val displayContent = remember(conversation.chatContent, conversation.at) {
                            if (conversation.at > 0) {
                                "@${conversation.chatContent}"
                            } else {
                                conversation.chatContent
                            }
                        }

                        Text(
                            text = displayContent,
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (conversation.at > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = previewLines.coerceIn(1, 10),
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )

                        // @标识
                        if (conversation.at > 0) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .background(
                                        MaterialTheme.colorScheme.primary,
                                        CircleShape
                                    )
                            )
                        }
                    }
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 70.dp)
                    .height(0.5.dp)
                    .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
            )
        }
    }
}

/**
 * 未读消息徽章组件 - 圆形设计
 *
 * @param count 未读消息数量
 * @param isDoNotDisturb 是否开启免打扰
 * @param modifier 修饰符
 */
@Composable
fun UnreadBadge(
    count: Int,
    isDoNotDisturb: Boolean = false,
    modifier: Modifier = Modifier
) {
    // 免打扰模式下不显示徽章
    if (isDoNotDisturb || count <= 0) return

    val displayText = remember(count) { count.toString() }
    val digitCount = remember(displayText) { displayText.length.coerceAtLeast(1) }

    val badgeSize by animateDpAsState(
        targetValue = (18 + (digitCount - 1) * 6).dp,
        animationSpec = tween(durationMillis = 200),
        label = "BadgeSize"
    )

    val fontSize = remember(digitCount) {
        when {
            digitCount >= 5 -> 7.sp
            digitCount >= 4 -> 8.sp
            digitCount >= 3 -> 8.5.sp
            digitCount >= 2 -> 9.sp
            else -> 10.sp
        }
    }

    Box(
        modifier = modifier
            .height(18.dp)
            .widthIn(min = 18.dp, max = badgeSize)
            .background(
                MaterialTheme.colorScheme.error,
                CircleShape
            ),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = displayText,
            color = MaterialTheme.colorScheme.onError,
            fontSize = fontSize,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            style = MaterialTheme.typography.labelSmall.copy(
                lineHeight = fontSize
            )
        )
    }
}
