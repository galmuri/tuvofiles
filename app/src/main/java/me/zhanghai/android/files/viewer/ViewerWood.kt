package me.zhanghai.android.files.viewer

import android.graphics.Color
import android.graphics.drawable.Drawable
import android.view.Menu
import android.view.MenuItem
import android.webkit.WebView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import me.zhanghai.android.files.R
import me.zhanghai.android.files.theme.background.BackgroundImage
import me.zhanghai.android.files.theme.background.CenterCropDrawable

/**
 * One switch for all document viewers: show the file manager background picture (the wood) behind
 * the page, for the viewers whose page can be see-through: the page viewers (hwp, PDF, sheets) and
 * the plain text editor.
 */
object ViewerWood {
    private const val KEY = "viewer_wood"

    /** Last known state, for building the page address that is loaded without a context. */
    @Volatile
    var active = false
        private set

    /** On only when it is chosen and there is a picture to show. */
    fun isOn(activity: AppCompatActivity): Boolean {
        val on = PreferenceManager.getDefaultSharedPreferences(activity).getBoolean(KEY, false) &&
            BackgroundImage.load(activity) != null
        active = on
        return on
    }

    /** The picture to put behind the page, or null while the option is off. */
    fun drawable(activity: AppCompatActivity): Drawable? =
        if (isOn(activity)) BackgroundImage.load(activity)?.let { CenterCropDrawable(it) } else null

    /** Lets the window show through a web view, when the option is on. */
    fun onWebViewCreated(activity: AppCompatActivity, webView: WebView) {
        if (isOn(activity)) {
            webView.setBackgroundColor(Color.TRANSPARENT)
        }
    }

    fun addMenuItem(activity: AppCompatActivity, menu: Menu) {
        val item = menu.findItem(R.id.action_viewer_wood)
            ?: menu.add(
                Menu.NONE, R.id.action_viewer_wood, Menu.NONE, R.string.viewer_wood
            ).apply {
                setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
                isCheckable = true
            }
        item.isChecked = isOn(activity)
        // Nothing to show when there is no picture.
        item.isEnabled = BackgroundImage.load(activity) != null
    }

    /**
     * Handles the item; true when it was that item. [onChanged] runs after the choice is saved, to
     * set the window background again with [ViewerNight.apply] and redraw what the viewer needs.
     */
    fun onMenuItem(
        activity: AppCompatActivity,
        item: MenuItem,
        webView: WebView?,
        onChanged: (() -> Unit)? = null
    ): Boolean {
        if (item.itemId != R.id.action_viewer_wood) {
            return false
        }
        val on = !PreferenceManager.getDefaultSharedPreferences(activity).getBoolean(KEY, false)
        PreferenceManager.getDefaultSharedPreferences(activity).edit { putBoolean(KEY, on) }
        val shown = isOn(activity)
        webView?.setBackgroundColor(if (shown) Color.TRANSPARENT else Color.WHITE)
        webView?.evaluateJavascript(
            "document.documentElement.classList.toggle('wood', $shown)", null
        )
        onChanged?.invoke()
        activity.invalidateOptionsMenu()
        return true
    }
}
