@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package com.yhchat.oldchat.miniapp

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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Storefront
import com.yhchat.oldchat.MiniStoreActivity
import com.yhchat.oldchat.destination
import androidx.compose.ui.text.font.FontWeight
import coil.compose.AsyncImage
import kotlinx.coroutines.*

internal class LibraryState {
    var packages by mutableStateOf(emptyList<MiniPackage>())
    var loaded by mutableStateOf(false)
}

@Composable
internal fun MiniAppsScreen(account: String, library: LibraryState, pkg: MiniPackage?, onSelect: (MiniPackage?) -> Unit, onBack: () -> Unit) {
    androidx.activity.compose.BackHandler(enabled = pkg == null, onBack = onBack)
    val screens = rememberSaveableStateHolder()
    Surface(Modifier.fillMaxSize()) {
        Crossfade(pkg, Modifier.fillMaxSize(), animationSpec = tween(210), label = "miniLaunch") { current ->
            if (current == null) screens.SaveableStateProvider("library") { library.Library(account, onBack, onSelect) }
            else Player(current) { onSelect(null) }
        }
    }
}


@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LibraryState.Library(account: String, close: () -> Unit, launch: (MiniPackage) -> Unit) {
    val context = LocalContext.current.applicationContext
    val store = remember(account) { MiniPackages(context, account) }
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var removing by remember { mutableStateOf<MiniPackage?>(null) }
    var importing by remember { mutableStateOf(false) }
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
                FilledTonalButton(enabled = !busy, onClick = { market.launch(context.destination<MiniStoreActivity>(account)) }) {
                    Icon(Icons.Default.Storefront, null); Spacer(Modifier.width(6.dp)); Text("小程序商店")
                }
            })
        },
        floatingActionButton = {
            if (!busy && packages.isNotEmpty()) ExtendedFloatingActionButton(
                text = { Text("导入小程序") }, icon = { Icon(Icons.Default.Add, null) }, onClick = { importing = true })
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
                        Text("从设备选择 .cip 文件，导入后就可以在这里打开。", style = MaterialTheme.typography.bodyMedium)
                        Button({ importing = true }, Modifier.heightIn(min = 52.dp)) {
                            Icon(Icons.Default.Add, null)
                            Spacer(Modifier.width(8.dp))
                            Text("导入小程序")
                        }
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
    removing?.let { pkg ->
        AlertDialog(onDismissRequest = { removing = null }, title = { Text("卸载${pkg.name}？") },
            text = { Text("本地数据会保留，重新安装相同 ID 的包后仍可读取。") },
            confirmButton = { TextButton(onClick = { removing = null; refresh { store.remove(pkg) } }) { Text("卸载") } },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("取消") } })
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Player(pkg: MiniPackage, close: () -> Unit) {
    val context = LocalContext.current.applicationContext
    var generation by remember { mutableIntStateOf(0) }
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    val runtime = remember(pkg, generation) { MiniRuntime(context, pkg, { keyboard?.hide() }, close) }
    DisposableEffect(runtime) {
        runtime.start()
        onDispose { runtime.dispose() }
    }
    val page = runtime.page
    val error = runtime.errorText
    val back: () -> Unit = { if (error != null || page == null) close() else runtime.signal("back") }
    androidx.activity.compose.BackHandler(onBack = back)
    Column(Modifier.fillMaxSize().imePadding()) {
        TopAppBar(title = {
            Column {
                Crossfade(page?.props?.get("title") as? String ?: pkg.name, animationSpec = tween(180), label = "miniTitle") {
                    Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                (page?.props?.get("subtitle") as? String)?.let { Text(it, style = MaterialTheme.typography.labelSmall, maxLines = 1) }
            }
        }, navigationIcon = { IconButton(onClick = back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") } }, actions = {
            if (page != null) (page.props["actions"] as? List<*>)?.take(3)?.forEachIndexed { index, action ->
                TextButton(onClick = { page.event("_action", index + 1) }) { Text(action.toString().take(6)) }
            }
            IconButton(onClick = close) { Icon(Icons.Default.Close, "关闭小程序") }
        })
        when {
            error != null -> Column(Modifier.padding(16.dp)) {
                Text("小程序运行出错", style = MaterialTheme.typography.titleMedium)
                Button(onClick = { generation++ }) { Text("重新加载") }
                Text(error, maxLines = 15, overflow = TextOverflow.Ellipsis)
            }
            page == null -> ContainedLoadingIndicator(Modifier.align(Alignment.CenterHorizontally))
            else -> MiniTransition(page, runtime.depth, Modifier.weight(1f).fillMaxWidth(), page.props["animate"] != false)
        }
    }
    runtime.prompt?.let { request -> key(request) { Prompt(request) } }
}

@Composable
private fun Prompt(request: MiniPrompt) {
    var value by remember { mutableStateOf(request.text) }
    val cancel = { request.answer(if (request.kind == "confirm") false else null) }
    AlertDialog(onDismissRequest = cancel, title = { Text(request.title) }, text = {
        Column {
            if (request.message.isNotEmpty()) Text(request.message)
            if (request.kind == "prompt") OutlinedTextField(value, { value = it.take(request.max) }, placeholder = { Text(request.hint) })
            LazyColumn(Modifier.heightIn(max = 320.dp)) {
                items(request.choices.size) { i -> TextButton(onClick = { request.answer(i + 1) }, modifier = Modifier.fillMaxWidth()) { Text(request.choices[i]) } }
            }
        }
    }, confirmButton = {
        if (request.choices.isEmpty()) TextButton(onClick = { request.answer(if (request.kind == "prompt") value else true) }) { Text(request.ok) }
    }, dismissButton = { if (request.kind != "alert") TextButton(onClick = cancel) { Text(request.cancel) } })
}
