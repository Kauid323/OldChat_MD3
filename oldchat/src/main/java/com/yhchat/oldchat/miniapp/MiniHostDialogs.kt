package com.yhchat.oldchat.miniapp

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** Host-owned confirmation, kept outside Lua view trees so scripts cannot press Send. */
@Composable
internal fun MiniHostDialogs(services: MiniHostServices) {
    val request by services.shareRequest.collectAsState()
    request?.let { current -> key(current.token) {
        var selected by remember { mutableStateOf(emptySet<Long>()) }
        var content by remember { mutableStateOf(current.content) }
        var visibility by remember { mutableIntStateOf(0) }
        var search by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { services.cancelShare(current) },
            title = { Text(if (current.moment) "分享到朋友圈" else "转发给朋友") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainer) {
                        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(current.title, style = MaterialTheme.typography.titleMedium)
                            if (current.description.isNotBlank()) Text(current.description, style = MaterialTheme.typography.bodyMedium)
                            Text("小程序 · ${current.appName}", style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    if (current.moment) {
                        OutlinedTextField(content, { if (it.length <= 10000) content = it },
                            Modifier.fillMaxWidth(), enabled = !current.busy, minLines = 2, maxLines = 5,
                            label = { Text("这一刻的想法（选填）") })
                        Text("谁可以看", style = MaterialTheme.typography.labelLarge)
                        listOf("所有人", "仅好友", "仅自己").forEachIndexed { index, text ->
                            Row(Modifier.fillMaxWidth().clickable(enabled = !current.busy) { visibility = index },
                                verticalAlignment = Alignment.CenterVertically) {
                                RadioButton(visibility == index, onClick = { visibility = index }, enabled = !current.busy)
                                Text(text)
                            }
                        }
                    } else {
                        OutlinedTextField(search, { search = it }, Modifier.fillMaxWidth(),
                            singleLine = true, enabled = !current.busy, label = { Text("搜索聊天") })
                        val targets = current.targets.filter { it.name.contains(search, ignoreCase = true) }
                        if (targets.isEmpty()) Text("没有可选择的聊天")
                        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 280.dp)) {
                            items(targets, key = { it.id }) { target ->
                                fun toggle() { selected = if (target.id in selected) selected - target.id else selected + target.id }
                                Row(Modifier.fillMaxWidth().clickable(enabled = !current.busy) { toggle() }.padding(vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically) {
                                    Checkbox(target.id in selected, onCheckedChange = { toggle() }, enabled = !current.busy)
                                    Text(target.name + if (target.group) "（群聊）" else "")
                                }
                            }
                        }
                    }
                    if (current.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                TextButton(onClick = { services.submitShare(current, selected, content, visibility) },
                    enabled = !current.busy && (current.moment || selected.isNotEmpty())) {
                    Text(if (current.busy) "正在发送" else if (current.moment) "发表" else "发送（${selected.size}）")
                }
            },
            dismissButton = { TextButton(onClick = { services.cancelShare(current) }, enabled = !current.busy) { Text("取消") } }
        )
    } }
}
