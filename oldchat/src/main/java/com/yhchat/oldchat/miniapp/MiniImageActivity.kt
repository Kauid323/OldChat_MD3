package com.yhchat.oldchat.miniapp

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import com.yhchat.canary.ui.components.ImageViewer
import com.yhchat.oldchat.AccountActivity
import dagger.hilt.android.AndroidEntryPoint

/** Receives only URLs already validated by the account-bound platform bridge. */
@AndroidEntryPoint
class MiniImageActivity : AccountActivity() {
    @Composable override fun Content(owner: String) {
        val url = intent.getStringExtra("url")
        if (url.isNullOrBlank()) { LaunchedEffect(Unit) { finish() }; return }
        ImageViewer(listOf(url), 0, { finish() })
    }
}
