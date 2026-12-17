package com.yhchat.canary.ui.components

import androidx.compose.animation.*
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import coil.compose.AsyncImage
import com.yhchat.canary.messaging.TypingParticipant
import com.yhchat.oldchat.home.ImageUtils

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
@Composable
fun TypingIndicator(participants: List<TypingParticipant>, modifier: Modifier = Modifier) {
    val current = participants.distinctBy { it.userId }.take(4)
    val retained = remember { mutableStateListOf<TypingParticipant>() }
    LaunchedEffect(current) {
        current.forEach { user ->
            val index = retained.indexOfFirst { it.userId == user.userId }
            if (index < 0) retained.add(user) else retained[index] = user
        }
        kotlinx.coroutines.delay(260)
        retained.removeAll { old -> current.none { it.userId == old.userId } }
    }
    val ids = current.mapTo(hashSetOf()) { it.userId }
    AnimatedVisibility(participants.isNotEmpty(), modifier = modifier,
        enter = fadeIn(tween(220)) + expandVertically(tween(280), expandFrom = Alignment.Bottom),
        exit = fadeOut(tween(180)) + shrinkVertically(tween(240), shrinkTowards = Alignment.Bottom)) {
        val labelUsers = if (participants.isNotEmpty()) participants else retained.toList()
        val names = labelUsers.take(2).joinToString("、") { it.name.ifBlank { "用户" } }
        val text = if (labelUsers.size > 2) "$names 等${labelUsers.size}人正在输入……" else "$names 正在输入……"
        Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
            Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                val width by animateDpAsState((28 + (retained.size - 1).coerceAtLeast(0) * 18).dp, tween(240), label = "typingAvatarWidth")
                Box(Modifier.width(width).height(28.dp)) {
                    retained.forEachIndexed { index, user ->
                        key(user.userId) {
                            val visible = remember { androidx.compose.animation.core.MutableTransitionState(false) }
                            visible.targetState = user.userId in ids
                            val target = if (user.userId in ids) current.indexOfFirst { it.userId == user.userId }.coerceAtLeast(0) else index
                            val position by animateDpAsState((target * 18).dp, tween(240), label = "typingAvatarPosition")
                            androidx.compose.animation.AnimatedVisibility(visibleState = visible, modifier = Modifier.offset(x = position).zIndex((10 - target).toFloat()),
                                enter = fadeIn(tween(200)) + scaleIn(tween(240), initialScale = .6f),
                                exit = fadeOut(tween(180)) + scaleOut(tween(220), targetScale = .6f)) {
                                val context = LocalContext.current
                                val image = remember(context, user.avatarUrl) { ImageUtils.createAvatarImageRequest(context, user.avatarUrl) }
                                Box(Modifier.size(28.dp).clip(CircleShape).background(MaterialTheme.colorScheme.secondaryContainer)
                                    .border(2.dp, MaterialTheme.colorScheme.surfaceContainerHigh, CircleShape), contentAlignment = Alignment.Center) {
                                    Icon(Icons.Default.Person, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSecondaryContainer)
                                    if (user.avatarUrl.isNotBlank()) AsyncImage(image, user.name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                                }
                            }
                        }
                    }
                }
                Text(text, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            }
        }
    }
}
