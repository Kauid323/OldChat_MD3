package com.yhchat.oldchat.miniapp

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.luaj.vm2.*
import org.luaj.vm2.lib.VarArgFunction

/** Shared backing storage: replacing data on memory.grow keeps existing buffer views live. */
class MiniBufferStorage(@JvmField var data: ByteArray) {
    private var cached: ByteBuffer? = null
    fun nio(): ByteBuffer {
        val old = cached
        if (old != null && old.array() === data) return old
        return ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).also { cached = it }
    }
}

internal fun miniComputeFn(body: (Varargs) -> Varargs): VarArgFunction = object : VarArgFunction() {
    override fun invoke(args: Varargs): Varargs = body(args)
}

/** LuaJ checkint truncates fractions and can wrap huge values; offsets must be exact Ints. */
internal fun miniComputeInt(value: LuaValue, default: Int? = null): Int {
    if (value.isnil() && default != null) return default
    val n = value.checkdouble()
    if (!n.isFinite() || n < Int.MIN_VALUE.toDouble() || n > Int.MAX_VALUE.toDouble() || n != kotlin.math.floor(n))
        throw LuaError("需要范围内的整数")
    return n.toInt()
}

/** No CoerceJavaToLua/luajava bridge: Lua receives only this explicit method table. */
class MiniBuffer private constructor(
    val store: MiniBufferStorage,
    val offset: Int,
    private val fixedLength: Int
) : LuaUserdata(Any(), META) {
    constructor(bytes: ByteArray) : this(MiniBufferStorage(bytes), 0, -1) {
        if (bytes.size > MAX_BYTES) throw LuaError("buf 超过 16 MiB 限制")
    }
    constructor(storage: MiniBufferStorage) : this(storage, 0, -1) {
        if (storage.data.size > MAX_BYTES) throw LuaError("buf 超过 16 MiB 限制")
    }

    val byteLength: Int get() = (store.data.size - offset).coerceAtLeast(0).let {
        if (fixedLength < 0) it else minOf(it, fixedLength)
    }
    fun range(off: Int, size: Int): Int {
        if (off < 0 || size < 0 || off > byteLength || size > byteLength - off)
            throw LuaError("buf 越界访问: offset=$off size=$size len=$byteLength")
        return offset + off
    }
    fun bytes(): ByteArray = store.data.copyOfRange(offset, offset + byteLength)
    fun f32(index: Int): Float {
        if (index < 0 || index >= byteLength / 4) throw LuaError("buf f32 索引越界")
        return store.nio().getFloat(range(index * 4, 4))
    }
    override fun len(): LuaValue = LuaValue.valueOf(byteLength)
    override fun rawlen(): Int = byteLength
    override fun tojstring(): String = "buf($byteLength)"

    companion object {
        const val MAX_BYTES = 16 * 1024 * 1024
        fun alloc(size: Int): MiniBuffer {
            if (size < 0 || size > MAX_BYTES) throw LuaError("buf 大小越界: $size")
            return MiniBuffer(ByteArray(size))
        }
        private fun self(a: Varargs): MiniBuffer = a.arg1() as? MiniBuffer
            ?: throw LuaError("需要 buf 对象（请用 b:method(...) 调用）")
        private val META: LuaTable = LuaTable().apply {
            val methods = LuaTable()
            fun method(name: String, body: (MiniBuffer, Varargs) -> Varargs) {
                methods.set(name, miniComputeFn { body(self(it), it) })
            }
            method("len") { b, _ -> LuaValue.valueOf(b.byteLength) }
            method("get_u8") { b, a -> LuaValue.valueOf(b.store.data[b.range(miniComputeInt(a.arg(2)), 1)].toInt() and 255) }
            method("set_u8") { b, a -> b.store.data[b.range(miniComputeInt(a.arg(2)), 1)] = a.checkint(3).toByte(); LuaValue.NONE }
            method("get_i16") { b, a -> LuaValue.valueOf(b.store.nio().getShort(b.range(miniComputeInt(a.arg(2)), 2)).toInt()) }
            method("set_i16") { b, a -> b.store.nio().putShort(b.range(miniComputeInt(a.arg(2)), 2), a.checkint(3).toShort()); LuaValue.NONE }
            method("get_i32") { b, a -> LuaValue.valueOf(b.store.nio().getInt(b.range(miniComputeInt(a.arg(2)), 4))) }
            method("set_i32") { b, a -> b.store.nio().putInt(b.range(miniComputeInt(a.arg(2)), 4), a.checkint(3)); LuaValue.NONE }
            method("get_f32") { b, a -> LuaValue.valueOf(b.store.nio().getFloat(b.range(miniComputeInt(a.arg(2)), 4)).toDouble()) }
            method("set_f32") { b, a -> b.store.nio().putFloat(b.range(miniComputeInt(a.arg(2)), 4), a.checkdouble(3).toFloat()); LuaValue.NONE }
            method("get_f64") { b, a -> LuaValue.valueOf(b.store.nio().getDouble(b.range(miniComputeInt(a.arg(2)), 8))) }
            method("set_f64") { b, a -> b.store.nio().putDouble(b.range(miniComputeInt(a.arg(2)), 8), a.checkdouble(3)); LuaValue.NONE }
            method("write_f32") { b, a ->
                val t = a.checktable(3)
                if (t.length() > MAX_BYTES / 4) throw LuaError("buf 写入过大")
                val size = t.length() * 4
                val start = b.range(miniComputeInt(a.arg(2)), size)
                val nio = b.store.nio()
                for (i in 0 until t.length()) nio.putFloat(start + i * 4, t.rawget(i + 1).checkdouble().toFloat())
                LuaValue.valueOf(size)
            }
            method("slice") { b, a ->
                val off = miniComputeInt(a.arg(2))
                val size = miniComputeInt(a.arg(3), b.byteLength - off)
                MiniBuffer(b.store, b.range(off, size), size)
            }
            method("fill") { b, a ->
                val off = miniComputeInt(a.arg(3), 0)
                val size = miniComputeInt(a.arg(4), b.byteLength - off)
                val start = b.range(off, size)
                b.store.data.fill(a.checkint(2).toByte(), start, start + size)
                b
            }
            method("copy_from") { b, a ->
                val src = a.arg(3) as? MiniBuffer ?: throw LuaError("copy_from 需要源 buf")
                val srcOff = miniComputeInt(a.arg(4), 0)
                val size = miniComputeInt(a.arg(5), src.byteLength - srcOff)
                val dstStart = b.range(miniComputeInt(a.arg(2)), size)
                val srcStart = src.range(srcOff, size)
                System.arraycopy(src.store.data, srcStart, b.store.data, dstStart, size)
                LuaValue.valueOf(size)
            }
            method("to_string") { b, a ->
                val off = miniComputeInt(a.arg(2), 0)
                val size = miniComputeInt(a.arg(3), b.byteLength - off)
                // LuaString is immutable; copy so future buffer writes cannot mutate a Lua string.
                LuaString.valueOf(b.store.data.copyOfRange(b.range(off, size), b.offset + off + size))
            }
            set(LuaValue.INDEX, methods)
            set(LuaValue.METATABLE, LuaValue.valueOf("buf"))
        }
        fun library(): LuaTable = LuaTable().apply {
            set("alloc", miniComputeFn { alloc(miniComputeInt(it.arg1())) })
            set("from_string", miniComputeFn {
                val s = it.checkstring(1)
                if (s.m_length > MAX_BYTES) throw LuaError("buf 超过 16 MiB 限制")
                val bytes = ByteArray(s.m_length)
                s.copyInto(0, bytes, 0, bytes.size)
                MiniBuffer(bytes)
            })
            for ((name, width) in listOf("from_u8" to 1, "from_i16" to 2, "from_f32" to 4)) {
                set(name, miniComputeFn { a ->
                    val t = a.checktable(1)
                    if (t.length() > MAX_BYTES / width) throw LuaError("buf 超过 16 MiB 限制")
                    val b = alloc(t.length() * width)
                    val nio = b.store.nio()
                    for (i in 0 until t.length()) when (width) {
                        1 -> b.store.data[i] = t.rawget(i + 1).checkint().toByte()
                        2 -> nio.putShort(i * 2, t.rawget(i + 1).checkint().toShort())
                        4 -> nio.putFloat(i * 4, t.rawget(i + 1).checkdouble().toFloat())
                    }
                    b
                })
            }
        }
        fun floats(v: LuaValue): FloatArray = when (v) {
            is MiniBuffer -> {
                if (v.byteLength % 4 != 0) throw LuaError("f32 buf 长度必须为 4 的倍数")
                FloatArray(v.byteLength / 4) { v.f32(it) }
            }
            is LuaTable -> {
                if (v.length() > MAX_BYTES / 4) throw LuaError("数字数组过大")
                FloatArray(v.length()) { v.rawget(it + 1).checkdouble().toFloat() }
            }
            else -> throw LuaError("需要 buf 或数字数组表")
        }
    }
}

internal fun installMiniCompute(globals: Globals, resolveBytes: (String) -> ByteArray) {
    globals.set("buf", MiniBuffer.library())
    globals.set("gfx3d", MiniMath3d.library())
    globals.set("wasm", miniWasmLibrary(resolveBytes))
}
