package com.yhchat.oldchat.miniapp

import androidx.compose.runtime.Composable
import com.yhchat.canary.ui.chat.ChatDetailsActivity
import com.yhchat.canary.ui.components.ImageViewer
import com.yhchat.oldchat.AccountActivity
import com.yhchat.oldchat.social.OldSocialScreen
import dagger.hilt.android.AndroidEntryPoint

/** Dedicated native feed destination; register as a non-exported activity in the host manifest. */
@AndroidEntryPoint
class MiniMomentsActivity : AccountActivity() {
    @Composable override fun Content(owner: String) {
        OldSocialScreen(owner, intent.getLongExtra("peer", 0L).takeIf { it > 0 }, { finish() },
            { id, name, avatar -> com.yhchat.canary.ui.chat.ChatActivity.start(this, owner, id, 1, name.orEmpty(), avatar) },
            { startActivity(ChatDetailsActivity.profile(this, owner, it)) },
            { urls, index, close -> ImageViewer(urls, index, close) })
    }
}
