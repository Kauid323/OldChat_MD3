package com.yhchat.canary.messaging

import com.yhchat.oldchat.api.Session
import com.yhchat.oldchat.wire.OldChatTransport
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Account-owned difference cursor; WebSocket pts are hints, never durable cursors.
 *
 * Keep this helper for the provider/account lifetime. Its own transport prevents a
 * long catch-up from taking the foreground sender's Noise channel lock. Call after
 * hello, on an update/gap, and periodically; the caller coalesces those triggers.
 */
internal class AccountMessageSync(
    private val transport: OldChatTransport = OldChatTransport()
) {
    private val mutex = Mutex()

    internal data class Result(
        val pts: Long,
        val hasMore: Boolean,
        /** This entire batch belongs to a first-login baseline and was silent. */
        val initialBaseline: Boolean,
        val invalidated: Boolean = false
    )

    /** Safe to use for a WS hello; only catchUp may advance this value. */
    fun cursor(current: Session): Long {
        val store = current.cache.store
        require(store.owner == current.userId) { "同步缓存账号不匹配" }
        return store.transaction { store.read(CURSOR)?.optLong("pts")?.coerceAtLeast(0L) ?: 0L }
    }

    /**
     * onFrame MUST synchronously persist the complete raw upd frame before it
     * returns, then optionally notify when notify=true. Persistence errors must
     * escape the callback. This helper never calls cache.event a second time.
     *
     * onInvalidation handles a server-retention gap: force-refresh dialogs and
     * persist the latest heads of unread chats, then notify according to notify.
     * It MUST await that recovery and throw on failure. Only after it succeeds
     * can server_pts replace the expired cursor. Suspending here permits the
     * cache's refreshHistoryHead/Reads.force APIs without a detached recovery job.
     *
     * A batch makes at most 20 requests. hasMore requests another bounded batch;
     * throttle/requeue it instead of spinning. Unprocessed pages never commit a
     * cursor, and a partial initial baseline stays silent across calls/restarts.
     */
    suspend fun catchUp(
        current: Session,
        checkActive: () -> Unit,
        onFrame: (frame: JSONObject, notify: Boolean) -> Unit,
        onInvalidation: suspend (notify: Boolean) -> Unit
    ): Result = withContext(Dispatchers.IO) {
        mutex.withLock {
            val context = currentCoroutineContext()
            fun active() {
                context.ensureActive()
                checkActive()
            }
            active()
            val store = current.cache.store
            require(store.owner == current.userId) { "同步缓存账号不匹配" }
            val saved = store.transaction { store.read(CURSOR) }
            var pts = saved?.optLong("pts")?.coerceAtLeast(0L) ?: 0L
            val initialBaseline = saved == null || saved.optBoolean("initial_baseline", false)

            fun commit(next: Long, baseline: Boolean) {
                active()
                store.transaction {
                    active()
                    store.save(CURSOR, JSONObject().put("pts", next).put("initial_baseline", baseline))
                }
                pts = next
            }

            repeat(MAX_PAGES) {
                active()
                val page = transport.call("sync.getDifference", JSONObject()
                    .put("pts", pts).put("limit", PAGE_SIZE), current.token)
                active()

                if (page.optBoolean("too_long", false)) {
                    // server_pts can go backwards after a server reset. It is an
                    // explicit replacement, not max(local pts, WS/server pts).
                    val serverPts = page.optLong("server_pts", -1L)
                    if (serverPts < 0L) throw IOException("旧聊同步缺少有效的 server_pts")
                    onInvalidation(!initialBaseline)
                    active()
                    commit(serverPts, baseline = false)
                    // Check again next time for events arriving during recovery.
                    return@withLock Result(pts, true, initialBaseline, invalidated = true)
                }

                val next = page.optLong("pts", -1L)
                val hasMore = page.optBoolean("has_more", false)
                if (next < pts || (hasMore && next == pts)) {
                    throw IOException("旧聊同步游标未前进")
                }
                val events = if (page.has("events")) {
                    page.optJSONArray("events") ?: throw IOException("旧聊同步事件格式错误")
                } else JSONArray()
                for (index in 0 until events.length()) {
                    if (events.optJSONObject(index) == null) throw IOException("旧聊同步事件格式错误")
                }

                // Keep payloads/senders/media intact for the account cache and
                // notification parser. Never advance to a concurrently seen WS pts.
                val frame = JSONObject(page.toString()).put("type", "upd").put("events", events)
                onFrame(frame, !initialBaseline)
                active()
                commit(next, baseline = initialBaseline && hasMore)
                if (!hasMore) return@withLock Result(pts, false, initialBaseline)
            }
            Result(pts, true, initialBaseline)
        }
    }

    private companion object {
        const val CURSOR = "sync/pts"
        const val PAGE_SIZE = 200
        const val MAX_PAGES = 20
    }
}
