@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package com.yhchat.oldchat.api

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Gavel
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun CourtScreen(store: CourtStore, onBack: () -> Unit) {
    var filter by rememberSaveable { mutableStateOf(CaseFilter.OPEN) }
    var selected by rememberSaveable { mutableStateOf<Long?>(null) }
    var showMembers by rememberSaveable { mutableStateOf(false) }
    val positions = CaseFilter.entries.map { key(it) { rememberLazyListState() } }
    val list = store.lists.getValue(filter)
    val scope = rememberCoroutineScope()
    val id = selected
    BackHandler(enabled = id != null) { selected = null }
    LaunchedEffect(list) {
        if (list.page == null) list.load(0)
    }
    if (id != null) {
        key(id) {
            CaseScreen(store, id, showMembers, { showMembers = it }, { selected = null })
        }
        return
    }
    val position = positions[filter.ordinal]
    Column(Modifier.fillMaxSize()) {
        CourtBar("公共法庭", onBack, list.loading) {
            val current = filter
            scope.launch {
                store.refresh(current)
                if (list.failure == null) position.scrollToItem(0)
            }
        }
        CourtTabs(CaseFilter.entries.map { it.label }, filter.ordinal) { filter = CaseFilter.entries[it] }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = position,
            contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            val page = list.page
            if (page != null) {
                items(page.rows, key = { it.id }) { row ->
                    Card(onClick = { showMembers = false; selected = row.id },
                        shape = MaterialTheme.shapes.extraLarge, modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
                        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            CaseSummary(row, expanded = false)
                            FilledTonalButton(onClick = { showMembers = true; selected = row.id }) {
                                Icon(Icons.Default.People, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("审判员列表")
                            }
                        }
                    }
                }
            }
            val next = page?.nextOffset
            when {
                list.loading -> item { CourtLoading() }
                list.failure != null -> item {
                    CourtError(list.failure.orEmpty()) { scope.launch { list.load(list.failedOffset) } }
                }
                page?.rows?.isEmpty() == true -> item { EmptyCourt("暂无${filter.label}案件") }
                next != null -> item {
                    TextButton(onClick = { scope.launch { list.load(next) } }, modifier = Modifier.fillMaxWidth()) {
                        Text("加载更多案件")
                    }
                }
            }
        }
    }
}

@Composable
private fun CaseScreen(store: CourtStore, id: Long, showMembers: Boolean,
                       onTab: (Boolean) -> Unit, onBack: () -> Unit) {
    var detail by remember { mutableStateOf<CaseDetail?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    var reload by remember { mutableIntStateOf(0) }
    val summaryPosition = rememberLazyListState()
    val membersPosition = rememberLazyListState()
    LaunchedEffect(store, id, reload) {
        loading = true
        failure = null
        try {
            detail = store.detail(id, refresh = reload > 0)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            detail = null
            failure = e.message ?: "无法加载案件详情"
        } finally {
            loading = false
        }
    }
    Column(Modifier.fillMaxSize()) {
        CourtBar("案件 #$id", onBack, loading) { reload++ }
        CourtTabs(listOf("案件详情", "审判员列表"), if (showMembers) 1 else 0) { onTab(it == 1) }
        val result = detail
        LazyColumn(Modifier.fillMaxSize(), state = if (showMembers) membersPosition else summaryPosition,
            contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (loading) item { CourtLoading() }
            failure?.let { message -> item { CourtError(message) { reload++ } } }
            if (result == null) return@LazyColumn
            val row = result.case
            if (showMembers) {
                item {
                    Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.extraLarge) {
                        Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("本案公审进度  ${row.total} / ${row.threshold} 票", style = MaterialTheme.typography.titleMedium)
                            Text(if (row.blind) "盲投保护中，陪审员和投票意见暂未公开。" else "仅显示本案已公开的人员和意见。")
                        }
                    }
                }
                if (result.members.isEmpty() && !row.blind) item { EmptyCourt("本案暂无公开的审判员记录") }
                items(result.members) { member -> MemberCard(member) }
            } else {
                item {
                    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = MaterialTheme.shapes.extraLarge) {
                        Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            CaseSummary(row, expanded = true)
                            if (result.awaitingAdmin) Text("等待管理员裁定", color = MaterialTheme.colorScheme.tertiary)
                        }
                    }
                }
                item {
                    FilledTonalButton(onClick = { onTab(true) }, modifier = Modifier.fillMaxWidth()) {
                        Text("查看本案审判员列表")
                    }
                }
            }
        }
    }
}

@Composable
private fun CaseSummary(row: CourtCase, expanded: Boolean) {
    val status = when (row.status) {
        "open" -> "审理中"
        "pending_review" -> "待终审"
        "withdrawn" -> "已撤诉"
        "closed" -> when (row.verdict) {
            "ban" -> "已结案 · 封禁"
            "keep" -> "已结案 · 无罪"
            else -> "已结案"
        }
        else -> "状态未知"
    }
    val time = remember(row.createdAt) {
        val millis = if (row.createdAt in 1..9_999_999_999L) row.createdAt * 1000 else row.createdAt
        if (millis > 0) DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(millis)) else ""
    }
    val colors = MaterialTheme.colorScheme
    Text("#${row.id}  $time", style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
    Text(row.category, style = MaterialTheme.typography.titleLarge)
    Text(status, style = MaterialTheme.typography.titleSmall, color = colors.primary)
    Text("${row.reporter} 诉 ${row.defendant}", maxLines = if (expanded) Int.MAX_VALUE else 2,
        overflow = TextOverflow.Ellipsis)
    if (row.report.isNotBlank()) Text(if (expanded) "原告陈述\n${row.report}" else row.report,
        maxLines = if (expanded) Int.MAX_VALUE else 3, overflow = TextOverflow.Ellipsis,
        style = MaterialTheme.typography.bodyMedium)
    if (expanded && row.defense.isNotBlank()) Text("被告申辩\n${row.defense}", style = MaterialTheme.typography.bodyMedium)
    val facts = listOfNotNull("${row.merged} 人联名".takeIf { row.merged > 1 },
        "${row.chatEvidence} 条聊天证据".takeIf { row.chatEvidence > 0 })
    if (facts.isNotEmpty()) Text(facts.joinToString(" · "), style = MaterialTheme.typography.labelLarge)
    LinearProgressIndicator(progress = { (row.total.toFloat() / row.threshold).coerceIn(0f, 1f) },
        modifier = Modifier.fillMaxWidth())
    Text("${if (row.blind) "盲投" else "公审"}进度  ${row.total} / ${row.threshold} 票",
        color = colors.primary, style = MaterialTheme.typography.labelLarge)
    if (!row.blind && row.ban != null && row.keep != null) {
        Text("支持封禁 ${row.ban} 票 · 保留观察 ${row.keep} 票", style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun MemberCard(member: CourtMember) {
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(member.role, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
            Text(member.name.ifBlank { "匿名" }, style = MaterialTheme.typography.titleMedium)
            if (member.decision.isNotBlank()) Text(member.decision, style = MaterialTheme.typography.titleSmall)
            if (member.note.isNotBlank()) Text(member.note, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun CourtBar(title: String, onBack: () -> Unit, busy: Boolean, refresh: () -> Unit) {
    TopAppBar(title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        navigationIcon = { IconButton(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") } },
        actions = { IconButton(refresh, enabled = !busy) { Icon(Icons.Default.Refresh, "刷新") } })
}

@Composable
private fun CourtTabs(labels: List<String>, selected: Int, select: (Int) -> Unit) {
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        labels.forEachIndexed { index, label ->
            SegmentedButton(selected = index == selected, onClick = { select(index) },
                shape = SegmentedButtonDefaults.itemShape(index, labels.size)) { Text(label) }
        }
    }
}

@Composable
private fun CourtLoading() {
    Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { ContainedLoadingIndicator() }
}

@Composable
private fun CourtError(message: String, retry: () -> Unit) {
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.errorContainer) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Text(message)
            TextButton(onClick = retry) { Text("重试") }
        }
    }
}

@Composable
private fun EmptyCourt(message: String) {
    Column(Modifier.fillMaxWidth().padding(vertical = 48.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(Icons.Default.Gavel, null, Modifier.size(48.dp), tint = MaterialTheme.colorScheme.primary)
        Text(message, style = MaterialTheme.typography.titleMedium)
    }
}
