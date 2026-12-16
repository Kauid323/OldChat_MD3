package com.yhchat.oldchat.miniapp

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal data class MiniCanvasImage(val bitmap: Bitmap, val originalWidth: Int, val originalHeight: Int)

/** Per-mounted-node bounded bitmap cache. Only host-validated sources can reach a decoder. */
internal class MiniCanvasAssets(private val context: Context, private val node: MiniNode, private val changed: () -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val limit = Semaphore(2)
    private val pending = HashSet<String>()
    private val failed = LinkedHashSet<String>()
    private var frameSources = emptySet<String>()
    @Volatile private var maxImagePixels = 4 * 1024 * 1024
    @Volatile private var closed = false
    private val images = object : LruCache<String, MiniCanvasImage>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: MiniCanvasImage) = value.bitmap.allocationByteCount
        // An evicted bitmap can still be referenced by the current render; let Android collect it.
    }

    fun setFrameSources(sources: List<String>) {
        val wanted = sources.filter { it.isNotEmpty() && it.length <= 4096 }.take(64).toSet()
        if (wanted == frameSources) return
        frameSources = wanted
        val pixels = (20 * 1024 * 1024 / 4 / wanted.size.coerceAtLeast(1)).coerceAtMost(4 * 1024 * 1024)
        if (pixels < maxImagePixels) {
            // Budget the whole frame, so several large images cannot evict/reload each other forever.
            images.evictAll()
            failed.clear()
        }
        maxImagePixels = pixels
    }

    fun get(source: String, forFrame: Boolean = false): MiniCanvasImage? {
        if (closed || source.isEmpty() || source.length > 4096) return null
        if (forFrame && source !in frameSources) return null
        images.get(source)?.let { return it }
        if (Looper.myLooper() == Looper.getMainLooper()) request(source) else main.post { request(source) }
        return null
    }

    private fun request(source: String) {
        if (closed || source in pending || source in failed || images.get(source) != null) return
        if (pending.size >= 64) return
        pending.add(source)
        scope.launch {
            var completed = false
            try {
                val image = limit.withPermit { load(source) }
                if (closed) return@launch
                if (image == null) markFailed(source)
                else if (image.bitmap.allocationByteCount <= maxImagePixels * 4) images.put(source, image)
                completed = true
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { if (!closed) { markFailed(source); completed = true } }
            finally {
                pending.remove(source)
                // Image arrival needs a fresh Lua draw as image_size() may have returned zero.
                if (completed && !closed) changed()
            }
        }
    }

    private fun markFailed(source: String) {
        if (failed.size >= 256) failed.remove(failed.first())
        failed.add(source)
    }

    @Suppress("UNCHECKED_CAST")
    private suspend fun load(source: String): MiniCanvasImage? {
        val asyncResolver = node.props["_resolveCanvasSource"] as? (suspend (String) -> String)
        val resolver = node.props["_resolveSource"] as? ((String) -> String)
        val resolved = when {
            asyncResolver != null -> asyncResolver(source)
            resolver != null -> resolver(source)
            source.startsWith("https://") || source.startsWith("http://") -> source
            else -> return null
        }
        return withContext(Dispatchers.IO) {
            val uri = Uri.parse(resolved)
            val bytes = when (uri.scheme?.lowercase()) {
                "https", "http" -> download(resolved)
                "file" -> {
                    require((asyncResolver != null || resolver != null) && uri.authority.isNullOrEmpty())
                    val file = File(requireNotNull(uri.path))
                    require(file.isFile && file.length() <= MAX_SOURCE_BYTES)
                    file.inputStream().use(::boundedBytes)
                }
                "content" -> {
                    require(asyncResolver != null || resolver != null)
                    requireNotNull(context.contentResolver.openInputStream(uri)).use(::boundedBytes)
                }
                else -> return@withContext null
            }
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@withContext null
            var sample = 1
            while ((bounds.outWidth.toLong() + sample - 1) / sample > 4096 ||
                (bounds.outHeight.toLong() + sample - 1) / sample > 4096 ||
                (bounds.outWidth / sample + 1).toLong() * (bounds.outHeight / sample + 1) > maxImagePixels) sample *= 2
            currentCoroutineContext().ensureActive()
            val bitmap = try {
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply {
                    inSampleSize = sample
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                })
            } catch (_: OutOfMemoryError) { null } ?: return@withContext null
            MiniCanvasImage(bitmap, bounds.outWidth, bounds.outHeight)
        }
    }

    private suspend fun download(url: String): ByteArray = suspendCancellableCoroutine { continuation ->
        val call = client.newCall(Request.Builder().url(url).build())
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(e)
            }
            override fun onResponse(call: Call, response: Response) {
                try {
                    val bytes = response.use {
                        require(it.isSuccessful) { "图片加载失败" }
                        val body = requireNotNull(it.body)
                        require(body.contentLength() <= MAX_SOURCE_BYTES)
                        body.byteStream().use(::boundedBytes)
                    }
                    if (continuation.isActive) continuation.resume(bytes)
                } catch (error: Exception) {
                    if (continuation.isActive) continuation.resumeWithException(error)
                }
            }
        })
    }

    fun close() {
        closed = true
        scope.cancel()
        images.evictAll()
        pending.clear()
        failed.clear()
    }

    companion object {
        private const val MAX_SOURCE_BYTES = 16L * 1024 * 1024
        private val client = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS).callTimeout(30, TimeUnit.SECONDS).build()

        private fun boundedBytes(input: InputStream): ByteArray {
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            var total = 0L
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                total += count
                require(total <= MAX_SOURCE_BYTES) { "画布图片超过16MiB" }
                output.write(buffer, 0, count)
            }
            return output.toByteArray()
        }
    }
}

/** Called from the Lua worker; loading is asynchronous and a completed image requests redraw. */
internal fun miniCanvasImageSize(node: MiniNode, source: String): List<Int> {
    val image = (node.props["_canvasAssets"] as? MiniCanvasAssets)?.get(source)
    return listOf(image?.originalWidth ?: 0, image?.originalHeight ?: 0)
}
