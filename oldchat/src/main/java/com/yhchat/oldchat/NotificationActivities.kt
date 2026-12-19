package com.yhchat.oldchat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.yhchat.canary.ui.components.ImageViewer
import com.yhchat.oldchat.notifications.AddFriendScreen
import com.yhchat.oldchat.notifications.NotificationCenterScreen
import com.yhchat.oldchat.social.openMomentMiniApp
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class NotificationsActivity : AccountActivity() {
    @Composable override fun Content(owner: String) {
        val context = LocalContext.current
        NotificationCenterScreen(remember(owner) { provider.access(owner) }, false, { finish() },
            { startActivity(destination<UserDetailActivity>(owner).putExtra("peer", it)) }, {},
            { urls, index, close -> ImageViewer(urls, index, close) },
            onMiniApp = { post -> context.openMomentMiniApp(owner, post) })
    }
}

@AndroidEntryPoint
class MomentNotificationsActivity : AccountActivity() {
    @Composable override fun Content(owner: String) {
        val context = LocalContext.current
        NotificationCenterScreen(remember(owner) { provider.access(owner) }, true, { finish() },
            { startActivity(destination<UserDetailActivity>(owner).putExtra("peer", it)) }, { setResult(RESULT_OK) },
            { urls, index, close -> ImageViewer(urls, index, close) },
            onMiniApp = { post -> context.openMomentMiniApp(owner, post) })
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
