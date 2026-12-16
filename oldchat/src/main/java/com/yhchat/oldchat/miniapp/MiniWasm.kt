package com.yhchat.oldchat.miniapp

import org.luaj.vm2.*

/**
 * Explicit capability boundary. The supplied decompiled interpreter has damaged control flow;
 * do not expose a success-shaped instance or execute it as though it were a verified VM.
 */
internal fun miniWasmLibrary(resolveBytes: (String) -> ByteArray): LuaTable = LuaTable().apply {
    set("available", LuaValue.FALSE)
    set("load", miniComputeFn { a ->
        val source = a.arg1()
        val bytes = when (source) {
            is MiniBuffer -> {
                if (source.byteLength > 8 * 1024 * 1024) throw LuaError("WASM 模块超过 8 MiB 限制")
                source.bytes()
            }
            is LuaString -> {
                if (source.m_length > 8 * 1024 * 1024) throw LuaError("WASM 模块超过 8 MiB 限制")
                if (source.m_length >= 4 && source.luaByte(0) == 0 && source.luaByte(1) == 97 && source.luaByte(2) == 115 && source.luaByte(3) == 109) {
                    ByteArray(source.m_length).also { source.copyInto(0, it, 0, it.size) }
                } else resolveBytes(source.checkjstring())
            }
            else -> throw LuaError("wasm.load 需要文件路径、buf 或 WASM 字节串")
        }
        if (bytes.size > 8 * 1024 * 1024) throw LuaError("WASM 模块超过 8 MiB 限制")
        if (bytes.size < 8 || bytes[0] != 0.toByte() || bytes[1] != 97.toByte() || bytes[2] != 115.toByte() || bytes[3] != 109.toByte())
            throw LuaError("无效的 WASM 二进制")
        throw LuaError("此版本尚未提供 WebAssembly MVP 执行器；wasm.load 不可用")
    })
}
