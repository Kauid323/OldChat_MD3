@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package com.yhchat.oldchat.notifications

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import coil.compose.AsyncImage
import com.yhchat.oldchat.api.*
import com.yhchat.oldchat.social.MomentCard
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

/** Re-read on return from the center, so read acknowledgements immediately clear its badge. */
@Composable
internal fun NotificationBell(access: OldAccess, moments: Boolean, open: () -> Unit) {
    var count by remember(access, moments) { mutableIntStateOf(0) }
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(owner, access, moments) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            try { count = if (moments) access.momentNoticeUnread() else access.friendRequestNoticeCount() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { /* Badge failures never prevent opening the center and retrying. */ }
            awaitCancellation()
        }
    }
    val label = if (moments) "动态通知" else "通知中心"
    IconButton(open) {
        BadgedBox(badge = { if (count > 0) Badge { Text(if (count > 99) "99+" else count.toString()) } }) {
            Icon(Icons.Default.Notifications, if (count > 0) "$label，$count 条未读" else label)
        }
    }
}

@Composable
internal fun NotificationCenterScreen(access: OldAccess, moments: Boolean, back: () -> Unit,
    profile: (Long) -> Unit, changed: () -> Unit,
    imageViewer: @Composable (List<String>, Int, () -> Unit) -> Unit,
    onMiniApp: (Moment) -> Unit = {}) {
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var requests by remember { mutableStateOf(emptyList<FriendRequestNotice>()) }
    var notices by remember { mutableStateOf(emptyList<MomentNotice>()) }
    var loading by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf<String?>(null) }
    var failedAppend by remember { mutableStateOf(false) }
    var more by remember { mutableStateOf(false) }
    var actionId by remember { mutableStateOf<Long?>(null) }
    var actionError by remember { mutableStateOf<String?>(null) }
    var readError by remember { mutableStateOf<String?>(null) }
    var readUpTo by remember { mutableLongStateOf(0) }

    suspend fun acknowledge(id: Long) {
        try {
            access.readMomentNotices(id)
            notices = notices.map { if (it.id <= id) it.copy(read = true) else it }
            readError = null
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { readError = e.message ?: "已读状态同步失败" }
    }
    suspend fun load(append: Boolean) {
        loading = true
        failed = null
        failedAppend = append
        try {
            if (moments) {
                val before = if (append) notices.lastOrNull()?.id ?: 0L else 0L
                val page = access.momentNotices(before)
                val previous = if (append) notices else emptyList()
                notices = (previous + page.items).distinctBy { it.id }
                more = page.more && page.items.isNotEmpty() && notices.size > previous.size
                if (!append) {
                    readUpTo = page.items.maxOfOrNull { it.id } ?: 0L
                    readError = null
                    if (readUpTo > 0 && (page.unread > 0 || page.items.any { !it.read })) acknowledge(readUpTo)
                }
            } else requests = access.friendRequestNotices()
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { failed = e.message ?: "通知加载失败" }
        finally { loading = false }
    }
    LaunchedEffect(access, moments) { load(false) }

    fun respond(row: FriendRequestNotice, accept: Boolean) {
        if (actionId != null) return
        actionId = row.id
        actionError = null
        scope.launch {
            try {
                access.respondToFriendRequest(row.id, accept)
                requests = requests.filterNot { it.id == row.id }
                scope.launch { snackbar.showSnackbar(if (accept) "已同意好友申请" else "已忽略申请") }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { actionError = e.message ?: "操作失败，请重试" }
            finally { actionId = null }
        }
    }

    var selected by remember { mutableStateOf<MomentNotice?>(null) }
    Scaffold(containerColor = MaterialTheme.colorScheme.surfaceContainer,
        snackbarHost = { SnackbarHost(snackbar) }, topBar = {
            TopAppBar(title = { Text(if (moments) "动态通知" else "通知中心") }, navigationIcon = {
                IconButton(back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") }
            }, actions = {
                IconButton({ scope.launch { load(false) } }, enabled = !loading && actionId == null) {
                    Icon(Icons.Default.Refresh, "刷新通知")
                }
            }, colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surfaceContainer))
        }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            // The original client exposes the system tab with an empty local list; it has no system-notification RPC.
            if (!moments) SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                listOf("全部", "好友申请", "系统").forEachIndexed { index, title ->
                    SegmentedButton(tab == index, { tab = index }, SegmentedButtonDefaults.itemShape(index, 3)) { Text(title) }
                }
            }
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 32.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (actionError != null) item("action-error") {
                    NoticeError(actionError.orEmpty(), "关闭提示") { actionError = null }
                }
                if (readError != null) item("read-error") {
                    NoticeError("已读状态同步失败：${readError.orEmpty()}", "重试同步") {
                        scope.launch { acknowledge(readUpTo) }
                    }
                }
                if (moments) items(notices, key = { "notice:${it.id}" }) { row ->
                    MomentNoticeCard(row, profile) {
                        if (row.deleted || row.momentId <= 0) scope.launch { snackbar.showSnackbar("该动态已被删除") }
                        else selected = row
                    }
                } else if (tab != 2) items(requests, key = { "request:${it.id}" }) { row ->
                    FriendRequestCard(row, actionId != null, actionId == row.id, profile,
                        { respond(row, false) }, { respond(row, true) })
                }
                if (loading) item("loading") {
                    Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { ContainedLoadingIndicator() }
                }
                if (failed != null && (moments || tab != 2)) item("failure") {
                    NoticeError(failed.orEmpty(), "重新加载") { scope.launch { load(failedAppend) } }
                }
                val empty = if (moments) notices.isEmpty() else tab == 2 || requests.isEmpty()
                if (empty && !loading && (failed == null || (!moments && tab == 2))) item("empty") {
                    Column(Modifier.fillMaxWidth().padding(vertical = 52.dp),
                        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Icon(Icons.Default.NotificationsNone, null, Modifier.size(56.dp), tint = MaterialTheme.colorScheme.primary)
                        Text(when { moments -> "暂无点赞或评论通知"; tab == 1 -> "暂无待处理好友申请"; tab == 2 -> "暂无系统通知"; else -> "暂无通知消息" },
                            style = MaterialTheme.typography.titleMedium)
                        Text(if (moments) "新的互动会显示在这里" else if (tab == 2) "系统消息会显示在这里" else "新的好友申请会显示在这里",
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (moments && more && !loading && failed == null) item("more") {
                    OutlinedButton({ scope.launch { load(true) } }, Modifier.fillMaxWidth()) { Text("加载更多通知") }
                }
            }
        }
    }
    selected?.let { row ->
        MomentNoticeDetail(access, row, profile, { selected = null }, changed, imageViewer, onMiniApp)
    }
}

@Composable
private fun NoticeError(message: String, label: String, retry: () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(message, color = MaterialTheme.colorScheme.onErrorContainer)
            TextButton(retry) { Text(label) }
        }
    }
}

@Composable
private fun NoticeAvatar(url: String, name: String, open: () -> Unit) {
    Surface(onClick = open, modifier = Modifier.size(48.dp), shape = CircleShape, color = MaterialTheme.colorScheme.secondaryContainer) {
        if (url.isBlank()) Icon(Icons.Default.Person, "查看 $name 的主页", Modifier.padding(10.dp))
        else AsyncImage(url, "查看 $name 的主页", Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
    }
}

@Composable
private fun FriendRequestCard(row: FriendRequestNotice, disabled: Boolean, working: Boolean,
    profile: (Long) -> Unit, ignore: () -> Unit, accept: () -> Unit) {
    Card(shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("好友申请", Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                TextButton({ if (row.userId > 0) profile(row.userId) }, enabled = row.userId > 0) { Text("查看主页") }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                NoticeAvatar(row.avatar, row.name) { if (row.userId > 0) profile(row.userId) }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(row.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (row.title.isNotBlank()) TitleLabel(row.title, row.titleColor)
                    Text("旧聊号 ${row.code.ifBlank { row.userId.toString() }} · 请求加你为好友",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End), verticalAlignment = Alignment.CenterVertically) {
                if (working) LoadingIndicator(Modifier.size(28.dp))
                OutlinedButton(ignore, enabled = !disabled) { Text("忽略") }
                FilledTonalButton(accept, enabled = !disabled) { Text("同意") }
            }
        }
    }
}

@Composable
private fun MomentNoticeCard(row: MomentNotice, profile: (Long) -> Unit, open: () -> Unit) {
    Card(onClick = open, shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = if (row.read) MaterialTheme.colorScheme.surfaceContainerLow else MaterialTheme.colorScheme.secondaryContainer)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                NoticeAvatar(row.avatar, row.name) { if (row.actorId > 0) profile(row.actorId) }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(row.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (row.title.isNotBlank()) TitleLabel(row.title, row.titleColor)
                    Text(when (row.kind) { "like" -> "赞了你的动态"; "reply" -> "回复了你的评论"; else -> "评论了你的动态" },
                        color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                }
                if (!row.read) Badge { Text("未读") }
                Icon(if (row.kind == "like") Icons.Default.Favorite else Icons.Default.ChatBubbleOutline, null,
                    tint = MaterialTheme.colorScheme.primary)
            }
            if (row.kind != "like" && row.snippet.isNotBlank()) Text(row.snippet, maxLines = 3, overflow = TextOverflow.Ellipsis)
            Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                Row(Modifier.fillMaxWidth().padding(10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (!row.deleted && row.thumbnail.isNotBlank()) AsyncImage(row.thumbnail, null,
                        Modifier.size(56.dp).clip(MaterialTheme.shapes.medium), contentScale = ContentScale.Crop)
                    Text(if (row.deleted) "该动态已被删除" else row.preview.ifBlank { "查看动态" }, maxLines = 2,
                        overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (row.timeMs > 0) Text(remember(row.timeMs) {
                DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(row.timeMs))
            }, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun MomentNoticeDetail(access: OldAccess, notice: MomentNotice, profile: (Long) -> Unit,
    close: () -> Unit, changed: () -> Unit,
    imageViewer: @Composable (List<String>, Int, () -> Unit) -> Unit,
    onMiniApp: (Moment) -> Unit = {}) {
    val scope = rememberCoroutineScope()
    var post by remember(notice.id) { mutableStateOf<Moment?>(null) }
    var loading by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    var editing by remember { mutableStateOf(false) }
    var reply by remember { mutableStateOf(if (notice.kind in listOf("reply", "comment") && notice.actorId > 0) notice.actorId to notice.name else null) }
    var body by rememberSaveable(notice.id) { mutableStateOf("") }
    var preview by remember { mutableStateOf<Pair<List<String>, Int>?>(null) }
    LaunchedEffect(notice.id, attempt) {
        loading = true; error = null
        try { post = access.notificationMoment(notice.momentId) }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = e.message ?: "动态不存在或无权查看" }
        finally { loading = false }
    }
    ModalBottomSheet(onDismissRequest = { if (!busy) close() }) {
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 620.dp), contentPadding = PaddingValues(16.dp, 0.dp, 16.dp, 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("动态详情", Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
                    IconButton(close, enabled = !busy) { Icon(Icons.Default.Close, "关闭动态详情") }
                }
            }
            if (loading) item { Box(Modifier.fillMaxWidth().padding(28.dp), contentAlignment = Alignment.Center) { ContainedLoadingIndicator() } }
            if (error != null && !editing) item { NoticeError(error.orEmpty(), "重试") { attempt++ } }
            post?.let { row ->
                item {
                    MomentCard(row, -1, busy || loading, { if (it > 0) profile(it) },
                        { preview = row.images to it }, {
                            if (!busy) {
                                busy = true; error = null
                                scope.launch {
                                    try { post = access.run { api, session -> api.social.like(session, row) }; changed() }
                                    catch (e: CancellationException) { throw e }
                                    catch (e: Exception) { error = e.message ?: "点赞失败" }
                                    finally { busy = false }
                                }
                            }
                        }, { index ->
                            reply = row.comments.getOrNull(index)?.let { it.userId to it.name }
                            error = null; editing = true
                        }, {}, onMiniApp = if (row.miniApp != null) { { onMiniApp(row) } } else null)
                }
                item { FilledTonalButton({ error = null; editing = true }, Modifier.fillMaxWidth(), enabled = !busy && !loading) {
                    Text(reply?.let { "回复 ${it.second}" } ?: "写评论")
                } }
            }
        }
    }
    if (editing) AlertDialog(onDismissRequest = { if (!busy) editing = false }, title = { Text(reply?.let { "回复 ${it.second}" } ?: "发表评论") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(body, { if (it.length <= 500) body = it }, Modifier.fillMaxWidth(), label = { Text("说点什么…") },
                    supportingText = { Text("${body.length}/500") }, enabled = !busy, minLines = 2, maxLines = 6)
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        }, confirmButton = {
            TextButton({
                busy = true; error = null
                scope.launch {
                    try {
                        val self = access.run { api, session ->
                            api.social.comment(session, notice.momentId, body, reply?.first)
                            session.userId
                        }
                        post = post?.let { it.copy(comments = it.comments + MomentComment(self, "我", reply?.second.orEmpty(), body.trim()), commentCount = it.commentCount + 1) }
                        body = ""; editing = false; changed()
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { error = e.message ?: "评论发送失败" }
                    finally { busy = false }
                }
            }, enabled = !busy && body.isNotBlank()) { Text("发送") }
        }, dismissButton = { TextButton({ editing = false }, enabled = !busy) { Text("取消") } })
    preview?.let { (urls, index) -> imageViewer(urls, index) { preview = null } }
}
