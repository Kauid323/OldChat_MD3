package com.yhchat.canary.ui.chat

import android.content.Context
import com.yhchat.canary.messaging.attachmentPreview
import com.yhchat.oldchat.EmojiStoreActivity
import com.yhchat.oldchat.startReport
import com.yhchat.oldchat.startShare
import com.yhchat.oldchat.destination
import android.content.Intent
import android.graphics.Bitmap
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.paging.LoadState
import androidx.paging.compose.collectAsLazyPagingItems
import com.yhchat.canary.data.model.ChatMessage
import com.yhchat.canary.ui.chat.ChatComponents.*
import com.yhchat.canary.ui.components.ChatInputBar
import com.yhchat.canary.ui.components.rememberBooleanPreference
import com.yhchat.canary.ui.components.rememberFloatPreference
import com.yhchat.canary.ui.components.rememberIntPreference
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeEffect
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
/**
 * 聊天界面
 */
@OptIn(
    ExperimentalFoundationApi::class,
    ExperimentalLayoutApi::class
)
@Composable
fun ChatScreen(
    chatId: String,
    chatType: Int,
    chatName: String,
    userId: String,
    enableAnimations: Boolean = true,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: ChatViewModel = viewModel(key = "$userId:$chatType:$chatId"),
    onAvatarClick: (String, String, Int, Int) -> Unit = { _, _, _, _ -> },  // 添加第4个参数：当前用户权限
    onImagePickerClick: () -> Unit = {},  // 图片选择器点击回调
    onCameraClick: () -> Unit = {},  // 相机点击回调
    onFilePickerClick: () -> Unit = {},  // 文件选择器点击回调
    onVideoPickerClick: () -> Unit = {},  // 视频选择器点击回调
    imageUriToSend: android.net.Uri? = null,  // 待发送的图片URI
    fileUriToSend: android.net.Uri? = null,  // 待发送的文件URI
    videoUriToSend: android.net.Uri? = null,  // 待发送的视频URI
    onImageSent: () -> Unit = {},  // 图片发送完成回调
    onFileSent: () -> Unit = {},  // 文件发送完成回调
    onVideoSent: () -> Unit = {},  // 视频发送完成回调
    // 搜索跳转参数
    searchTargetMsgId: String? = null,  // 搜索目标消息ID
    searchTargetMsgSeq: Long? = null,  // 搜索目标消息序列号
    isLargeScreen: Boolean = false,  // 大屏模式，跳过imePadding避免悬浮键盘跳动
    chatAvatarUrl: String? = null
) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val useProvider = viewModel.usesProvider(chatId)
    val autoShowKeyboardOnEnter by rememberBooleanPreference(
        "chat_settings", "auto_show_keyboard_on_enter", false
    )
    val cardSender = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == android.app.Activity.RESULT_OK) viewModel.refreshLatestMessages()
    }
    val onlineUsers by viewModel.onlineUsers.collectAsStateWithLifecycle()
    val typingByChat by viewModel.typingParticipants.collectAsStateWithLifecycle()
    var peerId by remember(chatId) { mutableStateOf<String?>(null) }
    var lastLocalEdit by remember(chatId) { mutableLongStateOf(0L) }
    val groupDetails = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == android.app.Activity.RESULT_OK &&
            result.data?.getStringExtra(ChatDetailsActivity.EXTRA_GROUP_ID) == chatId
        ) onBackClick()
    }
    var resolvingPeer by rememberSaveable(chatId) { mutableStateOf(false) }
    if (useProvider && chatType == 1 && resolvingPeer) {
        com.yhchat.oldchat.api.ResolveChatPeer(
            remember(chatId, viewModel) { viewModel.detailAccess(chatId) },
            chatId.substringAfterLast(':').toLong(),
            close = { resolvingPeer = false },
            openUser = { context.startActivity(ChatDetailsActivity.profile(context, userId, it)) }
        )
    }
    remember(context) { migrateChatBlurSettings(context) }
    val inputBackgroundBlurEnabled by rememberBooleanPreference(
        "layout_settings", "input_background_blur_enabled", false
    )
    val inputBackgroundBlurRadius by rememberFloatPreference(
        "layout_settings", "input_background_blur_radius", 24f
    )
    val inputInnerBlurEnabled by rememberBooleanPreference(
        "layout_settings", "input_inner_blur_enabled", false
    )
    val inputInnerBlurRadius by rememberFloatPreference(
        "layout_settings", "input_inner_blur_radius", 24f
    )
    val backgroundBlurType by com.yhchat.canary.ui.components.rememberStringPreference(
        "layout_settings", "input_background_blur_type", "uniform"
    )
    val backgroundBlurStart by rememberFloatPreference(
        "layout_settings", "chat_background_blur_start", 0.65f
    )
    val wallpaperMonetEnabled by rememberBooleanPreference(
        "layout_settings", "chat_wallpaper_monet_enabled", false
    )
    val wallpaperBlurSettingEnabled by rememberBooleanPreference(
        "layout_settings", "chat_wallpaper_blur_enabled", false
    )
    val wallpaperBlurType by com.yhchat.canary.ui.components.rememberStringPreference(
        "layout_settings", "chat_wallpaper_blur_type", "progressive"
    )
    val wallpaperBlurRadius by rememberFloatPreference(
        "layout_settings", "chat_wallpaper_blur_radius", 24f
    )
    val wallpaperBlurReverse by rememberBooleanPreference(
        "layout_settings", "chat_wallpaper_blur_reverse", false
    )
    val topBlurSettingEnabled by rememberBooleanPreference(
        "layout_settings", "chat_top_blur_enabled", false
    )
    val topBlurType by com.yhchat.canary.ui.components.rememberStringPreference(
        "layout_settings", "chat_top_blur_type", "progressive"
    )
    val topBlurRadius by rememberFloatPreference(
        "layout_settings", "chat_top_blur_radius", 24f
    )
    val topBlurReverse by rememberBooleanPreference(
        "layout_settings", "chat_top_blur_reverse", false
    )
    val chatBlurEnabled by rememberBooleanPreference(
        "layout_settings", "chat_blur_enabled", true
    )
    val blurOnlyWithWallpaper by rememberBooleanPreference(
        "layout_settings", "blur_only_with_wallpaper", false
    )
    val topGradientEnabled by rememberBooleanPreference(
        "layout_settings", "chat_top_gradient_enabled", true
    )
    val topGradientStrength by rememberFloatPreference(
        "layout_settings", "chat_top_gradient_strength", 1f
    )
    val inputGradientEnabled by rememberBooleanPreference(
        "layout_settings", "input_background_gradient_enabled", true
    )
    val inputGradientStrength by rememberFloatPreference(
        "layout_settings", "input_background_gradient_strength", 1f
    )
    val wallpaperTextAdaptive by rememberBooleanPreference(
        "layout_settings", "chat_wallpaper_text_adaptive", true
    )
    val wallpaperTextStrength by rememberFloatPreference(
        "layout_settings", "chat_wallpaper_text_strength", 1f
    )
    val wallpaperLabelEnabled by rememberBooleanPreference(
        "layout_settings", "chat_wallpaper_label_enabled", false
    )
    val wallpaperLabelOpacity by rememberFloatPreference(
        "layout_settings", "chat_wallpaper_label_opacity", 0.3f
    )
    val topBackgroundMode by com.yhchat.canary.ui.components.rememberStringPreference("layout_settings", "chat_top_background_mode", "legacy")
    val inputBackgroundMode by com.yhchat.canary.ui.components.rememberStringPreference("layout_settings", "input_background_mode", "legacy")
    val pillBackgroundMode by com.yhchat.canary.ui.components.rememberStringPreference("layout_settings", "input_pill_background_mode", "legacy")
    val topCustomColorEnabled by rememberBooleanPreference("layout_settings", "chat_top_gradient_custom_color_enabled", false)
    val inputCustomColorEnabled by rememberBooleanPreference("layout_settings", "input_background_gradient_custom_color_enabled", false)
    val topCustomColor by com.yhchat.canary.ui.components.rememberStringPreference("layout_settings", "chat_top_gradient_color", "#FF6750A4")
    val inputCustomColor by com.yhchat.canary.ui.components.rememberStringPreference("layout_settings", "input_background_gradient_color", "#FF6750A4")
    val inputBlurReverse by rememberBooleanPreference("layout_settings", "input_background_blur_reverse", false)
    val inputBackdropState = rememberHazeState()
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    var forwardMessage by remember { mutableStateOf<ChatMessage?>(null) }
    var forwardTargets by remember { mutableStateOf<List<com.yhchat.canary.data.model.Conversation>>(emptyList()) }
    var loadingForwardTargets by remember { mutableStateOf(false) }
    var forwardTargetsError by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(forwardMessage, useProvider) {
        if (forwardMessage == null || !useProvider) return@LaunchedEffect
        loadingForwardTargets = true
        forwardTargetsError = null
        try {
            forwardTargets = viewModel.detailAccess(chatId).run { api, session ->
                val dialogs = api.dialogs(session)
                val avatars = api.avatars(session, dialogs.map { it.avatar })
                dialogs.map { dialog ->
                    com.yhchat.canary.data.model.Conversation(
                        chatId = "oldchat:${session.userId}:${dialog.id}", chatType = if (dialog.group) 2 else 1,
                        name = dialog.title, chatContent = dialog.preview, timestampMs = dialog.activityMs,
                        unreadMessage = dialog.unread, at = if (dialog.mentioned) 1 else 0,
                        avatarUrl = avatars[dialog.avatar].orEmpty(),
                        doNotDisturb = if (dialog.muted) 1 else 0, timestamp = dialog.activityMs / 1000
                    )
                }.filterNot { it.chatId == chatId }
            }
        } catch (e: Exception) {
            forwardTargetsError = e.message ?: "读取会话失败"
        } finally {
            loadingForwardTargets = false
        }
    }
    val baseChatColorScheme = MaterialTheme.colorScheme
    val hasWallpaper = !uiState.chatBackgroundUrl.isNullOrBlank()
    val blurAllowed = chatBlurEnabled && (!blurOnlyWithWallpaper || hasWallpaper)
    val wallpaperBlurEnabled = wallpaperBlurSettingEnabled && blurAllowed
    val inputBackdropEnabled = chatRegionBlur(inputBackgroundMode, inputBackgroundBlurEnabled) && inputBackgroundBlurRadius.isFinite() &&
        inputBackgroundBlurRadius > 0f && blurAllowed
    val inputInnerBackdropEnabled = chatRegionBlur(pillBackgroundMode, inputInnerBlurEnabled) && inputInnerBlurRadius.isFinite() &&
        inputInnerBlurRadius > 0f && blurAllowed
    val topBlurEnabled = chatRegionBlur(topBackgroundMode, topBlurSettingEnabled) && blurAllowed && topBlurRadius.isFinite() && topBlurRadius > 0f
    val effectiveTopMode = if (topBackgroundMode in listOf("blur", "progressive") && !topBlurEnabled) "solid" else topBackgroundMode
    val inputSolid = inputBackgroundMode == "solid" || (inputBackgroundMode in listOf("blur", "progressive") && !inputBackdropEnabled)
    val chromeBackdropEnabled = inputBackdropEnabled || inputInnerBackdropEnabled || topBlurEnabled
    val wallpaperAppearance by rememberChatWallpaperAppearance(
        wallpaperUrl = uiState.chatBackgroundUrl,
        monetEnabled = wallpaperMonetEnabled,
        backdrop = baseChatColorScheme.background
    )
    val wallpaperMonetSeed = wallpaperAppearance?.seed
    val chatColorScheme = remember(baseChatColorScheme, wallpaperMonetSeed) {
        wallpaperMonetSeed?.let { wallpaperMonetColorScheme(baseChatColorScheme, it) }
            ?: baseChatColorScheme
    }
    val pagingItems = viewModel.pagedMessages.collectAsLazyPagingItems()
    val currentPagingSnapshot: List<ChatMessage> = pagingItems.itemSnapshotList.items
    val pagingWindowKey = remember(currentPagingSnapshot) {
        "${currentPagingSnapshot.size}:${currentPagingSnapshot.firstOrNull()?.msgId}:${currentPagingSnapshot.lastOrNull()?.msgId}"
    }
    val pagingRefreshState = pagingItems.loadState.refresh
    val retainedPagingSnapshot by viewModel.loadedPagedMessages.collectAsStateWithLifecycle()
    val completedEmptyPagingRefresh = currentPagingSnapshot.isEmpty() &&
        pagingRefreshState is LoadState.NotLoading && pagingRefreshState.endOfPaginationReached
    val pagingSnapshot = when {
        currentPagingSnapshot.isNotEmpty() -> currentPagingSnapshot
        completedEmptyPagingRefresh -> emptyList()
        else -> retainedPagingSnapshot
    }
    val liveMessages = viewModel.messages.toList()
    val deletedMessageIds = viewModel.deletedMessageIds.toSet()
    val renderedMessageEntries: List<RenderedChatMessage> = remember(
        pagingSnapshot,
        liveMessages,
        deletedMessageIds
    ) {
        mergePagedAndLiveMessages(pagingSnapshot, liveMessages, deletedMessageIds)
    }
    val reversedMessages = remember(renderedMessageEntries) {
        renderedMessageEntries.map { it.message }
    }
    val messages = remember(reversedMessages) { reversedMessages.asReversed() }
    LaunchedEffect(pagingSnapshot, pagingRefreshState) {
        viewModel.updateLoadedPagedMessages(
            pagingSnapshot,
            clearIfEmpty = completedEmptyPagingRefresh
        )
    }
    val collapsedMessageIds = viewModel.collapsedMessageIds
    val messageItemKeys = remember(reversedMessages) {
        buildMessageItemKeys(reversedMessages)
    }
    // Animate only live messages newly inserted ahead of the existing window.
    // History loads, refreshes and reopening a chat must not replay insertion.
    val seenMessageKeys = remember(chatId, chatType) { messageItemKeys.toMutableSet() }
    val insertingMessageKeys = remember(chatId, chatType, messageItemKeys) {
        val liveMessageIds = liveMessages.mapTo(mutableSetOf()) { it.msgId }
        messageItemKeys.takeWhile { it !in seenMessageKeys }
            .filterIndexed { index, _ -> reversedMessages[index].msgId in liveMessageIds }
            .toSet()
    }
    SideEffect { seenMessageKeys.addAll(messageItemKeys) }
    val messageListIdentity = remember(messageItemKeys) {
        buildMessageListIdentity(messageItemKeys)
    }

    var inputText by rememberSaveable(chatId) { mutableStateOf("") }
    var inputFocused by remember(chatId) { mutableStateOf(false) }
    var multiSelectMode by remember(chatId) { mutableStateOf(false) }
    var selectedMessageIds by remember(chatId) { mutableStateOf(setOf<String>()) }
    var pendingSelectionReport by remember(chatId) { mutableStateOf<SelectionReport?>(null) }
    fun exitMultiSelect() {
        multiSelectMode = false
        selectedMessageIds = emptySet()
        pendingSelectionReport = null
    }
    fun openReportForSelection() {
        val selected = messages.filter { msg ->
            msg.msgId in selectedMessageIds && msg.msgDeleteTime == null && msg.content.systemNotice == null
        }.mapNotNull { msg ->
            val seq = msg.msgSeq ?: msg.msgId.substringAfterLast(':').toLongOrNull()
            if (seq != null && seq > 0L) msg to seq else null
        }
        if (selected.isEmpty()) {
            Toast.makeText(context, "所选消息尚未同步到服务器，暂无法举报", Toast.LENGTH_SHORT).show()
            return
        }
        val recent = selected.sortedByDescending { it.second }.take(20).sortedBy { it.second }
        if (selected.size > 20) {
            Toast.makeText(context, "最多选择 20 条聊天消息作为证据，已保留最近 20 条", Toast.LENGTH_SHORT).show()
        }
        val chatNumeric = chatId.substringAfterLast(':').toLongOrNull() ?: 0L
        if (chatNumeric <= 0L) {
            Toast.makeText(context, "当前会话无法举报", Toast.LENGTH_SHORT).show()
            return
        }
        val targets = recent.filter { it.first.direction != "right" }
        if (targets.isEmpty()) {
            Toast.makeText(context, "请至少勾选一条对方发送的消息作为被举报目标", Toast.LENGTH_SHORT).show()
            return
        }
        val seqs = recent.map { it.second }
        val previews = recent.map { (msg, _) ->
            val text = msg.attachmentPreview().replace('\n', ' ').trim()
            "${msg.sender.name}：${if (text.length > 40) text.take(40) + "…" else text.ifBlank { "[消息]" }}"
        }
        val speakers = targets.groupBy { it.first.sender.chatId }.map { (senderKey, rows) ->
            val first = rows.first().first
            val uid = senderKey.removePrefix("oldchat:").toLongOrNull() ?: 0L
            ReportSpeaker(uid, first.sender.name.ifBlank { "UID $uid" }, rows.map { it.second })
        }
        val summary = "已选择 ${seqs.size} 条聊天消息作为证据（含图片、文件、聊天卡片等，将由服务端抓取防篡改快照）"
        if (speakers.size == 1) {
            val speaker = speakers.first()
            context.startReport(
                userId, "message", speaker.seqs.first(), chatNumeric, speaker.name, summary, seqs, previews
            )
            exitMultiSelect()
        } else {
            pendingSelectionReport = SelectionReport(chatNumeric, speakers, seqs, previews, summary)
        }
    }
    val listState = rememberLazyListState()
    val latestRows by androidx.compose.runtime.rememberUpdatedState(reversedMessages)
    var lastAutoAppendWindowKey by remember(chatId, chatType) { mutableStateOf<String?>(null) }

    // @用户状态 (userId -> userName)
    var mentionedUsers by remember(chatId) { mutableStateOf<Map<String, String>>(emptyMap()) }

    // 图片预览状态
    var showImageViewer by rememberSaveable { mutableStateOf(false) }
    var currentImageUrl by rememberSaveable { mutableStateOf<String?>(null) }

    var currentImageGallery by rememberSaveable { mutableStateOf<List<String>>(emptyList()) }
    var currentImageIndex by rememberSaveable { mutableStateOf(0) }
    val chatImageGallery by remember(messages) {
        derivedStateOf { buildChatImageGallery(messages) }
    }
    // 滚动到底部按钮状态
    var showScrollToBottomButton by remember { mutableStateOf(false) }
    // 用户是否处于“粘底”状态（只由用户滚动行为改变，不受新消息插入瞬时布局影响）
    var shouldStickToBottom by remember { mutableStateOf(true) }
    // WS 新消息到来后的待执行自动滚动标记（等列表插入完成后再滚动）
    var pendingAutoScrollToBottom by remember { mutableStateOf(false) }
    // WS 新消息到来且用户不在底部时，保持当前可视锚点，避免列表自己跳动
    var pendingPreserveVisibleAnchor by remember { mutableStateOf<ListAnchorSnapshot?>(null) }
    val coroutineScope = rememberCoroutineScope()

    // 进入会话时的未读/@ 快照和右侧跳转按钮状态
    val incomingMessages = remember(messages) {
        messages.filter {
            it.direction != "right" && it.msgDeleteTime == null && it.content.systemNotice == null
        }
    }
    val loadedFirstUnreadId = remember(incomingMessages, uiState.unreadAtOpen) {
        uiState.unreadAtOpen.takeIf { it > 0 }?.let { count ->
            incomingMessages.getOrNull(incomingMessages.size - count)?.msgId
        }
    }
    val mentionMessages = remember(messages) {
        messages.filter {
            it.mentionsMe && it.direction != "right" &&
                it.msgDeleteTime == null && it.content.systemNotice == null
        }
    }
    var unreadJumpHandled by remember(chatId, chatType) { mutableStateOf(false) }
    var unreadJumpBusy by remember(chatId, chatType) { mutableStateOf(false) }
    var mentionJumpBusy by remember(chatId, chatType) { mutableStateOf(false) }
    var mentionInitialHandled by remember(chatId, chatType) { mutableStateOf(false) }
    var handledMentionIds by remember(chatId, chatType) { mutableStateOf(setOf<String>()) }
    // 打开会话时未读消息的 id 集合：已加载消息的末尾 N 条（N = unreadAtOpen）。
    // 消息还没全部加载进来时，已加载的那部分全部视为未读（和 loadedFirstUnreadId 的推算方式一致）。
    val unreadIdSetAtOpen = remember(incomingMessages, uiState.unreadAtOpen) {
        val count = uiState.unreadAtOpen
        if (count <= 0) emptySet()
        else if (incomingMessages.size <= count) incomingMessages.map { it.msgId }.toSet()
        else incomingMessages.takeLast(count).map { it.msgId }.toSet()
    }
    // 每条未读消息滑入屏幕一次就算“已读”，未读数随之减少，而不是整包一次性消失。
    var seenUnreadIds by remember(chatId, chatType) { mutableStateOf(setOf<String>()) }
    val remainingUnreadCount = (uiState.unreadAtOpen - seenUnreadIds.size).coerceAtLeast(0)
    val showUnreadJump = remainingUnreadCount > 0 && !unreadJumpHandled
    val showMentionJump = (!mentionInitialHandled && uiState.mentionAtOpen > 0) ||
        mentionMessages.any { it.msgId !in handledMentionIds }

    fun jumpToUnread() {
        if (unreadJumpBusy || uiState.unreadAtOpen <= 0) return
        val count = uiState.unreadAtOpen
        unreadJumpBusy = true
        coroutineScope.launch {
            try {
                val target = viewModel.findUnreadTarget(count)
                if (target != null) {
                    unreadJumpHandled = true
                    viewModel.loadMessageByIdAndScroll(target.msgId, target.msgSeq)
                } else {
                    Toast.makeText(context, "未找到未读消息", Toast.LENGTH_SHORT).show()
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Toast.makeText(context, e.message ?: "定位未读失败", Toast.LENGTH_SHORT).show()
            } finally {
                unreadJumpBusy = false
            }
        }
    }

    fun jumpToMention() {
        if (mentionJumpBusy) return
        val excluded = handledMentionIds
        mentionJumpBusy = true
        coroutineScope.launch {
            try {
                val target = viewModel.findMentionTarget(excluded)
                if (target != null) {
                    handledMentionIds = handledMentionIds + target.msgId
                    mentionInitialHandled = true
                    viewModel.loadMessageByIdAndScroll(target.msgId, target.msgSeq)
                } else {
                    mentionInitialHandled = true
                    Toast.makeText(context, "未找到@我的消息", Toast.LENGTH_SHORT).show()
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Toast.makeText(context, e.message ?: "定位@消息失败", Toast.LENGTH_SHORT).show()
            } finally {
                mentionJumpBusy = false
            }
        }
    }

    // 引用消息状态
    var quotedMessageId by remember(chatId, chatType) { mutableStateOf<String?>(null) }
    var quotedMessageText by remember(chatId, chatType) { mutableStateOf<String?>(null) }
    var quotedImageUrl by remember(chatId, chatType) { mutableStateOf<String?>(null) }
    var quotedImageName by remember(chatId, chatType) { mutableStateOf<String?>(null) }
    var quotedVideoUrl by remember(chatId, chatType) { mutableStateOf<String?>(null) }
    var quotedVideoTime by remember(chatId, chatType) { mutableStateOf<Long?>(null) }

    // 输入框焦点请求器
    val inputFocusRequester = remember { FocusRequester() }

    // 键盘显示状态
    var shouldShowKeyboard by remember { mutableStateOf(false) }

    // 高亮消息ID（用于跳转到引用消息时高亮显示）
    var highlightedMessageId by remember { mutableStateOf<String?>(null) }

    // 读取内容设置：是否允许发送空文本消息
    val isSendTextAllowEmptySetting = context.getSharedPreferences("send_text_settings", Context.MODE_PRIVATE).getBoolean("send_text_allow_empty", false)
    BackHandler(enabled = multiSelectMode) { exitMultiSelect() }

    // 初始化聊天
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    LaunchedEffect(chatId, chatType, userId, owner) {
        viewModel.initChat(chatId, chatType, userId)
        owner.lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
            viewModel.setChatVisible(chatId, true)
            try {
            launch {
                try { peerId = viewModel.peerForChat(chatId) }
                catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (_: Exception) { }
            }
            launch {
                var lastPulse = 0L
                while (true) {
                    val now = android.os.SystemClock.elapsedRealtime()
                    val recentlyActive = lastLocalEdit > 0L && now - lastLocalEdit < 5000L
                    // Focusing the composer or editing its text both start a short typing window.
                    if (recentlyActive && (inputFocused || inputText.isNotBlank()) &&
                        now - lastPulse >= 4000L) {
                        lastPulse = now
                        viewModel.sendTyping(chatId)
                    }
                    delay(1000)
                }
            }
            launch { viewModel.observeGroupRoles(chatId, chatType) }
            viewModel.observeProvider(chatId, chatType) {
                listState.layoutInfo.visibleItemsInfo.mapNotNull { item ->
                    latestRows.getOrNull(item.index)?.takeIf { it.chatId == chatId && it.msgDeleteTime == null }
                }
            }
            } finally {
                viewModel.setChatVisible(chatId, false)
            }
        }
    }

    // 进入聊天时的输入法行为：低版本 Android 可能因输入框获得首焦而自动弹出。
    LaunchedEffect(chatId, chatType, autoShowKeyboardOnEnter) {
        if (autoShowKeyboardOnEnter) {
            delay(250)
            shouldShowKeyboard = true
            delay(100)
            shouldShowKeyboard = false
        } else {
            focusManager.clearFocus()
            keyboardController?.hide()
            delay(120)
            if (!inputFocused) {
                focusManager.clearFocus()
                keyboardController?.hide()
            }
        }
    }
    if (useProvider) {
        val current by viewModel.providerAccount.collectAsStateWithLifecycle()
        LaunchedEffect(current, userId) { if (current != userId) onBackClick() }
    }

    val showRefreshButton by rememberBooleanPreference("layout_settings", "chat_show_refresh_button", true)
    val hideTopAppBar by rememberBooleanPreference("layout_settings", "chat_hide_top_app_bar", false)
    val wallpaperMap = rememberChatBlurMap("wallpaper")
    val inputMap = rememberMappedHaze(rememberChatBlurMap("input"),
        inputBackdropEnabled && chatRegionProgressive(inputBackgroundMode, backgroundBlurType),
        reverse = inputBlurReverse)
    val innerMap = rememberMappedHaze(rememberChatBlurMap("inner"), inputInnerBackdropEnabled && pillBackgroundMode == "legacy")
    val topMap = rememberMappedHaze(
        rememberChatBlurMap("top"),
        topBlurEnabled && chatRegionProgressive(topBackgroundMode, topBlurType) && !hideTopAppBar,
        reverse = topBlurReverse
    )
    val enableChatContextMenu by rememberBooleanPreference(
        "chat_settings",
        "enable_chat_context_menu",
        true
    )
    val enableSwipeToQuote by rememberBooleanPreference(
        "chat_settings",
        "enable_swipe_to_quote",
        true
    )
    val quoteClickDirectJump by rememberBooleanPreference("chat_settings", "quote_click_direct_jump", true)
    val swipeToQuoteDirectionPreference by rememberIntPreference(
        "chat_settings",
        "swipe_to_quote_direction",
        SwipeToQuoteDirection.BOTH.preferenceValue
    )
    val swipeToQuoteDirection = SwipeToQuoteDirection.fromPreference(swipeToQuoteDirectionPreference)
    val swipeMessageActionPreference by rememberIntPreference(
        "chat_settings",
        "swipe_message_action",
        SwipeMessageAction.QUOTE.preferenceValue
    )
    val swipeMessageAction = SwipeMessageAction.fromPreference(swipeMessageActionPreference)

    // 处理搜索跳转：当有搜索目标消息ID时，自动跳转到该消息
    LaunchedEffect(searchTargetMsgId, searchTargetMsgSeq) {
        if (!searchTargetMsgId.isNullOrEmpty()) {
            // 延迟一下确保聊天已初始化
            kotlinx.coroutines.delay(500)
            viewModel.loadMessageByIdAndScroll(searchTargetMsgId, searchTargetMsgSeq)
        }
    }

    // 监听定向滚动/搜索跳转事件
    LaunchedEffect(uiState.scrollToMsgId, messages) {
        val targetId = uiState.scrollToMsgId
        if (!targetId.isNullOrEmpty() && messages.isNotEmpty()) {
            val targetIndex = reversedMessages.indexOfFirst { it.msgId == targetId }
            if (targetIndex != -1) {
                highlightedMessageId = targetId
                listState.animateScrollToItem(targetIndex)
                viewModel.clearScrollToMsgId()
            }
        }
    }
    LaunchedEffect(highlightedMessageId) {
        if (highlightedMessageId != null) {
            delay(3000)
            highlightedMessageId = null
        }
    }
    // 加载聊天背景
    LaunchedEffect(chatId) {
        viewModel.loadChatBackground(context, chatId)
    }
    // 处理图片发送
    LaunchedEffect(imageUriToSend) {
        imageUriToSend?.let { uri ->
            val imageSendJob = viewModel.uploadAndSendImage(
                context = context,
                imageUri = uri,
                quoteMsgId = quotedMessageId,
                quoteMsgText = quotedMessageText,
                quoteImageUrl = quotedImageUrl,
                quoteImageName = quotedImageName,
                quoteVideoUrl = quotedVideoUrl,
                quoteVideoTime = quotedVideoTime
            )
            // 仅文本支持引用的服务保留引用，供下一条文本使用。
            // uploadAndSendImage 在 ViewModel 中异步执行；必须等待上传和发送
            // 都结束，才能让 Activity 推进下一张，否则会取消上一张上传。
            // 单张失败已有错误提示，仍继续处理其余已选图片。
            imageSendJob.join()
            onImageSent()
        }
    }

    // 监听待发送的文件
    LaunchedEffect(fileUriToSend) {
        fileUriToSend?.let { uri ->
            viewModel.uploadAndSendFile(
                context = context,
                fileUri = uri,
                quoteMsgId = quotedMessageId,
                quoteMsgText = quotedMessageText,
                quoteImageUrl = quotedImageUrl,
                quoteImageName = quotedImageName,
                quoteVideoUrl = quotedVideoUrl,
                quoteVideoTime = quotedVideoTime
            )
            // 仅文本支持引用的服务保留引用，供下一条文本使用。
            // 通知已发送
            onFileSent()
        }
    }

    // 监听待发送的视频
    LaunchedEffect(videoUriToSend) {
        videoUriToSend?.let { uri ->
            viewModel.uploadAndSendVideo(
                context = context,
                videoUri = uri,
                quoteMsgId = quotedMessageId,
                quoteMsgText = quotedMessageText,
                quoteImageUrl = quotedImageUrl,
                quoteImageName = quotedImageName,
                quoteVideoUrl = quotedVideoUrl,
                quoteVideoTime = quotedVideoTime
            )
            // 仅文本支持引用的服务保留引用，供下一条文本使用。
            // 通知已发送
            onVideoSent()
        }
    }

    // 退出时保存读取位置和草稿
    DisposableEffect(Unit) {
        onDispose {
            viewModel.saveCurrentReadPosition()
            // 保存草稿
            val savedText = inputText
            if (savedText.isNotEmpty()) {
                viewModel.saveDraft(savedText)
            } else {
                viewModel.clearDraft()
            }
        }
    }

    // 进入时恢复草稿
    LaunchedEffect(chatId, chatType) {
        val draft = viewModel.getDraft(chatId, chatType)
        if (!draft.isNullOrEmpty() && inputText.isEmpty()) {
            inputText = draft
        }
    }

    // 与“回到最新消息”按钮保持一致：index=0 且 offset<=100 视为在底部
    fun isAtBottom(): Boolean {
        return listState.firstVisibleItemIndex == 0 &&
                listState.firstVisibleItemScrollOffset <= 100
    }

    // Paging 以最新消息为 index=0；用户向上浏览至当前已加载窗口的 80% 时提示加载更早历史。
    LaunchedEffect(listState, pagingItems, pagingWindowKey, renderedMessageEntries.size) {
        var appendWasLoading = false
        snapshotFlow {
            Triple(
                listState.firstVisibleItemIndex,
                listState.isScrollInProgress,
                pagingItems.loadState.append
            )
        }.collect { (firstVisibleIndex, isScrolling, appendState) ->
            val loadedCount = renderedMessageEntries.size
            val thresholdIndex = ((loadedCount * 8 + 9) / 10) - 1
            if (appendState is LoadState.Loading) appendWasLoading = true
            if (appendWasLoading && appendState is LoadState.NotLoading) {
                appendWasLoading = false
                lastAutoAppendWindowKey = null
            }
            val canAppend = when (appendState) {
                is LoadState.Loading, is LoadState.Error -> false
                is LoadState.NotLoading -> !appendState.endOfPaginationReached
            }
            if (loadedCount > 0 && firstVisibleIndex < thresholdIndex) {
                lastAutoAppendWindowKey = null
            }
            // Paging can refresh before this composition's captured snapshot is replaced.
            // Calculate the hint from the live presenter, never from the old window.
            val latestPagingSnapshot = pagingItems.itemSnapshotList
            if (
                isScrolling &&
                loadedCount > 0 &&
                firstVisibleIndex >= thresholdIndex &&
                latestPagingSnapshot.size > 0 &&
                canAppend &&
                lastAutoAppendWindowKey != pagingWindowKey
            ) {
                lastAutoAppendWindowKey = pagingWindowKey
                // get(index) emits a viewport hint; touching the final loaded item requests append.
                pagingItems[latestPagingSnapshot.size - 1]
            }
        }
    }

    // 监听滚动状态：更新“粘底”状态，并决定是否显示“回到最新消息”按钮
    LaunchedEffect(listState) {
        snapshotFlow { isAtBottom() to listState.isScrollInProgress }.collect { (atBottom, scrolling) ->
            // Ignore temporary offsets from inserts when the list is not scrolling.
            if (scrolling || atBottom) shouldStickToBottom = atBottom
            showScrollToBottomButton = !atBottom
        }
    }

    // 第一条未读或 @ 消息滚入屏幕后，不再显示对应的跳转按钮。
    LaunchedEffect(listState, reversedMessages, loadedFirstUnreadId, mentionMessages, unreadIdSetAtOpen) {
        snapshotFlow {
            listState.layoutInfo.visibleItemsInfo.mapNotNull { item ->
                reversedMessages.getOrNull(item.index)?.msgId
            }
        }.collect { visibleIds ->
            if (!unreadJumpHandled && loadedFirstUnreadId != null && loadedFirstUnreadId in visibleIds) {
                unreadJumpHandled = true
            }
            // 滑入屏幕的未读消息逐条标记为已读，未读数随之递减；全部看过后隐藏跳转按钮。
            if (unreadIdSetAtOpen.isNotEmpty()) {
                val newlySeen = visibleIds.asSequence()
                    .filter { it in unreadIdSetAtOpen && it !in seenUnreadIds }
                    .toSet()
                if (newlySeen.isNotEmpty()) {
                    seenUnreadIds = seenUnreadIds + newlySeen
                    if (seenUnreadIds.size >= uiState.unreadAtOpen) {
                        unreadJumpHandled = true
                    }
                }
            }
            val seenMentionIds = mentionMessages.asSequence().map { it.msgId }
                .filter { it in visibleIds && it !in handledMentionIds }.toSet()
            if (seenMentionIds.isNotEmpty()) {
                handledMentionIds = handledMentionIds + seenMentionIds
                mentionInitialHandled = true
            }
        }
    }

    // WebSocket 新消息处理：仅在底部时自动滚动
    LaunchedEffect(uiState.newMessageReceived) {
        if (uiState.newMessageReceived) {
            // 记录是否需要在“消息真正插入后”执行自动滚动/保持当前可视位置
            if (shouldStickToBottom) {
                pendingAutoScrollToBottom = true
                pendingPreserveVisibleAnchor = null
            } else {
                pendingAutoScrollToBottom = false
                val anchorIndex = listState.firstVisibleItemIndex
                val anchorKey = messageItemKeys.getOrNull(anchorIndex)
                pendingPreserveVisibleAnchor = anchorKey?.let {
                    ListAnchorSnapshot(
                        messageKey = it,
                        scrollOffset = listState.firstVisibleItemScrollOffset,
                        listIdentity = messageListIdentity
                    )
                }
            }

            // 重置新消息标记
            viewModel.resetNewMessageFlag()
        }
    }

    // 消息数量变化后再执行自动滚动，避免时序问题导致“未滚到最新”
    LaunchedEffect(messageListIdentity, pendingAutoScrollToBottom, pendingPreserveVisibleAnchor) {
        if (pendingAutoScrollToBottom) {
            listState.scrollToItem(0)
            pendingAutoScrollToBottom = false
            return@LaunchedEffect
        }

        val anchorSnapshot = pendingPreserveVisibleAnchor
        if (anchorSnapshot != null && messageListIdentity != anchorSnapshot.listIdentity) {
            val restoredIndex = messageItemKeys.indexOf(anchorSnapshot.messageKey)
            if (restoredIndex >= 0) {
                listState.scrollToItem(
                    index = restoredIndex,
                    scrollOffset = anchorSnapshot.scrollOffset
                )
            }
            pendingPreserveVisibleAnchor = null
        }
    }

    // 应用聊天背景与局部动态主题
    MaterialTheme(colorScheme = chatColorScheme) {
    CompositionLocalProvider(LocalChatWallpaperColors provides (wallpaperMonetSeed != null)) {
    val inputBackdropColor = MaterialTheme.colorScheme.surface
    val chatBackdropColor = MaterialTheme.colorScheme.background
    val wallpaperDarkText = wallpaperAppearance?.darkText == true
    CompositionLocalProvider(
        LocalChatWallpaper provides hasWallpaper,
        LocalChatWallpaperDarkText provides wallpaperDarkText,
        LocalChatWallpaperLabelColor provides (wallpaperAppearance?.labelColor ?: Color.Unspecified),
        LocalChatWallpaperTextAdaptive provides wallpaperTextAdaptive,
        LocalChatWallpaperTextStrength provides wallpaperTextStrength,
        LocalChatWallpaperLabelEnabled provides wallpaperLabelEnabled,
        LocalChatWallpaperLabelOpacity provides wallpaperLabelOpacity
    ) {
    Box(
        modifier = modifier.fillMaxSize().background(chatBackdropColor)
    ) {
        // The wallpaper is blurred once, behind every component; foreground content stays sharp.
        val inputInnerBlurModifier = if (inputInnerBackdropEnabled) {
            Modifier.hazeEffect(inputBackdropState) {
                backgroundColor = chatBackdropColor
                progressive = if (pillBackgroundMode == "legacy") innerMap.value else null
                blurRadius = inputInnerBlurRadius.coerceIn(1f, 60f).dp
                tints = listOf(HazeTint(inputBackdropColor.copy(alpha = 0.18f)))
                noiseFactor = 0f
                fallbackTint = HazeTint(inputBackdropColor.copy(alpha = 0.72f))
            }
        } else {
            Modifier
        }
        if (hasWallpaper) {
            com.yhchat.canary.ui.background.ChatWallpaperImage(
                wallpaperUrl = uiState.chatBackgroundUrl.orEmpty(),
                animateLoad = enableAnimations,
                modifier = Modifier
                    .fillMaxSize()
                    .then(if (chromeBackdropEnabled) Modifier.hazeSource(inputBackdropState, zIndex = -1f) else Modifier)
                    .then(if (wallpaperBlurEnabled && wallpaperBlurType == "progressive" && wallpaperMap.mode != "legacy") {
                        Modifier.mappedWallpaperBlur(wallpaperMap, wallpaperBlurRadius, wallpaperBlurReverse)
                    } else Modifier.chatWallpaperBlur(wallpaperBlurEnabled, wallpaperBlurType == "progressive",
                        wallpaperBlurRadius, backgroundBlurStart, wallpaperBlurReverse))
                    .then(Modifier.graphicsLayer { alpha = 0.88f })
            )
        }

        Surface(
            modifier = Modifier.fillMaxSize(),
            color = if (hasWallpaper) Color.Transparent else MaterialTheme.colorScheme.background
        ) {
            val density = androidx.compose.ui.platform.LocalDensity.current
            val statusBarHeight = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
            var topOverlayHeightPx by remember { mutableIntStateOf(0) }
            val topOverlayPadding = with(density) { topOverlayHeightPx.toDp() }
            ChatStatusBar(
                darkIcons = if (hasWallpaper && topGradientEnabled) wallpaperDarkText else chatBackdropColor.luminance() > 0.179f,
                enabled = !isLargeScreen
            )
            Box(modifier = Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .then(if (!isLargeScreen) Modifier.imePadding() else Modifier)
            ) {
        // 消息列表和底部控件共用一个区域：列表铺满，控件叠放在列表上方。
        var bottomOverlayHeightPx by remember { mutableIntStateOf(0) }
        val bottomOverlayPadding = with(androidx.compose.ui.platform.LocalDensity.current) {
            bottomOverlayHeightPx.toDp()
        } + 8.dp
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) {
        // 消息列表铺满中间区域，为底部输入区提供模糊背景。
        val pullRefreshState = rememberPullToRefreshState()
        PullToRefreshBox(
            isRefreshing = pagingItems.loadState.refresh is LoadState.Loading,
            onRefresh = { viewModel.refreshLatestMessages() },
            state = pullRefreshState,
            indicator = {
                androidx.compose.material3.pulltorefresh.PullToRefreshDefaults.Indicator(
                    state = pullRefreshState,
                    isRefreshing = pagingItems.loadState.refresh is LoadState.Loading,
                    modifier = Modifier.align(Alignment.TopCenter)
                        .padding(top = maxOf(topOverlayPadding, statusBarHeight))
                )
            },
            modifier = Modifier
                .fillMaxSize()
                .clipToBounds()
                .then(
                    if (chromeBackdropEnabled) Modifier.hazeSource(inputBackdropState) else Modifier
                )
        ) {
            if (pagingItems.loadState.refresh is LoadState.Loading && messages.isEmpty()) {
                // 初始加载状态
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator()
                }
            } else {
                val messageListModifier = Modifier.fillMaxSize()

                LazyColumn(
                    state = listState,
                    modifier = messageListModifier,
                    contentPadding = PaddingValues(
                        start = 8.dp,
                        top = maxOf(topOverlayPadding, statusBarHeight) + 8.dp,
                        end = 8.dp,
                        bottom = bottomOverlayPadding
                    ),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    reverseLayout = true // 最新消息在底部
                ) {
                    items(
                        count = renderedMessageEntries.size,
                        key = { index -> messageItemKeys[index] },
                        contentType = { index -> reversedMessages[index].contentType }
                    ) { index ->
                        val entry = renderedMessageEntries[index]
                        entry.pagingIndex?.let { pagingIndex ->
                            // Retained rows may belong to the previous Paging generation.
                            // Only hint an index that still represents this message.
                            val latestSnapshot = pagingItems.itemSnapshotList
                            if (pagingIndex in 0 until latestSnapshot.size &&
                                latestSnapshot[pagingIndex]?.let { buildStableMessageIdentity(it) } ==
                                buildStableMessageIdentity(entry.message)
                            ) {
                                pagingItems[pagingIndex]
                            }
                        }
                        val message = entry.message
                        val isMyMessage = if (userId.isNotBlank() && message.sender.chatId.isNotBlank()) {
                            message.sender.chatId == userId
                        } else {
                            viewModel.isMyMessage(message)
                        }
                        val messageSeq = message.msgSeq ?: message.msgId.substringAfterLast(':').toLongOrNull()
                        val numericChatId = chatId.substringAfterLast(':').toLongOrNull() ?: 0L
                        val reportSeq = messageSeq ?: 0L
                        val reportMessage: (() -> Unit)? = if (
                            useProvider && !isMyMessage && message.msgDeleteTime == null &&
                            message.content.systemNotice == null && reportSeq > 0L &&
                            numericChatId > 0L
                        ) {
                            {
                                val summary = message.attachmentPreview().replace('\n', ' ').trim()
                                    .let { if (it.length > 80) it.take(80) + "…" else it }
                                context.startReport(
                                    userId, "message", reportSeq, numericChatId,
                                    message.sender.name, summary.ifBlank { "[消息]" }
                                )
                            }
                        } else null
                        val miniAppCard = message.content.miniApp
                        val miniAppStoreId = miniAppCard?.storeId ?: 0L
                        val miniAppTitle = miniAppCard?.displayTitle.orEmpty()
                        val miniAppAppId = miniAppCard?.appId.orEmpty()
                        val reportMiniApp: (() -> Unit)? = if (
                            useProvider && !isMyMessage && message.contentType == 8 &&
                            miniAppStoreId > 0L
                        ) {
                            {
                                context.startReport(
                                    userId, "miniapp", miniAppStoreId, 0L,
                                    miniAppTitle, "包名：$miniAppAppId"
                                )
                            }
                        } else null
                        val itemModifier = Modifier.fillMaxWidth()

                        AnimatedMessageItem(
                            senderOnline = message.sender.chatId in onlineUsers,
                            message = message,
                            isMyMessage = isMyMessage,
                            conversationChatType = chatType,
                            modifier = itemModifier,
                            enableAnimations = enableAnimations &&
                                shouldStickToBottom &&
                                messageItemKeys[index] in insertingMessageKeys,
                            isHighlighted = message.msgId == highlightedMessageId,
                            isMultiSelectMode = multiSelectMode,
                            isSelected = message.msgId in selectedMessageIds,
                            onSelectionToggle = { id ->
                                selectedMessageIds = if (id in selectedMessageIds) selectedMessageIds - id else selectedMessageIds + id
                            },
                            onMultiSelect = {
                                multiSelectMode = true
                                selectedMessageIds = setOf(message.msgId)
                            },
                            onExternalShare = if (useProvider) {
                                { target -> context.startShare(userId, target) }
                            } else null,
                            onReport = reportMessage,
                            onReportMiniApp = reportMiniApp,
                            enableContextMenu = enableChatContextMenu && !multiSelectMode,
                            basicActionsOnly = useProvider,
                            // The reused message UI uses 100 for owners and 2 for admins.
                            memberPermission = if (chatType == 2) when (uiState.groupRoles[message.sender.chatId]) {
                                2 -> 100
                                1 -> 2
                                else -> null
                            } else null,
                            enableSwipeToQuote = enableSwipeToQuote,
                            swipeToQuoteDirection = swipeToQuoteDirection,
                            swipeMessageAction = swipeMessageAction,
                            onImageClick = { imageUrl ->
                                val gallery = if (chatImageGallery.isNotEmpty() && chatImageGallery.contains(imageUrl)) {
                                    chatImageGallery
                                } else {
                                    listOf(imageUrl)
                                }
                                currentImageUrl = imageUrl
                                currentImageGallery = gallery
                                currentImageIndex = gallery.indexOf(imageUrl).takeIf { it >= 0 } ?: 0
                                showImageViewer = true
                            },
                            onAvatarClick = { id, name, kind -> onAvatarClick(id, name, kind, 0) },
                            onAvatarLongClick = mention@ { userId, userName ->
                                if (useProvider && (chatType != 2 || userId == viewModel.providerAccount.value)) return@mention
                                // 长按头像@用户

                                // 添加@用户到映射表
                                mentionedUsers = mentionedUsers + (userId to userName)

                                // 在输入框添加@用户名
                                val mentionText = "@$userName "
                                inputText = if (inputText.isEmpty()) {
                                    mentionText
                                } else {
                                    "$inputText$mentionText"
                                }

                                // 自动聚焦输入框并显示键盘
                                coroutineScope.launch {
                                    shouldShowKeyboard = true
                                    delay(100)
                                    shouldShowKeyboard = false
                                }
                            },
                            onQuote = { msgId, _ ->
                                quotedImageUrl = null
                                quotedImageName = null
                                quotedVideoUrl = null
                                quotedVideoTime = null
                                // 设置引用消息，格式：发送者名称 : 内容
                                val senderName = message.sender.name
                                val content = message.attachmentPreview()
                                val quotedText = "$senderName：$content"
                                quotedMessageId = msgId
                                quotedMessageText = quotedText

                                // 提取引用消息的图片信息（如果有）
                                when (message.contentType) {
                                    2 -> {
                                        // 图片消息
                                        val imageUrl = message.content.imageUrl?.takeIf { it.isNotBlank() }
                                        quotedImageUrl = imageUrl
                                        quotedImageName = imageUrl
                                            ?.substringAfterLast("/")
                                            ?.substringBefore("?")
                                            ?.takeIf { it.isNotBlank() }
                                    }
                                    10 -> {
                                        // 视频消息
                                        quotedVideoUrl = message.content.videoUrl
                                        quotedVideoTime = message.content.audioTime // 视频时长字段
                                    }
                                    else -> {
                                        // 清空媒体引用
                                        quotedImageUrl = null
                                        quotedImageName = null
                                        quotedVideoUrl = null
                                        quotedVideoTime = null
                                    }
                                }

                                // 自动聚焦输入框并显示键盘
                                coroutineScope.launch {
                                    // 触发键盘显示
                                    shouldShowKeyboard = true
                                    // 延迟重置状态，避免重复触发
                                    delay(100)
                                    shouldShowKeyboard = false
                                }
                            },
                            onRecall = { msgId ->
                                // 撤回消息 - 执行撤回，动画自动触发
                                viewModel.recallMessage(msgId, message)
                                // 动画会在消息状态更新时自动触发
                            },
                            onForward = { msg -> if (useProvider) forwardMessage = msg },
                            onPlusOne = { msg ->
                                if (msg.contentType == 1) viewModel.sendMessage(msg.content.text.orEmpty())
                            },
                            onQuoteMessageClick = { quoteMsgId ->
                                val sequence = quoteMsgId.substringAfterLast(':').toLongOrNull()?.takeIf { it > 0 }
                                if (sequence == null) {
                                    Toast.makeText(context, "原消息不可用", Toast.LENGTH_SHORT).show()
                                } else if (quoteClickDirectJump) {
                                    viewModel.loadMessageByIdAndScroll(quoteMsgId, sequence)
                                } else {
                                    context.startActivity(context.destination<com.yhchat.oldchat.QuoteDetailActivity>(userId)
                                        .putExtra("chat", chatId.substringAfterLast(':').toLong()).putExtra("type", chatType)
                                        .putExtra("seq", sequence).putExtra("name", chatName))
                                }
                            },
                            isCollapsed = collapsedMessageIds.contains(message.msgId),
                            onToggleCollapse = { viewModel.toggleMessageCollapse(message.msgId) }
                        )
                    }

                    when (pagingItems.loadState.append) {
                        is LoadState.Loading -> item(
                            key = "chat-paging-append-loading",
                            contentType = "paging-loading"
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(16.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(24.dp))
                            }
                        }
                        is LoadState.Error -> item(
                            key = "chat-paging-append-error",
                            contentType = "paging-error"
                        ) {
                            TextButton(
                                onClick = { pagingItems.retry() },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("加载更早消息失败，点击重试", modifier = Modifier.chatWallpaperLabel(),
                                    color = chatWallpaperTextColor(MaterialTheme.colorScheme.primary))
                            }
                        }
                        else -> Unit
                    }

                    val refreshError = pagingItems.loadState.refresh as? LoadState.Error
                    if (refreshError != null) {
                        item(key = "chat-paging-refresh-error", contentType = "paging-error") {
                            TextButton(
                                onClick = { pagingItems.retry() },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                val refreshErrorMessage = refreshError.error.message ?: "未知错误"
                                Text("消息加载失败，点击重试：$refreshErrorMessage", modifier = Modifier.chatWallpaperLabel(),
                                    color = chatWallpaperTextColor(MaterialTheme.colorScheme.primary))
                            }
                        }
                    }

                    // 空状态仅在首屏加载成功且没有实时消息时显示。
                    if (messages.isEmpty() && pagingItems.loadState.refresh is LoadState.NotLoading) {
                        item(key = "chat-empty-state", contentType = "empty-state") {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(32.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "暂无消息\n开始对话吧",
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = chatWallpaperTextColor(MaterialTheme.colorScheme.onSurfaceVariant),
                                    modifier = Modifier.chatWallpaperLabel(),
                                    textAlign = TextAlign.Center
                                )
                            }
                        }
                    }
                }
            }

            // 消息列表上层、贴右侧的未读和 @ 跳转药丸
            if (showUnreadJump || showMentionJump) {
                Column(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(
                            top = maxOf(topOverlayPadding, statusBarHeight) + 8.dp,
                            end = 8.dp
                        )
                        .zIndex(2f),
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (showUnreadJump) {
                        ChatJumpPill(
                            text = if (unreadJumpBusy) "↑ 定位未读中…" else {
                                "↑ $remainingUnreadCount 条新消息"
                            },
                            onClick = ::jumpToUnread,
                            enabled = !unreadJumpBusy
                        )
                    }
                    if (showMentionJump) {
                        ChatJumpPill(
                            text = if (mentionJumpBusy) "@ 定位中…" else "@ 有人@我",
                            onClick = ::jumpToMention,
                            enabled = !mentionJumpBusy
                        )
                    }
                }
            }

            // "回到最新消息"浮动按钮
            androidx.compose.animation.AnimatedVisibility(
                visible = showScrollToBottomButton,
                enter = slideInVertically { it } + fadeIn(),
                exit = slideOutVertically { it } + fadeOut(),
                modifier = Modifier
                    .fillMaxSize()
                    .wrapContentSize(Alignment.BottomEnd)
                    .padding(
                        start = 16.dp,
                        top = 16.dp,
                        end = 16.dp,
                        bottom = bottomOverlayPadding + 16.dp
                    )
            ) {
                FloatingActionButton(
                    onClick = {
                        coroutineScope.launch {
                            shouldStickToBottom = true
                            pendingAutoScrollToBottom = false
                            // 滚动到最新消息（索引0，因为是 reverseLayout）
                            listState.scrollToItem(0)
                        }
                    },
                    modifier = Modifier.size(48.dp),
                    containerColor = MaterialTheme.colorScheme.primary
                ) {
                    Icon(
                        imageVector = Icons.Default.KeyboardArrowDown,
                        contentDescription = "回到最新消息"
                    )
                }
            }
        }

        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .onSizeChanged { bottomOverlayHeightPx = it.height }
                .background(if (inputSolid) chatBackdropColor else Color.Transparent)
                .clipToBounds()
                .then(
                    if (inputBackdropEnabled) Modifier.hazeEffect(inputBackdropState) {
                        backgroundColor = chatBackdropColor
                        tints = listOf(HazeTint(inputBackdropColor.copy(alpha = 0.28f)))
                        blurRadius = inputBackgroundBlurRadius.coerceIn(1f, 60f).dp
                        progressive = if (chatRegionProgressive(inputBackgroundMode, backgroundBlurType)) {
                            inputMap.value ?: dev.chrisbanes.haze.HazeProgressive.verticalGradient(startIntensity = if (inputBlurReverse) 1f else 0f, endIntensity = if (inputBlurReverse) 0f else 1f)
                        } else null
                        noiseFactor = 0f
                        fallbackTint = HazeTint(inputBackdropColor.copy(alpha = 0.7f))
                    } else Modifier
                )
                .chatInputGradient(!inputSolid && inputGradientEnabled,
                    (if (inputCustomColorEnabled) parseChatGradientColor(inputCustomColor) else null) ?: inputBackdropColor, inputGradientStrength)
        ) {
            // 上传附件时的进度条
            if (uiState.uploadProgress != null) {
                androidx.compose.animation.AnimatedVisibility(
                    visible = true,
                    enter = androidx.compose.animation.expandVertically(),
                    exit = androidx.compose.animation.shrinkVertically()
                ) {
                    androidx.compose.foundation.layout.Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 6.dp)
                    ) {
                        androidx.compose.foundation.layout.Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = androidx.compose.foundation.layout.Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            androidx.compose.foundation.layout.Row(
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                androidx.compose.material3.Text(
                                    text = "正在上传附件...",
                                    style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                                    color = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                androidx.compose.foundation.layout.Spacer(modifier = Modifier.width(8.dp))
                                androidx.compose.material3.Text(
                                    text = "${(uiState.uploadProgress!! * 100).toInt()}%",
                                    style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                                    color = androidx.compose.material3.MaterialTheme.colorScheme.primary
                                )
                            }
                            androidx.compose.material3.IconButton(
                                onClick = { viewModel.cancelUpload() },
                                modifier = Modifier.size(24.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = "取消上传",
                                    modifier = Modifier.size(16.dp),
                                    tint = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        androidx.compose.foundation.layout.Spacer(modifier = Modifier.height(4.dp))
                        androidx.compose.material3.LinearProgressIndicator(
                            progress = { uiState.uploadProgress ?: 0f },
                            modifier = Modifier.fillMaxWidth().height(2.dp),
                            color = androidx.compose.material3.MaterialTheme.colorScheme.primary,
                            trackColor = androidx.compose.material3.MaterialTheme.colorScheme.primaryContainer
                        )
                    }
                }
            }

        // 底部输入栏
            ChatInputBar(
                basicActionsOnly = useProvider,
                expressionAccess = remember(chatId, useProvider) { if (useProvider) viewModel.detailAccess(chatId) else null },
                onStickerSent = { viewModel.refreshLatestMessages() },
                onVoiceAttachment = if (useProvider) ({ uri -> viewModel.sendVoiceAttachment(chatId, uri) }) else null,
                onRedPacketClick = if (useProvider) ({
                    cardSender.launch(context.destination<com.yhchat.oldchat.SendRedPacketActivity>(userId)
                        .putExtra("chat", chatId).putExtra("type", chatType).putExtra("name", chatName))
                }) else null,
                onContactCardClick = if (useProvider) ({
                    cardSender.launch(context.destination<com.yhchat.oldchat.SendContactCardActivity>(userId)
                        .putExtra("chat", chatId).putExtra("type", chatType).putExtra("name", chatName))
                }) else null,
                innerBlurModifier = inputInnerBlurModifier,
                text = inputText,
                onTextChange = { inputText = it; lastLocalEdit = android.os.SystemClock.elapsedRealtime() },
                onInputFocusChanged = { focused ->
                    inputFocused = focused
                    if (focused) lastLocalEdit = android.os.SystemClock.elapsedRealtime()
                },
                onSendMessage = {
                    if (inputText.isNotEmpty() || isSendTextAllowEmptySetting) {
                        val messageText = inputText

                        // 解析@用户，提取用户ID列表
                        val mentionedIdsList = mentionedUsers.filterValues { name ->
                            messageText.contains("@$name ") || messageText.endsWith("@$name")
                        }.keys.toList()
                        val sentQuoteId = quotedMessageId

                        viewModel.sendMessage(
                            text = messageText,
                            quoteMsgId = quotedMessageId,
                            quoteMsgText = quotedMessageText,
                            quoteImageUrl = quotedImageUrl,
                            quoteImageName = quotedImageName,
                            quoteVideoUrl = quotedVideoUrl,
                            quoteVideoTime = quotedVideoTime,
                            mentionedIds = if (mentionedIdsList.isNotEmpty()) mentionedIdsList else null,  // 传递@用户ID列表
                            onSuccess = sent@ {
                                if (inputText != messageText || quotedMessageId != sentQuoteId) return@sent
                                inputText = ""
                                // 清除@用户映射
                                mentionedUsers = emptyMap()
                                // 清除引用状态
                                quotedMessageId = null
                                quotedMessageText = null
                                quotedImageUrl = null
                                quotedImageName = null
                                quotedVideoUrl = null
                                quotedVideoTime = null
                                // 发送消息后自动滚动到最新消息
                                coroutineScope.launch {
                                    shouldStickToBottom = true
                                    pendingAutoScrollToBottom = false
                                    listState.scrollToItem(0)
                                }
                                // 发送成功后清除草稿
                                viewModel.clearDraft()
                            },
                            isSendTextAllowEmptySetting = isSendTextAllowEmptySetting
                        )
                    }
                },
                onImageClick = {
                    // 使用从ChatActivity传递的回调
                    onImagePickerClick()
                },
                onFileClick = {
                    // 使用从ChatActivity传递的回调
                    onFilePickerClick()
                },
                onVideoClick = {
                    // 使用从ChatActivity传递的回调
                    onVideoPickerClick()
                },
                onCameraClick = {
                    // 使用从ChatActivity传递的回调
                    onCameraClick()
                },
                quotedMessageText = quotedMessageText,
                onClearQuote = {
                    quotedMessageId = null
                    quotedMessageText = null
                    quotedImageUrl = null
                    quotedImageName = null
                    quotedVideoUrl = null
                    quotedVideoTime = null
                },
                focusRequester = inputFocusRequester,  // 传递焦点请求器
                shouldShowKeyboard = shouldShowKeyboard,  // 传递键盘显示状态
                showKeyboardOnFocus = autoShowKeyboardOnEnter,
                chatId = chatId,
                chatType = chatType.toLong(),
                modifier = Modifier
                    .navigationBarsPadding()  // 自适应导航栏
                    .padding(
                        start = 0.dp,  // 去掉左右padding让输入框占满宽度
                        end = 0.dp,
                        top = 1.dp,
                        bottom = 0.dp  // 导航栏padding已处理
                    )
            )
        }  // 闭合底部悬浮控件列
        // 输入状态浮在输入栏上方，不参与底部控件高度，也不在消息列表里占空白。
        key(chatId) {
            com.yhchat.canary.ui.components.TypingIndicator(
                typingByChat[chatId].orEmpty(),
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .offset(y = -bottomOverlayPadding),
                onUserClick = { user ->
                    if (user.userId.removePrefix("oldchat:").toLongOrNull()?.let { it > 0 } == true) {
                        onAvatarClick(user.userId, user.name, 1, 0)
                    }
                }
            )
        }
        }  // 闭合消息列表叠层区域
        }  // 闭合Column
        Column(
            modifier = Modifier.align(Alignment.TopCenter).fillMaxWidth()
                .onSizeChanged { topOverlayHeightPx = it.height }
                .zIndex(3f)
        ) {
            if (multiSelectMode) {
                Surface(
                    modifier = Modifier.fillMaxWidth().zIndex(5f),
                    color = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    tonalElevation = 3.dp
                ) {
                    Row(
                        Modifier.statusBarsPadding().fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton({ exitMultiSelect() }) { Icon(Icons.Default.Close, "退出多选") }
                        Text("已选择 ${selectedMessageIds.size} 条", Modifier.weight(1f),
                            style = MaterialTheme.typography.titleMedium)
                        TextButton(onClick = { openReportForSelection() }, enabled = selectedMessageIds.isNotEmpty()) {
                            Text("举报")
                        }
                    }
                }
            } else ChatTopScrim(
                hasWallpaper, wallpaperDarkText,
                modifier = if (topBlurEnabled && !hideTopAppBar) Modifier.hazeEffect(inputBackdropState) {
                    backgroundColor = chatBackdropColor
                    blurRadius = topBlurRadius.coerceIn(1f, 60f).dp
                    progressive = if (chatRegionProgressive(topBackgroundMode, topBlurType)) {
                        topMap.value ?: dev.chrisbanes.haze.HazeProgressive.verticalGradient(
                            startIntensity = if (topBlurReverse) 0f else 1f,
                            endIntensity = if (topBlurReverse) 1f else 0f
                        )
                    } else null
                    tints = emptyList()
                    noiseFactor = 0f
                    fallbackTint = HazeTint((if (hasWallpaper && !wallpaperDarkText) Color.Black else if (hasWallpaper) Color.White else chatBackdropColor).copy(alpha = 0.8f))
                } else Modifier,
                blurred = topBlurEnabled && !hideTopAppBar,
                gradientEnabled = topGradientEnabled,
                gradientStrength = topGradientStrength,
                customGradientColor = if (topCustomColorEnabled) parseChatGradientColor(topCustomColor) else null,
                backgroundMode = effectiveTopMode
            ) {
                CompositionLocalProvider(LocalChatWallpaper provides (hasWallpaper && topGradientEnabled && effectiveTopMode != "solid")) {
                if (!hideTopAppBar) {
                    ChatTopAppBar(
                        chatType = chatType,
                        chatName = chatName,
                        avatarUrl = chatAvatarUrl,
                        groupMemberCount = uiState.groupMemberCount,
                        online = chatType == 1 && (peerId in onlineUsers || messages.any {
                            it.direction != "right" && it.sender.chatId in onlineUsers
                        }),
                        onProviderDetails = {
                            if (chatType == 2) {
                                groupDetails.launch(ChatDetailsActivity.group(context, userId, chatId, chatName))
                            } else resolvingPeer = true
                        },
                        showRefreshButton = showRefreshButton,
                        onSearch = { context.startActivity(context.destination<com.yhchat.oldchat.ChatSearchActivity>(userId)
                            .putExtra("chat", chatId.substringAfterLast(':').toLong()).putExtra("type", chatType).putExtra("name", chatName)) },
                        onBackClick = onBackClick,
                        onRefreshClick = { viewModel.refreshLatestMessages() },
                    )
                } else {
                    Spacer(Modifier.fillMaxWidth().height(statusBarHeight))
                }
                }
            }
            MiniAudioPlayerBar(owner = userId)
        // 错误信息
        uiState.error?.let { error ->
            Card(
                modifier = Modifier
                    .zIndex(2f)
                    .fillMaxWidth()
                    .padding(8.dp),
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer
                )
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = error,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(
                        onClick = { viewModel.clearError() }
                    ) {
                        Text("关闭")
                    }
                }
            }
        }

        } // Top overlay
        } // Full-window content and chrome
        }  // 闭合Surface
    }  // 闭合Box（聊天背景容器）
    } // LocalChatWallpaper

    // 图片预览器
    if (showImageViewer && !currentImageUrl.isNullOrEmpty()) {
        val dismissViewer = {
            showImageViewer = false
            currentImageUrl = null
            currentImageGallery = emptyList()
            currentImageIndex = 0
        }
        com.yhchat.canary.ui.components.ImageViewer(
            currentImageGallery.ifEmpty { listOf(currentImageUrl!!) }, currentImageIndex, dismissViewer
        )
    }
    forwardMessage?.let { message ->
        AlertDialog(
            onDismissRequest = { if (!loadingForwardTargets) forwardMessage = null },
            title = { Text("转发至") },
            text = {
                when {
                    loadingForwardTargets -> CircularProgressIndicator()
                    forwardTargetsError != null -> Text(forwardTargetsError!!)
                    forwardTargets.isEmpty() -> Text("没有可转发的其他会话")
                    else -> LazyColumn(Modifier.heightIn(max = 360.dp)) {
                        items(forwardTargets, key = { it.chatId }) { target ->
                            TextButton(
                                modifier = Modifier.fillMaxWidth(),
                                onClick = {
                                    forwardMessage = null
                                    viewModel.forwardMessage(target.chatId, message) {
                                        Toast.makeText(context, "已转发至 ${target.name}", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            ) {
                                Column(Modifier.fillMaxWidth()) {
                                    Text(target.name, maxLines = 1)
                                    if (target.chatContent.isNotBlank()) {
                                        Text(target.chatContent, maxLines = 1,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { forwardMessage = null }, enabled = !loadingForwardTargets) { Text("取消") }
            }
        )
    }
    pendingSelectionReport?.let { report ->
        AlertDialog(
            onDismissRequest = { pendingSelectionReport = null },
            title = { Text("选择要举报的发言人") },
            text = {
                LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    items(report.speakers, key = { it.userId.toString() + it.name }) { speaker ->
                        TextButton(
                            modifier = Modifier.fillMaxWidth(),
                            onClick = {
                                pendingSelectionReport = null
                                context.startReport(
                                    userId, "message", speaker.seqs.first(), report.chatId,
                                    speaker.name, report.summary, report.seqs, report.previews
                                )
                                exitMultiSelect()
                            }
                        ) {
                            Text("举报 ${speaker.name}", modifier = Modifier.fillMaxWidth())
                        }
                    }
                }
            },
            confirmButton = {
                TextButton({ pendingSelectionReport = null }) { Text("取消") }
            }
        )
    }
    } // LocalChatWallpaperColors
    } // MaterialTheme: includes chat dialogs and sheets
}

private data class ListAnchorSnapshot(
    val messageKey: String,
    val scrollOffset: Int,
    val listIdentity: String
)

private fun buildChatImageGallery(messages: List<ChatMessage>): List<String> {
    return messages.asSequence()
        .mapNotNull { message ->
            when (message.contentType) {
                2 -> message.content.imageUrl?.takeIf { it.isNotBlank() }
                else -> null
            }
        }
        .distinct()
        .toList()
}

private data class ReportSpeaker(val userId: Long, val name: String, val seqs: List<Long>)

private data class SelectionReport(
    val chatId: Long,
    val speakers: List<ReportSpeaker>,
    val seqs: List<Long>,
    val previews: List<String>,
    val summary: String
)

@Composable
private fun ChatJumpPill(text: String, onClick: () -> Unit, enabled: Boolean) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.primary,
        tonalElevation = 3.dp,
        shadowElevation = 4.dp,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Text(
            text = text,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
            style = MaterialTheme.typography.labelLarge,
            maxLines = 1
        )
    }
}
