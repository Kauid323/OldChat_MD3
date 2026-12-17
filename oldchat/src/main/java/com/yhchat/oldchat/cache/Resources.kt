package com.yhchat.oldchat.cache

import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONArray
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
        return store.read("aliases/$raw")?.optString("key")?.takeIf { it.matches(Regex("[0-9a-f]{64}")) } ?: raw
    }
    private fun file(key: String): File {
        require(key.matches(Regex("[0-9a-f]{64}")))
        return store.checkedFile("assets/${key.take(2)}/$key")
    }

    /** Additive attribution: a physical file may be used in several conversations.
     * Kept separately from image bytes so clearing history does not lose ownership. */
    fun noteUsage(url: String, kind: String, chatId: Long? = null) {
        noteKeyUsage(key(url), kind, chatId)
    }

    internal fun noteKeyUsage(key: String, kind: String, chatId: Long? = null) {
        require(key.matches(Regex("[0-9a-f]{64}")))
        val normalized = when (kind.lowercase(java.util.Locale.ROOT)) {
            "images", "image" -> "images"
            "avatars", "avatar" -> "avatars"
            "stickers", "sticker" -> "stickers"
            else -> "other"
        }
        // Attribution has no asset I/O: serialize it on the disk monitor only.
        // In particular, storage management must never wait for a downloader's
        // key lock while holding the account's disk transaction.
        store.transaction {
            val saved = store.read("usage/$key") ?: JSONObject()
            fun values(field: String): MutableSet<String> {
                val rows = saved.optJSONArray(field) ?: return linkedSetOf()
                return (0 until rows.length()).mapTo(linkedSetOf()) { rows.optString(it) }
            }
            val kinds = values("kinds")
            val chats = values("chats")
            val changedKind = kinds.add(normalized)
            val changedChat = normalized == "images" && chatId != null && chatId > 0 && chats.add(chatId.toString())
            if (changedKind || changedChat) store.save("usage/$key", saved.put("kinds", JSONArray(kinds)).put("chats", JSONArray(chats)))
        }
    }

    /** Fetch/copy without the store monitor, then publish with the monitor. A
     * storage scan therefore sees either the pending file or the final asset. */
    private fun replaceCached(key: String, write: (File) -> Unit) {
        val pending = store.transaction {
            val target = file(key)
            val directory = checkNotNull(target.parentFile)
            if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) throw IOException("无法创建缓存目录")
            File.createTempFile(".pending-", ".tmp", directory)
        }
        try {
            write(pending)
            store.transaction {
                val target = file(key)
                if (pending.canonicalFile != pending.absoluteFile || !pending.renameTo(target)) throw IOException("无法保存缓存")
            }
        } finally { if (pending.canonicalFile == pending.absoluteFile) pending.delete() }
    }

    /** Atomically publish a local favourite only while its original still exists.
     * The caller may decode/save metadata here, but must not perform network I/O. */
    internal fun withCachedAsset(asset: File, block: () -> Unit) {
        val key = asset.name
        if (!key.matches(Regex("[0-9a-f]{64}"))) throw IOException("收藏原图无效")
        synchronized(lock(key)) {
            store.transaction {
                val expected = file(key)
                if (asset.absoluteFile != expected || asset.canonicalFile != asset.absoluteFile ||
                    !expected.isFile || expected.length() <= 0) throw IOException("收藏原图已失效，请重试")
                block()
            }
        }
    }

    /** Shares the exact lock used by obtain/seed, so a completed download cannot
     * publish its pending file after this deletion. No account/network gate here. */
    internal fun removeCached(key: String, canDelete: () -> Boolean = { true }): Pair<Long, Int> = synchronized(lock(key)) {
        try {
            store.transaction {
                if (!canDelete()) return@transaction (0L to 0)
                val target = file(key)
                if (!target.exists()) return@transaction (0L to 0)
                if (!target.isFile) return@transaction (0L to 1)
                val bytes = target.length()
                if (target.delete()) bytes to 0 else 0L to 1
            }
        } catch (_: IOException) { 0L to 1 }
        catch (_: SecurityException) { 0L to 1 }
    }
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
                replaceCached(key) { temp -> source.inputStream().use { input -> temp.outputStream().use { input.copyTo(it) } } }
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
            replaceCached(key) { temp ->
                mime = fetch(temp)
                if (temp.length() == 0L) throw IOException("资源为空")
            }
            store.save("types/$key", JSONObject().put("mime", mime))
            Asset(target, mime)
        }
    }

    fun local(key: String): File? = if (key.matches(Regex("[0-9a-f]{64}"))) file(key).takeIf { it.length() > 0 } else null

    fun load(url: String, limit: Long = Long.MAX_VALUE): Asset = obtain(url) { temp ->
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
            require(length <= limit) { "资源超过大小限制" }
            var count = 0L
            connection.inputStream.use { input -> temp.outputStream().use { out ->
                val buffer = ByteArray(32768)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    count += n
                    require(count <= limit) { "资源超过大小限制" }
                    out.write(buffer, 0, n)
                }
            } }
            if (length >= 0 && count != length) throw IOException("资源下载不完整")
            connection.contentType?.substringBefore(';')
        } finally { connection.disconnect() }
    }.also { require(it.file.length() <= limit) { "资源超过大小限制" } }
}

internal object MediaCache {
    @Volatile var active: Resources? = null
    fun current() = active ?: throw IOException("请先登录旧聊")
    fun load(url: String) = current().load(url)
}
