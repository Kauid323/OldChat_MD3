package com.yhchat.oldchat.api

import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import org.json.JSONObject

/** Owned by the signed-in home, so a change of account also drops the case lists. */
internal class CourtStore(internal val access: OldAccess) {
    val lists = CaseFilter.entries.associateWith { CaseList(it, access) }
    private val details = LinkedHashMap<Long, CaseDetail>()
    private var categories: List<ReportCategory>? = null

    suspend fun detail(id: Long, refresh: Boolean): CaseDetail {
        if (refresh) details.remove(id) else details[id]?.let { return it }
        val result = access.courtDetail(id)
        val destination = when (result.case.status) {
            "withdrawn" -> CaseFilter.CLOSED
            else -> CaseFilter.entries.find { it.value == result.case.status }
        }
        if (destination != null) {
            lists.forEach { (filter, list) -> list.reconcile(result.case, filter == destination) }
        }
        details[id] = result
        if (details.size > 20) details.remove(details.keys.first())
        return result
    }

    suspend fun refresh(filter: CaseFilter) {
        details.clear()
        lists.getValue(filter).load(0)
    }

    suspend fun reportCategories(): List<ReportCategory> {
        categories?.let { return it }
        val loaded = access.reportCategories()
        categories = loaded
        return loaded
    }

    suspend fun uploadEvidence(uris: List<Uri>, onProgress: (Int, Int) -> Unit): List<Long> {
        val result = ArrayList<Long>(uris.size)
        uris.forEachIndexed { index, uri ->
            onProgress(index + 1, uris.size)
            val id = access.upload(uri).toLongOrNull()?.takeIf { it > 0L }
                ?: error("截图上传失败")
            result += id
        }
        return result
    }

    suspend fun submitReport(
        targetType: String, targetId: Long, chatId: Long, category: String, reason: String,
        screenshotIds: List<Long>, submitToCourt: Boolean, messageSeqs: List<Long> = emptyList()
    ): JSONObject = access.submitReport(targetType, targetId, chatId, category, reason,
        screenshotIds, submitToCourt, messageSeqs)

    suspend fun vote(caseId: Long, vote: String, reason: String): JSONObject =
        access.courtVote(caseId, vote, reason)

    suspend fun statement(caseId: Long, reason: String): JSONObject =
        access.courtStatement(caseId, reason)

    suspend fun withdraw(caseId: Long): JSONObject = access.courtWithdraw(caseId)

    suspend fun discuss(caseId: Long, body: String): JSONObject = access.courtDiscuss(caseId, body)

    suspend fun finalizeCase(caseId: Long, verdict: String, banHours: Int, note: String): JSONObject =
        access.courtFinalize(caseId, verdict, banHours, note)
}

internal class CaseList(private val filter: CaseFilter, private val access: OldAccess) {
    var page by mutableStateOf<CasePage?>(null)
        private set
    var loading by mutableStateOf(false)
        private set
    var failure by mutableStateOf<String?>(null)
        private set
    var failedOffset = 0
        private set

    internal fun reconcile(updated: CourtCase, shouldContain: Boolean) {
        val current = page ?: return
        val present = current.rows.any { it.id == updated.id }
        val rows = when {
            !present && !shouldContain -> return
            !shouldContain -> current.rows.filterNot { it.id == updated.id }
            present -> current.rows.map { if (it.id == updated.id) updated else it }
            else -> listOf(updated) + current.rows
        }
        val delta = rows.size - current.rows.size
        page = current.copy(
            rows = rows,
            nextOffset = current.nextOffset?.let { (it + delta).coerceAtLeast(0) }
        )
    }

    suspend fun load(offset: Int) {
        if (loading) return
        loading = true
        failure = null
        try {
            val incoming = access.courtCases(filter, offset)
            page = if (offset == 0) incoming else {
                val current = page
                val previousRows = current?.rows.orEmpty()
                val combined = (previousRows + incoming.rows).distinctBy { it.id }
                CasePage(
                    rows = combined,
                    nextOffset = incoming.nextOffset.takeIf { combined.size > previousRows.size },
                    myReputation = incoming.myReputation,
                    canVote = incoming.canVote,
                    lockThreshold = incoming.lockThreshold
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failedOffset = offset
            failure = e.message ?: "案件加载失败"
        } finally {
            loading = false
        }
    }
}
