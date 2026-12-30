package me.zhanghai.android.files.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.view.View
import androidx.core.graphics.ColorUtils
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceGroupAdapter
import androidx.recyclerview.widget.RecyclerView
import kotlin.math.roundToInt
import me.zhanghai.android.files.theme.background.BackgroundImage
import me.zhanghai.android.files.theme.background.BackgroundImageHelper
import me.zhanghai.android.files.util.getColorByAttr

/** Draws the preferences of each category together on a rounded card. */
@SuppressLint("RestrictedApi")
class PreferenceCardDecoration(context: Context) : RecyclerView.ItemDecoration() {
    private val density = context.resources.displayMetrics.density
    private val margin = (16 * density).roundToInt()
    private val spacing = (8 * density).roundToInt()
    private val radius = 20 * density
    private val dividerInset = 16 * density

    private val textColor = context.getColorByAttr(android.R.attr.textColorPrimary)
    // A faint shade of the text color works on both light and dark backgrounds.
    private val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        .apply { color = ColorUtils.setAlphaComponent(textColor, 14) }
    // Over the user's picture the cards need a surface of their own to keep the text readable.
    private val surfacePaint = if (BackgroundImage.load(context) != null) {
        Paint(Paint.ANTI_ALIAS_FLAG)
            .apply { color = BackgroundImageHelper.getSurfaceColor(context) }
    } else {
        null
    }
    private val dividerPaint = Paint()
        .apply { color = ColorUtils.setAlphaComponent(textColor, 28) }

    private val borderWidth = density
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = BackgroundImageHelper.getBorderColor(context)
        style = Paint.Style.STROKE
        strokeWidth = borderWidth
    }

    private val path = Path()
    private val rect = RectF()
    private val borderRect = RectF()

    override fun getItemOffsets(
        outRect: Rect,
        view: View,
        parent: RecyclerView,
        state: RecyclerView.State
    ) {
        val position = parent.getChildAdapterPosition(view)
        if (position == RecyclerView.NO_POSITION) {
            return
        }
        outRect.left = margin
        outRect.right = margin
        if (!isCategory(parent, position) && isCardEnd(parent, position + 1)) {
            outRect.bottom = spacing
        }
    }

    override fun onDraw(c: Canvas, parent: RecyclerView, state: RecyclerView.State) {
        for (index in 0..<parent.childCount) {
            val child = parent.getChildAt(index)
            val position = parent.getChildAdapterPosition(child)
            if (position == RecyclerView.NO_POSITION || isCategory(parent, position)) {
                continue
            }
            val isFirst = isCardEnd(parent, position - 1)
            val isLast = isCardEnd(parent, position + 1)
            val top = child.top + child.translationY
            val bottom = child.bottom + child.translationY
            rect.set(child.left.toFloat(), top, child.right.toFloat(), bottom)
            val topRadius = if (isFirst) radius else 0f
            val bottomRadius = if (isLast) radius else 0f
            path.rewind()
            path.addRoundRect(
                rect,
                floatArrayOf(
                    topRadius, topRadius, topRadius, topRadius,
                    bottomRadius, bottomRadius, bottomRadius, bottomRadius
                ),
                Path.Direction.CW
            )
            surfacePaint?.let { c.drawPath(path, it) }
            c.drawPath(path, cardPaint)
            drawBorder(c, isFirst, isLast)
            if (!isLast) {
                c.drawRect(
                    rect.left + dividerInset, bottom - 1, rect.right - dividerInset, bottom,
                    dividerPaint
                )
            }
        }
    }

    /**
     * Draws the part of the card border that belongs to the row in [rect]. An edge shared with
     * another row of the card is moved out of the clipped area, so only the sides remain there.
     */
    private fun drawBorder(canvas: Canvas, isFirst: Boolean, isLast: Boolean) {
        val inset = borderWidth / 2
        val outside = radius * 2
        borderRect.set(
            rect.left + inset,
            if (isFirst) rect.top + inset else rect.top - outside,
            rect.right - inset,
            if (isLast) rect.bottom - inset else rect.bottom + outside
        )
        canvas.save()
        canvas.clipRect(rect)
        canvas.drawRoundRect(borderRect, radius, radius, borderPaint)
        canvas.restore()
    }

    private fun isCategory(parent: RecyclerView, position: Int): Boolean =
        (parent.adapter as PreferenceGroupAdapter).getItem(position) is PreferenceCategory

    /** Whether there is no preference of the same card at this position. */
    private fun isCardEnd(parent: RecyclerView, position: Int): Boolean =
        position < 0 || position >= parent.adapter!!.itemCount || isCategory(parent, position)
}
