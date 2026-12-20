package com.yhchat.canary.data.model

data class Contact(
    val chatId: String,
    val name: String,
    val avatarUrl: String,
    val permissionLevel: Int = 0,
    val noDisturb: Boolean = false,
    val chatType: Int = 1,
    val providerPeer: Long? = null
)

data class Conversation(
    val chatId: String,
    val chatType: Int, // 1-用户，2-群聊，3-机器人
    val name: String,
    val chatContent: String,
    val timestampMs: Long, // 毫秒时间戳
    val unreadMessage: Int, // 1表示有未读消息
    val at: Int, // 是否被@，1表示被@
    val avatarId: Long? = null,
    val avatarUrl: String? = null,
    val doNotDisturb: Int? = null, // 免打扰，1表示开启
    val timestamp: Long, // 秒级时间戳
    val certificationLevel: Int? = null, // 认证，1是官方，2是地区
    @Transient val displayTag: MessageTag? = null,
    /** Account-qualified direct peer ID; groups do not have a single presence owner. */
    val peerId: String? = null
)

data class ChatMessage(
    val msgId: String,
    val sender: MessageSender,
    val direction: String, // left/right
    val contentType: Int,
    val content: MessageContent,
    val sendTime: Long, // 毫秒时间戳
    val cmd: MessageCmd? = null,
    val msgDeleteTime: Long? = null,
    val quoteMsgId: String? = null,
    val msgSeq: Long? = null,
    val editTime: Long? = null,
    // 添加会话信息字段，用于确定消息属于哪个会话
    val chatId: String? = null,
    val chatType: Int? = null,
    val recvId: String? = null,
    /** True when this incoming message mentions the signed-in account. */
    val mentionsMe: Boolean = false
)
/**
 * 消息发送者
 */
data class MessageSender(
    val chatId: String,
    val chatType: Int,
    val name: String,
    val avatarUrl: String,
    val tagOld: List<String>? = null,
    val tag: List<MessageTag>? = null
)
/**
 * 消息标签
 */
data class MessageTag(
    val id: Long,
    val text: String,
    val color: String
)
/**
 * 消息内容
 */
data class MessageContent(
    val text: String? = null,
    val buttons: String? = null,
    val imageUrl: String? = null,
    val fileName: String? = null,
    val fileUrl: String? = null,
    val form: String? = null,
    val quoteMsgText: String? = null,
    val quoteImageUrl: String? = null,
    val quoteImageName: String? = null,
    val quoteVideoUrl: String? = null,
    val quoteVideoTime: Long? = null,
    val stickerUrl: String? = null,
    val postId: String? = null,
    val postTitle: String? = null,
    val postContent: String? = null,
    val postContentType: String? = null,
    val expressionId: String? = null,
    val fileSize: Long? = null,
    val videoUrl: String? = null,
    val videoThumb: String? = null,
    val forward: com.yhchat.oldchat.api.ForwardBundle? = null,
    val redPacket: com.yhchat.oldchat.api.RedPacketCard? = null,
    val miniApp: com.yhchat.oldchat.api.MiniAppCard? = null,
    val contactCard: com.yhchat.oldchat.api.ContactCard? = null,
    val audioUrl: String? = null,
    val audioTime: Long? = null,
    val stickerItemId: Long? = null,
    val stickerPackId: Long? = null,
    val callText: String? = null,
    val callStatusText: String? = null,
    val width: Long? = null,
    val height: Long? = null,
    val systemNotice: com.yhchat.oldchat.api.SystemNotice? = null
)
/**
 * 消息命令
 */
data class MessageCmd(
    val name: String,
    val type: Int
)
