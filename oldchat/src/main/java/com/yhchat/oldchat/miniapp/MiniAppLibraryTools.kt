package com.yhchat.oldchat.miniapp

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.yhchat.oldchat.api.Entry
import com.yhchat.oldchat.api.OldAccess
import com.yhchat.oldchat.api.installApp
import com.yhchat.oldchat.api.text
import com.yhchat.oldchat.wire.OLDCHAT_ORIGIN
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject

internal data class MiniAppUpdate(val installed: MiniPackage, val entry: Entry)
internal data class MiniAppUpdateReport(val updates: List<MiniAppUpdate>, val checked: Int, val failed: Int)

/** Match the original per-app miniapp.get check, including locally imported IDs. */
internal suspend fun OldAccess.checkMiniAppUpdates(installed: List<MiniPackage>): MiniAppUpdateReport {
    val updates = mutableListOf<MiniAppUpdate>()
    var checked = 0
    var failed = 0
    for (pkg in installed) {
        try {
            val item = run { api, session ->
                api.rpc.call("miniapp.get", JSONObject().put("app_id", pkg.id), session.token).optJSONObject("item")
                    ?: error("商店未返回小程序资料")
            }
            check(item.text("app_id") == pkg.id) { "小程序 ID 不匹配" }
            val id = item.optLong("id")
            check(id > 0) { "无效的商店记录" }
            checked++
            if (item.optInt("version") > pkg.version) {
                updates += MiniAppUpdate(pkg, Entry(id.toString(), item.text("name").ifBlank { pkg.name }, null, item))
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { failed++ }
    }
    return MiniAppUpdateReport(updates, checked, failed)
}

@Composable
internal fun MiniAppUpdatesDialog(access: OldAccess, packages: List<MiniPackage>, store: MiniPackages,
    onChanged: () -> Unit, onClose: () -> Unit) {
    var report by remember { mutableStateOf<MiniAppUpdateReport?>(null) }
    var busy by remember { mutableStateOf(true) }
    var message by remember { mutableStateOf<String?>(null) }
    var installing by remember { mutableStateOf("") }
    var changed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun check() {
        busy = true
        message = null
        scope.launch {
            try { report = access.checkMiniAppUpdates(packages) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { message = e.message ?: "检测更新失败" }
            finally { busy = false }
        }
    }
    fun finish() { if (!busy) { if (changed) onChanged(); onClose() } }
    LaunchedEffect(access) { check() }
    AlertDialog(onDismissRequest = ::finish, title = { Text("检测全部更新") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (installing.isNotBlank()) Text("正在更新 $installing")
            message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            report?.let { result ->
                Text(when {
                    packages.isEmpty() -> "本机尚未安装小程序"
                    result.updates.isNotEmpty() -> "发现 ${result.updates.size} 个可用更新"
                    result.failed > 0 -> "已成功检测 ${result.checked} 个小程序，暂未发现更新"
                    else -> "所有已安装小程序均已是最新版本"
                })
                if (result.failed > 0) Text("${result.failed} 个小程序未能检测，可能未上架或网络暂不可用。",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                LazyColumn(Modifier.heightIn(max = 280.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(result.updates, key = { it.installed.id }) { update ->
                        Column {
                            Text(update.installed.name, style = MaterialTheme.typography.titleSmall)
                            Text("${update.installed.versionName} → ${update.entry.versionLabel}",
                                style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }
    }, confirmButton = {
        val updates = report?.updates.orEmpty()
        if (updates.isNotEmpty()) TextButton(enabled = !busy, onClick = {
            busy = true
            message = null
            scope.launch {
                val remaining = updates.toMutableList()
                var failed = 0
                try {
                    for (update in updates) {
                        installing = update.installed.name
                        try {
                            access.installApp(update.entry, store)
                            remaining.remove(update)
                            changed = true
                        } catch (e: CancellationException) { throw e }
                        catch (_: Exception) { failed++ }
                    }
                    report = report?.copy(updates = remaining)
                    message = if (failed > 0) "$failed 个更新失败，可重试；已成功安装的更新已保留。" else null
                    if (changed) onChanged()
                } finally { busy = false; installing = "" }
            }
        }) { Text(if (busy) "更新中" else "更新全部") }
        else if (report?.failed != 0 || message != null) TextButton(enabled = !busy, onClick = ::check) { Text("重新检测") }
    }, dismissButton = { TextButton(enabled = !busy, onClick = ::finish) { Text("关闭") } })
}

internal fun copyMiniAppText(context: Context, label: String, value: String) {
    context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(label, value))
    Toast.makeText(context, "已复制 $label", Toast.LENGTH_SHORT).show()
}

@Composable
internal fun MiniAppCreateGuide(onImport: () -> Unit, onCredentials: () -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    val docs = "$OLDCHAT_ORIGIN/miniapp"
    AlertDialog(onDismissRequest = onClose, title = { Text("打造你自己的小程序") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("使用 Lua 开发旧聊原生小程序，打包为 .cip 后可以导入调试，再发布到小程序商店。")
            Text("开发文档：$docs", style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = {
                try { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(docs)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                catch (_: Exception) { copyMiniAppText(context, "开发文档网址", docs) }
            }) { Text("打开开发文档与示例") }
            TextButton(onClick = { copyMiniAppText(context, "开发文档网址", docs) }) { Text("复制开发文档网址") }
            TextButton(onClick = { onClose(); onImport() }) { Text("导入本地 .cip 包安装调试") }
            TextButton(onClick = { onClose(); onCredentials() }) { Text("开发者开放凭证") }
        }
    }, confirmButton = { TextButton(onClick = onClose) { Text("关闭") } })
}
