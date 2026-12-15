package com.yhchat.oldchat.cache

import com.yhchat.oldchat.Rpc
import com.yhchat.oldchat.RpcException
import com.yhchat.oldchat.api.OldChatApi
import com.yhchat.oldchat.api.Catalog
import com.yhchat.oldchat.api.Session
import com.yhchat.oldchat.api.rows
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AccountCacheTest {
    @get:Rule val temp = TemporaryFolder()
    private var now = 1000000L
    private fun cache(owner: Long = 1, server: Rpc) = AccountCache(LocalStore(temp.root, owner), server) { now }
    private val session = Session("test", 1, "self")
    private fun page(field: String, key: String, ids: IntRange) = JSONObject().put(field,
        JSONArray(ids.map { JSONObject().put(key, it).put("body", "body-$it") }))
    private fun offline(): AccountCache = cache { _, _, _ -> error("unexpected network request") }

    @Test fun accountTabReusesMemoryAndInvalidatesOnEditOrManualRefresh() = runBlocking {
        var remote = 0
        var reads = 0
        val store = cache { method, _, _ ->
            remote++
            if (method == "users.me") JSONObject().put("nickname", "Test") else JSONObject().put("remaining", 2)
        }
        session.cache = store
        val api = OldChatApi(store)
        val access = object : com.yhchat.oldchat.api.OldAccess {
            override suspend fun <T> run(block: (OldChatApi, Session) -> T): T { reads++; return block(api, session) }
            override suspend fun upload(uri: android.net.Uri): String = error("no upload")
        }
        val panel = com.yhchat.oldchat.api.AccountPanelState(access, this)
        suspend fun settle() { coroutineContext[kotlinx.coroutines.Job]!!.children.toList().forEach { it.join() } }
        repeat(8) { panel.enter() }; settle()
        assertEquals(2, remote)
        assertEquals(2, panel.remaining)
        val first = reads
        repeat(10) { panel.enter() }; settle()
        assertEquals(first, reads)
        assertEquals(2, remote)
        store.call("users.updateProfile", JSONObject(), "test")
        panel.enter(); settle()
        assertEquals(5, remote)
        panel.reload(); settle()
        assertEquals(7, remote)
    }

    @Test fun accountDiskCacheExpiresAtMidnightAndAfterFifteenMinutes() {
        var calls = 0
        val live = cache { _, _, _ -> JSONObject().put("count", ++calls) }
        now = 16 * 3600_000L - 1000L
        fun read() = live.call("users.me", JSONObject(), "test").getInt("count")
        assertEquals(1, read())
        now += 2000
        assertEquals(2, read())
        now += ACCOUNT_TTL - 1
        assertEquals(2, offline().call("users.me", JSONObject(), "test").getInt("count"))
        now++
        assertEquals(3, read())
    }

    @Test fun catalogsPersistPerSearchSortPageAndAccount() {
        var count = 0
        val live = cache { _, _, _ -> JSONObject().put("number", ++count) }
        val requests = listOf(Catalog.Apps to 0, Catalog.Apps to 1, Catalog.Apps to 2, Catalog.Emoji to 0)
        for ((kind, tab) in requests) for (offset in listOf(0, 40)) {
            val args = kind.request("榜单", tab, offset, emptyList())
            live.call(kind.method, args, "test")
            assertEquals(count, offline().call(kind.method, args, "test").getInt("number"))
        }
        assertEquals(8, count)
        val other = cache(2) { _, _, _ -> JSONObject().put("number", 99) }
        assertEquals(99, other.call("emoji.plaza", Catalog.Emoji.request("榜单", 0, 0, emptyList()), "other").getInt("number"))
    }

    @Test fun discoveryExcludesLastSixtyAndPatchesMembershipInAllCachedLists() {
        val group = Catalog.Groups
        val args = group.request("", 0, 0, (1L..70L).toList())
        assertEquals(11L, args.getJSONArray("exclude_ids").getLong(0))
        val search = group.request("测试群", 0, 0, listOf(4L))
        assertFalse(search.has("exclude_ids"))
        assertEquals(30, search.getInt("limit"))
        var state = "pending"
        val live = cache { method, _, _ -> if (method == group.method) page("items", "chat_id", 4..4) else JSONObject().put("status", state) }
        val lists = listOf(args, search)
        lists.forEach { live.call(group.method, it, "test") }
        for (next in listOf("pending", "joined", "left")) {
            state = next
            live.call(if (next == "left") "chats.leave" else "chats.join", JSONObject().put("chat_id", 4), "test")
            for (params in lists) {
                val item = offline().call(group.method, params, "test").rows("items").single()
                assertEquals(next == "joined", item.getBoolean("is_member"))
                assertEquals(next == "pending", item.getBoolean("join_pending"))
            }
        }
    }

    @Test fun filePagesSurviveTextMessagesAndOnlyHeadIsRefreshedOnNewFiles() {
        var calls = 0
        val cached = cache { _, _, _ -> calls++; page("files", "seq", 3..4) }
        fun load(before: Int) = cached.call("messages.listFiles", JSONObject().put("chat_id", 9).put("before_seq", before), "test")
        fun push(type: Int) = cached.event(JSONObject("""{"type":"msg","chat_id":9,"message":{"type":$type,"seq":11}}"""))
        load(0); load(9); push(1); load(0); load(9)
        assertEquals(2, calls)
        push(4); load(9); assertEquals(2, calls)
        load(0); assertEquals(3, calls)
    }

    @Test fun fileCategoriesHandleCaseMultiPartNamesAndMimeFallback() {
        val classify = com.yhchat.oldchat.FileCategory.Companion::classify
        assertEquals("文档", classify("会议纪要.PDF", "").label)
        assertEquals("压缩包", classify("备份.tar.gz", "").label)
        assertEquals("安装包", classify("更新.APK", "application/zip").label)
        assertEquals("音视频", classify("录音", "audio/mpeg").label)
        assertEquals("图片", classify("封面", "image/png").label)
    }

    @Test fun restoredDialogsMergeDeltasAndDoNotDropUnchangedPeers() {
        val initial = cache { _, p, _ ->
            assertEquals(0L, p.getLong("since_ms"))
            JSONObject("""{"dialogs":[{"chat_id":2,"activity_ms":723},{"chat_id":1,"activity_ms":88}]}""")
        }
        assertEquals(2, OldChatApi(initial).dialogs(session).size)
        assertEquals(2, OldChatApi(offline()).dialogs(session).size)
        now += 60000
        val next = cache { _, p, _ ->
            assertEquals(723L, p.getLong("since_ms"))
            JSONObject("""{"dialogs":[{"chat_id":1,"activity_ms":724,"title":"changed"}]}""")
        }
        assertEquals(listOf(1L, 2L), OldChatApi(next).dialogs(session).map { it.id })
        assertEquals("changed", OldChatApi(offline()).dialogs(session).first().title)
    }

    @Test fun historyUsesAfterAndReassemblesOldPagesAfterNewMessages() {
        val seed = OldChatApi(cache { _, p, _ ->
            assertEquals("before", p.getString("dir"))
            page("messages", "seq", if (p.has("anchor_seq")) 1..30 else 31..60)
        })
        seed.history(session, 10)
        seed.history(session, 10, 31)
        now += 60000
        val api = OldChatApi(cache { _, p, _ ->
            assertEquals("after", p.getString("dir"))
            assertEquals(60L, p.getLong("anchor_seq"))
            page("messages", "seq", 61..66)
        })
        assertEquals((66L downTo 37L).toList(), api.history(session, 10).map { it.seq })
        val restored = OldChatApi(offline())
        assertEquals((36L downTo 7L).toList(), restored.history(session, 10, 37).map { it.seq })
        assertEquals((6L downTo 1L).toList(), restored.history(session, 10, 7).map { it.seq })
    }

    @Test fun pushedEditAndRecallSurviveReopen() {
        val first = cache { _, _, _ -> page("messages", "seq", 1..10) }
        OldChatApi(first).history(session, 1)
        first.event(JSONObject("""{"type":"msg_edit","chat_id":1,"seq":6,"body":"edited"}"""))
        first.event(JSONObject("""{"type":"msg_delete","chat_id":1,"seq":9}"""))
        first.event(JSONObject("""{"type":"msg","chat_id":1,"message":{"seq":11,"body":"new"}}"""))
        val items = OldChatApi(offline()).history(session, 1).associateBy { it.seq }
        assertEquals("edited", items.getValue(6L).body)
        assertEquals("new", items.getValue(11L).body)
        assertTrue(items.getValue(9L).deleted)
        assertEquals("", items.getValue(9L).body)
    }

    @Test fun memberPagesResumeAtSavedVersionAndApplyRemovals() {
        fun members(server: Rpc, cursor: Int = 0) = cache(server = server).call("chat.members.diff",
            JSONObject().put("chat_id", 11).put("since_ver", cursor), "test")
        members(Rpc { _, p, _ ->
            assertEquals(0L, p.getLong("since_ver"))
            JSONObject("""{"members":[{"user_id":1},{"user_id":2}],"users":[{"user_id":2,"nickname":"keep"}],"next_ver":42,"has_more":true}""")
        })
        val page = members(Rpc { _, p, _ ->
            assertEquals(42L, p.getLong("since_ver"))
            JSONObject("""{"members":[{"user_id":1,"left":true},{"user_id":3}],"next_ver":60}""")
        }, 42)
        assertEquals(listOf(2, 3), page.rows("members").map { it.getInt("user_id") })
        assertEquals("keep", page.rows("users").single().getString("nickname"))
        assertEquals(60L, members(Rpc { _, _, _ -> error("duplicate") }).getLong("next_ver"))
    }

    @Test fun scopesStaySeparateAndAcknowledgedLikesPersist() {
        val api = OldChatApi(cache { m, p, _ ->
            if (m == "moments.like") JSONObject().put("liked", true)
            else page("moments", "id", if (p.has("scope")) 11..20 else 1..10)
        })
        api.social.moments(session, null, null, false)
        api.social.like(session, api.social.moments(session, null, null, true).first())
        val restored = OldChatApi(offline()).social
        assertTrue(restored.moments(session, null, null, true).first().liked)
        assertEquals(10L, restored.moments(session, null, null, false).first().id)
    }

    @Test fun expiredProfileRendersOfflineButAuthorizationFailurePropagates() = runBlocking {
        val p = JSONObject().put("user_id", 11)
        cache { _, _, _ -> JSONObject().put("nickname", "saved") }.call("users.profile", p, "test")
        now += 3600000
        assertEquals("saved", Reads.localOnly { offline().call("users.profile", p, "test") }?.getString("nickname"))
        assertNull(Reads.localOnly { cache(2) { _, _, _ -> error("duplicate") }.call("users.profile", p, "test") })
        assertEquals("saved", cache { _, _, _ -> throw IOException() }.call("users.profile", p, "test").getString("nickname"))
        assertThrows(RpcException::class.java) {
            cache { _, _, _ -> throw RpcException("UNAUTHORIZED", "expired") }.call("users.profile", p, "test")
        }
        Unit
    }

    @Test fun signedMediaIsFetchedOnceAcrossConcurrentReadsAndReopen() {
        val directory = LocalStore(temp.root, 1)
        val media = Resources(directory)
        val identity = "media:1:2:orig"
        val url = "https://example.org/file?v=1"
        media.register(identity, url, now)
        val count = AtomicInteger()
        val pool = Executors.newFixedThreadPool(4)
        try {
            val jobs = List(8) { pool.submit<String> {
                media.obtain(url) { count.incrementAndGet(); it.writeText("abc"); "image/png" }.file.readText()
            } }
            jobs.forEach { assertEquals("abc", it.get()) }
        } finally { pool.shutdownNow() }
        assertEquals(1, count.get())
        val restored = Resources(directory)
        assertEquals(url, restored.cachedLink(identity, now + 50000)?.first)
        restored.register(identity, "$url&renew", now + 10000)
        assertEquals("abc", restored.obtain("$url&renew") { error("duplicate download") }.file.readText())
        assertNull(Resources(LocalStore(temp.root, 2)).cachedLink(identity, now))
    }

    @Test fun failedTransfersNeverPublishPartialFiles() {
        val media = Resources(LocalStore(temp.root, 1))
        val url = "https://example.org/file"
        assertThrows(IOException::class.java) { media.obtain(url) { it.writeText("partial"); throw IOException() } }
        assertEquals("complete", media.obtain(url) { it.writeText("complete"); null }.file.readText())
    }
}
