package com.yhchat.oldchat.api

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import com.yhchat.canary.ui.chat.media.AttachmentDownload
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
import com.yhchat.canary.ui.group.GroupMembersActivity
import com.yhchat.canary.ui.components.ImageViewer
import com.yhchat.canary.ui.components.imageViewerThumbnail
private data class GroupOperation(val label: String, val method: String, val params: JSONObject)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OldGroupDetailsScreen(
    access: OldAccess,
    chat: Long,
    groupName: String,
    onClose: () -> Unit,
    onUser: (Long) -> Unit,
    owner: String,
    onLeave: () -> Unit
) {
    var history by rememberSaveable(chat) { mutableStateOf(false) }
    val back: () -> Unit = { if (history) history = false else onClose() }
    BackHandler(onBack = back)
    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            TopAppBar(
                title = { Text(if (history) "聊天记录" else groupName.ifBlank { "群聊详情" }) },
                navigationIcon = {
                    IconButton(onClick = back) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                }
            )
        }
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            if (history) {
                OldChatHistory(access, chat, back, showHeader = false) { row ->
                    OldHistoryMessage(row, onUser)
                }
            } else {
                OldGroupContent(access, chat, groupName, owner, onHistory = { history = true }, onLeave = onLeave)
            }
        }
    }
}

@Composable
private fun OldHistoryMessage(message: Message, onUser: (Long) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        coil.compose.AsyncImage(
            model = message.avatar,
            contentDescription = "${message.name}的头像",
            modifier = Modifier.size(38.dp).clickable { onUser(message.senderId) }
        )
        Column(Modifier.weight(1f)) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(message.name, style = MaterialTheme.typography.labelMedium, modifier = Modifier.clickable { onUser(message.senderId) })
                TitleLabel(message.title, message.titleColor)
            }
            Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                    message.quote?.let { Text("${it.name}：${it.text}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    Text(message.displayText, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}

@Composable
private fun OldGroupContent(access: OldAccess, chat: Long, groupName: String, owner: String,
                            onHistory: () -> Unit, onLeave: () -> Unit) {
    val context = LocalContext.current
    var preview by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var info by remember { mutableStateOf(JSONObject()) }
    var dialog by remember { mutableStateOf<Dialog?>(null) }
    var avatar by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf<GroupOperation?>(null) }
    var editing by remember { mutableStateOf<String?>(null) }
    var files by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    fun params() = JSONObject().put("chat_id", chat)
    suspend fun refresh() {
        info = access.call("chats.getInfo", params())
        val ref = info.optJSONObject("chat")?.optJSONObject("ext")?.avatarRef().orEmpty()
        avatar = access.run { api, session -> api.avatars(session, listOf(ref))[ref].orEmpty() }
        dialog = access.run { api, session -> api.dialogs(session).firstOrNull { it.id == chat } }
    }
    fun execute(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = ""
        scope.launch {
            try { action() } catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = e.message ?: "操作失败" }
            finally { busy = false }
        }
    }
    fun update(body: JSONObject, method: String = "chats.updateGroup") = execute {
        access.call(method, body)
        refresh()
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) execute {
            val id = access.upload(uri).toLong()
            access.call("chats.updateGroup", params().put("avatar_media_id", id).put("avatar_url", "ocmedia://pub/$id/orig"))
            refresh()
        }
    }
    val membersLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        execute { refresh() }
    }
    LaunchedEffect(chat) { execute { com.yhchat.oldchat.cache.Reads.localOnly { refresh() }; refresh() } }
    if (files) {
        androidx.compose.ui.window.Dialog(onDismissRequest = { files = false }, properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
            Surface(Modifier.fillMaxSize()) { GroupFiles(access, chat) { files = false } }
        }
        return
    }
    val group = info.optJSONObject("chat")
    val ext = group?.optJSONObject("ext") ?: JSONObject()
    val role = info.optInt("my_role", info.optJSONObject("my_member")?.optInt("role") ?: 0)
    val nick = info.optJSONObject("my_member")?.optJSONObject("ext")?.text("group_nick").orEmpty()
    val fields = mapOf("title" to "群名称", "announcement" to "群公告", "group_nick" to "我的群昵称", "invite" to "邀请好友")
    val title = ext.text("title").ifBlank { dialog?.title ?: groupName }
    val groupInfo = GroupDetail(chat.toString(), title, avatar, group?.optInt("member_count") ?: 0)
    if (preview && avatar.isNotBlank()) ImageViewer(listOf(avatar), 0, onDismiss = { preview = false })
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = 16.dp)) {
        if (busy) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        if (error.isNotEmpty()) item {
            Text(error, Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.error)
            TextButton({ execute { refresh() } }) { Text("重试") }
        }
        item {
            val onShareClick: () -> Unit = {
                context.startActivity(android.content.Intent.createChooser(android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(android.content.Intent.EXTRA_TEXT, "$title · 群号 $chat")
                }, "分享群聊"))
            }
            SettingsGroup(
                title = "群聊",
                items = listOf(
                    {
                        GroupHeaderSettingsItem(
                            groupInfo = groupInfo,
                            onPreviewAvatar = { preview = true },
                            onCopyGroupId = {
                                val clipboardManager = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                                val clip = android.content.ClipData.newPlainText("groupId", groupInfo.groupId)
                                clipboardManager.setPrimaryClip(clip)
                                android.widget.Toast.makeText(context, "已复制群聊ID", android.widget.Toast.LENGTH_SHORT).show()
                            },
                            onShareClick = onShareClick
                        )
                    },
                    {
                        SettingsItemCell(
                            icon = Icons.Default.People,
                            title = "群成员",
                            subtitle = "${groupInfo.memberCount} 名成员",
                            onClick = {
                                membersLauncher.launch(GroupMembersActivity.intent(context, owner, chat))
                            }
                        )
                    },
                    { SettingsItemCell(Icons.Default.PersonAdd, "邀请好友", "通过好友用户 ID 邀请", { if (!busy) editing = "invite" }) }
                )
            )
        }
        item {
            SettingsGroup("聊天设置", listOf(
                { SettingsItemCell(Icons.Default.Campaign, "群公告", ext.text("announcement").ifBlank { "暂无群公告" }, {
                    if (!busy && role >= 1) editing = "announcement" else editing = "read_announcement"
                }) },
                { SettingsItemCell(Icons.Default.Edit, "我的群昵称", nick.ifBlank { "未设置" }, { if (!busy) editing = "group_nick" }) },
                { SettingsItemCell(Icons.Default.Search, "搜索聊天记录", "查找群内消息", onHistory) },
                { SettingsItemCell(Icons.Default.Folder, "群文件", "查看群文件和共享内容", { files = true }) }
            ))
        }
        dialog?.let { current -> item {
            SettingsGroup("消息通知", listOf(
                { GroupSwitchSettingsItem(Icons.Default.NotificationsOff, "免打扰", if (current.muted) "已开启" else "已关闭", current.muted, !busy, false) { value ->
                        execute {
                            access.run { api, session -> api.setMuted(session, current, value) }
                            dialog = current.copy(muted = value)
                        }
                } },
                { GroupSwitchSettingsItem(Icons.Default.Archive, "折叠会话", if (current.folded) "已折叠" else "未折叠", current.folded, !busy, false) { value ->
                        execute {
                            access.call("dialogs.setSettings", params().put("muted", current.muted).put("folded", value).put("mute_until", 0))
                            dialog = current.copy(folded = value)
                        }
                } }
            ))
        } }
        if (role >= 1) item {
            val actions = mutableListOf<@Composable () -> Unit>()
            if (role == 2) {
                actions.add { SettingsItemCell(Icons.Default.Edit, "群名称", title, { if (!busy) editing = "title" }) }
                actions.add { SettingsItemCell(Icons.Default.PhotoCamera, "更换群头像", "从相册选择图片", { if (!busy) picker.launch("image/*") }) }
            }
            mapOf("global_mute" to "全员禁言", "join_approval" to "入群审核", "discoverable" to "允许公开搜索").forEach { (key, label) ->
                if (role == 2 || key == "global_mute") actions.add {
                    GroupSwitchSettingsItem(Icons.Default.Settings, label, if (ext.optBoolean(key)) "已开启" else "已关闭",
                        ext.optBoolean(key), !busy, false) { update(params().put(key, it)) }
                }
            }
            SettingsGroup("群管理", actions)
        }
        if (group != null) item {
            SettingsGroup(items = listOf({ SettingsItemCell(Icons.Default.ExitToApp,
                if (role == 2) "解散群聊" else "退出群聊", if (role == 2) "解散后无法恢复" else "退出后将不再接收群消息", {
                    if (!busy) {
                        confirm = if (role == 2) GroupOperation("解散该群（无法恢复）", "chats.dissolve", params())
                        else GroupOperation("退出该群", "chats.leave", params())
                    }
                }, isDestructive = true) }))
        }
    }
    if (editing == "read_announcement") {
        AlertDialog(onDismissRequest = { editing = null }, title = { Text("群公告") },
            text = { Text(ext.text("announcement").ifBlank { "暂无群公告" }) },
            confirmButton = { TextButton({ editing = null }) { Text("关闭") } })
    } else
    editing?.let { key ->
        var value by remember(key) { mutableStateOf(if (key == "group_nick") nick else ext.text(key)) }
        AlertDialog(onDismissRequest = { editing = null }, title = { Text(fields.getValue(key)) }, text = {
            OutlinedTextField(value, { value = it }, singleLine = key != "announcement", label = { Text(if (key == "invite") "好友数字用户 ID" else fields.getValue(key)) })
        }, confirmButton = { TextButton(enabled = when (key) {
            "invite" -> (value.trim().toLongOrNull() ?: 0) > 0
            "title" -> value.isNotBlank()
            else -> true
        }, onClick = {
            editing = null
            when (key) {
                "invite" -> update(params().put("user_ids", JSONArray().put(value.trim().toLong())), "chats.invite")
                "group_nick" -> update(params().put(key, value.trim()), "chats.updateMember")
                else -> update(params().put(key, value.trim()))
            }
        }) { Text("确定") } }, dismissButton = { TextButton({ editing = null }) { Text("取消") } })
    }
    confirm?.let { op ->
        AlertDialog(onDismissRequest = { confirm = null }, title = { Text("确认操作") }, text = { Text(op.label) },
            confirmButton = { TextButton(enabled = !busy, onClick = {
                confirm = null
                execute {
                    access.call(op.method, op.params)
                    if (op.method in setOf("chats.dissolve", "chats.leave")) onLeave() else refresh()
                }
            }) { Text("确认") } }, dismissButton = { TextButton({ confirm = null }) { Text("取消") } })
    }
}
@Composable
private fun GroupFiles(access: OldAccess, chat: Long, close: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val download = remember(context) { AttachmentDownload(context) }
    val scope = rememberCoroutineScope()
    var input by remember { mutableStateOf("") }
    var keyword by remember { mutableStateOf("") }
    var rows by remember { mutableStateOf(emptyList<JSONObject>()) }
    var busy by remember { mutableStateOf(false) }
    var more by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    fun load(before: Long) {
        busy = true
        error = ""
        scope.launch {
            try {
                val page = access.call("messages.listFiles", JSONObject().put("chat_id", chat).put("keyword", keyword)
                    .put("before_seq", before).put("limit", 30).put("include_expired", false))
                val files = page.rows("files").filter { it.optLong("seq") > 0 && (before == 0L || it.optLong("seq") < before) }
                rows = (if (before == 0L) files else rows + files).distinctBy { it.optLong("seq") }.sortedByDescending { it.optLong("seq") }
                more = files.isNotEmpty() && page.optBoolean("has_more", files.size >= 30)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = e.message ?: "文件加载失败" }
            finally { busy = false }
        }
    }
    LaunchedEffect(chat) { load(0) }
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Row {
            TextButton(close) { Text("返回") }
            OutlinedTextField(input, { input = it }, Modifier.weight(1f), singleLine = true, label = { Text("群文件") })
            TextButton(enabled = !busy, onClick = { keyword = input.trim(); rows = emptyList(); load(0) }) { Text("搜索") }
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
        if (rows.isEmpty() && !busy && error.isBlank()) Text("暂无文件")
        LazyColumn {
            items(rows, key = { it.optLong("seq") }) { row ->
                ListItem(headlineContent = { Text(row.text("name").ifBlank { "文件" }) }, supportingContent = { Text("${row.optLong("size")} 字节") },
                    modifier = Modifier.clickable(enabled = !busy) {
                        scope.launch {
                            try {
                                val ref = "ocmedia://$chat/${row.getLong("media_id")}/orig"
                                val link = access.run { api, session -> api.avatars(session, listOf(ref))[ref] }
                                check(!link.isNullOrBlank()) { "文件不可用或已过期" }
                                download.openOrDownload(link, row.text("name"))
                            } catch (e: CancellationException) { throw e }
                            catch (_: Exception) { error = "无法打开该文件，请检查文件是否过期" }
                        }
                    })
            }
            if (more && rows.isNotEmpty()) item { TextButton(enabled = !busy, onClick = { load(rows.last().getLong("seq")) }) { Text("加载更多") } }
        }
    }
}
private data class GroupDetail(val groupId: String, val name: String, val avatarUrl: String, val memberCount: Int)
@Composable
private fun GroupHeaderSettingsItem(
    groupInfo: GroupDetail,
    onPreviewAvatar: () -> Unit,
    onCopyGroupId: () -> Unit,
    onShareClick: () -> Unit
) {
    SettingsCustomItem {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            AsyncImage(
                model = ImageUtils.createAvatarImageRequest(
                    context = LocalContext.current,
                    url = groupInfo.avatarUrl
                ),
                contentDescription = "群头像",
                modifier = Modifier
                    .size(60.dp)
                    .imageViewerThumbnail(groupInfo.avatarUrl)
                    .clip(CircleShape)
                    .clickable(enabled = groupInfo.avatarUrl.isNotBlank()) { onPreviewAvatar() },
                contentScale = ContentScale.Crop
            )

            Spacer(modifier = Modifier.width(16.dp))

            Column(
                modifier = Modifier
                    .weight(1f)
                    .animateContentSize()
            ) {
                Text(
                    text = groupInfo.name,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "ID: ${groupInfo.groupId}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.clickable(onClick = onCopyGroupId)
                )
                Text(
                    text = "${groupInfo.memberCount} 名成员",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            IconButton(onClick = onShareClick) {
                Icon(
                    imageVector = Icons.Default.Share,
                    contentDescription = "分享群聊",
                    tint = MaterialTheme.colorScheme.primary
                )
            }
        }
    }
}

@Composable
private fun GroupSwitchSettingsItem(
    icon: ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean,
    showLoading: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    SettingsCustomItem(onClick = if (enabled) ({ onCheckedChange(!checked) }) else null) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = title,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(24.dp)
            )
            Spacer(modifier = Modifier.width(16.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            if (showLoading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    strokeWidth = 2.dp
                )
            } else {
                Switch(
                    checked = checked,
                    onCheckedChange = if (enabled) onCheckedChange else null,
                    enabled = enabled
                )
            }
        }
    }
}
/**
 * 设置组容器 (SplicedColumnGroup 风格)
 */
@Composable
fun SettingsGroup(
    title: String? = null,
    items: List<@Composable () -> Unit>,
    modifier: Modifier = Modifier
) {
    if (items.isEmpty()) return

    Column(modifier = modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        if (!title.isNullOrEmpty()) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(start = 16.dp, bottom = 8.dp)
            )
        }

        val cornerRadius = 24.dp
        val smallRadius = 4.dp

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                items.forEachIndexed { index, item ->
                    val shape = when {
                        items.size == 1 -> RoundedCornerShape(cornerRadius)
                        index == 0 -> RoundedCornerShape(
                            topStart = cornerRadius,
                            topEnd = cornerRadius,
                            bottomStart = smallRadius,
                            bottomEnd = smallRadius
                        )
                        index == items.size - 1 -> RoundedCornerShape(
                            topStart = smallRadius,
                            topEnd = smallRadius,
                            bottomStart = cornerRadius,
                            bottomEnd = cornerRadius
                        )
                        else -> RoundedCornerShape(smallRadius)
                    }

                    Surface(
                        shape = shape,
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        item()
                    }
                }
            }
    }
}

/**
 * 标准设置项
 */
@Composable
fun SettingsItemCell(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    isDestructive: Boolean = false
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = title,
            modifier = Modifier.size(24.dp),
            tint = if (isDestructive) {
                MaterialTheme.colorScheme.error
            } else {
                MaterialTheme.colorScheme.primary
            }
        )

        Spacer(modifier = Modifier.width(16.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = if (isDestructive) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurface
                }
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        Icon(
            imageVector = Icons.AutoMirrored.Filled.ArrowForward,
            contentDescription = null,
            modifier = Modifier.size(16.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
        )
    }
}
/**
 * 自定义内容的设置项
 */
@Composable
fun SettingsCustomItem(
    onClick: (() -> Unit)? = null,
    title: String? = null,
    content: @Composable () -> Unit
) {
    if (onClick != null) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick)
        ) {
            content()
        }
    } else {
        Box(modifier = Modifier.fillMaxWidth()) {
            content()
        }
    }
}
