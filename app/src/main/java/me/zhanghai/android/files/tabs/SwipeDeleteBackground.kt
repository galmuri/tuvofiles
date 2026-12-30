package me.zhanghai.android.files.tabs

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import me.zhanghai.android.files.R

/** The red area with a trash can that opens up behind a row as it is swiped to the right. */
object SwipeDeleteBackground {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFD32F2F.toInt() }

    fun draw(c: Canvas, recyclerView: RecyclerView, view: View, dX: Float) {
        val density = recyclerView.resources.displayMetrics.density
        val left = view.left.toFloat()
        val area = RectF(left, view.top.toFloat(), left + dX, view.bottom.toFloat())
        c.drawRoundRect(area, 12 * density, 12 * density, paint)
        val icon = ContextCompat.getDrawable(recyclerView.context, R.drawable.trash_icon_white_24dp)
            ?.mutate() ?: return
        val size = (24 * density).toInt()
        val iconLeft = view.left + (20 * density).toInt()
        val iconTop = view.top + (view.height - size) / 2
        icon.setBounds(iconLeft, iconTop, iconLeft + size, iconTop + size)
        // Fades in while the red area is still narrow.
        icon.alpha = (dX / (iconLeft - view.left + size + 12 * density) * 255).toInt().coerceIn(0, 255)
        c.save()
        c.clipRect(area)
        icon.draw(c)
        c.restore()
    }
}
