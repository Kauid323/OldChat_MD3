package com.yhchat.canary.data.repository

import com.yhchat.canary.data.model.ChatMessage

data class ChatMessagePageKey(
    val beforeMsgId: String,
    val includeMessage: ChatMessage? = null
)
