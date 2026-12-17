package com.yhchat.canary.messaging

/** Account-qualified user identity; avatar URLs are resolved through the owning session. */
data class TypingParticipant(val userId: String, val name: String, val avatarUrl: String)
