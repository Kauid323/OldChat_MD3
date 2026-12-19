package com.yhchat.oldchat.miniapp

import android.content.Context
import android.content.res.Configuration
import android.net.Uri
import android.os.Handler
import android.os.Looper
import com.yhchat.canary.messaging.ChatProvider
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import org.luaj.vm2.*
import org.luaj.vm2.lib.VarArgFunction
import java.io.Closeable
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

internal data class MiniOpenRequest(val appId: String, val launch: JSONObject)

/** All callbacks execute on main; done may be called from any thread, exactly once.
 * The host must retain the parent runtime while a child is shown, enforce the
 * five-app stack limit, and return the child's plain JSON-compatible exit result.
 */
internal data class MiniHostCallbacks(
    val openMiniApp: (MiniOpenRequest, (Boolean, Any?, String?) -> Unit) -> Unit = { _, done ->
        done(false, null, "当前宿主未配置小程序切换入口")
    },
    val reload: () -> Unit = {},
    /** Runs on the Lua worker, after theme/app.launch have been updated. */
    val emit: (String, Varargs) -> Unit = { _, _ -> }
)

internal data class MiniShareTarget(val id: Long, val name: String, val group: Boolean)
internal data class MiniHostShareRequest(
    val token: Long, val moment: Boolean, val appName: String,
    val title: String, val description: String, val content: String,
    val cardJson: String, val targets: List<MiniShareTarget> = emptyList(),
    val busy: Boolean = false
)

/** Account-bound app/theme bridge. No Java reflection or credentials enter Lua.
 * install and all Lua conversions run on enqueue's worker; provider work is IO.
 * Render MiniHostDialogs(this) from the player to provide share confirmation.
 */
internal class MiniHostServices(
    private val context: Context,
    private val pkg: MiniPackage,
    private val provider: ChatProvider,
    private val owner: String,
    private val enqueue: (() -> Unit) -> Unit,
    private val callbacks: MiniHostCallbacks = MiniHostCallbacks(),
    launch: JSONObject = JSONObject()
) : Closeable {
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val own = MiniOwnTheme(pkg)
    private val preferences = context.getSharedPreferences("mini-host", Context.MODE_PRIVATE)
    private val preferenceKey = MessageDigest.getInstance("SHA-256").digest(owner.toByteArray())
        .joinToString("") { "%02x".format(it) } + ":" + pkg.id
    private var inherited = defaultMiniTheme(
        context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES)
    private var mode = preferences.getString(preferenceKey, null)
        ?.takeIf { it == "own" || it == "inherit" } ?: own.initialMode
    private val _theme = MutableStateFlow(own.resolve(inherited, mode))
    val theme: StateFlow<MiniThemeSnapshot> = _theme.asStateFlow()
    private val _shareRequest = MutableStateFlow<MiniHostShareRequest?>(null)
    val shareRequest: StateFlow<MiniHostShareRequest?> = _shareRequest.asStateFlow()
    private var launchData = validateLaunch(launch)
    private val sequence = AtomicLong()
    private val random = SecureRandom()
    private val pending = ConcurrentHashMap<Long, (Boolean, Any?, String?) -> Unit>()
    private var menuShareResult: ((Boolean, String?) -> Unit)? = null
    @Volatile private var closed = false
    private var globals: Globals? = null
    private val themeTable = LuaTable()

    fun install(globals: Globals, host: LuaTable) {
        check(this.globals == null && !closed)
        this.globals = globals
        globals.set("theme", themeTable)
        writeTheme(_theme.value)
        themeTable.bind("set_mode") { args ->
            val next = args.checkjstring(1)
            if (next != "own" && next != "inherit") throw LuaError("theme.set_mode 只能是 own / inherit")
            if (next == "own" && !own.hasOwn) throw LuaError("小程序没有自带主题")
            if (mode != next) {
                mode = next
                preferences.edit().putString(preferenceKey, next).apply()
                publishTheme()
                main.post { if (!closed && provider.account.value == owner) callbacks.reload() }
            }
            LuaValue.NONE
        }
        val app = host.get("app").checktable()
        app.set("launch", toLua(launchData))
        app.set("source", source())
        host.set("services", LuaTable().apply {
            bind("icons") { LuaTable().apply { ICONS.forEachIndexed { i, icon -> set(i + 1, icon) } } }
            bind("call") { args -> call(args.checkjstring(1), args.arg(2), args.checkfunction(3)); LuaValue.NONE }
        })
    }

    /** May be called from Compose. The actual Lua table update is worker-owned. */
    fun updateInheritedTheme(snapshot: MiniThemeSnapshot) {
        enqueue {
            if (!closed && inherited != snapshot) {
                inherited = snapshot.copy(mode = "inherit", hasOwn = false)
                publishTheme()
            }
        }
    }

    /** Caller decides whether an app has a launch listener or needs recreating. */
    fun updateLaunch(launch: JSONObject) {
        val clean = validateLaunch(launch)
        enqueue {
            if (!closed) {
                launchData = clean
                globals?.get("app")?.set("launch", toLua(clean))
                if (globals != null) callbacks.emit("launch", toLua(clean))
            }
        }
    }

    private fun publishTheme() {
        val next = own.resolve(inherited, mode)
        if (_theme.value == next) return
        _theme.value = next
        writeTheme(next)
        if (globals != null) callbacks.emit("theme", LuaValue.NONE)
    }

    private fun writeTheme(s: MiniThemeSnapshot) {
        s.colors.forEach { (name, color) -> themeTable.set(name, "#%08X".format(color)) }
        themeTable.set("dark", LuaValue.valueOf(s.dark)); themeTable.set("retro", LuaValue.valueOf(s.retro))
        themeTable.set("radius", LuaValue.valueOf(s.radius.toDouble())); themeTable.set("style", s.style)
        themeTable.set("mode", s.mode); themeTable.set("has_own", LuaValue.valueOf(s.hasOwn))
    }

    private fun call(op: String, value: LuaValue, callback: LuaValue) {
        if (closed) return
        if (pending.size >= 8) throw LuaError("宿主请求过多")
        val id = sequence.incrementAndGet()
        val once = AtomicBoolean()
        val done: (Boolean, Any?, String?) -> Unit = { ok, result, error ->
            if (once.compareAndSet(false, true)) {
                pending.remove(id)
                enqueue {
                    if (!closed) {
                        val valid = provider.account.value == owner
                        callback.invoke(LuaValue.varargsOf(arrayOf(LuaValue.valueOf(ok && valid),
                            toLua(if (valid) result else if (op.startsWith("share_")) 0 else null),
                            toLua(if (valid) error else "账号已切换"))))
                    }
                }
            }
        }
        when (op) {
            "request_background" -> {
                // No permission is persisted until an actual lifecycle-owning service exists.
                enqueue { if (!closed) callback.invoke(LuaValue.varargsOf(arrayOf(LuaValue.FALSE,
                    LuaValue.valueOf("当前宿主尚未实现后台驻留服务"), LuaValue.valueOf("UNSUPPORTED")))) }
            }
            "open_miniapp" -> {
                val spec = if (value.type() == LuaValue.TSTRING) JSONObject().put("app_id", value.tojstring()) else objectValue(value)
                for (key in listOf("app_id", "id", "page")) {
                    require(!spec.has(key) || spec.opt(key) is String) { "$key 必须是字符串" }
                }
                val appId = spec.optString("app_id").ifBlank { spec.optString("id") }
                if (!validId(appId)) throw LuaError("目标小程序 ID 无效")
                val next = validateLaunch(JSONObject().put("scene", "miniapp").put("page", spec.optString("page"))
                    .put("query", validateQuery(spec.opt("query")))
                    .put("from", JSONObject().put("app_id", pkg.id).put("app_name", pkg.name)))
                pending[id] = done
                main.post {
                    if (!active()) done(false, null, "账号已切换")
                    else try { callbacks.openMiniApp(MiniOpenRequest(appId, next), done) }
                    catch (e: Exception) { done(false, null, e.message ?: "打开小程序失败") }
                }
            }
            "share_card", "share_moment" -> {
                val spec = if (value.isnil()) JSONObject() else objectValue(value)
                val card = card(spec, op == "share_moment")
                pending[id] = done
                scope.launch {
                    try {
                        requireActive()
                        val targets = if (op == "share_card") provider.conversations(owner).mapNotNull { row ->
                            requireActive()
                            val number = row.chatId.removePrefix("$owner:").toLongOrNull()
                            if (!row.chatId.startsWith("$owner:") || number == null || number <= 0) null
                            else MiniShareTarget(number, row.name, row.chatType == 2)
                        }.distinctBy { it.id }.take(2000) else emptyList()
                        main.post {
                            if (!active()) done(false, 0, "账号已切换")
                            else if (_shareRequest.value != null) done(false, 0, "已有分享等待确认")
                            else _shareRequest.value = MiniHostShareRequest(id, op == "share_moment", pkg.name,
                                card.optString("title").ifBlank { pkg.name }, card.optString("desc"),
                                spec.optString("content"), card.toString(), targets)
                        }
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { done(false, 0, e.message ?: "无法准备分享") }
                }
            }
            else -> throw LuaError("不支持宿主服务 $op")
        }
    }

    /** Native player menu entry: share the current package as a card or moment. */
    fun shareFromMenu(moment: Boolean, onResult: (Boolean, String?) -> Unit) {
        fun fail(message: String) { main.post { onResult(false, message) } }
        if (closed) { onResult(false, "小程序已关闭"); return }
        if (_shareRequest.value != null) { onResult(false, "已有分享等待确认"); return }
        scope.launch {
            try {
                requireActive()
                val spec = JSONObject().put("app_id", pkg.id)
                val card = card(spec, moment)
                val targets = if (!moment) provider.conversations(owner).mapNotNull { row ->
                    requireActive()
                    val number = row.chatId.removePrefix("$owner:").toLongOrNull()
                    if (!row.chatId.startsWith("$owner:") || number == null || number <= 0) null
                    else MiniShareTarget(number, row.name, row.chatType == 2)
                }.distinctBy { it.id }.take(2000) else emptyList()
                main.post {
                    if (!active()) onResult(false, "账号已切换")
                    else if (_shareRequest.value != null) onResult(false, "已有分享等待确认")
                    else {
                        menuShareResult = onResult
                        _shareRequest.value = MiniHostShareRequest(sequence.incrementAndGet(), moment, pkg.name,
                            card.optString("title").ifBlank { pkg.name },
                            card.optString("desc").ifBlank { pkg.description }, "",
                            card.toString(), targets)
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { fail(e.message ?: "无法准备分享") }
        }
    }

    /** Main-thread UI confirmation; selections must belong to the displayed snapshot. */
    fun submitShare(request: MiniHostShareRequest, selected: Set<Long>, content: String, visibility: Int) {
        check(Looper.myLooper() == Looper.getMainLooper())
        if (_shareRequest.value !== request || request.busy || closed) return
        require(visibility in 0..2 && content.length <= 10000)
        val ids = request.targets.filter { it.id in selected }.map { it.id }
        if (!request.moment && ids.isEmpty()) return
        _shareRequest.value = request.copy(busy = true)
        scope.launch {
            var sent = 0
            var error: String? = null
            try {
                requireActive()
                if (request.moment) {
                    val result = provider.access(owner).run { api, session ->
                        requireActive()
                        api.rpc.call("moments.create", JSONObject().put("body", content).put("visibility", visibility)
                            .put("miniapp", JSONObject(request.cardJson)), session.token)
                    }
                    val momentId = result.optJSONObject("moment")?.optLong("id", 0) ?: result.optLong("id", 0)
                    check(momentId > 0) { "服务器未返回朋友圈 ID" }
                    finishShare(request.token, true, momentId, null)
                    return@launch
                }
                for (chatId in ids) {
                    try {
                        requireActive()
                        provider.access(owner).run { api, session ->
                            requireActive()
                            api.rpc.call("messages.send", JSONObject().put("chat_id", chatId)
                                .put("random_id", (random.nextLong() and Long.MAX_VALUE).coerceAtLeast(1L)).put("type", 8)
                                .put("body", JSONObject().put("miniapp", JSONObject(request.cardJson)).toString()), session.token)
                        }
                        sent++
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { error = e.message ?: "发送失败"; if (!active()) break }
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = e.message ?: "分享失败" }
            finishShare(request.token, sent > 0, sent, error)
        }
    }

    fun cancelShare(request: MiniHostShareRequest) {
        if (_shareRequest.value === request && !request.busy) finishShare(request.token, false, 0, "已取消")
    }

    private fun finishShare(token: Long, ok: Boolean, value: Any?, error: String?) {
        main.post {
            if (_shareRequest.value?.token == token) {
                _shareRequest.value = null
                val result = menuShareResult
                menuShareResult = null
                result?.invoke(ok, error)
            }
        }
        pending[token]?.invoke(ok, value, error)
    }

    private fun active() = !closed && provider.account.value == owner
    private fun requireActive() { check(active()) { "账号已切换或未登录" } }

    private fun card(spec: JSONObject, moment: Boolean): JSONObject {
        val result = JSONObject().put("app_id", pkg.id)
        for ((key, limit) in mapOf("title" to 40, "desc" to 80, "page" to 64, "image" to 2048)) {
            val value = spec.opt(key) ?: continue
            require(value is String && value.length <= limit) { "$key 必须是字符串且长度不能超过 $limit" }
            result.put(key, value)
        }
        val page = result.optString("page")
        require(page.matches(Regex("[A-Za-z0-9_./-]{0,64}"))) { "页面标识无效" }
        result.put("query", validateQuery(spec.opt("query")))
        val image = result.optString("image")
        if (image.isNotBlank()) {
            val uri = Uri.parse(image)
            require((uri.scheme in listOf("http", "https") && !uri.host.isNullOrBlank()) ||
                (moment && uri.scheme == "ocmedia" && uri.host == "pub")) { "封面必须是 http(s) 链接或朋友圈公共媒体引用" }
        }
        if (moment) { result.put("name", pkg.name); result.put("version", pkg.version) }
        val content = spec.opt("content")
        require(content == null || content is String && content.length <= 10000) { "配文过长或类型无效" }
        return result
    }

    private fun source(): String = runCatching {
        val manifest = java.io.File(pkg.dir, "manifest.json")
        require(manifest.length() in 1L..1_048_576L)
        JSONObject(manifest.readText().removePrefix("\uFEFF")).optString("source")
            .takeIf { it in listOf("local", "store", "builtin") } ?: "local"
    }.getOrDefault("local")

    override fun close() {
        closed = true
        scope.cancel()
        pending.clear()
        _shareRequest.value = null
        menuShareResult = null
    }

    companion object {
        val ICONS = ("arrow_back bell camera chat check chevron_right contacts copy disc emoji file heart heart_outline " +
            "home mic more my pause play plus red_packet refresh repeat reply search send set_devices set_info " +
            "set_zoom settings shuffle skip_next skip_previous volume volume_off launcher").split(' ')
        private fun validId(value: String) = value.matches(Regex("[a-z0-9_-][a-z0-9_.-]{0,63}")) && ".." !in value

        fun validateLaunch(input: JSONObject): JSONObject {
            val scene = input.optString("scene", "home")
            require(scene in listOf("home", "card", "miniapp", "moment")) { "进入场景无效" }
            val page = input.opt("page") ?: ""
            require(page is String && page.matches(Regex("[A-Za-z0-9_./-]{0,64}"))) { "页面标识无效" }
            return JSONObject().put("scene", scene).put("page", page).put("query", validateQuery(input.opt("query"))).apply {
                val from = input.optJSONObject("from") ?: return@apply
                val keys = if (scene == "miniapp") listOf("app_id", "app_name")
                    else listOf("chat_type", "chat_id", "sender_uid", "sender_name")
                put("from", JSONObject().apply {
                    keys.forEach { key ->
                        val v = from.opt(key)
                        if (v is String) { require(v.length <= 256); put(key, v) }
                    }
                })
            }
        }

        private fun validateQuery(value: Any?): JSONObject {
            if (value == null || value === JSONObject.NULL) return JSONObject()
            require(value is JSONObject) { "query 必须是扁平对象表" }
            val clean = JSONObject()
            val keys = value.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val v = value.get(key)
                require(v is String || v is Boolean || v is Number && v.toDouble().isFinite()) { "query 值只能是字符串、数字或布尔值" }
                clean.put(key, v)
            }
            require(clean.toString().toByteArray(Charsets.UTF_8).size <= 1024) { "query 不能超过 1KB" }
            return clean
        }

        private fun objectValue(value: LuaValue): JSONObject {
            if (!value.istable()) throw LuaError("参数必须是表")
            val table = value.checktable()
            if (table.keys().size > 128) throw LuaError("参数过多")
            return JSONObject().apply {
                table.keys().forEach { key ->
                    if (key.type() != LuaValue.TSTRING) throw LuaError("对象键必须是字符串")
                    val v = table.get(key)
                    val converted: Any = when (v.type()) {
                        LuaValue.TSTRING -> v.tojstring().also { if (it.length > 10000) throw LuaError("参数过长") }
                        LuaValue.TBOOLEAN -> v.toboolean()
                        LuaValue.TNUMBER -> v.todouble().also { if (!it.isFinite()) throw LuaError("数值无效") }
                        LuaValue.TTABLE -> {
                            if (key.tojstring() != "query") throw LuaError("仅 query 可以是表")
                            flatObject(v.checktable())
                        }
                        else -> throw LuaError("参数类型无效")
                    }
                    put(key.tojstring(), converted)
                }
            }
        }

        private fun flatObject(table: LuaTable): JSONObject = JSONObject().apply {
            if (table.keys().size > 128) throw LuaError("query 参数过多")
            table.keys().forEach { key ->
                if (key.type() != LuaValue.TSTRING) throw LuaError("query 键必须是字符串")
                val v = table.get(key)
                val raw: Any = when (v.type()) {
                    LuaValue.TSTRING -> v.tojstring()
                    LuaValue.TBOOLEAN -> v.toboolean()
                    LuaValue.TNUMBER -> v.todouble().also { if (!it.isFinite()) throw LuaError("query 数值无效") }
                    else -> throw LuaError("query 值只能是字符串、数字或布尔值")
                }
                put(key.tojstring(), raw)
            }
        }

        private fun toLua(value: Any?, depth: Int = 0): LuaValue {
            require(depth <= 32) { "返回数据嵌套过深" }
            return when (value) {
                null, JSONObject.NULL -> LuaValue.NIL
                is Boolean -> LuaValue.valueOf(value)
                is Number -> LuaValue.valueOf(value.toDouble())
                is String -> LuaValue.valueOf(value)
                is JSONObject -> LuaTable().apply {
                    require(value.length() <= 2000)
                    value.keys().forEach { key -> set(key, toLua(value.opt(key), depth + 1)) }
                }
                is JSONArray -> LuaTable().apply {
                    require(value.length() <= 2000)
                    for (i in 0 until value.length()) set(i + 1, toLua(value.opt(i), depth + 1))
                }
                else -> throw IllegalArgumentException("返回值必须是 JSON 数据")
            }
        }
    }
}

private fun LuaTable.bind(name: String, action: (Varargs) -> Varargs) {
    set(name, object : VarArgFunction() { override fun invoke(args: Varargs) = action(args) })
}
