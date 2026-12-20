package com.yhchat.canary.messaging

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import com.yhchat.oldchat.api.Session
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Independent of Yunhu accounts, backups, database and token interceptors. */
internal class OldChatSessionStore(context: Context) {
    private val file = AtomicFile(File(context.noBackupFilesDir, "oldchat-session"))
    private val alias = "oldchat.session.v1"

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(spec)
            generateKey()
        }
    }

    private fun decode(): JSONObject? {
        if (!file.baseFile.exists()) return null
        val bytes = file.readFully()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, 12))
        return JSONObject(cipher.doFinal(bytes, 12, bytes.size - 12).decodeToString())
    }

    private fun encode(data: JSONObject) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        check(cipher.iv.size == 12)
        val encrypted = cipher.iv + cipher.doFinal(data.toString().toByteArray())
        val stream = file.startWrite()
        try {
            stream.write(encrypted)
            file.finishWrite(stream)
        } catch (error: Exception) {
            file.failWrite(stream)
            throw error
        }
    }

    private fun row(session: Session) = JSONObject()
        .put("token", session.token).put("id", session.userId).put("name", session.name)

    private fun session(row: JSONObject) =
        Session(row.getString("token"), row.getLong("id"), row.getString("name"))

    /** Read the multi-account payload, migrating the original single-session format in memory. */
    private fun read(): JSONObject? {
        val data = decode() ?: return null
        if (data.has("accounts")) return data
        val id = data.optLong("id")
        if (id <= 0) return null
        return JSONObject()
            .put("active", id)
            .put("accounts", JSONArray().put(JSONObject(data.toString())))
    }

    private fun rows(data: JSONObject): List<JSONObject> {
        val accounts = data.optJSONArray("accounts") ?: return emptyList()
        return (0 until accounts.length()).mapNotNull { accounts.optJSONObject(it) }
    }

    fun load(): Session? {
        val data = read() ?: return null
        val active = data.optLong("active")
        if (active <= 0) return null
        val row = rows(data).firstOrNull { it.optLong("id") == active } ?: return null
        return session(row)
    }

    fun accounts(): List<LocalAccount> = rows(read() ?: return emptyList()).mapNotNull { row ->
        val id = row.optLong("id")
        if (id <= 0) null else LocalAccount(id, row.optString("name"))
    }

    /** Saved credentials for resolving account profile images without switching accounts. */
    fun sessions(): List<Session> = rows(read() ?: return emptyList()).mapNotNull { row ->
        val id = row.optLong("id")
        val token = row.optString("token")
        if (id <= 0 || token.isBlank()) null else Session(token, id, row.optString("name"))
    }

    fun save(session: Session) {
        val data = read() ?: JSONObject()
        val accounts = JSONArray().put(row(session))
        for (existing in rows(data)) {
            if (existing.optLong("id") != session.userId) accounts.put(existing)
        }
        encode(JSONObject().put("active", session.userId).put("accounts", accounts))
    }

    fun activate(userId: Long): Session? {
        val data = read() ?: return null
        val row = rows(data).firstOrNull { it.optLong("id") == userId } ?: return null
        encode(JSONObject().put("active", userId).put("accounts", data.optJSONArray("accounts") ?: JSONArray()))
        return session(row)
    }

    /** Remove one saved account and return the session that should be active afterwards. */
    fun remove(userId: Long): Session? {
        val data = read() ?: return null
        val remaining = JSONArray()
        var removed = false
        for (row in rows(data)) {
            if (row.optLong("id") == userId) removed = true else remaining.put(row)
        }
        if (!removed) return load()
        var active = data.optLong("active")
        if (active == userId) active = remaining.optJSONObject(0)?.optLong("id") ?: 0L
        if (active <= 0 && remaining.length() > 0) active = remaining.optJSONObject(0)?.optLong("id") ?: 0L
        encode(JSONObject().put("active", active).put("accounts", remaining))
        if (active <= 0) return null
        return remaining.let { array ->
            (0 until array.length()).mapNotNull { array.optJSONObject(it) }
                .firstOrNull { it.optLong("id") == active }
        }?.let(::session)
    }

    fun clear() = file.delete()
}
