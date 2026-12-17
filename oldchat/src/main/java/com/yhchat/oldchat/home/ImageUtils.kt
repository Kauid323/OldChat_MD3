package com.yhchat.oldchat.home

import android.content.Context
import coil.ImageLoader
import coil.decode.GifDecoder
import coil.decode.ImageDecoderDecoder
import coil.decode.SvgDecoder
import coil.request.ImageRequest
import com.yhchat.oldchat.cache.MediaCache
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okio.buffer
import okio.source

/**
 * 图片加载工具类
 * 支持多种图片格式包括 GIF、AVIF、WEBP、SVG 等
 */
object ImageUtils {
    private const val CACHE_CATEGORY_HEADER = "X-Oldchat-Cache-Category"

    internal fun install(context: Context) {
        coil.Coil.setImageLoader(createImageLoader(context.applicationContext))
    }
    /** 独立长图导出时等待所有图片请求结束，并关闭淡入和硬件位图。 */
    interface ImageExportContext {
        val imageExportListener: ImageRequest.Listener
    }

    private fun isDataSaverEnabled(context: Context): Boolean {
        if (context is ImageExportContext) return false
        val prefs = context.getSharedPreferences("display_settings", Context.MODE_PRIVATE)
        return prefs.getBoolean("data_saver", false)
    }

    /**
     * 这个 URL 是不是本站图床的、需要带 Referer 才能取到图。
     *
     * 按域名后缀判断，不用 contains("chat-img.jwznb.com")：
     * 图床有多套域名并存（chat-img、chat-img3、以后可能还有别的），
     * 写死某一个的话，其余几套就漏了 —— 曾经就是这样，走 chat-img3 的
     * 一部分用户头像一直加载不出来，因为 chat-img3.jwznb.com 里
     * 并不包含 chat-img.jwznb.com 这个子串。
     */
    internal fun needsReferer(url: String): Boolean {
        if (url.isBlank()) return false
        val host = runCatching { java.net.URI(url).host }.getOrNull() ?: return false
        return host.equals("jwznb.com", ignoreCase = true) ||
            host.endsWith(".jwznb.com", ignoreCase = true)
    }

    /**
     * 创建支持多格式的ImageLoader
     */
    fun createImageLoader(context: Context): ImageLoader {
        val resources = MediaCache.active
        return ImageLoader.Builder(context)
            .diskCache(null)
            .components {
                if (android.os.Build.VERSION.SDK_INT >= 28) {
                    add(ImageDecoderDecoder.Factory())
                } else {
                    add(GifDecoder.Factory())
                }
                add(SvgDecoder.Factory())
            }
            .okHttpClient {
                okhttp3.OkHttpClient.Builder()
                    .addInterceptor { chain ->
                        val category = chain.request().header(CACHE_CATEGORY_HEADER)
                        val request = chain.request().newBuilder().removeHeader(CACHE_CATEGORY_HEADER).build()
                        if (resources == null || MediaCache.active !== resources) throw java.io.IOException("旧聊账号已切换")
                        if (category in setOf("images", "avatars", "stickers")) {
                            try { resources.noteUsage(request.url.toString(), checkNotNull(category)) }
                            catch (_: java.io.IOException) { }
                        }
                        val asset = resources.load(request.url.toString())
                        val body = object : okhttp3.ResponseBody() {
                            private val stream = asset.file.source().buffer()
                            override fun contentType() = asset.mime?.toMediaTypeOrNull()
                            override fun contentLength() = asset.file.length()
                            override fun source() = stream
                        }
                        okhttp3.Response.Builder().request(request).protocol(okhttp3.Protocol.HTTP_1_1)
                            .code(200).message("OK").body(body).build()
                    }
                    .build()
            }
            .build()
    }

    /**
     * 创建表情图片请求
     * 包含必要的referer头和格式支持
     */
    fun createStickerImageRequest(
        context: Context,
        url: String,
        enableHardware: Boolean = true
    ): ImageRequest {
        if (isDataSaverEnabled(context)) {
            return ImageRequest.Builder(context)
                .data(null)
                .build()
        }
        val builder = ImageRequest.Builder(context)
            .data(url)
            .setHeader(CACHE_CATEGORY_HEADER, "stickers")
            .allowHardware(enableHardware && context !is ImageExportContext)
            .crossfade(context !is ImageExportContext)
            .listener((context as? ImageExportContext)?.imageExportListener)

        // 为相关域名添加Referer头
        if (needsReferer(url)) {
            builder.setHeader("Referer", "https://myapp.jwznb.com")
            builder.setHeader("User-Agent", "Mozilla/5.0 (Linux; Android 10; Mobile) AppleWebKit/537.36")
        }

        return builder.build()
    }

    /**
     * 创建普通图片请求
     * 支持多种图片格式：jpg, jpeg, png, gif, webp, avif, svg
     */
    fun createImageRequest(
        context: Context,
        url: String,
        enableHardware: Boolean = true
    ): ImageRequest {
        if (isDataSaverEnabled(context)) {
            return ImageRequest.Builder(context)
                .data(null)
                .build()
        }
        val builder = ImageRequest.Builder(context)
            .data(url)
            .setHeader(CACHE_CATEGORY_HEADER, "images")
            .allowHardware(enableHardware && context !is ImageExportContext)
            .crossfade(context !is ImageExportContext)
            .listener((context as? ImageExportContext)?.imageExportListener)

        // 为相关域名添加Referer头
        if (needsReferer(url)) {
            builder.setHeader("Referer", "https://myapp.jwznb.com")
            builder.setHeader("User-Agent", "Mozilla/5.0 (Linux; Android 10; Mobile) AppleWebKit/537.36")
        }

        return builder.build()
    }

    /**
     * 创建头像图片请求
     * 支持多种图片格式，包含referer头
     */
    fun createAvatarImageRequest(
        context: Context,
        url: String,
        enableHardware: Boolean = true
    ): ImageRequest {
        if (isDataSaverEnabled(context)) {
            return ImageRequest.Builder(context)
                .data(null)
                .build()
        }
        val builder = ImageRequest.Builder(context)
            .data(url)
            .setHeader(CACHE_CATEGORY_HEADER, "avatars")
            .allowHardware(enableHardware && context !is ImageExportContext)
            .crossfade(context !is ImageExportContext)
            .listener((context as? ImageExportContext)?.imageExportListener)

        // 为相关域名添加Referer头
        if (needsReferer(url)) {
            builder.setHeader("Referer", "https://myapp.jwznb.com")
            builder.setHeader("User-Agent", "Mozilla/5.0 (Linux; Android 10; Mobile) AppleWebKit/537.36")
        }

        return builder.build()
    }
}
