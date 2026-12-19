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

    @Test fun detailParsesActionsEvidenceAndTargetStats() {
        val data = JSONObject("""{
            "case":{"id":9,"status":"open","blind":false,"total_vote_count":4,"ban_vote_count":3,"keep_vote_count":1,
                    "reporter_id":11,"reporter_name":"甲","reporter_avatar":"ocmedia://pub/1/orig",
                    "defendant_id":22,"defendant_name":"乙","temp_ban_applied":true,
                    "report_reason":"原告陈述","defense_reason":"被告申辩",
                    "report_evidence":[101,102],"defense_evidence":[201],
                    "my_vote":"ban","my_vote_reason":"证据充分",
                    "chat_evidence":[{"chat_title":"测试群","chat_type":2,"sender_name":"丙",
                        "type":2,"body":"[图片]","media_id":301,"created_at":1700000000}]},
            "votes":[{"voter_name":"丁","vote":"keep","reason":"证据不足","created_at":1700000001}],
            "final_votes":[],"discussions":[{"user_name":"戊","body":"请大家理性判断","created_at":1700000002}],
            "target_stats":{"reputation_score":96,"ban_count":1,"warn_count":2,"mute_count":3,
                "reported_count":4,"confirmed_report_count":1},
            "can_vote":true,"cannot_vote_reason":"","can_statement":true,"is_defendant":false,
            "can_withdraw":true,"can_finalize":false,"is_single_finalizer":false,
            "awaiting_super_admin":false,"conflict_summary":"","cannot_finalize_reason":"需满10人公审"
        }""")
        val detail = parseCaseDetail(data, 9L)
        assertEquals(11L, detail.case.reporterId)
        assertEquals(22L, detail.case.defendantId)
        assertTrue(detail.case.tempBanApplied)
        assertEquals(listOf(101L, 102L), detail.case.reportEvidence)
        assertEquals(listOf(201L), detail.case.defenseEvidence)
        assertEquals(1, detail.case.chatEvidenceRows.size)
        assertEquals(1700000000000L, detail.case.chatEvidenceRows.single().createdAt)
        assertEquals("测试群", detail.case.chatEvidenceRows.single().chatTitle)
        assertEquals(96, detail.targetStats?.reputationScore)
        assertTrue(detail.canVote)
        assertTrue(detail.canStatement)
        assertTrue(detail.canWithdraw)
        assertEquals("需满10人公审", detail.cannotFinalizeReason)
        assertEquals("ban", detail.case.myVote)
        assertEquals("证据充分", detail.case.myVoteReason)
        assertEquals(1700000001000L, detail.votes.single().createdAt)
        assertEquals(1700000002000L, detail.discussions.single().createdAt)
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
