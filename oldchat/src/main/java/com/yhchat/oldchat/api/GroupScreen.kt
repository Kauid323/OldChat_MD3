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
import com.yhchat.oldchat.GroupFilesActivity
import com.yhchat.oldchat.AvatarEditContract
import com.yhchat.oldchat.AvatarEditRequest
import com.yhchat.oldchat.destination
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
    val context = LocalContext.current
    val back = onClose
    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            TopAppBar(
                title = { Text(groupName.ifBlank { "群聊详情" }) },
                navigationIcon = {
                    IconButton(onClick = back) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                }
            )
        }
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            OldGroupContent(access, chat, groupName, owner, onHistory = {
                context.startActivity(context.destination<com.yhchat.oldchat.ChatSearchActivity>(owner)
                    .putExtra("chat", chat).putExtra("name", groupName).putExtra("type", 2))
            }, onLeave = onLeave, onUser = onUser)
        }
    }
}

@Composable
private fun OldGroupContent(access: OldAccess, chat: Long, groupName: String, owner: String,
                             onHistory: () -> Unit, onLeave: () -> Unit, onUser: (Long) -> Unit) {
    val context = LocalContext.current
    var preview by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var info by remember { mutableStateOf(JSONObject()) }
    var dialog by remember { mutableStateOf<Dialog?>(null) }
    var avatar by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf<GroupOperation?>(null) }
    var editing by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var invite by remember { mutableStateOf(false) }
    var requests by remember { mutableStateOf(false) }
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
    suspend fun reload() = com.yhchat.oldchat.cache.Reads.strictRefresh { refresh() }
    fun update(body: JSONObject, method: String = "chats.updateGroup") = execute {
        access.call(method, body)
        editing = null
        message = "已保存"
        reload()
    }
    val avatarEditor = rememberLauncherForActivityResult(AvatarEditContract()) { uri ->
        if (uri != null) execute {
            val id = access.upload(uri).toLong()
            access.call("chats.updateGroup", params().put("avatar_media_id", id).put("avatar_url", "ocmedia://pub/$id/orig"))
            message = "群头像已更新"
            reload()
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) avatarEditor.launch(AvatarEditRequest(owner, uri))
    }
    val membersLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        execute { reload() }
    }
    LaunchedEffect(access, chat) { execute { com.yhchat.oldchat.cache.Reads.localOnly { refresh() }; reload() } }
    val group = info.optJSONObject("chat")
    val ext = group?.optJSONObject("ext") ?: JSONObject()
    val role = info.optInt("my_role", info.optJSONObject("my_member")?.optInt("role") ?: 0)
    val myMember = info.optJSONObject("my_member")
    val nick = myMember?.text("group_nick").orEmpty().ifBlank { myMember?.optJSONObject("ext")?.text("group_nick").orEmpty() }
    val fields = mapOf("title" to "群名称", "announcement" to "群公告 / 群说明", "group_nick" to "我的群昵称")
    val title = ext.text("title").ifBlank { dialog?.title ?: groupName }
    val groupInfo = GroupDetail(chat.toString(), title, avatar, group?.optInt("member_count") ?: 0)
    if (preview && avatar.isNotBlank()) ImageViewer(listOf(avatar), 0, onDismiss = { preview = false })
    if (invite) GroupInviteDialog(access, chat, onClose = { invite = false }, onInvited = {
        invite = false
        message = it
        execute { reload() }
    })
    if (requests && role >= 1) GroupJoinRequestsDialog(access, chat, onClose = {
        requests = false
        execute { reload() }
    }, onUser = onUser, onReviewed = { execute { reload() } })
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = 16.dp)) {
        if (busy) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        if (message.isNotBlank()) item { Text(message, Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.primary) }
        if (error.isNotEmpty()) item {
            Text(error, Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.error)
            TextButton(enabled = !busy, onClick = { execute { reload() } }) { Text("重新加载") }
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
                    { SettingsItemCell(Icons.Default.PersonAdd, "邀请好友", "从好友列表多选邀请", { if (!busy && group != null) invite = true }) }
                )
            )
        }
        item {
            SettingsGroup("聊天设置", listOf(
                { SettingsItemCell(Icons.Default.Campaign, "群公告 / 群说明", (if (ext.optInt("announcement_mode") == 2) "【必读公告】" else "") + ext.text("announcement").ifBlank { "暂无群公告" }, {
                    if (!busy && role >= 1) editing = "announcement" else editing = "read_announcement"
                }) },
                { SettingsItemCell(Icons.Default.Edit, "我的群昵称", nick.ifBlank { "未设置" }, { if (!busy) editing = "group_nick" }) },
                { SettingsItemCell(Icons.Default.Search, "搜索聊天记录", "查找群内消息", onHistory) },
                { SettingsItemCell(Icons.Default.Folder, "群文件", "按文件名、类型或下载状态查找", {
                    context.startActivity(context.destination<GroupFilesActivity>(owner).putExtra("chat", chat))
                }) }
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
            actions.add { SettingsItemCell(Icons.Default.People, "管理员与成员管理", if (role == 2) "设置管理员、禁言、移出成员和转让群主" else "禁言或移出普通成员", {
                if (!busy) membersLauncher.launch(GroupMembersActivity.intent(context, owner, chat))
            }) }
            actions.add { SettingsItemCell(Icons.Default.FactCheck, "入群申请审核", "${info.optInt("pending_join_count")} 条待审核", {
                if (!busy) requests = true
            }) }
            if (role == 2) {
                actions.add { SettingsItemCell(Icons.Default.Edit, "群名称", title, { if (!busy) editing = "title" }) }
                actions.add { SettingsItemCell(Icons.Default.PhotoCamera, "更换群头像", "从相册选择图片", { if (!busy) picker.launch("image/*") }) }
            }
            mapOf("global_mute" to "全员禁言", "join_approval" to "入群审核", "discoverable" to "允许公开搜索").forEach { (key, label) ->
                actions.add {
                    GroupSwitchSettingsItem(Icons.Default.Settings, label, if (ext.optBoolean(key)) "已开启" else "已关闭",
                        ext.optBoolean(key), !busy, false) { update(params().put(key, it)) }
                }
            }
            SettingsGroup("群管理", actions)
        }
        if (group != null && !(role == 2 && ext.optBoolean("is_official"))) item {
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
        var announcementMode by remember(key) { mutableIntStateOf(ext.optInt("announcement_mode")) }
        AlertDialog(onDismissRequest = { editing = null }, title = { Text(fields.getValue(key)) }, text = {
            Column {
                if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
                OutlinedTextField(value, { value = it }, singleLine = key != "announcement", label = { Text(fields.getValue(key)) }, enabled = !busy)
                if (key == "announcement") Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(announcementMode == 2, { announcementMode = if (it) 2 else 0 }, enabled = !busy)
                    Text("设为必读公告")
                }
            }
        }, confirmButton = { TextButton(enabled = !busy && (key != "title" || value.isNotBlank()), onClick = {
            when (key) {
                "group_nick" -> update(params().put(key, value.trim()), "chats.updateMember")
                "announcement" -> update(params().put(key, value.trim()).put("announcement_mode", announcementMode))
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
                    if (op.method in setOf("chats.dissolve", "chats.leave")) onLeave() else reload()
                }
            }) { Text("确认") } }, dismissButton = { TextButton({ confirm = null }) { Text("取消") } })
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
