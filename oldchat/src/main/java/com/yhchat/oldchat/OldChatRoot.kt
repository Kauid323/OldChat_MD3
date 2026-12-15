@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package com.yhchat.oldchat

import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.ui.input.nestedscroll.nestedScroll
import com.yhchat.canary.ui.components.AnimatedBottomNavigationBar
import com.yhchat.canary.ui.components.NavigationItem
import com.yhchat.canary.ui.components.rememberScrollAwareNavigationState
import com.yhchat.canary.ui.components.ImageViewer
import com.yhchat.oldchat.cache.Reads
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.yhchat.canary.data.model.Contact
import com.yhchat.canary.data.model.Conversation
import com.yhchat.canary.messaging.ChatProvider
import com.yhchat.canary.ui.chat.ChatActivity
import com.yhchat.oldchat.api.*
import com.yhchat.oldchat.home.*
import com.yhchat.oldchat.social.OldSocialScreen
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
fun OldChatRoot(provider: ChatProvider) {
    val user by provider.account.collectAsStateWithLifecycle()
    var restored by remember { mutableStateOf(false) }
    LaunchedEffect(provider) { provider.restore(); restored = true }
    val context = androidx.compose.ui.platform.LocalContext.current
    val dark = isSystemInDarkTheme()
    val colors = when {
        android.os.Build.VERSION.SDK_INT >= 31 -> if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        dark -> darkColorScheme()
        else -> expressiveLightColorScheme()
    }
    MaterialExpressiveTheme(colorScheme = colors, motionScheme = MotionScheme.expressive()) {
        Surface(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))) {
                val account = user
                when {
                    !restored -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                    account == null -> Box(Modifier.safeDrawingPadding()) { Login(provider) }
                    else -> key(account) { Home(provider, account) }
                }
            }
        }
    }
}

@Composable
private fun Login(provider: ChatProvider) {
    val scope = rememberCoroutineScope()
    var id by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val enabled = !busy && id.isNotBlank() && password.isNotBlank()
    fun submit() {
        if (!enabled || busy) return
        busy = true
        error = null
        scope.launch {
            try { provider.login(id.trim(), password) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = e.message ?: "登录失败" }
            finally { busy = false }
        }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically)) {
        Text("旧聊登录", style = MaterialTheme.typography.headlineLarge)
        PasswordLoginFields(id, password, { id = it }, { password = it }, enabled, ::submit)
        Button(::submit, Modifier.fillMaxWidth(), enabled = enabled) {
            if (busy) CircularProgressIndicator(Modifier.size(20.dp)) else Text("登录")
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
}

private sealed interface Route : java.io.Serializable {
    data class Profile(val id: Long) : Route
    data object Create : Route
    data object Publish : Route
    data object Court : Route
}

@Composable
private fun Home(provider: ChatProvider, account: String) {
    val stack = rememberSaveable(account, saver = androidx.compose.runtime.saveable.listSaver<androidx.compose.runtime.snapshots.SnapshotStateList<Route>, Route>(
        save = { it.toList() }, restore = { it.toMutableStateList() }
    )) { mutableStateListOf<Route>() }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val route = stack.lastOrNull()
    val back: () -> Unit = { if (stack.isNotEmpty()) stack.removeAt(stack.lastIndex) }
    val profile: (Long) -> Unit = { if (it > 0) stack.add(Route.Profile(it)) }
    val context = androidx.compose.ui.platform.LocalContext.current
    val open: (String, Int, String, String?) -> Unit = { id, type, name, avatar ->
        ChatActivity.start(context, account, id, type, name, avatar)
    }
    val access = remember(account) { provider.access(account) }
    val court = remember(access) { CourtStore(access) }
    val publish: () -> Unit = { if (stack.lastOrNull() != Route.Publish) stack.add(Route.Publish) }
    var miniApp by remember(account) { mutableStateOf<com.yhchat.oldchat.miniapp.MiniPackage?>(null) }
    BackHandler(route == null && tab != 0) { tab = 0 }
    BackHandler(route != null, back)
    key(route) {
        when (route) {
            Route.Create -> OldCreateGroupScreen(account, onBack = { if (stack.lastOrNull() == Route.Create) back() },
                onOpenChat = { id, name -> back(); open(id, 2, name, null) },
                model = androidx.lifecycle.viewmodel.compose.viewModel(key = "create:$account:${remember { java.util.UUID.randomUUID() }}"))
            Route.Court -> Box(Modifier.safeDrawingPadding()) { CourtScreen(court, back) }
            Route.Publish -> com.yhchat.oldchat.social.PublishMomentScreen(account, back)
            is Route.Profile -> OldSocialScreen(account, route.id, back,
                { id, name, avatar -> open(id, 1, name.orEmpty(), avatar) }, profile, { urls, index, close -> ImageViewer(urls, index, close) }, publish)
            null -> Box(Modifier.fillMaxSize()) {
                val navigationState = rememberScrollAwareNavigationState()
                val scrollConnection = remember(navigationState) { navigationState.nestedScrollConnection() }
                LaunchedEffect(tab, miniApp) { navigationState.show() }
                val tabs = remember { listOf("消息" to Icons.Default.Chat, "联系人" to Icons.Default.People,
                    "朋友圈" to Icons.Default.Public, "小程序" to Icons.Default.Apps, "我的" to Icons.Default.Person)
                    .mapIndexed { index, (title, icon) -> NavigationItem(index.toString(), title, icon) }
                }
                        val bottomPadding by animateDpAsState(
                            targetValue = if (navigationState.isVisible && miniApp == null) 80.dp else 0.dp,
                            animationSpec = tween(
                                durationMillis = 400,
                                easing = LinearOutSlowInEasing
                            ),
                            label = "contentBottomPadding"
                        )
                val content = if (miniApp == null) Modifier.nestedScroll(scrollConnection).padding(bottom = bottomPadding)
                    else Modifier.safeDrawingPadding()
                Box(Modifier.fillMaxSize().then(content)) {
                    when (tab) {
                        0, 1 -> key(tab) { Directory(provider, account, tab == 1, open, profile, { stack.add(Route.Create) }) }
                        2 -> OldSocialScreen(account, null, null, { id, name, avatar -> open(id, 1, name.orEmpty(), avatar) },
                            profile, { urls, index, close -> ImageViewer(urls, index, close) }, publish)
                        3 -> com.yhchat.oldchat.miniapp.MiniAppsScreen(account, miniApp, { miniApp = it }) { tab = 0 }
                        else -> Account(provider, account, profile) { stack.add(Route.Court) }
                    }
                }
                if (miniApp == null) AnimatedBottomNavigationBar(
                    currentScreen = tab.toString(), visibleItems = tabs, onScreenChange = { tab = it.toInt() },
                    modifier = Modifier.align(Alignment.BottomCenter), isVisible = navigationState.isVisible
                )
            }
        }
    }
}

@Composable
private fun Directory(provider: ChatProvider, account: String, contacts: Boolean,
    open: (String, Int, String, String?) -> Unit, profile: (Long) -> Unit, create: () -> Unit) {
    var dialogs by remember { mutableStateOf<List<Conversation>>(emptyList()) }
    var people by remember { mutableStateOf<List<Contact>>(emptyList()) }
    var selected by remember { mutableStateOf<Conversation?>(null) }
    var loading by remember { mutableStateOf(true) }
    var failure by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    val owner = LocalLifecycleOwner.current
    suspend fun fetchDirectory() {
        if (contacts) people = provider.contacts(account) else dialogs = provider.conversations(account)
    }
    suspend fun load(force: Boolean = false) {
        try {
            if (loading) Reads.localOnly { fetchDirectory(); loading = false }
            if (force) Reads.force { fetchDirectory() } else fetchDirectory()
            failure = null
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { failure = e.message ?: "加载失败" }
        finally { loading = false }
    }
    LaunchedEffect(owner, reload) {
        var manual = reload > 0
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            if (contacts) { load(manual); manual = false }
            else provider.updates(account).collect { load(manual); manual = false }
        }
    }
    fun perform(block: suspend () -> Unit) {
        scope.launch {
            try { block(); reload++ }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { failure = e.message ?: "操作失败" }
        }
    }
    var searching by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    val reveal = remember { Animatable(0f) }
    val focus = remember { FocusRequester() }
    val manager = LocalFocusManager.current
    val closeSearch = { searching = false; query = ""; manager.clearFocus() }
    BackHandler(searching) { closeSearch() }
    LaunchedEffect(searching) {
        reveal.animateTo(if (searching) 1f else 0f)
        if (searching) { withFrameNanos { }; focus.requestFocus() }
    }
    Column(Modifier.fillMaxSize()) {
        TopAppBar(title = { Text(if (contacts) "联系人" else "消息") }, actions = {
            IconButton({ searching = !searching; query = "" }) { Icon(Icons.Default.Search, "搜索") }
            IconButton({ reload++ }) { Icon(Icons.Default.Refresh, "刷新") }
            IconButton(create) { Icon(Icons.Default.Add, "创建群聊") }
        })
        ConversationSearchBar(reveal, query, { query = it }, closeSearch, { query = "" }, { manager.clearFocus() },
            focus, if (contacts) "搜索联系人、群聊" else "搜索会话名称、最新消息", searching)
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        failure?.let { Text(it, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error) }
        val filtered = dialogs.filter { it.name.contains(query, true) || it.chatContent.contains(query, true) }
        val groups = people.filter { it.name.contains(query, true) }.groupBy { it.chatType }
        var friendsExpanded by rememberSaveable { mutableStateOf(true) }
        var groupsExpanded by rememberSaveable { mutableStateOf(true) }
        LazyColumn(contentPadding = WindowInsets.navigationBars.only(WindowInsetsSides.Bottom).asPaddingValues()) {
            if (contacts) {
                for (type in listOf(1, 2)) {
                    val rows = groups[type].orEmpty()
                    val expanded = if (type == 1) friendsExpanded else groupsExpanded
                    item { ContactGroupHeader(if (type == 1) "好友" else "群聊", rows.size, expanded, {
                        if (type == 1) friendsExpanded = !friendsExpanded else groupsExpanded = !groupsExpanded
                    }) }
                    if (expanded) items(rows, key = { it.chatId }) { row ->
                        ContactItem(row, profile, { perform { open(provider.resolveChat(account, row), type, row.name, row.avatarUrl) } })
                    }
                }
            } else {
                if (filtered.isEmpty() && !loading && failure == null) item {
                    Text(if (query.isEmpty()) "暂无会话" else "没有匹配的会话", Modifier.padding(16.dp))
                }
                items(filtered, key = { it.chatId }) { row ->
                    ConversationItem(row, onClick = { open(row.chatId, row.chatType, row.name, row.avatarUrl) }, onLongClick = { selected = row })
                }
            }
        }
    }
    selected?.let { row -> ConversationMenuDialog(row, false, { selected = null }, null, null,
        { perform { provider.setMuted(row.chatId, row.doNotDisturb != 1) } },
        { perform { provider.markConversationRead(row.chatId) } }) }
}

@Composable
private fun Account(provider: ChatProvider, account: String, profile: (Long) -> Unit, openCourt: () -> Unit) {
    val scope = rememberCoroutineScope()
    val access = remember(account) { provider.access(account) }
    var confirm by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).navigationBarsPadding()) {
        TopAppBar(title = { Text("我的") })
        TextButton({ profile(account.substringAfter(':').toLong()) }) { Text("个人资料与朋友圈") }
        Surface(onClick = openCourt, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.secondaryContainer) {
            Row(Modifier.padding(18.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Icon(Icons.Default.Gavel, null, Modifier.size(28.dp))
                Column(Modifier.weight(1f)) {
                    Text("公共法庭", style = MaterialTheme.typography.titleMedium)
                    Text("案件进度与审判员列表", style = MaterialTheme.typography.bodyMedium)
                }
                Icon(Icons.Default.ChevronRight, null)
            }
        }
        OldAccountPanel(access) { }
        OutlinedButton({ confirm = true }, Modifier.padding(16.dp)) { Text("退出登录") }
    }
    if (confirm) AlertDialog({ confirm = false }, title = { Text("退出旧聊登录？") },
        confirmButton = { TextButton({ scope.launch { provider.logout() } }) { Text("退出") } },
        dismissButton = { TextButton({ confirm = false }) { Text("取消") } })
}
