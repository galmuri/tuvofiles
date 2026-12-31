package me.zhanghai.android.files.viewer

import android.content.Context
import android.view.KeyEvent
import android.view.Menu
import android.view.MenuItem
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import me.zhanghai.android.files.R

/** Turning pages with the volume buttons, which is set once for all the viewers. */
object ViewerPaging {
    private const val KEY_VOLUME_PAGING = "volume_paging"
    private const val KEY_ONE_HAND = "one_hand_paging"

    fun addMenuItem(context: Context, menu: Menu) {
        addCheckItem(context, menu, R.id.action_volume_paging, R.string.viewer_volume_paging)
        addCheckItem(context, menu, R.id.action_one_hand, R.string.viewer_one_hand)
    }

    private fun addCheckItem(context: Context, menu: Menu, id: Int, titleRes: Int) {
        val item = menu.findItem(id)
            ?: menu.add(Menu.NONE, id, Menu.NONE, titleRes).apply {
                setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
                isCheckable = true
            }
        item.isChecked = isChecked(context, keyOf(id))
    }

    /** Handles either of the items added above. */
    fun toggle(context: Context, item: MenuItem) {
        val key = keyOf(item.itemId)
        val isChecked = !isChecked(context, key)
        PreferenceManager.getDefaultSharedPreferences(context).edit {
            putBoolean(key, isChecked)
        }
        item.isChecked = isChecked
    }

    /** Whether a tap on either edge goes on to the next page. */
    fun isOneHand(context: Context): Boolean = isChecked(context, KEY_ONE_HAND)

    private fun keyOf(id: Int): String =
        if (id == R.id.action_one_hand) KEY_ONE_HAND else KEY_VOLUME_PAGING

    /**
     * Turns a page for a volume button: down for the next one, up for the one before. Returns
     * whether the button was used, in which case the volume must not change.
     */
    fun onKeyEvent(
        context: Context,
        event: KeyEvent,
        canTurn: Boolean,
        turn: (Int) -> Unit
    ): Boolean {
        val direction = when (event.keyCode) {
            KeyEvent.KEYCODE_VOLUME_DOWN -> 1
            KeyEvent.KEYCODE_VOLUME_UP -> -1
            else -> return false
        }
        if (!canTurn || !isChecked(context, KEY_VOLUME_PAGING)) {
            return false
        }
        // Holding the button does not run through the document.
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            turn(direction)
        }
        return true
    }

    private fun isChecked(context: Context, key: String): Boolean =
        PreferenceManager.getDefaultSharedPreferences(context).getBoolean(key, false)
}
