package com.yhchat.canary.ui.chat

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.yhchat.canary.messaging.ChatProvider
import com.yhchat.canary.ui.theme.YhchatCanaryTheme
import com.yhchat.oldchat.OldImageViewer
import com.yhchat.oldchat.api.OldGroupDetailsScreen
import com.yhchat.oldchat.social.OldSocialScreen
import com.yhchat.oldchat.social.PublishMomentScreen
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/** Keep the chat Activity and its paging window intact while viewing a profile or group. */
@AndroidEntryPoint
class ChatDetailsActivity : ComponentActivity() {
    @Inject lateinit var provider: ChatProvider

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val owner = intent.getStringExtra("owner") ?: return finish()
        val chat = intent.getStringExtra(EXTRA_GROUP_ID)
        val peer = intent.getLongExtra("peer", 0L)
        setContent {
            val current by provider.account.collectAsStateWithLifecycle()
            var restored by remember { mutableStateOf(provider.account.value != null) }
            LaunchedEffect(Unit) {
                if (!restored) provider.restore()
                restored = true
            }
            if (!restored) return@setContent
            if (owner != current) {
                LaunchedEffect(Unit) { finish() }
                return@setContent
            }
            val openUser: (Long) -> Unit = { startActivity(profile(this, owner, it)) }
            var publishing by rememberSaveable { mutableStateOf(false) }
            YhchatCanaryTheme {
                Box(Modifier.safeDrawingPadding()) {
                    when {
                        publishing -> PublishMomentScreen(owner) { publishing = false }
                        chat != null -> OldGroupDetailsScreen(
                            remember(chat) { provider.access(chat) }, chat.substringAfterLast(':').toLong(),
                            intent.getStringExtra("name").orEmpty(), { finish() }, openUser,
                            onLeave = {
                                setResult(RESULT_OK, Intent().putExtra(EXTRA_GROUP_ID, chat))
                                finish()
                            }
                        )
                        else -> OldSocialScreen(owner, peer, { finish() },
                            { id, name, avatar -> ChatActivity.start(this@ChatDetailsActivity, owner, id, 1, name.orEmpty(), avatar) },
                            openUser, { urls, index, close -> OldImageViewer(urls, index, close) }, { publishing = true })
                    }
                }
            }
        }
    }

    companion object {
        const val EXTRA_GROUP_ID = "groupId"
        fun group(context: Context, owner: String, id: String, name: String) =
            Intent(context, ChatDetailsActivity::class.java).putExtra("owner", owner)
                .putExtra(EXTRA_GROUP_ID, id).putExtra("name", name)

        fun profile(context: Context, owner: String, peer: Long) =
            Intent(context, ChatDetailsActivity::class.java).putExtra("owner", owner).putExtra("peer", peer)
    }
}
