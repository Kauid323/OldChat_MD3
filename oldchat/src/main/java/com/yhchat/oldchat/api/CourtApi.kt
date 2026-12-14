package com.yhchat.oldchat.api

import org.json.JSONObject

internal enum class CaseFilter(val value: String, val label: String) {
    OPEN("open", "审理中"), PENDING("pending_review", "待终审"), CLOSED("closed", "已结案")
}

internal data class CourtCase(
    val id: Long, val status: String, val category: String, val createdAt: Long,
    val reporter: String, val defendant: String, val report: String, val defense: String,
    val total: Int, val threshold: Int, val blind: Boolean, val ban: Int?, val keep: Int?,
    val verdict: String, val merged: Int, val chatEvidence: Int
)

internal data class CasePage(val rows: List<CourtCase>, val nextOffset: Int?)
internal data class CourtMember(val role: String, val name: String, val decision: String, val note: String)
internal data class CaseDetail(val case: CourtCase, val members: List<CourtMember>, val awaitingAdmin: Boolean)

private const val PAGE_SIZE = 20

internal suspend fun OldAccess.courtCases(filter: CaseFilter, offset: Int): CasePage {
    val result = call("court.cases", JSONObject().put("status", filter.value)
        .put("limit", PAGE_SIZE).put("offset", offset))
    return parseCasePage(result, offset)
}

internal suspend fun OldAccess.courtDetail(id: Long): CaseDetail =
    parseCaseDetail(call("court.detail", JSONObject().put("case_id", id)), id)

internal fun parseCasePage(data: JSONObject, offset: Int): CasePage {
    val count = data.optJSONArray("items")?.length() ?: error("未收到案件列表")
    val threshold = data.optInt("lock_threshold", 10)
    val rows = data.rows("items").filter { it.optLong("id") > 0 }
        .map { it.toCourtCase(threshold) }.distinctBy { it.id }
    return CasePage(rows, if (count >= PAGE_SIZE && rows.isNotEmpty()) offset + count else null)
}

private fun JSONObject.toCourtCase(defaultThreshold: Int): CourtCase {
    // Missing visibility flags must never disclose a vote split or individual opinions.
    val blind = optBoolean("blind", true)
    val category = text("category_label").ifBlank {
        when (text("category")) {
            "porn" -> "色情低俗"
            "fraud" -> "诈骗或诱导转账"
            "abuse" -> "辱骂或骚扰"
            "spam" -> "广告或刷屏"
            "illegal" -> "违法违规"
            "privacy" -> "侵犯隐私"
            "minor" -> "涉及未成年人"
            "bot_abuse" -> "恶意脚本或外挂"
            else -> "其他"
        }
    }
    return CourtCase(
        id = optLong("id"), status = text("status"), category = category,
        createdAt = optLong("created_at"), reporter = text("reporter_name").ifBlank { "原告" },
        defendant = text("defendant_name").ifBlank { "被告" }, report = text("report_reason").trim(),
        defense = text("defense_reason").trim(), total = optInt("total_vote_count").coerceAtLeast(0),
        threshold = optInt("lock_threshold", defaultThreshold).takeIf { it > 0 } ?: 10,
        blind = blind, ban = optInt("ban_vote_count", -1).takeIf { !blind && it >= 0 },
        keep = optInt("keep_vote_count", -1).takeIf { !blind && it >= 0 },
        verdict = if (text("status") == "closed") text("verdict") else "",
        merged = optInt("merged_count", 1), chatEvidence = optInt("chat_evidence_count")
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
    return CaseDetail(case, members, data.optBoolean("awaiting_super_admin"))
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
