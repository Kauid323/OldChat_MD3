package com.yhchat.oldchat.cache

import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject

internal data class Asset(val file: File, val mime: String?)

/** Stable identity comes from media.getUrls, never from arbitrary parameters in a URL. */
internal class Resources(val store: LocalStore) {
    private val locks = Array(64) { Any() }
    private fun lock(key: String) = locks[key.hashCode().and(63)]
    private fun raw(url: String) = digest(url.toHttpUrl().newBuilder().fragment(null).build().toString())
    fun key(url: String): String {
        val raw = raw(url)
        return store.read("aliases/$raw")?.optString("key")?.takeIf { it.length == 64 } ?: raw
    }
    private fun file(key: String) = File(store.root, "assets/${key.take(2)}/$key")
    fun cachedLink(identity: String, now: Long): Pair<String, Long>? {
        val key = digest(identity)
        val link = store.read("links/$key") ?: return null
        val expires = link.optLong("expiry")
        val url = link.optString("url")
        if (url.isBlank() || (expires <= now && file(key).length() <= 0 && !downloadAvailable(key))) return null
        return url to expires
    }
    var downloadAvailable: (String) -> Boolean = { false }
    fun register(identity: String, url: String, expiry: Long) {
        val key = digest(identity)
        val raw = raw(url)
        store.save("aliases/$raw", JSONObject().put("key", key))
        store.save("links/$key", JSONObject().put("url", url).put("expiry", expiry))
    }
    fun seed(identity: String, source: File, mime: String) {
        val key = digest(identity)
        synchronized(lock(key)) {
            if (file(key).length() == 0L && source.length() > 0) {
                file(key).replaceAtomically { temp -> source.inputStream().use { input -> temp.outputStream().use { input.copyTo(it) } } }
                store.save("types/$key", JSONObject().put("mime", mime))
            }
        }
    }

    fun obtain(url: String, fetch: (File) -> String?): Asset {
        val key = key(url)
        val target = file(key)
        return synchronized(lock(key)) {
            if (target.length() > 0) return@synchronized Asset(target, store.read("types/$key")?.optString("mime"))
            var mime: String? = null
            target.replaceAtomically { temp ->
                mime = fetch(temp)
                if (temp.length() == 0L) throw IOException("资源为空")
            }
            store.save("types/$key", JSONObject().put("mime", mime))
            Asset(target, mime)
        }
    }

    fun load(url: String): Asset = obtain(url) { temp ->
        val remote = url.toHttpUrl()
        val connection = URL(remote.toString()).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 15_000
            connection.readTimeout = 30_000
            if (remote.host == "jwznb.com" || remote.host.endsWith(".jwznb.com")) {
                connection.setRequestProperty("Referer", "https://myapp.jwznb.com")
            }
            if (connection.responseCode != 200) throw IOException("资源不可用 (${connection.responseCode})")
            val length = connection.contentLengthLong
            val count = connection.inputStream.use { input -> temp.outputStream().use { input.copyTo(it) } }
            if (length >= 0 && count != length) throw IOException("资源下载不完整")
            connection.contentType?.substringBefore(';')
        } finally { connection.disconnect() }
    }
}

internal object MediaCache {
    @Volatile var active: Resources? = null
    fun current() = active ?: throw IOException("请先登录旧聊")
    fun load(url: String) = current().load(url)
}
