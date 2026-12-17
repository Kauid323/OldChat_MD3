package com.oldchat.md3

import android.app.Application
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.yhchat.canary.messaging.ChatProvider
import com.yhchat.oldchat.OldChatRoot
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject

@HiltAndroidApp
class OldChatApplication : Application() {
    @Inject lateinit var notificationRuntime: com.yhchat.canary.messaging.notifications.ChatNotificationRuntime

    override fun onCreate() {
        super.onCreate()
        com.yhchat.canary.ui.base.SystemBarUtils.installNavigationBarPolicy(this)
        notificationRuntime.install(this)
    }
}

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    @Inject lateinit var provider: ChatProvider

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            com.yhchat.canary.ui.base.SystemBarUtils.SetSystemNavigationBarColor(this@MainActivity)
            OldChatRoot(provider)
        }
    }
}
