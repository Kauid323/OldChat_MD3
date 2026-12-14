package com.yhchat.oldchat.api

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CourtApiTest {
    private fun response() = JSONObject("""{
        "case":{"id":7,"status":"pending_review","total_vote_count":10,
                "ban_vote_count":6,"keep_vote_count":4,"lock_threshold":10},
        "votes":[{"voter_name":"甲","vote":"keep","reason":"证据不足"}],
        "final_votes":[{"reviewer_name":"乙","verdict":"ban","ban_hours":12,"note":"复核意见"}]
    }""")

    @Test fun missingAndTrueBlindFlagsHideVotesAndPeople() {
        val data = response()
        for (blind in listOf(null, true)) {
            data.getJSONObject("case").put("blind", blind)
            val detail = parseCaseDetail(data, 7L)
            assertTrue(detail.case.blind)
            assertEquals(10, detail.case.total)
            assertNull(detail.case.ban)
            assertNull(detail.case.keep)
            assertTrue(detail.members.isEmpty())
        }
    }

    @Test fun revealedVotesKeepReviewStagesSeparate() {
        val data = response()
        data.getJSONObject("case").put("blind", false).put("status", "closed")
            .put("verdict", "keep").put("final_actor_name", "丙").put("final_note", "终审说明")
        val detail = parseCaseDetail(data, 7L)
        assertEquals(6, detail.case.ban)
        assertEquals(4, detail.case.keep)
        assertEquals(listOf("甲", "乙", "丙"), detail.members.map { it.name })
        assertEquals(listOf("陪审员", "二审审核员", "终审裁定人"), detail.members.map { it.role })
        assertEquals(listOf("保留观察", "封禁 12 小时", "无罪保留"), detail.members.map { it.decision })
        assertEquals(listOf("证据不足", "复核意见", "终审说明"), detail.members.map { it.note })
    }

    @Test fun mismatchedCaseIsRejected() {
        assertThrows(IllegalStateException::class.java) { parseCaseDetail(response(), 8L) }
    }

    @Test fun offsetCountsRawRowsEvenWhenSomeCasesAreRepeatedOrInvalid() {
        val rows = JSONArray()
        repeat(18) { rows.put(JSONObject().put("id", it + 1)) }
        rows.put(JSONObject().put("id", 1)).put(JSONObject())
        val page = parseCasePage(JSONObject().put("items", rows).put("lock_threshold", 12), 20)
        assertEquals(18, page.rows.size)
        assertEquals(40, page.nextOffset)
        assertEquals(12, page.rows.first().threshold)
        assertNull(parseCasePage(JSONObject().put("items", JSONArray()), 40).nextOffset)
    }
}
