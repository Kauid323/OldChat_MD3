package com.yhchat.canary.ui.chat

import com.yhchat.canary.data.model.ChatMessage
internal data class RenderedChatMessage(
    val message: ChatMessage,
    val pagingIndex: Int?
)

internal fun mergePagedAndLiveMessages(
    pagedMessages: List<ChatMessage>,
    liveMessages: List<ChatMessage>,
    deletedMessageIds: Set<String>
): List<RenderedChatMessage> {
    val byIdentity = linkedMapOf<String, RenderedChatMessage>()
    pagedMessages.forEachIndexed { index, message ->
        if (message.msgId !in deletedMessageIds) {
            byIdentity.putIfAbsent(
                buildStableMessageIdentity(message),
                RenderedChatMessage(message, pagingIndex = index)
            )
        }
    }
    liveMessages.forEach { message ->
        if (message.msgId !in deletedMessageIds) {
            val identity = buildStableMessageIdentity(message)
            val existing = byIdentity[identity]
            byIdentity[identity] = RenderedChatMessage(
                message = message,
                pagingIndex = existing?.pagingIndex
            )
        }
    }
    return byIdentity.values.sortedWith(
        compareByDescending<RenderedChatMessage> { it.message.sendTime }
            .thenByDescending { buildStableMessageIdentity(it.message) }
    )
}

internal fun buildMessageItemKeys(messages: List<ChatMessage>): List<String> {
    val keyUsageCount = mutableMapOf<String, Int>()
    return messages.map { message ->
        val baseKey = buildStableMessageIdentity(message)
        val usedCount = keyUsageCount.getOrDefault(baseKey, 0)
        keyUsageCount[baseKey] = usedCount + 1
        if (usedCount == 0) baseKey else "$baseKey#dup$usedCount"
    }
}

internal fun buildMessageListIdentity(keys: List<String>): String {
    return keys.joinToString(separator = "\u001F")
}

internal fun buildStableMessageIdentity(message: ChatMessage): String {
    if (message.msgId.isNotBlank()) {
        return "msg:${message.msgId}"
    }

    val msgSeq = message.msgSeq
    if (msgSeq != null && msgSeq > 0L) {
        return "seq:${message.chatId.orEmpty()}:${message.chatType ?: -1}:$msgSeq"
    }

    return buildString {
        append("fallback:")
        append(message.sender.chatId)
        append('|')
        append(message.sender.chatType)
        append('|')
        append(message.chatId.orEmpty())
        append('|')
        append(message.chatType ?: -1)
        append('|')
        append(message.recvId.orEmpty())
        append('|')
        append(message.direction)
        append('|')
        append(message.contentType)
        append('|')
        append(message.sendTime)
    }
}
