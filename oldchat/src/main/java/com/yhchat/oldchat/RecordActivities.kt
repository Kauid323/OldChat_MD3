@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package com.yhchat.oldchat

import android.widget.Toast
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.yhchat.canary.messaging.toChatMessage
import com.yhchat.canary.ui.chat.ChatActivity
import com.yhchat.canary.ui.chat.ChatComponents.MessageContentView
import com.yhchat.canary.ui.components.ImageViewer
import com.yhchat.canary.ui.components.rememberBooleanPreference
import com.yhchat.oldchat.api.*
import com.yhchat.oldchat.cache.Reads
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.*
import java.text.DateFormat
import java.util.Date

@AndroidEntryPoint
class CreateGroupActivity : AccountActivity() {
    @Composable override fun Content(owner: String) {
        OldCreateGroupScreen(owner, { finish() }, { id, name -> ChatActivity.start(this, owner, id, 2, name, null) })
    }
}

@AndroidEntryPoint
class ChatSearchActivity : AccountActivity() {
    @Composable override fun Content(owner: String) = Records(owner, true, false)
}

@AndroidEntryPoint
class ForwardDetailActivity : AccountActivity() {
    @Composable override fun Content(owner: String) = Records(owner, false, true)
}

@AndroidEntryPoint
class QuoteDetailActivity : AccountActivity() {
    @Composable override fun Content(owner: String) = Records(owner, false, false)
}

private data class Record(val row: Message, val target: Int? = null, val quoteImage: String? = null)

private fun OldChatApi.expand(session: Session, chat: Long, record: ForwardBundle): List<Record> {
    val sources = record.lines.mapIndexed { index, line -> line.source to index }.toMap()
    val messages = session.links.resolve(rpc, session, chat, record.lines.map { it.message })
    val refs = record.lines.map { if (it.quoteMedia > 0 && it.message.quote?.kind == "image") "ocmedia://$chat/${it.quoteMedia}/thumb" else "" }
    val urls = avatars(session, messages.map { it.avatar } + refs)
    return messages.mapIndexed { i, row ->
        val target = record.lines[i].quoteSource.takeIf { it.isNotBlank() }?.let { sources[it] }
        val image = target?.let { messages[it] }?.takeIf { it.type == 2 }?.media?.url ?: urls[refs[i]]
        Record(row.copy(avatar = urls[row.avatar].orEmpty()), target, image)
    }
}

@Composable
private fun AccountActivity.Records(owner: String, search: Boolean, forwarded: Boolean) {
    val chat = intent.getLongExtra("chat", 0)
    val seq = intent.getLongExtra("seq", 0)
    val type = intent.getIntExtra("type", 1)
    val name = intent.getStringExtra("name").orEmpty()
    val key = "$owner:$chat"
    val access = remember(key) { provider.access(key) }
    val path = remember { intent.getIntArrayExtra("path") ?: intArrayOf() }
    val recordKey = remember(key, seq, path) { "$key:$seq:forward:${path.joinToString(".")}" }
    var title by remember { mutableStateOf(if (search) "搜索聊天记录" else if (forwarded) "聊天记录" else "引用消息") }
    var input by rememberSaveable { mutableStateOf("") }
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableIntStateOf(0) }
    var rows by remember { mutableStateOf(emptyList<Record>()) }
    var before by remember { mutableLongStateOf(0L) }
    var generation by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(true) }
    var more by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var image by remember { mutableStateOf<String?>(null) }
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val quoteClickDirectJump by rememberBooleanPreference("chat_settings", "quote_click_direct_jump", true)
    val focus = LocalFocusManager.current
    val format = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) }
    fun submit() {
        focus.clearFocus(); query = input.trim(); before = 0; rows = emptyList(); more = false; generation++
    }
    fun locate(row: Message) = ChatActivity.startWithSearchTarget(this, key, type, name, "$key:${row.seq}", row.seq)
    LaunchedEffect(generation) {
        busy = true; error = ""
        val start = before
        val previous = if (start == 0L) emptyList() else rows
        suspend fun fetch() {
            val (recordTitle, result) = access.run { api, s ->
                val page = when {
                    !search -> {
                        require(seq in 1 until Long.MAX_VALUE)
                        listOf(api.history(s, chat, seq + 1).firstOrNull { it.seq == seq } ?: error("原消息不可用"))
                    }
                    query.isBlank() && filter == 0 -> api.history(s, chat, start)
                    else -> api.search(s, chat, query, start, filter)
                }
                if (forwarded) {
                    var bundle = page.single().forward ?: error("聊天记录已撤回或不可用")
                    for (i in path) bundle = bundle.lines.getOrNull(i)?.message?.forward ?: error("嵌套记录不可用")
                    bundle.title to api.expand(s, chat, bundle)
                } else {
                    val avatars = api.avatars(s, page.map { it.avatar })
                    null to page.filter { start == 0L || it.seq < start }.map { Record(it.copy(avatar = avatars[it.avatar].orEmpty())) }
                }
            }
            if (recordTitle != null) title = recordTitle
            rows = previous + result
            more = search && result.size >= OldChatApi.PAGE_SIZE
        }
        try {
            if (start == 0L) list.scrollToItem(0)
            Reads.localOnly { fetch() }
            fetch()
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = e.message ?: "读取消息失败" }
        finally { busy = false }
    }
    Scaffold(Modifier.nestedScroll(scroll.nestedScrollConnection), containerColor = MaterialTheme.colorScheme.surfaceContainer,
        topBar = { LargeTopAppBar(title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) }, scrollBehavior = scroll,
            navigationIcon = { IconButton({ finish() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") } },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).imePadding()) {
            if (search) {
                OutlinedTextField(input, { input = it }, Modifier.fillMaxWidth().padding(horizontal = 16.dp), shape = CircleShape,
                    singleLine = true, placeholder = { Text("搜索${name.ifBlank { "当前会话" }}的消息") },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { submit() }),
                    leadingIcon = { IconButton({ submit() }) { Icon(Icons.Default.Search, "搜索") } },
                    trailingIcon = { if (input.isNotBlank()) IconButton({ input = ""; submit() }) { Icon(Icons.Default.Close, "清空") } })
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("全部", "图片与视频", "链接", "名片与小程序", "文件", "语音").forEachIndexed { i, label ->
                        FilterChip(filter == i, { filter = i; submit() }, { Text(label) })
                    }
                }
            }
            LazyColumn(state = list, contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                itemsIndexed(rows, key = { _, record -> record.row.seq }) { index, record ->
                    val row = record.row
                    val model = remember(record, recordKey) {
                        val model = row.toChatMessage(key, type, owner.substringAfter(':').toLong())
                        if (!forwarded) model else model.copy(msgId = "$recordKey:$index", quoteMsgId = record.target?.toString(),
                            content = model.content.copy(quoteImageUrl = record.quoteImage))
                    }
                    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                        Row(Modifier.fillMaxWidth().padding(14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            AsyncImage(row.avatar, null, Modifier.size(40.dp).clip(CircleShape).clickable(enabled = row.senderId > 0) {
                                startActivity(destination<UserDetailActivity>(owner).putExtra("peer", row.senderId))
                            })
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(row.name, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                                if (row.createdMs > 0) Text(format.format(Date(row.createdMs)), style = MaterialTheme.typography.labelSmall)
                                MessageContentView(model,
                                    isMyMessage = false, onImageClick = { image = it }, onError = { Toast.makeText(this@Records, it, Toast.LENGTH_SHORT).show() },
                                    onQuoteMessageClick = { id ->
                                        if (forwarded) record.target?.let { scope.launch { list.animateScrollToItem(it) } }
                                        else id.substringAfterLast(':').toLongOrNull()?.takeIf { it > 0 }?.let { target ->
                                            if (quoteClickDirectJump) {
                                                ChatActivity.startWithSearchTarget(this@Records, key, type, name, "$key:$target", target)
                                            } else {
                                                startActivity(destination<QuoteDetailActivity>(owner).putExtra("chat", chat).putExtra("name", name)
                                                    .putExtra("type", type).putExtra("seq", target))
                                            }
                                        }
                                    }, openNested = if (!forwarded) null else ({
                                        startActivity(destination<ForwardDetailActivity>(owner).putExtra("chat", chat).putExtra("seq", seq)
                                            .putExtra("type", type).putExtra("path", path + index))
                                    }))
                                if (!forwarded && !row.deleted) TextButton({ locate(row) }) { Text("定位到聊天") }
                            }
                        }
                    }
                }
                item("end") {
                    when {
                        busy -> LinearProgressIndicator(Modifier.fillMaxWidth())
                        error.isNotEmpty() -> Column { Text(error); TextButton({ generation++ }) { Text("重试") } }
                        rows.isEmpty() -> Text("没有找到消息")
                        more -> LaunchedEffect(rows.size) { before = rows.last().row.seq; generation++ }
                    }
                }
            }
        }
    }
    image?.let { ImageViewer(it, { image = null }) }
}
