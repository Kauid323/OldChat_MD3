package com.yhchat.oldchat.api

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException

/** Owned by the signed-in home, so a change of account also drops the case lists. */
internal class CourtStore(private val access: OldAccess) {
    val lists = CaseFilter.entries.associateWith { CaseList(it, access) }
    private val details = LinkedHashMap<Long, CaseDetail>()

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
        page = CasePage(rows, current.nextOffset?.let { (it + delta).coerceAtLeast(0) })
    }

    suspend fun load(offset: Int) {
        if (loading) return
        loading = true
        failure = null
        try {
            val incoming = access.courtCases(filter, offset)
            page = if (offset == 0) incoming else {
                val current = page?.rows.orEmpty()
                val combined = (current + incoming.rows).distinctBy { it.id }
                CasePage(combined, incoming.nextOffset.takeIf { combined.size > current.size })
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
