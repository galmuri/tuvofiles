/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer

import android.content.ContextWrapper
import android.content.Context
import android.app.Dialog
import android.app.Activity
import android.content.res.Resources
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.drawable.ColorDrawable
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.Toolbar
import androidx.core.content.edit
import androidx.core.view.WindowCompat
import androidx.core.view.children
import androidx.preference.PreferenceManager
import me.zhanghai.android.files.R
import me.zhanghai.android.files.theme.night.NightModeHelper

/**
 * Makes the screen parts around a viewer dark the same way the page is dark in night mode: the
 * colours of those views are inverted the same amount as the page ("invert(0.9)").
 *
 * Nothing is done when the whole app is already in its dark theme, as those parts are dark then.
 * The views are not recreated, so nothing a person has typed is lost.
 */
object ViewerNight {
    private const val KEY_NATIVE_NIGHT = "viewer_native_night"

    // Same as the page filter "invert(0.9)": c' = 0.9 * (255 - c) + 0.1 * c
    private val filter = ColorMatrixColorFilter(ColorMatrix(floatArrayOf(
        -0.8f, 0f, 0f, 0f, 229.5f,
        0f, -0.8f, 0f, 0f, 229.5f,
        0f, 0f, -0.8f, 0f, 229.5f,
        0f, 0f, 0f, 1f, 0f
    )))

    private val windowBackground = Color.rgb(26, 26, 26)

    /** Darkens [views] and the window around them, or gives them back their own colours. */
    fun apply(activity: AppCompatActivity, night: Boolean, vararg views: View?) {
        val appIsDark = NightModeHelper.isInNightMode(activity)
        val invert = night && !appIsDark
        activity.window.decorView.setTag(R.id.viewer_night_state, invert)
        for (view in views) {
            if (view == null) {
                continue
            }
            if (invert) {
                view.setLayerType(View.LAYER_TYPE_HARDWARE, Paint().apply { colorFilter = filter })
            } else {
                view.setLayerType(View.LAYER_TYPE_NONE, null)
            }
            applyToPopups(activity, view, invert)
        }
        val decor = activity.window.decorView
        if (decor.getTag(R.id.action_night) == null) {
            decor.setTag(R.id.action_night, decor.background ?: NONE)
        }
        val wood = ViewerWood.drawable(activity)
        if (wood != null) {
            decor.background = wood
        } else if (invert) {
            decor.background = ColorDrawable(windowBackground)
        } else {
            val original = decor.getTag(R.id.action_night)
            decor.background = original as? android.graphics.drawable.Drawable
        }
        // The bar with the home and back keys has a colour of its own, which would stay light.
        if (decor.getTag(R.id.action_viewer_wood) == null) {
            decor.setTag(R.id.action_viewer_wood, activity.window.navigationBarColor)
        }
        activity.window.navigationBarColor = if (invert) {
            windowBackground
        } else {
            decor.getTag(R.id.action_viewer_wood) as Int
        }
        WindowCompat.getInsetsController(activity.window, decor).apply {
            if (invert) {
                isAppearanceLightStatusBars = false
                isAppearanceLightNavigationBars = false
            } else if (!appIsDark) {
                isAppearanceLightStatusBars = true
                isAppearanceLightNavigationBars = true
            }
        }
    }

    private val NONE = ColorDrawable(Color.TRANSPARENT)

    /**
     * Darkens a dialog that is shown, the same way as the screen parts, when the viewer it belongs
     * to is dark. The whole window is filtered, so that views made with any context come out right.
     */
    fun darkenDialog(context: Context, dialog: Dialog?) {
        var base: Context? = context
        while (base is ContextWrapper && base !is Activity) {
            base = base.baseContext
        }
        val activity = base as? Activity ?: return
        if (activity.window.decorView.getTag(R.id.viewer_night_state) != true) {
            return
        }
        dialog?.window?.decorView
            ?.setLayerType(View.LAYER_TYPE_HARDWARE, Paint().apply { colorFilter = filter })
    }

    // A popup menu is a window of its own that the colour filter above does not reach, so the
    // theme it is made from is changed instead. It takes effect the next time a menu is opened.
    private fun applyToPopups(activity: AppCompatActivity, view: View, night: Boolean) {
        if (view is Toolbar) {
            val theme = view.context.theme
            // Never the theme of the whole screen.
            if (theme === activity.theme) {
                return
            }
            val original = view.getTag(R.id.action_night) as Resources.Theme?
                ?: view.resources.newTheme().apply { setTo(theme) }
                    .also { view.setTag(R.id.action_night, it) }
            theme.setTo(original)
            if (night) {
                theme.applyStyle(R.style.ThemeOverlay_MaterialFiles_ViewerPopupNight, true)
            }
        } else if (view is ViewGroup) {
            for (child in view.children) {
                applyToPopups(activity, child, night)
            }
        }
    }

    // For the viewers that are made of normal screens, not a web page: one switch for all of them.

    fun isNativeNight(activity: AppCompatActivity): Boolean =
        PreferenceManager.getDefaultSharedPreferences(activity).getBoolean(KEY_NATIVE_NIGHT, false)

    /** Adds the night item to the menu, unless the viewer already has one. */
    fun addMenuItem(activity: AppCompatActivity, menu: Menu) {
        val item = menu.findItem(R.id.action_night)
            ?: menu.add(Menu.NONE, R.id.action_night, Menu.NONE, R.string.pdf_viewer_night).apply {
                setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
                isCheckable = true
            }
        item.isChecked = isNativeNight(activity)
    }

    /** Handles the night item; true when it was that item. */
    fun onMenuItem(activity: AppCompatActivity, item: MenuItem): Boolean {
        if (item.itemId != R.id.action_night) {
            return false
        }
        val night = !isNativeNight(activity)
        PreferenceManager.getDefaultSharedPreferences(activity).edit {
            putBoolean(KEY_NATIVE_NIGHT, night)
        }
        apply(activity, night, activity.findViewById(android.R.id.content))
        activity.invalidateOptionsMenu()
        return true
    }

    /** For onCreate of those viewers. */
    fun applySaved(activity: AppCompatActivity) {
        val night = isNativeNight(activity)
        if (night || ViewerWood.isOn(activity)) {
            apply(activity, night, activity.findViewById(android.R.id.content))
        }
    }
}
