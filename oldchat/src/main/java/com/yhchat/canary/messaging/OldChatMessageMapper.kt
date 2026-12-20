package com.yhchat.canary.messaging

import com.yhchat.canary.data.model.ChatMessage
import com.yhchat.canary.data.model.MessageContent
import com.yhchat.canary.data.model.MessageSender
import com.yhchat.oldchat.api.Message
import com.yhchat.oldchat.api.redPacketCard
import com.yhchat.oldchat.api.miniAppCard
import com.yhchat.oldchat.api.contactCard
import com.yhchat.oldchat.api.systemNotice

internal fun Message.toChatMessage(chat: String, chatType: Int, self: Long, avatarUrl: String = avatar): ChatMessage {
    val preview = quote?.let { if (it.name.isBlank()) it.text else "${it.name}：${it.text}" }
    val attachment = media
    val url = attachment?.url
    val packet = redPacketCard()
    val app = miniAppCard()
    val card = contactCard()?.let { it.copy(avatar = contactAvatarUrl.ifBlank { it.avatar }) }
    val notice = systemNotice()
    val content = when {
        notice != null -> MessageContent(text = notice.text, systemNotice = notice)
        type == 5 || type == 7 || type == 8 -> MessageContent(text = body.ifBlank { displayText }, redPacket = packet, miniApp = app, contactCard = card)
        attachment == null || url == null -> MessageContent(text = displayText, quoteMsgText = preview)
        type == 2 -> MessageContent(imageUrl = url, width = attachment.width.toLong(), height = attachment.height.toLong())
        type == 3 -> MessageContent(audioUrl = url, audioTime = (attachment.durationMs + 999L) / 1000L)
        type == 4 -> MessageContent(fileUrl = url, fileName = attachment.fileName, fileSize = attachment.size)
        type == 9 -> MessageContent(videoUrl = url, audioTime = attachment.durationMs, videoThumb = attachment.thumbUrl,
            width = attachment.width.toLong(), height = attachment.height.toLong(), fileName = attachment.fileName)
        else -> MessageContent(text = displayText)
    }
    val displayType = when {
        type == 6 -> 9
        type == 1 || type == 5 || type == 7 || type == 8 -> type
        url == null -> 0
        type == 3 -> 11
        type == 9 -> 10
        else -> type
    }
    return ChatMessage(msgId = "$chat:$seq", chatId = chat, chatType = chatType, msgSeq = seq,
        sender = MessageSender("oldchat:$senderId", 1, name, avatarUrl,
            tag = title.takeIf { it.isNotBlank() }?.let {
                listOf(com.yhchat.canary.data.model.MessageTag(senderId, it, titleColor.ifBlank { "#526CAB" }))
            }),
        direction = if (senderId == self) "right" else "left", sendTime = createdMs,
        msgDeleteTime = if (deleted) 0L else null, quoteMsgId = quote?.seq?.let { "$chat:$it" },
        contentType = displayType, content = content.copy(quoteMsgText = preview, forward = forward),
        mentionsMe = mentionsMe)
}
