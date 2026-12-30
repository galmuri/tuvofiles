package me.zhanghai.android.files.filelist

import android.view.Menu
import android.view.MenuItem
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.widget.TextViewCompat
import me.zhanghai.android.files.R
import me.zhanghai.android.files.util.layoutInflater

/** Shows the visible items of a menu as a row of buttons with an icon above a label. */
object SelectionActionBar {
    private val ITEM_IDS = intArrayOf(
        R.id.action_cut, R.id.action_copy, R.id.action_open_in_new_tab,
        R.id.action_rename, R.id.action_batch_rename, R.id.action_delete, R.id.action_secure_delete,
        R.id.action_share, R.id.action_archive, R.id.action_extract, R.id.action_remove_metadata
    )

    fun bind(container: ViewGroup, menu: Menu, onClick: (MenuItem) -> Unit) {
        container.removeAllViews()
        for (itemId in ITEM_IDS) {
            val item = menu.findItem(itemId) ?: continue
            if (!item.isVisible) {
                continue
            }
            val button = container.context.layoutInflater
                .inflate(R.layout.file_list_selection_action, container, false) as TextView
            button.text = item.title
            button.setCompoundDrawablesRelativeWithIntrinsicBounds(
                null, item.icon?.constantState?.newDrawable()?.mutate() ?: item.icon, null, null
            )
            TextViewCompat.setCompoundDrawableTintList(button, button.textColors)
            button.setOnClickListener { onClick(item) }
            container.addView(button)
        }
    }
}
