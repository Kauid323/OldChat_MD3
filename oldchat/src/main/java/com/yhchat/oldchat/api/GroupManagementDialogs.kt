package com.yhchat.oldchat.api

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import com.yhchat.oldchat.home.ImageUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun GroupInviteDialog(access: OldAccess, chat: Long, onClose: () -> Unit, onInvited: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var friends by remember(access, chat) { mutableStateOf(emptyList<Friend>()) }
    var selected by remember(access, chat) { mutableStateOf(emptySet<Long>()) }
    var query by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    var sending by remember { mutableStateOf(false) }
    var loaded by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    fun load() {
        if (loading || sending) return
        loading = true
        loaded = false
        error = ""
        scope.launch {
            try {
                friends = access.groupInviteCandidates(chat)
                selected = selected.intersect(friends.map { it.id }.toSet())
                loaded = true
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = e.message ?: "好友加载失败" }
            finally { loading = false }
        }
    }
    LaunchedEffect(access, chat) { load() }
    Dialog(onDismissRequest = { if (!sending) onClose() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Scaffold(topBar = {
            TopAppBar(title = { Text("邀请好友入群") }, navigationIcon = {
                IconButton(onClick = onClose, enabled = !sending) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") }
            }, actions = {
                IconButton(onClick = { load() }, enabled = !loading && !sending) { Icon(Icons.Default.Refresh, "刷新好友") }
            })
        }, bottomBar = {
            Surface(tonalElevation = 3.dp) {
                Button(onClick = {
                    if (!sending && !loading && selected.isNotEmpty()) {
                        sending = true
                        error = ""
                        val ids = selected
                        scope.launch {
                            try {
                                val result = access.inviteGroupFriends(chat, ids)
                                // Acknowledgement is final; a parent refresh must never replay the invite.
                                selected = emptySet()
                                val added = result.optInt("added")
                                val invited = result.optInt("invited")
                                onInvited(if (added > 0 || invited > 0) "已加入 $added 人，已发送 $invited 份入群邀请" else "邀请请求已提交")
                            } catch (e: CancellationException) { throw e }
                            catch (e: Exception) { error = e.message ?: "邀请失败，请检查后重试" }
                            finally { sending = false }
                        }
                    }
                }, enabled = loaded && selected.isNotEmpty() && !loading && !sending,
                    modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp)) {
                    Text(if (sending) "正在邀请…" else "邀请已选好友（${selected.size}）")
                }
            }
        }) { padding ->
            Column(Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp)) {
                OutlinedTextField(query, { query = it }, label = { Text("搜索好友名称或 ID") },
                    singleLine = true, enabled = !sending, modifier = Modifier.fillMaxWidth())
                Text("已在群中的好友自动隐藏", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 8.dp))
                if (loading || sending) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (error.isNotBlank()) {
                    Text(error, color = MaterialTheme.colorScheme.error)
                    if (!loaded) TextButton(onClick = { load() }, enabled = !loading && !sending) { Text("重试加载") }
                }
                val visible = friends.filter { it.name.contains(query.trim(), true) || it.id.toString().contains(query.trim()) }
                LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(vertical = 12.dp)) {
                    if (loaded && visible.isEmpty()) item {
                        Text(if (friends.isEmpty()) "暂无可邀请的好友，好友可能已全部在群中" else "未找到匹配的好友")
                    }
                    items(visible, key = { it.id }) { friend ->
                        Card(Modifier.fillMaxWidth().toggleable(selected.contains(friend.id), enabled = !loading && !sending,
                            role = Role.Checkbox, onValueChange = { checked -> selected = if (checked) selected + friend.id else selected - friend.id })) {
                            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                GroupPersonAvatar(friend.avatar, friend.name)
                                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                                    Text(friend.name, style = MaterialTheme.typography.titleMedium)
                                    Text("ID: ${friend.id}", style = MaterialTheme.typography.bodySmall)
                                    TitleLabel(friend.title, friend.color)
                                }
                                Checkbox(selected.contains(friend.id), onCheckedChange = null, enabled = !loading && !sending)
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun GroupJoinRequestsDialog(access: OldAccess, chat: Long, onClose: () -> Unit, onUser: (Long) -> Unit, onReviewed: () -> Unit) {
    val scope = rememberCoroutineScope()
    var requests by remember(access, chat) { mutableStateOf(emptyList<GroupJoinRequest>()) }
    var busy by remember { mutableStateOf(false) }
    var loaded by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf<Pair<GroupJoinRequest, Boolean>?>(null) }
    fun load() {
        if (busy) return
        busy = true
        error = ""
        scope.launch {
            try { requests = access.groupJoinRequests(chat); loaded = true }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = e.message ?: "入群申请加载失败" }
            finally { busy = false }
        }
    }
    LaunchedEffect(access, chat) { load() }
    Dialog(onDismissRequest = { if (!busy) onClose() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Scaffold(topBar = {
            TopAppBar(title = { Text("入群申请审核") }, navigationIcon = {
                IconButton(onClick = onClose, enabled = !busy) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") }
            }, actions = { IconButton(onClick = { load() }, enabled = !busy) { Icon(Icons.Default.Refresh, "刷新申请") } })
        }) { padding ->
            LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (busy) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                if (error.isNotBlank()) item {
                    Column {
                        Text(error, color = MaterialTheme.colorScheme.error)
                        TextButton(onClick = { load() }, enabled = !busy) { Text("重新加载") }
                    }
                }
                if (loaded && !busy && requests.isEmpty() && error.isBlank()) item { Text("暂无待审核的入群申请") }
                items(requests, key = { it.id }) { request ->
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp)) {
                            Row(Modifier.fillMaxWidth().clickable(enabled = request.user > 0 && !busy) { onUser(request.user) }, verticalAlignment = Alignment.CenterVertically) {
                                GroupPersonAvatar(request.avatar, request.name)
                                Column(Modifier.padding(start = 12.dp)) {
                                    Text(request.name, style = MaterialTheme.typography.titleMedium)
                                    Text("ID: ${request.user}", style = MaterialTheme.typography.bodySmall)
                                }
                            }
                            Text(request.reason.ifBlank { "未填写申请理由" }, Modifier.padding(vertical = 12.dp))
                            Row(Modifier.align(Alignment.End), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = { confirmation = request to false }, enabled = !busy) { Text("拒绝") }
                                Button(onClick = { confirmation = request to true }, enabled = !busy) { Text("同意") }
                            }
                        }
                    }
                }
            }
        }
        confirmation?.let { (request, accept) ->
            AlertDialog(onDismissRequest = { confirmation = null }, title = { Text(if (accept) "同意入群" else "拒绝申请") },
                text = { Text("${if (accept) "同意" else "拒绝"} ${request.name} 的入群申请？") },
                confirmButton = { TextButton(enabled = !busy, onClick = {
                    confirmation = null
                    if (!busy) {
                        busy = true
                        error = ""
                        scope.launch {
                            try {
                                access.reviewGroupJoinRequest(request.id, accept)
                                requests = requests.filterNot { it.id == request.id }
                                onReviewed()
                            } catch (e: CancellationException) { throw e }
                            catch (e: Exception) { error = e.message ?: "审核失败，请重新加载后重试" }
                            finally { busy = false }
                        }
                    }
                }) { Text("确认") } }, dismissButton = { TextButton(onClick = { confirmation = null }) { Text("取消") } })
        }
    }
}

@Composable
private fun GroupPersonAvatar(url: String, name: String) {
    AsyncImage(model = ImageUtils.createAvatarImageRequest(LocalContext.current, url), contentDescription = name,
        modifier = Modifier.size(44.dp).clip(CircleShape), contentScale = ContentScale.Crop)
}
