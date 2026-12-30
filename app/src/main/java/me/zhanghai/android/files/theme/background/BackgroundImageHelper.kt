package me.zhanghai.android.files.theme.background

import android.app.Activity
import android.content.Context
import android.view.View
import android.view.ViewGroup
import androidx.core.graphics.ColorUtils
import androidx.core.view.children
import com.google.android.material.appbar.AppBarLayout
import com.google.android.material.card.MaterialCardView
import me.zhanghai.android.files.R
import me.zhanghai.android.files.util.getColorByAttr

/** Draws the picture chosen by the user as it is, behind the whole screen. */
object BackgroundImageHelper {
    /** Opacity of cards over the picture, from 0 (invisible) to 255 (opaque). */
    private const val SURFACE_ALPHA = 90

    /** Opacity of the border around cards, from 0 (invisible) to 255 (opaque). */
    private const val BORDER_ALPHA = 70

    /** Must be called after the window decor view is created, or the theme overrides it. */
    fun applyToWindow(activity: Activity) {
        val image = BackgroundImage.load(activity) ?: return
        activity.window.setBackgroundDrawable(CenterCropDrawable(image))
    }

    /** Prepares the views of a screen that was just created for being shown over the picture. */
    fun applyToScreen(view: View) {
        if (BackgroundImage.load(view.context) == null) {
            return
        }
        when (view) {
            is AppBarLayout -> applyToAppBar(view)
            is MaterialCardView -> {
                view.setCardBackgroundColor(getSurfaceColor(view.context))
                view.strokeColor = getBorderColor(view.context)
            }
        }
        if (view is ViewGroup) {
            for (child in view.children) {
                applyToScreen(child)
            }
        }
    }

    /** Replaces the opaque background of a list row with one that lets the picture show. */
    fun applyToRow(view: View) {
        if (BackgroundImage.load(view.context) == null) {
            return
        }
        view.setBackgroundColor(getSurfaceColor(view.context))
    }

    /** A surface color through which the picture can be seen while text stays readable. */
    fun getSurfaceColor(context: Context): Int =
        ColorUtils.setAlphaComponent(
            context.getColorByAttr(com.google.android.material.R.attr.colorSurface), SURFACE_ALPHA
        )

    /** A faint shade of the text color, which shows on both light and dark backgrounds. */
    fun getBorderColor(context: Context): Int =
        ColorUtils.setAlphaComponent(
            context.getColorByAttr(android.R.attr.textColorPrimary), BORDER_ALPHA
        )

    /** Removes the opaque app bar background so that the picture is visible. */
    fun applyToAppBar(appBarLayout: AppBarLayout) {
        if (BackgroundImage.load(appBarLayout.context) == null) {
            return
        }
        appBarLayout.isLiftOnScroll = false
        appBarLayout.background = null
        appBarLayout.elevation = 0f
        appBarLayout.stateListAnimator = null
        appBarLayout.findViewById<View>(R.id.breadcrumbLayout)?.background = null
    }
}
