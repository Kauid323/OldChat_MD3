package com.yhchat.canary.ui.components

import androidx.compose.animation.*
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import coil.compose.AsyncImage
import com.yhchat.canary.messaging.TypingParticipant
import com.yhchat.oldchat.home.ImageUtils
import kotlinx.coroutines.launch

/** Draw inside an avatar's unclipped box so the outline is visible against any photo. */
@Composable
fun OnlineIndicator(online: Boolean, modifier: Modifier = Modifier) {
    AnimatedVisibility(online, modifier = modifier,
        enter = fadeIn(tween(220)) + scaleIn(tween(280), initialScale = .5f),
        exit = fadeOut(tween(180)) + scaleOut(tween(220), targetScale = .5f)) {
        Box(Modifier.size(12.dp).background(Color(0xFF2EAD63), CircleShape)
            .border(2.dp, MaterialTheme.colorScheme.surface, CircleShape).semantics { contentDescription = "在线" })
    }
}

/** Keep departing users mounted until their exit finishes, including when the final user stops. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TypingIndicator(
    participants: List<TypingParticipant>,
    modifier: Modifier = Modifier,
    onUserClick: (TypingParticipant) -> Unit = {}
) {
    val users = participants.distinctBy { it.userId }
    val current = users.take(4)
    val retained = remember { mutableStateListOf<TypingParticipant>() }
    var lastCount by remember { mutableIntStateOf(0) }
    var showUsers by remember { mutableStateOf(false) }
    var openingUser by remember { mutableStateOf(false) }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    LaunchedEffect(users.size) {
        if (users.isNotEmpty()) lastCount = users.size
        else if (showUsers && !openingUser) {
            sheetState.hide()
            showUsers = false
        }
    }
    LaunchedEffect(current) {
        current.forEach { user ->
            val index = retained.indexOfFirst { it.userId == user.userId }
            if (index < 0) retained.add(user) else retained[index] = user
        }
    }
    val ids = current.mapTo(hashSetOf()) { it.userId }
    // Each departing user owns its timer. Unrelated avatar/name updates must not
    // keep restarting cleanup or make the stack wider than its four visible slots.
    retained.toList().forEach { user ->
        key(user.userId) {
            val active = user.userId in ids
            LaunchedEffect(active) {
                if (!active) {
                    kotlinx.coroutines.delay(260)
                    retained.removeAll { it.userId == user.userId }
                }
            }
        }
    }
    // ChatScreen measures the bottom controls to set the message list's content padding.
    // Keep this slot present and stable, even when nobody is typing, so transitions and
    // participant changes cannot move the list's scroll anchor during a drag or fling.
    val slotHeight = with(LocalDensity.current) {
        maxOf(56.dp, MaterialTheme.typography.labelMedium.lineHeight.toDp() + 16.dp)
    }
    Box(modifier.fillMaxWidth().height(slotHeight), contentAlignment = Alignment.CenterStart) {
    AnimatedVisibility(users.isNotEmpty(),
        enter = fadeIn(tween(220)) + slideInVertically(tween(240)) { it / 4 },
        exit = fadeOut(tween(180)) + slideOutVertically(tween(220)) { it / 4 }) {
        val count = users.size.takeIf { it > 0 } ?: lastCount
        val text = if (count > 1) "$count 人正在输入……" else "正在输入……"
        Surface(onClick = { if (users.isNotEmpty()) showUsers = true }, enabled = users.isNotEmpty(),
            shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
            Row(Modifier.heightIn(min = 36.dp).padding(horizontal = 12.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                val slots = maxOf(current.size, retained.size.coerceAtMost(4)).coerceIn(1, 4)
                val width by animateDpAsState((28 + (slots - 1) * 18).dp, tween(240), label = "typingAvatarWidth")
                Box(Modifier.width(width).height(28.dp)) {
                    retained.forEachIndexed { index, user ->
                        key(user.userId) {
                            val visible = remember { androidx.compose.animation.core.MutableTransitionState(false) }
                            visible.targetState = user.userId in ids
                            val active = user.userId in ids
                            val target = if (active) current.indexOfFirst { it.userId == user.userId }.coerceAtLeast(0) else index.coerceAtMost(3)
                            val position by animateDpAsState((target * 18).dp, tween(240), label = "typingAvatarPosition")
                            androidx.compose.animation.AnimatedVisibility(visibleState = visible, modifier = Modifier.offset(x = position)
                                .zIndex(if (active) (10 - target).toFloat() else 0f),
                                enter = fadeIn(tween(200)) + scaleIn(tween(240), initialScale = .6f),
                                exit = fadeOut(tween(180)) + scaleOut(tween(220), targetScale = .6f)) {
                                TypingAvatar(user, Modifier.size(28.dp)
                                    .border(2.dp, MaterialTheme.colorScheme.surfaceContainerHigh, CircleShape))
                            }
                        }
                    }
                }
                if (count > 4) Text("+${count - 4}", style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary)
                Text(text, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                Icon(Icons.Default.ChevronRight, "查看正在输入的用户", Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    }
    if (showUsers) ModalBottomSheet(onDismissRequest = { showUsers = false }, sheetState = sheetState) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("正在输入", style = MaterialTheme.typography.titleLarge)
            Text("${users.size} 人 · 点击用户查看资料", style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 480.dp), contentPadding = PaddingValues(12.dp, 16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            items(users, key = { it.userId }) { user ->
                val canOpen = user.userId.removePrefix("oldchat:").toLongOrNull()?.let { it > 0 } == true
                Surface(onClick = {
                    if (canOpen && !openingUser) {
                        openingUser = true
                        scope.launch {
                            try {
                                sheetState.hide()
                                showUsers = false
                                onUserClick(user)
                            } finally { openingUser = false }
                        }
                    }
                }, enabled = canOpen && !openingUser, modifier = Modifier.animateItem(),
                    shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow) {
                    Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        TypingAvatar(user, Modifier.size(44.dp))
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(user.name.ifBlank { "用户" }, style = MaterialTheme.typography.titleSmall,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(if (canOpen) "正在输入……" else "资料暂不可用", style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (canOpen) Icon(Icons.Default.ChevronRight, "查看用户资料", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

@Composable
private fun TypingAvatar(user: TypingParticipant, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val image = remember(context, user.avatarUrl) { ImageUtils.createAvatarImageRequest(context, user.avatarUrl) }
    Box(modifier.clip(CircleShape).background(MaterialTheme.colorScheme.secondaryContainer), contentAlignment = Alignment.Center) {
        Icon(Icons.Default.Person, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.onSecondaryContainer)
        if (user.avatarUrl.isNotBlank()) AsyncImage(image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
    }
}
