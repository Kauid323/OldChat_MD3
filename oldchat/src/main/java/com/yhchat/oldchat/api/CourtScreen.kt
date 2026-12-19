@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class,
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class
)

package com.yhchat.oldchat.api

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import coil.compose.AsyncImage
import com.yhchat.canary.ui.components.ImageViewer
import com.yhchat.oldchat.home.ImageUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject

private val courtRulesText = """
1. 必须提供实质证据：公开法庭立案必须附带至少 1 张证据截图，或在聊天中多选违规消息举报并同步至公开法庭（无证据禁止立案）。

2. 陪审门槛与盲投防跟风：信誉分大于 95 分且注册满 24 小时可参与陪审投票（原被告回避）。投票前仅可见进度（X/10），投完或满 10 票锁案后揭晓。

3. 满 10 人公审才进二审：必须完成至少 10 人公审投票并锁案后，才开放普通审核员二审（未满 10 票前禁止审核员提前二审）；若支持封禁票领先 >= 2 票，将施加 24 小时临时保护封禁。

4. 二审冲突转超管 + 超管强制裁决：二审 2 位审核员达成一致且与公审 10 人观点一致时立即生效（时长取较轻一档）；若二审 2 人观点与公审 10 人结果不一致（或平票），案件自动挂起等待超管裁定。超管（站长）可无视 10 人公审直接强制封禁或结案。

5. 奖惩结算：与终审一致的陪审员 +2 信誉分、+5 旧币（累计 10 次解锁「社区陪审官」免费称号）；误判 -2 信誉分；原告撤诉 -5 信誉分并退还被告预扣分。
""".trim()

@Composable
internal fun CourtScreen(
    store: CourtStore,
    onBack: () -> Unit,
    onProfile: (Long) -> Unit = {},
    onOpenCase: (Long) -> Unit = {},
    onOpenReport: (targetType: String, targetId: Long, chatId: Long, title: String, summary: String,
                   messageSeqs: List<Long>, previewLines: List<String>) -> Unit = { _, _, _, _, _, _, _ -> }
) {
    var filter by rememberSaveable { mutableStateOf(CaseFilter.OPEN) }
    val positions = CaseFilter.entries.map { key(it) { rememberLazyListState() } }
    val list = store.lists.getValue(filter)
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current
    var rules by remember { mutableStateOf(false) }
    var filing by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<Pair<String, String>?>(null) }
    LaunchedEffect(lifecycleOwner, filter) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            store.lists.getValue(filter).load(0)
        }
    }
    val position = positions[filter.ordinal]
        val page = list.page
        val reputation = page?.myReputation ?: 100
        val canVote = page?.canVote ?: (reputation > 95)
        val avatarRefs = remember(page?.rows) {
            page?.rows.orEmpty().flatMap { row -> listOf(row.reporterAvatar, row.defendantAvatar) }
                .filter { it.isNotBlank() }.distinct()
        }
        val avatarUrls = rememberResolvedRefs(store.access, avatarRefs)
        Scaffold(
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
            topBar = {
                TopAppBar(
                    title = { Text("公共法庭", style = MaterialTheme.typography.headlineSmall) },
                    navigationIcon = { IconButton(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") } },
                    actions = {
                        IconButton({ rules = true }) { Icon(Icons.Default.Info, "审理规则") }
                        IconButton({
                            scope.launch {
                                store.refresh(filter)
                                if (list.failure == null) position.scrollToItem(0)
                            }
                        }, enabled = !list.loading) { Icon(Icons.Default.Refresh, "刷新") }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
                )
            },
            floatingActionButton = {
                ExtendedFloatingActionButton(
                    onClick = {
                        if (!canVote) notice = "信誉分不足" to
                            "你的当前信誉分为 $reputation 分，需大于 95 分才可发起公开法庭立案。\n\n每日签到可获得 +5 点信誉分（上限 120）。"
                        else filing = true
                    },
                    icon = { Icon(Icons.Default.Gavel, null) },
                    text = { Text("立案") }
                )
            }
        ) { padding ->
            Column(Modifier.fillMaxSize().padding(padding)) {
                CreditBanner(reputation, canVote)
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                    CaseFilter.entries.forEachIndexed { index, item ->
                        SegmentedButton(
                            selected = filter == item,
                            onClick = { filter = item },
                            shape = SegmentedButtonDefaults.itemShape(index, CaseFilter.entries.size)
                        ) { Text(item.label) }
                    }
                }
                LazyColumn(
                    Modifier.fillMaxSize().weight(1f), state = position,
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 104.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (page != null) {
                        items(page.rows, key = { it.id }) { row ->
                            CourtCaseCard(row, avatarUrls, onClick = { onOpenCase(row.id) })
                        }
                    }
                    val nextOffset = page?.nextOffset
                    when {
                        list.loading -> item("loading") { CourtLoading() }
                        list.failure != null -> item("error") {
                            CourtError(list.failure.orEmpty()) { scope.launch { list.load(list.failedOffset) } }
                        }
                        page?.rows?.isEmpty() == true -> item("empty") { EmptyCourt("暂无${filter.label}案件") }
                        nextOffset != null -> item("more") {
                            OutlinedButton(
                                onClick = { scope.launch { list.load(nextOffset) } },
                                modifier = Modifier.fillMaxWidth()
                            ) { Text("加载更多案件") }
                        }
                    }
                }
            }
        }
        if (rules) CourtRulesDialog { rules = false }
        if (filing) {
            FileCaseDialog(
                onDismiss = { filing = false },
                onNext = { uid ->
                    filing = false
                    onOpenReport(
                        "user", uid, 0L, "用户 #$uid",
                        "公开法庭立案须上传至少 1 张证据截图", emptyList(), emptyList()
                    )
                }
            )
        }
    notice?.let { (title, message) ->
        AlertDialog(
            onDismissRequest = { notice = null },
            title = { Text(title) },
            text = { Text(message) },
            confirmButton = { TextButton({ notice = null }) { Text("知道了") } }
        )
    }
}

@Composable
internal fun CourtDetailScreen(
    store: CourtStore,
    id: Long,
    onBack: () -> Unit,
    onProfile: (Long) -> Unit = {},
    onChanged: () -> Unit = {}
) {
    var notice by remember { mutableStateOf<Pair<String, String>?>(null) }
    CaseDetailScreen(store, id, onBack, onProfile, { notice = it }, onChanged)
    notice?.let { (title, message) ->
        AlertDialog(
            onDismissRequest = { notice = null },
            title = { Text(title) },
            text = { Text(message) },
            confirmButton = { TextButton({ notice = null }) { Text("知道了") } }
        )
    }
}

@Composable
private fun CreditBanner(reputation: Int, canVote: Boolean) {
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = MaterialTheme.shapes.extraLarge,
        color = if (canVote) colors.primaryContainer else colors.errorContainer,
        contentColor = if (canVote) colors.onPrimaryContainer else colors.onErrorContainer,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)
    ) {
        Row(Modifier.fillMaxWidth().padding(18.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(if (canVote) Icons.Default.VerifiedUser else Icons.Default.Warning, null, Modifier.size(32.dp))
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("我的信誉分：$reputation / 120", style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold)
                Text(
                    if (canVote) "具备陪审团投票与立案资格 · 投票前实行盲投防跟风"
                    else "信誉分 <= 95 暂不可立案与投票（每日签到 +5 分恢复）",
                    style = MaterialTheme.typography.bodySmall
                )
            }
            StatusChip(
                if (canVote) "可陪审" else "资格受限",
                if (canVote) colors.tertiaryContainer else colors.error,
                if (canVote) colors.onTertiaryContainer else colors.onError
            )
        }
    }
}

@Composable
private fun CourtCaseCard(row: CourtCase, avatarUrls: Map<String, String>, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val time = remember(row.createdAt) { courtFormatTime(row.createdAt) }
    val verdict = remember(row.status, row.verdict) { courtCaseStatusLabel(row.status, row.verdict) }
    val (container, content) = statusColors(row.status, row.verdict)
    Card(
        onClick = onClick,
        shape = MaterialTheme.shapes.extraLarge,
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = colors.surfaceContainerLow)
    ) {
        Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                StatusChip(verdict, container, content)
                StatusChip(row.category, colors.surfaceContainerHigh, colors.onSurfaceVariant)
                if (row.merged > 1) StatusChip("${row.merged}人联名", colors.errorContainer, colors.onErrorContainer)
                if (row.chatEvidence > 0) StatusChip("含${row.chatEvidence}条聊天记录", colors.tertiaryContainer, colors.onTertiaryContainer)
                Spacer(Modifier.weight(1f))
                Text("#${row.id} · $time", style = MaterialTheme.typography.labelSmall,
                    color = colors.onSurfaceVariant, maxLines = 1)
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PartyInline(avatarUrls[row.reporterAvatar].orEmpty(), row.reporter, Modifier.weight(1f))
                Text("起诉", style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant,
                    fontWeight = FontWeight.Bold)
                PartyInline(avatarUrls[row.defendantAvatar].orEmpty(), row.defendant, Modifier.weight(1f), alignEnd = true)
            }
            Surface(shape = MaterialTheme.shapes.large, color = colors.surfaceContainerHigh) {
                Text(
                    row.report.ifBlank { "（查看详细案情）" },
                    Modifier.fillMaxWidth().padding(12.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 3, overflow = TextOverflow.Ellipsis
                )
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val progress = if (row.blind) "盲投进度 ${row.total}/${row.threshold} 票"
                else "支持封禁 ${row.ban ?: 0} · 保留观察 ${row.keep ?: 0}（共 ${row.total}/${row.threshold}）"
                Text(progress, Modifier.weight(1f), style = MaterialTheme.typography.labelMedium,
                    color = colors.primary, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (row.myVote.isNotBlank()) StatusChip(
                    if (row.myVote == "ban") "已投封禁" else "已投保留",
                    colors.secondaryContainer, colors.onSecondaryContainer
                )
                Text("详情 ›", style = MaterialTheme.typography.labelMedium, color = colors.primary)
            }
            LinearProgressIndicator(
                progress = { (row.total.toFloat() / row.threshold.coerceAtLeast(1)).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
private fun PartyInline(avatar: String, name: String, modifier: Modifier = Modifier, alignEnd: Boolean = false) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = if (alignEnd) Arrangement.End else Arrangement.Start) {
        if (alignEnd) {
            Text(name, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.End)
            Spacer(Modifier.width(6.dp))
            CourtAvatar(avatar, name, 26.dp)
        } else {
            CourtAvatar(avatar, name, 26.dp)
            Spacer(Modifier.width(6.dp))
            Text(name, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun CaseDetailScreen(
    store: CourtStore, id: Long, onBack: () -> Unit, onProfile: (Long) -> Unit,
    onNotice: (Pair<String, String>) -> Unit, onChanged: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var detail by remember { mutableStateOf<CaseDetail?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    var reload by remember { mutableIntStateOf(0) }
    var gallery by remember { mutableStateOf<Pair<List<String>, Int>?>(null) }
    var showChatEvidence by remember { mutableStateOf(false) }
    var voteDialog by remember { mutableStateOf(false) }
    var statementDialog by remember { mutableStateOf(false) }
    var withdrawDialog by remember { mutableStateOf(false) }
    var finalizeDialog by remember { mutableStateOf(false) }
    var discussionDialog by remember { mutableStateOf(false) }
    var resultDialog by remember { mutableStateOf<Pair<String, String>?>(null) }
    LaunchedEffect(store, id, reload) {
        loading = true
        failure = null
        try {
            detail = store.detail(id, refresh = true)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failure = e.message ?: "无法加载案件详情"
        } finally {
            loading = false
        }
    }
    val data = detail
    val case = data?.case
    val colors = MaterialTheme.colorScheme
    val evidenceRefs = remember(case) {
        if (case == null) emptyList() else buildList {
            if (case.reporterAvatar.isNotBlank()) add(case.reporterAvatar)
            if (case.defendantAvatar.isNotBlank()) add(case.defendantAvatar)
            (case.reportEvidence + case.defenseEvidence +
                case.chatEvidenceRows.mapNotNull { row -> row.mediaId.takeIf { it > 0L } })
                .distinct().forEach { add("ocmedia://pub/$it/orig") }
        }
    }
    val evidenceUrls = rememberResolvedRefs(store.access, evidenceRefs)
    val reportImages = remember(case, evidenceUrls) {
        case?.reportEvidence?.mapNotNull { evidenceUrls["ocmedia://pub/$it/orig"] }.orEmpty()
    }
    val defenseImages = remember(case, evidenceUrls) {
        case?.defenseEvidence?.mapNotNull { evidenceUrls["ocmedia://pub/$it/orig"] }.orEmpty()
    }
    fun finishAction(message: String) {
        if (message.isNotBlank()) Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        reload++
        onChanged()
    }
    Scaffold(
        containerColor = colors.surfaceContainer,
        topBar = {
            TopAppBar(
                title = { Text("法庭案件 #$id", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { IconButton(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") } },
                actions = {
                    IconButton({ reload++ }, enabled = !loading) { Icon(Icons.Default.Refresh, "刷新") }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = colors.surfaceContainer)
            )
        },
        bottomBar = {
            if (data != null && case != null &&
                (data.canVote || data.canStatement || data.canWithdraw || data.canFinalize)) {
                Surface(tonalElevation = 3.dp, color = colors.surfaceContainerHigh) {
                    FlowRow(
                        Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (data.canVote) {
                            Button(onClick = { voteDialog = true }) {
                                Icon(Icons.Default.HowToVote, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(if (case.myVote.isNotBlank()) "修改投票" else "陪审投票")
                            }
                        }
                        if (data.canStatement) {
                            FilledTonalButton(onClick = { statementDialog = true }) {
                                Icon(Icons.Default.Edit, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(if (data.isDefendant) "提交申辩" else "补充陈述")
                            }
                        }
                        if (data.canWithdraw) {
                            OutlinedButton(onClick = { withdrawDialog = true }) {
                                Icon(Icons.Default.Undo, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("撤诉")
                            }
                        }
                        if (data.canFinalize) {
                            Button(
                                onClick = { finalizeDialog = true },
                                colors = ButtonDefaults.buttonColors(containerColor = colors.error)
                            ) {
                                Icon(Icons.Default.Gavel, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(if (data.isSingleFinalizer) "超管强制终审" else "审核员二审")
                            }
                        }
                    }
                }
            }
        }
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp, 10.dp, 16.dp, 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (loading) item("loading") { CourtLoading() }
            failure?.let { message -> item("error") { CourtError(message) { reload++ } } }
            if (data == null || case == null) return@LazyColumn
            item("header") {
                CaseHeaderCard(case, evidenceUrls[case.reporterAvatar].orEmpty(),
                    evidenceUrls[case.defendantAvatar].orEmpty(), onProfile)
            }
            item("stats") { TargetStatsCard(data.targetStats) }
            item("statements") {
                StatementsCard(case, reportImages, defenseImages) { images, index -> gallery = images to index }
            }
            if (case.chatEvidenceRows.isNotEmpty()) {
                item("chat-evidence") { ChatEvidenceCard(case) { showChatEvidence = true } }
            }
            item("votes") { VoteJuryCard(case, data) }
            item("verdict") { VerdictCard(case, data) }
            if (data.members.isNotEmpty()) {
                item("members-title") { SectionTitle("公开的审判员记录") }
                items(data.members) { member -> MemberCard(member) }
            }
            item("discussions") {
                DiscussionsCard(case, data, onSpeak = { discussionDialog = true })
            }
        }
    }
    if (showChatEvidence && case != null) {
        ChatEvidenceDialog(
            case.chatEvidenceRows, evidenceUrls,
            onDismiss = { showChatEvidence = false },
            onImage = { images, index -> showChatEvidence = false; gallery = images to index }
        )
    }
    gallery?.let { (images, index) ->
        if (images.isNotEmpty()) {
            ImageViewer(images, index.coerceIn(0, images.lastIndex), onDismiss = { gallery = null })
        }
    }
    if (case != null && data != null) {
        if (voteDialog) {
            VoteDialog(store, case, onDismiss = { voteDialog = false }, onFinished = { message ->
                voteDialog = false
                finishAction(message)
            })
        }
        if (statementDialog) {
            StatementDialog(store, case, data.isDefendant, onDismiss = { statementDialog = false }, onFinished = {
                statementDialog = false
                finishAction("陈述已保存")
            })
        }
        if (withdrawDialog) {
            AlertDialog(
                onDismissRequest = { withdrawDialog = false },
                icon = { Icon(Icons.Default.Warning, null) },
                title = { Text("确认撤销起诉") },
                text = { Text("撤诉后将扣除你 5 点信誉分（防止恶意滥诉），并自动退还被告预扣分及解除临时保护封禁。") },
                dismissButton = { TextButton({ withdrawDialog = false }) { Text("再想想") } },
                confirmButton = {
                    TextButton({
                        withdrawDialog = false
                        scope.launch {
                            try {
                                store.withdraw(case.id)
                                finishAction("已撤诉结案")
                            } catch (e: CancellationException) { throw e }
                            catch (e: Exception) { onNotice("撤诉失败" to (e.message ?: "操作失败")) }
                        }
                    }) { Text("确认撤诉", color = colors.error) }
                }
            )
        }
        if (finalizeDialog) {
            FinalizeDialog(
                store, case, data.isSingleFinalizer, onDismiss = { finalizeDialog = false },
                onFinished = { title, message ->
                    finalizeDialog = false
                    if (title.isBlank()) finishAction(message)
                    else {
                        resultDialog = title to message
                        reload++
                        onChanged()
                    }
                }
            )
        }
        if (discussionDialog) {
            DiscussionDialog(store, case, onDismiss = { discussionDialog = false }, onFinished = {
                discussionDialog = false
                Toast.makeText(context, "讨论已发布", Toast.LENGTH_SHORT).show()
                reload++
            })
        }
    }
    resultDialog?.let { (title, message) ->
        AlertDialog(
            onDismissRequest = { resultDialog = null },
            title = { Text(title) },
            text = { Text(message) },
            confirmButton = { TextButton({ resultDialog = null }) { Text("知道了") } }
        )
    }
}

@Composable
private fun CaseHeaderCard(case: CourtCase, reporterAvatar: String, defendantAvatar: String,
                           onProfile: (Long) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val verdict = courtCaseStatusLabel(case.status, case.verdict)
    val (container, content) = statusColors(case.status, case.verdict)
    Surface(shape = MaterialTheme.shapes.extraLarge, color = colors.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                StatusChip(verdict, container, content)
                StatusChip(case.category, colors.surfaceContainerHigh, colors.onSurfaceVariant)
                if (case.tempBanApplied) StatusChip("已触发24h保护封禁", colors.errorContainer, colors.onErrorContainer)
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                PartyTile(case.reporterId, if (case.merged > 1) "原告 · ${case.merged}人联名" else "原告",
                    case.reporter, reporterAvatar, onProfile, Modifier.weight(1f))
                Text("VS", style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant,
                    fontWeight = FontWeight.Bold)
                PartyTile(case.defendantId, "被告", case.defendant, defendantAvatar, onProfile, Modifier.weight(1f))
            }
            Text("立案时间：${courtFormatTime(case.createdAt, full = true)}",
                style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
        }
    }
}

@Composable
private fun PartyTile(userId: Long, role: String, name: String, avatar: String,
                      onProfile: (Long) -> Unit, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = { if (userId > 0) onProfile(userId) },
        enabled = userId > 0,
        shape = MaterialTheme.shapes.large,
        color = colors.surfaceContainerHigh,
        modifier = modifier
    ) {
        Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CourtAvatar(avatar, name, 34.dp)
            Column(Modifier.weight(1f)) {
                Text(role, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant, maxLines = 1)
                Text(name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (userId > 0) Text("UID #$userId ›", style = MaterialTheme.typography.labelSmall,
                    color = colors.primary, maxLines = 1)
            }
        }
    }
}

@Composable
private fun TargetStatsCard(stats: TargetStats?) {
    val colors = MaterialTheme.colorScheme
    Surface(shape = MaterialTheme.shapes.extraLarge, color = colors.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SectionTitle("被告历史信用档案（供陪审团客观参考）")
            if (stats == null) {
                Text("暂无信用记录", style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            } else {
                StatStrip(listOf(
                    "当前信誉分" to "${stats.reputationScore}/120",
                    "历史封禁" to stats.banCount.toString(),
                    "历史警告" to stats.warnCount.toString(),
                    "累计被举报" to stats.reportedCount.toString()
                ))
                val risky = stats.banCount > 0 || stats.confirmedReportCount >= 2 || stats.reputationScore <= 95
                Text(
                    "历史禁言 ${stats.muteCount} 次  ·  违规成立 ${stats.confirmedReportCount} 次",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (risky) colors.error else colors.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun StatementsCard(case: CourtCase, reportImages: List<String>, defenseImages: List<String>,
                           onImage: (List<String>, Int) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(shape = MaterialTheme.shapes.extraLarge, color = colors.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SectionTitle("原告陈述与证据")
            Text(case.report.ifBlank { "（暂无文字说明）" }, style = MaterialTheme.typography.bodyMedium)
            EvidenceStrip(reportImages, onImage)
            HorizontalDivider(Modifier.padding(vertical = 4.dp))
            SectionTitle("被告申辩与证据")
            Text(
                case.defense.ifBlank { "（被告暂未提交申辩陈述）" },
                style = MaterialTheme.typography.bodyMedium,
                color = if (case.defense.isBlank()) colors.onSurfaceVariant else colors.onSurface
            )
            EvidenceStrip(defenseImages, onImage)
        }
    }
}

@Composable
private fun EvidenceStrip(images: List<String>, onImage: (List<String>, Int) -> Unit) {
    if (images.isEmpty()) return
    val context = LocalContext.current
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        images.forEachIndexed { index, url ->
            AsyncImage(
                model = ImageUtils.createImageRequest(context, url),
                contentDescription = "证据图片 ${index + 1}",
                contentScale = ContentScale.Crop,
                modifier = Modifier.size(92.dp).clip(MaterialTheme.shapes.large)
                    .clickable { onImage(images, index) }
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            )
        }
    }
}

@Composable
private fun ChatEvidenceCard(case: CourtCase, onOpen: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val rows = case.chatEvidenceRows
    val title = rows.firstOrNull()?.chatTitle?.takeIf { it.isNotBlank() }
        ?: if (rows.firstOrNull()?.chatType == 1) "私聊" else "群聊"
    Surface(shape = MaterialTheme.shapes.extraLarge, color = colors.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SectionTitle("提交的聊天记录证据（共 ${rows.size} 条）")
            Surface(
                onClick = onOpen,
                shape = MaterialTheme.shapes.large,
                color = colors.surfaceContainerHigh,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("$title 的举证聊天记录", style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold)
                    rows.take(5).forEach { row ->
                        Text(
                            "${row.senderName}：${row.preview()}",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                            maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                    }
                    HorizontalDivider(Modifier.padding(vertical = 4.dp))
                    Text("点击查看全部 ${rows.size} 条消息（含图片、文件、语音、名片、聊天卡片） ›",
                        style = MaterialTheme.typography.labelLarge, color = colors.primary)
                }
            }
        }
    }
}

private fun CourtChatEvidence.preview(): String {
    val overridden = when (type) {
        2 -> "[图片]"
        3 -> "[语音]"
        4 -> "[文件]"
        7 -> "[名片卡片]"
        8 -> "[小程序卡片]"
        9 -> "[视频]"
        else -> null
    }
    if (overridden != null) return overridden
    if (body.contains("forward_bundle")) return "[聊天记录卡片]"
    val line = body.replace('\n', ' ').replace('\r', ' ').trim()
    return if (line.length > 40) line.take(40) + "…" else line.ifBlank { "[消息]" }
}

@Composable
private fun ChatEvidenceDialog(
    rows: List<CourtChatEvidence>, urls: Map<String, String>,
    onDismiss: () -> Unit, onImage: (List<String>, Int) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    val images = rows.mapNotNull { row ->
        row.mediaId.takeIf { it > 0 }?.let { urls["ocmedia://pub/$it/orig"] }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("聊天记录证据（共 ${rows.size} 条）") },
        text = {
            LazyColumn(Modifier.heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(rows) { row ->
                    Surface(shape = MaterialTheme.shapes.large, color = colors.surfaceContainerHigh) {
                        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(row.senderName, style = MaterialTheme.typography.labelLarge,
                                    color = colors.primary, fontWeight = FontWeight.SemiBold, maxLines = 1)
                                Text(courtFormatTime(row.createdAt), style = MaterialTheme.typography.labelSmall,
                                    color = colors.onSurfaceVariant, maxLines = 1)
                            }
                            Text(row.body.ifBlank { row.preview() }, style = MaterialTheme.typography.bodyMedium)
                            val url = row.mediaId.takeIf { it > 0 }?.let { urls["ocmedia://pub/$it/orig"] }
                            if (url != null) {
                                val index = images.indexOf(url).coerceAtLeast(0)
                                AsyncImage(
                                    model = ImageUtils.createImageRequest(context, url),
                                    contentDescription = "聊天证据图片",
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.size(120.dp).clip(MaterialTheme.shapes.large)
                                        .clickable { onImage(images, index) }
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onDismiss) { Text("关闭") } }
    )
}

@Composable
private fun VoteJuryCard(case: CourtCase, detail: CaseDetail) {
    val colors = MaterialTheme.colorScheme
    Surface(shape = MaterialTheme.shapes.extraLarge, color = colors.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SectionTitle("社区陪审团投票（${case.total}/${case.threshold} 票）")
            if (case.blind) {
                Surface(shape = MaterialTheme.shapes.large, color = colors.tertiaryContainer) {
                    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("盲投保护进行中 · 当前已有 ${case.total} / ${case.threshold} 位陪审员表决",
                            style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold,
                            color = colors.onTertiaryContainer)
                        Text("为避免跟风从众，你在本人提交独立判断前无法查看当前正反票数与陪审意见；投完后或满 ${case.threshold} 票锁案即自动揭晓。",
                            style = MaterialTheme.typography.bodySmall, color = colors.onTertiaryContainer)
                    }
                }
            } else {
                StatStrip(listOf(
                    "支持封禁" to (case.ban ?: 0).toString(),
                    "保留观察" to (case.keep ?: 0).toString(),
                    "投票进度" to "${case.total}/${case.threshold}"
                ))
            }
            if (case.myVote.isNotBlank()) {
                Surface(shape = MaterialTheme.shapes.large, color = colors.secondaryContainer) {
                    Text(
                        "我的投票：${if (case.myVote == "ban") "支持封禁" else "保留观察"}" +
                            if (case.myVoteReason.isNotBlank()) " · ${case.myVoteReason}" else "",
                        Modifier.fillMaxWidth().padding(12.dp),
                        style = MaterialTheme.typography.bodyMedium, color = colors.onSecondaryContainer
                    )
                }
            } else if (!detail.canVote && detail.cannotVoteReason.isNotBlank()) {
                Text("当前不可投票：${detail.cannotVoteReason}", style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant)
            }
            if (!case.blind && detail.votes.isNotEmpty()) {
                Text("陪审员投票意见（${detail.votes.size}）", style = MaterialTheme.typography.labelLarge,
                    color = colors.onSurfaceVariant)
                detail.votes.forEach { vote ->
                    Surface(shape = MaterialTheme.shapes.large, color = colors.surfaceContainerHigh) {
                        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(vote.voterName, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                                StatusChip(
                                    if (vote.vote == "ban") "支持封禁" else "保留观察",
                                    if (vote.vote == "ban") colors.errorContainer else colors.primaryContainer,
                                    if (vote.vote == "ban") colors.onErrorContainer else colors.onPrimaryContainer
                                )
                            }
                            if (vote.reason.isNotBlank()) Text(vote.reason, style = MaterialTheme.typography.bodySmall)
                            Text(courtFormatTime(vote.createdAt), style = MaterialTheme.typography.labelSmall,
                                color = colors.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VerdictCard(case: CourtCase, detail: CaseDetail) {
    val colors = MaterialTheme.colorScheme
    Surface(shape = MaterialTheme.shapes.extraLarge, color = colors.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (case.status == "closed" || case.status == "withdrawn") {
                SectionTitle("终审裁决结果")
                val result = when {
                    case.status == "withdrawn" -> "原告主动撤诉（已退还被告预扣分）"
                    case.verdict == "ban" -> "终审成立 · 封禁" + if (case.banHours > 0) " ${case.banHours} 小时" else "（永久）"
                    else -> "终审无罪 · 保留账号（已退还预扣分）"
                }
                val positive = case.status == "closed" && case.verdict != "ban"
                Text(result, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                    color = if (positive) colors.primary else colors.error)
                if (case.finalActorName.isNotBlank()) {
                    Text("终审裁定：${case.finalActorName} · ${courtFormatTime(case.closedAt, full = true)}",
                        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                }
                if (case.finalNote.isNotBlank()) {
                    Text("裁定说明：${case.finalNote}", style = MaterialTheme.typography.bodyMedium)
                }
            } else {
                SectionTitle("二审合议与终审进度")
                if (detail.awaitingAdmin) {
                    Surface(shape = MaterialTheme.shapes.large, color = colors.errorContainer) {
                        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("二审与公审 10 人观点不一致 · 等待超管裁定",
                                style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold,
                                color = colors.onErrorContainer)
                            if (detail.conflictSummary.isNotBlank()) {
                                Text(detail.conflictSummary, style = MaterialTheme.typography.bodySmall,
                                    color = colors.onErrorContainer)
                            }
                        }
                    }
                }
                if (detail.cannotFinalizeReason.isNotBlank()) {
                    Text(detail.cannotFinalizeReason, style = MaterialTheme.typography.bodySmall,
                        color = colors.error, fontWeight = FontWeight.SemiBold)
                }
                if (detail.finalVotes.isEmpty()) {
                    Text(
                        "规则：普通审核员须待公审满 10 人投票后方可进入二审；二审 2 人一致且与公审一致则生效，不一致则转交超管裁定。超管可无视 10 人公审直接强制裁决。",
                        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant
                    )
                } else {
                    detail.finalVotes.forEach { vote ->
                        Surface(shape = MaterialTheme.shapes.large, color = colors.surfaceContainerHigh) {
                            Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                val decision = if (vote.verdict == "ban") {
                                    "封禁" + if (vote.banHours > 0) " ${vote.banHours}h" else "（永久）"
                                } else "无罪保留"
                                Text("${vote.reviewerName}：$decision", style = MaterialTheme.typography.titleSmall,
                                    color = if (vote.verdict == "ban") colors.error else colors.primary,
                                    fontWeight = FontWeight.SemiBold)
                                if (vote.note.isNotBlank()) {
                                    Text("意见：${vote.note}", style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DiscussionsCard(case: CourtCase, detail: CaseDetail, onSpeak: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val canSpeak = case.status == "open" || case.status == "pending_review"
    Surface(shape = MaterialTheme.shapes.extraLarge, color = colors.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("社区讨论区（${detail.discussions.size}）", Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                if (canSpeak) {
                    AssistChip(onClick = onSpeak, label = { Text("发言") },
                        leadingIcon = { Icon(Icons.Default.Edit, null, Modifier.size(16.dp)) })
                }
            }
            if (detail.discussions.isEmpty()) {
                Text("暂无讨论，欢迎理性发表看法（最多 1000 字）", style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant)
            } else {
                detail.discussions.forEach { item ->
                    Surface(shape = MaterialTheme.shapes.large, color = colors.surfaceContainerHigh) {
                        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(item.userName, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(courtFormatTime(item.createdAt), style = MaterialTheme.typography.labelSmall,
                                    color = colors.onSurfaceVariant)
                            }
                            Text(item.body, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VoteDialog(store: CourtStore, case: CourtCase, onDismiss: () -> Unit,
                       onFinished: (String) -> Unit) {
    var vote by remember(case.id) { mutableStateOf(case.myVote.ifBlank { "ban" }) }
    var reason by remember(case.id) { mutableStateOf(case.myVoteReason) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("陪审团投票") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("请基于事实独立判断（盲投防跟风）。投中终审方向奖励 +2 信誉分与 +5 旧币，误判扣 2 信誉分。",
                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                Surface(shape = MaterialTheme.shapes.large, color = colors.surfaceContainerHigh) {
                    Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("ban" to "支持封禁（认为被告明显违规）", "keep" to "保留观察（认为证据不足或未违规）")
                            .forEach { (value, label) ->
                                Row(Modifier.fillMaxWidth().clickable(enabled = !busy) { vote = value },
                                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    RadioButton(selected = vote == value, onClick = { if (!busy) vote = value })
                                    Text(label, style = MaterialTheme.typography.bodyMedium)
                                }
                            }
                    }
                }
                OutlinedTextField(
                    value = reason, onValueChange = { if (it.length <= 1000) reason = it },
                    label = { Text("投票理由（必填，5~1000 字）") },
                    placeholder = { Text("请客观写出你的判断依据") },
                    supportingText = { Text("${reason.length}/1000") },
                    minLines = 3, maxLines = 6, enabled = !busy, isError = error != null,
                    modifier = Modifier.fillMaxWidth()
                )
                error?.let { Text(it, color = colors.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !busy) { Text("取消") } },
        confirmButton = {
            Button(
                onClick = {
                    val clean = reason.trim()
                    if (clean.length !in 5..1000) {
                        error = "投票理由需在 5~1000 字之间"
                        return@Button
                    }
                    if (busy) return@Button
                    busy = true
                    error = null
                    scope.launch {
                        try {
                            val result = store.vote(case.id, vote, clean)
                            val locked = result.optBoolean("locked", false)
                            onFinished(if (locked) "已投票，满 10 票已自动锁案进入待终审" else "投票已记录，当前票数已为你揭晓")
                        } catch (e: CancellationException) { throw e }
                        catch (e: Exception) { error = e.message ?: "投票失败" }
                        finally { busy = false }
                    }
                },
                enabled = !busy
            ) {
                if (busy) LoadingIndicator(Modifier.size(18.dp)) else Text("提交投票")
            }
        }
    )
}

@Composable
private fun StatementDialog(store: CourtStore, case: CourtCase, isDefendant: Boolean, onDismiss: () -> Unit,
                            onFinished: () -> Unit) {
    var reason by remember(case.id, isDefendant) {
        mutableStateOf(if (isDefendant) case.defense else "")
    }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(if (isDefendant) "提交申辩" else "补充陈述") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    if (isDefendant) "请提交你的申辩陈述（2~1000 字），陪审团与终审员均可查看："
                    else "请补充你对案件的陈述（2~1000 字），陪审团与终审员均可查看：",
                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant
                )
                OutlinedTextField(
                    value = reason, onValueChange = { if (it.length <= 1000) reason = it },
                    label = { Text("陈述内容") }, supportingText = { Text("${reason.length}/1000") },
                    minLines = 4, maxLines = 8, enabled = !busy, isError = error != null,
                    modifier = Modifier.fillMaxWidth()
                )
                error?.let { Text(it, color = colors.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !busy) { Text("取消") } },
        confirmButton = {
            Button(
                onClick = {
                    val clean = reason.trim()
                    if (clean.length !in 2..1000) {
                        error = "陈述需在 2~1000 字之间"
                        return@Button
                    }
                    if (busy) return@Button
                    busy = true
                    error = null
                    scope.launch {
                        try {
                            store.statement(case.id, clean)
                            onFinished()
                        } catch (e: CancellationException) { throw e }
                        catch (e: Exception) { error = e.message ?: "提交失败" }
                        finally { busy = false }
                    }
                },
                enabled = !busy
            ) { Text("提交") }
        }
    )
}

@Composable
private fun FinalizeDialog(store: CourtStore, case: CourtCase, isSingleFinalizer: Boolean, onDismiss: () -> Unit,
                           onFinished: (title: String, message: String) -> Unit) {
    var verdict by remember(case.id) { mutableStateOf("ban") }
    var hours by remember(case.id) { mutableStateOf("72") }
    var note by remember(case.id) { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(if (isSingleFinalizer) "超管强制终审裁定" else "审核员二审合议") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    if (isSingleFinalizer) "超管权限：可无视 10 人公审进度与二审分歧，直接强制封禁或无罪结案，并自动结算陪审员奖惩。"
                    else "审核员二审规则：须公审满 10 人后表决；2 位审核员一致且与公审 10 人观点一致立即生效（时长取较轻一档），若与公审观点不一致将自动转交超管裁定。",
                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant
                )
                Surface(shape = MaterialTheme.shapes.large, color = colors.surfaceContainerHigh) {
                    Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("ban" to "终审成立 · 封禁被告（扣 10 信誉分）", "keep" to "终审无罪 · 保留账号（退还预扣分并解封）")
                            .forEach { (value, label) ->
                                Row(Modifier.fillMaxWidth().clickable(enabled = !busy) { verdict = value },
                                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    RadioButton(selected = verdict == value, onClick = { if (!busy) verdict = value })
                                    Text(label, style = MaterialTheme.typography.bodyMedium)
                                }
                            }
                    }
                }
                if (verdict == "ban") {
                    OutlinedTextField(
                        value = hours, onValueChange = { hours = it.filter { ch -> ch.isDigit() }.take(5) },
                        label = { Text(if (isSingleFinalizer) "封禁时长（小时，0=永久）" else "封禁时长（小时，1~720）") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        enabled = !busy, singleLine = true, modifier = Modifier.fillMaxWidth()
                    )
                }
                OutlinedTextField(
                    value = note, onValueChange = { if (it.length <= 1000) note = it },
                    label = { Text("终审说明（选填，最多 1000 字）") },
                    supportingText = { Text("${note.length}/1000") },
                    minLines = 2, maxLines = 5, enabled = !busy, modifier = Modifier.fillMaxWidth()
                )
                error?.let { Text(it, color = colors.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !busy) { Text("取消") } },
        confirmButton = {
            Button(
                onClick = {
                    val hourValue = if (verdict == "ban") hours.toIntOrNull() ?: 72 else 0
                    if (verdict == "ban") {
                        if (!isSingleFinalizer && hourValue !in 1..720) {
                            error = "普通审核员终审封禁时长需在 1~720 小时"
                            return@Button
                        }
                        if (isSingleFinalizer && hourValue !in 0..8760) {
                            error = "封禁时长需在 0~8760 小时"
                            return@Button
                        }
                    }
                    error = null
                    busy = true
                    scope.launch {
                        try {
                            val result: JSONObject = store.finalizeCase(case.id, verdict, hourValue, note.trim())
                            if (result.optBoolean("finalized", true)) {
                                onFinished("", "终审裁决已生效，陪审员奖惩已自动结算")
                            } else {
                                val conflict = result.optBoolean("conflict_with_jury", false)
                                val title = if (conflict) "二审与公审不一致 · 已转交超管" else "已提交审核员二审"
                                val message = result.optString("pending_summary")
                                    .ifBlank { "已记录你的二审意见，等待第 2 位审核同事确认。" }
                                onFinished(title, message)
                            }
                        } catch (e: CancellationException) { throw e }
                        catch (e: Exception) { error = e.message ?: "终审失败" }
                        finally { busy = false }
                    }
                },
                enabled = !busy
            ) { Text("确认提交") }
        }
    )
}

@Composable
private fun DiscussionDialog(store: CourtStore, case: CourtCase, onDismiss: () -> Unit, onFinished: () -> Unit) {
    var body by remember(case.id) { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("发表社区讨论") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = body, onValueChange = { if (it.length <= 1000) body = it },
                    label = { Text("理性讨论案情（2~1000 字）") },
                    supportingText = { Text("${body.length}/1000") },
                    minLines = 3, maxLines = 6, enabled = !busy, isError = error != null,
                    modifier = Modifier.fillMaxWidth()
                )
                error?.let { Text(it, color = colors.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !busy) { Text("取消") } },
        confirmButton = {
            Button(
                onClick = {
                    val clean = body.trim()
                    if (clean.length !in 2..1000) {
                        error = "讨论内容需在 2~1000 字之间"
                        return@Button
                    }
                    if (busy) return@Button
                    busy = true
                    error = null
                    scope.launch {
                        try {
                            store.discuss(case.id, clean)
                            onFinished()
                        } catch (e: CancellationException) { throw e }
                        catch (e: Exception) { error = e.message ?: "发布失败" }
                        finally { busy = false }
                    }
                },
                enabled = !busy
            ) { Text("发布") }
        }
    )
}

@Composable
private fun CourtRulesDialog(onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("公开法庭审理规则") },
        text = { Text(courtRulesText, Modifier.verticalScroll(rememberScrollState()), style = MaterialTheme.typography.bodyMedium) },
        confirmButton = { TextButton(onDismiss) { Text("我知道了") } }
    )
}

@Composable
private fun FileCaseDialog(onDismiss: () -> Unit, onNext: (Long) -> Unit) {
    var uid by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    val errorText = error
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("发起公开法庭立案（需附证据）") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("公开法庭必须提交实质证据（截图或聊天记录）。\n输入被举报人数字 UID 后，将跳转至举证提交页上传至少 1 张证据截图并同步公开法庭（也可直接在聊天里长按多选消息举报）。",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(
                    value = uid, onValueChange = { uid = it.filter { ch -> ch.isDigit() }.take(16); error = null },
                    label = { Text("对方数字 UID") }, placeholder = { Text("例如 102") },
                    isError = errorText != null, supportingText = if (errorText != null) { { Text(errorText) } } else null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        dismissButton = { TextButton(onDismiss) { Text("取消") } },
        confirmButton = {
            Button(onClick = {
                val id = uid.toLongOrNull()
                if (id == null || id <= 0L) error = "请输入有效的数字 UID"
                else onNext(id)
            }) { Text("下一步 · 上传证据") }
        }
    )
}

@Composable
private fun rememberResolvedRefs(access: OldAccess, refs: List<String>): Map<String, String> {
    var urls by remember(access, refs) { mutableStateOf(emptyMap<String, String>()) }
    LaunchedEffect(access, refs) {
        if (refs.isEmpty()) {
            urls = emptyMap()
            return@LaunchedEffect
        }
        try {
            urls = access.run { api, session -> api.avatars(session, refs) }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { urls = emptyMap() }
    }
    return urls
}

@Composable
private fun CourtAvatar(url: String, name: String, size: Dp = 28.dp) {
    val context = LocalContext.current
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = Modifier.size(size)
    ) {
        if (url.isBlank()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Icon(Icons.Default.Person, name, Modifier.size(size * 0.62f),
                    tint = MaterialTheme.colorScheme.onSecondaryContainer)
            }
        } else {
            AsyncImage(
                model = ImageUtils.createAvatarImageRequest(context, url),
                contentDescription = name,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop
            )
        }
    }
}

@Composable
private fun StatusChip(text: String, container: Color, content: Color) {
    Surface(shape = MaterialTheme.shapes.small, color = container, contentColor = content) {
        Text(
            text, Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold,
            maxLines = 1, overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun StatStrip(items: List<Pair<String, String>>) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items.forEach { (label, value) ->
            Surface(Modifier.weight(1f), shape = MaterialTheme.shapes.large, color = colors.surfaceContainerHigh) {
                Column(Modifier.fillMaxWidth().padding(10.dp), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(value, style = MaterialTheme.typography.titleMedium, color = colors.primary,
                        fontWeight = FontWeight.SemiBold, maxLines = 1)
                    Text(label, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant,
                        maxLines = 2, textAlign = TextAlign.Center)
                }
            }
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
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
private fun CourtLoading() {
    Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { ContainedLoadingIndicator() }
}

@Composable
private fun CourtError(message: String, retry: () -> Unit) {
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.errorContainer) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(message, color = MaterialTheme.colorScheme.onErrorContainer)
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

@Composable
private fun statusColors(status: String, verdict: String): Pair<Color, Color> {
    val colors = MaterialTheme.colorScheme
    return when {
        status == "open" -> colors.tertiaryContainer to colors.onTertiaryContainer
        status == "pending_review" -> colors.secondaryContainer to colors.onSecondaryContainer
        status == "closed" && verdict == "ban" -> colors.errorContainer to colors.onErrorContainer
        status == "closed" -> colors.primaryContainer to colors.onPrimaryContainer
        else -> colors.surfaceContainerHighest to colors.onSurfaceVariant
    }
}
