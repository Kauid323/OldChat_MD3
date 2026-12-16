package com.yhchat.oldchat.api

import com.yhchat.canary.messaging.toChatMessage
import com.yhchat.canary.ui.chat.ChatComponents.SwipeToQuoteDirection
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class RecordsTest {
    private val session = Session("synthetic", 7, "test")

    @Test fun longForwardKeepsOrderAndQuotesOnImages() {
        val rows = JSONArray()
        for (i in 1..14) {
            val line = JSONObject().put("src", "22:$i").put("sender_id", 3).put("sender", "\u202Etest\u202C")
                .put("time", 1700000000000L + i).put("type", "text").put("body", "line $i")
            if (i == 10) line.put("type", "image").put("media_id", 55)
            if (i in 10..11) {
                val quote = JSONObject().put("id", "22:${i - 1}").put("from_name", "test").put("verified", true)
                    .put("type", if (i == 10) "text" else "image").put("text", if (i == 10) "line 9" else "")
                if (i == 11) quote.put("media_id", 55)
                line.put("body", JSONObject().put("v", 2).put("quote", quote).put("text", if (i == 10) "" else "reply").toString())
            }
            rows.put(line)
        }
        val body = FORWARD_PREFIX + JSONObject().put("title", "sample").put("items", rows)
        val api = OldChatApi { _, _, _ -> JSONObject().put("messages", JSONArray().put(JSONObject().put("seq", 19).put("body", body))) }
        val model = api.history(session, 30).single().toChatMessage("oldchat:7:30", 2, 7)
        assertEquals("[聊天记录] sample", model.content.text)
        val lines = model.content.forward!!.lines
        assertEquals((1..14).map { "22:$it" }, lines.map { it.source })
        assertEquals(55L, lines[9].message.media!!.id)
        assertEquals("line 9", lines[9].message.quote!!.text)
        assertEquals("22:10", lines[10].quoteSource)
        assertEquals("[图片]", lines[10].message.quote!!.text)
        assertEquals("reply", lines[10].message.body)
        assertEquals("line 14", lines.last().message.body)
    }

    @Test fun nestedAndRecalledRecords() {
        val child = FORWARD_PREFIX + """{"items":[{"body":"content"}]}"""
        val parent = FORWARD_PREFIX + JSONObject().put("items", JSONArray().put(JSONObject().put("body", child))
            .put(JSONObject().put("body", child).put("deleted", true)))
        val lines = parseForward(parent)!!.lines
        assertEquals("content", lines.first().message.forward!!.lines.single().message.body)
        assertNull(lines.last().message.forward)
        assertNull(parseForward(FORWARD_PREFIX + "{"))
    }

    @Test fun deletedSourceCannotLeaveQuoteOrThumbnail() {
        val original = JSONObject().put("src", "2:6").put("deleted", true).put("body", "removed")
        val reply = JSONObject().put("src", "2:7").put("body", JSONObject().put("text", "reply")
            .put("quote", JSONObject().put("id", "2:6").put("type", "image").put("media_id", 3).put("text", "removed")))
        val body = FORWARD_PREFIX + JSONObject().put("items", JSONArray().put(original).put(reply))
        val last = parseForward(body)!!.lines.last()
        assertEquals(0L, last.quoteMedia)
        assertEquals("", last.quoteSource)
        assertEquals("原消息已撤回", last.message.quote!!.text)
        assertEquals("[聊天记录不完整]", last.message.copy(body = FORWARD_PREFIX + "{").displayText)
    }

    @Test fun searchResolvesSeparateVideoAndCoverInReceivingChat() {
        val api = OldChatApi { method, params, _ ->
            assertEquals(30L, params.getLong("chat_id"))
            when (method) {
                "messages.search" -> {
                    assertEquals("[2,9]", params.getJSONArray("types").toString())
                    assertEquals(23L, params.getLong("before_seq"))
                    JSONObject("""{"messages":[{"seq":17,"type":"video","body":{"video":{"media_id":101,"thumb_media_id":102,"w":960,"h":540,"duration_ms":5432}}}]}""")
                }
                "media.getUrls" -> JSONObject("""{"urls":[{"media_id":101,"url":"https://example.org/movie"},{"media_id":102,"url":"https://example.org/poster"}]}""")
                else -> error(method)
            }
        }
        val video = api.search(session, 30, "", 23, 1).single().toChatMessage("oldchat:7:30", 2, 7)
        assertEquals(10, video.contentType)
        assertEquals("https://example.org/movie", video.content.videoUrl)
        assertEquals("https://example.org/poster", video.content.videoThumb)
        assertEquals(960L, video.content.width)
        assertEquals(5432L, video.content.audioTime)
    }

    @Test fun forwardingTextBuildsNativeForwardBundle() {
        var sent: JSONObject? = null
        val capture = OldChatApi { method, params, _ ->
            when (method) {
                "messages.getHistory" -> JSONObject().put("messages", JSONArray().put(JSONObject()
                    .put("chat_id", 11).put("seq", 7).put("type", 1).put("body", "hello")
                    .put("sender_id", 5).put("created_at", 1700000000000L)))
                "messages.send" -> params.also { sent = it }
                else -> error(method)
            }
        }
        capture.forward(session, 22, 11, 7)
        val params = requireNotNull(sent)
        assertEquals(22L, params.getLong("chat_id"))
        assertEquals(1, params.getInt("type"))
        val bundle = parseForward(params.getString("body"))!!
        assertEquals("hello", bundle.lines.single().message.body)
        assertEquals("11:7", bundle.lines.single().source)
        assertFalse(params.has("forward_media_ids"))
    }

    @Test fun forwardingImageReferencesTheOriginalMediaId() {
        var sent: JSONObject? = null
        val api = OldChatApi { method, params, _ ->
            when (method) {
                "messages.getHistory" -> JSONObject().put("messages", JSONArray().put(JSONObject()
                    .put("chat_id", 11).put("seq", 8).put("type", 2).put("body", "")
                    .put("sender_id", 5).put("media_id", 77)))
                "media.getUrls" -> JSONObject().put("urls", JSONArray().put(JSONObject()
                    .put("media_id", 77).put("url", "https://example.org/image")))
                "messages.send" -> params.also { sent = it }
                else -> error(method)
            }
        }
        api.forward(session, 22, 11, 8)
        val params = requireNotNull(sent)
        assertEquals("[77]", params.getJSONArray("forward_media_ids").toString())
        assertEquals(2, parseForward(params.getString("body"))!!.lines.single().message.type)
    }

    @Test fun swipeDirectionMatchesStoredPreference() {
        assertTrue(SwipeToQuoteDirection.fromPreference(1).allows(-10f))
        assertFalse(SwipeToQuoteDirection.fromPreference(1).allows(10f))
        assertFalse(SwipeToQuoteDirection.fromPreference(2).allows(-10f))
        assertTrue(SwipeToQuoteDirection.fromPreference(2).allows(10f))
        assertEquals(SwipeToQuoteDirection.BOTH, SwipeToQuoteDirection.fromPreference(0))
    }
}
