@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package com.yhchat.oldchat

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.yhchat.canary.ui.chat.ChatActivity
import com.yhchat.oldchat.api.*
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject

/** The receiving account owns every lookup and action, including cards inside forwarded records. */
@AndroidEntryPoint
class ContactCardActivity : AccountActivity() {
    @Composable override fun Content(owner: String) {
        val card = remember { parseContactCard(intent.getStringExtra("card").orEmpty()) }
        if (card == null) { LaunchedEffect(Unit) { finish() }; return }
        val access = remember(owner) { provider.access(owner) }
        val scope = rememberCoroutineScope()
        var preview by remember { mutableStateOf<ContactGroupPreview?>(null) }
        var self by remember { mutableStateOf("") }
        var busy by remember { mutableStateOf(false) }
        var problem by remember { mutableStateOf("") }
        var status by rememberSaveable { mutableIntStateOf(card.status) }
        var joined by rememberSaveable { mutableStateOf(false) }
        var pending by rememberSaveable { mutableStateOf(false) }
        // An interrupted write may have committed. Never replay it as part of loading/recomposition.
        var writeUnconfirmed by rememberSaveable { mutableStateOf(false) }
        var avatar by remember { mutableStateOf("") }
        var receipt by rememberSaveable { mutableStateOf("") }
        var reason by rememberSaveable { mutableStateOf("") }
        val member = joined || preview?.member == true
        val waiting = pending || preview?.pending == true
        val dissolved = preview?.dissolved == true
        val title = preview?.name ?: card.displayName
        val approval = preview?.approval ?: card.joinApproval
        val ownInvite = card.isInvite && self.isNotBlank() && self == card.inviteeId
        fun openGroup(id: Long) {
            require(id > 0) { "群名片缺少有效群号" }
            ChatActivity.start(this, owner, "$owner:$id", 2, title, preview?.avatar?.ifBlank { avatar } ?: avatar)
            finish()
        }
        fun perform(action: suspend () -> Unit) {
            if (busy) return
            busy = true; problem = ""
            scope.launch {
                try { action() }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) { problem = e.message ?: "无法打开名片" }
                finally { busy = false }
            }
        }
        fun load() = perform {
            if (!card.isGroup) {
                val uid = access.contactCardUser(card)
                startActivity(destination<UserDetailActivity>(owner).putExtra("peer", uid))
                finish()
            } else {
                self = access.run { _, session -> session.userId.toString() }
                preview = access.contactGroupPreview(card)
                avatar = preview?.avatar.orEmpty()
                if (!card.isInvite && preview?.member == true) openGroup(preview!!.id)
            }
        }
        fun respond(accept: Boolean) {
            if (!ownInvite || status != 0 || card.inviteId <= 0 || writeUnconfirmed || busy || dissolved) return
            perform {
                writeUnconfirmed = true
                val id = access.respondContactInvite(card.copy(status = status), accept)
                status = if (accept) 1 else 2
                receipt = if (accept) "已同意加入群聊" else "已拒绝群聊邀请"
                writeUnconfirmed = false
                if (accept) {
                    joined = true
                    if (id > 0) openGroup(id)
                }
            }
        }
        fun joinGroup() {
            if (card.isInvite || member || waiting || dissolved || writeUnconfirmed || busy || preview == null) return
            perform {
                writeUnconfirmed = true
                val entry = Entry(card.id, title, avatar, JSONObject().put("join_approval", approval))
                val result = access.join(entry, reason)
                joined = result.member; pending = result.pending
                writeUnconfirmed = false
                receipt = if (pending) "入群申请已提交，等待群主或管理员审核" else "已加入群聊"
                if (joined) openGroup(card.id.toLong())
            }
        }
        LaunchedEffect(card) { load() }
        Scaffold(topBar = { TopAppBar(title = { Text(if (card.isInvite) "群聊邀请" else if (card.isGroup) "群名片" else "个人名片") },
            navigationIcon = { IconButton(onClick = { finish() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") } },
            actions = { TextButton(onClick = { load() }, enabled = !busy) { Text("刷新") } }) }) { padding ->
            Column(Modifier.fillMaxSize().padding(padding).imePadding().verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)) {
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                Surface(shape = RoundedCornerShape(32.dp), color = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer) {
                    Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Surface(shape = RoundedCornerShape(24.dp), modifier = Modifier.size(88.dp)) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(if (card.isGroup) Icons.Default.Groups else Icons.Default.Person, null, Modifier.size(40.dp))
                                if (avatar.isNotBlank()) AsyncImage(avatar, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                            }
                        }
                        Text(title, style = MaterialTheme.typography.headlineSmall)
                        Text(card.copy(status = status).label, style = MaterialTheme.typography.labelLarge)
                        if (card.isGroup) Text("群号 ${card.id}" + (preview?.memberCount ?: card.memberCount).takeIf { it > 0 }?.let { " · $it 人" }.orEmpty())
                        Text(card.description, style = MaterialTheme.typography.bodyMedium)
                        if (card.sharerName.isNotBlank()) Text("由 ${card.sharerName} 分享", style = MaterialTheme.typography.bodySmall)
                    }
                }
                if (problem.isNotBlank()) Text(problem, color = MaterialTheme.colorScheme.error)
                if (receipt.isNotBlank()) Text(receipt, color = MaterialTheme.colorScheme.primary)
                if (writeUnconfirmed) Text("请求结果尚未确认，请返回会话刷新后核对状态。", color = MaterialTheme.colorScheme.onSurfaceVariant)
                when {
                    !card.isGroup -> if (!busy) Button(onClick = { load() }) { Text("重试打开资料") }
                    dissolved -> Text("该群聊已解散")
                    member -> Button(onClick = { openGroup(preview?.id ?: card.id.toLong()) }, enabled = !busy) { Text("进入群聊") }
                    card.isInvite -> when {
                        status == 2 -> Text(if (ownInvite) "你已拒绝该群聊邀请" else "对方已拒绝该群聊邀请")
                        status == 1 -> Text("邀请已同意，可刷新群资料查看加入状态")
                        ownInvite && status == 0 && card.inviteId > 0 -> Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            OutlinedButton(onClick = { respond(false) }, enabled = !busy && !writeUnconfirmed) { Text("拒绝") }
                            Button(onClick = { respond(true) }, enabled = !busy && !writeUnconfirmed) { Text("同意加入") }
                        }
                        self.isNotBlank() -> Text("已发送入群邀请，等待对方确认")
                    }
                    waiting -> Text("入群申请已提交，等待群主或管理员审核")
                    preview != null -> {
                        if (approval) OutlinedTextField(reason, { reason = it.take(60) }, Modifier.fillMaxWidth(),
                            label = { Text("申请理由（选填）") }, supportingText = { Text("${reason.length}/60") }, enabled = !busy && !writeUnconfirmed)
                        Button(onClick = { joinGroup() }, enabled = !busy && !writeUnconfirmed) { Text(if (approval) "申请加入" else "加入群聊") }
                    }
                }
            }
        }
    }
}
