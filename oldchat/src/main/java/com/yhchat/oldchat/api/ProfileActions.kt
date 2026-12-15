package com.yhchat.oldchat.api

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Person
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import com.yhchat.oldchat.cache.Reads
import coil.compose.AsyncImage
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.security.SecureRandom

internal suspend fun OldAccess.call(method: String, params: JSONObject = JSONObject()) =
    run { api, session -> api.rpc.call(method, params, session.token) }

@Composable
fun ProfileActions(access: OldAccess, profile: SocialProfile, mine: Boolean) {
    val scope = rememberCoroutineScope()
    var sent by remember(profile.id) { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf("") }
    fun submit(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        notice = ""
        scope.launch {
            try { action() } catch (e: CancellationException) { throw e }
            catch (e: Exception) { notice = e.message ?: "操作失败" }
            finally { busy = false }
        }
    }
    Row {
        if (!mine && !profile.friend) OutlinedButton(enabled = !sent && !busy, onClick = {
            submit {
                access.call("friends.request", JSONObject().put("to_user_id", profile.id))
                sent = true
            }
        }) { Text(if (sent) "已发送申请" else "添加好友") }
    }
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (notice.isNotBlank()) Text(notice)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RecommendFriendScreen(access: OldAccess, id: Long, name: String, code: String, close: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var friends by remember { mutableStateOf(emptyList<Friend>()) }
    var recipient by remember { mutableStateOf<Friend?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf("") }
    var attempt by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    LaunchedEffect(attempt) {
        loading = true
        notice = ""
        suspend fun load() {
            friends = access.run { api, session ->
                val list = api.friends(session).filterNot { it.id == id }
                val avatars = api.avatars(session, list.map { it.avatar })
                list.map { it.copy(avatar = avatars[it.avatar].orEmpty()) }
            }
        }
        try { Reads.localOnly { load() }; load() }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { notice = e.message ?: "好友列表加载失败" }
        finally { loading = false }
    }
    val matches = remember(friends, query) { friends.filter {
        it.name.contains(query.trim(), true) || it.id.toString().contains(query.trim())
    } }
    Scaffold(topBar = { TopAppBar(title = { Text("推荐给好友") }, navigationIcon = {
        IconButton(close) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") }
    }) }) { padding ->
        Column(Modifier.padding(padding).padding(horizontal = 16.dp)) {
            Text("选择接收「$name」名片的好友", style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().padding(vertical = 12.dp),
                leadingIcon = { Icon(Icons.Default.Search, null) }, placeholder = { Text("搜索好友名称或 ID") },
                shape = MaterialTheme.shapes.extraLarge, singleLine = true)
            if (loading || busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (notice.isNotBlank()) {
                Text(notice, color = MaterialTheme.colorScheme.error)
                TextButton({ attempt++ }) { Text("刷新好友列表") }
            }
            if (!loading && matches.isEmpty() && notice.isBlank()) Text(if (query.isBlank()) "暂无可推荐的好友" else "没有匹配的好友")
            LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                items(matches, key = { it.id }) { friend ->
                    Surface(onClick = { recipient = friend }, enabled = !busy, shape = MaterialTheme.shapes.large) {
                        ListItem(headlineContent = { Text(friend.name) }, supportingContent = { Text("ID ${friend.id}") },
                            colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                            leadingContent = {
                                if (friend.avatar.isBlank()) Icon(Icons.Default.Person, null, Modifier.size(44.dp))
                                else AsyncImage(friend.avatar, null, Modifier.size(44.dp).clip(CircleShape))
                            })
                    }
                }
            }
        }
    }
    recipient?.let { friend ->
        AlertDialog(onDismissRequest = { recipient = null }, title = { Text("发送名片") },
            text = { Text("将 $name 推荐给 ${friend.name}？") },
            dismissButton = { TextButton({ recipient = null }) { Text("取消") } },
            confirmButton = { TextButton({
                recipient = null
                busy = true
                notice = ""
                scope.launch { try {
                    val chat = access.run { api, session -> api.openDirect(session, friend).id }
                    val card = JSONObject().put("kind", "user").put("id", id.toString())
                    if (code.isNotBlank()) card.put("ncuid", code)
                    access.call("messages.send", JSONObject().put("chat_id", chat).put("type", 7)
                        .put("random_id", (SecureRandom().nextLong() and Long.MAX_VALUE).coerceAtLeast(1L))
                        .put("body", JSONObject().put("card", card).toString()))
                    android.widget.Toast.makeText(context, "已向 ${friend.name} 发送名片", android.widget.Toast.LENGTH_SHORT).show()
                    close()
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { notice = e.message ?: "名片发送失败" }
                finally { busy = false }
                }
            }) { Text("发送") } })
    }
}
