package com.yhchat.oldchat.api

import org.json.JSONArray
import org.json.JSONObject

internal data class ReportCategory(val key: String, val label: String)

internal val defaultReportCategories = listOf(
    ReportCategory("porn", "色情低俗"),
    ReportCategory("fraud", "诈骗 / 诱导转账"),
    ReportCategory("abuse", "辱骂 / 骚扰 / 人身攻击"),
    ReportCategory("spam", "垃圾广告 / 刷屏"),
    ReportCategory("illegal", "违法违规 / 暴力"),
    ReportCategory("privacy", "侵犯隐私 / 盗用"),
    ReportCategory("minor", "涉及未成年人"),
    ReportCategory("bot_abuse", "恶意脚本 / 外挂"),
    ReportCategory("other", "其他")
)

internal fun reportCategoryLabel(key: String): String =
    defaultReportCategories.firstOrNull { it.key == key }?.label ?: key

internal suspend fun OldAccess.reportCategories(): List<ReportCategory> {
    val result = call("report.categories", JSONObject())
    val parsed = result.rows("categories").mapNotNull { row ->
        val key = row.text("key").trim()
        if (key.isEmpty()) return@mapNotNull null
        val label = row.text("label").trim().ifBlank { reportCategoryLabel(key) }
        ReportCategory(key, label)
    }.distinctBy { it.key }
    return parsed.ifEmpty { defaultReportCategories }
}

internal suspend fun OldAccess.submitReport(
    targetType: String,
    targetId: Long,
    chatId: Long,
    category: String,
    reason: String,
    screenshotIds: List<Long>,
    submitToCourt: Boolean,
    messageSeqs: List<Long> = emptyList()
): JSONObject {
    val safeReason = reason.trim().let { if (submitToCourt) it else it.take(300) }
    val screenshots = JSONArray().also { array -> screenshotIds.forEach { array.put(it) } }
    val params = JSONObject()
        .put("target_type", targetType)
        .put("target_id", targetId)
        .put("chat_id", chatId)
        .put("category", category)
        .put("reason", safeReason)
        .put("screenshots", screenshots)
        .put("submit_to_court", submitToCourt)
    if (messageSeqs.isNotEmpty()) {
        params.put("message_seqs", JSONArray().also { array -> messageSeqs.forEach { array.put(it) } })
    }
    return call("report.submit", params)
}
