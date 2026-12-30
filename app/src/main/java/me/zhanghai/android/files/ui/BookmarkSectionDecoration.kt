package me.zhanghai.android.files.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import androidx.core.graphics.ColorUtils
import androidx.recyclerview.widget.RecyclerView
import me.zhanghai.android.files.R
import me.zhanghai.android.files.util.getColorByAttr

/** Draws a framed card behind the bookmark rows, so that they stand apart from other rows. */
class BookmarkSectionDecoration(
    context: Context,
    private val isBookmarkRow: (RecyclerView, View) -> Boolean
) : RecyclerView.ItemDecoration() {
    private val density = context.resources.displayMetrics.density
    private val accent = context.getColor(R.color.bookmark_accent)

    private val surfacePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ColorUtils.setAlphaComponent(
            context.getColorByAttr(com.google.android.material.R.attr.colorSurface), 80
        )
    }
    private val tintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ColorUtils.setAlphaComponent(accent, 20)
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ColorUtils.setAlphaComponent(accent, 160)
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
    }

    private val rect = RectF()

    override fun onDraw(canvas: Canvas, parent: RecyclerView, state: RecyclerView.State) {
        var top = Float.MAX_VALUE
        var bottom = -Float.MAX_VALUE
        for (index in 0 until parent.childCount) {
            val child = parent.getChildAt(index)
            if (!isBookmarkRow(parent, child)) {
                continue
            }
            top = minOf(top, child.top + child.translationY)
            bottom = maxOf(bottom, child.bottom + child.translationY)
        }
        if (top > bottom) {
            return
        }
        val inset = 8 * density
        val radius = 16 * density
        rect.set(inset, top, parent.width - inset, bottom)
        canvas.drawRoundRect(rect, radius, radius, surfacePaint)
        canvas.drawRoundRect(rect, radius, radius, tintPaint)
        canvas.drawRoundRect(rect, radius, radius, strokePaint)
    }
}
