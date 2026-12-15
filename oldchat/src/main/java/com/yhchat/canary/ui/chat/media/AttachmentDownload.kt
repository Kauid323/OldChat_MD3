package com.yhchat.canary.ui.chat.media

import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.webkit.MimeTypeMap
import com.yhchat.oldchat.cache.MediaCache
import com.yhchat.oldchat.cache.Resources
import kotlinx.coroutines.delay
import org.json.JSONObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal sealed interface DownloadState {
    data object Idle : DownloadState
    data class Downloading(val progress: Float?) : DownloadState
    data class Completed(val uri: Uri, val mime: String) : DownloadState
    data object Error : DownloadState
    data object Cancelled : DownloadState
}

/** The OS owns the transfer, so recycling a message row only stops observing it. */
internal class AttachmentDownload(private val context: Context) {
    private val manager get() = checkNotNull(context.getSystemService(DownloadManager::class.java))

    private fun existing(resources: Resources, key: String): Long? {
        val id = resources.store.read("downloads/$key")?.optLong("id") ?: return null
        val state = runCatching { status(id) }.getOrNull()
        if (state is DownloadState.Downloading) return id
        if (state is DownloadState.Completed && runCatching {
                context.contentResolver.openFileDescriptor(state.uri, "r")?.use { true } == true
            }.getOrDefault(false)) return id
        resources.store.remove("downloads/$key")
        return null
    }

    fun available(resources: Resources, key: String) = synchronized(resources) { existing(resources, key) != null }

    fun completed(resources: Resources, key: String): Boolean = synchronized(resources) {
        val id = existing(resources, key) ?: return@synchronized false
        status(id) is DownloadState.Completed
    }

    suspend fun existing(url: String): Long? = withContext(Dispatchers.IO) {
        val resources = MediaCache.current()
        synchronized(resources) { existing(resources, resources.key(url)) }
    }

    suspend fun start(url: String, fileName: String): Long = withContext(Dispatchers.IO) {
        val resources = MediaCache.current()
        val key = resources.key(url)
        synchronized(resources) {
            existing(resources, key) ?: enqueue(url, fileName).also { id ->
                resources.store.save("downloads/$key", JSONObject().put("id", id))
            }
        }
    }

    suspend fun openOrDownload(url: String, fileName: String) {
        val resources = MediaCache.current()
        val id = start(url, fileName)
        while (resources === MediaCache.active) {
            when (val state = query(id)) {
                is DownloadState.Completed -> { if (resources === MediaCache.active) open(state); return }
                is DownloadState.Downloading -> delay(600L)
                else -> error("文件下载失败")
            }
        }
    }

    private fun enqueue(url: String, fileName: String): Long {
        val name = fileName.substringAfterLast('/').substringAfterLast('\\')
            .filterNot(Char::isISOControl).trim().trimStart('.').ifBlank { "文件" }
        val request = DownloadManager.Request(Uri.parse(url))
            .setTitle(name)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
            ?.let { request.setMimeType(it) }
        val path = "OldChat/${System.currentTimeMillis()}_$name"
        if (Build.VERSION.SDK_INT >= 29) {
            request.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, path)
        } else {
            request.setDestinationInExternalFilesDir(context, Environment.DIRECTORY_DOWNLOADS, path)
        }
        return manager.enqueue(request).also { check(it > 0) }
    }

    suspend fun cancel(id: Long) = withContext(Dispatchers.IO) { manager.remove(id) }

    suspend fun query(id: Long): DownloadState = withContext(Dispatchers.IO) { status(id) }

    private fun status(id: Long): DownloadState =
        manager.query(DownloadManager.Query().setFilterById(id))?.use { cursor ->
            if (!cursor.moveToFirst()) return@use DownloadState.Error
            fun value(column: String) = cursor.getLong(cursor.getColumnIndexOrThrow(column))
            when (value(DownloadManager.COLUMN_STATUS).toInt()) {
                DownloadManager.STATUS_SUCCESSFUL -> {
                    val uri = manager.getUriForDownloadedFile(id) ?: return@use DownloadState.Error
                    DownloadState.Completed(uri, manager.getMimeTypeForDownloadedFile(id) ?: "*/*")
                }
                DownloadManager.STATUS_FAILED -> DownloadState.Error
                else -> {
                    val total = value(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)
                    val done = value(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
                    DownloadState.Downloading(if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else null)
                }
            }
        } ?: DownloadState.Error

    suspend fun open(file: DownloadState.Completed) {
        withContext(Dispatchers.IO) {
            checkNotNull(context.contentResolver.openFileDescriptor(file.uri, "r")).close()
        }
        context.startActivity(Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(file.uri, file.mime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        })
    }
}
