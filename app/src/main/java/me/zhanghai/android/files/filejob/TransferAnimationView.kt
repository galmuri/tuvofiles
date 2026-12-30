package me.zhanghai.android.files.filejob

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Sheets of paper flying from one golden folder to another over a walnut panel, in the colors of
 * the app icon.
 */
class TransferAnimationView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {
    private val density = resources.displayMetrics.density

    private val panelPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = density
        color = 0x66E3AA42
    }
    private val trailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2 * density
        strokeCap = Paint.Cap.ROUND
        color = 0x80E3AA42.toInt()
        pathEffect = DashPathEffect(floatArrayOf(2 * density, 7 * density), 0f)
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private val panel = RectF()
    private val trail = Path()
    private val folderBack = Path()
    private val sheet = Path()
    private val corner = Path()
    private val rect = RectF()
    private var phase = 0f

    /** The sheets fly into a trash can instead of a second folder. */
    var isDeleting = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 2200
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            phase = it.animatedValue as Float
            invalidate()
        }
    }

    init {
        // The back of the folder in the units of the app icon.
        folderBack.apply {
            moveTo(3.5f, 5.5f)
            cubicTo(3.5f, 4.7f, 4.2f, 4f, 5f, 4f)
            lineTo(9.6f, 4f)
            cubicTo(10f, 4f, 10.4f, 4.2f, 10.7f, 4.4f)
            lineTo(12.5f, 6f)
            lineTo(19f, 6f)
            cubicTo(19.8f, 6f, 20.5f, 6.7f, 20.5f, 7.5f)
            lineTo(20.5f, 9f)
            lineTo(3.5f, 9f)
            close()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()

        animator.start()
    }

    override fun onDetachedFromWindow() {
        animator.cancel()

        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        super.onSizeChanged(width, height, oldWidth, oldHeight)

        panel.set(density / 2, density / 2, width - density / 2, height - density / 2)
        panelPaint.shader = LinearGradient(
            0f, 0f, 0f, height.toFloat(), 0xFF5E4129.toInt(), 0xFF2C1C0F.toInt(),
            Shader.TileMode.CLAMP
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        val radius = 14 * density
        canvas.drawRoundRect(panel, radius, radius, panelPaint)
        canvas.drawRoundRect(panel, radius, radius, borderPaint)

        val folderSize = 48 * density
        val margin = 14 * density
        val folderTop = height - folderSize - 4 * density
        val startX = margin + folderSize / 2
        val endX = width - margin - folderSize / 2
        // Where the sheets come out and go in.
        val baseY = folderTop + folderSize * 0.4f
        val peakY = 19 * density

        trail.reset()
        trail.moveTo(startX, baseY)
        trail.quadTo((startX + endX) / 2, 2 * peakY - baseY, endX, baseY)
        canvas.drawPath(trail, trailPaint)

        var arrival = 0f
        for (index in 0 until SHEET_COUNT) {
            val position = (phase + index.toFloat() / SHEET_COUNT) % 1f
            val x = startX + (endX - startX) * position
            val y = baseY - (baseY - peakY) * 4 * position * (1 - position)
            // Sheets grow out of the first folder and shrink into the second one.
            val presence = min(1f, min(position, 1 - position) / 0.18f)
            drawSheet(canvas, x, y, 0.45f + 0.55f * presence, presence, -20f + 40f * position)
            if (position > 0.85f) {
                arrival = max(arrival, sin((position - 0.85f) / 0.15f * PI).toFloat())
            }
        }

        drawFolder(canvas, margin, folderTop, folderSize, 1f)
        if (arrival > 0f) {
            glowPaint.color = 0xFFFFD98A.toInt()
            glowPaint.alpha = (60 * arrival).toInt()
            canvas.drawCircle(endX, folderTop + folderSize * 0.55f, folderSize * 0.55f, glowPaint)
        }
        // The second folder gives a little when a sheet arrives.
        val endScale = 1f + 0.07f * arrival
        if (isDeleting) {
            drawTrash(canvas, width - margin - folderSize, folderTop, folderSize, endScale)
        } else {
            drawFolder(canvas, width - margin - folderSize, folderTop, folderSize, endScale)
        }
    }

    /** A trash can in the same units and colors as the folder. */
    private fun drawTrash(canvas: Canvas, left: Float, top: Float, size: Float, scale: Float) {
        canvas.save()
        canvas.translate(left, top)
        canvas.scale(scale, scale, size / 2, size * 0.8f)
        canvas.scale(size / 24, size / 24)
        fill(0x000000, 70)
        rect.set(4f, 19.4f, 20f, 21f)
        canvas.drawOval(rect, fillPaint)
        fill(0xFFE3AA42.toInt(), 255)
        rect.set(6f, 8f, 18f, 20.2f)
        canvas.drawRoundRect(rect, 1.8f, 1.8f, fillPaint)
        fill(0xFFF2C568.toInt(), 255)
        rect.set(4.6f, 6f, 19.4f, 8.4f)
        canvas.drawRoundRect(rect, 0.8f, 0.8f, fillPaint)
        fill(0xFFB7801F.toInt(), 255)
        rect.set(9.4f, 4f, 14.6f, 6f)
        canvas.drawRoundRect(rect, 0.7f, 0.7f, fillPaint)
        for (x in 0..2) {
            rect.set(8.4f + x * 3f, 10.4f, 9.6f + x * 3f, 17.8f)
            canvas.drawRoundRect(rect, 0.6f, 0.6f, fillPaint)
        }
        canvas.restore()
    }

    private fun drawSheet(
        canvas: Canvas,
        x: Float,
        y: Float,
        scale: Float,
        presence: Float,
        degrees: Float
    ) {
        val halfWidth = 10 * density
        val halfHeight = 13 * density
        val fold = 7 * density
        val alpha = (255 * presence).toInt()
        canvas.save()
        canvas.translate(x, y)
        canvas.rotate(degrees)
        canvas.scale(SHEET_SCALE * scale, SHEET_SCALE * scale)
        sheet.reset()
        sheet.moveTo(-halfWidth, -halfHeight)
        sheet.lineTo(halfWidth - fold, -halfHeight)
        sheet.lineTo(halfWidth, -halfHeight + fold)
        sheet.lineTo(halfWidth, halfHeight)
        sheet.lineTo(-halfWidth, halfHeight)
        sheet.close()
        fill(0xFFFFF3DC.toInt(), alpha)
        canvas.drawPath(sheet, fillPaint)
        corner.reset()
        corner.moveTo(halfWidth - fold, -halfHeight)
        corner.lineTo(halfWidth - fold, -halfHeight + fold)
        corner.lineTo(halfWidth, -halfHeight + fold)
        corner.close()
        fill(0xFFD9BE88.toInt(), alpha)
        canvas.drawPath(corner, fillPaint)
        fill(0xFFB7801F.toInt(), alpha)
        for (line in 0..2) {
            val top = -3 * density + line * 5 * density
            val right = if (line == 2) 1 * density else 6 * density
            rect.set(-6 * density, top, right, top + 2 * density)
            canvas.drawRoundRect(rect, density, density, fillPaint)
        }
        canvas.restore()
    }

    /** The folder of the app icon, drawn in its units of 24 per side. */
    private fun drawFolder(canvas: Canvas, left: Float, top: Float, size: Float, scale: Float) {
        canvas.save()
        canvas.translate(left, top)
        canvas.scale(scale, scale, size / 2, size * 0.8f)
        canvas.scale(size / 24, size / 24)
        // A soft shadow under the folder.
        fill(0x000000, 70)
        rect.set(3f, 19.2f, 21f, 21f)
        canvas.drawOval(rect, fillPaint)
        fill(0xFFB7801F.toInt(), 255)
        canvas.drawPath(folderBack, fillPaint)
        fill(0xFFE3AA42.toInt(), 255)
        rect.set(2.8f, 8f, 21.2f, 20f)
        canvas.drawRoundRect(rect, 1.4f, 1.4f, fillPaint)
        fill(0xFFF2C568.toInt(), 255)
        rect.set(4f, 9f, 20f, 9.7f)
        canvas.drawRoundRect(rect, 0.35f, 0.35f, fillPaint)
        fill(0xFFFFF3DC.toInt(), 255)
        rect.set(5.5f, 15.6f, 11.5f, 17f)
        canvas.drawRect(rect, fillPaint)
        canvas.restore()
    }

    private fun fill(color: Int, alpha: Int) {
        fillPaint.color = color
        fillPaint.alpha = alpha
    }

    companion object {
        private const val SHEET_COUNT = 3
        private const val SHEET_SCALE = 0.75f
    }
}
