package com.yhchat.oldchat.api

import android.graphics.BitmapFactory
import com.yhchat.oldchat.cache.LocalStore
import com.yhchat.oldchat.cache.digest
import com.yhchat.oldchat.miniapp.MiniPackages
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

internal enum class Catalog(val method: String, val title: String, val hint: String) {
    Apps("miniapp.store", "小程序商店", "搜索小程序"),
    Emoji("emoji.plaza", "表情包商店", "搜索表情"),
    Groups("chats.discover", "群发现", "搜索群名或群号");

    fun request(query: String, tab: Int, offset: Int, exclude: List<Long>) = JSONObject().apply {
        if (query.isNotBlank() || this@Catalog == Apps) put("q", query.trim())
        when (this@Catalog) {
            Apps -> put("limit", 20).put("offset", offset).put("sort", if (tab == 0) "hot" else "new").put("mine", tab == 2)
            Emoji -> put("limit", 40).put("offset", offset)
            Groups -> {
                put("limit", if (query.isBlank()) 20 else 30)
                if (query.isBlank() && exclude.isNotEmpty()) put("exclude_ids", JSONArray(exclude.takeLast(60)))
            }
        }
    }
}

internal data class Entry(val id: String, val name: String, val image: Any?, val raw: JSONObject) {
    val appId get() = raw.text("app_id")
    val version get() = raw.optInt("version", 1)
    val versionLabel get() = raw.text("version_name").ifBlank { "v$version" }
    val media get() = raw.text("media_url").ifBlank { raw.text("cover_url") }
    val pending get() = raw.optBoolean("join_pending")
    val member get() = raw.optBoolean("is_member")
    val approval get() = raw.optBoolean("join_approval")
}

internal data class Batch(val entries: List<Entry>, val next: Int, val more: Boolean)

internal suspend fun OldAccess.catalog(kind: Catalog, args: JSONObject): Batch = run { api, s ->
    val page = api.rpc.call(kind.method, args, s.token)
    val rows = page.rows("items")
    fun JSONObject.preview() = when (kind) {
        Catalog.Apps -> text("icon_ref")
        Catalog.Groups -> avatarRef()
        Catalog.Emoji -> text("cover_url").ifBlank { text("media_url") }
    }
    val urls = api.avatars(s, rows.map { it.preview() }.filter(String::isNotBlank))
    val category = when (kind) {
        Catalog.Emoji -> "stickers"
        Catalog.Groups -> "avatars"
        Catalog.Apps -> null
    }
    if (category != null) {
        for (url in urls.values.filter(String::isNotBlank).distinct()) {
            try { s.cache.resources.noteUsage(url, category) }
            catch (_: java.io.IOException) { }
        }
    }
    val entries = rows.mapNotNull { row ->
        val id = when (kind) {
            Catalog.Groups -> row.optLong("chat_id").takeIf { it > 0 }?.toString()
            Catalog.Apps -> row.optLong("id").takeIf { it > 0 && row.text("app_id").isNotBlank() }?.toString()
            Catalog.Emoji -> if (row.preview().isBlank()) null else row.text("id").ifBlank { digest(row.preview()) }
        } ?: return@mapNotNull null
        Entry(id, row.text("name").ifBlank { if (kind == Catalog.Emoji) "表情" else id }, urls[row.preview()], row)
    }
    val size = page.optJSONArray("items")?.length() ?: 0
    Batch(entries, args.optInt("offset") + size, kind != Catalog.Groups && size > 0 && page.optBoolean("has_more", size >= args.optInt("limit")))
}

internal suspend fun OldAccess.installApp(item: Entry, packages: MiniPackages) = run { api, s ->
    val info = api.rpc.call("miniapp.download", JSONObject().put("id", item.id.toLong()), s.token).optJSONObject("item") ?: item.raw
    val ref = info.text("pkg_ref").ifBlank { item.raw.text("pkg_ref") }
    val url = api.avatars(s, listOf(ref))[ref].orEmpty()
    require(url.isNotBlank()) { "未获取到小程序下载地址" }
    val file = s.cache.resources.load(url, 16L * 1024 * 1024).file
    file.inputStream().use {
        packages.install(it, item.appId, item.version,
            info.text("sha256").ifBlank { item.raw.text("sha256") },
            storeId = item.id.toLongOrNull() ?: 0L, source = "store")
    }
}

internal suspend fun OldAccess.join(entry: Entry, reason: String): Entry {
    val params = JSONObject().put("chat_id", entry.id.toLong())
    if (reason.isNotBlank()) params.put("reason", reason.trim())
    val pending = call("chats.join", params).optString("status").equals("pending", true)
    return entry.copy(raw = JSONObject(entry.raw.toString()).put("join_pending", pending).put("is_member", !pending))
}

private fun favoriteKey(id: String) = "emoji/${digest(id)}"
internal fun LocalStore.favorites(): List<JSONObject> = keys("emoji").mapNotNull { read("emoji/$it") }.sortedByDescending { it.optLong("saved") }
internal suspend fun OldAccess.favorites() = run { _, s ->
    s.cache.store.favorites().map { row -> Entry(row.text("id"), row.text("name"), s.cache.resources.local(row.text("asset")), row) }
}

private fun OldChatApi.original(s: Session, item: Entry): File {
    val disk = s.cache.resources
    val saved = disk.store.read(favoriteKey(item.id))
    disk.local(saved?.text("asset").orEmpty())?.let { return it }
    val ref = item.media
    val url = avatars(s, listOf(ref))[ref].orEmpty()
    require(url.isNotBlank()) { "未获取到表情地址" }
    try { disk.noteUsage(url, "stickers") }
    catch (_: java.io.IOException) { }
    return disk.load(url, 16L * 1024 * 1024).file
}

private fun File.sticker(): Upload {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(path, bounds)
    val mime = bounds.outMimeType.orEmpty()
    require(bounds.outWidth > 0 && bounds.outHeight > 0 && mime.startsWith("image/")) { "表情图片无法读取" }
    return Upload(MediaKind.IMAGE, "emoji.${mime.substringAfter('/')}", mime, bounds.outWidth, bounds.outHeight)
}

internal suspend fun OldAccess.setFavorite(item: Entry, add: Boolean) = run { api, s ->
    val store = s.cache.store
    if (add) {
        val original = api.original(s, item)
        s.cache.resources.withCachedAsset(original) {
            original.sticker()
            store.save(favoriteKey(item.id), JSONObject(item.raw.toString()).put("asset", original.name)
                .put("id", item.id).put("name", item.name).put("saved", System.currentTimeMillis()))
        }
    } else store.remove(favoriteKey(item.id))
}

internal suspend fun OldAccess.sendSticker(item: Entry, chat: Long) = run { api, s ->
    val file = api.original(s, item)
    api.sendMedia(s, chat, file, file.sticker()) { }
}
