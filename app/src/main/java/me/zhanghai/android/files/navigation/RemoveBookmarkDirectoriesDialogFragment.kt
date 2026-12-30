package me.zhanghai.android.files.navigation

import android.app.Dialog
import android.content.DialogInterface
import android.os.Bundle
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatDialogFragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import me.zhanghai.android.files.R
import me.zhanghai.android.files.filelist.toUserFriendlyString
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.util.finish
import me.zhanghai.android.files.util.valueCompat

/** Removes the checked bookmarks at once. Only the bookmarks are removed, not the folders. */
class RemoveBookmarkDirectoriesDialogFragment : AppCompatDialogFragment() {
    private lateinit var bookmarkDirectories: List<BookmarkDirectory>
    private val checkedIds = mutableSetOf<Long>()
    // Also used by the dialog for rows that are shown later.
    private var checkedState: BooleanArray? = null

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        bookmarkDirectories = Settings.BOOKMARK_DIRECTORIES.valueCompat
        savedInstanceState?.getLongArray(STATE_CHECKED_IDS)?.let { ids ->
            checkedIds.addAll(ids.toList())
        }
        val labels = bookmarkDirectories
            .map { "${it.name}\n${it.path.toUserFriendlyString()}" }
            .toTypedArray<CharSequence>()
        val checked = BooleanArray(bookmarkDirectories.size) {
            bookmarkDirectories[it].id in checkedIds
        }
        checkedState = checked
        return MaterialAlertDialogBuilder(requireContext(), theme)
            .setTitle(R.string.navigation_remove_bookmarks_title)
            .setMultiChoiceItems(labels, checked) { _, which, isChecked ->
                val id = bookmarkDirectories[which].id
                if (isChecked) {
                    checkedIds.add(id)
                } else {
                    checkedIds.remove(id)
                }
                updateButtons()
            }
            .setPositiveButton(R.string.navigation_remove_bookmarks_action) { _, _ ->
                BookmarkDirectories.removeAll(checkedIds)
                finish()
            }
            .setNegativeButton(android.R.string.cancel) { _, _ -> finish() }
            .setNeutralButton(R.string.select_all, null)
            .create()
    }

    override fun onStart() {
        super.onStart()

        val dialog = requireDialog() as AlertDialog
        // Set here so that choosing it does not close the dialog.
        dialog.getButton(DialogInterface.BUTTON_NEUTRAL).setOnClickListener {
            val isChecked = checkedIds.size < bookmarkDirectories.size
            for (index in bookmarkDirectories.indices) {
                dialog.listView.setItemChecked(index, isChecked)
                val id = bookmarkDirectories[index].id
                if (isChecked) {
                    checkedIds.add(id)
                } else {
                    checkedIds.remove(id)
                }
                checkedState?.set(index, isChecked)
            }
            updateButtons()
        }
        updateButtons()
    }

    private fun updateButtons() {
        val button = (dialog as? AlertDialog)?.getButton(DialogInterface.BUTTON_POSITIVE) ?: return
        button.isEnabled = checkedIds.isNotEmpty()
        button.text = if (checkedIds.isEmpty()) {
            getString(R.string.navigation_remove_bookmarks_action)
        } else {
            getString(R.string.navigation_remove_bookmarks_action_format, checkedIds.size)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)

        outState.putLongArray(STATE_CHECKED_IDS, checkedIds.toLongArray())
    }

    override fun onCancel(dialog: DialogInterface) {
        super.onCancel(dialog)

        finish()
    }

    companion object {
        private const val STATE_CHECKED_IDS = "checked_ids"
    }
}
