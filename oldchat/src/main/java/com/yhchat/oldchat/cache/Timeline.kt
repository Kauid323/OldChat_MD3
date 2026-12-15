package com.yhchat.oldchat.cache

import com.yhchat.oldchat.api.rows
import org.json.JSONArray
import org.json.JSONObject

internal fun JSONObject.message(): JSONObject = optJSONObject("message") ?: this

/** The head is mutable. Older blocks are indexed by their exclusive upper bound, so a
 * shifted page boundary after a push can be served from disk without a second download. */
internal class Timeline(private val store: LocalStore, val folder: String, private val chat: Long? = null) {
    private val field = if (chat == null) "moments" else "messages"
    private fun id(row: JSONObject) = if (chat == null) row.optLong("id") else row.message().optLong("seq")
    fun rows(page: JSONObject): List<JSONObject> = page.rows(field).filter {
        id(it) > 0 && (chat == null || it.message().optLong("chat_id", chat) == chat)
    }.distinctBy(::id).sortedByDescending(::id)
    fun max(page: JSONObject?) = page?.let { rows(it).firstOrNull()?.let(::id) } ?: 0L
    private fun pack(parts: List<JSONObject>, items: List<JSONObject>, end: Boolean): JSONObject {
        val out = JSONObject().put(field, JSONArray(items)).put("_end", end)
        if (chat != null) {
            val senders = items.mapTo(hashSetOf()) { it.message().optLong("sender_id") }
            for (key in listOf("users", "members")) {
                out.put(key, JSONArray(parts.flatMap { it.rows(key) }.filter { it.optLong("user_id") in senders }
                    .distinctBy { it.optLong("user_id") }))
            }
        }
        return out
    }

    fun head() = store.read("$folder/0")
    private fun block(before: Long): JSONObject? {
        store.read("$folder/$before")?.let { return it }
        if (before == 0L) return null
        val upper = store.keys(folder).mapNotNull { it.toLongOrNull() }.filter { it > before }.sorted() + 0L
        for (bound in upper) {
            val part = store.read("$folder/$bound") ?: continue
            val items = rows(part)
            if (items.isEmpty()) continue
            if (bound == 0L && before > id(items.first()) + 1) continue
            if (id(items.last()) <= before || part.optBoolean("_end")) return part
        }
        return null
    }

    fun page(before: Long, limit: Int): JSONObject? {
        val parts = mutableListOf<JSONObject>()
        val items = mutableListOf<JSONObject>()
        var cursor = before
        var end = false
        while (items.size < limit) {
            val part = block(cursor) ?: break
            val chunk = rows(part).filter { cursor == 0L || id(it) < cursor }
            parts += part
            items += chunk
            end = part.optBoolean("_end")
            if (end || chunk.isEmpty()) break
            cursor = id(chunk.last())
        }
        if ((items.isEmpty() && !end && before != 0L) || parts.isEmpty()) return null
        return pack(parts, items.take(limit), end && items.size <= limit)
    }

    fun put(before: Long, incoming: JSONObject, limit: Int, appendNew: Boolean = false) {
        val fresh = rows(incoming).filter { before == 0L || id(it) < before }
        val old = if (before == 0L) head() else null
        val previous = old?.let(::rows).orEmpty()
        val boundary = fresh.lastOrNull()?.let(::id) ?: 0L
        val overlaps = previous.any { id(it) >= boundary }
        val keepTail = appendNew || (fresh.size >= limit && overlaps)
        if (before == 0L && !keepTail && fresh.size >= limit && previous.isNotEmpty() && boundary > id(previous.first())) {
            // A whole new feed page arrived. Preserve the old page until the gap has been bridged.
            store.save("$folder/${id(previous.first()) + 1}", checkNotNull(old))
        }
        val tail = if (!keepTail) emptyList() else previous.filter { appendNew || id(it) < boundary }
        val parts = listOfNotNull(incoming, old)
        val all = (fresh + tail).distinctBy(::id).sortedByDescending(::id)
        val end = if (keepTail) old?.optBoolean("_end") == true else
            fresh.isEmpty() || !incoming.optBoolean("has_more", fresh.size >= limit)
        // Spill complete blocks only, including when a large catch-up spans several pages.
        val chunks = all.chunked(limit * 2).ifEmpty { listOf(emptyList()) }
        for (i in chunks.indices.reversed()) {
            val key = if (i == 0) before else id(chunks[i - 1].last())
            store.save("$folder/$key", pack(parts, chunks[i], i == chunks.lastIndex && end))
        }
    }

    fun change(target: Long, update: (JSONObject) -> Boolean) {
        if (target <= 0) return
        for (key in store.keys(folder)) {
            val bound = key.toLongOrNull() ?: continue
            if (bound in 1..target) continue
            val part = store.read("$folder/$key") ?: continue
            val items = rows(part).toMutableList()
            val row = items.firstOrNull { id(it) == target } ?: continue
            if (!update(row)) items.remove(row)
            part.put(field, JSONArray(items))
            store.save("$folder/$key", part)
        }
    }
}
