package me.zhanghai.android.files.tabs

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.widget.FrameLayout

/**
 * Tells when two fingers are brought together, in whatever direction, anywhere in the page: it
 * looks at every touch before the list or the tabs get it, and takes nothing away from them.
 */
class PinchCloseLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {
    /** Called once for a pinch; returns nothing. */
    var onPinchClose: (() -> Unit)? = null

    /** Whether a pinch counts right now. */
    var isPinchEnabled: () -> Boolean = { true }

    private val detector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            private var startSpan = 0f
            private var isDone = false

            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                startSpan = detector.currentSpan
                isDone = false
                return true
            }

            override fun onScale(detector: ScaleGestureDetector): Boolean {
                // Only a clear pinch counts, and only once.
                if (!isDone && startSpan > 0 && detector.currentSpan < startSpan * CLOSE_RATIO
                    && isPinchEnabled()) {
                    isDone = true
                    post { onPinchClose?.invoke() }
                }
                return true
            }
        }
    )

    init {
        // The distance at which two fingers count as a pinch, small so that it works at any angle.
        detector.isQuickScaleEnabled = false
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_POINTER_DOWN && event.pointerCount == 2) {
            // The list scrolling or the tabs swiping must not take the two fingers away.
            parent?.requestDisallowInterceptTouchEvent(true)
        }
        detector.onTouchEvent(event)
        return super.dispatchTouchEvent(event)
    }

    private companion object {
        /** A pinch that brings the fingers to this part of their distance closes the tab. */
        const val CLOSE_RATIO = 0.5f
    }
}
