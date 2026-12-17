@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package com.yhchat.oldchat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.yhchat.oldchat.api.*
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@AndroidEntryPoint
class SendContactCardActivity : AccountActivity() {
    @Composable override fun Content(owner: String) {
        val chat = remember { intent.getStringExtra("chat").orEmpty() }
        val type = remember { intent.getIntExtra("type", 1) }
        val name = remember { intent.getStringExtra("name").orEmpty().ifBlank { "当前会话" } }
        if (chat.substringBeforeLast(':') != owner || chat.substringAfterLast(':').toLongOrNull()?.let { it > 0 } != true || type !in 1..2) {
            LaunchedEffect(Unit) { finish() }; return
        }
        val access = remember(owner) { provider.access(owner) }
        val scope = rememberCoroutineScope()
        var cards by remember { mutableStateOf(emptyList<OutgoingCard>()) }
        var query by rememberSaveable { mutableStateOf("") }
        var tab by rememberSaveable { mutableIntStateOf(0) }
        var selected by remember { mutableStateOf<OutgoingCard?>(null) }
        var loading by remember { mutableStateOf(false) }
        var busy by remember { mutableStateOf(false) }
        var problem by remember { mutableStateOf("") }
        var submitted by rememberSaveable { mutableStateOf(false) }
        val randomId = rememberSaveable { outgoingCardRandomId() }
        fun load() {
            if (loading || busy || submitted) return
            loading = true; problem = ""
            scope.launch {
                try { cards = access.outgoingCards(chat, type) }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) { problem = e.message ?: "读取名片列表失败" }
                finally { loading = false }
            }
        }
        fun send(card: OutgoingCard) {
            if (busy || submitted) return
            submitted = true; busy = true; problem = ""
            scope.launch {
                try {
                    access.sendNewContactCard(chat, type, card, randomId)
                    setResult(RESULT_OK); finish()
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { problem = e.message ?: "发送结果未确认" }
                finally { busy = false; selected = null }
            }
        }
        LaunchedEffect(Unit) { load() }
        val shown = cards.filter { (tab == 0 || (tab == 1 && it.kind == "user") || (tab == 2 && it.kind == "group")) &&
            (query.isBlank() || it.name.contains(query, true) || it.id.toString().contains(query) || it.code.contains(query, true)) }
        Scaffold(topBar = { TopAppBar(title = { Text("选择名片") }, navigationIcon = {
            IconButton(onClick = { finish() }, enabled = !busy) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") }
        }) }) { padding ->
            Column(Modifier.fillMaxSize().padding(padding).imePadding(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("发送给 $name", Modifier.padding(horizontal = 20.dp), style = MaterialTheme.typography.bodyMedium)
                OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                    label = { Text("搜索好友或群聊") }, singleLine = true, enabled = !busy && !submitted)
                Row(Modifier.padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("全部", "个人", "群聊").forEachIndexed { index, label ->
                        FilterChip(tab == index, { tab = index }, { Text(label) }, enabled = !busy && !submitted)
                    }
                }
                if (loading || busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (problem.isNotBlank()) Text(problem, Modifier.padding(horizontal = 20.dp), color = MaterialTheme.colorScheme.error)
                if (submitted && !busy) {
                    Text("请求已提交，请返回聊天核对名片。此页面不会重复发送。", Modifier.padding(horizontal = 20.dp))
                    Button(onClick = { setResult(RESULT_OK); finish() }, modifier = Modifier.padding(horizontal = 20.dp)) { Text("返回聊天核对") }
                } else if (!loading && cards.isEmpty()) {
                    TextButton(onClick = { load() }, modifier = Modifier.padding(horizontal = 20.dp)) { Text("重试读取名片") }
                }
                LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(shown, key = { it.key }) { card ->
                        Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer,
                            modifier = Modifier.fillMaxWidth().clickable(enabled = !loading && !busy && !submitted) { selected = card }) {
                            Row(Modifier.padding(14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                OutgoingCardAvatar(card)
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(card.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(card.label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                    if (!loading && shown.isEmpty() && cards.isNotEmpty()) item { Text("没有匹配的名片") }
                }
            }
        }
        selected?.let { card ->
            AlertDialog(onDismissRequest = { if (!busy) selected = null }, title = { Text("发送名片") }, text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("将以下名片发送给「$name」")
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutgoingCardAvatar(card)
                        Column { Text(card.name, style = MaterialTheme.typography.titleMedium); Text(card.label) }
                    }
                }
            }, confirmButton = { Button(onClick = { send(card) }, enabled = !busy && !submitted) { Text("发送") } },
                dismissButton = { TextButton(onClick = { selected = null }, enabled = !busy) { Text("取消") } })
        }
    }
}

@Composable
private fun OutgoingCardAvatar(card: OutgoingCard) {
    Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.size(48.dp)) {
        Box(contentAlignment = Alignment.Center) {
            Icon(if (card.kind == "group") Icons.Default.Groups else Icons.Default.Person, null,
                tint = MaterialTheme.colorScheme.onSecondaryContainer)
            if (card.avatar.isNotBlank()) AsyncImage(card.avatar, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
    }
}
