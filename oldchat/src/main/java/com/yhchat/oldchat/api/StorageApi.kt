package com.yhchat.oldchat.api

import com.yhchat.oldchat.cache.StorageManagement

enum class StorageCategory { MESSAGES, IMAGES, AVATARS, DIALOGS, STICKERS, OTHER }

data class StorageUsage(val bytes: Long, val files: Int)

/** Images may be shared by several conversations. Their physical bytes count
 * only once in categories/totalBytes, but appear in every referencing chat. */
data class ConversationStorage(
    val chatId: Long,
    val name: String,
    val messageCount: Int,
    val messages: StorageUsage,
    val images: StorageUsage
)

/** Retained bytes include sync/read state, recall/edit patches, saved stickers,
 * resource attribution, pending writes and all unrecognised account files.
 * Byte counts measure file lengths, not filesystem allocation overhead. */
data class StorageSnapshot(
    val categories: Map<StorageCategory, StorageUsage>,
    val conversations: List<ConversationStorage>,
    val retainedBytes: Long = 0L
) {
    val totalBytes: Long get() = categories.values.sumOf { it.bytes } + retainedBytes
}

data class StorageClearResult(val freedBytes: Long, val failedFiles: Int)

suspend fun OldAccess.storageSnapshot(): StorageSnapshot = run { _, session ->
    StorageManagement(session.cache).snapshot()
}

/** Local, recoverable cache only. Chat-scoped clearing is supported for messages
 * and images. The caller should clear Coil memoryCache after completion. */
suspend fun OldAccess.clearStorage(category: StorageCategory, chatId: Long? = null): StorageClearResult = run { _, session ->
    require(chatId == null || chatId > 0) { "会话编号无效" }
    require(chatId == null || category == StorageCategory.MESSAGES || category == StorageCategory.IMAGES) { "此分类不支持逐会话清理" }
    StorageManagement(session.cache).clear(category, chatId).also {
        if (category == StorageCategory.OTHER) session.friendSnapshot = null
    }
}
