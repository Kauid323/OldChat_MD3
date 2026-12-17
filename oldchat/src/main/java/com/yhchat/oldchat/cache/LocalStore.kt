package com.yhchat.oldchat.cache

import java.io.File
import java.io.IOException
import java.security.MessageDigest
import org.json.JSONObject

internal fun digest(text: String): String = MessageDigest.getInstance("SHA-256")
    .digest(text.toByteArray()).joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }

/** Only publish complete files. An interrupted writer leaves the previous snapshot readable. */
internal fun File.replaceAtomically(write: (File) -> Unit) {
    val dir = checkNotNull(parentFile)
    if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) throw IOException("无法创建缓存目录")
    if (dir.canonicalFile != dir.absoluteFile || canonicalFile != absoluteFile) throw IOException("缓存路径包含链接")
    val pending = File.createTempFile(".pending-", ".tmp", dir)
    try {
        write(pending)
        if (canonicalFile != absoluteFile || pending.canonicalFile != pending.absoluteFile) throw IOException("缓存路径包含链接")
        if (!pending.renameTo(this)) throw IOException("无法保存缓存")
    } finally { if (pending.canonicalFile == pending.absoluteFile) pending.delete() }
}

internal class LocalStore(base: File, val owner: Long) {
    init { require(owner > 0) }
    // Resolve the trusted Android base once; never resolve an account child through
    // a symlink. In particular, an unexpected uid/assets symlink is not a cache.
    val root = File(base.canonicalFile, "oldchat-v1/$owner")
    // Transactions contain disk work only, never RPC. Timeline rows and their coverage
    // watermark must become visible together to readers and socket event writers.
    private val monitor = Any()
    fun <T> transaction(block: () -> T): T = synchronized(monitor, block)
    internal fun checkedFile(relative: String): File {
        if (relative.isEmpty() || relative.startsWith('/') || relative.split('/').any { it.isEmpty() || it == "." || it == ".." }) {
            throw IOException("缓存路径无效")
        }
        val target = File(root, relative).absoluteFile
        if (root.canonicalFile != root.absoluteFile || target.canonicalFile != target ||
            !target.path.startsWith(root.absolutePath + File.separator)) throw IOException("缓存路径包含链接或越界")
        return target
    }

    /** Only regular, non-linked account files. Unknown files are still measured,
     * but storage management must explicitly whitelist them before deletion. */
    internal fun storageFiles(): List<File> = transaction {
        if (root.canonicalFile != root.absoluteFile) throw IOException("缓存目录包含链接")
        val result = mutableListOf<File>()
        fun visit(directory: File) {
            if (!directory.exists()) return
            val children = directory.listFiles() ?: throw IOException("无法读取缓存目录")
            for (child in children) {
                // Do not traverse or measure the target of a symlink, even one
                // pointing back inside this account. No delete ever follows it.
                if (child.canonicalFile != child.absoluteFile) continue
                if (child.isDirectory) visit(child) else if (child.isFile) result += child
            }
        }
        visit(root)
        result
    }
    private fun file(key: String): File {
        require(key.matches(Regex("[a-zA-Z0-9._-]+(/[a-zA-Z0-9._-]+)*")) && !key.contains(".."))
        return checkedFile("$key.json")
    }
    fun read(key: String): JSONObject? = transaction {
        val f = file(key)
        if (!f.isFile) return@transaction null
        try { JSONObject(f.readText()) } catch (_: IOException) { null }
        catch (_: org.json.JSONException) { null }
    }
    fun save(key: String, value: JSONObject) = transaction {
        file(key).replaceAtomically { it.writeText(value.toString()) }
    }
    fun remove(key: String) = transaction { file(key).delete(); Unit }
    fun keys(folder: String): List<String> = transaction {
        file("$folder/index").parentFile?.list().orEmpty()
            .filter { it.endsWith(".json") && runCatching { file("$folder/${it.removeSuffix(".json")}").isFile }.getOrDefault(false) }
            .map { it.removeSuffix(".json") }
    }
}
