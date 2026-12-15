package com.yhchat.canary.ui.chat

import com.yhchat.canary.data.model.ChatMessage
import com.yhchat.canary.data.model.MessageContent
import com.yhchat.canary.data.model.MessageSender
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MessageTimelineTest {
    private fun message(seq: Long) = ChatMessage(
        msgId = "m$seq", sender = MessageSender("user", 1, "name", ""), direction = "left",
        contentType = 1, content = MessageContent(text = "text"), sendTime = seq * 1000,
        msgSeq = seq, chatId = "oldchat:1", chatType = 2
    )

    @Test fun recallOverridesDuplicateHistoryWithoutLosingPagingIndex() {
        val item = message(1)
        val recall = item.copy(msgDeleteTime = 2000, content = MessageContent())
        val result = mergePagedAndLiveMessages(listOf(message(2), item, item), listOf(recall), emptySet())
        assertEquals(2, result.size)
        assertEquals(recall, result.last().message)
        assertEquals(1, result.last().pagingIndex)
    }

    @Test fun insertsPreserveAnchorAndQuoteTarget() {
        val page = listOf(message(2), message(1))
        val anchor = buildMessageItemKeys(page).last()
        val result = mergePagedAndLiveMessages(page, listOf(message(3), message(2)), emptySet())
        assertNull(result.first().pagingIndex)
        assertEquals(2, buildMessageItemKeys(result.map { it.message }).indexOf(anchor))
        assertEquals(1, result.last().pagingIndex)
    }

    @Test fun deletionFiltersBothSourcesAndKeepsSourceIndex() {
        val page = listOf(message(2), message(1))
        val result = mergePagedAndLiveMessages(page, page, setOf("m2"))
        assertEquals(RenderedChatMessage(message(1), 1), result.single())
    }

    @Test fun missingIdsUseConversationAndSequence() {
        val first = message(1).copy(msgId = "")
        val second = first.copy(chatId = "oldchat:2")
        val rows = mergePagedAndLiveMessages(listOf(first, second), listOf(first), emptySet())
        assertEquals(2, rows.size)
        assertEquals(2, buildMessageItemKeys(rows.map { it.message }).distinct().size)
    }
}
