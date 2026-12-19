@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class, ExperimentalFoundationApi::class)

package com.yhchat.oldchat.social
import com.yhchat.canary.ui.components.imageViewerThumbnail

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.ChatBubbleOutline
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.LocalFireDepartment
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.ContentCopy
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import com.yhchat.oldchat.destination
import com.yhchat.oldchat.PublishMomentActivity
import com.yhchat.oldchat.RecommendFriendActivity
import com.yhchat.oldchat.MiniAppMessageActivity
import com.yhchat.oldchat.startReport
import com.yhchat.oldchat.MomentNotificationsActivity
import com.yhchat.oldchat.notifications.NotificationBell
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import com.yhchat.oldchat.api.Moment
import com.yhchat.oldchat.api.MiniAppCard
import com.yhchat.canary.ui.chat.ChatComponents.VideoMessageView
import java.text.DateFormat
import java.util.Date

internal val audiences = listOf("公开", "仅好友", "仅自己")

@Composable
internal fun MomentCard(post: Moment, self: Long, busy: Boolean, showUser: (Long) -> Unit,
                       onImage: (Int) -> Unit, onLike: () -> Unit, onComment: (Int) -> Unit, onDelete: () -> Unit,
                       onReport: (() -> Unit)? = null, onMiniApp: (() -> Unit)? = null) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val time = remember(post.timeMs) {
        if (post.timeMs <= 0) "" else DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(post.timeMs))
    }
    var playbackError by remember(post.id) { mutableStateOf<String?>(null) }
    var bodyMenu by remember(post.id) { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(28.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Column(Modifier.fillMaxWidth().animateContentSize().padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).clickable { showUser(post.authorId) },
                    horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Avatar(post.avatar, post.name, Modifier.size(44.dp))
                    Column {
                        Text(post.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(listOfNotNull(time.takeIf { it.isNotBlank() }, audiences.getOrNull(post.visibility)).joinToString(" · "),
                            color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                    }
                }
                if (post.authorId == self) TextButton(onClick = onDelete, enabled = !busy) { Text("删除") }
                else if (onReport != null) {
                    TextButton(onClick = onReport, enabled = !busy) {
                        Icon(Icons.Default.Flag, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("举报")
                    }
                }
            }
            val miniAppPlaceholder = post.miniApp?.let { "[小程序] ${it.displayTitle}" }
            if (post.body.isNotBlank() && post.body != miniAppPlaceholder) {
                Box {
                    Text(post.body, style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.combinedClickable(onClick = {}, onLongClick = { bodyMenu = true }))
                    DropdownMenu(bodyMenu, { bodyMenu = false }) {
                        DropdownMenuItem(text = { Text("复制文字") },
                            leadingIcon = { Icon(Icons.Default.ContentCopy, null) }, onClick = {
                                bodyMenu = false
                                copyMomentText(context, post.body, "moment")
                            })
                    }
                }
            }
            post.images.chunked(3).forEachIndexed { row, images ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    images.forEachIndexed { col, url ->
                        val index = row * 3 + col
                        AsyncImage(url, "查看图片 ${index + 1}",
                            Modifier.weight(1f).aspectRatio(if (post.images.size == 1) 1.4f else 1f)
                                .imageViewerThumbnail(url).clip(MaterialTheme.shapes.medium).clickable { onImage(index) }, contentScale = ContentScale.Crop)
                    }
                    if (post.images.size > 2) repeat(3 - images.size) { Spacer(Modifier.weight(1f)) }
                }
            }
            post.video?.let { video ->
                if (video.url.isNotBlank()) VideoMessageView(video.url, video.durationMs,
                    MaterialTheme.colorScheme.onSurface, onLongClick = { }, onError = { playbackError = it },
                    thumb = video.thumbnail.takeIf(String::isNotBlank), width = video.width.toLong(), height = video.height.toLong())
                else Text("视频暂不可用，请刷新后重试", color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall)
            }
            post.miniApp?.let { app ->
                MomentMiniAppCard(app, enabled = !busy, onClick = { onMiniApp?.invoke() })
            }
            playbackError?.let { message ->
                Text(message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(onClick = onLike, enabled = !busy,
                    colors = ButtonDefaults.filledTonalButtonColors(containerColor = if (post.liked)
                        MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh)) {
                    Icon(if (post.liked) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                        if (post.liked) "取消点赞" else "点赞", Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(post.likes.toString())
                }
                OutlinedButton(enabled = !busy, onClick = { onComment(-1) }) {
                    Icon(Icons.Default.ChatBubbleOutline, "评论", Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(post.commentCount.toString())
                }
            }
            post.comments.forEachIndexed { index, comment ->
                var commentMenu by remember(post.id, index) { mutableStateOf(false) }
                Row(Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(comment.name, color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.widthIn(max = 112.dp).clickable { showUser(comment.userId) })
                    Box(Modifier.weight(1f)) {
                        Text((if (comment.replyTo.isBlank()) "" else "回复 ${comment.replyTo}：") + comment.body,
                            modifier = Modifier.fillMaxWidth().combinedClickable(
                                onClick = { if (!busy) onComment(index) },
                                onLongClick = { commentMenu = true }))
                        DropdownMenu(commentMenu, { commentMenu = false }) {
                            DropdownMenuItem(text = { Text("复制评论") },
                                leadingIcon = { Icon(Icons.Default.ContentCopy, null) }, onClick = {
                                    commentMenu = false
                                    copyMomentText(context, comment.body, "moment_comment")
                                })
                        }
                    }
                }
            }
        }
    }
}

private fun copyMomentText(context: Context, text: String, label: String) {
    if (text.isBlank()) return
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
    Toast.makeText(context, "已复制", Toast.LENGTH_SHORT).show()
}

@Composable
private fun MomentMiniAppCard(app: MiniAppCard, enabled: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = MaterialTheme.shapes.large,
        color = colors.surfaceContainerHigh,
        contentColor = colors.onSurface,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (app.image.isNotBlank()) {
                AsyncImage(
                    app.image,
                    contentDescription = "小程序封面",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxWidth().height(132.dp).clip(MaterialTheme.shapes.medium)
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = colors.secondaryContainer,
                    modifier = Modifier.size(40.dp)
                ) {
                    if (app.icon.isNotBlank()) {
                        AsyncImage(
                            app.icon,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Icon(Icons.Default.Apps, null, Modifier.size(22.dp),
                                tint = colors.onSecondaryContainer)
                        }
                    }
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        app.displayTitle,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (app.description.isNotBlank()) {
                        Text(
                            app.description,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
            HorizontalDivider(color = colors.outlineVariant)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Icon(Icons.Default.Apps, null, Modifier.size(13.dp), tint = colors.onSurfaceVariant)
                Text(
                    app.label,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

internal fun Context.openMomentMiniApp(account: String, post: Moment) {
    val app = post.miniApp ?: return
    val launch = app.launchFromMoment(post.id, post.authorId.toString(), post.name)
    startActivity(destination<MiniAppMessageActivity>(account)
        .putExtra("app_id", app.appId)
        .putExtra("version", app.version)
        .putExtra("name", app.name)
        .putExtra("launch", launch.toString()))
}

@Composable
fun OldSocialScreen(account: String, target: Long?, onBack: (() -> Unit)?,
    openChat: (String, String?, String?) -> Unit, openProfile: (Long) -> Unit,
    imageViewer: @Composable (List<String>, Int, () -> Unit) -> Unit) {
    val model: SocialViewModel = viewModel(key = "social:$account:$target")
    val context = androidx.compose.ui.platform.LocalContext.current
    val publisher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == android.app.Activity.RESULT_OK) model.open(account, target)
    }
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == android.app.Activity.RESULT_OK) model.refresh(force = true)
    }
    val notificationAccess = remember(account, model) { model.detailAccess(account) }
    var expanded by remember { mutableStateOf(false) }
    val state by model.state.collectAsStateWithLifecycle()
    val active by model.account.collectAsStateWithLifecycle()
    val self = account.substringAfter(':').toLongOrNull() ?: return
    val mine = target == self
    val title = when { target == null -> "朋友圈"; mine -> "个人资料"; else -> "用户详情" }
    LaunchedEffect(model, account, target) { model.open(account, target, returning = true) }
    LaunchedEffect(active, state.busy) {
        if (active != account && (active != null || state.error != null || state.profile != null)) onBack?.invoke()
    }
    if (active != account) return
    val profile = state.profile
    LaunchedEffect(state.directChat) {
        val chat = state.directChat ?: return@LaunchedEffect
        model.chatOpened()
        openChat(chat, profile?.name, profile?.avatar)
    }
    var showInfo by rememberSaveable(account, target) { mutableStateOf(false) }
    var commentId by rememberSaveable(account, target, state.submitted) { mutableStateOf<Long?>(null) }
    var replyIndex by rememberSaveable(account, target) { mutableIntStateOf(-1) }
    var deleting by rememberSaveable(account, target, state.submitted) { mutableStateOf<Long?>(null) }
    var preview by remember { mutableStateOf<Pair<List<String>, Int>?>(null) }
    val showUser: (Long) -> Unit = { id -> if (id > 0 && id != target) openProfile(id) }
    Scaffold(
        topBar = {
            TopAppBar(title = { Text(title, style = MaterialTheme.typography.headlineSmall) }, navigationIcon = {
                if (onBack != null) IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") }
            }, actions = {
                if (target == null) NotificationBell(notificationAccess, true) {
                    notifications.launch(context.destination<MomentNotificationsActivity>(account))
                }
                IconButton(onClick = { model.refresh(force = true) }, enabled = !state.busy) { Icon(Icons.Default.Refresh, "刷新") }
                if (profile != null) Box {
                    IconButton({ expanded = true }) { Icon(Icons.Default.MoreVert, "更多操作") }
                    DropdownMenu(expanded, { expanded = false }) {
                        DropdownMenuItem(text = { Text("推荐给好友") }, leadingIcon = { Icon(Icons.Default.Share, null) }, onClick = {
                            expanded = false
                            context.startActivity(context.destination<RecommendFriendActivity>(account)
                                .putExtra("peer", profile.id).putExtra("name", profile.name).putExtra("code", profile.code))
                        })
                        if (!mine) {
                            DropdownMenuItem(text = { Text("举报用户") }, leadingIcon = { Icon(Icons.Default.Flag, null) }, onClick = {
                                expanded = false
                                context.startReport(account, "user", profile.id, 0L, profile.name,
                                    "用户 ${profile.code.ifBlank { profile.id.toString() }}")
                            })
                        }
                    }
                }
            })
        },
        floatingActionButton = {
            if (mine || target == null) ExtendedFloatingActionButton(onClick = { publisher.launch(context.destination<PublishMomentActivity>(account)) },
                icon = { Icon(Icons.Default.Edit, null) }, text = { Text("发朋友圈") })
        }
    ) { insets ->
        LazyColumn(Modifier.fillMaxSize().padding(insets), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 112.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            if (state.busy && state.posts.isEmpty() && profile == null) item {
                Box(Modifier.fillMaxWidth().padding(vertical = 36.dp), contentAlignment = Alignment.Center) {
                    ContainedLoadingIndicator()
                }
            }
            if (state.error != null) item {
                Text(state.error.orEmpty(), color = MaterialTheme.colorScheme.error)
                TextButton(onClick = { model.refresh(force = true) }, enabled = !state.busy) { Text("重新加载") }
            }
            if (profile != null) item {
                val access = remember(account, model) { model.detailAccess(account) }
                ProfileHeader(profile, mine, state.busy, onPreview = { preview = listOf(it) to 0 },
                    onInfo = { showInfo = true }, onChat = { model.startChat(profile) })
                Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 8.dp)) {
                    com.yhchat.oldchat.api.ProfileActions(access, profile, mine)
                }
                Text(if (mine) "我的动态" else "对方的动态", style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.padding(start = 4.dp, top = 12.dp))
            }
            if (target == null) item {
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    listOf(true, false).forEachIndexed { i, friends ->
                        SegmentedButton(selected = state.friendsOnly == friends, enabled = !state.busy,
                            shape = SegmentedButtonDefaults.itemShape(i, 2),
                            onClick = { if (friends != state.friendsOnly) model.refresh(friends) }) {
                            Text(if (friends) "好友动态" else "全部动态")
                        }
                    }
                }
            }
            if (state.posts.isEmpty() && !state.busy && state.error == null) item {
                Column(Modifier.fillMaxWidth().padding(vertical = 48.dp), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(Icons.Default.Forum, null, Modifier.size(48.dp), tint = MaterialTheme.colorScheme.primary)
                    Text(if (target == null && state.friendsOnly) "好友暂时没有新动态" else "暂无动态",
                        style = MaterialTheme.typography.titleMedium)
                    if (target == null && state.friendsOnly) TextButton({ model.refresh(false) }) { Text("看看全部动态") }
                }
            }
            items(state.posts, key = { it.id }, contentType = { "moment" }) { post ->
                Box(Modifier.animateItem()) {
                    MomentCard(post, self, state.busy, showUser,
                        onImage = { preview = post.images to it }, onLike = { model.like(post) },
                        onComment = { index -> model.clearError(); replyIndex = index; commentId = post.id },
                        onDelete = { model.clearError(); deleting = post.id },
                        onReport = if (post.authorId != self) { {
                            context.startReport(account, "moment", post.id, 0L, post.name,
                                listOf(post.body.take(80), "作者 UID #${post.authorId}").filter(String::isNotBlank).joinToString(" · "))
                        } } else null,
                        onMiniApp = if (post.miniApp != null) {
                            { context.openMomentMiniApp(account, post) }
                        } else null)
                }
            }
            if (state.more) item {
                TextButton(onClick = model::loadMore, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) { Text("加载更多") }
            }
        }
    }
    if (showInfo && profile != null) AlertDialog(onDismissRequest = { showInfo = false },
        title = { Text("账号信息") }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(profile.name)
                if (profile.username.isNotBlank()) Text("用户名：${profile.username}")
                Text("旧聊号 ${profile.code.ifBlank { profile.id.toString() }}")
                if (profile.title.isNotBlank()) Text(profile.title)
                Text(profile.bio.ifBlank { "暂无个性签名" })
            }
        }, confirmButton = { TextButton(onClick = { showInfo = false }) { Text("关闭") } })
    state.posts.firstOrNull { it.id == commentId }?.let { row ->
        val reply = row.comments.getOrNull(replyIndex)
        var text by rememberSaveable(row.id, replyIndex) { mutableStateOf("") }
        EditorDialog(reply?.let { "回复 ${it.name}" } ?: "评论", state, text.isNotBlank(), "发送",
            { model.comment(row, text, reply) }, { commentId = null }) {
            OutlinedTextField(text, { text = it }, enabled = !state.busy, label = { Text("写评论") }, maxLines = 6)
        }
    }
    state.posts.firstOrNull { it.id == deleting }?.let { row ->
        EditorDialog("删除这条动态？", state, true, "删除", { model.remove(row) }, { deleting = null }) {
            Text("删除后无法恢复。")
        }
    }
    preview?.let { (images, index) -> imageViewer(images, index) { preview = null } }
}

@Composable
private fun Avatar(url: String, name: String, modifier: Modifier) {
    Surface(modifier, shape = CircleShape, color = MaterialTheme.colorScheme.secondaryContainer) {
        if (url.isEmpty()) Icon(Icons.Default.Person, name, Modifier.padding(8.dp))
        else AsyncImage(url, name, contentScale = ContentScale.Crop)
    }
}

@Composable
private fun EditorDialog(title: String, state: SocialState, valid: Boolean, label: String,
                         submit: () -> Unit, dismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    AlertDialog(onDismissRequest = { if (!state.busy) dismiss() }, title = { Text(title) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            content()
            if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }, confirmButton = { TextButton(enabled = valid && !state.busy, onClick = submit) { Text(label) } },
        dismissButton = { TextButton(enabled = !state.busy, onClick = dismiss) { Text("取消") } })
}

@Composable
private fun ProfileHeader(profile: com.yhchat.oldchat.api.SocialProfile, mine: Boolean, busy: Boolean,
    onPreview: (String) -> Unit, onInfo: () -> Unit, onChat: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(32.dp), color = colors.surfaceContainerLow) {
        Column {
            Box(Modifier.fillMaxWidth()) {
                Box(Modifier.fillMaxWidth().height(176.dp).background(
                    Brush.linearGradient(listOf(colors.primaryContainer, colors.tertiaryContainer)))) {
                    if (profile.cover.isNotBlank()) AsyncImage(profile.cover, "查看封面",
                        Modifier.fillMaxSize().imageViewerThumbnail(profile.cover).clickable { onPreview(profile.cover) }, contentScale = ContentScale.Crop)
                }
                Surface(Modifier.padding(start = 20.dp, top = 126.dp).size(104.dp), shape = CircleShape,
                    color = colors.surfaceContainerLow) {
                    Avatar(profile.avatar, profile.name, Modifier.padding(5.dp).clip(CircleShape)
                        .imageViewerThumbnail(profile.avatar).clickable(enabled = profile.avatar.isNotBlank()) { onPreview(profile.avatar) })
                }
            }
            Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(profile.name, Modifier.clickable(onClick = onInfo), style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.SemiBold)
                if (profile.title.isNotBlank()) com.yhchat.oldchat.api.TitleLabel(profile.title, profile.titleColor)
                if (profile.bio.isNotBlank()) Text(profile.bio, style = MaterialTheme.typography.bodyLarge)
                Surface(onClick = onInfo, color = colors.surfaceContainerHigh, shape = MaterialTheme.shapes.large) {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("旧聊号  ${profile.code.ifBlank { profile.id.toString() }}", style = MaterialTheme.typography.titleSmall)
                        Text("用户名  ${profile.username.ifBlank { "未设置" }}", color = colors.onSurfaceVariant)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.LocalFireDepartment, null, Modifier.size(20.dp), tint = colors.tertiary)
                            Spacer(Modifier.width(6.dp))
                            Text("连续签到 ${profile.streak} 天", color = colors.tertiary)
                        }
                    }
                }
                if (!mine && profile.friend) Button(onClick = onChat, enabled = !busy,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Text("发消息") }
            }
        }
    }
}
