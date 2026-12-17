package com.yhchat.oldchat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.yhchat.canary.ui.components.ImageViewer
import com.yhchat.oldchat.notifications.AddFriendScreen
import com.yhchat.oldchat.notifications.NotificationCenterScreen
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class NotificationsActivity : AccountActivity() {
    @Composable override fun Content(owner: String) {
        NotificationCenterScreen(remember(owner) { provider.access(owner) }, false, { finish() },
            { startActivity(destination<UserDetailActivity>(owner).putExtra("peer", it)) }, {},
            { urls, index, close -> ImageViewer(urls, index, close) })
    }
}

@AndroidEntryPoint
class MomentNotificationsActivity : AccountActivity() {
    @Composable override fun Content(owner: String) {
        NotificationCenterScreen(remember(owner) { provider.access(owner) }, true, { finish() },
            { startActivity(destination<UserDetailActivity>(owner).putExtra("peer", it)) }, { setResult(RESULT_OK) },
            { urls, index, close -> ImageViewer(urls, index, close) })
    }
}

@AndroidEntryPoint
class AddFriendActivity : AccountActivity() {
    @Composable override fun Content(owner: String) {
        AddFriendScreen(remember(owner) { provider.access(owner) }, { finish() }) {
            startActivity(destination<UserDetailActivity>(owner).putExtra("peer", it))
        }
    }
}
