package com.yhchat.oldchat.miniapp

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.yhchat.oldchat.api.OldAccess
import com.yhchat.oldchat.api.rows
import com.yhchat.oldchat.api.text
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

private data class DeveloperApp(
    val id: String, val name: String, val appId: String, val redirects: String, val secret: String
)

private fun JSONObject.developerApp(): DeveloperApp? {
    val id = text("client_id").trim().takeIf(String::isNotBlank) ?: return null
    val value = opt("redirect_uris")
    val redirects = if (value is JSONArray) (0 until value.length()).map { value.optString(it) }
        .filter(String::isNotBlank).joinToString("\n") else text("redirect_uris").ifBlank { text("redirect_uri") }
    return DeveloperApp(id, text("name").ifBlank { "未命名应用" }, text("app_id"), redirects, text("client_secret"))
}

/** Secrets only live in this dialog's memory; never save them into package or account caches. */
@Composable
internal fun MiniAppDeveloperDialog(access: OldAccess, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var apps by remember { mutableStateOf(emptyList<DeveloperApp>()) }
    var busy by remember { mutableStateOf(false) }
    var loaded by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var creating by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var appId by remember { mutableStateOf("") }
    var redirect by remember { mutableStateOf("") }
    var action by remember { mutableStateOf<Pair<DeveloperApp, Boolean>?>(null) }
    var revealed by remember { mutableStateOf(emptySet<String>()) }
    fun reload() {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                apps = access.run { api, session ->
                    api.rpc.call("open.my_apps", JSONObject(), session.token).rows("apps").mapNotNull { it.developerApp() }
                }
                revealed = emptySet()
                loaded = true
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = e.message ?: "加载凭证失败" }
            finally { busy = false }
        }
    }
    LaunchedEffect(access) { reload() }
    if (action != null) {
        val (app, delete) = checkNotNull(action)
        AlertDialog(onDismissRequest = { if (!busy) action = null },
            title = { Text(if (delete) "删除开放凭证？" else "重置密钥？") },
            text = { Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(if (delete) "删除「${app.name}」后，其 OAuth 登录与旧币支付接口将无法继续使用。"
                    else "「${app.name}」的旧密钥将失效，请及时更新你的服务端配置。")
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            } },
            confirmButton = { TextButton(enabled = !busy, onClick = {
                busy = true; error = null
                scope.launch {
                    try {
                        val result = access.run { api, session ->
                            api.rpc.call(if (delete) "open.delete_app" else "open.reset_secret",
                                JSONObject().put("client_id", app.id), session.token)
                        }
                        if (delete) apps = apps.filterNot { it.id == app.id }
                        else {
                            val secret = result.text("client_secret").takeIf(String::isNotBlank)
                                ?: error("服务端未返回新密钥，请刷新列表核对")
                            apps = apps.map { if (it.id == app.id) it.copy(secret = secret) else it }
                            revealed = revealed - app.id
                        }
                        action = null
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { error = "${e.message ?: "操作未完成"}。结果未确认时，请返回并刷新凭证列表核对。" }
                    finally { busy = false }
                }
            }) { Text(if (delete) "删除" else "重置") } },
            dismissButton = { TextButton(enabled = !busy, onClick = { action = null; error = null }) { Text("返回") } })
        return
    }
    AlertDialog(onDismissRequest = { if (!busy) onClose() },
        title = { Text(if (creating) "创建新应用凭证" else "开发者开放凭证") }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("用于旧聊 OAuth 登录与旧币支付服务端接口。请将 client_secret 保存在服务端。",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (creating) {
                    Column(Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        OutlinedTextField(name, { name = it.take(40) }, enabled = !busy, modifier = Modifier.fillMaxWidth(),
                            label = { Text("应用名称（必填）") }, singleLine = true)
                        OutlinedTextField(appId, { appId = it.take(64) }, enabled = !busy, modifier = Modifier.fillMaxWidth(),
                            label = { Text("关联小程序 ID（选填）") }, singleLine = true)
                        OutlinedTextField(redirect, { redirect = it.take(256) }, enabled = !busy, modifier = Modifier.fillMaxWidth(),
                            label = { Text("OAuth 回调地址（选填）") }, singleLine = true)
                    }
                } else {
                    if (loaded && apps.isEmpty()) Text("暂未创建开放凭证，可点击下方创建。")
                    LazyColumn(Modifier.heightIn(max = 380.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        items(apps, key = { it.id }) { app ->
                            Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
                                Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(app.name, style = MaterialTheme.typography.titleMedium)
                                    if (app.appId.isNotBlank()) Text("关联小程序：${app.appId}", style = MaterialTheme.typography.bodySmall)
                                    Text("client_id：${app.id}", style = MaterialTheme.typography.bodySmall)
                                    TextButton(onClick = { copyMiniAppText(context, "client_id", app.id) }, enabled = !busy) { Text("复制 ID") }
                                    Text(when {
                                        app.secret.isBlank() -> "密钥仅在创建或重置时返回"
                                        app.id in revealed -> app.secret
                                        else -> "client_secret：••••••••"
                                    }, style = MaterialTheme.typography.bodySmall)
                                    if (app.secret.isNotBlank()) Row {
                                        TextButton(enabled = !busy, onClick = {
                                            revealed = if (app.id in revealed) revealed - app.id else revealed + app.id
                                        }) { Text(if (app.id in revealed) "隐藏密钥" else "显示密钥") }
                                        TextButton(enabled = !busy, onClick = { copyMiniAppText(context, "client_secret", app.secret) }) { Text("复制密钥") }
                                    }
                                    if (app.redirects.isNotBlank()) Text("回调地址：${app.redirects}", style = MaterialTheme.typography.bodySmall)
                                    Row {
                                        TextButton(enabled = !busy, onClick = { action = app to false; error = null }) { Text("重置密钥") }
                                        TextButton(enabled = !busy, onClick = { action = app to true; error = null }) { Text("删除凭证", color = MaterialTheme.colorScheme.error) }
                                    }
                                }
                            }
                        }
                    }
                    TextButton(enabled = !busy, onClick = ::reload) { Text("刷新凭证列表") }
                }
            }
        }, confirmButton = {
            TextButton(enabled = !busy && (!creating || name.isNotBlank()), onClick = {
                if (!creating) { creating = true; error = null }
                else {
                    busy = true; error = null
                    val submittedName = name.trim()
                    val submittedId = appId.trim()
                    val submittedRedirect = redirect.trim()
                    scope.launch {
                        try {
                            val result = access.run { api, session ->
                                api.rpc.call("open.create_app", JSONObject().put("name", submittedName)
                                    .put("app_id", submittedId).put("redirect_uri", submittedRedirect), session.token)
                            }
                            val id = result.text("client_id").takeIf(String::isNotBlank)
                                ?: error("服务端未返回凭证 ID，请刷新列表核对")
                            val app = DeveloperApp(id, submittedName, submittedId, submittedRedirect, result.text("client_secret"))
                            apps = listOf(app) + apps.filterNot { it.id == id }
                            loaded = true
                            creating = false
                            name = ""; appId = ""; redirect = ""
                        } catch (e: CancellationException) { throw e }
                        catch (e: Exception) { error = "${e.message ?: "创建未完成"}。结果未确认时，请返回并刷新凭证列表核对。" }
                        finally { busy = false }
                    }
                }
            }) { Text(if (creating) "创建" else "创建新应用凭证") }
        }, dismissButton = {
            TextButton(enabled = !busy, onClick = { if (creating) { creating = false; error = null } else onClose() }) {
                Text(if (creating) "返回" else "关闭")
            }
        })
}
