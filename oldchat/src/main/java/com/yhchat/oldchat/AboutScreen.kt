@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package com.yhchat.oldchat

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.yhchat.oldchat.api.SettingsGroup
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun AboutScreen(onBack: () -> Unit, onOldChat: suspend () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    var openingProfile by remember { mutableStateOf(false) }
    var downloadYunhu by rememberSaveable { mutableStateOf(false) }
    val version = remember(context) {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        val code = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else {
            @Suppress("DEPRECATION")
            info.versionCode.toLong()
        }
        "${info.versionName.orEmpty().ifBlank { "未知版本" }} ($code)"
    }
    fun notify(message: String) { scope.launch { snackbar.showSnackbar(message) } }
    fun openWeb(url: String) {
        try { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
        catch (_: ActivityNotFoundException) { notify("未找到可打开网页的应用") }
        catch (_: SecurityException) { notify("系统阻止了打开此链接") }
    }
    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            LargeTopAppBar(title = { Text("详情", fontWeight = FontWeight.SemiBold) },
                navigationIcon = { IconButton(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") } },
                scrollBehavior = scroll,
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
                    scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer))
        }
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(bottom = 28.dp)) {
            item {
                Surface(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    shape = RoundedCornerShape(topStart = 48.dp, topEnd = 24.dp, bottomEnd = 48.dp, bottomStart = 24.dp),
                    color = MaterialTheme.colorScheme.tertiaryContainer,
                    contentColor = MaterialTheme.colorScheme.onTertiaryContainer) {
                    Column(Modifier.padding(28.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.tertiary,
                            contentColor = MaterialTheme.colorScheme.onTertiary) {
                            Icon(Icons.Default.Forum, null, Modifier.padding(18.dp).size(36.dp))
                        }
                        Text("OldChat MD3", style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Bold)
                        Text("Material 3 Expressive", style = MaterialTheme.typography.bodyLarge)
                        Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surface.copy(alpha = .65f),
                            contentColor = MaterialTheme.colorScheme.onSurface) {
                            Text("版本 $version", Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                                style = MaterialTheme.typography.labelLarge)
                        }
                        Text("作者 · Kauid323", style = MaterialTheme.typography.titleMedium)
                    }
                }
            }
            item {
                SettingsGroup("作者与平台", listOf(
                    { AboutEntry(Icons.Default.Code, "GitHub", "Kauid323\ngithub.com/Kauid323", external = true) {
                        openWeb("https://github.com/Kauid323")
                    } },
                    { AboutEntry(Icons.Default.ChatBubble, "旧聊", "ID 8516939 · 查看用户详情", loading = openingProfile) {
                        if (!openingProfile) {
                            openingProfile = true
                            scope.launch {
                                try { onOldChat() }
                                catch (e: CancellationException) { throw e }
                                catch (e: Exception) { snackbar.showSnackbar(e.message ?: "无法打开旧聊用户详情") }
                                finally { openingProfile = false }
                            }
                        }
                    } },
                    { AboutEntry(Icons.Default.Cloud, "云湖", "那狗吧 · ID 8516939", external = true) {
                        try {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("yunhu://chat-add?id=8516939&type=user")))
                        } catch (_: ActivityNotFoundException) { downloadYunhu = true }
                        catch (_: SecurityException) { notify("系统阻止了打开云湖链接") }
                    } }
                ))
            }
            item {
                SettingsGroup("开源项目", listOf(
                    { AboutEntry(Icons.Default.Source, "项目仓库", "Kauid323 / OldChat_MD3", external = true) {
                        openWeb("https://github.com/Kauid323/OldChat_MD3")
                    } },
                    { AboutEntry(Icons.Default.Gavel, "许可证", "GNU General Public License v3.0 · GPL-3.0", external = true) {
                        openWeb("https://github.com/Kauid323/OldChat_MD3/blob/main/LICENSE")
                    } },
                    { AboutEntry(Icons.Default.Info, "系统应用信息", "权限、通知与存储用量") {
                        try {
                            context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.fromParts("package", context.packageName, null)))
                        } catch (_: ActivityNotFoundException) { notify("无法打开系统应用信息") }
                        catch (_: SecurityException) { notify("系统阻止了打开应用信息") }
                    } }
                ))
            }
        }
    }
    if (downloadYunhu) AlertDialog(onDismissRequest = { downloadYunhu = false },
        icon = { Icon(Icons.Default.CloudDownload, null) },
        title = { Text("是否下载云湖？") },
        text = { Text("没有找到支持此链接的应用。确定后将打开云湖官网 yhchat.com。") },
        confirmButton = { TextButton({ downloadYunhu = false; openWeb("https://yhchat.com") }) { Text("确定") } },
        dismissButton = { TextButton({ downloadYunhu = false }) { Text("取消") } })
}

@Composable
private fun AboutEntry(icon: ImageVector, title: String, subtitle: String,
    external: Boolean = false, loading: Boolean = false, onClick: () -> Unit) {
    Surface(onClick = onClick, enabled = !loading, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Row(Modifier.fillMaxWidth().heightIn(min = 88.dp).padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer) {
                Icon(icon, null, Modifier.padding(12.dp).size(24.dp))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (loading) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            else Icon(if (external) Icons.AutoMirrored.Filled.OpenInNew else Icons.Default.ChevronRight,
                null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
