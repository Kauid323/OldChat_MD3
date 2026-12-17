package com.yhchat.oldchat.cache

import com.yhchat.oldchat.Rpc
import com.yhchat.oldchat.api.rows
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Regression scenarios for chronology/coverage, rather than cache implementation details.
 * Added as source only; execution is deliberately left to the user's build environment. */
class HistoryContinuityTest {
    @get:Rule val temp = TemporaryFolder()
    private fun page(vararg seq: Long, more: Boolean = true) = JSONObject()
        .put("messages", JSONArray(seq.map { JSONObject().put("seq", it).put("body", "body-$it") }))
        .put("has_more", more)
    private fun args(before: Long = 0) = JSONObject().put("chat_id", 9).put("limit", 3)
        .put("dir", "before").also { if (before > 0) it.put("anchor_seq", before) }
    private fun ids(page: JSONObject) = page.rows("messages").map { it.message().getLong("seq") }

    @Test fun firstPushAndDisconnectedPushPersistWithoutInventingGapCoverage() = runBlocking {
        val disk = LocalStore(temp.root, 1)
        val cache = AccountCache(disk, Rpc { _, _, _ -> error("local read went online") })
        fun push(seq: Long) = cache.event(JSONObject().put("type", "msg").put("chat_id", 9)
            .put("message", JSONObject().put("seq", seq).put("body", "push-$seq")))
        push(7); push(100); push(100)
        val timeline = MessageTimeline(disk, "history/9", 9)
        assertEquals(listOf(100L), ids(checkNotNull(timeline.page(0, 30))))
        assertFalse(checkNotNull(timeline.page(0, 30)).getBoolean("_complete"))
        assertNull(Reads.localOnly { cache.call("messages.getHistory", args(100), "token") })
        // Both islands survived reopening; the old one is readable at its true bound.
        assertEquals(listOf(7L), ids(checkNotNull(MessageTimeline(LocalStore(temp.root, 1), "history/9", 9).page(8, 30))))
    }

    @Test fun latestPageIsOneBeforeCallAndBackfillUsesSparseServerBoundary() = runBlocking {
        val anchors = mutableListOf<Long>()
        val cache = AccountCache(LocalStore(temp.root, 1), Rpc { _, p, _ ->
            assertEquals("before", p.getString("dir"))
            anchors += p.optLong("anchor_seq")
            if (p.optLong("anchor_seq") == 0L) page(900, 500, 120)
            else { assertEquals(120L, p.getLong("anchor_seq")); page(12, 3, more = false) }
        })
        assertEquals(listOf(900L, 500L, 120L), ids(cache.refreshHistoryHead(9, "token", 3)))
        assertEquals(listOf(0L), anchors)
        var commits = 0
        cache.warmHistory(9, "token", maxPages = 1, onPage = { commits++ })
        assertEquals(listOf(0L, 120L), anchors)
        assertEquals(1, commits)
        assertEquals(listOf(12L, 3L), ids(cache.call("messages.getHistory", args(120), "token")))
    }

    @Test fun networkRequestCannotBlockEventPersistenceOrUndoRecall() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(2)
        val cache = AccountCache(LocalStore(temp.root, 1), Rpc { _, _, _ ->
            entered.countDown()
            check(release.await(5, TimeUnit.SECONDS))
            page(11, 10, 9)
        })
        try {
            val request = pool.submit<JSONObject> { cache.call("messages.getHistory", args(), "token") }
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            val event = pool.submit {
                cache.event(JSONObject("""{"type":"msg","chat_id":9,"message":{"seq":50,"body":"live"}}"""))
                cache.event(JSONObject("""{"type":"msg_delete","chat_id":9,"seq":10}"""))
            }
            event.get(2, TimeUnit.SECONDS)
            release.countDown()
            request.get(2, TimeUnit.SECONDS)
            val history = MessageTimeline(LocalStore(temp.root, 1), "history/9", 9)
            assertEquals(listOf(50L), ids(checkNotNull(history.page(0, 3))))
            val recalled = checkNotNull(history.page(11, 3)).rows("messages").first().message()
            assertEquals(10L, recalled.getLong("seq"))
            assertTrue(recalled.getBoolean("deleted"))
            assertEquals("", recalled.getString("body"))
        } finally { release.countDown(); pool.shutdownNow() }
    }

    @Test fun refreshRecoversMissedEditsButPreservesEditsArrivingDuringRequest() = runBlocking {
        var during: (() -> Unit)? = null
        val cache = AccountCache(LocalStore(temp.root, 1), Rpc { _, _, _ ->
            during?.invoke()
            page(10, more = false)
        })
        fun edit(body: String) = cache.event(JSONObject().put("type", "msg_edit")
            .put("chat_id", 9).put("seq", 10).put("body", body))
        edit("old event")
        // This newer server snapshot was requested after the old event.
        assertEquals("body-10", cache.refreshHistoryHead(9, "token").rows("messages").single().message().getString("body"))
        during = { edit("concurrent event") }
        // This event arrived while the older snapshot was in flight.
        assertEquals("concurrent event", cache.refreshHistoryHead(9, "token").rows("messages").single().message().getString("body"))
    }

    @Test fun syncRecoveryMustNotTreatOfflineFallbackAsSuccessfulRefresh() = runBlocking {
        val disk = LocalStore(temp.root, 1)
        disk.save("dialogs", JSONObject().put("dialogs", JSONArray().put(JSONObject().put("chat_id", 9))))
        val cache = AccountCache(disk, Rpc { _, _, _ -> throw IOException("offline") })
        assertEquals(1, Reads.force { cache.call("dialogs.get", JSONObject(), "token") }.rows("dialogs").size)
        var rejected = false
        try {
            Reads.strictRefresh { cache.call("dialogs.get", JSONObject(), "token") }
        } catch (_: IOException) {
            rejected = true
        }
        assertTrue("Sync recovery must retain its old pts when refresh failed", rejected)
    }
}
