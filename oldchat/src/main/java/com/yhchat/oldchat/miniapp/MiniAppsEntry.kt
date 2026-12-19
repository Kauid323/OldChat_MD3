@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package com.yhchat.oldchat.miniapp

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Storefront
import com.yhchat.oldchat.MiniStoreActivity
import com.yhchat.oldchat.destination
import com.yhchat.oldchat.startReport
import com.yhchat.oldchat.api.miniAppEntry
import androidx.compose.ui.text.font.FontWeight
import coil.compose.AsyncImage
import kotlinx.coroutines.*

internal class LibraryState {
    var packages by mutableStateOf(emptyList<MiniPackage>())
    var loaded by mutableStateOf(false)
}

@Composable
internal fun MiniAppsScreen(provider: com.yhchat.canary.messaging.ChatProvider, account: String, library: LibraryState, pkg: MiniPackage?, onSelect: (MiniPackage?) -> Unit, onBack: () -> Unit) {
    androidx.activity.compose.BackHandler(enabled = pkg == null, onBack = onBack)
    val screens = rememberSaveableStateHolder()
    Surface(Modifier.fillMaxSize()) {
        Crossfade(pkg, Modifier.fillMaxSize(), animationSpec = tween(210), label = "miniLaunch") { current ->
            if (current == null) screens.SaveableStateProvider("library") { library.Library(provider, account, onBack, onSelect) }
            else MiniAppPlayer(provider, account, current) { onSelect(null) }
        }
    }
}


@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LibraryState.Library(provider: com.yhchat.canary.messaging.ChatProvider, account: String,
    close: () -> Unit, launch: (MiniPackage) -> Unit) {
    val context = LocalContext.current.applicationContext
    val store = remember(account) { MiniPackages(context, account) }
    val access = remember(provider, account) { provider.access(account) }
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var removing by remember { mutableStateOf<MiniPackage?>(null) }
    var importing by remember { mutableStateOf(false) }
    var more by remember { mutableStateOf(false) }
    var credentials by remember { mutableStateOf(false) }
    var updates by remember { mutableStateOf(false) }
    var guide by remember { mutableStateOf(false) }
    var publish by remember { mutableStateOf(false) }
    var publishTarget by remember { mutableStateOf<MiniPackage?>(null) }
    fun refresh(openId: String? = null, action: () -> Unit = {}) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                packages = withContext(Dispatchers.IO) { action(); store.installed() }
                loaded = true
                packages.firstOrNull { it.id == openId }?.let(launch)
            }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = e.message ?: "读取小程序失败" }
            finally { busy = false }
        }
    }
    LaunchedEffect(store) { if (!loaded) refresh() }
    val market = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        refresh(it.data?.getStringExtra("open"))
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) refresh(action = {
            require(uri.scheme == "content") { "请从系统文件选择器选择小程序包" }
            checkNotNull(context.contentResolver.openInputStream(uri)) { "无法读取文件" }.use { store.install(it) }
        })
    }
    Scaffold(
        topBar = {
            TopAppBar(title = { Text("小程序", style = MaterialTheme.typography.headlineSmall) }, navigationIcon = {
                IconButton(onClick = close) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") }
            }, actions = {
                IconButton(enabled = !busy, onClick = { publishTarget = null; publish = true }) {
                    Icon(Icons.Default.CloudUpload, "上架小程序")
                }
                FilledTonalButton(enabled = !busy, onClick = { market.launch(context.destination<MiniStoreActivity>(account)) }) {
                    Icon(Icons.Default.Storefront, null); Spacer(Modifier.width(6.dp)); Text("小程序商店")
                }
            })
        },
        floatingActionButton = {
            Box {
                ExtendedFloatingActionButton(text = { Text("更多") }, icon = { Icon(Icons.Default.MoreVert, null) },
                    onClick = { if (!busy) more = true })
                DropdownMenu(more && !busy, { more = false }) {
                    DropdownMenuItem(text = { Text("上架小程序") }, onClick = { more = false; publishTarget = null; publish = true })
                    DropdownMenuItem(text = { Text("我发布的小程序") }, onClick = {
                        more = false
                        market.launch(context.destination<MiniStoreActivity>(account).putExtra("tab", 2))
                    })
                    DropdownMenuItem(text = { Text("开发者开放凭证") }, onClick = { more = false; credentials = true })
                    DropdownMenuItem(text = { Text("导入本地 .cip 包（导入小程序）") }, onClick = { more = false; importing = true })
                    DropdownMenuItem(text = { Text("检测全部更新") }, onClick = { more = false; updates = true })
                    DropdownMenuItem(text = { Text("打造你自己的小程序") }, onClick = { more = false; guide = true })
                }
            }
        }
    ) { insets ->
        LazyColumn(Modifier.fillMaxSize().padding(insets), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 112.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (busy) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            error?.let { message -> item {
                Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.errorContainer) {
                    Column(Modifier.fillMaxWidth().padding(16.dp)) {
                        Text(message)
                        TextButton(onClick = { refresh() }, enabled = !busy) { Text("重新读取") }
                    }
                }
            } }
            if (loaded && packages.isEmpty() && !busy) item {
                Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = RoundedCornerShape(32.dp)) {
                    Column(Modifier.fillMaxWidth().padding(28.dp), horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        Icon(Icons.Default.Apps, null, Modifier.size(64.dp))
                        Text("还没有小程序", style = MaterialTheme.typography.headlineSmall)
                        Text("点击右下角「更多」导入本地 .cip 文件，或前往小程序商店安装。", style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
            if (packages.isNotEmpty()) item {
                Text("已安装 · ${packages.size}", Modifier.padding(8.dp), style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary)
            }
            items(packages, key = { it.id }, contentType = { "package" }) { pkg ->
                Surface(onClick = { launch(pkg) }, enabled = !busy, shape = MaterialTheme.shapes.extraLarge,
                    color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth().animateItem()) {
                    Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        Surface(Modifier.size(58.dp), shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.tertiaryContainer) {
                            if (pkg.icon != null) AsyncImage(pkg.icon, null, Modifier.fillMaxSize())
                            else Box(contentAlignment = Alignment.Center) { Text(pkg.name.take(1), style = MaterialTheme.typography.titleLarge) }
                        }
                        Column(Modifier.weight(1f)) {
                            Text(pkg.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            Text(listOf(pkg.versionName, pkg.description).filter { it.isNotBlank() }.joinToString(" · "),
                                maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Box {
                            var showMenu by remember { mutableStateOf(false) }
                            IconButton({ showMenu = true }, enabled = !busy) { Icon(Icons.Default.MoreVert, "管理 ${pkg.name}") }
                            DropdownMenu(showMenu, { showMenu = false }) {
                                DropdownMenuItem({ Text("上架到商店") },
                                    { showMenu = false; publishTarget = pkg; publish = true })
                                DropdownMenuItem({ Text("卸载", color = MaterialTheme.colorScheme.error) },
                                    { showMenu = false; removing = pkg })
                            }
                        }
                    }
                }
            }
        }
    }
    if (importing) AlertDialog(onDismissRequest = { importing = false }, title = { Text("导入本地小程序") },
        text = { Text("只导入可信来源的包。相同 ID 的包会替换已安装版本，并可读取该小程序保存的数据。") },
        confirmButton = { TextButton(onClick = { importing = false; picker.launch(arrayOf("*/*")) }) { Text("选择文件") } },
        dismissButton = { TextButton(onClick = { importing = false }) { Text("取消") } })
    if (credentials) MiniAppDeveloperDialog(access) { credentials = false }
    if (updates) MiniAppUpdatesDialog(access, packages, store, onChanged = { refresh() }, onClose = { updates = false })
    if (guide) MiniAppCreateGuide(onImport = { importing = true }, onCredentials = { credentials = true }, onClose = { guide = false })
    if (publish) MiniAppPublishDialog(access, packages, store, initial = publishTarget,
        onClose = { publish = false; publishTarget = null }, onPublished = { refresh() })
    removing?.let { pkg ->
        AlertDialog(onDismissRequest = { removing = null }, title = { Text("卸载${pkg.name}？") },
            text = { Text("本地数据会保留，重新安装相同 ID 的包后仍可读取。") },
            confirmButton = { TextButton(onClick = { removing = null; refresh { store.remove(pkg) } }) { Text("卸载") } },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("取消") } })
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MiniAppPlayer(provider: com.yhchat.canary.messaging.ChatProvider, account: String, pkg: MiniPackage,
    appDepth: Int = 1, launch: org.json.JSONObject = org.json.JSONObject(), finished: (Any?) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val finishedState = rememberUpdatedState(finished)
    var generation by remember { mutableIntStateOf(0) }
    var keepInBackground by remember { mutableStateOf(false) }
    var backgroundAllowed by remember(account, pkg.id) {
        mutableStateOf(MiniAppBackgroundPrefs.isAllowed(context, account, pkg.id))
    }
    var showMenu by remember { mutableStateOf(false) }
    var showAbout by remember { mutableStateOf(false) }
    val exitRef = remember { mutableStateOf<((Any?) -> Unit)?>(null) }
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    val runtime = remember(pkg, generation, provider, account) {
        MiniAppRuntimeStore.take(account, pkg) ?: MiniRuntime(context, pkg, provider, account,
            { keyboard?.hide() }, { finishedState.value(null) }, launch = launch,
            onResult = { result -> exitRef.value?.invoke(result) })
    }
    SideEffect {
        runtime.setResultCallback { result -> exitRef.value?.invoke(result) }
    }
    fun forceClose() {
        keepInBackground = false
        MiniAppRuntimeStore.remove(account, pkg.id)?.dispose()
        runtime.dispose()
        finishedState.value(null)
    }
    fun minimizeOrClose() {
        if (backgroundAllowed && !runtime.isClosed) {
            keepInBackground = true
            runtime.signal("pause")
            runtime.setResultCallback(null)
            MiniAppRuntimeStore.put(account, pkg, runtime)
            finishedState.value(null)
        } else forceClose()
    }
    fun restart() {
        keepInBackground = false
        MiniAppRuntimeStore.remove(account, pkg.id)?.dispose()
        runtime.dispose()
        generation++
    }
    exitRef.value = { result ->
        if (backgroundAllowed && !runtime.isClosed) {
            keepInBackground = true
            runtime.signal("pause")
            runtime.setResultCallback(null)
            MiniAppRuntimeStore.put(account, pkg, runtime)
            finishedState.value(null)
        } else {
            MiniAppRuntimeStore.remove(account, pkg.id)?.dispose()
            runtime.dispose()
            finishedState.value(result)
        }
    }
    var child by remember(runtime) { mutableStateOf<Pair<MiniPackage, MiniAppLaunch>?>(null) }
    val openRequest = runtime.openRequest
    LaunchedEffect(runtime, openRequest) {
        if (openRequest != null) {
            if (appDepth >= 5) runtime.finishOpen(openRequest, false, null, "最多同时打开五个小程序")
            else try {
                val installed = withContext(Dispatchers.IO) { MiniPackages(context, account).installed() }
                    .firstOrNull { it.id == openRequest.request.appId }
                if (installed == null) runtime.finishOpen(openRequest, false, null, "目标小程序尚未安装")
                else { runtime.signal("pause"); child = installed to openRequest }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { runtime.finishOpen(openRequest, false, null, e.message ?: "打开小程序失败") }
        }
    }
    val fileRequest = runtime.picker
    var showLogs by remember(runtime) { mutableStateOf(false) }
    var pendingPick by remember { mutableStateOf<MiniPick?>(null) }
    var cameraUri by remember { mutableStateOf<android.net.Uri?>(null) }
    val documents = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> pendingPick?.answer?.invoke(uri, null); pendingPick = null }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        pendingPick?.answer?.invoke(cameraUri?.takeIf { ok }, null); pendingPick = null; cameraUri = null
    }
    val microphone = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { runtime.recordPermissionRequested = false }
    LaunchedEffect(runtime.recordPermissionRequested) {
        if (runtime.recordPermissionRequested) microphone.launch(android.Manifest.permission.RECORD_AUDIO)
    }
    LaunchedEffect(fileRequest) {
        fileRequest?.let { request ->
            pendingPick = request
            try {
                if (request.kind == "camera") {
                    cameraUri = runtime.prepareCamera()
                    camera.launch(requireNotNull(cameraUri))
                } else documents.launch(arrayOf(if (request.kind == "image") "image/*" else request.mime))
            } catch (e: Exception) { request.answer(null, e.message ?: "无法打开选择器"); pendingPick = null }
        }
    }
    LaunchedEffect(runtime.reloadRequested) { if (runtime.reloadRequested) restart() }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(runtime) {
        val wasStarted = runtime.isStarted
        runtime.start()
        if (wasStarted) {
            if (launch.length() > 0) runtime.updateLaunch(launch)
            runtime.signal("resume")
        }
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME && child == null) runtime.signal("resume")
            if (event == androidx.lifecycle.Lifecycle.Event.ON_PAUSE) runtime.signal("pause")
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            if (!runtime.isClosed && !keepInBackground) {
                if (backgroundAllowed) {
                    keepInBackground = true
                    runtime.signal("pause")
                    runtime.setResultCallback(null)
                    MiniAppRuntimeStore.put(account, pkg, runtime)
                } else {
                    MiniAppRuntimeStore.remove(account, pkg.id)?.takeIf { it === runtime }?.dispose()
                    runtime.dispose()
                }
            }
        }
    }
    child?.let { (childPackage, request) ->
        key(request) {
            MiniAppPlayer(provider, account, childPackage, appDepth + 1, request.request.launch) { result ->
                child = null
                runtime.finishOpen(request, true, result, null)
                runtime.signal("resume")
            }
        }
        return
    }
    val outerScheme = MaterialTheme.colorScheme
    val dark = outerScheme.background.luminance() < 0.5f
    val theme by runtime.hostServices.theme.collectAsState()
    SideEffect { runtime.hostServices.updateInheritedTheme(miniThemeFromScheme(outerScheme, dark)) }
    CompositionLocalProvider(LocalMiniTheme provides theme, LocalMiniPackageDirectory provides pkg.dir) {
    MaterialTheme(colorScheme = theme.applyTo(outerScheme)) {
    val page = runtime.page
    val error = runtime.errorText
    val back: () -> Unit = {
        if (error != null || page == null || runtime.depth <= 1) minimizeOrClose()
        else runtime.signal("back")
    }
    androidx.activity.compose.BackHandler(onBack = back)
    Column(Modifier.fillMaxSize().imePadding()) {
        if (page?.props?.get("topbar") != false) TopAppBar(title = {
            Column {
                Crossfade(page?.props?.get("title") as? String ?: pkg.name, animationSpec = tween(180), label = "miniTitle") {
                    Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                (page?.props?.get("subtitle") as? String)?.let { Text(it, style = MaterialTheme.typography.labelSmall, maxLines = 1) }
            }
        }, navigationIcon = { IconButton(onClick = back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") } }, actions = {
            if (page != null) (page.props["actions"] as? List<*>)?.take(3)?.forEachIndexed { index, action ->
                MiniAppBarAction(action, index) { page.event("_action", index + 1) }
            }
            Box {
                IconButton(onClick = { showMenu = true }) { Icon(Icons.Default.MoreVert, "更多") }
                DropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
                    DropdownMenuItem(
                        text = { Text("转发给朋友") },
                        leadingIcon = { Icon(Icons.Default.Share, null) },
                        onClick = {
                            showMenu = false
                            runtime.hostServices.shareFromMenu(false) { ok, message ->
                                val text = when {
                                    ok -> "已发送给好友"
                                    !message.isNullOrBlank() -> message
                                    else -> null
                                }
                                if (text != null) Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
                            }
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("分享到朋友圈") },
                        leadingIcon = { Icon(Icons.Default.Public, null) },
                        onClick = {
                            showMenu = false
                            runtime.hostServices.shareFromMenu(true) { ok, message ->
                                val text = when {
                                    ok -> "已分享到朋友圈"
                                    !message.isNullOrBlank() -> message
                                    else -> null
                                }
                                if (text != null) Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
                            }
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("举报") },
                        leadingIcon = { Icon(Icons.Default.Flag, null) },
                        onClick = {
                            showMenu = false
                            val storeId = pkg.storeId
                            if (storeId > 0L) {
                                context.startReport(account, "miniapp", storeId, 0L, pkg.name, "包名：${pkg.id}")
                            } else scope.launch {
                                try {
                                    val id = provider.access(account).miniAppEntry(pkg.id).id.toLongOrNull() ?: 0L
                                    if (id > 0L) context.startReport(account, "miniapp", id, 0L, pkg.name, "包名：${pkg.id}")
                                    else Toast.makeText(context, "该小程序缺少商店信息，暂无法举报", Toast.LENGTH_SHORT).show()
                                } catch (e: CancellationException) { throw e }
                                catch (e: Exception) {
                                    Toast.makeText(context, e.message ?: "无法获取小程序信息", Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                    )
                    HorizontalDivider()
                    DropdownMenuItem(
                        text = { Text("重新进入") },
                        leadingIcon = { Icon(Icons.Default.Replay, null) },
                        onClick = {
                            showMenu = false
                            restart()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("运行日志") },
                        leadingIcon = { Icon(Icons.Default.Description, null) },
                        onClick = {
                            showMenu = false
                            showLogs = true
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("关于") },
                        leadingIcon = { Icon(Icons.Default.Info, null) },
                        onClick = {
                            showMenu = false
                            showAbout = true
                        }
                    )
                    HorizontalDivider()
                    DropdownMenuItem(
                        text = { Text(if (backgroundAllowed) "关闭后台运行权限" else "允许后台运行") },
                        leadingIcon = {
                            Icon(if (backgroundAllowed) Icons.Default.Pause else Icons.Default.PlayArrow, null)
                        },
                        onClick = {
                            showMenu = false
                            val next = !backgroundAllowed
                            backgroundAllowed = next
                            MiniAppBackgroundPrefs.setAllowed(context, account, pkg.id, next)
                            Toast.makeText(
                                context,
                                if (next) "已允许「${pkg.name}」退出后在后台运行"
                                else "已关闭「${pkg.name}」后台运行权限",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("关闭小程序") },
                        leadingIcon = { Icon(Icons.Default.Close, null) },
                        onClick = {
                            showMenu = false
                            forceClose()
                        }
                    )
                }
            }
        })
        when {
            error != null -> Column(Modifier.padding(16.dp)) {
                Text("小程序运行出错", style = MaterialTheme.typography.titleMedium)
                Button(onClick = { restart() }) { Text("重新加载") }
                Text(error, maxLines = 15, overflow = TextOverflow.Ellipsis)
            }
            page == null -> ContainedLoadingIndicator(Modifier.align(Alignment.CenterHorizontally))
            else -> MiniTransition(page, runtime.depth, Modifier.weight(1f).fillMaxWidth(), page.props["animate"] != false)
        }
    }
    runtime.prompt?.let { request -> key(request) { Prompt(request) } }
    runtime.loading?.let { message -> AlertDialog(onDismissRequest = {}, title = { Text(message) },
        text = { CircularProgressIndicator() }, confirmButton = {}) }
    if (showLogs) AlertDialog(onDismissRequest = { showLogs = false }, title = { Text("运行日志") }, text = {
        LazyColumn(Modifier.heightIn(max = 400.dp)) { items(runtime.logs.toList()) { Text(it, style = MaterialTheme.typography.bodySmall) } }
    }, confirmButton = { TextButton({ showLogs = false }) { Text("关闭") } },
        dismissButton = { TextButton({ showLogs = false; restart() }) { Text("重新进入") } })
    if (showAbout) AlertDialog(
        onDismissRequest = { showAbout = false },
        title = { Text("关于小程序") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(pkg.name, style = MaterialTheme.typography.titleLarge)
                Text("包名：${pkg.id}")
                Text("版本：${pkg.versionName}（${pkg.version}）")
                if (pkg.author.isNotBlank()) Text("作者：${pkg.author}")
                if (pkg.description.isNotBlank()) Text(pkg.description)
                Text("来源：${when (pkg.source) { "store" -> "小程序商店"; "builtin" -> "内置"; else -> "本地导入" }}",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (pkg.storeId > 0L) Text("商店 ID：${pkg.storeId}", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = { TextButton({ showAbout = false }) { Text("知道了") } }
    )
    MiniHostDialogs(runtime.hostServices)
    }
    }
}

@Composable
private fun MiniAppBarAction(action: Any?, index: Int, onClick: () -> Unit) {
    val spec = action as? Map<*, *>
    val text = spec?.get("text")?.toString().orEmpty()
    val iconName = spec?.get("icon")?.toString().orEmpty()
    // Text-only actions retain their labels, except recognizable tool glyphs.
    // Bare identifiers from older bridges still resolve.
    val icon = miniMaterialIcon(if (spec == null) action?.toString().orEmpty() else iconName)
        ?: text.takeIf { iconName.isBlank() && it.isNotBlank() && it.none { c -> c.isLetterOrDigit() } }
            ?.let(::miniMaterialIcon)
    val fallback = text.ifBlank { iconName }.ifBlank { action?.takeIf { spec == null }?.toString().orEmpty() }
        .ifBlank { "操作 ${index + 1}" }
    if (icon != null) {
        val description = spec?.get("description")?.toString()?.takeIf { it.isNotBlank() }
            ?: text.takeIf { it.isNotBlank() }?.let { miniMaterialIcon(it)?.description ?: it }
            ?: icon.description
        IconButton(onClick = onClick) { Icon(icon.image, contentDescription = description) }
    } else {
        TextButton(onClick = onClick, modifier = Modifier.widthIn(max = 120.dp)) {
            Text(fallback, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun Prompt(request: MiniPrompt) {
    var value by remember { mutableStateOf(request.text) }
    val cancel = { request.answer(if (request.kind == "confirm") false else null) }
    AlertDialog(onDismissRequest = { if (request.cancelable) cancel() }, title = { Text(request.title) }, text = {
        Column {
            if (request.message.isNotEmpty()) Text(request.message)
            if (request.kind == "prompt") OutlinedTextField(value, { value = it.take(request.max) }, placeholder = { Text(request.hint) })
            request.view?.let { MiniWidget(it, Modifier.fillMaxWidth().heightIn(max = 360.dp)) }
            LazyColumn(Modifier.heightIn(max = 320.dp)) {
                items(request.choices.size) { i -> TextButton(onClick = { request.answer(i + 1) }, modifier = Modifier.fillMaxWidth()) { Text(request.choices[i]) } }
            }
        }
    }, confirmButton = {
        if (request.kind == "dialog") Row {
            request.buttons.forEachIndexed { i, label -> TextButton({ request.answer(i + 1) }) { Text(label) } }
        } else if (request.choices.isEmpty()) TextButton(onClick = { request.answer(if (request.kind == "prompt") value.trim() else true) }) { Text(request.ok) }
    }, dismissButton = { if (request.kind !in listOf("alert", "dialog")) TextButton(onClick = cancel) { Text(request.cancel) } })
}
