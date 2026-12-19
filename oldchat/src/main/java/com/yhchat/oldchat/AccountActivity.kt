package com.yhchat.oldchat

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.yhchat.canary.messaging.ChatProvider
import com.yhchat.canary.ui.chat.ChatActivity
import com.yhchat.canary.ui.components.ImageViewer
import com.yhchat.canary.ui.theme.YhchatCanaryTheme
import com.yhchat.oldchat.api.*
import com.yhchat.oldchat.social.OldSocialScreen
import com.yhchat.oldchat.social.PublishMomentScreen
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

internal inline fun <reified T : AccountActivity> Context.destination(owner: String) =
    Intent(this, T::class.java).putExtra("owner", owner)

abstract class AccountActivity : ComponentActivity() {
    @Inject lateinit var provider: ChatProvider
    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isStatusBarContrastEnforced = false
            window.isNavigationBarContrastEnforced = false
        }
        val owner = intent.getStringExtra("owner") ?: return finish()
        setContent {
            val current by provider.account.collectAsStateWithLifecycle()
            var restored by remember { mutableStateOf(current != null) }
            LaunchedEffect(Unit) {
                if (!restored) provider.restore()
                restored = true
            }
            if (!restored) return@setContent
            if (owner != current) {
                LaunchedEffect(Unit) { finish() }
                return@setContent
            }
            YhchatCanaryTheme { Surface(Modifier.fillMaxSize()) { Content(owner) } }
        }
    }
    @Composable protected abstract fun Content(owner: String)
}

@AndroidEntryPoint
class UserDetailActivity : AccountActivity() {
    @Composable override fun Content(owner: String) {
        val peer = intent.getLongExtra("peer", 0L)
        if (peer <= 0) { LaunchedEffect(Unit) { finish() }; return }
        OldSocialScreen(owner, peer, { finish() },
            { id, name, avatar -> ChatActivity.start(this, owner, id, 1, name.orEmpty(), avatar) },
            { startActivity(destination<UserDetailActivity>(owner).putExtra("peer", it)) },
            { urls, index, close -> ImageViewer(urls, index, close) })
    }
}

@AndroidEntryPoint
class PublishMomentActivity : AccountActivity() {
    @Composable override fun Content(owner: String) {
        PublishMomentScreen(owner, { finish() }, { setResult(RESULT_OK); finish() })
    }
}

@AndroidEntryPoint
class CourtActivity : AccountActivity() {
    @Composable override fun Content(owner: String) {
        val store = remember(owner) { CourtStore(provider.access(owner)) }
        CourtScreen(
            store = store,
            onBack = { finish() },
            onProfile = { id ->
                if (id > 0L) startActivity(destination<UserDetailActivity>(owner).putExtra("peer", id))
            },
            onOpenCase = { caseId ->
                startActivity(destination<CourtDetailActivity>(owner).putExtra("caseId", caseId))
            },
            onOpenReport = { targetType, targetId, chatId, title, summary, seqs, lines ->
                startReport(owner, targetType, targetId, chatId, title, summary, seqs, lines)
            }
        )
    }
}

@AndroidEntryPoint
class CourtDetailActivity : AccountActivity() {
    @Composable override fun Content(owner: String) {
        val store = remember(owner) { CourtStore(provider.access(owner)) }
        val caseId = intent.getLongExtra("caseId", 0L)
        if (caseId <= 0L) {
            LaunchedEffect(Unit) { finish() }
            return
        }
        CourtDetailScreen(
            store = store,
            id = caseId,
            onBack = { finish() },
            onProfile = { id ->
                if (id > 0L) startActivity(destination<UserDetailActivity>(owner).putExtra("peer", id))
            }
        )
    }
}

@AndroidEntryPoint
class ReportActivity : AccountActivity() {
    @Composable override fun Content(owner: String) {
        val store = remember(owner) { CourtStore(provider.access(owner)) }
        val targetType = intent.getStringExtra("targetType") ?: "user"
        val targetId = intent.getLongExtra("targetId", 0L)
        val chatId = intent.getLongExtra("chatId", 0L)
        val title = intent.getStringExtra("targetTitle").orEmpty()
        val summary = intent.getStringExtra("targetSummary").orEmpty()
        val seqs = intent.getLongArrayExtra("messageSeqs")?.toList().orEmpty()
        val lines = intent.getStringArrayListExtra("previewLines")?.toList().orEmpty()
        ReportScreen(
            store = store,
            targetType = targetType,
            targetId = targetId,
            chatId = chatId,
            targetTitle = title,
            targetSummary = summary,
            messageSeqs = seqs,
            previewLines = lines,
            onBack = { finish() },
            onDone = { finish() }
        )
    }
}

@AndroidEntryPoint
class ShareActivity : AccountActivity() {
    @Composable override fun Content(owner: String) {
        val content = remember {
            ShareContent(
                title = intent.getStringExtra("shareTitle").orEmpty(),
                summary = intent.getStringExtra("shareSummary").orEmpty(),
                caption = intent.getStringExtra("shareCaption").orEmpty(),
                mediaUrl = intent.getStringExtra("shareMediaUrl").orEmpty(),
                mediaKind = intent.getStringExtra("shareMediaKind").orEmpty(),
                fileName = intent.getStringExtra("shareFileName").orEmpty(),
                fileSize = intent.getLongExtra("shareFileSize", 0L),
                previewUrl = intent.getStringExtra("sharePreviewUrl").orEmpty()
            )
        }
        ShareScreen(provider, owner, content) { finish() }
    }
}

internal fun Context.startReport(
    owner: String,
    targetType: String,
    targetId: Long,
    chatId: Long = 0L,
    targetTitle: String = "",
    targetSummary: String = "",
    messageSeqs: List<Long> = emptyList(),
    previewLines: List<String> = emptyList()
) {
    startActivity(Intent(this, ReportActivity::class.java).apply {
        putExtra("owner", owner)
        putExtra("targetType", targetType)
        putExtra("targetId", targetId)
        putExtra("chatId", chatId)
        putExtra("targetTitle", targetTitle)
        putExtra("targetSummary", targetSummary)
        if (messageSeqs.isNotEmpty()) putExtra("messageSeqs", messageSeqs.toLongArray())
        if (previewLines.isNotEmpty()) putStringArrayListExtra("previewLines", ArrayList(previewLines))
    })
}

@AndroidEntryPoint
class RecommendFriendActivity : AccountActivity() {
    @Composable override fun Content(owner: String) {
        val id = intent.getLongExtra("peer", 0L)
        if (id <= 0) { LaunchedEffect(Unit) { finish() }; return }
        RecommendFriendScreen(remember(owner) { provider.access(owner) }, id,
            intent.getStringExtra("name").orEmpty(), intent.getStringExtra("code").orEmpty()) { finish() }
    }
}
