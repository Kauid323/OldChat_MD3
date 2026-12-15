package com.yhchat.oldchat.miniapp

import org.luaj.vm2.*
import org.luaj.vm2.compiler.LuaC
import org.luaj.vm2.lib.*

internal fun Globals.prepareMiniLua(checkTime: () -> Unit) {
    set("package", LuaTable().apply { set("loaded", LuaTable()) })
    load(BaseLib()); load(TableLib())
    load(CoroutineLib()); load(StringLib()); load(MathLib()); load(Bit32Lib())
    load(object : DebugLib() {
        override fun onInstruction(pc: Int, v: Varargs?, top: Int) = checkTime()
    })
    LuaC.install(this)
    for (key in listOf("debug", "package", "require", "dofile", "loadfile", "load", "loadstring", "collectgarbage", "getmetatable")) set(key, LuaValue.NIL)
}

internal fun Globals.launchEntry(entry: LuaValue) {
    val nav = get("nav")
    val result = entry.call()
    val page = if (result.isfunction()) result.call(get("app").get("launch")) else result
    if (nav.get("depth").call().toint() > 0) return
    if (!page.istable()) throw LuaError("入口需要返回 ui.page 或页面构造函数")
    nav.get("push").call(page)
}
