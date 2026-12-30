package me.zhanghai.android.files.viewer.image.edit

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.min

/** Shows a picture with a frame that can be dragged to choose the part to keep. */
class CropView(context: Context, attributes: AttributeSet?) : View(context, attributes) {
    var bitmap: Bitmap? = null
        set(value) {
            field = value
            invalidate()
        }

    var crop = CropArea.FULL
        set(value) {
            field = value
            invalidate()
        }

    var onCropChanged: () -> Unit = {}

    private val density = resources.displayMetrics.density

    private val margin = 32 * density

    private val touchSize = 32 * density

    private val image = RectF()

    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)

    private val shadePaint = Paint().apply { color = 0xA0000000.toInt() }

    private val linePaint = Paint().apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
    }

    private val gridPaint = Paint().apply {
        color = 0x80FFFFFF.toInt()
        strokeWidth = density
    }

    private val handlePaint = Paint().apply {
        color = 0xFFD99A2B.toInt()
        strokeWidth = 5 * density
    }

    private var dragged = 0

    private var downX = 0f
    private var downY = 0f
    private var downCrop = CropArea.FULL

    private fun updateImageBounds(bitmap: Bitmap) {
        val scale = min(
            (width - 2 * margin) / bitmap.width, (height - 2 * margin) / bitmap.height
        ).coerceAtLeast(0.001f)
        val shownWidth = bitmap.width * scale
        val shownHeight = bitmap.height * scale
        val left = (width - shownWidth) / 2
        val top = (height - shownHeight) / 2
        image.set(left, top, left + shownWidth, top + shownHeight)
    }

    private fun frame(): RectF =
        RectF(
            image.left + crop.left * image.width(), image.top + crop.top * image.height(),
            image.left + crop.right * image.width(), image.top + crop.bottom * image.height()
        )

    override fun onDraw(canvas: Canvas) {
        val bitmap = bitmap ?: return
        updateImageBounds(bitmap)
        canvas.drawBitmap(bitmap, null, image, bitmapPaint)
        val frame = frame()
        canvas.drawRect(image.left, image.top, image.right, frame.top, shadePaint)
        canvas.drawRect(image.left, frame.bottom, image.right, image.bottom, shadePaint)
        canvas.drawRect(image.left, frame.top, frame.left, frame.bottom, shadePaint)
        canvas.drawRect(frame.right, frame.top, image.right, frame.bottom, shadePaint)
        for (index in 1..2) {
            val x = frame.left + frame.width() * index / 3
            val y = frame.top + frame.height() * index / 3
            canvas.drawLine(x, frame.top, x, frame.bottom, gridPaint)
            canvas.drawLine(frame.left, y, frame.right, y, gridPaint)
        }
        canvas.drawRect(frame, linePaint)
        val length = min(24 * density, min(frame.width(), frame.height()) / 2)
        for ((x, horizontal) in listOf(frame.left to 1f, frame.right to -1f)) {
            for ((y, vertical) in listOf(frame.top to 1f, frame.bottom to -1f)) {
                canvas.drawLine(x, y, x + horizontal * length, y, handlePaint)
                canvas.drawLine(x, y, x, y + vertical * length, handlePaint)
            }
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (bitmap == null || image.width() <= 0 || image.height() <= 0) {
            return false
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragged = findDragged(event.x, event.y)
                if (dragged == 0) {
                    return false
                }
                downX = event.x
                downY = event.y
                downCrop = crop
                parent.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_MOVE ->
                drag((event.x - downX) / image.width(), (event.y - downY) / image.height())
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> dragged = 0
        }
        return true
    }

    /** The edges under the finger, or all of the frame. */
    private fun findDragged(x: Float, y: Float): Int {
        val frame = frame()
        if (x < frame.left - touchSize || x > frame.right + touchSize ||
            y < frame.top - touchSize || y > frame.bottom + touchSize) {
            return 0
        }
        var edges = 0
        val toLeft = abs(x - frame.left)
        val toRight = abs(x - frame.right)
        if (min(toLeft, toRight) < touchSize) {
            edges = edges or if (toLeft < toRight) LEFT else RIGHT
        }
        val toTop = abs(y - frame.top)
        val toBottom = abs(y - frame.bottom)
        if (min(toTop, toBottom) < touchSize) {
            edges = edges or if (toTop < toBottom) TOP else BOTTOM
        }
        return if (edges != 0) edges else if (frame.contains(x, y)) MOVE else 0
    }

    private fun drag(x: Float, y: Float) {
        val start = downCrop
        crop = if (dragged == MOVE) {
            val moveX = x.coerceIn(-start.left, (1 - start.right).coerceAtLeast(-start.left))
            val moveY = y.coerceIn(-start.top, (1 - start.bottom).coerceAtLeast(-start.top))
            CropArea(
                start.left + moveX, start.top + moveY, start.right + moveX, start.bottom + moveY
            )
        } else {
            val smallestWidth = min(touchSize / image.width(), start.width)
            val smallestHeight = min(touchSize / image.height(), start.height)
            var left = start.left
            var top = start.top
            var right = start.right
            var bottom = start.bottom
            if (dragged and LEFT != 0) {
                left = (left + x).coerceIn(0f, (right - smallestWidth).coerceAtLeast(0f))
            }
            if (dragged and RIGHT != 0) {
                right = (right + x).coerceIn((left + smallestWidth).coerceAtMost(1f), 1f)
            }
            if (dragged and TOP != 0) {
                top = (top + y).coerceIn(0f, (bottom - smallestHeight).coerceAtLeast(0f))
            }
            if (dragged and BOTTOM != 0) {
                bottom = (bottom + y).coerceIn((top + smallestHeight).coerceAtMost(1f), 1f)
            }
            CropArea(left, top, right, bottom)
        }
        onCropChanged()
    }

    private companion object {
        const val LEFT = 1
        const val TOP = 2
        const val RIGHT = 4
        const val BOTTOM = 8
        const val MOVE = 16
    }
}
