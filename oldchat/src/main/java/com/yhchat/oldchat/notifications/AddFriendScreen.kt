@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package com.yhchat.oldchat.notifications

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.yhchat.oldchat.api.OldAccess
import com.yhchat.oldchat.api.findFriendUser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun AddFriendScreen(access: OldAccess, back: () -> Unit, profile: (Long) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    fun search() {
        if (busy || query.isBlank()) return
        busy = true; error = null
        scope.launch {
            try { profile(access.findFriendUser(query)) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = e.message ?: "查找失败，请重试" }
            finally { busy = false }
        }
    }
    Scaffold(topBar = { TopAppBar(title = { Text("添加好友") }, navigationIcon = {
        IconButton(back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") }
    }) }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).imePadding().verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(Icons.Default.PersonAdd, null, Modifier.size(64.dp), tint = MaterialTheme.colorScheme.primary)
            Text("查找好友", style = MaterialTheme.typography.headlineSmall)
            Text("输入对方的账号或 UID，打开个人主页发送好友申请。", color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedTextField(query, { query = it; error = null }, Modifier.fillMaxWidth(), label = { Text("账号或 UID") },
                leadingIcon = { Icon(Icons.Default.Search, null) }, singleLine = true, enabled = !busy,
                shape = MaterialTheme.shapes.extraLarge, isError = error != null,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { search() }))
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Button({ search() }, Modifier.fillMaxWidth().heightIn(min = 52.dp), enabled = !busy && query.isNotBlank()) {
                if (busy) LoadingIndicator(Modifier.size(24.dp)) else Text(if (error == null) "查找" else "重试查找")
            }
        }
    }
}
