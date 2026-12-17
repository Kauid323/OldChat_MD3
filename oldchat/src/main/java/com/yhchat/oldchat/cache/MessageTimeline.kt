package com.yhchat.oldchat.cache

import com.yhchat.oldchat.api.rows
import org.json.JSONArray
import org.json.JSONObject

/** Message storage is independent of pagination. Only a server page proves coverage of a
 * sequence interval; a push proves its own sequence, including on first receipt or across
 * a gap. Persist rows before the coverage index so an interrupted write is conservative. */
internal class MessageTimeline(private val store: LocalStore, val folder: String, private val chat: Long) {
    private data class Span(val low: Long, val high: Long)
    private fun id(row: JSONObject) = row.message().optLong("seq")
    fun rows(page: JSONObject): List<JSONObject> = page.rows("messages").filter {
        id(it) > 0 && it.message().optLong("chat_id", chat) == chat
    }.distinctBy(::id).sortedByDescending(::id)
    fun max(page: JSONObject?) = page?.let(::rows)?.firstOrNull()?.let(::id) ?: 0L
    private fun bucket(seq: Long) = "rows-${seq / 256}"
    private fun index() = store.read("$folder/index") ?: JSONObject()
    private fun spans(index: JSONObject) = index.rows("ranges").map {
        Span(it.optLong("low"), it.optLong("high"))
    }.filter { it.low >= 0 && it.high >= it.low }.sortedBy { it.low }

    private fun cover(index: JSONObject, additions: List<Span>) {
        val merged = mutableListOf<Span>()
        for (span in (spans(index) + additions).map { if (it.low == 1L) Span(0, it.high) else it }.sortedBy { it.low }) {
            val last = merged.lastOrNull()
            if (last != null && (span.low <= last.high || (last.high < Long.MAX_VALUE && span.low == last.high + 1))) {
                merged[merged.lastIndex] = Span(last.low, maxOf(last.high, span.high))
            } else merged += span
        }
        index.put("ranges", JSONArray(merged.map { JSONObject().put("low", it.low).put("high", it.high) }))
    }

    private fun writeRows(fresh: List<JSONObject>, users: List<JSONObject> = emptyList(), members: List<JSONObject> = emptyList(), requestVersion: Long? = null) {
        for ((key, values) in fresh.groupBy { bucket(id(it)) }) {
            val part = store.read("$folder/$key") ?: JSONObject()
            val saved = part.rows("messages").associateByTo(linkedMapOf(), ::id)
            for (row in values) {
                val edits = part.optJSONObject("edits")
                val patch = edits?.optJSONObject(id(row).toString())
                // A fetch begun after an edit can discover a newer server edit
                // missed by updates retention. In-flight fetches retain the patch.
                if (requestVersion != null && patch != null && !patch.optBoolean("deleted") &&
                    patch.optLong("version") <= requestVersion) edits?.remove(id(row).toString())
                val previous = saved[id(row)]
                // A repeated/stale push or an in-flight page must never resurrect a recall.
                if (previous?.message()?.optBoolean("deleted") == true) {
                    row.message().put("deleted", true).put("body", "").remove("media_id")
                }
                saved[id(row)] = row
            }
            part.put("messages", JSONArray(saved.values))
            for ((field, incoming) in listOf("users" to users, "members" to members)) {
                val people = part.rows(field).associateByTo(linkedMapOf()) { it.optLong("user_id") }
                incoming.forEach { people[it.optLong("user_id")] = it }
                val senders = saved.values.mapTo(hashSetOf()) { it.message().optLong("sender_id") }
                part.put(field, JSONArray(people.values.filter { it.optLong("user_id") in senders }))
            }
            store.save("$folder/$key", part)
        }
    }

    private fun prepare() {
        if (index().optInt("version") == 2) return
        // Legacy heads could contain disconnected pushes/catch-up blocks. Retain every
        // row, but do not trust those old blocks as evidence that a gap was downloaded.
        val old = store.keys(folder).filter { it.toLongOrNull() != null }
            .sortedBy { if (it == "0") Long.MAX_VALUE else it.toLong() }
        val points = mutableListOf<Span>()
        for (key in old) {
            val page = store.read("$folder/$key") ?: continue
            val items = rows(page)
            writeRows(items, page.rows("users"), page.rows("members"))
            points += items.map { Span(id(it), id(it)) }
        }
        val state = JSONObject().put("version", 2)
        cover(state, points)
        store.save("$folder/index", state)
        old.forEach { store.remove("$folder/$it") }
    }

    fun head(): JSONObject? = page(0, 30)
    fun editVersion(): Long = store.transaction { index().optLong("edit_version") }

    fun page(before: Long, limit: Int): JSONObject? = store.transaction {
        prepare()
        val parts = mutableListOf<JSONObject>()
        val items = mutableListOf<JSONObject>()
        val keys = store.keys(folder).mapNotNull { key ->
            key.removePrefix("rows-").toLongOrNull()?.takeIf { key.startsWith("rows-") }?.let { it to key }
        }.sortedByDescending { it.first }
        for ((number, key) in keys) {
            if (before > 0 && number > (before - 1) / 256) continue
            val part = store.read("$folder/$key") ?: continue
            parts += part
            val edits = part.optJSONObject("edits")
            for (row in rows(part)) {
                val seq = id(row)
                if (before > 0 && seq >= before) continue
                val patch = edits?.optJSONObject(seq.toString())
                if (patch != null) {
                    val message = row.message()
                    if (patch.optBoolean("deleted")) {
                        message.put("deleted", true).put("body", "").remove("media_id")
                    } else if (!message.optBoolean("deleted")) message.put("body", patch.optString("body"))
                }
                items += row
                if (items.size >= limit) break
            }
            if (items.size >= limit) break
        }
        val state = index()
        val high = if (before > 0) before - 1 else items.firstOrNull()?.let(::id) ?: 0L
        val range = spans(state).firstOrNull { high in it.low..it.high }
        if (before > 0 && range == null) return@transaction null
        // Stop at the first unproven gap. Including lower islands here would let
        // the UI advance its before cursor past messages it has never requested.
        val visible = if (range == null) items else items.filter { id(it) >= range.low }
        val low = visible.lastOrNull()?.let(::id) ?: high
        val end = range?.low == 0L
        val complete = range != null && ((visible.size >= limit && low >= range.low) || end)
        if (visible.isEmpty() && !complete) return@transaction null
        val out = JSONObject().put("messages", JSONArray(visible)).put("_complete", complete)
            .put("_end", end && visible.size < limit).put("has_more", !(end && visible.size < limit))
        for (field in listOf("users", "members")) {
            val senders = visible.mapTo(hashSetOf()) { it.message().optLong("sender_id") }
            out.put(field, JSONArray(parts.flatMap { it.rows(field) }.filter { it.optLong("user_id") in senders }
                .distinctBy { it.optLong("user_id") }))
        }
        out
    }

    fun put(before: Long, incoming: JSONObject, limit: Int, requestVersion: Long? = null) = store.transaction {
        prepare()
        val fresh = rows(incoming).filter { before == 0L || id(it) < before }
        writeRows(fresh, incoming.rows("users"), incoming.rows("members"), requestVersion)
        val state = index()
        val end = !incoming.optBoolean("has_more", fresh.size >= limit)
        val high = if (before > 0) before - 1 else fresh.firstOrNull()?.let(::id) ?: 0L
        val low = if (end) 0L else fresh.lastOrNull()?.let(::id)
        if (low != null && high >= low) cover(state, listOf(Span(low, high)))
        store.save("$folder/index", state)
    }

    fun incoming(row: JSONObject) = store.transaction {
        prepare()
        val seq = id(row)
        if (seq <= 0 || row.message().optLong("chat_id", chat) != chat) return@transaction
        writeRows(listOf(row))
        val state = index()
        cover(state, listOf(Span(seq, seq)))
        store.save("$folder/index", state)
    }

    /** Patches also persist for not-yet-downloaded messages. Keep them separate from
     * server rows so a concurrent/backfilled old snapshot cannot undo an event. */
    fun edit(seq: Long, body: String, deleted: Boolean) = store.transaction {
        if (seq <= 0) return@transaction
        prepare()
        val key = "$folder/${bucket(seq)}"
        val part = store.read(key) ?: JSONObject()
        val edits = part.optJSONObject("edits") ?: JSONObject()
        val previous = edits.optJSONObject(seq.toString())
        val state = index()
        val version = state.optLong("edit_version") + 1
        store.save("$folder/index", state.put("edit_version", version))
        edits.put(seq.toString(), JSONObject().put("deleted", deleted || previous?.optBoolean("deleted") == true)
            .put("body", body).put("version", version))
        store.save(key, part.put("edits", edits))
    }

    /** Actual lower edges of coverage islands, never a guessed seq-minus-page-size.
     * Highest gaps first, then history older than the oldest downloaded island. */
    fun backfillAnchors(): List<Long> = store.transaction {
        prepare()
        spans(index()).asReversed().map { it.low }.filter { it > 0 }
    }
}
