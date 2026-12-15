package com.yhchat.canary.ui.chat

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.activity.ComponentActivity
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.yhchat.canary.messaging.ChatProvider
import javax.inject.Inject
import com.yhchat.canary.ui.components.rememberBooleanPreference
import com.yhchat.canary.ui.theme.YhchatCanaryTheme
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class ChatActivity : ComponentActivity() {
    @Inject lateinit var provider: ChatProvider

    // 使用状态管理会话参数，以便在 onNewIntent 中更新
    private var chatId by mutableStateOf("")
    private var chatType by mutableStateOf(1)
    private var chatName by mutableStateOf("")
    private var chatAvatarUrl by mutableStateOf<String?>(null)
    private var currentUserId by mutableStateOf("")

    // 搜索跳转参数
    private var searchTargetMsgId by mutableStateOf<String?>(null)
    private var searchTargetMsgSeq by mutableStateOf<Long?>(null)
    private var launchedFromBubble by mutableStateOf(false)

    private var pendingImageUrisToSend by mutableStateOf<List<android.net.Uri>>(emptyList())

    // 图片选择器 - 系统选择器多选
    private val imagePickerLauncher = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.GetMultipleContents()
    ) { uris ->
        val selected = uris.filterNotNull()
        if (selected.isNotEmpty()) {
            pendingImageUrisToSend = selected
            imageUriToSend = selected.firstOrNull()
        }
    }

    // 文件选择器
    private val filePickerLauncher = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.GetContent()
    ) { uri ->
        uri?.let { selectedUri ->
            fileUriToSend = selectedUri
        }
    }

    // 视频选择器
    private val videoPickerLauncher = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.GetContent()
    ) { uri ->
        uri?.let { selectedUri ->
            videoUriToSend = selectedUri
        }
    }

    // 相机拍照
    private var cameraImageUri by mutableStateOf<android.net.Uri?>(null)
    private val cameraLauncher = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.TakePicture()
    ) { success ->
        if (success) {
            cameraImageUri?.let { uri ->
                imageUriToSend = uri
            }
        }
    }

    private var imageUriToSend by mutableStateOf<android.net.Uri?>(null)
    private var fileUriToSend by mutableStateOf<android.net.Uri?>(null)
    private var videoUriToSend by mutableStateOf<android.net.Uri?>(null)

    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        cameraImageUri = savedInstanceState?.getString("pendingCamera")?.let { android.net.Uri.parse(it) }
        enableEdgeToEdge()

        // 从Intent中读取参数
        updateChatParams(intent)

        setContent {
            val account by provider.account.collectAsStateWithLifecycle()
            var restored by remember { mutableStateOf(provider.account.value != null) }
            LaunchedEffect(Unit) {
                if (!restored) provider.restore()
                restored = true
            }
            if (!restored) return@setContent
            val owner = account
            if (owner == null || !chatId.startsWith("$owner:") ||
                (currentUserId.isNotEmpty() && currentUserId != owner)) {
                LaunchedEffect(Unit) { finish() }
                return@setContent
            }
            YhchatCanaryTheme {
                val enableAnimations by rememberBooleanPreference(
                    preferencesName = "chat_settings",
                    key = "enable_chat_animations",
                    defaultValue = true,
                    mode = Context.MODE_PRIVATE
                )
                val navigationBarColor = android.graphics.Color.TRANSPARENT
                val view = LocalView.current
                val isLightTheme = !androidx.compose.foundation.isSystemInDarkTheme()

                SideEffect {
                    val insetsController = WindowCompat.getInsetsController(window, view)

                    // ChatScreen owns status-bar appearance using the actual wallpaper.

                    // 设置导航栏，让手势线自动适配
                    window.navigationBarColor = navigationBarColor

                    // Android 8.0+ 设置导航栏图标和手势线颜色
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        insetsController.isAppearanceLightNavigationBars = isLightTheme
                    }

                    // Android 10+ 禁用强制对比度
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        window.isNavigationBarContrastEnforced = false
                    }
                }
                Surface(color = MaterialTheme.colorScheme.background) {
                    if (chatId.isBlank()) {
                        Box(
                            modifier = androidx.compose.ui.Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = if (launchedFromBubble) "对话泡未拿到会话参数" else "会话参数为空",
                                color = MaterialTheme.colorScheme.onBackground
                            )
                        }
                    } else key(owner, chatId, chatType) {
                        ChatScreen(
                            chatId = chatId,
                            chatType = chatType,
                            chatName = chatName,
                            chatAvatarUrl = chatAvatarUrl,
                            enableAnimations = enableAnimations,
                            userId = owner,
                            onBackClick = { finish() },
                            onAvatarClick = { sender, _, _, _ ->
                                sender.removePrefix("oldchat:").toLongOrNull()?.let {
                                    startActivity(ChatDetailsActivity.profile(this@ChatActivity, owner, it))
                                }
                            },
                            onImagePickerClick = {
                                imagePickerLauncher.launch("image/*")
                            },
                            onCameraClick = {
                                val directory = java.io.File(cacheDir, "chat-camera").apply { mkdirs() }
                                val photoFile = java.io.File.createTempFile("camera_", ".jpg", directory)
                                cameraImageUri = androidx.core.content.FileProvider.getUriForFile(
                                    this@ChatActivity,
                                    "${packageName}.fileprovider",
                                    photoFile
                                )
                                cameraImageUri?.let { uri ->
                                    cameraLauncher.launch(uri)
                                }
                            },
                            onFilePickerClick = {
                                filePickerLauncher.launch("*/*")
                            },
                            onVideoPickerClick = {
                                videoPickerLauncher.launch("video/*")
                            },
                            imageUriToSend = imageUriToSend,
                            fileUriToSend = fileUriToSend,
                            videoUriToSend = videoUriToSend,
                            onImageSent = {
                                val current = imageUriToSend
                                val remaining = if (current == null) {
                                    pendingImageUrisToSend
                                } else {
                                    pendingImageUrisToSend.drop(1)
                                }
                                pendingImageUrisToSend = remaining
                                imageUriToSend = remaining.firstOrNull()

                                if (imageUriToSend == null) {
                                    cameraImageUri = null
                                }
                            },
                            onFileSent = {
                                fileUriToSend = null
                            },
                            onVideoSent = {
                                videoUriToSend = null
                            },
                            searchTargetMsgId = searchTargetMsgId,
                            searchTargetMsgSeq = searchTargetMsgSeq
                        )
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // 当Activity被复用时，更新参数
        updateChatParams(intent)
        // 更新当前Intent
        setIntent(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("pendingCamera", cameraImageUri?.toString())
        super.onSaveInstanceState(outState)
    }
    private fun updateChatParams(intent: Intent) {
        val newChatId = intent.getStringExtra("chatId") ?: ""
        val newChatType = intent.getIntExtra("chatType", 1)
        val newChatName = intent.getStringExtra("chatName") ?: ""
        val newChatAvatarUrl = intent.getStringExtra("avatarUrl")
        val newUserId = intent.getStringExtra("userId")

        // 读取搜索跳转参数
        val newSearchTargetMsgId = intent.getStringExtra("searchTargetMsgId")
        val newSearchTargetMsgSeq = intent.getLongExtra("searchTargetMsgSeq", -1L).let {
            if (it == -1L) null else it
        }


        chatId = newChatId
        chatType = newChatType
        chatName = newChatName
        chatAvatarUrl = newChatAvatarUrl
        currentUserId = newUserId.orEmpty()
        searchTargetMsgId = newSearchTargetMsgId
        searchTargetMsgSeq = newSearchTargetMsgSeq
        launchedFromBubble = intent.getBooleanExtra("fromBubble", false)
    }

    companion object {
        fun start(context: Context, owner: String, chatId: String, type: Int, name: String, avatar: String?) {
            context.startActivity(Intent(context, ChatActivity::class.java).apply {
                putExtra("userId", owner)
                putExtra("chatId", chatId)
                putExtra("chatType", type)
                putExtra("chatName", name)
                putExtra("avatarUrl", avatar)
            })
        }
        /**
         * 启动ChatActivity并跳转到指定消息
         */
        fun startWithSearchTarget(
            context: android.content.Context,
            chatId: String,
            chatType: Int,
            chatName: String,
            targetMsgId: String,
            targetMsgSeq: Long? = null
        ) {
            val intent = Intent(context, ChatActivity::class.java).apply {
                putExtra("userId", chatId.substringBeforeLast(':'))
                putExtra("chatId", chatId)
                putExtra("chatType", chatType)
                putExtra("chatName", chatName)
                putExtra("searchTargetMsgId", targetMsgId)
                targetMsgSeq?.let { putExtra("searchTargetMsgSeq", it) }
                // 在搜索页面上方新建聊天页，返回时保留搜索条件、结果及滚动位置。
            }
            context.startActivity(intent)
        }
    }
}
