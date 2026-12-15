package com.yhchat.oldchat

import android.content.Context
import android.content.Intent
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
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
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
        Box(Modifier.safeDrawingPadding()) { CourtScreen(store) { finish() } }
    }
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
