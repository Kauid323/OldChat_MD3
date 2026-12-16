package com.yhchat.oldchat.miniapp

import android.graphics.Color as AndroidColor
import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import org.json.JSONObject
import java.io.File

internal val LocalMiniTheme = staticCompositionLocalOf<MiniThemeSnapshot?> { null }
internal val LocalMiniPackageDirectory = staticCompositionLocalOf<File?> { null }

/** Immutable theme shared by the Lua worker and the Compose host. */
internal data class MiniThemeSnapshot(
    val colors: Map<String, Int>,
    val dark: Boolean = false,
    val retro: Boolean = false,
    val radius: Float = 16f,
    val style: String = "material3",
    val mode: String = "inherit",
    val hasOwn: Boolean = false
) {
    fun color(name: String, fallback: Color) = colors[name]?.let { Color(it) } ?: fallback

    fun applyTo(base: ColorScheme): ColorScheme = base.copy(
        primary = color("accent", base.primary), onPrimary = color("accent_text", base.onPrimary),
        background = color("bg", base.background), onBackground = color("text", base.onBackground),
        surface = color("surface", base.surface), onSurface = color("text", base.onSurface),
        surfaceVariant = color("surface_alt", base.surfaceVariant),
        onSurfaceVariant = color("text2", base.onSurfaceVariant),
        surfaceContainer = color("surface_alt", base.surfaceContainer),
        surfaceContainerLow = color("surface", base.surfaceContainerLow),
        surfaceContainerHigh = color("dialog_bg", base.surfaceContainerHigh),
        outline = color("border", base.outline), outlineVariant = color("divider", base.outlineVariant),
        error = color("danger", base.error)
    )
}

/** Call with the *outer* host colorScheme, before applying a mini app's own theme. */
internal fun miniThemeFromScheme(s: ColorScheme, dark: Boolean): MiniThemeSnapshot {
    val colors = mapOf(
        "bg" to s.background, "surface" to s.surface, "surface_alt" to s.surfaceContainer,
        "text" to s.onSurface, "text2" to s.onSurfaceVariant, "hint" to s.onSurfaceVariant,
        "accent" to s.primary, "accent_text" to s.onPrimary, "border" to s.outline,
        "divider" to s.outlineVariant, "danger" to s.error,
        "success" to Color(0xFF2E7D32), "warn" to Color(0xFFB26A00),
        "input_bg" to s.surfaceContainerHighest, "input_text" to s.onSurface,
        "topbar" to s.surface, "topbar_text" to s.onSurface,
        "badge" to s.error, "badge_text" to s.onError,
        "bubble_out" to s.primaryContainer, "bubble_out_text" to s.onPrimaryContainer,
        "bubble_in" to s.secondaryContainer, "bubble_in_text" to s.onSecondaryContainer,
        "dialog_bg" to s.surfaceContainerHigh, "mention" to s.primary
    ).mapValues { it.value.toArgb() }
    return MiniThemeSnapshot(colors, dark)
}

/** Startup fallback only; Compose should immediately supply its actual scheme. */
internal fun defaultMiniTheme(dark: Boolean): MiniThemeSnapshot {
    val base = if (dark) androidx.compose.material3.darkColorScheme() else androidx.compose.material3.lightColorScheme()
    return miniThemeFromScheme(base, dark)
}

internal class MiniOwnTheme(private val pkg: MiniPackage) {
    private val manifest = readJson(File(pkg.dir, "manifest.json"))
    private val own = manifest.optString("theme").takeIf { it.isNotBlank() }?.let { path ->
        runCatching {
            require(!path.startsWith('/') && '\\' !in path && '\u0000' !in path)
            require(path.split('/').none { it.isBlank() || it == "." || it == ".." })
            val file = File(pkg.dir, path).canonicalFile
            require(file.path.startsWith(pkg.dir.canonicalPath + File.separator))
            readJson(file)
        }.getOrNull()
    }
    val hasOwn get() = own != null
    val initialMode = manifest.optString("theme_mode").takeIf { it in listOf("own", "inherit") }
        ?: if (hasOwn) "own" else "inherit"

    fun resolve(inherited: MiniThemeSnapshot, requestedMode: String): MiniThemeSnapshot {
        val json = own.takeIf { requestedMode == "own" }
            ?: return inherited.copy(mode = "inherit", hasOwn = hasOwn)
        val style = json.optString("style", "flat")
        val appearance = json.optString("appearance")
        val dark = when (appearance) {
            "dark" -> true; "light" -> false
            else -> json.optBoolean("night") || style in listOf("dark", "cyber") || style == "retro" && inherited.dark
        }
        val palette = defaultMiniTheme(dark).colors.toMutableMap()
        val overrides = json.optJSONObject("colors") ?: JSONObject()
        val aliases = mapOf("text" to "text_primary", "text2" to "text_secondary", "topbar" to "topbar_bg",
            "badge" to "badge_bg", "bubble_out" to "bubble_out_bg", "bubble_in" to "bubble_in_bg", "mention" to "mention_text")
        palette.keys.toList().forEach { key ->
            val text = overrides.optString(aliases[key] ?: key).trim()
            if (text.matches(Regex("#[0-9a-fA-F]{6}([0-9a-fA-F]{2})?"))) {
                palette[key] = AndroidColor.parseColor(text)
            }
        }
        // These semantic names are derived in the original theme engine as well.
        if (!overrides.has("hint")) palette["hint"] = palette.getValue("text2")
        if (!overrides.has("divider")) palette["divider"] = palette.getValue("border")
        if (!overrides.has("accent_text")) {
            val c = palette.getValue("accent")
            val light = (.299 * AndroidColor.red(c) + .587 * AndroidColor.green(c) + .114 * AndroidColor.blue(c)) > 160
            palette["accent_text"] = if (light) AndroidColor.BLACK else AndroidColor.WHITE
        }
        return MiniThemeSnapshot(palette.toMap(), dark, style == "retro",
            (json.optJSONObject("layout")?.optDouble("card_radius_dp", 8.0) ?: 8.0)
                .takeIf { it.isFinite() }?.coerceIn(0.0, 24.0)?.toFloat() ?: 8f,
            style, "own", true)
    }

    private fun readJson(file: File): JSONObject {
        require(file.isFile && file.length() in 1L..1_048_576L)
        return JSONObject(file.readText().removePrefix("\uFEFF"))
    }
}
