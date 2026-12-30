package me.zhanghai.android.files.viewer.image

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.widget.ImageView

/** Shows another drawable turned clockwise by a multiple of 90 degrees. Animations keep running. */
class RotatedDrawable(val drawable: Drawable, private val degrees: Int) : Drawable(), Animatable,
    Drawable.Callback {
    private val isSideways = degrees % 180 != 0

    init {
        drawable.callback = this
    }

    override fun getIntrinsicWidth(): Int =
        if (isSideways) drawable.intrinsicHeight else drawable.intrinsicWidth

    override fun getIntrinsicHeight(): Int =
        if (isSideways) drawable.intrinsicWidth else drawable.intrinsicHeight

    override fun onBoundsChange(bounds: Rect) {
        val width = if (isSideways) bounds.height() else bounds.width()
        val height = if (isSideways) bounds.width() else bounds.height()
        val left = -width / 2
        val top = -height / 2
        drawable.setBounds(left, top, left + width, top + height)
    }

    override fun draw(canvas: Canvas) {
        val count = canvas.save()
        canvas.translate(bounds.exactCenterX(), bounds.exactCenterY())
        canvas.rotate(degrees.toFloat())
        drawable.draw(canvas)
        canvas.restoreToCount(count)
    }

    override fun setAlpha(alpha: Int) {
        drawable.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        drawable.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    override fun setVisible(visible: Boolean, restart: Boolean): Boolean {
        drawable.setVisible(visible, restart)
        return super.setVisible(visible, restart)
    }

    override fun start() {
        (drawable as? Animatable)?.start()
    }

    override fun stop() {
        (drawable as? Animatable)?.stop()
    }

    override fun isRunning(): Boolean = (drawable as? Animatable)?.isRunning == true

    override fun invalidateDrawable(who: Drawable) {
        invalidateSelf()
    }

    override fun scheduleDrawable(who: Drawable, what: Runnable, `when`: Long) {
        scheduleSelf(what, `when`)
    }

    override fun unscheduleDrawable(who: Drawable, what: Runnable) {
        unscheduleSelf(what)
    }
}

/** Replaces the rotation of the picture shown in this view. */
fun ImageView.setImageRotationDegrees(degrees: Int) {
    val current = drawable ?: return
    val original = (current as? RotatedDrawable)?.drawable ?: current
    // Detach the current drawable first, or detaching it afterwards would also detach the original.
    setImageDrawable(null)
    setImageDrawable(if (degrees == 0) original.apply { callback = null }
        else RotatedDrawable(original, degrees))
    (original as? Animatable)?.start()
}
