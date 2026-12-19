package com.yhchat.oldchat.miniapp

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.yhchat.oldchat.api.MediaKind
import com.yhchat.oldchat.api.OldAccess
import com.yhchat.oldchat.api.Upload
import com.yhchat.oldchat.api.requireMediaId
import com.yhchat.oldchat.api.uploadMedia
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File

/**
 * Upload the installed package and publish it through the same endpoints as the
 * original client: media.uploadInit/Chunk/Complete followed by miniapp.publish.
 */
internal suspend fun OldAccess.publishMiniApp(pkg: MiniPackage, store: MiniPackages, archive: File,
    onProgress: (Float) -> Unit = {}): Boolean = run { api, session ->
    try {
        store.export(pkg, archive)
        require(archive.length() in 1L..(16L * 1024 * 1024)) { "小程序包不能超过 16MB" }
        val uploaded = api.rpc.uploadMedia(session, archive,
            Upload(MediaKind.FILE, "miniapp.zip", "application/zip")) { onProgress(it) }
        val result = api.rpc.call("miniapp.publish",
            JSONObject().put("pkg_media_id", uploaded.requireMediaId()), session.token)
        result.optBoolean("updated", false)
    } finally {
        archive.delete()
    }
}

/** Pick an installed package and publish it to the OldChat miniapp store. */
@Composable
internal fun MiniAppPublishDialog(access: OldAccess, packages: List<MiniPackage>, store: MiniPackages,
    initial: MiniPackage?, onClose: () -> Unit, onPublished: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var selected by remember(initial) { mutableStateOf(initial) }
    var busy by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf(0f) }
    var error by remember { mutableStateOf<String?>(null) }
    fun publish(pkg: MiniPackage) {
        if (busy) return
        busy = true
        error = null
        progress = 0f
        scope.launch {
            try {
                val archive = File(context.cacheDir, "miniapp-upload-${System.currentTimeMillis()}.cip")
                val updated = access.publishMiniApp(pkg, store, archive) { progress = it }
                Toast.makeText(context, if (updated) "已更新「${pkg.name}」" else "已上架「${pkg.name}」",
                    Toast.LENGTH_SHORT).show()
                onPublished()
                onClose()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: "上架失败"
            } finally {
                busy = false
            }
        }
    }
    AlertDialog(onDismissRequest = { if (!busy) onClose() },
        title = { Text(if (selected == null) "上架小程序" else "上传到商店") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val pkg = selected
                if (pkg == null) {
                    Text("选择要上架的小程序。所有用户都能看到并安装；包名相同的后续上传会作为新版本更新。",
                        style = MaterialTheme.typography.bodyMedium)
                    if (packages.isEmpty()) Text("还没有已安装的小程序，请先导入本地 .cip 包。")
                    LazyColumn(Modifier.heightIn(max = 320.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(packages, key = { it.id }) { item ->
                            Surface(onClick = { selected = item }, shape = MaterialTheme.shapes.large,
                                color = MaterialTheme.colorScheme.surfaceContainer) {
                                Row(Modifier.fillMaxWidth().padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text(item.name, style = MaterialTheme.typography.titleMedium)
                                        Text(item.versionName, style = MaterialTheme.typography.bodySmall)
                                    }
                                    Spacer(Modifier.width(8.dp))
                                    Text("选择", color = MaterialTheme.colorScheme.primary)
                                }
                            }
                        }
                    }
                } else {
                    Text("把「${pkg.name}」（${pkg.versionName}）分享到小程序商店？")
                    Text("所有用户都能看到并安装。若包名相同且是你上传的，将作为新版本更新。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (busy) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text("正在上传…")
                    }
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            }
        },
        confirmButton = {
            val pkg = selected
            if (pkg != null) Button(enabled = !busy, onClick = { publish(pkg) }) {
                Text(if (busy) "上传中" else "上架")
            } else TextButton(enabled = !busy, onClick = onClose) { Text("关闭") }
        },
        dismissButton = {
            if (selected != null) TextButton(enabled = !busy, onClick = { selected = null; error = null }) {
                Text("返回")
            } else TextButton(enabled = !busy, onClick = onClose) { Text("取消") }
        })
}
