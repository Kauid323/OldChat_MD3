package com.yhchat.canary.ui.group

import android.content.Context
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.yhchat.canary.ui.chat.ChatDetailsActivity
import com.yhchat.canary.messaging.ChatProvider
import com.yhchat.canary.ui.theme.YhchatCanaryTheme
import com.yhchat.oldchat.api.*
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject
import org.json.JSONArray
import androidx.compose.material.icons.filled.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.animation.animateContentSize
import com.yhchat.oldchat.home.ImageUtils
import androidx.compose.material.icons.automirrored.filled.ArrowForward
private data class MemberRow(val id: Long, val name: String, val role: Int, val banned: Boolean,
    val avatar: String, val title: String, val color: String)
private data class GroupOperation(val label: String, val method: String, val params: JSONObject)

@AndroidEntryPoint
class GroupMembersActivity : ComponentActivity() {
    @Inject lateinit var provider: ChatProvider
    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val owner = intent.getStringExtra("owner") ?: return finish()
        val chat = intent.getLongExtra("chat", 0L).takeIf { it > 0 } ?: return finish()
        setContent {
            val current by provider.account.collectAsStateWithLifecycle()
            var restored by remember { mutableStateOf(provider.account.value != null) }
            LaunchedEffect(Unit) {
                if (!restored) provider.restore()
                restored = true
            }
            if (!restored) return@setContent
            if (owner != current) {
                LaunchedEffect(Unit) { finish() }
                return@setContent
            }
            YhchatCanaryTheme {
                GroupMembersScreen(remember(owner, chat) { provider.access("$owner:$chat") }, chat, { finish() }) {
                    startActivity(ChatDetailsActivity.profile(this@GroupMembersActivity, owner, it))
                }
            }
        }
    }
    companion object {
        fun intent(context: Context, owner: String, chat: Long) = Intent(context, GroupMembersActivity::class.java)
            .putExtra("owner", owner).putExtra("chat", chat)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GroupMembersScreen(access: OldAccess, chat: Long, onBackClick: () -> Unit, onUser: (Long) -> Unit) {
    val scope = rememberCoroutineScope()
    var info by remember { mutableStateOf(JSONObject()) }
    var members by remember { mutableStateOf(emptyList<MemberRow>()) }
    var version by remember { mutableLongStateOf(0L) }
    var more by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<MemberRow?>(null) }
    var confirm by remember { mutableStateOf<GroupOperation?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var loaded by remember { mutableStateOf(false) }
    var retryCursor by remember { mutableStateOf<Long?>(null) }
    var muteTarget by remember { mutableStateOf<MemberRow?>(null) }
    var message by remember { mutableStateOf("") }
    val listState = rememberLazyListState()
    val visitedCursors = remember(access, chat) { mutableSetOf<Long>() }
    fun params() = JSONObject().put("chat_id", chat)
    suspend fun loadMembers(cursor: Long) {
        val page = access.call("chat.members.diff", params().put("since_ver", cursor).put("limit", 200))
        val users = page.rows("users").associateBy { it.optLong("user_id") }
        val urls = access.run { api, session -> api.avatars(session, users.values.map { it.avatarRef() }) }
        // The repository has already applied the delta and removed departed members.
        val merged = linkedMapOf<Long, MemberRow>()
        for (row in page.rows("members")) {
            val id = row.optLong("user_id")
            if (id <= 0) continue
            if (row.optBoolean("left") || row.optBoolean("deleted")) {
                merged.remove(id)
                continue
            }
            val user = users[id]
            val until = row.optLong("ban_until")
            val memberExt = row.optJSONObject("ext") ?: row
            merged[id] = MemberRow(id, row.text("group_nick").ifBlank { memberExt.text("group_nick") }.ifBlank { user?.name().orEmpty() }.ifBlank { id.toString() },
                row.optInt("role"), until > (if (until < 10000000000L) System.currentTimeMillis() / 1000 else System.currentTimeMillis()),
                urls[user?.avatarRef().orEmpty()].orEmpty(), row.text("group_title").ifBlank { user?.text("title").orEmpty() },
                user?.text("title_color").orEmpty())
        }
        val next = page.optLong("next_ver")
        val hasMore = page.optBoolean("has_more")
        // A reset may lower the cursor, but repeating the same cursor must stop automatic requests.
        check(!hasMore || next > cursor || (page.optBoolean("reset") && next > 0 && next != cursor)) {
            "成员分页已重置或未前进，请重试加载"
        }
        check(!hasMore || next !in visitedCursors) { "成员分页重复，请重试加载" }
        visitedCursors += next
        members = merged.values.sortedWith(compareByDescending<MemberRow> { it.role }.thenBy { it.id })
        version = next
        more = hasMore
        loaded = true
    }
    suspend fun refresh() {
        info = access.call("chats.getInfo", params())
        visitedCursors.clear()
        loadMembers(0)
    }
    suspend fun reload() = com.yhchat.oldchat.cache.Reads.strictRefresh { refresh() }
    fun loadNext() {
        if (busy) return
        if (error.isNotBlank()) visitedCursors.clear()
        retryCursor = version
        busy = true
        error = ""
        val cursor = version
        scope.launch {
            try { com.yhchat.oldchat.cache.Reads.strictRefresh { loadMembers(cursor) } }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = e.message ?: "成员加载失败" }
            finally { busy = false }
        }
    }
    fun execute(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = ""
        retryCursor = null
        scope.launch {
            try { action() } catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = e.message ?: "操作失败" }
            finally { busy = false }
        }
    }
    LaunchedEffect(access, chat) { execute { com.yhchat.oldchat.cache.Reads.localOnly { refresh() }; reload() } }
    val role = info.optInt("my_role", info.optJSONObject("my_member")?.optInt("role") ?: 0)
    var isSearching by rememberSaveable { mutableStateOf(false) }
    var searchKeyword by rememberSaveable { mutableStateOf("") }
    BackHandler(isSearching) { isSearching = false; searchKeyword = "" }
    val nearEnd by remember {
        derivedStateOf {
            val layout = listState.layoutInfo
            val last = layout.visibleItemsInfo.lastOrNull()?.index ?: -1
            last >= 0 && last >= layout.totalItemsCount - 5
        }
    }
    // Loading and failures gate this effect. Only a successful advancing cursor may request another page.
    LaunchedEffect(nearEnd, version, busy, error, loaded, more) {
        if (nearEnd && loaded && more && !busy && error.isBlank()) loadNext()
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    if (!isSearching) {
                        Column {
                            Text(
                                text = "群成员",
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "已加载 ${members.size} 人",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    } else {
                        OutlinedTextField(
                            value = searchKeyword,
                            onValueChange = { searchKeyword = it },
                            placeholder = { Text("搜索群成员或 ID") },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = {
                        if (isSearching) {
                            isSearching = false
                            searchKeyword = ""
                        } else {
                            onBackClick()
                        }
                    }) {
                        Icon(
                            imageVector = if (isSearching) Icons.Default.Close else Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = if (isSearching) "取消搜索" else "返回"
                        )
                    }
                },
                actions = {
                    if (!isSearching) {
                        IconButton(onClick = { isSearching = true }) {
                            Icon(
                                imageVector = Icons.Default.Search,
                                contentDescription = "搜索"
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    scrolledContainerColor = MaterialTheme.colorScheme.background
                )
            )
        }
    ) { padding ->
        val filtered = remember(members, searchKeyword) {
            members.filter { it.name.contains(searchKeyword.trim(), ignoreCase = true) || it.id.toString().contains(searchKeyword.trim()) }
        }
        LazyColumn(Modifier.fillMaxSize().padding(padding), state = listState, contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (message.isNotBlank()) item { Text(message, color = MaterialTheme.colorScheme.primary) }
            if (!busy && !more && filtered.isEmpty() && error.isBlank()) item { Text(if (isSearching) "未找到成员" else "暂无成员") }
            items(filtered, key = { it.id }) { member ->
                MemberItem(member, role > member.role && !busy, { onUser(member.id) }, { selected = member })
            }
            item(key = "member-page") {
                when {
                    error.isNotBlank() -> Column {
                        Text(error, color = MaterialTheme.colorScheme.error)
                        TextButton(enabled = !busy, onClick = {
                            if (retryCursor != null) loadNext() else execute { reload() }
                        }) { Text("重试加载") }
                    }
                    busy -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    more -> Text("继续滚动自动加载更多", style = MaterialTheme.typography.bodySmall)
                    loaded -> Text("已加载全部 ${members.size} 名成员", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
    selected?.let { member ->
        fun operation(label: String, method: String, body: JSONObject) {
            selected = null
            confirm = GroupOperation("$label · ${member.name} (${member.id})", method, body)
        }
        fun target() = params().put("user_id", member.id)
        AlertDialog(onDismissRequest = { selected = null }, title = { Text(member.name) }, text = {
            Column {
                TextButton({ selected = null; onUser(member.id) }) { Text("查看资料") }
                if (role == 2 && member.role < 2 && !busy) {
                    val label = if (member.role == 1) "取消管理员" else "设为管理员"
                    TextButton({ operation(label, "chats.updateMember", target().put("role", if (member.role == 1) 0 else 1)) }) { Text(label) }
                    TextButton({ operation("转让群主", "chats.transferOwner", params().put("new_owner_id", member.id)) }) { Text("转让群主") }
                }
                if (role >= 1 && role > member.role && !busy) {
                    TextButton({ selected = null; muteTarget = member }) { Text(if (member.banned) "调整或解除禁言" else "禁言成员") }
                    TextButton({ operation("移出群聊", "chats.kick", target()) }) { Text("移出群聊") }
                }
            }
        }, confirmButton = { TextButton({ selected = null }) { Text("关闭") } })
    }
    muteTarget?.let { member ->
        AlertDialog(onDismissRequest = { muteTarget = null }, title = { Text("禁言 · ${member.name}") }, text = {
            Column {
                val durations = listOf("10 分钟" to 10, "1 小时" to 60, "12 小时" to 720, "1 天" to 1440, "7 天" to 10080, "30 天" to 43200)
                (if (member.banned) durations + ("解除禁言" to 0) else durations).forEach { (label, minutes) ->
                    TextButton(enabled = !busy, onClick = {
                        muteTarget = null
                        confirm = GroupOperation("${if (minutes == 0) label else "禁言 $label"} · ${member.name} (${member.id})", "chats.banMember",
                            params().put("user_id", member.id).put("minutes", minutes))
                    }) { Text(label) }
                }
            }
        }, confirmButton = { TextButton(onClick = { muteTarget = null }) { Text("取消") } })
    }
    confirm?.let { op ->
        AlertDialog(onDismissRequest = { confirm = null }, title = { Text("确认操作") }, text = { Text(op.label) },
            confirmButton = { TextButton(enabled = !busy, onClick = {
                confirm = null
                execute {
                    access.call(op.method, op.params)
                    message = "操作已完成"
                    retryCursor = null
                    reload()
                }
            }) { Text("确认") } }, dismissButton = { TextButton({ confirm = null }) { Text("取消") } })
    }
}
@Composable
private fun MemberItem(member: MemberRow, canManage: Boolean, onUser: () -> Unit, onManage: () -> Unit) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onUser),
        shape = RoundedCornerShape(24.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            AsyncImage(
                model = ImageUtils.createAvatarImageRequest(
                    context = LocalContext.current,
                    url = member.avatar
                ),
                contentDescription = member.name,
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape),
                contentScale = ContentScale.Crop
            )

            Spacer(modifier = Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = member.name,
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Medium
                    )

                    // 群主/管理员标签
                    when (member.role) {
                        2 -> {
                            Spacer(modifier = Modifier.width(8.dp))
                            Surface(
                                shape = MaterialTheme.shapes.small,
                                color = MaterialTheme.colorScheme.primary
                            ) {
                                Text(
                                    text = "群主",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onPrimary,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                        }
                        1 -> {
                            Spacer(modifier = Modifier.width(8.dp))
                            Surface(
                                shape = MaterialTheme.shapes.small,
                                color = MaterialTheme.colorScheme.secondary
                            ) {
                                Text(
                                    text = "管理员",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSecondary,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                        }
                    }

                }

                Text(
                    text = "ID: ${member.id}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                TitleLabel(member.title, member.color)
                if (member.banned) Text("已禁言", color = MaterialTheme.colorScheme.error)
            }
            if (canManage) IconButton(onClick = onManage) { Icon(Icons.Default.MoreVert, "管理成员") }
        }
    }
}
