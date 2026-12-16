@file:Suppress("DEPRECATION", "SetJavaScriptEnabled")

package com.yhchat.oldchat.miniapp

import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.webkit.MimeTypeMap
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.io.ByteArrayInputStream
import java.io.File
import java.util.UUID

private data class MiniWebSavedState(val host: String, val history: Bundle, val html: String?, val url: String?)

/** No Java bridge, host file access or content-provider access is exposed to page JavaScript. */
private class MiniWebController(private val node: MiniNode, val view: WebView) {
    // Unique origins prevent DOM storage/service workers leaking between mini-apps or nodes.
    private val saved = node.props["_webSavedState"] as? MiniWebSavedState
    private val webHost = saved?.host ?: "mini-${UUID.randomUUID()}.invalid"
    private val webOrigin = "https://$webHost"
    @Volatile private var disposed = false
    private var generation = 0L
    private var lastHtml: String? = null
    private var lastUrl: String? = null
    private var initialized = false

    init {
        view.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            allowFileAccessFromFileURLs = false
            allowUniversalAccessFromFileURLs = false
            mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
            setSupportMultipleWindows(false)
            javaScriptCanOpenWindowsAutomatically = false
            mediaPlaybackRequiresUserGesture = true
        }
        view.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                navigate(request.url.toString(), request.isForMainFrame)

            override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean = navigate(url, true)

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val uri = request.url
                return when {
                    isLocal(uri) -> localResource(uri)
                    uri.scheme?.lowercase() in setOf("http", "https") -> null
                    else -> denied()
                }
            }

            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                if (disposed) return
                node.props["_webLoading"] = true
                publishHistory()
            }

            override fun onPageFinished(view: WebView, url: String?) {
                if (disposed) return
                node.props["_webLoading"] = false
                node.props["_webUrl"] = publicUrl(url.orEmpty())
                publishHistory()
                node.event("on_load", publicUrl(url.orEmpty()))
            }
        }
        view.setDownloadListener { _, _, _, _, _ -> /* Downloads require a separate explicit host API. */ }
        // History survives a page leaving composition without retaining an Activity/WebView.
        // Inline HTML is loaded again because Android saveState does not retain its DOM.
        if (saved != null && saved.html == null && node.props["html"] == null &&
            saved.url == (node.props["url"] as? String ?: "") && view.restoreState(saved.history) != null) {
            initialized = true
            lastUrl = saved.url
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun resolve(name: String): String? = runCatching {
        val resolver = node.props["_resolveSource"] as? ((String) -> String)
        val resolved = if (resolver != null) resolver(name) else name
        val uri = Uri.parse(resolved)
        when (uri.scheme?.lowercase()) {
            "http", "https" -> resolved.takeIf { !uri.host.isNullOrBlank() }
            // A file is allowed only after the host's package/data boundary validator accepted it.
            "file" -> resolved.takeIf { resolver != null && uri.authority.isNullOrEmpty() }
            else -> null
        }
    }.getOrNull()

    private fun isLocal(uri: Uri) = uri.scheme == "https" && uri.host == webHost &&
        uri.port in listOf(-1, 443) && uri.userInfo == null

    private fun publicUrl(url: String): String {
        val uri = Uri.parse(url)
        if (!isLocal(uri)) return url
        return when {
            uri.path.orEmpty().startsWith("/file/") -> Uri.Builder().scheme("file")
                .path(uri.path.orEmpty().removePrefix("/file")).encodedQuery(uri.encodedQuery).fragment(uri.fragment).build().toString()
            else -> Uri.Builder().path(uri.path.orEmpty().removePrefix("/package/"))
                .encodedQuery(uri.encodedQuery).fragment(uri.fragment).build().toString()
        }
    }

    private fun safeUrl(name: String): String? {
        val input = Uri.parse(name)
        if (isLocal(input)) {
            if (lastHtml != null && input.path == "/package/index.html") return name
            return name.takeIf { localName(input)?.let(::resolve)?.let { Uri.parse(it).scheme == "file" } == true }
        }
        val sourceName = if (input.scheme == null) input.path.orEmpty() else name
        val resolved = resolve(sourceName) ?: return null
        val uri = Uri.parse(resolved)
        return if (uri.scheme == "file") Uri.Builder().scheme("https").authority(webHost)
            .path("/file${uri.path}").encodedQuery(input.encodedQuery ?: uri.encodedQuery)
            .fragment(input.fragment ?: uri.fragment).build().toString() else resolved
    }

    private fun localName(uri: Uri): String? = when {
        uri.path.orEmpty().startsWith("/file/") -> Uri.Builder().scheme("file")
            .path(uri.path.orEmpty().removePrefix("/file")).build().toString()
        uri.path.orEmpty().startsWith("/package/") -> uri.path.orEmpty().removePrefix("/package/")
        else -> null
    }

    private fun localResource(uri: Uri): WebResourceResponse = runCatching {
        val name = localName(uri) ?: return denied()
        val resolved = resolve(name) ?: return denied()
        val target = Uri.parse(resolved)
        if (target.scheme != "file") return denied()
        val file = File(requireNotNull(target.path))
        require(file.isFile && file.length() <= 16L * 1024 * 1024)
        val extension = file.extension.lowercase()
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: when (extension) {
            "js" -> "application/javascript"
            "svg" -> "image/svg+xml"
            "wasm" -> "application/wasm"
            "html", "htm" -> "text/html"
            else -> "application/octet-stream"
        }
        WebResourceResponse(mime, if (mime.startsWith("text/") || extension in setOf("js", "json", "svg")) "UTF-8" else null,
            200, "OK", mapOf("X-Content-Type-Options" to "nosniff"), file.inputStream())
    }.getOrElse { denied() }

    private fun denied() = WebResourceResponse("text/plain", "UTF-8", 403, "Forbidden", emptyMap(), ByteArrayInputStream(ByteArray(0)))

    private fun navigate(url: String, mainFrame: Boolean): Boolean {
        val target = safeUrl(url) ?: return true
        if (disposed) return true
        // Never replay a subframe navigation into the main frame. Safe subframes load normally.
        if (!mainFrame) return false
        val request = ++generation
        if (node.props["on_url"] == null || node.props["on_url"] == false) return false
        node.request("on_url", arrayOf(publicUrl(target))) { result ->
            if (!disposed && generation == request && result != true) {
                // Explicit loadUrl does not re-enter shouldOverrideUrlLoading for this request.
                safeUrl(target)?.let(view::loadUrl)
            }
        }
        return true
    }

    private fun load(url: String) {
        generation++
        val safe = safeUrl(url)
        if (safe != null) view.loadUrl(safe)
        else {
            node.props["_webError"] = "不允许访问此网页资源"
            node.event("on_error", "不允许访问此网页资源")
        }
    }

    fun update() {
        val html = node.props["html"] as? String
        val url = node.props["url"] as? String ?: ""
        if (!initialized || html != lastHtml || url != lastUrl) {
            val htmlChanged = !initialized || html != lastHtml
            initialized = true
            lastHtml = html
            lastUrl = url
            if (html != null && htmlChanged) {
                generation++
                view.loadDataWithBaseURL("$webOrigin/package/index.html", html, "text/html", "UTF-8", null)
            } else if (url.isNotBlank()) load(url)
            else if (html == null) {
                generation++
                view.loadDataWithBaseURL("$webOrigin/package/index.html", "", "text/html", "UTF-8", null)
            }
        }
    }

    fun command(command: MiniWidgetCommand) {
        if (disposed) return
        when (command.name) {
            "load" -> load(command.args.firstOrNull()?.toString().orEmpty())
            "eval" -> view.evaluateJavascript(command.args.firstOrNull()?.toString().orEmpty(), null)
            "go_back" -> if (view.canGoBack()) { generation++; view.goBack() }
        }
        publishHistory()
    }

    private fun publishHistory() { node.props["_webCanGoBack"] = view.canGoBack() }

    fun dispose() {
        if (disposed) return
        disposed = true
        generation++
        val history = Bundle()
        view.saveState(history)
        node.props["_webSavedState"] = MiniWebSavedState(webHost, history, lastHtml, lastUrl)
        view.stopLoading()
        view.webViewClient = WebViewClient()
        view.webChromeClient = null
        view.setDownloadListener(null)
        view.onPause()
        (view.parent as? android.view.ViewGroup)?.removeView(view)
        view.removeAllViews()
        view.destroy()
        node.props["_webCanGoBack"] = false
    }
}

@Composable
internal fun MiniWeb(node: MiniNode, modifier: Modifier) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val controller = remember(node, context) { MiniWebController(node, WebView(context)) }
    DisposableEffect(controller) { onDispose { controller.dispose() } }
    DisposableEffect(controller, owner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> controller.view.onPause()
                Lifecycle.Event.ON_RESUME -> controller.view.onResume()
                else -> Unit
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(controller) {
        snapshotFlow { node.pendingWidgetCommands("load", "eval", "go_back") }.collect { commands ->
            commands.forEach(controller::command)
            node.finishWidgetCommands(commands)
        }
    }
    key(controller) {
        AndroidView(factory = { controller.view }, modifier = modifier.fillMaxSize().heightIn(max = 4096.dp),
            update = { controller.update() })
    }
}
