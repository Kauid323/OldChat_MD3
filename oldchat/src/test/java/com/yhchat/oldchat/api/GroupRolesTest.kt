package com.yhchat.oldchat.api

import com.yhchat.oldchat.Rpc
import com.yhchat.oldchat.cache.AccountCache
import com.yhchat.oldchat.cache.LocalStore
import com.yhchat.oldchat.cache.Reads
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GroupRolesTest {
    @get:Rule val temp = TemporaryFolder()
    private val session = Session("test", 7, "self")
    private fun cached(server: Rpc) = AccountCache(LocalStore(temp.root, session.userId), server)

    @Test fun loadsAllPagesAndUsesMemberRolesRatherThanUserProfiles() {
        val cursors = mutableListOf<Long>()
        val api = OldChatApi(cached { method, params, token ->
            assertEquals("chat.members.diff", method)
            assertEquals(session.token, token)
            assertEquals(10L, params.getLong("chat_id"))
            assertEquals(200, params.getInt("limit"))
            cursors += params.getLong("since_ver")
            when (cursors.size) {
                1 -> JSONObject("""{"members":[{"user_id":7,"role":2},{"user_id":8,"role":0}],
                    "users":[{"user_id":7,"role":0}],"next_ver":20,"has_more":true}""")
                2 -> JSONObject("""{"members":[{"user_id":9,"role":1},{"user_id":0,"role":2},
                    {"user_id":10,"role":1,"left":true}],"next_ver":30}""")
                else -> error("unexpected extra page")
            }
        })
        assertEquals(mapOf(7L to 2, 9L to 1), api.groupRoles(session, 10))
        assertEquals(listOf(0L, 20L), cursors)
        // A repeated render reuses the fully merged cache.
        assertEquals(mapOf(7L to 2, 9L to 1), api.groupRoles(session, 10))
        assertEquals(2, cursors.size)
    }

    @Test fun memberChangesRemoveStaleBadgesAndStayScopedToTheGroup() = runBlocking {
        var changed = false
        val cache = cached { method, params, _ ->
            if (method != "chat.members.diff") return@cached JSONObject()
            when {
                params.getLong("chat_id") == 11L -> JSONObject("""{"members":[{"user_id":7,"role":0}],"next_ver":1}""")
                !changed -> JSONObject("""{"members":[{"user_id":7,"role":2},{"user_id":8,"role":1},
                    {"user_id":9,"role":1},{"user_id":10,"role":1}],"next_ver":10}""")
                else -> {
                    assertEquals(10L, params.getLong("since_ver"))
                    JSONObject("""{"members":[{"user_id":7,"role":1},{"user_id":8,"role":2},
                        {"user_id":9,"role":0},{"user_id":10,"left":true}],"next_ver":20}""")
                }
            }
        }
        val api = OldChatApi(cache)
        assertEquals(mapOf(7L to 2, 8L to 1, 9L to 1, 10L to 1), api.groupRoles(session, 10))
        assertTrue(api.groupRoles(session, 11).isEmpty())
        changed = true
        cache.call("chats.transferOwner", JSONObject().put("chat_id", 10).put("new_owner_id", 8), session.token)
        assertEquals(mapOf(7L to 1, 8L to 2), api.groupRoles(session, 10))
        val offline = OldChatApi(cached { _, _, _ -> error("unexpected network") })
        assertEquals(mapOf(7L to 1, 8L to 2), Reads.localOnly { offline.groupRoles(session, 10) })
        assertTrue(Reads.localOnly { offline.groupRoles(session, 11) }!!.isEmpty())
    }

    @Test fun localReadAndNonAdvancingCursorDoNotLoop() = runBlocking {
        var calls = 0
        val api = OldChatApi(cached { _, _, _ ->
            calls++
            JSONObject("""{"members":[{"user_id":7,"role":2}],"next_ver":0,"has_more":true}""")
        })
        assertEquals(mapOf(7L to 2), api.groupRoles(session, 10))
        assertEquals(1, calls)
        assertEquals(mapOf(7L to 2), Reads.localOnly { api.groupRoles(session, 10) })
        assertEquals(1, calls)
    }
}
