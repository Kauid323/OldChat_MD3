package com.yhchat.canary.messaging

import android.content.Context
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Environment
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import com.yhchat.oldchat.api.MediaKind
import com.yhchat.oldchat.api.Upload
import java.io.File

/** Operates only on the private snapshot, never on the picked photo itself. */
internal fun prepareMomentPhoto(file: File, image: Upload): Upload {
    val bytes = file.length()
    val keep = image.mime == "image/gif" || bytes <= 512000 ||
        (image.mime in setOf("image/png", "image/webp") && bytes <= 2097152)
    if (!keep) {
        val longest = maxOf(image.width, image.height)
        val options = BitmapFactory.Options().apply {
            while (longest / inSampleSize.coerceAtLeast(1) >= 3200) inSampleSize = inSampleSize.coerceAtLeast(1) * 2
        }
        val bitmap = BitmapFactory.decodeFile(file.path, options) ?: error("无法解码图片")
        try {
            val scale = minOf(1.0, 1600.0 / maxOf(bitmap.width, bitmap.height))
            val scaled = android.graphics.Bitmap.createScaledBitmap(bitmap,
                (bitmap.width * scale).toInt().coerceAtLeast(1), (bitmap.height * scale).toInt().coerceAtLeast(1), true)
            try {
                val exif = runCatching { android.media.ExifInterface(file.path).getAttributeInt("Orientation", 1) }.getOrDefault(1)
                val output = java.io.ByteArrayOutputStream()
                if (scaled.compress(android.graphics.Bitmap.CompressFormat.JPEG, 86, output) && output.size() < bytes) {
                    file.writeBytes(output.toByteArray())
                    if (exif in 2..8) android.media.ExifInterface(file.path).apply {
                        setAttribute("Orientation", exif.toString())
                        saveAttributes()
                    }
                    require(file.length() <= 5242880) { "压缩后图片仍超过 5 MB" }
                    return image.copy(name = "img_${System.currentTimeMillis()}.jpg", mime = "image/jpeg",
                        width = scaled.width, height = scaled.height)
                }
            } finally { if (scaled !== bitmap) scaled.recycle() }
        } finally { bitmap.recycle() }
    }
    require(bytes <= 5242880) { "图片超过 5 MB" }
    return image
}

/** Snapshot picker content once, so the bytes hashed and uploaded are identical even for cloud documents. */
internal fun withUploadFile(
    context: Context, uri: Uri, kind: AttachmentKind, checkActive: () -> Unit,
    maxBytes: Long = Long.MAX_VALUE,
    send: (File, Upload) -> Unit
) {
    val resolver = context.contentResolver
    val media = when (kind) {
        AttachmentKind.FILE -> MediaKind.FILE
        AttachmentKind.IMAGE -> MediaKind.IMAGE
        AttachmentKind.VOICE -> MediaKind.VOICE
        AttachmentKind.VIDEO -> MediaKind.VIDEO
    }
    val recording = if (uri.scheme == "file" && kind == AttachmentKind.VOICE) {
        val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_MUSIC), "voice").canonicalFile
        File(requireNotNull(uri.path)).canonicalFile.also {
            require(it.parentFile == dir && it.name.matches(Regex("voice_[0-9]+\\.m4a"))) { "无效的录音文件" }
        }
    } else null
    require(recording != null || uri.scheme == "content") { "请选择可读取的附件" }
    val name = recording?.name ?: runCatching {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }.getOrNull()?.takeIf { it.isNotBlank() } ?: "attachment"
    val mime = if (recording != null) "audio/mp4" else resolver.getType(uri)?.takeIf { it.isNotBlank() }
        ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
        ?: "application/octet-stream"
    val file = recording ?: File.createTempFile("attachment-", ".tmp", context.cacheDir)
    try {
        if (recording == null) {
            val source = resolver.openInputStream(uri) ?: error("无法读取附件")
            source.use { input ->
                file.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var copied = 0L
                    while (true) {
                        checkActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        require(copied <= maxBytes - count) { "附件超过大小限制（视频最多 25 MB）" }
                        output.write(buffer, 0, count)
                        copied += count
                    }
                }
            }
        }
        checkActive()
        require(file.length() in 1..maxBytes) { "附件为空或超过大小限制" }
        val upload = Upload(media, name, mime)
        val info = when (kind) {
            AttachmentKind.FILE -> upload
            AttachmentKind.IMAGE -> {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(file.path, bounds)
                check(bounds.outWidth > 0 && bounds.outHeight > 0) { "无法读取图片，请改用文件发送" }
                upload.copy(width = bounds.outWidth, height = bounds.outHeight, mime = bounds.outMimeType ?: mime)
            }
            AttachmentKind.VOICE, AttachmentKind.VIDEO -> {
                val reader = MediaMetadataRetriever()
                try {
                    reader.setDataSource(file.path)
                    val duration = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                    check(duration > 0) { "无法读取媒体时长，请改用文件发送" }
                    val width = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                    val height = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
                    val rotation = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                    val rotated = kind == AttachmentKind.VIDEO && (rotation % 180 != 0)
                    upload.copy(durationMs = duration,
                        width = if (rotated) height else width, height = if (rotated) width else height,
                        mime = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE)?.takeIf { it.isNotBlank() } ?: mime)
                } finally {
                    reader.release()
                }
            }
        }
        send(file, info)
    } finally {
        // Picker originals always stay behind their content URI. The only other input
        // is the app's own validated voice_<timestamp>.m4a recording above.
        file.delete()
    }
}

/** A small local JPEG cover; the picker original is never changed. */
internal fun withMomentVideoThumbnail(source: File, send: (File?, Upload?) -> Unit) {
    val target = File.createTempFile("moment-cover-", ".jpg", source.parentFile)
    val reader = MediaMetadataRetriever()
    var frame: android.graphics.Bitmap? = null
    try {
        val cover = try {
            frame = try {
                reader.setDataSource(source.path)
                if (android.os.Build.VERSION.SDK_INT >= 27) {
                    val width = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 640
                    val height = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 360
                    val scale = minOf(1.0, 640.0 / maxOf(width, height).coerceAtLeast(1))
                    reader.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                        (width * scale).toInt().coerceAtLeast(1), (height * scale).toInt().coerceAtLeast(1))
                } else reader.frameAtTime
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { null }
            val preview = frame
            if (preview == null) null
            else {
                val scale = minOf(1.0, 640.0 / maxOf(preview.width, preview.height))
                val small = android.graphics.Bitmap.createScaledBitmap(preview,
                    (preview.width * scale).toInt().coerceAtLeast(1), (preview.height * scale).toInt().coerceAtLeast(1), true)
                try {
                    target.outputStream().use { check(small.compress(android.graphics.Bitmap.CompressFormat.JPEG, 82, it)) { "视频封面生成失败" } }
                    Upload(MediaKind.IMAGE, "moment-cover.jpg", "image/jpeg", small.width, small.height)
                } finally { if (small !== preview) small.recycle() }
            }
        } finally { frame?.recycle(); runCatching { reader.release() } }
        send(if (cover == null) null else target, cover)
    } finally {
        target.delete()
    }
}
