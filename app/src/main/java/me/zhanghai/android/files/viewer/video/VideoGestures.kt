package me.zhanghai.android.files.viewer.video

import android.annotation.SuppressLint
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs

/**
 * Taps and drags on the picture: a drag sideways seeks, a drag up or down changes the brightness
 * on the left half and the volume on the right half.
 */
class VideoGestures(private val view: View, private val listener: Listener) {
    enum class Drag { SEEK, BRIGHTNESS, VOLUME }

    private var drag: Drag? = null
    private var isIgnored = false

    private val detector = GestureDetector(
        view.context, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                listener.onTap()
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                val side = when {
                    e.x < view.width / 3f -> -1
                    e.x > view.width * 2 / 3f -> 1
                    else -> 0
                }
                listener.onDoubleTap(side)
                return true
            }

            override fun onScroll(
                e1: MotionEvent?,
                e2: MotionEvent,
                distanceX: Float,
                distanceY: Float
            ): Boolean {
                if (e1 == null || isIgnored) {
                    return false
                }
                val x = e2.x - e1.x
                val y = e2.y - e1.y
                var current = drag
                if (current == null) {
                    // Swipes from the edges belong to the system.
                    val density = view.resources.displayMetrics.density
                    val horizontal = 32 * density
                    val vertical = 48 * density
                    if (e1.x < horizontal || e1.x > view.width - horizontal || e1.y < vertical
                        || e1.y > view.height - vertical) {
                        isIgnored = true
                        return false
                    }
                    current = when {
                        abs(x) > abs(y) -> Drag.SEEK
                        e1.x < view.width / 2f -> Drag.BRIGHTNESS
                        else -> Drag.VOLUME
                    }
                    if (!listener.onDragStart(current)) {
                        isIgnored = true
                        return false
                    }
                    drag = current
                }
                val fraction = if (current == Drag.SEEK) {
                    x / view.width
                } else {
                    -y / (view.height * 0.7f)
                }
                listener.onDrag(current, fraction)
                return true
            }
        }
    ).apply { setIsLongpressEnabled(false) }

    init {
        attach()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attach() {
        view.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                drag = null
                isIgnored = false
            }
            detector.onTouchEvent(event)
            if (event.actionMasked == MotionEvent.ACTION_UP
                || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                drag?.let {
                    drag = null
                    listener.onDragEnd(it, event.actionMasked == MotionEvent.ACTION_CANCEL)
                }
            }
            true
        }
    }

    interface Listener {
        fun onTap()

        /** @param side -1 for the left third, 1 for the right third, 0 for the middle */
        fun onDoubleTap(side: Int)

        /** @return whether this kind of drag is possible now */
        fun onDragStart(drag: Drag): Boolean

        /** @param fraction how far the finger went, in screen widths or about screen heights */
        fun onDrag(drag: Drag, fraction: Float)

        fun onDragEnd(drag: Drag, isCanceled: Boolean)
    }
}
