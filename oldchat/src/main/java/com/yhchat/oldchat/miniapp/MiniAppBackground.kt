package com.yhchat.oldchat.miniapp

import android.content.Context
import java.util.Locale

/** Per-account persistent permission for keeping a miniapp runtime alive after leaving its UI. */
internal object MiniAppBackgroundPrefs {
    private const val PREFS = "miniapp_perms"

    private fun key(account: String, appId: String): String {
        val owner = account.substringAfterLast(':').hashCode().toLong().and(0xffffffffL)
        return String.format(Locale.US, "bg_perm_%08x_%s", owner, appId)
    }

    fun isAllowed(context: Context, account: String, appId: String): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(key(account, appId), false)

    fun setAllowed(context: Context, account: String, appId: String, allowed: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(key(account, appId), allowed).apply()
    }
}

/** Process-local retained runtimes used by "允许后台运行" (mirrors the original in-process background runtimes). */
internal object MiniAppRuntimeStore {
    private data class Retained(val runtime: MiniRuntime, val version: Int)
    private val entries = mutableMapOf<String, Retained>()

    private fun key(account: String, appId: String) = "$account:$appId"

    @Synchronized
    fun take(account: String, pkg: MiniPackage): MiniRuntime? {
        val k = key(account, pkg.id)
        val entry = entries.remove(k) ?: return null
        if (entry.version == pkg.version && !entry.runtime.isClosed) return entry.runtime
        entry.runtime.dispose()
        return null
    }

    @Synchronized
    fun put(account: String, pkg: MiniPackage, runtime: MiniRuntime) {
        if (runtime.isClosed) return
        entries[key(account, pkg.id)] = Retained(runtime, pkg.version)
    }

    @Synchronized
    fun remove(account: String, appId: String): MiniRuntime? = entries.remove(key(account, appId))?.runtime

    @Synchronized
    fun contains(account: String, appId: String, runtime: MiniRuntime): Boolean =
        entries[key(account, appId)]?.runtime === runtime
}
