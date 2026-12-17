package com.yhchat.oldchat.cache

import com.yhchat.oldchat.api.ConversationStorage
import com.yhchat.oldchat.api.StorageCategory
import com.yhchat.oldchat.api.StorageClearResult
import com.yhchat.oldchat.api.StorageSnapshot
import com.yhchat.oldchat.api.StorageUsage
import com.yhchat.oldchat.api.parseMedia
import com.yhchat.oldchat.api.rows
import com.yhchat.oldchat.wire.OLDCHAT_ORIGIN
import java.io.IOException
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject

/** Account-root file lengths, not a sum of guessed cache-directory sizes.
 * Unknown/control files are retained by default. No RPC or request gate is used. */
internal class StorageManagement(private val cache: AccountCache) {
    private val store = cache.store
    private val resources = cache.resources
    private val hash = Regex("[0-9a-f]{64}")
    private val historyFile = Regex("history/([1-9][0-9]*)/(rows-[0-9]+|[0-9]+|index)\\.json")

    private data class Use(
        val kinds: MutableSet<StorageCategory> = linkedSetOf(),
        val chats: MutableSet<Long> = linkedSetOf(),
        var protected: Boolean = false
    )
    private data class Entry(val path: String, val bytes: Long, val json: JSONObject?)
    private data class Inventory(
        val entries: List<Entry>, val uses: MutableMap<String, Use>,
        val names: MutableMap<Long, String>, val messages: MutableMap<Long, MutableSet<Long>>
    )
    private data class Change(var bytes: Long = 0L, var failed: Int = 0) {
        fun result() = StorageClearResult(bytes.coerceAtLeast(0L), failed)
    }

    private fun json(path: String): JSONObject? {
        val file = store.checkedFile(path)
        if (!file.isFile) return null
        return try { JSONObject(file.readText()) } catch (_: org.json.JSONException) { null }
    }

    private fun assetKey(path: String): String? {
        val parts = path.split('/')
        return parts.getOrNull(2)?.takeIf {
            parts.size == 3 && parts[0] == "assets" && hash.matches(it) && parts[1] == it.take(2)
        }
    }

    private fun assetCategory(use: Use?): StorageCategory = when {
        use?.kinds?.contains(StorageCategory.STICKERS) == true -> StorageCategory.STICKERS
        use?.kinds?.contains(StorageCategory.AVATARS) == true -> StorageCategory.AVATARS
        use?.kinds?.contains(StorageCategory.IMAGES) == true -> StorageCategory.IMAGES
        else -> StorageCategory.OTHER
    }

    private fun kind(value: String): StorageCategory = when (value.lowercase(java.util.Locale.ROOT)) {
        "images", "image" -> StorageCategory.IMAGES
        "avatars", "avatar" -> StorageCategory.AVATARS
        "stickers", "sticker" -> StorageCategory.STICKERS
        else -> StorageCategory.OTHER
    }

    /** Same URL/public-media normalisation as MediaLinks, without resolving URLs
     * or contacting the server. Signed URL aliases recover the stable key. */
    private fun referenceKey(raw: String): String? {
        val value = raw.trim()
        if (value.isBlank()) return null
        if (hash.matches(value)) return value
        value.toLongOrNull()?.takeIf { it > 0 }?.let { return digest("media:0:$it:orig") }
        if (value.startsWith("ocmedia://")) {
            val parts = value.removePrefix("ocmedia://").split('/')
            val chat = if (parts[0] == "pub" || parts[0] == "id") 0L else parts[0].toLongOrNull()?.takeIf { it >= 0 } ?: return null
            val id = parts.getOrNull(1)?.toLongOrNull()?.takeIf { it > 0 } ?: return null
            val variant = parts.getOrNull(2).orEmpty().ifBlank { "orig" }
            return digest("media:$chat:$id:$variant")
        }
        val path = value.removePrefix("/")
        val absolute = when (path.substringBefore('/')) {
            "avatars", "media", "covers", "uploads", "oss", "v1" -> {
                val key = when {
                    path.startsWith("v1/uploads/") -> path.removePrefix("v1/uploads/")
                    path.startsWith("uploads/") -> path.removePrefix("uploads/")
                    path.startsWith("oss/") -> path.removePrefix("oss/")
                    path.startsWith("v1/") -> return runCatching { resources.key("$OLDCHAT_ORIGIN/$path") }.getOrNull()
                    else -> path
                }
                "https://ocf.oss-cn-shanghai.aliyuncs.com/$key"
            }
            else -> if (value.startsWith('/') && !value.startsWith("//")) OLDCHAT_ORIGIN + value else value
        }
        val url = absolute.toHttpUrlOrNull()?.takeIf { it.username.isEmpty() && it.password.isEmpty() } ?: return null
        return resources.key(url.toString())
    }

    private fun attribute(
        value: Any?, uses: MutableMap<String, Use>, sticker: Boolean = false,
        protect: Boolean = false, inheritedChat: Long = 0L, depth: Int = 0
    ) {
        if (depth > 64) return
        fun note(raw: String, category: StorageCategory, chat: Long = 0L) {
            val key = referenceKey(raw) ?: return
            val use = uses.getOrPut(key) { Use() }
            use.kinds += category
            if (category == StorageCategory.IMAGES && chat > 0) use.chats += chat
            if (protect) use.protected = true
        }
        when (value) {
            is JSONArray -> for (i in 0 until value.length()) attribute(value.opt(i), uses, sticker, protect, inheritedChat, depth + 1)
            is JSONObject -> {
                val chat = value.optLong("chat_id").takeIf { it > 0 } ?: inheritedChat
                if (value.optInt("type") == 2 && !value.optBoolean("deleted")) {
                    val media = value.parseMedia(2, value.optString("body"))
                    if (media != null) {
                        if (media.id > 0) note("ocmedia://$chat/${media.id}/orig", StorageCategory.IMAGES, chat)
                        media.url?.let { note(it, StorageCategory.IMAGES, chat) }
                        if (media.thumbId > 0) note("ocmedia://$chat/${media.thumbId}/orig", StorageCategory.IMAGES, chat)
                        media.thumbUrl?.let { note(it, StorageCategory.IMAGES, chat) }
                    }
                }
                for (field in value.keys()) {
                    val item = value.opt(field)
                    if (item is JSONObject || item is JSONArray) attribute(item, uses, sticker, protect, chat, depth + 1)
                    else if (field in setOf("avatar_ref", "avatar_url", "avatar", "avatar_media_id")) {
                        note(value.optString(field), StorageCategory.AVATARS)
                    } else if ((sticker || protect) && field in setOf("asset", "url", "media_url", "cover_url", "icon_ref", "pkg_ref", "media_ref", "thumb_url", "media_id")) {
                        note(value.optString(field), if (sticker) StorageCategory.STICKERS else StorageCategory.OTHER)
                    }
                }
            }
        }
    }

    private fun inventory(): Inventory {
        val entries = store.storageFiles().map { file ->
            val path = file.relativeTo(store.root).invariantSeparatorsPath
            val interpret = metadataCategory(path) != null || path.startsWith("usage/") ||
                path.startsWith("emoji/") || path.startsWith("catalog/miniapp.store/")
            Entry(path, file.length(), if (interpret && path.endsWith(".json") && !pending(path)) json(path) else null)
        }
        if (entries.any { !pending(it.path) && it.path.endsWith(".json") &&
                (it.path.startsWith("emoji/") || it.path.startsWith("catalog/miniapp.store/")) && it.json == null }) {
            throw IOException("收藏或小程序缓存损坏，无法安全核对受保护资源")
        }
        val uses = linkedMapOf<String, Use>()
        val names = linkedMapOf<Long, String>()
        val messages = linkedMapOf<Long, MutableSet<Long>>()
        for (entry in entries) {
            val value = entry.json ?: continue
            val path = entry.path
            if (path.startsWith("usage/") && hash.matches(path.removePrefix("usage/").removeSuffix(".json"))) {
                val use = uses.getOrPut(path.removePrefix("usage/").removeSuffix(".json")) { Use() }
                val kinds = value.optJSONArray("kinds") ?: JSONArray()
                for (i in 0 until kinds.length()) use.kinds += kind(kinds.optString(i))
                val chats = value.optJSONArray("chats") ?: JSONArray()
                for (i in 0 until chats.length()) chats.optString(i).toLongOrNull()?.takeIf { it > 0 }?.let { use.chats += it }
                continue
            }
            val chat = path.split('/').getOrNull(1)?.toLongOrNull()?.takeIf { it > 0 } ?: 0L
            val sticker = path.startsWith("emoji/") || path.startsWith("catalog/emoji.plaza/")
            val protect = path.startsWith("emoji/") || path.startsWith("catalog/miniapp.store/")
            // Unknown exports/control documents are measured but not interpreted.
            if (metadataCategory(path) != null || historyFile.matches(path) || sticker || protect) {
                attribute(value, uses, sticker, protect, chat)
            }
            if (path == "dialogs.json") for (row in value.rows("dialogs")) {
                val id = row.optLong("chat_id")
                if (id > 0) names[id] = row.optString("title").ifBlank { id.toString() }
            }
            if (path.startsWith("info/") && chat > 0) {
                val title = (value.optJSONObject("chat") ?: value).optString("title")
                if (title.isNotBlank()) names.putIfAbsent(chat, title)
            }
            if ((path.startsWith("history/") || path.startsWith("queries/")) && chat > 0) {
                val ids = messages.getOrPut(chat) { linkedSetOf() }
                val edits = value.optJSONObject("edits")
                for (row in value.rows("messages")) {
                    val message = row.optJSONObject("message") ?: row
                    val seq = message.optLong("seq")
                    if (seq > 0 && message.optLong("chat_id", chat) == chat && !message.optBoolean("deleted") && edits?.optJSONObject(seq.toString())?.optBoolean("deleted") != true) ids += seq
                }
            }
        }
        return Inventory(entries, uses, names, messages)
    }

    private fun pending(path: String) = path.split('/').any { it.startsWith(".pending") }

    /** Strict whitelist of reproducible JSON snapshots. aliases/links/types/usage,
     * emoji favourites, downloads, sync/read/outbox-read, miniapps and unknown
     * files are deliberately absent. Their complete file lengths are retained. */
    private fun metadataCategory(path: String): StorageCategory? {
        if (!path.endsWith(".json") || pending(path)) return null
        val timestamp = path.startsWith("timestamps/")
        val key = path.removePrefix("timestamps/").removeSuffix(".json")
        return when {
            key == "dialogs" -> StorageCategory.DIALOGS
            historyFile.matches(path) -> StorageCategory.MESSAGES
            timestamp && key.matches(Regex("history/[1-9][0-9]*(/[a-zA-Z0-9._-]+)*")) -> StorageCategory.MESSAGES
            key.matches(Regex("(queries|files)/[1-9][0-9]*/[a-zA-Z0-9._-]+")) -> StorageCategory.MESSAGES
            key.matches(Regex("catalog/emoji\\.plaza/[0-9a-f]{64}")) -> StorageCategory.STICKERS
            key in setOf("me", "friends", "me.scratch.status", "titles.catalog") -> StorageCategory.OTHER
            key.matches(Regex("profile/([1-9][0-9]*|query-[0-9a-f]{64})")) -> StorageCategory.OTHER
            key.matches(Regex("(info|members)/[1-9][0-9]*")) -> StorageCategory.OTHER
            key.matches(Regex("discover/[0-9a-f]{64}")) -> StorageCategory.OTHER
            key.matches(Regex("posts/(all|friends|user-[1-9][0-9]*)(/[0-9]+)?")) -> StorageCategory.OTHER
            else -> null
        }
    }

    /** Retain edits even without corresponding rows. A server-deleted row from
     * an older layout becomes a permanent tombstone before discarding its body. */
    private fun retainedHistory(value: JSONObject, index: Boolean = false): JSONObject? {
        if (index) return value.optLong("edit_version").takeIf { it > 0 }?.let {
            JSONObject().put("version", 2).put("edit_version", it)
        }
        val edits = value.optJSONObject("edits")?.let { JSONObject(it.toString()) } ?: JSONObject()
        for (row in value.rows("messages")) {
            val message = row.optJSONObject("message") ?: row
            val seq = message.optLong("seq")
            if (seq > 0 && message.optBoolean("deleted")) {
                val patch = edits.optJSONObject(seq.toString()) ?: JSONObject().put("version", 0)
                edits.put(seq.toString(), patch.put("deleted", true).put("body", ""))
            }
        }
        return if (edits.length() > 0) JSONObject().put("edits", edits) else null
    }

    private fun removableBytes(entry: Entry): Long {
        val match = historyFile.matchEntire(entry.path) ?: return entry.bytes
        val data = entry.json ?: return 0L // A corrupt patch-bearing file is never guessed away.
        val retained = retainedHistory(data, match.groupValues[2] == "index")
        if (match.groupValues[2].toLongOrNull() != null && retained?.optJSONObject("edits")?.keys()?.asSequence()
                ?.any { it.toLongOrNull()?.let { seq -> seq > 0 } != true } == true) return 0L
        val kept = retained?.toString()?.toByteArray(Charsets.UTF_8)?.size?.toLong() ?: 0L
        return (entry.bytes - kept).coerceAtLeast(0L)
    }

    fun snapshot(): StorageSnapshot = cache.storageTransaction {
        val state = inventory()
        val categories = StorageCategory.values().associateWith { StorageUsage(0L, 0) }.toMutableMap()
        val chatMessages = linkedMapOf<Long, StorageUsage>()
        val chatImages = linkedMapOf<Long, StorageUsage>()
        var retained = 0L
        fun MutableMap<Long, StorageUsage>.add(chat: Long, bytes: Long) {
            if (chat <= 0) return
            val previous = get(chat) ?: StorageUsage(0, 0)
            put(chat, StorageUsage(previous.bytes + bytes, previous.files + 1))
        }
        for (entry in state.entries) {
            if (pending(entry.path)) { retained += entry.bytes; continue }
            val asset = assetKey(entry.path)
            if (asset != null) {
                val use = state.uses[asset]
                if (use?.protected == true) { retained += entry.bytes; continue }
                val category = assetCategory(use)
                val previous = checkNotNull(categories[category])
                categories[category] = StorageUsage(previous.bytes + entry.bytes, previous.files + 1)
                use?.chats?.forEach { chatImages.add(it, entry.bytes) }
                continue
            }
            val category = metadataCategory(entry.path)
            if (category == null) { retained += entry.bytes; continue }
            val bytes = removableBytes(entry)
            retained += entry.bytes - bytes
            if (bytes <= 0) continue
            val previous = checkNotNull(categories[category])
            categories[category] = StorageUsage(previous.bytes + bytes, previous.files + 1)
            if (category == StorageCategory.MESSAGES) {
                val chat = entry.path.removePrefix("timestamps/").split('/').getOrNull(1)?.toLongOrNull() ?: 0L
                chatMessages.add(chat, bytes)
            }
        }
        val chats = (state.names.keys + state.messages.keys + chatMessages.keys + chatImages.keys).map { id ->
            ConversationStorage(id, state.names[id] ?: id.toString(), state.messages[id]?.size ?: 0,
                chatMessages[id] ?: StorageUsage(0, 0), chatImages[id] ?: StorageUsage(0, 0))
        }.sortedWith(compareByDescending<ConversationStorage> { it.messages.bytes + it.images.bytes }.thenBy { it.chatId })
        StorageSnapshot(categories.toMap(), chats, retained)
    }

    private fun mutate(path: String, replacement: JSONObject?, change: Change): Boolean {
        return try {
            if (pending(path)) throw IOException("不能清理在写文件")
            val file = store.checkedFile(path)
            if (file.exists() && !file.isFile) throw IOException("缓存不是普通文件")
            val before = file.length()
            if (replacement == null) {
                if (file.exists() && !file.delete()) throw IOException("无法删除缓存")
            } else file.replaceAtomically { it.writeText(replacement.toString()) }
            change.bytes += before - file.length()
            true
        } catch (_: IOException) { change.failed++; false }
        catch (_: SecurityException) { change.failed++; false }
    }

    private fun remember(state: Inventory, change: Change): Boolean {
        val physical = state.entries.mapNotNull { assetKey(it.path) }.toSet()
        var success = true
        for ((key, use) in state.uses) {
            if (key !in physical) continue
            try {
                val before = store.checkedFile("usage/$key.json").length()
                for (category in use.kinds) {
                    resources.noteKeyUsage(key, category.name.lowercase(java.util.Locale.ROOT))
                }
                for (chat in use.chats) resources.noteKeyUsage(key, "images", chat)
                change.bytes += before - store.checkedFile("usage/$key.json").length()
            } catch (_: IOException) { change.failed++; success = false }
            catch (_: SecurityException) { change.failed++; success = false }
        }
        return success
    }

    private fun clearHistory(chat: Long, state: Inventory, change: Change) {
        val entries = state.entries.filter { historyFile.matchEntire(it.path)?.groupValues?.get(1)?.toLongOrNull() == chat }
        val buckets = linkedMapOf<String, JSONObject?>()
        val legacy = mutableListOf<Entry>()
        var version = 0L
        if (entries.any { it.path == "history/$chat/index.json" && it.json == null }) { change.failed++; return }
        for (entry in entries) {
            val value = entry.json ?: continue
            val name = entry.path.substringAfterLast('/').removeSuffix(".json")
            if (name == "index") { version = maxOf(version, value.optLong("edit_version")); continue }
            if (name.startsWith("rows-")) {
                val retained = retainedHistory(value)
                buckets[entry.path] = retained
                val patches = retained?.optJSONObject("edits")
                if (patches != null) for (seq in patches.keys()) version = maxOf(version, patches.optJSONObject(seq)?.optLong("version") ?: 0L)
            }
            else legacy += entry
        }
        // Migrate retained legacy recalls/patches into the row buckets used by v2.
        // Publish these before removing any legacy page which held their only copy.
        val removableLegacy = mutableListOf<Entry>()
        for (entry in legacy) {
            val edits = retainedHistory(checkNotNull(entry.json))?.optJSONObject("edits")
            if (edits != null && edits.keys().asSequence().any { it.toLongOrNull()?.let { seq -> seq > 0 } != true }) continue
            if (edits != null) for (seqKey in edits.keys()) {
                val seq = seqKey.toLong()
                val path = "history/$chat/rows-${seq / 256}.json"
                // Do not overwrite a corrupt existing bucket to migrate a legacy page.
                if (state.entries.any { it.path == path && it.json == null }) { change.failed++; return }
                val retained = buckets[path] ?: JSONObject().put("edits", JSONObject())
                val patches = retained.getJSONObject("edits")
                val patch = edits.optJSONObject(seqKey) ?: continue
                val previous = patches.optJSONObject(seqKey)
                if (previous == null || patch.optLong("version") >= previous.optLong("version")) {
                    patches.put(seqKey, JSONObject(patch.toString()).put("deleted", patch.optBoolean("deleted") || previous?.optBoolean("deleted") == true))
                } else if (patch.optBoolean("deleted")) previous.put("deleted", true).put("body", "")
                version = maxOf(version, patch.optLong("version"))
                buckets[path] = retained
            }
            removableLegacy += entry
        }
        val index = "history/$chat/index.json"
        // Coverage must be invalidated before throwing rows away. Preserve the edit
        // clock so future requests cannot mistake a retained patch for a new one.
        if (!mutate(index, if (version > 0) JSONObject().put("version", 2).put("edit_version", version) else null, change)) return
        var saved = true
        for ((path, retained) in buckets) if (!mutate(path, retained, change)) saved = false
        if (saved) for (entry in removableLegacy) mutate(entry.path, null, change)
    }

    private fun protectedNow(key: String): Boolean {
        val uses = linkedMapOf<String, Use>()
        for (folder in listOf("emoji", "catalog/miniapp.store")) {
            val directory = checkNotNull(store.checkedFile("$folder/index.json").parentFile)
            if (!directory.exists()) continue
            val files = directory.listFiles() ?: throw IOException("无法读取受保护资源目录")
            for (file in files) if (file.name.endsWith(".json")) {
                val path = "$folder/${file.name}"
                val value = json(path) ?: throw IOException("无法核对受保护资源")
                attribute(value, uses, sticker = folder == "emoji", protect = true)
            }
        }
        return uses[key]?.protected == true
    }

    fun clear(category: StorageCategory, chatId: Long?): StorageClearResult {
        val change = Change()
        val selectedAssets = cache.storageTransaction {
            val state = inventory()
            val assets = state.entries.mapNotNull { entry ->
                val key = assetKey(entry.path) ?: return@mapNotNull null
                val use = state.uses[key]
                if (use?.protected == true) return@mapNotNull null
                val selected = if (chatId != null && category == StorageCategory.IMAGES) use?.chats?.contains(chatId) == true
                    else assetCategory(use) == category
                key.takeIf { selected }
            }
            val entries = state.entries.filter { entry ->
                metadataCategory(entry.path) == category && (chatId == null ||
                    entry.path.removePrefix("timestamps/").split('/').getOrNull(1)?.toLongOrNull() == chatId)
            }
            // Copy all inferred attribution before deleting source JSON. This also
            // supports UI's sequential "messages, then images" operation.
            if (entries.isNotEmpty() && !remember(state, change)) return@storageTransaction emptyList<String>()
            val chats = if (category == StorageCategory.MESSAGES) entries.mapNotNull {
                it.path.removePrefix("timestamps/").split('/').getOrNull(1)?.toLongOrNull()?.takeIf { id -> id > 0 }
            }.toSet() + listOfNotNull(chatId) + (if (chatId == null) cache.storageHistoryChats() else emptySet()) else emptySet()
            val invalidate = when (category) {
                StorageCategory.MESSAGES -> chats.flatMap { listOf("history/$it", "queries/$it", "files/$it") }.toSet()
                StorageCategory.DIALOGS -> setOf("dialogs")
                StorageCategory.STICKERS -> setOf("catalog/emoji.plaza")
                StorageCategory.OTHER -> setOf("me", "friends", "me.scratch.status", "titles.catalog", "profile", "info", "members", "discover", "posts")
                else -> emptySet()
            }
            cache.invalidateStorage(chats, invalidate)
            if (category == StorageCategory.MESSAGES) for (chat in chats) clearHistory(chat, state, change)
            for (entry in entries) if (!historyFile.matches(entry.path)) mutate(entry.path, null, change)
            assets
        }
        // A downloader may hold a key lock while performing HTTP. Wait for it only
        // after releasing both account and disk monitors, and never delete pending.
        for (key in selectedAssets) {
            val (bytes, failed) = resources.removeCached(key) { !protectedNow(key) }
            change.bytes += bytes
            change.failed += failed
        }
        return change.result()
    }
}
