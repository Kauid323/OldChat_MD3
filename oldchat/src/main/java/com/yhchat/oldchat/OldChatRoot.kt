@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package com.yhchat.oldchat

import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.Crossfade
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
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
import androidx.compose.ui.graphics.luminance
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
import com.yhchat.oldchat.notifications.NotificationBell
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
fun OldChatRoot(provider: ChatProvider) {
    val user by provider.account.collectAsStateWithLifecycle()
    var restored by remember { mutableStateOf(false) }
    LaunchedEffect(provider) { provider.restore(); restored = true }
    com.yhchat.canary.ui.theme.YhchatCanaryTheme {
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

@Composable
private fun Home(provider: ChatProvider, account: String) {
    var tab by rememberSaveable(account) { mutableIntStateOf(0) }
    val context = androidx.compose.ui.platform.LocalContext.current
    val profile: (Long) -> Unit = { if (it > 0) context.startActivity(context.destination<UserDetailActivity>(account).putExtra("peer", it)) }
    val open: (String, Int, String, String?) -> Unit = { id, type, name, avatar ->
        ChatActivity.start(context, account, id, type, name, avatar)
    }
    var miniApp by remember(account) { mutableStateOf<com.yhchat.oldchat.miniapp.MiniPackage?>(null) }
    val scope = rememberCoroutineScope()
    val panel = remember(account, provider) { AccountPanelState(provider.access(account), scope) }
    // Keep extraction alive outside the tab Crossfade. Re-entering My Account must start
    // with its existing palette, not animate from the system fallback a second time.
    val avatarColors by rememberAvatarCardColors(account, panel.avatarReference, panel.avatar,
        MaterialTheme.colorScheme.surface.luminance() < 0.5f)
    val directory = remember(account) { DirectoryState() }
    val library = remember(account) { com.yhchat.oldchat.miniapp.LibraryState() }
    val pages = rememberSaveableStateHolder()
    BackHandler(tab != 0 && miniApp == null) { tab = 0 }
    Box(Modifier.fillMaxSize()) {
        val navigationState = rememberScrollAwareNavigationState()
        val scrollConnection = remember(navigationState) { navigationState.nestedScrollConnection() }
        LaunchedEffect(tab, miniApp) { navigationState.show() }
        val tabs = remember { listOf("消息" to Icons.Default.Chat, "联系人" to Icons.Default.People,
            "朋友圈" to Icons.Default.Public, "小程序" to Icons.Default.Apps, "我的" to Icons.Default.Person)
            .mapIndexed { index, (title, icon) -> NavigationItem(index.toString(), title, icon) }
        }
        val bottomPadding by animateDpAsState(
            targetValue = if (navigationState.isVisible && miniApp == null) 80.dp else 0.dp,
            animationSpec = tween(275, easing = LinearOutSlowInEasing), label = "contentBottomPadding"
        )
        val content = if (miniApp == null) Modifier.nestedScroll(scrollConnection).padding(bottom = bottomPadding)
            else Modifier.safeDrawingPadding()
        Crossfade(tab, Modifier.fillMaxSize().then(content), animationSpec = tween(240), label = "homeTabs") { screen ->
            pages.SaveableStateProvider("$account:$screen") {
                when (screen) {
                    0, 1 -> directory.Directory(provider, account, screen == 1, open, profile,
                        { context.startActivity(context.destination<CreateGroupActivity>(account)) })
                    2 -> OldSocialScreen(account, null, null, { id, name, avatar -> open(id, 1, name.orEmpty(), avatar) },
                        profile, { urls, index, close -> ImageViewer(urls, index, close) })
                    3 -> com.yhchat.oldchat.miniapp.MiniAppsScreen(provider, account, library, miniApp, { miniApp = it }) { tab = 0 }
                    else -> Account(panel, provider, account, avatarColors, profile) { context.startActivity(context.destination<CourtActivity>(account)) }
                }
            }
        }
        AnimatedBottomNavigationBar(
            currentScreen = tab.toString(), visibleItems = tabs, onScreenChange = { if (miniApp == null) tab = it.toInt() },
            modifier = Modifier.align(Alignment.BottomCenter), isVisible = navigationState.isVisible && miniApp == null
        )
    }
}

private class DirectoryState {
    var dialogs by mutableStateOf<List<Conversation>>(emptyList())
    var people by mutableStateOf<List<Contact>>(emptyList())
    var hasDialogs = false
    var hasPeople = false
}

@Composable
private fun DirectoryState.Directory(provider: ChatProvider, account: String, contacts: Boolean,
    open: (String, Int, String, String?) -> Unit, profile: (Long) -> Unit, create: () -> Unit) {
    var selected by remember { mutableStateOf<Conversation?>(null) }
    var loading by remember { mutableStateOf(if (contacts) !hasPeople else !hasDialogs) }
    var failure by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    val owner = LocalLifecycleOwner.current
    val onlineUsers by provider.onlineUsers.collectAsStateWithLifecycle()
    suspend fun fetchDirectory() {
        if (contacts) { people = provider.contacts(account); hasPeople = true }
        else { dialogs = provider.conversations(account); hasDialogs = true }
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
    val context = androidx.compose.ui.platform.LocalContext.current
    val notificationAccess = remember(provider, account) { provider.access(account) }
    var addMenu by remember { mutableStateOf(false) }
    val closeSearch = { searching = false; query = ""; manager.clearFocus() }
    BackHandler(searching) { closeSearch() }
    LaunchedEffect(searching) {
        reveal.animateTo(if (searching) 1f else 0f)
        if (searching) { withFrameNanos { }; focus.requestFocus() }
    }
    Column(Modifier.fillMaxSize()) {
        TopAppBar(title = { Text(if (contacts) "联系人" else "消息") }, actions = {
            IconButton({ searching = !searching; query = "" }) { Icon(Icons.Default.Search, "搜索") }
            NotificationBell(notificationAccess, false) {
                context.startActivity(context.destination<NotificationsActivity>(account))
            }
            IconButton({ reload++ }) { Icon(Icons.Default.Refresh, "刷新") }
            Box {
                IconButton({ addMenu = true }) { Icon(Icons.Default.Add, "添加好友或群聊") }
                DropdownMenu(addMenu, { addMenu = false }) {
                    DropdownMenuItem(text = { Text("发起群聊") }, leadingIcon = { Icon(Icons.Default.GroupAdd, null) },
                        onClick = { addMenu = false; create() })
                    DropdownMenuItem(text = { Text("加入群聊") }, leadingIcon = { Icon(Icons.Default.Groups, null) },
                        onClick = { addMenu = false; context.startActivity(context.destination<GroupDiscoverActivity>(account)) })
                    DropdownMenuItem(text = { Text("添加好友") }, leadingIcon = { Icon(Icons.Default.PersonAdd, null) },
                        onClick = { addMenu = false; context.startActivity(context.destination<AddFriendActivity>(account)) })
                }
            }
        })
        ConversationSearchBar(reveal, query, { query = it }, closeSearch, { query = "" }, { manager.clearFocus() },
            focus, if (contacts) "搜索联系人、群聊" else "搜索会话名称、最新消息", searching)
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        failure?.let { Text(it, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error) }
        val filtered = if (contacts) emptyList() else remember(dialogs, query) {
            if (query.isBlank()) dialogs else dialogs.filter { it.name.contains(query, true) || it.chatContent.contains(query, true) }
        }
        val groups = if (!contacts) emptyMap() else remember(people, query) {
            people.filter { it.name.contains(query, true) }.groupBy { it.chatType }
        }
        var friendsExpanded by rememberSaveable { mutableStateOf(true) }
        var groupsExpanded by rememberSaveable { mutableStateOf(true) }
        LazyColumn(contentPadding = WindowInsets.navigationBars.only(WindowInsetsSides.Bottom).asPaddingValues()) {
            if (contacts) {
                item("discover") {
                    SettingsGroup(items = listOf({ SettingsItemCell(Icons.Default.Explore, "群发现", "搜索公开群或浏览推荐", {
                        context.startActivity(context.destination<GroupDiscoverActivity>(account))
                    }) }))
                }
                for (type in listOf(1, 2)) {
                    val rows = groups[type].orEmpty()
                    val expanded = if (type == 1) friendsExpanded else groupsExpanded
                    item("section:$type", contentType = "header") { ContactGroupHeader(if (type == 1) "好友" else "群聊", rows.size, expanded, {
                        if (type == 1) friendsExpanded = !friendsExpanded else groupsExpanded = !groupsExpanded
                    }) }
                    if (expanded) items(rows, key = { "$type:${it.chatId}" }, contentType = { "contact" }) { row ->
                        Box(Modifier.animateItem()) {
                            ContactItem(row, profile, { perform { open(provider.resolveChat(account, row), type, row.name, row.avatarUrl) } })
                        }
                    }
                }
            } else {
                if (filtered.isEmpty() && !loading && failure == null) item {
                    Text(if (query.isEmpty()) "暂无会话" else "没有匹配的会话", Modifier.padding(16.dp))
                }
                items(filtered, key = { it.chatId }, contentType = { "conversation" }) { row ->
                    Box(Modifier.animateItem()) {
                        ConversationItem(row, onClick = { open(row.chatId, row.chatType, row.name, row.avatarUrl) }, onLongClick = { selected = row },
                            online = row.chatType == 1 && row.peerId in onlineUsers)
                    }
                }
            }
        }
    }
    selected?.let { row -> ConversationMenuDialog(row, false, { selected = null }, null, null,
        { perform { provider.setMuted(row.chatId, row.doNotDisturb != 1) } },
        { perform { provider.markConversationRead(row.chatId) } }) }
}

@Composable
private fun Account(panel: AccountPanelState, provider: ChatProvider, account: String, avatarColors: AvatarCardColors?,
    profile: (Long) -> Unit, openCourt: () -> Unit) {
    val scope = rememberCoroutineScope()
    var confirm by remember { mutableStateOf(false) }
    val context = androidx.compose.ui.platform.LocalContext.current
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val settings = { context.startActivity(context.destination<SettingsActivity>(account)) }
    Scaffold(Modifier.nestedScroll(scroll.nestedScrollConnection), containerColor = MaterialTheme.colorScheme.surfaceContainer,
        topBar = { LargeTopAppBar(title = { Text("我的") }, scrollBehavior = scroll,
            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            actions = {
                IconButton(panel::reload, enabled = !panel.busy) { Icon(Icons.Default.Refresh, "刷新账户") }
                IconButton(settings) { Icon(Icons.Default.Settings, "设置") }
            }) }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(bottom = 20.dp)) {
            panel.OldAccountPanel(provider, account, avatarColors, { profile(account.substringAfter(':').toLong()) }) {
                SettingsGroup(items = listOf(
                    { SettingsItemCell(Icons.Default.Settings, "设置", "外观、聊天与交互、布局和通知", settings) },
                    { SettingsItemCell(Icons.Default.EmojiEmotions, "表情包商店", "逛表情广场、管理我的收藏", {
                        context.startActivity(context.destination<EmojiStoreActivity>(account))
                    }) },
                    { SettingsItemCell(Icons.Default.Gavel, "公共法庭", "查看案件进度和审判员列表", openCourt) }
                ))
            }
            SettingsGroup(items = listOf({ SettingsItemCell(Icons.Default.Logout, "退出登录", "保留本机该账号的缓存", { confirm = true }, true) }))
        }
    }
    if (confirm) AlertDialog({ confirm = false }, title = { Text("退出旧聊登录？") },
        confirmButton = { TextButton({ scope.launch { provider.logout() } }) { Text("退出") } },
        dismissButton = { TextButton({ confirm = false }) { Text("取消") } })
}
