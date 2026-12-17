@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package com.yhchat.oldchat

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CardGiftcard
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.yhchat.oldchat.api.*
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@AndroidEntryPoint
class SendRedPacketActivity : AccountActivity() {
    @Composable override fun Content(owner: String) {
        val chat = remember { intent.getStringExtra("chat").orEmpty() }
        val type = remember { intent.getIntExtra("type", 1) }
        val name = remember { intent.getStringExtra("name").orEmpty().ifBlank { "当前会话" } }
        if (chat.substringBeforeLast(':') != owner || chat.substringAfterLast(':').toLongOrNull()?.let { it > 0 } != true || type !in 1..2) {
            LaunchedEffect(Unit) { finish() }; return
        }
        val access = remember(owner) { provider.access(owner) }
        val scope = rememberCoroutineScope()
        var amount by rememberSaveable { mutableStateOf("") }
        var count by rememberSaveable { mutableStateOf(if (type == 2) "2" else "1") }
        var title by rememberSaveable { mutableStateOf("") }
        var balance by remember { mutableStateOf<Long?>(null) }
        var loadingBalance by remember { mutableStateOf(false) }
        var balanceError by remember { mutableStateOf("") }
        var problem by remember { mutableStateOf("") }
        var busy by remember { mutableStateOf(false) }
        var submitted by rememberSaveable { mutableStateOf(false) }
        var confirm by remember { mutableStateOf(false) }
        val coins = amount.toLongOrNull()
        val packets = if (type == 2) count.toIntOrNull() else 1
        val validation = when {
            coins == null || coins !in 1..Int.MAX_VALUE.toLong() -> "请输入 1 至 ${Int.MAX_VALUE} 的整数旧币数量"
            packets == null || packets <= 0 -> "请输入有效的红包个数"
            balance != null && coins > balance!! -> "余额不足"
            else -> ""
        }
        fun loadBalance() {
            if (loadingBalance || busy) return
            loadingBalance = true; balanceError = ""
            scope.launch {
                try { balance = access.redPacketBalance() }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) { balanceError = e.message ?: "余额读取失败" }
                finally { loadingBalance = false }
            }
        }
        fun send() {
            if (busy || submitted || validation.isNotBlank()) return
            submitted = true; busy = true; problem = ""; confirm = false
            scope.launch {
                try {
                    access.sendNewRedPacket(chat, type, requireNotNull(coins), requireNotNull(packets), title)
                    setResult(RESULT_OK); finish()
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { problem = e.message ?: "发送结果未确认" }
                finally { busy = false }
            }
        }
        LaunchedEffect(Unit) { loadBalance() }
        Scaffold(topBar = { TopAppBar(title = { Text("发红包") }, navigationIcon = {
            IconButton(onClick = { finish() }, enabled = !busy) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") }
        }) }) { padding ->
            Column(Modifier.fillMaxSize().padding(padding).imePadding().verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.tertiaryContainer,
                    contentColor = MaterialTheme.colorScheme.onTertiaryContainer) {
                    Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Default.CardGiftcard, null, Modifier.size(40.dp))
                        Text("发送给 $name", style = MaterialTheme.typography.titleMedium)
                        Text("${coins ?: 0} 旧币", style = MaterialTheme.typography.headlineMedium)
                        Text(balance?.let { "余额 $it 旧币" } ?: "余额待查询", style = MaterialTheme.typography.bodyMedium)
                    }
                }
                OutlinedTextField(amount, { amount = it.filter(Char::isDigit).take(10) }, Modifier.fillMaxWidth(),
                    label = { Text("总金额（整数旧币）") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true, enabled = !submitted && !busy)
                if (type == 2) OutlinedTextField(count, { count = it.filter(Char::isDigit).take(10) }, Modifier.fillMaxWidth(),
                    label = { Text("红包个数") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true, enabled = !submitted && !busy)
                OutlinedTextField(title, { title = it }, Modifier.fillMaxWidth(), label = { Text("祝福语（选填）") },
                    placeholder = { Text("恭喜发财，大吉大利") }, maxLines = 3, enabled = !submitted && !busy)
                if (balanceError.isNotBlank()) Text(balanceError, color = MaterialTheme.colorScheme.error)
                if (loadingBalance || busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (problem.isNotBlank()) Text(problem, color = MaterialTheme.colorScheme.error)
                if (submitted && !busy) {
                    Text("请求已提交，请返回聊天核对红包与余额。此页面不会重复发送。", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Button(onClick = { setResult(RESULT_OK); finish() }) { Text("返回聊天核对") }
                } else {
                    if (amount.isNotBlank() && validation.isNotBlank()) Text(validation, color = MaterialTheme.colorScheme.error)
                    Button(onClick = { confirm = true }, enabled = !busy && validation.isBlank(), modifier = Modifier.fillMaxWidth()) { Text("塞进红包") }
                    TextButton(onClick = { loadBalance() }, enabled = !busy && !loadingBalance) { Text("刷新余额") }
                }
            }
        }
        if (confirm) AlertDialog(onDismissRequest = { confirm = false }, title = { Text("确认发红包") },
            text = { Text("向「$name」发送共 $coins 旧币、$packets 个红包？") },
            confirmButton = { Button(onClick = { send() }) { Text("确认发送") } },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("取消") } })
    }
}
