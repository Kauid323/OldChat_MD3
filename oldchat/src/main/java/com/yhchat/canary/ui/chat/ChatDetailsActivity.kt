package com.yhchat.canary.ui.chat

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import com.yhchat.oldchat.AccountActivity
import com.yhchat.oldchat.UserDetailActivity
import com.yhchat.oldchat.destination
import com.yhchat.oldchat.api.OldGroupDetailsScreen
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class ChatDetailsActivity : AccountActivity() {
    @Composable override fun Content(owner: String) {
        val chat = intent.getStringExtra(EXTRA_GROUP_ID)
        val id = chat?.substringAfterLast(':')?.toLongOrNull()
        if (chat == null || id == null || id <= 0 || !chat.startsWith("$owner:")) { LaunchedEffect(Unit) { finish() }; return }
        OldGroupDetailsScreen(remember(owner, chat) { provider.access(chat) }, id,
            intent.getStringExtra("name").orEmpty(), { finish() },
            { startActivity(profile(this, owner, it)) }, owner,
            onLeave = {
                setResult(RESULT_OK, Intent().putExtra(EXTRA_GROUP_ID, chat))
                finish()
            })
    }

    companion object {
        const val EXTRA_GROUP_ID = "groupId"
        fun group(context: Context, owner: String, id: String, name: String) =
            Intent(context, ChatDetailsActivity::class.java).putExtra("owner", owner)
                .putExtra(EXTRA_GROUP_ID, id).putExtra("name", name)

        fun profile(context: Context, owner: String, peer: Long) =
            context.destination<UserDetailActivity>(owner).putExtra("peer", peer)
    }
}
