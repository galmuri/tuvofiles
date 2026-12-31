package me.zhanghai.android.files.viewer

import android.app.Activity
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.core.view.isVisible

/** A thin line at the bottom of the screen that shows how far one is, without covering text. */
class ViewerProgressLine(activity: Activity) {
    private val view = View(activity).apply {
        setBackgroundColor(0xB3FF8F00.toInt())
        pivotX = 0f
        elevation = 8 * resources.displayMetrics.density
        isVisible = false
    }

    init {
        val height = (3 * activity.resources.displayMetrics.density).toInt()
        activity.findViewById<ViewGroup>(android.R.id.content)
            .addView(view, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT,
                height, Gravity.BOTTOM))
    }

    /** From 0 at the start to 1 at the end. */
    var fraction: Float
        get() = view.scaleX
        set(value) {
            view.scaleX = value.coerceIn(0f, 1f)
        }

    var isVisible: Boolean
        get() = view.isVisible
        set(value) {
            view.isVisible = value
        }

    fun remove() {
        (view.parent as? ViewGroup)?.removeView(view)
    }
}
