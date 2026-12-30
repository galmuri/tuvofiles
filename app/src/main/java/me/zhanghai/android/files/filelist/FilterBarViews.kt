package me.zhanghai.android.files.filelist

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.animation.ValueAnimator
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout
import android.util.AttributeSet
import android.view.MotionEvent
import android.widget.HorizontalScrollView
import androidx.appcompat.widget.AppCompatTextView

/**
 * The scrolling row of filter chips. While it can scroll sideways, a touch on it is never taken
 * over by the pager of the tabs, so scrolling the chips does not switch to another tab.
 */
class FilterBarScrollView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : HorizontalScrollView(context, attrs) {
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN ->
                if (canScrollHorizontally(1) || canScrollHorizontally(-1)) {
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                parent?.requestDisallowInterceptTouchEvent(false)
        }
        return super.dispatchTouchEvent(event)
    }
}

/** One filter chip: a label, with a line under it while it is selected. */
class FilterTabTextView(context: Context) : AppCompatTextView(context) {
    private val linePaint = Paint()

    var underlineColor: Int = 0
        set(value) {
            field = value
            linePaint.color = value
            invalidate()
        }

    var underlineWidthPx: Float = 0f
        set(value) {
            field = value
            invalidate()
        }

    var isUnderlined: Boolean = false
        set(value) {
            field = value
            invalidate()
        }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (isUnderlined && underlineWidthPx > 0f) {
            canvas.drawRect(
                paddingLeft.toFloat(), height - underlineWidthPx,
                (width - paddingRight).toFloat(), height.toFloat(), linePaint
            )
        }
    }
}

/**
 * The row that holds the chips. The line under the selected chip is drawn here, once, and slides
 * to the newly selected chip instead of jumping.
 */
class FilterGroupLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : LinearLayout(context, attrs) {
    private val linePaint = Paint()
    private var lineLeft = 0f
    private var lineRight = 0f
    private var lineBottom = 0f
    private var isLineShown = false
    private var animator: ValueAnimator? = null

    var lineHeightPx: Float = 0f

    var lineColor: Int
        get() = linePaint.color
        set(value) {
            linePaint.color = value
            invalidate()
        }

    /** Moves the line under [chip], or removes it when [chip] is null. Call after layout. */
    fun moveLineTo(chip: View?) {
        animator?.cancel()
        if (chip == null) {
            isLineShown = false
            invalidate()
            return
        }
        val targetLeft = (chip.left + chip.paddingLeft).toFloat()
        val targetRight = (chip.right - chip.paddingRight).toFloat()
        val targetBottom = chip.bottom.toFloat()
        if (!isLineShown) {
            isLineShown = true
            lineLeft = targetLeft
            lineRight = targetRight
            lineBottom = targetBottom
            invalidate()
            return
        }
        val fromLeft = lineLeft
        val fromRight = lineRight
        lineBottom = targetBottom
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 180
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                val t = it.animatedValue as Float
                lineLeft = fromLeft + (targetLeft - fromLeft) * t
                lineRight = fromRight + (targetRight - fromRight) * t
                invalidate()
            }
            start()
        }
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        if (isLineShown && lineHeightPx > 0f) {
            canvas.drawRect(lineLeft, lineBottom - lineHeightPx, lineRight, lineBottom, linePaint)
        }
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        super.onDetachedFromWindow()
    }
}
