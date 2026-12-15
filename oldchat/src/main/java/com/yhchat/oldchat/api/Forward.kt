package com.yhchat.oldchat.api

import org.json.JSONObject

internal const val FORWARD_PREFIX = "[[OC_FWD_V1]]"
data class ForwardBundle(val title: String, val lines: List<ForwardLine>)
data class ForwardLine(val source: String, val message: Message, val quoteSource: String, val quoteMedia: Long)

internal fun JSONObject.messageType() = when (text("type").lowercase()) {
    "image" -> 2
    "voice", "audio" -> 3
    "file", "resource" -> 4
    "red_packet" -> 5
    "system" -> 6
    "card" -> 7
    "miniapp" -> 8
    "video" -> 9
    else -> optInt("type", 1)
}

internal fun parseForward(body: String, depth: Int = 0): ForwardBundle? {
    val raw = body.trimStart()
    if (!raw.startsWith(FORWARD_PREFIX) || depth >= 8) return null
    val record = try { JSONObject(raw.substring(FORWARD_PREFIX.length)) } catch (_: org.json.JSONException) { return null }
    val lines = record.rows("items").mapIndexed { i, row ->
        val source = row.text("src")
        val deleted = row.optBoolean("deleted") || row.optBoolean("recalled")
        val original = if (deleted) "" else row.text("body")
        val wrapper = original.quoteBody()
        val text = wrapper?.text("text") ?: original
        val quote = wrapper?.optJSONObject("quote")
        val type = row.messageType()
        val time = row.optLong("time")
        // Source IDs belong to the sender's history. Only use them to locate lines inside this bundle.
        val message = Message(i + 1L, row.optLong("sender_id"), row.text("sender").ifBlank { "用户" }, row.text("avatar"),
            if (time in 1..9999999999L) time * 1000 else time, type, text, deleted,
            quote?.parseQuote(source.substringBefore(':').toLongOrNull() ?: 0L),
            if (deleted) null else row.parseMedia(type, original), forward = parseForward(text, depth + 1))
        val active = quote?.takeUnless { message.quote?.text == "原消息已撤回" }
        ForwardLine(source, message, active?.text("id").orEmpty(), active?.optLong("media_id") ?: 0L)
    }
    if (lines.isEmpty()) return null
    val revoked = lines.filter { it.message.deleted && it.source.isNotBlank() }.mapTo(hashSetOf()) { it.source }
    val visible = if (revoked.isEmpty()) lines else lines.map { line ->
        if (line.quoteSource !in revoked) line else line.copy(quoteSource = "", quoteMedia = 0L,
            message = line.message.copy(quote = line.message.quote?.copy(seq = null, text = "原消息已撤回")))
    }
    return ForwardBundle(record.text("title").trim().ifBlank { "聊天记录" }, visible)
}
