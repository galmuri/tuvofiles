package me.zhanghai.android.files.viewer

import android.view.View
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.edit
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isVisible
import androidx.preference.PreferenceManager
import me.zhanghai.android.files.R
import me.zhanghai.android.files.util.showToast

/**
 * Leaves only the document on the screen, with a thin line for how far one is. Back ends it.
 * Create it after the other back callbacks, so that it comes before them.
 *
 * @param bars what is hidden meanwhile
 */
class ViewerFullScreen(
    private val activity: AppCompatActivity,
    private val preferenceKey: String,
    private val bars: List<View>
) {
    private val preferences = PreferenceManager.getDefaultSharedPreferences(activity)
    private var progressLine: ViewerProgressLine? = null
    private var isReady = false

    var isShown = false
        private set

    private val backCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            setWanted(false)
        }
    }

    init {
        activity.onBackPressedDispatcher.addCallback(activity, backCallback)
    }

    fun enter() {
        setWanted(true)
        activity.showToast(R.string.notepad_full_screen_hint)
    }

    /** @param isReady whether a document is shown that is not being edited */
    fun update(isReady: Boolean, fraction: Float) {
        this.isReady = isReady
        apply()
        progressLine?.fraction = fraction
    }

    fun onWindowFocusChanged(hasFocus: Boolean) {
        // Dialogs bring the system bars back.
        if (hasFocus && isShown) {
            showSystemBars(false)
        }
    }

    private fun setWanted(isWanted: Boolean) {
        preferences.edit { putBoolean(preferenceKey, isWanted) }
        apply()
    }

    private fun apply() {
        val isFull = isReady && preferences.getBoolean(preferenceKey, false)
        if (isFull) {
            bars.forEach { it.isVisible = false }
            val line = progressLine ?: ViewerProgressLine(activity).also { progressLine = it }
            line.isVisible = true
        } else if (isShown) {
            bars.forEach { it.isVisible = true }
            progressLine?.isVisible = false
        }
        if (isFull != isShown) {
            isShown = isFull
            backCallback.isEnabled = isFull
            showSystemBars(!isFull)
        }
    }

    private fun showSystemBars(isShown: Boolean) {
        val window = activity.window
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        if (isShown) {
            controller.show(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        }
    }
}
