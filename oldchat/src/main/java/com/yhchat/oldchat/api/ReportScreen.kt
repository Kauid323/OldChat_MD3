@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class
)

package com.yhchat.oldchat.api

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal fun reportTargetLabel(type: String): String = when (type) {
    "user" -> "用户"
    "message" -> "消息"
    "group" -> "群聊"
    "moment" -> "动态"
    "moment_comment" -> "评论"
    "emoji" -> "表情"
    "theme" -> "主题"
    "miniapp" -> "小程序"
    else -> "内容"
}

@Composable
internal fun ReportScreen(
    store: CourtStore,
    targetType: String,
    targetId: Long,
    chatId: Long,
    targetTitle: String,
    targetSummary: String,
    messageSeqs: List<Long>,
    previewLines: List<String>,
    onBack: () -> Unit,
    onDone: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme
    var categories by remember { mutableStateOf<List<ReportCategory>>(emptyList()) }
    var categoriesLoading by remember { mutableStateOf(true) }
    var categoryKey by rememberSaveable { mutableStateOf<String?>(null) }
    var reason by rememberSaveable { mutableStateOf("") }
    var submitToCourt by rememberSaveable(targetType) { mutableStateOf(targetType != "group") }
    val screenshots = remember { mutableStateListOf<Uri>() }
    var submitting by remember { mutableStateOf(false) }
    var uploadLabel by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<Notice?>(null) }
    val maxReason = if (submitToCourt) 1000 else 300
    val requiresScreenshot = submitToCourt && targetType == "user" && messageSeqs.isEmpty()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { picked ->
        if (submitting || picked.isEmpty()) return@rememberLauncherForActivityResult
        val merged = (screenshots + picked).distinct()
        if (merged.size > 4) Toast.makeText(context, "最多上传 4 张截图证据，已保留前 4 张", Toast.LENGTH_SHORT).show()
        screenshots.clear()
        screenshots.addAll(merged.take(4))
    }
    LaunchedEffect(store) {
        categoriesLoading = true
        try {
            categories = store.reportCategories()
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            categories = defaultReportCategories
            notice = Notice("加载失败", e.message ?: "举报原因加载失败，已使用默认分类")
        } finally { categoriesLoading = false }
    }
    LaunchedEffect(submitToCourt) {
        if (!submitToCourt && reason.length > 300) reason = reason.take(300)
    }
    fun showError(title: String, message: String) { notice = Notice(title, message) }
    fun submit() {
        if (submitting) return
        val key = categoryKey
        if (key.isNullOrBlank()) { showError("无法提交", "请先选择举报原因"); return }
        val cleanReason = reason.trim().let { if (submitToCourt) it else it.take(300) }
        if (key == "other" && cleanReason.length < 2) {
            showError("无法提交", "选择「其他」时请补充说明"); return
        }
        if (submitToCourt && cleanReason.length > 1000) {
            showError("无法提交", "同步公开法庭的补充说明最多 1000 字"); return
        }
        if (requiresScreenshot && screenshots.isEmpty()) {
            showError("缺少证据", "同步至公开法庭举报用户必须至少上传 1 张证据截图（或在聊天中多选违规消息举报）。"); return
        }
        if (targetId <= 0L) { showError("无法提交", "该内容暂时无法举报"); return }
        submitting = true
        uploadLabel = null
        scope.launch {
            try {
                val screenshotIds = store.uploadEvidence(screenshots) { done, total ->
                    uploadLabel = "上传截图 $done/$total…"
                }
                uploadLabel = "提交中…"
                val result = store.submitReport(
                    targetType = targetType, targetId = targetId, chatId = chatId,
                    category = key, reason = cleanReason, screenshotIds = screenshotIds,
                    submitToCourt = submitToCourt, messageSeqs = messageSeqs
                )
                val caseId = result.optLong("court_case_id", 0L)
                notice = if (caseId > 0L) {
                    Notice("提交成功", "已提交举报并同步立案至公开法庭 #$caseId", done = true)
                } else {
                    Notice("提交成功", "举报已提交，审核结果会通知你", done = true)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val code = (e as? com.yhchat.oldchat.RpcException)?.code
                if (code == "REPUTATION_TOO_LOW") {
                    showError("信誉分不足", (e.message ?: "提交失败") +
                        "\n\n提示：每日签到可获得 +5 点信誉分（上限 120），高于 95 分即可恢复举报与公开法庭投票资格。")
                } else {
                    showError("无法提交", e.message ?: "提交失败，请稍后重试")
                }
            } finally {
                submitting = false
                uploadLabel = null
            }
        }
    }
    Scaffold(
        containerColor = colors.surfaceContainer,
        topBar = {
            TopAppBar(
                title = { Text("举报${reportTargetLabel(targetType)}") },
                navigationIcon = {
                    IconButton(onBack, enabled = !submitting) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = colors.surfaceContainer)
            )
        },
        bottomBar = {
            Surface(tonalElevation = 3.dp, color = colors.surfaceContainerHigh) {
                Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    uploadLabel?.let { label ->
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            LoadingIndicator(Modifier.size(18.dp))
                            Text(label, style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                        }
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                    Button(onClick = { submit() }, enabled = !submitting, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
                        Text(if (submitting) "提交中…" else "提交举报")
                    }
                }
            }
        }
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Surface(shape = MaterialTheme.shapes.extraLarge, color = colors.primaryContainer,
                contentColor = colors.onPrimaryContainer, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Icon(Icons.Default.Person, null, Modifier.size(28.dp))
                        Column(Modifier.weight(1f)) {
                            Text(targetTitle.ifBlank { reportTargetLabel(targetType) },
                                style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold,
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                            if (targetSummary.isNotBlank()) {
                                Text(targetSummary, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                    if (previewLines.isNotEmpty()) {
                        Surface(shape = MaterialTheme.shapes.large, color = colors.surfaceContainerHigh,
                            contentColor = colors.onSurface, modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("已选择 ${messageSeqs.size} 条聊天消息作为证据", style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold)
                                previewLines.take(5).forEach { line ->
                                    Text(line, style = MaterialTheme.typography.bodySmall, maxLines = 1,
                                        overflow = TextOverflow.Ellipsis, color = colors.onSurfaceVariant)
                                }
                                if (previewLines.size > 5) {
                                    Text("… 共 ${previewLines.size} 条选中消息证据", style = MaterialTheme.typography.labelSmall,
                                        color = colors.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            }

            Surface(shape = MaterialTheme.shapes.extraLarge, color = colors.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("举报原因（必选）", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    if (categoriesLoading && categories.isEmpty()) {
                        Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) { ContainedLoadingIndicator() }
                    } else {
                        categories.forEach { category ->
                            val selected = categoryKey == category.key
                            Surface(
                                onClick = { categoryKey = category.key },
                                shape = MaterialTheme.shapes.large,
                                color = if (selected) colors.secondaryContainer else colors.surfaceContainerHigh,
                                contentColor = if (selected) colors.onSecondaryContainer else colors.onSurface,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    RadioButton(selected = selected, onClick = { categoryKey = category.key })
                                    Text(category.label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                                }
                            }
                        }
                    }
                }
            }

            Surface(shape = MaterialTheme.shapes.extraLarge, color = colors.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        if (submitToCourt) "补充说明（同步公开法庭：选填，最多 1000 字，其他原因必填）"
                        else "补充说明（选填，最多 300 字，其他原因必填）",
                        style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold
                    )
                    OutlinedTextField(
                        value = reason,
                        onValueChange = { if (it.length <= maxReason) reason = it },
                        placeholder = { Text("请描述具体违规情况，帮助审核员尽快判断") },
                        supportingText = { Text("${reason.length}/$maxReason") },
                        minLines = 4, maxLines = 8, enabled = !submitting,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (targetType != "group") {
                        HorizontalDivider()
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text("同时提交公开法庭", style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.SemiBold)
                                Text("由社区陪审团投票公议，理由最多 1000 字", style = MaterialTheme.typography.bodySmall,
                                    color = colors.onSurfaceVariant)
                            }
                            Switch(checked = submitToCourt, onCheckedChange = { submitToCourt = it }, enabled = !submitting)
                        }
                    }
                }
            }

            Surface(shape = MaterialTheme.shapes.extraLarge, color = colors.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        if (requiresScreenshot) "截图证据（公开法庭必填，至少 1 张，最多 4 张）"
                        else "截图证据（选填，最多 4 张）",
                        style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold
                    )
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        screenshots.forEach { uri ->
                            Box(Modifier.size(76.dp)) {
                                AsyncImage(
                                    model = uri, contentDescription = "已选截图",
                                    modifier = Modifier.fillMaxSize().clip(MaterialTheme.shapes.large)
                                        .background(colors.surfaceContainerHighest),
                                    contentScale = ContentScale.Crop
                                )
                                IconButton(
                                    onClick = { screenshots.remove(uri) }, enabled = !submitting,
                                    modifier = Modifier.align(Alignment.TopEnd).size(28.dp)
                                        .background(colors.scrim.copy(alpha = .55f), MaterialTheme.shapes.small)
                                ) { Icon(Icons.Default.Close, "移除截图", tint = Color.White, modifier = Modifier.size(18.dp)) }
                            }
                        }
                        if (screenshots.size < 4) {
                            Surface(
                                onClick = { picker.launch("image/*") },
                                enabled = !submitting,
                                shape = MaterialTheme.shapes.large,
                                color = colors.surfaceContainerHigh,
                                border = androidx.compose.foundation.BorderStroke(1.dp, colors.outlineVariant),
                                modifier = Modifier.size(76.dp)
                            ) {
                                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                    Icon(Icons.Default.Add, "添加截图", tint = colors.onSurfaceVariant)
                                }
                            }
                        }
                    }
                    if (screenshots.isEmpty() && !requiresScreenshot) {
                        Text("未选择截图时可提交普通举报；公开法庭立案需截图或聊天记录证据。",
                            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    }
                }
            }

            Text(
                "举报会由平台审核员核实：成立则对违规内容与账号处理，并通知你结果；恶意、重复举报可能被限制。被举报内容会在提交时保存快照，即使对方事后删除也不影响审核。",
                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant
            )
        }
    }
    notice?.let { current ->
        AlertDialog(
            onDismissRequest = { if (!submitting) { notice = null; if (current.done) onDone() } },
            title = { Text(current.title) },
            text = { Text(current.message) },
            confirmButton = {
                TextButton({
                    notice = null
                    if (current.done) onDone()
                }) { Text("知道了") }
            }
        )
    }
}

private data class Notice(val title: String, val message: String, val done: Boolean = false)
