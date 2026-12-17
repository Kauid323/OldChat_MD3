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
    val pending = File.createTempFile(".pending-", ".tmp", dir)
    try {
        write(pending)
        if (!pending.renameTo(this)) throw IOException("无法保存缓存")
    } finally { pending.delete() }
}

internal class LocalStore(base: File, val owner: Long) {
    init { require(owner > 0) }
    val root = File(base, "oldchat-v1/$owner")
    // Transactions contain disk work only, never RPC. Timeline rows and their coverage
    // watermark must become visible together to readers and socket event writers.
    private val monitor = Any()
    fun <T> transaction(block: () -> T): T = synchronized(monitor, block)
    private fun file(key: String): File {
        require(key.matches(Regex("[a-zA-Z0-9._-]+(/[a-zA-Z0-9._-]+)*")) && !key.contains(".."))
        return File(root, "$key.json")
    }
    fun read(key: String): JSONObject? {
        val f = file(key)
        if (!f.isFile) return null
        return try { JSONObject(f.readText()) } catch (_: IOException) { null }
        catch (_: org.json.JSONException) { null }
    }
    fun save(key: String, value: JSONObject) {
        file(key).replaceAtomically { it.writeText(value.toString()) }
    }
    fun remove(key: String) { file(key).delete() }
    fun keys(folder: String): List<String> = file("$folder/index").parentFile?.list().orEmpty()
        .filter { it.endsWith(".json") }.map { it.removeSuffix(".json") }
}
