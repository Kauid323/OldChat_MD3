package com.yhchat.oldchat

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.Bundle
import android.os.Parcelable
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Free-aspect crop rectangle and image transform share one matrix for preview and export. */
internal class AvatarCropView(context: Context) : View(context) {
    private var image: Bitmap? = null
    private val crop = RectF()
    private val imagePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val overlayPaint = Paint().apply { color = 0x99000000.toInt() }
    private val framePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = 2f * resources.displayMetrics.density }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x88FFFFFF.toInt(); strokeWidth = resources.displayMetrics.density }
    private val density = resources.displayMetrics.density
    private var zoom = 1f
    private var imageRotation = 0f
    private var panX = 0f
    private var panY = 0f
    private var layoutScale = 0f
    private var previousX = 0f
    private var previousY = 0f
    private var drag = 0
    private var changedByTouch = false
    private var restored: Bundle? = null
    var adjustFrame: Boolean = true
    var onTransform: (Float, Float) -> Unit = { _, _ -> }

    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            val next = (zoom * detector.scaleFactor).coerceIn(MIN_ZOOM, MAX_ZOOM)
            val ratio = next / zoom
            val centerX = width / 2f + panX
            val centerY = height / 2f + panY
            panX += (centerX - detector.focusX) * (ratio - 1f)
            panY += (centerY - detector.focusY) * (ratio - 1f)
            zoom = next
            onTransform(zoom, imageRotation)
            invalidate()
            return true
        }
    })

    init {
        id = android.R.id.custom
        isSaveEnabled = true
        contentDescription = "头像裁切预览；调整裁切框模式可拖动四角和边缘，自由改变比例；移动图片模式可拖动和双指缩放"
        setLayerType(LAYER_TYPE_SOFTWARE, null)
    }

    fun setImage(bitmap: Bitmap) {
        if (image === bitmap) return
        image = bitmap
        reset()
        if (width > 0 && height > 0) restored?.let { restoreGeometry(it); restored = null }
    }

    fun setZoom(value: Float) {
        val next = value.coerceIn(MIN_ZOOM, MAX_ZOOM)
        if (next == zoom) return
        val ratio = next / zoom
        panX += (width / 2f + panX - crop.centerX()) * (ratio - 1f)
        panY += (height / 2f + panY - crop.centerY()) * (ratio - 1f)
        zoom = next
        onTransform(zoom, imageRotation)
        invalidate()
    }

    fun setImageRotation(value: Float) {
        imageRotation = value.coerceIn(-180f, 180f)
        onTransform(zoom, imageRotation)
        invalidate()
    }

    fun reset() {
        zoom = 1f; imageRotation = 0f; panX = 0f; panY = 0f
        layoutScale = defaultFitScale(width, height)
        resetCrop()
        onTransform(zoom, imageRotation)
        invalidate()
    }

    private fun defaultFitScale(w: Int, h: Int): Float {
        val bitmap = image ?: return 1f
        return min((w - 32f * density).coerceAtLeast(1f) / bitmap.width,
            (h - 32f * density).coerceAtLeast(1f) / bitmap.height)
    }

    private fun fitScale(): Float = layoutScale.takeIf { it > 0f } ?: defaultFitScale(width, height)

    private fun resetCrop() {
        val bitmap = image ?: return
        if (width <= 0 || height <= 0) return
        val w = bitmap.width * fitScale()
        val h = bitmap.height * fitScale()
        crop.set((width - w) / 2f, (height - h) / 2f, (width + w) / 2f, (height + h) / 2f)
    }

    private fun imageMatrix(): Matrix {
        val bitmap = image ?: return Matrix()
        return Matrix().apply {
            postTranslate(-bitmap.width / 2f, -bitmap.height / 2f)
            postScale(fitScale() * zoom, fitScale() * zoom)
            postRotate(imageRotation)
            postTranslate(width / 2f + panX, height / 2f + panY)
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        if (oldw > 0 && oldh > 0 && !crop.isEmpty) {
            // Uniformly reframe both the crop and image; x/y normalization would change
            // the selected source pixels and aspect ratio when entering split screen.
            val oldScale = fitScale()
            val sourceCrop = floatArrayOf((crop.left - oldw / 2f) / oldScale, (crop.top - oldh / 2f) / oldScale,
                (crop.right - oldw / 2f) / oldScale, (crop.bottom - oldh / 2f) / oldScale)
            restoreSourceGeometry(sourceCrop, panX / oldScale, panY / oldScale)
        } else {
            layoutScale = defaultFitScale(w, h)
            resetCrop()
        }
        restored?.takeIf { image != null }?.let { restoreGeometry(it); restored = null }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(0xFF202124.toInt())
        // Checkerboard makes transparent and uncovered areas visible before saving.
        val tile = (16f * density).coerceAtLeast(1f)
        val check = Paint().apply { color = 0xFF333537.toInt() }
        for (y in 0..(height / tile).toInt()) for (x in 0..(width / tile).toInt()) {
            if ((x + y) % 2 == 0) canvas.drawRect(x * tile, y * tile, (x + 1) * tile, (y + 1) * tile, check)
        }
        image?.let { canvas.drawBitmap(it, imageMatrix(), imagePaint) }
        if (crop.isEmpty) return
        val shade = Path().apply { fillType = Path.FillType.EVEN_ODD; addRect(0f, 0f, width.toFloat(), height.toFloat(), Path.Direction.CW); addRect(crop, Path.Direction.CW) }
        canvas.drawPath(shade, overlayPaint)
        canvas.drawRect(crop, framePaint)
        for (i in 1..2) {
            canvas.drawLine(crop.left + crop.width() * i / 3, crop.top, crop.left + crop.width() * i / 3, crop.bottom, gridPaint)
            canvas.drawLine(crop.left, crop.top + crop.height() * i / 3, crop.right, crop.top + crop.height() * i / 3, gridPaint)
        }
        val handle = 10f * density
        for (x in listOf(crop.left, crop.right)) for (y in listOf(crop.top, crop.bottom)) {
            canvas.drawCircle(x, y, handle / 2, framePaint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled || image == null) return false
        scaleDetector.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                previousX = event.x; previousY = event.y; changedByTouch = false
                val radius = 28f * density
                drag = if (adjustFrame) {
                    var edges = 0
                    if (event.y in (crop.top - radius)..(crop.bottom + radius)) {
                        if (kotlin.math.abs(event.x - crop.left) < radius) edges = edges or LEFT
                        else if (kotlin.math.abs(event.x - crop.right) < radius) edges = edges or RIGHT
                    }
                    if (event.x in (crop.left - radius)..(crop.right + radius)) {
                        if (kotlin.math.abs(event.y - crop.top) < radius) edges = edges or TOP
                        else if (kotlin.math.abs(event.y - crop.bottom) < radius) edges = edges or BOTTOM
                    }
                    if (edges != 0) edges else if (crop.contains(event.x, event.y)) MOVE_CROP else MOVE_IMAGE
                } else MOVE_IMAGE
            }
            MotionEvent.ACTION_POINTER_DOWN -> { drag = MOVE_IMAGE; previousX = event.x; previousY = event.y }
            MotionEvent.ACTION_POINTER_UP -> {
                drag = MOVE_IMAGE
                val remaining = if (event.actionIndex == 0 && event.pointerCount > 1) 1 else 0
                previousX = event.getX(remaining); previousY = event.getY(remaining)
            }
            MotionEvent.ACTION_MOVE -> {
                if (event.pointerCount == 1 && !scaleDetector.isInProgress) {
                    val dx = event.x - previousX; val dy = event.y - previousY
                    changedByTouch = changedByTouch || kotlin.math.abs(dx) + kotlin.math.abs(dy) > 1f
                    if (drag == MOVE_IMAGE) { panX += dx; panY += dy }
                    else if (drag == MOVE_CROP) crop.offset(dx.coerceIn(-crop.left, width - crop.right), dy.coerceIn(-crop.top, height - crop.bottom))
                    else {
                        val minSize = min(48f * density, min(crop.width(), crop.height())).coerceAtLeast(1f)
                        if (drag and LEFT != 0) crop.left = (crop.left + dx).coerceIn(0f, crop.right - minSize)
                        if (drag and RIGHT != 0) crop.right = (crop.right + dx).coerceIn(crop.left + minSize, width.toFloat())
                        if (drag and TOP != 0) crop.top = (crop.top + dy).coerceIn(0f, crop.bottom - minSize)
                        if (drag and BOTTOM != 0) crop.bottom = (crop.bottom + dy).coerceIn(crop.top + minSize, height.toFloat())
                    }
                    invalidate()
                }
                previousX = event.x; previousY = event.y
            }
            MotionEvent.ACTION_UP -> { if (!changedByTouch) performClick(); parent?.requestDisallowInterceptTouchEvent(false) }
            MotionEvent.ACTION_CANCEL -> parent?.requestDisallowInterceptTouchEvent(false)
        }
        return true
    }

    override fun performClick(): Boolean { super.performClick(); return true }

    /** Capture on the UI thread; the detached immutable snapshot can render on a worker. */
    fun snapshot(): AvatarCropSnapshot {
        val bitmap = image ?: error("图片尚未加载")
        check(!crop.isEmpty && width > 0 && height > 0) { "裁切区域尚未准备好" }
        return AvatarCropSnapshot(bitmap, RectF(crop), imageMatrix(), fitScale() * zoom)
    }

    override fun onSaveInstanceState(): Parcelable = Bundle().apply {
        putParcelable("super", super.onSaveInstanceState())
        val scale = fitScale()
        putFloatArray("crop", floatArrayOf((crop.left - width / 2f) / scale, (crop.top - height / 2f) / scale,
            (crop.right - width / 2f) / scale, (crop.bottom - height / 2f) / scale))
        putFloat("zoom", zoom); putFloat("rotation", imageRotation)
        putFloat("panX", panX / scale); putFloat("panY", panY / scale)
    }

    override fun onRestoreInstanceState(state: Parcelable?) {
        if (state !is Bundle) { super.onRestoreInstanceState(state); return }
        @Suppress("DEPRECATION")
        super.onRestoreInstanceState(state.getParcelable("super"))
        if (width > 0 && image != null) restoreGeometry(state) else restored = state
    }

    private fun restoreGeometry(state: Bundle) {
        if (width <= 0 || height <= 0) { restored = state; return }
        state.getFloatArray("crop")?.takeIf { it.size == 4 }?.let {
            restoreSourceGeometry(it, state.getFloat("panX"), state.getFloat("panY"))
        }
        zoom = state.getFloat("zoom", 1f).coerceIn(MIN_ZOOM, MAX_ZOOM)
        imageRotation = state.getFloat("rotation").coerceIn(-180f, 180f)
        onTransform(zoom, imageRotation)
        invalidate()
    }

    private fun restoreSourceGeometry(bounds: FloatArray, sourcePanX: Float, sourcePanY: Float) {
        val cropWidth = (bounds[2] - bounds[0]).coerceAtLeast(.001f)
        val cropHeight = (bounds[3] - bounds[1]).coerceAtLeast(.001f)
        layoutScale = min(defaultFitScale(width, height), min((width - 16f * density).coerceAtLeast(1f) / cropWidth,
            (height - 16f * density).coerceAtLeast(1f) / cropHeight))
        crop.set(width / 2f + bounds[0] * layoutScale, height / 2f + bounds[1] * layoutScale,
            width / 2f + bounds[2] * layoutScale, height / 2f + bounds[3] * layoutScale)
        panX = sourcePanX * layoutScale; panY = sourcePanY * layoutScale
        val dx = when { crop.left < 0f -> -crop.left; crop.right > width -> width - crop.right; else -> 0f }
        val dy = when { crop.top < 0f -> -crop.top; crop.bottom > height -> height - crop.bottom; else -> 0f }
        crop.offset(dx, dy); panX += dx; panY += dy
    }

    companion object {
        const val MIN_ZOOM = .2f
        const val MAX_ZOOM = 12f
        private const val LEFT = 1
        private const val RIGHT = 2
        private const val TOP = 4
        private const val BOTTOM = 8
        private const val MOVE_CROP = 16
        private const val MOVE_IMAGE = 32
    }
}

internal data class AvatarCropSnapshot(val image: Bitmap, val crop: RectF, val matrix: Matrix, val screenScale: Float) {
    fun render(): Bitmap {
        // Preserve free aspect ratio, avoid upscaling, and bound memory/upload dimensions.
        val scale = min(1536f / max(crop.width(), crop.height()), 1f / screenScale)
        val width = (crop.width() * scale).roundToInt().coerceAtLeast(1)
        val height = (crop.height() * scale).roundToInt().coerceAtLeast(1)
        return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { output ->
            Canvas(output).apply {
                scale(width / crop.width(), height / crop.height())
                translate(-crop.left, -crop.top)
                drawBitmap(image, matrix, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
            }
        }
    }
}
