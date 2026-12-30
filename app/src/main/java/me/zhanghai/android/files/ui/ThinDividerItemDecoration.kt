package me.zhanghai.android.files.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import androidx.core.graphics.ColorUtils
import androidx.recyclerview.widget.RecyclerView
import me.zhanghai.android.files.util.getColorByAttr
import kotlin.math.roundToInt

/** Draws a thin line under each item accepted by [hasDivider]. */
class ThinDividerItemDecoration(
    context: Context,
    private val hasDivider: (RecyclerView, View) -> Boolean
) : RecyclerView.ItemDecoration() {
    private val thickness =
        context.resources.displayMetrics.density.roundToInt().coerceAtLeast(1).toFloat()
    private val inset = 16 * context.resources.displayMetrics.density
    private val color = context.getColorByAttr(android.R.attr.textColorPrimary)
    private val paint = Paint()

    override fun onDrawOver(c: Canvas, parent: RecyclerView, state: RecyclerView.State) {
        for (index in 0..<parent.childCount) {
            val child = parent.getChildAt(index)
            if (!hasDivider(parent, child)) {
                continue
            }
            paint.color = ColorUtils.setAlphaComponent(color, (ALPHA * child.alpha).roundToInt())
            val bottom = child.bottom + child.translationY
            c.drawRect(
                child.left + inset, bottom - thickness, child.right - inset, bottom, paint
            )
        }
    }

    companion object {
        private const val ALPHA = 56
    }
}
