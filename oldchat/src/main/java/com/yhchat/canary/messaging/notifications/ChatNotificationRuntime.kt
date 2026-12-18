package com.yhchat.canary.messaging.notifications

import android.Manifest
import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import com.yhchat.canary.messaging.ChatProvider
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import java.lang.ref.WeakReference
import java.util.Collections
import java.util.IdentityHashMap
import javax.inject.Inject
import javax.inject.Singleton

/** FGS starts are initiated by a resumed activity, never by Application.onCreate or a boot receiver. */
@Singleton
class ChatNotificationRuntime @Inject constructor(
    @ApplicationContext private val context: Context,
    private val provider: ChatProvider,
    private val notifications: ChatNotifications
) : Application.ActivityLifecycleCallbacks, SharedPreferences.OnSharedPreferenceChangeListener {
    private val prefs = context.getSharedPreferences(ChatNotifications.PREFERENCES, Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var resumed = WeakReference<Activity>(null)
    private val resumedActivities = Collections.newSetFromMap(IdentityHashMap<Activity, Boolean>())
    // A visible page can be paused while another activity is opening or in split screen.
    private val startedActivities = Collections.newSetFromMap(IdentityHashMap<Activity, Boolean>())
    private val foreground = MutableStateFlow(false)
    private var installed = false

    fun install(application: Application) {
        if (installed) return
        installed = true
        notifications.createChannels()
        application.registerActivityLifecycleCallbacks(this)
        prefs.registerOnSharedPreferenceChangeListener(this)
        scope.launch { provider.account.collect { update() } }
        scope.launch {
            combine(provider.account, foreground) { account, visible -> account.takeIf { visible } }
                .distinctUntilChanged().collectLatest { owner ->
                    // Every visible app page keeps the shared connection alive. Once all
                    // activities pause, only an enabled background service owns a subscription.
                    if (owner != null) provider.updates(owner).collect { }
                }
        }
    }

    private fun update() {
        if (!prefs.getBoolean(ChatNotifications.ENABLED, true)) notifications.cancelAllMessages()
        if (provider.account.value == null) return
        val activity = resumed.get()?.takeUnless { it.isFinishing || it.isDestroyed } ?: return
        if (Build.VERSION.SDK_INT >= 33 && prefs.getBoolean(ChatNotifications.ENABLED, true) &&
            activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
            !prefs.getBoolean("permission_requested", false)) {
            prefs.edit().putBoolean("permission_requested", true).apply()
            activity.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), PERMISSION_REQUEST)
        }
        if (!prefs.getBoolean(ChatNotifications.BACKGROUND, true)) return
        try {
            val intent = Intent(activity, ChatNotificationService::class.java)
            if (Build.VERSION.SDK_INT >= 26) activity.startForegroundService(intent) else activity.startService(intent)
        } catch (_: IllegalStateException) {
            prefs.edit().putString("background_error", "系统未允许启动后台连接，请返回应用重试").apply()
        } catch (_: SecurityException) {
            prefs.edit().putString("background_error", "系统未允许启动后台连接，请检查应用通知设置").apply()
        }
    }

    override fun onSharedPreferenceChanged(preferences: SharedPreferences?, key: String?) {
        if (key == ChatNotifications.BACKGROUND && !prefs.getBoolean(ChatNotifications.BACKGROUND, true)) {
            context.stopService(Intent(context, ChatNotificationService::class.java))
        }
        if (key == ChatNotifications.ENABLED || key == ChatNotifications.BACKGROUND) scope.launch { update() }
    }

    override fun onActivityResumed(activity: Activity) {
        resumedActivities.add(activity)
        foreground.value = true
        resumed = WeakReference(activity)
        update()
    }

    override fun onActivityPaused(activity: Activity) {
        resumedActivities.remove(activity)
        foreground.value = resumedActivities.isNotEmpty()
        if (resumed.get() === activity) resumed = WeakReference(resumedActivities.firstOrNull())
    }

    override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
    override fun onActivityStarted(activity: Activity) {
        startedActivities.add(activity)
        notifications.appVisible = true
    }

    private fun removeVisibleActivity(activity: Activity) {
        // Always remove old instances, including configuration changes. Keeping a
        // stopped rotating activity would leave appVisible stuck true after backgrounding.
        if (startedActivities.remove(activity)) {
            notifications.appVisible = startedActivities.isNotEmpty()
        }
    }

    override fun onActivityStopped(activity: Activity) = removeVisibleActivity(activity)
    override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) {
        removeVisibleActivity(activity)
        resumedActivities.remove(activity)
        foreground.value = resumedActivities.isNotEmpty()
        if (resumed.get() === activity) resumed = WeakReference(resumedActivities.firstOrNull())
    }

    companion object {
        private const val PERMISSION_REQUEST = 0x4f43
    }
}
