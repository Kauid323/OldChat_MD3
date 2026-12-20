@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.yhchat.canary.ui.components

import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import android.Manifest
import android.content.pm.PackageManager
import android.util.Log
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.EmojiEmotions
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import com.yhchat.canary.ui.chat.chatEffectFraction
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import kotlinx.coroutines.launch

/**
 * 聊天输入栏组件
 */
@Composable
fun ChatInputBar(
    text: String,
    onTextChange: (String) -> Unit,
    onSendMessage: () -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "输入消息...",
    onImageClick: (() -> Unit)? = null,
    expressionAccess: com.yhchat.oldchat.api.OldAccess? = null,
    onStickerSent: () -> Unit = {},
    onFileClick: (() -> Unit)? = null,
    onCameraClick: (() -> Unit)? = null,
    onVideoClick: (() -> Unit)? = null,
    onDraftChange: ((String) -> Unit)? = null,
    quotedMessageText: String? = null, // 引用的消息文本
    onClearQuote: (() -> Unit)? = null, // 清除引用
    focusRequester: FocusRequester? = null, // 焦点请求器
    shouldShowKeyboard: Boolean = false, // 是否应该显示键盘
    showKeyboardOnFocus: Boolean = true, // 输入框获得焦点时是否自动显示键盘
    chatId: String? = null, // 聊天ID
    chatType: Long = 1L, // 聊天类型：1-用户，2-群聊，3-机器人
    innerBlurModifier: Modifier = Modifier,
    basicActionsOnly: Boolean = false,
    onVoiceAttachment: ((android.net.Uri) -> Unit)? = null,
    onRedPacketClick: (() -> Unit)? = null,
    onContactCardClick: (() -> Unit)? = null,
    onInputFocusChanged: (Boolean) -> Unit = {}
) {
    val ctx = LocalContext.current
    val keyboardController = LocalSoftwareKeyboardController.current

    // 读取布局设置
    val showAddButton by rememberBooleanPreference("layout_settings", "input_show_add_button", true)
    val showMicButton by rememberBooleanPreference("layout_settings", "input_show_mic_button", true)

    val showExpressionButton by rememberBooleanPreference("layout_settings", "input_show_expression_button", true)
    var showExpressionPicker by remember(chatId) { mutableStateOf(false) }
    androidx.activity.compose.BackHandler(showExpressionPicker) { showExpressionPicker = false }
    var showAttachMenu by remember { mutableStateOf(false) }

    var inputLineCount by remember { mutableStateOf(1) }
    var showExpandedEditor by remember { mutableStateOf(false) }
    var expandedEditorText by remember { mutableStateOf(text) }

    // 读取内容设置：是否允许发送空文本消息设置
    val isSendTextAllowEmptySetting by rememberBooleanPreference("send_text_settings", "send_text_allow_empty", false)

    var isVoiceMode by remember { mutableStateOf(false) }

    // Track both the composer and the expanded editor so typing pulses are sent
    // while either input owns focus, and stop them when the text field disappears.
    var mainInputFocused by remember(chatId) { mutableStateOf(false) }
    var sheetInputFocused by remember(chatId) { mutableStateOf(false) }
    val inputFocused = (mainInputFocused || (showExpandedEditor && sheetInputFocused)) && !isVoiceMode
    val latestInputFocusCallback by rememberUpdatedState(onInputFocusChanged)
    LaunchedEffect(inputFocused) { latestInputFocusCallback(inputFocused) }
    LaunchedEffect(showExpandedEditor) { if (!showExpandedEditor) sheetInputFocused = false }
    LaunchedEffect(isVoiceMode) { if (isVoiceMode) mainInputFocused = false }

    // 引用或 @ 时先退出语音模式，等 BasicTextField 挂载后再请求焦点。
    LaunchedEffect(shouldShowKeyboard, isVoiceMode) {
        if (shouldShowKeyboard) {
            showExpressionPicker = false
            if (isVoiceMode) isVoiceMode = false
            else {
                focusRequester?.requestFocus()
                keyboardController?.show()
            }
        }
    }

    val voiceViewModel = remember(chatId) { VoiceMessageViewModel() }
    val voiceState by voiceViewModel.voiceState.collectAsState()
    val isRecording = voiceState.isRecording
    val isUploading = false
    val isProcessing = voiceState.isProcessing
    // 语音转文字对话框状态
    var showVoiceToTextDialog by remember(chatId) { mutableStateOf(false) }
    var pendingVoiceFile by remember(chatId) { mutableStateOf<java.io.File?>(null) }
    DisposableEffect(voiceViewModel) {
        onDispose {
            voiceViewModel.cancelRecording()
            pendingVoiceFile?.delete()
        }
    }
    LaunchedEffect(text) {
        if (!showExpandedEditor) {
            expandedEditorText = text
        }
    }

    // 文件选择器 - 使用OpenDocument以获取完整权限
    val audioPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        uri?.let {
            if (onVoiceAttachment != null) {
                onVoiceAttachment(uri)
                isVoiceMode = false
            }
        }
    }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        Toast.makeText(ctx, if (granted) "请再次长按说话" else "未授予麦克风权限", Toast.LENGTH_SHORT).show()
    }
    val currentText by rememberUpdatedState(text)
    val currentOnSendMessage by rememberUpdatedState(onSendMessage)
    Column {
        AnimatedVisibility(showExpressionPicker, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
            if (expressionAccess != null && chatId != null) ExpressionPicker(expressionAccess, chatId, onStickerSent, { emoji ->
                val updated = text + emoji
                onTextChange(updated)
                onDraftChange?.invoke(updated)
            }, { showExpressionPicker = false })
        }
        // 主输入栏容器
        Column(
            modifier = modifier.fillMaxWidth()
        ) {
            AnimatedVisibility(
                visible = quotedMessageText != null,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut()
            ) {
                QuotedMessageBar(
                    quotedText = quotedMessageText.orEmpty(),
                    onClearQuote = { onClearQuote?.invoke() }
                )
            }

            val defaultOpacity = 0.8f
            val savedOpacity by rememberFloatPreference("layout_settings", "input_pill_opacity", defaultOpacity)
            val pillMode by com.yhchat.canary.ui.components.rememberStringPreference("layout_settings", "input_pill_background_mode", "legacy")
            val pillSolid = pillMode == "solid" || (pillMode == "blur" && innerBlurModifier == Modifier)
            val pillOpacity = if (pillSolid) 1f else if (pillMode == "transparent") 0f else savedOpacity.chatEffectFraction(defaultOpacity)
            Box(
                modifier = Modifier.fillMaxWidth().padding(8.dp).clip(RoundedCornerShape(24.dp))
            ) {
                // Composite the two background layers together before drawing the controls.
                Box(Modifier.matchParentSize().graphicsLayer { alpha = pillOpacity }
                    .background(if (pillSolid) MaterialTheme.colorScheme.background else MaterialTheme.colorScheme.surfaceVariant)) {
                    if (!pillSolid && pillMode != "transparent" && innerBlurModifier != Modifier) {
                        Spacer(Modifier.matchParentSize().graphicsLayer { alpha = 0.72f }.then(innerBlurModifier))
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    // 加号按钮
                    if (showAddButton) {
                        IconButton(
                            onClick = {
                                showExpressionPicker = false
                                showAttachMenu = !showAttachMenu
                                isVoiceMode = false
                                if (showAttachMenu) {
                                    keyboardController?.hide()
                                }
                            },
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Add,
                                contentDescription = "附件",
                                tint = if (showAttachMenu)
                                    MaterialTheme.colorScheme.primary
                                else
                                    MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }

                    // 麦克风按钮
                    if ((!basicActionsOnly || onVoiceAttachment != null) && showMicButton) {
                        IconButton(
                            onClick = {
                                showExpressionPicker = false
                                isVoiceMode = !isVoiceMode
                                showAttachMenu = false
                                if (isVoiceMode) {
                                    keyboardController?.hide()
                                }
                            },
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(
                                imageVector = if (isVoiceMode) Icons.Default.MicOff else Icons.Default.Mic,
                                contentDescription = if (isVoiceMode) "关闭语音" else "语音",
                                tint = if (isVoiceMode)
                                    MaterialTheme.colorScheme.primary
                                else
                                    MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }

                    // 输入框或语音按钮区域
                    if (isVoiceMode) {
                        // 语音模式：显示"长按说话"和"从存储选取"按钮
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .padding(horizontal = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            // 长按说话按钮
                            Surface(
                                modifier = Modifier
                                .weight(1f)
                                .height(36.dp)
                                .border(
                                    1.dp,
                                    if (isRecording) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.outline,
                                    RoundedCornerShape(18.dp)
                                )
                                .pointerInput(voiceViewModel, chatId, chatType, isProcessing, isUploading) {
                                    detectTapGestures(
                                        onPress = {

                                            if (isProcessing || isUploading) {
                                                return@detectTapGestures
                                            }

                                            val hasPermission = ContextCompat.checkSelfPermission(
                                                ctx,
                                                Manifest.permission.RECORD_AUDIO
                                            ) == PackageManager.PERMISSION_GRANTED

                                            if (!hasPermission) {
                                                Toast.makeText(ctx, "请授予麦克风权限", Toast.LENGTH_SHORT).show()
                                                permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                                return@detectTapGestures
                                            }

                                            if (!voiceViewModel.startRecording(ctx)) {
                                                Toast.makeText(ctx, "录音失败，请检查麦克风权限", Toast.LENGTH_SHORT).show()
                                                return@detectTapGestures
                                            }
                                            val released = try { tryAwaitRelease() } catch (e: kotlinx.coroutines.CancellationException) {
                                                voiceViewModel.cancelRecording()
                                                throw e
                                            }
                                            if (released) {
                                                // 停止录音但不上传，等待用户选择
                                                voiceViewModel.stopRecordingOnly(ctx) { file ->
                                                    if (file != null) {
                                                        pendingVoiceFile = file
                                                        showVoiceToTextDialog = true
                                                    } else {
                                                        Toast.makeText(ctx, "录音失败", Toast.LENGTH_SHORT).show()
                                                    }
                                                }
                                            } else {
                                                voiceViewModel.cancelRecording()
                                            }
                                        }
                                    )
                                },
                                color = Color.Transparent,
                                shape = RoundedCornerShape(18.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxSize(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.Center
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Icon(
                                            imageVector = if (isRecording) Icons.Default.Stop else Icons.Default.Mic,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp),
                                            tint = if (isRecording) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        Text(
                                            text = when {
                                                isRecording -> "正在录制..."
                                                isUploading -> "上传中..."
                                                isProcessing -> "处理中..."
                                                else -> "长按说话"
                                            },
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = when {
                                                isRecording -> MaterialTheme.colorScheme.error
                                                isUploading || isProcessing -> MaterialTheme.colorScheme.primary
                                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                                            }
                                        )
                                    }
                                }
                            }

                            // 从存储选取按钮
                            OutlinedButton(
                                onClick = {
                                    audioPickerLauncher.launch(arrayOf("audio/*"))
                                },
                                enabled = !isProcessing && !isUploading && !isRecording,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(36.dp),
                                shape = RoundedCornerShape(18.dp),
                                colors = ButtonDefaults.outlinedButtonColors(
                                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Folder,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Text(
                                        text = if (isProcessing || isUploading) "处理中..." else "从存储选取",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = if (isProcessing || isUploading) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }

                    } else {
                        // 文本模式：显示输入框
                        BasicTextField(
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.onSurface),
                            value = text,
                            keyboardOptions = KeyboardOptions(showKeyboardOnFocus = showKeyboardOnFocus),
                            onValueChange = { newText: String ->
                                onTextChange(newText)
                                onDraftChange?.invoke(newText)
                            },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 36.dp, max = 90.dp)
                                .padding(horizontal = 8.dp, vertical = 8.dp)
                                .pointerInput(Unit) {
                                    detectTapGestures {
                                        showExpressionPicker = false
                                        focusRequester?.requestFocus()
                                        keyboardController?.show()
                                    }
                                }
                                .let { modifier ->
                                    if (focusRequester != null) {
                                        modifier.focusRequester(focusRequester)
                                    } else {
                                        modifier
                                    }
                                }
                                .onFocusChanged { mainInputFocused = it.isFocused },
                            textStyle = MaterialTheme.typography.bodyLarge.copy(
                                color = MaterialTheme.colorScheme.onSurface
                            ),
                            maxLines = 3,
                            onTextLayout = { result ->
                                inputLineCount = result.lineCount
                            },
                            decorationBox = { innerTextField ->
                                Box(
                                    modifier = Modifier.fillMaxWidth(),
                                    contentAlignment = Alignment.CenterStart
                                ) {
                                    if (text.isEmpty()) {
                                        val effectivePlaceholder = placeholder
                                        Text(
                                            text = effectivePlaceholder,
                                            style = MaterialTheme.typography.bodyLarge,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                                        )
                                    }
                                    innerTextField()
                                }
                            }
                        )

                        // 当输入内容过多（超过2行或含换行或字数多）时，显示展开按钮
                        if (inputLineCount >= 2 || text.contains("\n") || text.length > 50) {
                            IconButton(
                                onClick = {
                                    expandedEditorText = text
                                    showExpressionPicker = false
                                    showExpandedEditor = true
                                    showAttachMenu = false
                                    isVoiceMode = false
                                    keyboardController?.hide()
                                },
                                modifier = Modifier.size(32.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.ArrowUpward,
                                    contentDescription = "展开输入框",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }

                    // 表情按钮
                    if (showExpressionButton && expressionAccess != null) {
                        IconButton(
                            onClick = {
                                showExpressionPicker = !showExpressionPicker
                                showAttachMenu = false
                                isVoiceMode = false
                                if (showExpressionPicker) {
                                    keyboardController?.hide()
                                }
                            },
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.EmojiEmotions,
                                contentDescription = "表情",
                                tint = if (showExpressionPicker)
                                    MaterialTheme.colorScheme.primary
                                else
                                    MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                    // 发送按钮 - 圆形背景
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .background(
                                if (text.isNotEmpty())
                                    MaterialTheme.colorScheme.primary
                                else
                                    MaterialTheme.colorScheme.surfaceVariant,
                                CircleShape
                            )
                            .clip(CircleShape)
                            .pointerInput(Unit) {
                                detectTapGestures(
                                    onTap = { if (currentText.isNotEmpty() || isSendTextAllowEmptySetting) currentOnSendMessage() },
                                    onLongPress = { if (currentText.isNotEmpty() || isSendTextAllowEmptySetting) currentOnSendMessage() }
                                )
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.Send,
                            contentDescription = "发送",
                            tint = if (text.isNotEmpty())
                                MaterialTheme.colorScheme.onPrimary
                            else
                                MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }

            // 附件菜单 DropdownMenu
            AttachmentMenu(
                expanded = showAttachMenu,
                onDismissRequest = { showAttachMenu = false },
                onImageClick = {
                    onImageClick?.invoke()
                    showAttachMenu = false
                },
                onFileClick = {
                    onFileClick?.invoke()
                    showAttachMenu = false
                },
                onCameraClick = {
                    onCameraClick?.invoke()
                    showAttachMenu = false
                },
                onVideoClick = {
                    onVideoClick?.invoke()
                    showAttachMenu = false
                },
                onRedPacketClick = onRedPacketClick?.let { action -> { showAttachMenu = false; action() } },
                onContactCardClick = onContactCardClick?.let { action -> { showAttachMenu = false; action() } },
            )

            if (showExpandedEditor) {
                ExpandedInputEditorSheet(
                    text = expandedEditorText,
                    placeholder = placeholder,
                    onTextChange = {
                        expandedEditorText = it
                        onTextChange(it)
                        onDraftChange?.invoke(it)
                    },
                    onDismiss = { showExpandedEditor = false },
                    onFocusChanged = { sheetInputFocused = it }
                )
            }
        }  // 关闭主输入栏容器Column

        // 语音转文字选择对话框
        if (showVoiceToTextDialog && pendingVoiceFile != null) {
            VoiceToTextChoiceDialog(
                isConverting = false,
                progress = "",
                onDirectSend = {
                    // 直接发送语音
                    showVoiceToTextDialog = false
                    val file = pendingVoiceFile
                    pendingVoiceFile = null
                    if (file != null && onVoiceAttachment != null) {
                        onVoiceAttachment(android.net.Uri.fromFile(file))
                        isVoiceMode = false
                    }
                },
                onConvertToText = null,
                onCancel = {
                    showVoiceToTextDialog = false
                    pendingVoiceFile?.delete()
                    pendingVoiceFile = null
                }
            )
        }
    }
}

/**
 * 语音转文字选择对话框
 */
@Composable
private fun VoiceToTextChoiceDialog(
    isConverting: Boolean,
    progress: String,
    onDirectSend: () -> Unit,
    onConvertToText: (() -> Unit)?,
    onCancel: () -> Unit
) {
    AlertDialog(
        onDismissRequest = { if (!isConverting) onCancel() },
        title = {
            Text(
                text = if (onConvertToText == null) "发送语音？" else if (isConverting) "语音转文字" else "是否转文字？",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            if (isConverting) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    CircularProgressIndicator()
                    Text(
                        text = progress,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                Text(
                    text = if (onConvertToText == null) "录音完成，确认发送到当前会话？" else "录音完成，请选择发送方式",
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        },
        confirmButton = {
            if (!isConverting) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = onDirectSend) {
                        Text("直接发送")
                    }
                    if (onConvertToText != null) Button(onClick = onConvertToText) {
                        Text("转文字")
                    }
                }
            }
        },
        dismissButton = {
            if (!isConverting) {
                TextButton(onClick = onCancel) {
                    Text("取消")
                }
            }
        }
    )
}

@Composable
private fun ExpandedInputEditorSheet(
    text: String,
    placeholder: String,
    onTextChange: (String) -> Unit,
    onDismiss: () -> Unit,
    onFocusChanged: (Boolean) -> Unit = {}
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberBottomSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded)
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxHeight()
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .padding(horizontal = 16.dp, vertical = 12.dp)
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(top = 12.dp),
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(16.dp)
                ) {
                    BasicTextField(
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.onSurface),
                        value = text,
                        onValueChange = onTextChange,
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .padding(top = 12.dp)
                            .onFocusChanged { onFocusChanged(it.isFocused) },
                        textStyle = MaterialTheme.typography.bodyLarge.copy(
                            color = MaterialTheme.colorScheme.onSurface
                        ),
                        decorationBox = { innerTextField ->
                            Box(modifier = Modifier.fillMaxSize()) {
                                if (text.isEmpty()) {
                                    Text(
                                        text = placeholder,
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                                    )
                                }
                                innerTextField()
                            }
                        }
                    )
                }
            }
        }
    }
}
