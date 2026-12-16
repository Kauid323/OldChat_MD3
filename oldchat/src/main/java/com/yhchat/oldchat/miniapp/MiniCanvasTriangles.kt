package com.yhchat.oldchat.miniapp

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Shader
import org.luaj.vm2.*

/** Immutable worker-to-render-thread snapshot; never pass live Lua tables or buffer views to UI. */
internal class MiniCanvasTriangles private constructor(
    private val xy: FloatArray,
    private val colors: IntArray?,
    private val uvs: FloatArray?,
    val image: String?
) {
    val triangleCount: Int get() = xy.size / 6
    private var textureWidth = 0
    private var textureHeight = 0
    private var textureCoordinates: FloatArray? = null

    fun draw(canvas: Canvas, paint: Paint, bitmap: Bitmap? = null) {
        if (xy.isEmpty()) return
        val oldStyle = paint.style
        val oldShader = paint.shader
        try {
            paint.style = Paint.Style.FILL
            var tex: FloatArray? = null
            if (bitmap != null && !bitmap.isRecycled && uvs != null) {
                if (textureWidth != bitmap.width || textureHeight != bitmap.height || textureCoordinates == null) {
                    textureWidth = bitmap.width
                    textureHeight = bitmap.height
                    textureCoordinates = FloatArray(uvs.size) { i -> uvs[i] * if (i % 2 == 0) bitmap.width else bitmap.height }
                }
                tex = textureCoordinates
                paint.shader = BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            } else paint.shader = null
            canvas.drawVertices(Canvas.VertexMode.TRIANGLES, xy.size, xy, 0,
                tex, 0, colors, 0, null, 0, 0, paint)
        } finally {
            paint.style = oldStyle
            paint.shader = oldShader
        }
    }

    companion object {
        private const val MAX_TRIANGLES = 131072
        private const val MAX_VERTICES = MAX_TRIANGLES * 3
        fun snapshot(value: LuaValue): MiniCanvasTriangles = snapshot(listOf(value))

        /** Accept project_mesh result or (xy, colors?, uvs?, indices?, image?). */
        fun snapshot(args: List<LuaValue>): MiniCanvasTriangles {
            val first = args.firstOrNull() ?: throw LuaError("triangles 需要坐标")
            val projection = first.istable() && !first.get("xy").isnil()
            fun arg(index: Int, key: String): LuaValue = if (projection) first.get(key) else args.getOrNull(index) ?: LuaValue.NIL
            val coords = if (projection) first.get("xy") else first
            fun floats(value: LuaValue, max: Int, label: String): FloatArray {
                val size = when (value) {
                    is MiniBuffer -> {
                        if (value.byteLength % 4 != 0) throw LuaError("$label 缓冲长度不齐")
                        value.byteLength / 4
                    }
                    is LuaTable -> value.length()
                    else -> throw LuaError("$label 需要 buf 或数组")
                }
                if (size > max) throw LuaError("$label 过大")
                val result = MiniBuffer.floats(value)
                if (result.any { !it.isFinite() }) throw LuaError("$label 需要有限数字")
                return result
            }
            val xy = floats(coords, MAX_VERTICES * 2, "triangles.xy")
            if (xy.size % 2 != 0) throw LuaError("triangles.xy 需要 xy 二元组")
            val vertices = xy.size / 2
            val rawIndices = arg(3, "indices")
            val indices = when (rawIndices) {
                is MiniBuffer -> {
                    if (rawIndices.byteLength % 2 != 0 || rawIndices.byteLength / 2 > MAX_VERTICES) throw LuaError("triangles.indices 缓冲大小非法")
                    IntArray(rawIndices.byteLength / 2) { rawIndices.store.nio().getShort(rawIndices.range(it * 2, 2)).toInt() and 65535 }
                }
                is LuaTable -> {
                    if (rawIndices.length() > MAX_VERTICES) throw LuaError("triangles.indices 数组过大")
                    val data = IntArray(rawIndices.length()) { miniComputeInt(rawIndices.rawget(it + 1)) }
                    val base = if (data.any { it == 0 }) 0 else 1
                    for (i in data.indices) data[i] -= base
                    data
                }
                else -> if (rawIndices.isnil()) null else throw LuaError("triangles.indices 需要 buf 或数组")
            }
            val available = indices?.size ?: vertices
            val specified = if (projection) first.get("count") else LuaValue.NIL
            val count = miniComputeInt(specified, available / 3)
            if (count < 0 || count > MAX_TRIANGLES || count > available / 3) throw LuaError("triangles 数量越界")
            if (specified.isnil() && available % 3 != 0) throw LuaError("triangles 需要完整三角形")
            val drawn = count * 3
            for (i in 0 until drawn) if (indices != null && (indices[i] < 0 || indices[i] >= vertices)) throw LuaError("triangles 索引越界")
            val rawColors = arg(1, "colors")
            val colors: IntArray? = when (rawColors) {
                is MiniBuffer -> {
                    if (rawColors.byteLength % 4 != 0 || rawColors.byteLength / 4 > MAX_VERTICES) throw LuaError("triangles.colors 缓冲大小非法")
                    IntArray(rawColors.byteLength / 4) { rawColors.store.nio().getInt(rawColors.range(it * 4, 4)) }
                }
                is LuaTable -> {
                    if (rawColors.length() > MAX_VERTICES) throw LuaError("triangles.colors 数组过大")
                    IntArray(rawColors.length()) {
                        val v = rawColors.rawget(it + 1)
                        if (v.isnumber()) v.tolong().toInt() else try { Color.parseColor(v.checkjstring()) } catch (_: IllegalArgumentException) { throw LuaError("triangles 颜色非法") }
                    }
                }
                else -> if (rawColors.isnil()) null else throw LuaError("triangles.colors 需要 buf 或数组")
            }
            val rawUvs = arg(2, "uvs")
            val uvs = if (rawUvs.isnil()) null else floats(rawUvs, MAX_VERTICES * 2, "triangles.uvs")
            val required = if (indices == null) drawn else vertices
            if (colors != null && colors.size < required) throw LuaError("triangles.colors 数量不足")
            if (uvs != null && uvs.size < required * 2) throw LuaError("triangles.uvs 数量不足")
            val rawImage = if (projection && args.getOrNull(1)?.isnil() == false) args[1] else arg(4, "image")
            val image = if (rawImage.isnil()) null else rawImage.checkjstring()
            return MiniCanvasTriangles(
                FloatArray(drawn * 2) { i -> xy[(indices?.get(i / 2) ?: (i / 2)) * 2 + i % 2] },
                colors?.let { c -> IntArray(drawn) { c[indices?.get(it) ?: it] } },
                uvs?.let { uv -> FloatArray(drawn * 2) { i -> uv[(indices?.get(i / 2) ?: (i / 2)) * 2 + i % 2] } },
                image
            )
        }
    }
}
