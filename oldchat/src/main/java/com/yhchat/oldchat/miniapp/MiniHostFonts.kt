package com.yhchat.oldchat.miniapp

import android.graphics.Typeface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.compose.ui.text.font.FontFamily
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Official font property: sans / serif / mono, otherwise a package font path.
 * The player provides LocalMiniPackageDirectory; no external/storage URI is read.
 */
@Composable
internal fun miniHostFontFamily(name: String?): FontFamily? {
    val root = LocalMiniPackageDirectory.current
    when (name) {
        null, "" -> return null
        "sans" -> return FontFamily.SansSerif
        "serif" -> return FontFamily.Serif
        "mono" -> return FontFamily.Monospace
    }
    val path = name ?: return null
    return produceState<FontFamily?>(null, root, path) {
        value = null
        value = withContext(Dispatchers.IO) {
            runCatching {
                require(root != null)
                require(!path.startsWith('/') && '\\' !in path && '\u0000' !in path)
                require(path.split('/').none { it.isBlank() || it == "." || it == ".." })
                require(path.substringAfterLast('.', "").lowercase() in setOf("ttf", "otf"))
                val file = File(root, path).canonicalFile
                require(file.path.startsWith(root.canonicalPath + File.separator))
                require(file.isFile && file.length() in 1L..4_194_304L)
                FontFamily(Typeface.createFromFile(file))
            }.getOrNull()
        }
    }.value
}
