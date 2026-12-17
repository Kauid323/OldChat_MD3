package com.yhchat.oldchat.api

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.FastOutSlowInEasing
import com.yhchat.oldchat.cache.*
import kotlinx.coroutines.CoroutineScope
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import coil.compose.AsyncImage
import com.yhchat.canary.messaging.ChatProvider
import com.yhchat.oldchat.AvatarEditContract
import com.yhchat.oldchat.AvatarEditRequest
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject

internal class AccountPanelState(val access: OldAccess, private val scope: CoroutineScope) {
    private var avatarSource by mutableStateOf("" to "")
    val avatarReference get() = avatarSource.first
    val avatar get() = avatarSource.second
    var data by mutableStateOf(JSONObject())
    var busy by mutableStateOf(false)
    var status by mutableStateOf("")
    var remaining by mutableIntStateOf(-1)
    private var cache: AccountCache? = null
    private var revision = -1L
    private var loadedAt = 0L
    private var checking = false

    private suspend fun refresh() {
        val (store, version, result) = access.run { api, session ->
            Triple(session.cache, session.cache.profileRevision, api.rpc.call("users.me", JSONObject(), session.token))
        }
        data = result
        val ref = result.optJSONObject("user")?.avatarRef().orEmpty().ifBlank { result.avatarRef() }
        val url = if (ref.isBlank()) "" else access.run { api, session -> api.avatars(session, listOf(ref))[ref].orEmpty() }
        // Publish the stable media identity and its resolved URL together.
        avatarSource = ref to url
        remaining = result.optInt("scratch_remaining", -1)
        if (remaining < 0) {
            val info = access.call("me.scratch.status")
            remaining = info.optInt("remaining", info.optInt("remaining_count", -1))
        }
        if (!Reads.local) {
            cache = store
            revision = version
            loadedAt = System.currentTimeMillis()
        }
    }

    fun enter() {
        val now = System.currentTimeMillis()
        if (busy || checking || (cache?.profileRevision == revision && now - loadedAt in 0 until ACCOUNT_TTL &&
                rewardDay(loadedAt) == rewardDay(now))) return
        checking = true
        scope.launch {
            try {
                if (data.length() == 0) Reads.localOnly { refresh() }
                busy = data.length() == 0
                refresh()
                status = ""
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { status = e.message ?: "加载资料失败" }
            finally { busy = false; checking = false }
        }
    }
    fun reload() = perform(false) { Reads.force { refresh() }; "" }
    fun perform(change: Boolean = true, action: suspend () -> String) {
        if (busy || checking) return
        busy = true
        status = ""
        scope.launch {
            try {
                status = action()
                if (change) {
                    refresh()
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { status = listOf(status, e.message ?: "操作失败").filter(String::isNotBlank).joinToString(" · ") }
            finally { busy = false }
        }
    }
}

@Composable
internal fun AccountPanelState.OldAccountPanel(provider: ChatProvider, account: String,
    avatarColors: AvatarCardColors?, profile: () -> Unit, shortcuts: @Composable () -> Unit) {
    var editing by remember { mutableStateOf(false) }
    var uid by remember { mutableStateOf<String?>(null) }
    var titles by remember { mutableStateOf<List<JSONObject>?>(null) }
    var scratch by remember { mutableStateOf(false) }
    androidx.lifecycle.compose.LifecycleResumeEffect(this) { enter(); onPauseOrDispose { } }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { photo ->
        if (photo != null) perform {
            val id = access.upload(photo)
            access.call("users.updateProfile", JSONObject().put("cover_url", "ocmedia://pub/$id/orig"))
            "封面已更新"
        }
    }
    val user = data.optJSONObject("user") ?: data
    fun field(key: String) = data.text(key).ifBlank { user.text(key) }.ifBlank { "—" }
    val checked = data.optBoolean("checked_in_today", user.optBoolean("checked_in_today"))
    val avatarEditor = rememberLauncherForActivityResult(AvatarEditContract()) { photo ->
        if (photo != null) perform { provider.editProfile(account, null, null, photo); "头像已更新" }
    }
    val avatarPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { photo ->
        if (photo != null) avatarEditor.launch(AvatarEditRequest(account, photo))
    }
    val baseColors = MaterialTheme.colorScheme
    // Key by account so a new login never briefly displays another user's palette.
    val animatedColors = key(account) {
        val container by animateColorAsState(avatarColors?.container ?: baseColors.primaryContainer,
            animationSpec = tween(550, easing = FastOutSlowInEasing), label = "avatarCardContainer")
        val content by animateColorAsState(avatarColors?.onContainer ?: baseColors.onPrimaryContainer,
            animationSpec = tween(550, easing = FastOutSlowInEasing), label = "avatarCardContent")
        container to content
    }
    Surface(onClick = profile, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        shape = MaterialTheme.shapes.extraLarge,
        color = animatedColors.first,
        contentColor = animatedColors.second) {
        Column(Modifier.animateContentSize().padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Crossfade(avatar, label = "profileAvatar") { url ->
                    if (url.isBlank()) Icon(Icons.Default.AccountCircle, null, Modifier.size(68.dp))
                    else AsyncImage(url, "头像", Modifier.size(68.dp).clip(CircleShape), contentScale = ContentScale.Crop)
                }
                Column(Modifier.weight(1f)) {
                    Text(user.name().ifBlank { "个人资料" }, style = MaterialTheme.typography.headlineSmall,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("旧聊号 ${user.text("uid_code").ifBlank { user.text("ncuid") }.ifBlank { account.substringAfter(':') }}")
                    Text("查看个人资料与朋友圈", style = MaterialTheme.typography.bodySmall)
                }
                Icon(Icons.Default.ChevronRight, null)
            }
            Row(Modifier.fillMaxWidth()) {
                listOf("旧币" to field("coins"), "信誉分" to field("reputation_score"), "连续签到" to "${field("checkin_streak")} 天").forEach { (label, value) ->
                    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                        Crossfade(value, label = "profileValue") { Text(it, style = MaterialTheme.typography.titleLarge) }
                        Text(label, style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
    }
    AnimatedVisibility(busy) { LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 28.dp)) }
    AnimatedVisibility(status.isNotBlank()) {
        Text(status, Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
    }
    shortcuts()
    SettingsGroup("个人资料", listOf(
        { SettingsItemCell(Icons.Default.Edit, "昵称与签名", user.text("bio").ifBlank { "编辑个人资料" }, { if (!busy) editing = true }) },
        { SettingsItemCell(Icons.Default.AccountCircle, "更换头像", "选择图片后自由裁切、旋转和缩放", { if (!busy) avatarPicker.launch("image/*") }) },
        { SettingsItemCell(Icons.Default.Photo, "朋友圈封面", "从相册选择个人主页封面", { if (!busy) picker.launch("image/*") }) },
        { SettingsItemCell(Icons.Default.Badge, "修改旧聊号", "当前 UID ${field("uid_code")} · 每 30 天可修改一次", { if (!busy) uid = "" }) },
        { SettingsItemCell(Icons.Default.MilitaryTech, "我的称号", user.text("title").ifBlank { "查看和佩戴已获得的称号" }, {
            perform(false) { titles = access.call("titles.catalog").rows("owned"); "" }
        }) }
    ))
    SettingsGroup("每日奖励", listOf(
        { SettingsItemCell(Icons.Default.EventAvailable, if (checked) "今日已签到" else "每日签到", "连续签到 ${field("checkin_streak")} 天", {
            if (!checked) perform { access.call("me.checkin"); "签到成功" }
        }) },
        { SettingsItemCell(Icons.Default.Redeem, "每日刮刮乐", when {
            remaining == 0 -> "今日次数已用完"
            remaining > 0 -> "今日还可刮 $remaining 次"
            else -> "刮开领取旧币奖励"
        }, { if (!busy && remaining != 0) scratch = true }) }
    ))
    if (editing) {
        var name by remember { mutableStateOf(user.name()) }
        var bio by remember { mutableStateOf(user.text("bio").ifBlank { user.text("signature") }) }
        AlertDialog({ editing = false }, title = { Text("编辑个人资料") }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(name, { name = it }, singleLine = true, label = { Text("昵称") })
                OutlinedTextField(bio, { bio = it }, maxLines = 5, label = { Text("个性签名") })
            }
        }, confirmButton = { TextButton(enabled = name.isNotBlank(), onClick = {
            editing = false
            perform { provider.editProfile(account, name.trim(), bio.trim(), null); "资料已保存" }
        }) { Text("保存") } }, dismissButton = { TextButton({ editing = false }) { Text("取消") } })
    }
    uid?.let { value ->
        val valid = value.matches(Regex("[A-Za-z0-9]{3,20}")) && value.any { it.isDigit() } && value != field("uid_code")
        AlertDialog(onDismissRequest = { uid = null }, title = { Text("修改 UID") }, text = {
            Column {
                Text("当前 UID ${field("uid_code")}。修改后 30 天内不能再次修改。")
                OutlinedTextField(value, { uid = it.trim() }, singleLine = true, label = { Text("3–20 位字母和数字，须含数字") })
            }
        }, confirmButton = { TextButton(enabled = valid, onClick = {
            uid = null
            perform { access.call("users.updateUid", JSONObject().put("uid_code", value)); "UID 已修改" }
        }) { Text("确认修改") } }, dismissButton = { TextButton({ uid = null }) { Text("取消") } })
    }
    titles?.let { owned ->
        AlertDialog(onDismissRequest = { titles = null }, title = { Text("我的称号") }, text = {
            if (owned.isEmpty()) Text("暂无已获得的称号") else LazyColumn(Modifier.heightIn(max = 400.dp)) {
                items(owned) { item ->
                    val equipped = item.optBoolean("equipped")
                    ListItem(headlineContent = { TitleLabel(item.text("name"), item.text("color")) },
                        colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
                        trailingContent = { Text(if (equipped) "卸下" else "佩戴") }, modifier = Modifier.clickable {
                            titles = null
                            perform {
                                access.call("titles.equip", JSONObject().put("title_id", if (equipped) "" else item.getString("title_id")))
                                "称号已更新"
                            }
                        })
                }
            }
        }, confirmButton = { TextButton({ titles = null }) { Text("关闭") } })
    }
    if (scratch) AlertDialog(onDismissRequest = { scratch = false }, title = { Text("每日刮刮乐") },
        text = { Text(if (remaining > 0) "今天还可刮 $remaining 次" else "刮开查看今天的旧币奖励") },
        confirmButton = { Button({ scratch = false; perform {
            val result = access.call("me.scratch.play")
            "获得 ${result.optInt("total_reward")} 旧币"
        } }) { Text("刮开") } }, dismissButton = { TextButton({ scratch = false }) { Text("取消") } })
}
