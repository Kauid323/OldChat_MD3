package com.yhchat.oldchat.api

/** Ranges refer to the displayed UTF-16 text; identity comes from the message. */
data class SystemNoticeUser(val userId: Long, val name: String, val start: Int, val end: Int)
data class SystemNotice(val text: String, val users: List<SystemNoticeUser>)

private val joinNotice = Regex("(.+?)\\s*加入(?:了)?群聊[。！!]?")
private val nameQuotes = mapOf('“' to '”', '「' to '」', '『' to '』', '"' to '"', '\'' to '\'')

/** System type controls presentation. For a join notice, make its subject use
 * the same sender ID that the original avatar/profile action already used. */
fun Message.systemNotice(): SystemNotice? {
    if (type != 6 || deleted) return null
    val text = body.replace('\r', ' ').replace('\n', ' ').trim().ifBlank { "系统消息" }
    val match = joinNotice.matchEntire(text) ?: return SystemNotice(text, emptyList())
    if (senderId <= 0) return SystemNotice(text, emptyList())
    val group = checkNotNull(match.groups[1])
    var start = group.range.first
    var end = group.range.last + 1
    while (start < end && text[start].isWhitespace()) start++
    while (end > start && text[end - 1].isWhitespace()) end--
    if (end - start >= 2 && nameQuotes[text[start]] == text[end - 1]) {
        start++; end--
        while (start < end && text[start].isWhitespace()) start++
        while (end > start && text[end - 1].isWhitespace()) end--
    }
    val subject = text.substring(start, end)
    // A single sender cannot identify several people or the target of an invite.
    // Keep those sentences plain unless the complete subject is the sender's name.
    val compound = listOf("邀请", "通过", "、", "和", "与", "”", "“", "「", "」", "『", "』", "\"", "'")
        .any { it in subject }
    val users = if (subject.isNotBlank() && (!compound || subject == name)) {
        listOf(SystemNoticeUser(senderId, subject, start, end))
    } else emptyList()
    return SystemNotice(text, users)
}
