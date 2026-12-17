@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package com.yhchat.oldchat

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.yhchat.oldchat.api.*
import com.yhchat.oldchat.miniapp.MiniAppPlayer
import com.yhchat.oldchat.miniapp.MiniHostServices
import com.yhchat.oldchat.miniapp.MiniPackage
import com.yhchat.oldchat.miniapp.MiniPackages
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.*
import org.json.JSONObject

/** Reuses the installed Lua runtime and the store's verified download/install path. */
@AndroidEntryPoint
class MiniAppMessageActivity : AccountActivity() {
    @Composable override fun Content(owner: String) {
        val appId = remember { intent.getStringExtra("app_id").orEmpty() }
        val name = remember { intent.getStringExtra("name").orEmpty().ifBlank { appId } }
        val requiredVersion = remember { intent.getIntExtra("version", 0).coerceAtLeast(0) }
        val access = remember(owner) { provider.access(owner) }
        val packages = remember(owner) { MiniPackages(applicationContext, owner) }
        val scope = rememberCoroutineScope()
        var installed by remember { mutableStateOf<MiniPackage?>(null) }
        var playing by remember { mutableStateOf<MiniPackage?>(null) }
        var entry by remember { mutableStateOf<Entry?>(null) }
        var busy by remember { mutableStateOf(true) }
        var problem by remember { mutableStateOf("") }
        val launch = remember { runCatching {
            MiniHostServices.validateLaunch(JSONObject(intent.getStringExtra("launch").orEmpty()))
        } }
        fun inspect() {
            busy = true; problem = ""
            scope.launch {
                try {
                    require(appId.isNotBlank()) { "缺少小程序标识" }
                    launch.getOrThrow()
                    val local = withContext(Dispatchers.IO) { packages.installed().firstOrNull { it.id == appId } }
                    installed = local
                    if (local != null && local.version >= requiredVersion) playing = local
                    else entry = access.miniAppEntry(appId)
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { problem = e.message ?: "无法打开小程序" }
                finally { busy = false }
            }
        }
        fun install(item: Entry) {
            if (busy) return
            busy = true; problem = ""
            scope.launch {
                try {
                    val pkg = access.installApp(item, packages)
                    installed = pkg; playing = pkg; entry = null
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { problem = e.message ?: "安装小程序失败" }
                finally { busy = false }
            }
        }
        LaunchedEffect(appId) { inspect() }
        val active = playing
        if (active != null) {
            MiniAppPlayer(provider, owner, active, launch = launch.getOrThrow()) { finish() }
            return
        }
        Scaffold(topBar = { TopAppBar(title = { Text(name.ifBlank { "小程序" }) }, navigationIcon = {
            IconButton(onClick = { finish() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") }
        }) }) { padding ->
            Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Default.Apps, null, Modifier.size(64.dp), tint = MaterialTheme.colorScheme.primary)
                Text(if (busy) "正在读取小程序…" else "打开小程序", style = MaterialTheme.typography.headlineSmall)
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (problem.isNotBlank()) {
                    Text(problem, color = MaterialTheme.colorScheme.error)
                    TextButton(onClick = { inspect() }, enabled = !busy) { Text("重新读取") }
                }
                val item = entry
                if (item != null) {
                    Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = MaterialTheme.shapes.extraLarge) {
                        Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(item.name, style = MaterialTheme.typography.titleLarge)
                            Text("版本 ${item.versionLabel}")
                            item.raw.optString("author").takeIf { it.isNotBlank() }?.let { Text("作者：$it") }
                            item.raw.optString("description").takeIf { it.isNotBlank() }?.let { Text(it) }
                            Text("${if (installed == null) "安装" else "更新"}后，将打开消息指定的页面。", style = MaterialTheme.typography.bodyMedium)
                            Button(onClick = { install(item) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                                Text(if (installed == null) "获取并打开" else "更新并打开")
                            }
                        }
                    }
                }
                installed?.let { local ->
                    TextButton(onClick = {
                        if (launch.isSuccess) playing = local
                    }, enabled = !busy && launch.isSuccess) { Text("打开已安装版本") }
                }
            }
        }
    }
}
