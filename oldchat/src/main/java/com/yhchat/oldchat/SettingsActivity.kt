@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package com.yhchat.oldchat

import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.semantics.Role
import com.yhchat.canary.ui.components.rememberIntPreference
import com.yhchat.canary.ui.chat.ChatComponents.SwipeToQuoteDirection
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.yhchat.canary.ui.components.rememberBooleanPreference
import com.yhchat.canary.ui.components.rememberSharedPreferences
import com.yhchat.canary.ui.components.rememberStringPreference
import com.yhchat.oldchat.api.*
import com.yhchat.canary.messaging.ChatProvider
import com.yhchat.canary.messaging.notifications.ChatNotifications
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class SettingsActivity : AccountActivity() {
    @Composable override fun Content(owner: String) {
        val category = intent.getStringExtra("category")
        if (category == "存储空间") {
            val access = remember(owner) { provider.access(owner) }
            StorageManagementScreen(access, onBack = { finish() }, onFavorites = {
                startActivity(destination<EmojiStoreActivity>(owner).putExtra("favorites", true))
            })
        } else if (category == "详情" || category == "关于") {
            val access = remember(owner) { provider.access(owner) }
            AboutScreen(onBack = { finish() }, onOldChat = {
                val peer = access.findFriendUser("8516939")
                startActivity(destination<UserDetailActivity>(owner).putExtra("peer", peer))
            })
        } else if (category == "通知消息类型") {
            NotificationTypeFilterScreen(onBack = { finish() })
        } else {
            SettingsHomeScreen(category, provider, { finish() }) { startActivity(destination<SettingsActivity>(owner).putExtra("category", it)) }
        }
    }
}

private data class Section(val title: String, val summary: String, val icon: ImageVector)
private val categories = listOf(
    Section("外观", "主题、动态取色、字体与组件大小", Icons.Default.Palette),
    Section("聊天与交互", "动画、消息菜单、滑动引用与引用消息直接跳转", Icons.Default.Forum),
    Section("界面布局", "导航栏、聊天顶栏、输入栏、表情与群成员标识", Icons.Default.Tune),
    Section("网络与通知", "消息通知、后台接收、通知栏回复与省流量模式", Icons.Default.Notifications),
    Section("存储空间", "缓存占用、聊天记录、图片、头像与表情包", Icons.Default.Storage),
    Section("详情", "应用版本、作者、平台账号与开源许可证", Icons.Default.Info)
)

@Composable
private fun SettingsHomeScreen(category: String?, provider: ChatProvider, onBackClick: () -> Unit, open: (String) -> Unit) {
    val context = LocalContext.current
    var search by rememberSaveable { mutableStateOf<String?>(null) }
    var showAccountSwitcher by rememberSaveable { mutableStateOf(false) }
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(rememberTopAppBarState())
    androidx.activity.compose.BackHandler(search != null) { search = null }
    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        topBar = {
            LargeTopAppBar(
                title = { Text(category ?: "设置", fontWeight = FontWeight.SemiBold) },
                navigationIcon = {
                    IconButton(onClick = { if (search != null) search = null else onBackClick() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    if (category == null) IconButton(onClick = { search = if (search == null) "" else null }) {
                        Icon(if (search == null) Icons.Default.Search else Icons.Default.Close, "搜索设置")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
                    scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer
                ),
                scrollBehavior = scrollBehavior
            )
        }
    ) { innerPadding ->
        LazyColumn(Modifier.fillMaxSize().nestedScroll(scrollBehavior.nestedScrollConnection).padding(innerPadding),
            contentPadding = PaddingValues(vertical = 16.dp)) {
            val query = search.orEmpty().trim()
            val switchMatches = search.isNullOrBlank() || "切换账号".contains(query, true)
            if (search != null) item {
                OutlinedTextField(search.orEmpty(), { search = it }, Modifier.padding(horizontal = 16.dp).fillMaxWidth(),
                    singleLine = true, label = { Text("搜索设置分类或功能") }, shape = MaterialTheme.shapes.extraLarge)
            }
            if (category == null && switchMatches) item {
                SettingsGroup("账号", listOf({
                    SettingsItemCell(Icons.Default.SwitchAccount, "切换账号", "查看并切换本机保存的旧聊账号", { showAccountSwitcher = true })
                }))
            }
            if (category == null) item {
                val matches = categories.filter { (it.title + it.summary).contains(query, true) }
                if (matches.isEmpty() && !switchMatches) Text("没有匹配的设置", Modifier.padding(24.dp))
                SettingsGroup(items = matches.map<Section, @Composable () -> Unit> { entry ->
                    { SettingsItemCell(entry.icon, entry.title, entry.summary, { open(entry.title) }) }
                })
            }
            if (category == "外观") {
                item { SettingsGroup("主题", listOf({ ThemeMode() }, {
                    Preference("display_settings", "enable_monet_colors", Icons.Default.Palette, "莫奈取色", "使用系统壁纸的动态配色，需要 Android 12 或更高版本", enabled = Build.VERSION.SDK_INT >= 31)
                })) }
                item { SettingsGroup("显示大小", listOf({ FontSizeSettingItem(context) }, { GlobalScaleSettingItem(context) })) }
            }
            if (category == "聊天与交互") item {
                SettingsGroup(items = listOf(
                    { Preference("chat_settings", "auto_show_keyboard_on_enter", Icons.Default.Keyboard,
                        "进入聊天自动弹出输入法", "进入聊天界面时自动聚焦输入框并显示键盘；默认关闭", false) },
                    { Preference("chat_settings", "enable_chat_animations", Icons.Default.Animation, "聊天界面动画", "进入与退出聊天时播放过渡动画") },
                    { Preference("chat_settings", "enable_chat_context_menu", Icons.Default.Menu, "聊天消息下拉菜单", "长按消息时显示操作菜单") },
                    { Preference("chat_settings", "show_all_message_menu_items", Icons.Default.UnfoldMore, "展开所有菜单项", "直接显示更多消息操作", false) },
                    { Preference("chat_settings", "enable_swipe_to_quote", Icons.Default.Reply, "滑动引用", "在消息气泡上滑动即可引用") },
                    { Preference("chat_settings", "quote_click_direct_jump", Icons.Default.MyLocation, "引用消息直接跳转", "点击引用内容时在聊天中定位并高亮原消息；关闭后打开引用详情") },
                    { SwipeDirection() },
                    { Preference("chat_settings", "auto_collapse_long_messages", Icons.Default.UnfoldLess, "长文自动折叠", "收起较长的消息，点按后展开") }
                ))
            }
            if (category == "界面布局") {
                item { SettingsGroup("导航与顶栏", listOf(
                    { Preference("display_settings", "navigation_auto_hide", Icons.Default.Swipe, "自动隐藏导航栏", "下滑浏览列表时收起底部导航") },
                    { Preference("layout_settings", "chat_show_refresh_button", Icons.Default.Refresh, "显示刷新按钮", "在聊天顶栏显示刷新入口") },
                    { Preference("layout_settings", "chat_top_gradient_enabled", Icons.Default.Gradient, "顶栏渐变", "为聊天顶栏添加渐变背景") },
                    { Preference("layout_settings", "chat_top_blur_enabled", Icons.Default.BlurOn, "顶栏模糊", "模糊聊天顶栏下方的背景", false) }
                )) }
                item { SettingsGroup("输入栏", listOf(
                    { Preference("layout_settings", "input_show_add_button", Icons.Default.AddCircle, "显示加号", "打开图片和附件面板") },
                    { Preference("layout_settings", "input_show_expression_button", Icons.Default.EmojiEmotions, "显示表情按钮", "在输入栏显示表情选择器") },
                    { Preference("display_settings", "auto_dismiss_expression_picker", Icons.Default.KeyboardHide, "选中表情后收起", "关闭后可连续选择表情") },
                    { Preference("layout_settings", "input_show_mic_button", Icons.Default.Mic, "显示麦克风", "录制并发送语音消息") }
                )) }
                item { SettingsGroup("群成员标识", listOf(
                    { Preference("layout_settings", "chat_show_owner_badge", Icons.Default.Star, "群主标识", "在群主名称旁显示身份") },
                    { Preference("layout_settings", "chat_show_admin_badge", Icons.Default.Security, "管理员标识", "在管理员名称旁显示身份") },
                    { Preference("layout_settings", "chat_show_member_tags", Icons.Default.Badge, "成员标签", "在群消息中显示成员标签") }
                )) }
            }
            if (category == "网络与通知") item {
                SettingsGroup(items = listOf(
                    { Preference("display_settings", "data_saver", Icons.Default.Speed, "省流量模式", "减少会话和联系人列表中的图片加载", false) },
                    { Preference(ChatNotifications.PREFERENCES, ChatNotifications.ENABLED, Icons.Default.Notifications,
                        "消息通知", "新消息显示在通知栏，可直接回复；当前查看、已读和免打扰会话不提醒") },
                    { Preference(ChatNotifications.PREFERENCES, ChatNotifications.BACKGROUND, Icons.Default.Sync,
                        "后台接收", "登录后保持消息连接，并显示后台连接通知；关闭可减少后台耗电") },
                    { SettingsItemCell(Icons.Default.FilterList, "通知消息类型", "按消息类型选择是否弹通知：图片、普通、表情、红包、小程序、视频、@我、合并转发", { open("通知消息类型") }) },
                    { NotificationPermissionSetting() },
                    { BackgroundNotificationInfo() }
                ))
            }
        }
    }
    if (showAccountSwitcher) {
        AccountSwitcherSheet(provider) { showAccountSwitcher = false }
    }
}

private fun appInfo(context: Context) = context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
    android.net.Uri.fromParts("package", context.packageName, null)))

@Composable
private fun NotificationPermissionSetting() {
    val context = LocalContext.current
    val manager = remember(context) { context.getSystemService(android.app.NotificationManager::class.java) }
    fun allowed() = manager.areNotificationsEnabled() && (Build.VERSION.SDK_INT < 33 ||
        context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == android.content.pm.PackageManager.PERMISSION_GRANTED)
    var granted by remember { mutableStateOf(allowed()) }
    val request = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { granted = allowed() }
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) {
        granted = allowed()
        onPauseOrDispose { }
    }
    SettingsItemCell(Icons.Default.NotificationsActive, "系统通知权限",
        if (granted) "已允许 · 点按管理消息和后台连接通知渠道" else "未允许 · 消息通知和快捷回复暂不可用", {
            if (Build.VERSION.SDK_INT >= 33 &&
                context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED &&
                !context.getSharedPreferences(ChatNotifications.PREFERENCES, Context.MODE_PRIVATE).getBoolean("permission_requested", false)) {
                context.getSharedPreferences(ChatNotifications.PREFERENCES, Context.MODE_PRIVATE).edit()
                    .putBoolean("permission_requested", true).apply()
                request.launch(android.Manifest.permission.POST_NOTIFICATIONS)
            } else if (Build.VERSION.SDK_INT >= 26) context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)) else appInfo(context)
        })
}

@Composable
private fun BackgroundNotificationInfo() {
    var show by remember { mutableStateOf(false) }
    val error by rememberStringPreference(ChatNotifications.PREFERENCES, "background_error", "")
    SettingsItemCell(Icons.Default.Info, "后台接收说明", error.ifBlank { "网络、系统休眠与厂商后台限制可能使消息延迟" }, { show = true })
    if (show) AlertDialog(onDismissRequest = { show = false }, title = { Text("后台接收与快捷回复") }, text = {
        Text("后台接收使用常驻连接通知，可能增加耗电。通知栏的“回复”会通过当前登录账号发送消息；Android 12 及以上版本要求先解锁。\n\n" +
            "本应用没有云推送，断网、系统休眠和厂商省电策略可能中断或延迟接收。系统回收进程后是否恢复连接由 Android 决定。\n\n" +
            "设备重启、强行停止或在系统任务管理器中停止应用后，请重新打开旧聊。拒绝通知权限不影响聊天和后台服务，但通知栏无法显示消息或快捷回复。")
    }, confirmButton = { TextButton({ show = false }) { Text("知道了") } })
}

@Composable
private fun Preference(file: String, key: String, icon: ImageVector, title: String, subtitle: String,
    default: Boolean = true, enabled: Boolean = true) {
    val prefs = rememberSharedPreferences(file)
    val value by rememberBooleanPreference(file, key, default)
    SettingsSwitchItem(icon, title, subtitle, value, { prefs.edit().putBoolean(key, it).apply() }, enabled = enabled)
}

@Composable
private fun ThemeMode() {
    val prefs = rememberSharedPreferences("display_settings")
    val mode by rememberStringPreference("display_settings", "theme_mode", "system")
    val choices = mapOf("system" to "跟随系统", "light" to "浅色", "dark" to "深色")
    var show by remember { mutableStateOf(false) }
    SettingsItemCell(Icons.Default.DarkMode, "主题模式", choices[mode].orEmpty(), { show = true })
    if (show) AlertDialog({ show = false }, title = { Text("主题模式") }, text = {
        Column { choices.forEach { (key, label) ->
            Row(Modifier.fillMaxWidth().clickable { prefs.edit().putString("theme_mode", key).apply(); show = false }
                .padding(vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                RadioButton(key == mode, onClick = null); Spacer(Modifier.width(12.dp)); Text(label)
            }
        } }
    }, confirmButton = { TextButton({ show = false }) { Text("取消") } })
}

// Yhchat_MD3 SettingsScreen — shared home, switch and scale controls.
@Composable
fun SettingsSwitchItem(
    icon: ImageVector,
    title: String,
    subtitle: String?,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    isError: Boolean = false,
    enabled: Boolean = true
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled) { onCheckedChange(!checked) }
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = title,
            modifier = Modifier.size(24.dp),
            tint = if (isError) {
                MaterialTheme.colorScheme.error
            } else {
                MaterialTheme.colorScheme.primary
            }
        )

        Spacer(modifier = Modifier.width(16.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        Spacer(modifier = Modifier.width(8.dp))

        Switch(
            checked = checked,
            onCheckedChange = null,
            enabled = enabled
        )
    }
}

@Composable
private fun FontSizeSettingItem(
    context: Context,
    modifier: Modifier = Modifier
) {
    val prefs = remember {
        context.getSharedPreferences("display_settings", Context.MODE_PRIVATE)
    }

    var fontScale by remember {
        mutableStateOf(prefs.getFloat("font_scale", 100f))
    }

    SettingsCustomItem(title = "字体大小") {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Default.FormatSize,
                    contentDescription = "字体大小",
                    modifier = Modifier.size(24.dp),
                    tint = MaterialTheme.colorScheme.primary
                )

                Spacer(modifier = Modifier.width(12.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "字体大小",
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        text = "${fontScale.toInt()}%",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // 滑动条
            Slider(
                value = fontScale,
                onValueChange = { newValue ->
                    fontScale = newValue
                },
                onValueChangeFinished = {
                    // 保存设置
                    prefs.edit()
                        .putFloat("font_scale", fontScale)
                        .apply()
                },
                valueRange = 70f..150f,
                modifier = Modifier.fillMaxWidth()
            )

            // 质量说明
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "小 (70%)",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = "大 (150%)",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

/**
 * 全局组件大小无极调节
 */
@Composable
private fun GlobalScaleSettingItem(
    context: Context,
    modifier: Modifier = Modifier
) {
    val prefs = remember {
        context.getSharedPreferences("display_settings", Context.MODE_PRIVATE)
    }

    var scale by remember {
        mutableStateOf(prefs.getFloat("global_scale", 1.0f))
    }

    SettingsCustomItem(title = "组件大小") {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Default.Tune,
                    contentDescription = "组件大小",
                    modifier = Modifier.size(24.dp),
                    tint = MaterialTheme.colorScheme.primary
                )

                Spacer(modifier = Modifier.width(12.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "组件大小",
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        text = String.format("%.0f%%", scale * 100f),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "50%",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Spacer(modifier = Modifier.width(8.dp))

                Slider(
                    value = scale,
                    onValueChange = { newValue ->
                        val clamped = newValue.coerceIn(0.5f, 1.5f)
                        scale = clamped
                        prefs.edit().putFloat("global_scale", clamped).apply()
                    },
                    valueRange = 0.5f..1.5f,
                    steps = 0,
                    modifier = Modifier.weight(1f)
                )

                Spacer(modifier = Modifier.width(8.dp))

                Text(
                    text = "150%",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun SwipeDirection() {
    val chatPrefs = rememberSharedPreferences("chat_settings")
    val value by rememberIntPreference("chat_settings", "swipe_to_quote_direction", SwipeToQuoteDirection.BOTH.preferenceValue)
    val swipeToQuoteDirection = SwipeToQuoteDirection.fromPreference(value)
    var showSwipeToQuoteDirectionDialog by rememberSaveable { mutableStateOf(false) }
    SettingsItemCell(Icons.Default.SwapHoriz, "消息滑动方向", swipeToQuoteDirection.label, { showSwipeToQuoteDirectionDialog = true })
    if (showSwipeToQuoteDirectionDialog) {
        AlertDialog(
            onDismissRequest = { showSwipeToQuoteDirectionDialog = false },
            title = { Text("消息滑动方向") },
            text = {
                Column(Modifier.selectableGroup()) {
                    SwipeToQuoteDirection.entries.forEach { direction ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .selectable(
                                    selected = swipeToQuoteDirection == direction,
                                    role = Role.RadioButton,
                                    onClick = {
                                        chatPrefs.edit()
                                            .putInt("swipe_to_quote_direction", direction.preferenceValue)
                                            .apply()
                                        showSwipeToQuoteDirectionDialog = false
                                    }
                                )
                                .padding(vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = swipeToQuoteDirection == direction,
                                onClick = null
                            )
                            Spacer(Modifier.width(12.dp))
                            Text(direction.label)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showSwipeToQuoteDirectionDialog = false }) {
                    Text("关闭")
                }
            }
        )
    }
}
