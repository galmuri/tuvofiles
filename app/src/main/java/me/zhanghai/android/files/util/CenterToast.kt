package me.zhanghai.android.files.util

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast

private const val TAG = "center_toast"

/**
 * A message near the top of the screen of an activity, which touches go through. A normal toast sits at the bottom, where it
 * hides the bars for typing and the buttons. Must be called on the main thread.
 */
fun Context.showCenterToast(textRes: Int, duration: Int = Toast.LENGTH_SHORT) {
    showCenterToast(getString(textRes), duration)
}

fun Context.showCenterToast(text: CharSequence, duration: Int = Toast.LENGTH_SHORT) {
    val activity = this as? Activity
    val content = activity?.findViewById<ViewGroup>(android.R.id.content) as? FrameLayout
    if (activity == null || content == null || activity.isFinishing || activity.isDestroyed) {
        showToast(text, duration)
        return
    }
    content.findViewWithTag<View>(TAG)?.let { content.removeView(it) }
    val density = resources.displayMetrics.density
    val view = TextView(this).apply {
        tag = TAG
        this.text = text
        setTextColor(Color.WHITE)
        textSize = 17f
        gravity = Gravity.CENTER
        val horizontal = (20 * density).toInt()
        val vertical = (14 * density).toInt()
        setPadding(horizontal, vertical, horizontal, vertical)
        background = GradientDrawable().apply {
            setColor(0xEE333333.toInt())
            cornerRadius = 12 * density
        }
        elevation = 8 * density
        alpha = 0f
        // Touches go through to what is below, so that nothing is ever blocked.
        isClickable = false
        isFocusable = false
    }
    val margin = (32 * density).toInt()
    content.addView(
        view, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.CENTER_HORIZONTAL
        ).apply { setMargins(margin, (80 * density).toInt(), margin, margin) }
    )
    view.animate().alpha(1f).setDuration(150).start()
    val shown = if (duration == Toast.LENGTH_LONG) 3500L else 2000L
    view.postDelayed({
        if (view.isAttachedToWindow) {
            view.animate().alpha(0f).setDuration(250).withEndAction {
                content.removeView(view)
            }.start()
        }
    }, shown)
}
