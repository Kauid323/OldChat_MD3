package com.yhchat.oldchat.api

import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal enum class CaseFilter(val value: String, val label: String) {
    OPEN("open", "审理中"), PENDING("pending_review", "待终审"), CLOSED("closed", "已结案")
}

internal data class CourtChatEvidence(
    val chatTitle: String,
    val chatType: Int,
    val senderName: String,
    val senderAvatar: String,
    val type: Int,
    val body: String,
    val mediaId: Long,
    val createdAt: Long
)

internal data class CourtCase(
    val id: Long, val status: String, val category: String, val createdAt: Long,
    val reporter: String, val defendant: String, val report: String, val defense: String,
    val total: Int, val threshold: Int, val blind: Boolean, val ban: Int?, val keep: Int?,
    val verdict: String, val merged: Int, val chatEvidence: Int,
    val categoryKey: String = "",
    val reporterId: Long = 0L, val reporterAvatar: String = "",
    val defendantId: Long = 0L, val defendantAvatar: String = "",
    val tempBanApplied: Boolean = false,
    val banHours: Int = 0,
    val finalActorName: String = "", val finalNote: String = "",
    val closedAt: Long = 0L,
    val myVote: String = "", val myVoteReason: String = "",
    val reportEvidence: List<Long> = emptyList(),
    val defenseEvidence: List<Long> = emptyList(),
    val chatEvidenceRows: List<CourtChatEvidence> = emptyList()
)

internal data class CasePage(
    val rows: List<CourtCase>,
    val nextOffset: Int?,
    val myReputation: Int = 100,
    val canVote: Boolean = true,
    val lockThreshold: Int = 10
)

internal data class CourtMember(val role: String, val name: String, val decision: String, val note: String)

internal data class CourtVote(
    val voterName: String, val vote: String, val reason: String, val createdAt: Long
)

internal data class CourtFinalVote(
    val reviewerName: String, val verdict: String, val banHours: Int, val note: String
)

internal data class CourtDiscussion(val userName: String, val body: String, val createdAt: Long)

internal data class TargetStats(
    val reputationScore: Int, val banCount: Int, val warnCount: Int, val muteCount: Int,
    val reportedCount: Int, val confirmedReportCount: Int
)

internal data class CaseDetail(
    val case: CourtCase, val members: List<CourtMember>, val awaitingAdmin: Boolean,
    val targetStats: TargetStats? = null,
    val canVote: Boolean = false, val cannotVoteReason: String = "",
    val votes: List<CourtVote> = emptyList(),
    val finalVotes: List<CourtFinalVote> = emptyList(),
    val discussions: List<CourtDiscussion> = emptyList(),
    val conflictSummary: String = "", val cannotFinalizeReason: String = "",
    val canStatement: Boolean = false, val isDefendant: Boolean = false,
    val canWithdraw: Boolean = false, val canFinalize: Boolean = false,
    val isSingleFinalizer: Boolean = false
)

private const val PAGE_SIZE = 20

internal fun normalizeCourtTime(raw: Long): Long = when {
    raw <= 0L -> 0L
    raw in 1..9_999_999_999L -> raw * 1000L
    else -> raw
}

internal fun courtCaseStatusLabel(status: String, verdict: String): String = when (status) {
    "open" -> "陪审投票中"
    "pending_review" -> "待终审"
    "withdrawn" -> "原告已撤诉"
    "closed" -> when (verdict) {
        "ban" -> "已结案 · 封禁"
        "keep" -> "已结案 · 无罪"
        else -> "已结案"
    }
    else -> status
}

internal fun courtFormatTime(raw: Long, full: Boolean = false): String {
    val millis = normalizeCourtTime(raw)
    if (millis <= 0L) return ""
    val pattern = if (full) "yyyy-MM-dd HH:mm" else "MM-dd HH:mm"
    return SimpleDateFormat(pattern, Locale.CHINA).format(Date(millis))
}

internal suspend fun OldAccess.courtCases(filter: CaseFilter, offset: Int): CasePage {
    val result = call("court.cases", JSONObject().put("status", filter.value)
        .put("limit", PAGE_SIZE).put("offset", offset))
    return parseCasePage(result, offset)
}

internal suspend fun OldAccess.courtDetail(id: Long): CaseDetail =
    parseCaseDetail(call("court.detail", JSONObject().put("case_id", id)), id)

internal suspend fun OldAccess.courtVote(caseId: Long, vote: String, reason: String): JSONObject =
    call("court.vote", JSONObject().put("case_id", caseId).put("vote", vote).put("reason", reason))

internal suspend fun OldAccess.courtStatement(caseId: Long, reason: String): JSONObject =
    call("court.statement", JSONObject().put("case_id", caseId).put("reason", reason))

internal suspend fun OldAccess.courtWithdraw(caseId: Long): JSONObject =
    call("court.withdraw", JSONObject().put("case_id", caseId))

internal suspend fun OldAccess.courtDiscuss(caseId: Long, body: String): JSONObject =
    call("court.discuss", JSONObject().put("case_id", caseId).put("body", body))

internal suspend fun OldAccess.courtFinalize(
    caseId: Long, verdict: String, banHours: Int, note: String
): JSONObject {
    val params = JSONObject().put("case_id", caseId).put("verdict", verdict).put("note", note)
    if (verdict == "ban") params.put("ban_hours", banHours)
    return call("court.finalize", params)
}

internal fun parseCasePage(data: JSONObject, offset: Int): CasePage {
    val count = data.optJSONArray("items")?.length() ?: error("未收到案件列表")
    val threshold = data.optInt("lock_threshold", 10)
    val reputation = data.optInt("my_reputation", 100)
    val canVote = data.optBoolean("can_vote", reputation > 95)
    val rows = data.rows("items").filter { it.optLong("id") > 0 }
        .map { it.toCourtCase(threshold) }.distinctBy { it.id }
    return CasePage(
        rows,
        if (count >= PAGE_SIZE && rows.isNotEmpty()) offset + count else null,
        myReputation = reputation,
        canVote = canVote,
        lockThreshold = threshold
    )
}

private fun JSONArray.longValues(): List<Long> =
    (0 until length()).mapNotNull { index ->
        when (val value = opt(index)) {
            is Number -> value.toLong().takeIf { it > 0L }
            is String -> value.trim().toLongOrNull()?.takeIf { it > 0L }
            else -> null
        }
    }

private fun JSONObject.toCourtCase(defaultThreshold: Int): CourtCase {
    // Missing visibility flags must never disclose a vote split or individual opinions.
    val blind = optBoolean("blind", true)
    val categoryKey = text("category")
    val category = text("category_label").ifBlank { reportCategoryLabel(categoryKey) }
    val evidenceRows = optJSONArray("report_evidence")?.longValues().orEmpty()
    val defenseRows = optJSONArray("defense_evidence")?.longValues().orEmpty()
    val chatRows = rows("chat_evidence").map { row ->
        CourtChatEvidence(
            chatTitle = row.text("chat_title").trim(),
            chatType = row.optInt("chat_type", 1),
            senderName = row.text("sender_name").ifBlank { "用户" },
            senderAvatar = row.text("sender_avatar"),
            type = row.optInt("type", 1),
            body = row.text("body"),
            mediaId = row.optLong("media_id", 0L),
            createdAt = normalizeCourtTime(row.optLong("created_at", 0L))
        )
    }
    return CourtCase(
        id = optLong("id"), status = text("status"), category = category,
        createdAt = normalizeCourtTime(optLong("created_at")),
        reporter = text("reporter_name").ifBlank { "原告" },
        defendant = text("defendant_name").ifBlank { "被告" },
        report = text("report_reason").trim(),
        defense = text("defense_reason").trim(),
        total = optInt("total_vote_count").coerceAtLeast(0),
        threshold = optInt("lock_threshold", defaultThreshold).takeIf { it > 0 } ?: 10,
        blind = blind,
        ban = optInt("ban_vote_count", -1).takeIf { !blind && it >= 0 },
        keep = optInt("keep_vote_count", -1).takeIf { !blind && it >= 0 },
        verdict = if (text("status") == "closed") text("verdict") else "",
        merged = optInt("merged_count", 1),
        chatEvidence = optInt("chat_evidence_count", chatRows.size),
        categoryKey = categoryKey,
        reporterId = optLong("reporter_id"),
        reporterAvatar = text("reporter_avatar"),
        defendantId = optLong("defendant_id"),
        defendantAvatar = text("defendant_avatar"),
        tempBanApplied = optBoolean("temp_ban_applied", false),
        banHours = optInt("ban_hours", 0),
        finalActorName = text("final_actor_name"),
        finalNote = text("final_note").trim(),
        closedAt = normalizeCourtTime(optLong("closed_at")),
        myVote = text("my_vote"),
        myVoteReason = text("my_vote_reason").trim(),
        reportEvidence = evidenceRows,
        defenseEvidence = defenseRows,
        chatEvidenceRows = chatRows
    )
}

internal fun parseCaseDetail(data: JSONObject, expectedId: Long): CaseDetail {
    val source = data.optJSONObject("case") ?: error("未收到案件详情")
    val case = source.toCourtCase(data.optInt("lock_threshold", 10))
    check(case.id == expectedId && case.id > 0) { "返回的案件编号不匹配" }
    val members = buildList {
        if (!case.blind) {
            for (vote in data.rows("votes")) {
                val opinion = when (vote.text("vote")) {
                    "ban" -> "支持封禁"
                    "keep" -> "保留观察"
                    else -> ""
                }
                add(CourtMember("陪审员", vote.text("voter_name"), opinion, vote.text("reason").trim()))
            }
            for (review in data.rows("final_votes")) {
                add(CourtMember("二审审核员", review.text("reviewer_name"), review.ruling(), review.text("note").trim()))
            }
        }
        if (case.status == "closed" && source.text("final_actor_name").isNotBlank()) {
            add(CourtMember("终审裁定人", source.text("final_actor_name"), source.ruling(), source.text("final_note").trim()))
        }
    }
    val stats = data.optJSONObject("target_stats")?.let { row ->
        TargetStats(
            reputationScore = row.optInt("reputation_score", 100),
            banCount = row.optInt("ban_count", 0),
            warnCount = row.optInt("warn_count", 0),
            muteCount = row.optInt("mute_count", 0),
            reportedCount = row.optInt("reported_count", 0),
            confirmedReportCount = row.optInt("confirmed_report_count", 0)
        )
    }
    val votes = if (case.blind) emptyList() else data.rows("votes").map { row ->
        CourtVote(
            voterName = row.text("voter_name").ifBlank { "陪审员" },
            vote = row.text("vote"),
            reason = row.text("reason").trim(),
            createdAt = normalizeCourtTime(row.optLong("created_at", 0L))
        )
    }
    val finalVotes = if (case.blind) emptyList() else data.rows("final_votes").map { row ->
        CourtFinalVote(
            reviewerName = row.text("reviewer_name").ifBlank { "审核员" },
            verdict = row.text("verdict"),
            banHours = row.optInt("ban_hours", 0),
            note = row.text("note").trim()
        )
    }
    val discussions = data.rows("discussions").map { row ->
        CourtDiscussion(
            userName = row.text("user_name").ifBlank { "用户" },
            body = row.text("body"),
            createdAt = normalizeCourtTime(row.optLong("created_at", 0L))
        )
    }
    return CaseDetail(
        case = case,
        members = members,
        awaitingAdmin = data.optBoolean("awaiting_super_admin"),
        targetStats = stats,
        canVote = data.optBoolean("can_vote", false),
        cannotVoteReason = data.text("cannot_vote_reason").trim(),
        votes = votes,
        finalVotes = finalVotes,
        discussions = discussions,
        conflictSummary = data.text("conflict_summary").trim(),
        cannotFinalizeReason = data.text("cannot_finalize_reason").trim(),
        canStatement = data.optBoolean("can_statement", false),
        isDefendant = data.optBoolean("is_defendant", false),
        canWithdraw = data.optBoolean("can_withdraw", false),
        canFinalize = data.optBoolean("can_finalize", false),
        isSingleFinalizer = data.optBoolean("is_single_finalizer", false)
    )
}

private fun JSONObject.ruling() = when (text("verdict")) {
    "ban" -> when (val hours = optInt("ban_hours", -1)) {
        -1 -> "封禁"
        0 -> "永久封禁"
        else -> "封禁 $hours 小时"
    }
    "keep" -> "无罪保留"
    else -> ""
}
