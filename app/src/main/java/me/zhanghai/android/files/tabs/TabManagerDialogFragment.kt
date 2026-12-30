package me.zhanghai.android.files.tabs

import android.app.Dialog
import android.os.Bundle
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatDialogFragment
import androidx.core.widget.TextViewCompat
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import me.zhanghai.android.files.R
import me.zhanghai.android.files.compat.getDrawableCompat
import me.zhanghai.android.files.databinding.TabManagerDialogBinding
import me.zhanghai.android.files.navigation.BookmarkDirectories
import me.zhanghai.android.files.navigation.BookmarkDirectory
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.util.layoutInflater
import me.zhanghai.android.files.util.showToast
import me.zhanghai.android.files.util.valueCompat

/** Lists all tabs, for switching, reordering and closing many of them at once. */
class TabManagerDialogFragment : AppCompatDialogFragment() {
    private var binding: TabManagerDialogBinding? = null
    private var adapter: TabManagerAdapter? = null
    private var dialogShown: Dialog? = null

    private val selectedIds = mutableSetOf<Long>()

    private val host: TabsFragment
        get() = requireParentFragment() as TabsFragment

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        savedInstanceState?.getLongArray(STATE_SELECTED_IDS)?.let {
            selectedIds.addAll(it.toList())
        }
        val builder = MaterialAlertDialogBuilder(requireContext(), theme)
        val binding = TabManagerDialogBinding.inflate(builder.context.layoutInflater)
        this.binding = binding
        lateinit var itemTouchHelper: ItemTouchHelper
        val adapter = TabManagerAdapter(
            onClick = {
                host.selectTab(it.id)
                dismiss()
            },
            onToggle = {
                if (!selectedIds.remove(it.id)) {
                    selectedIds.add(it.id)
                }
                update()
            },
            onClose = { closeTabs(setOf(it.id)) },
            onStartDrag = { itemTouchHelper.startDrag(it) }
        )
        this.adapter = adapter
        binding.recyclerView.layoutManager = LinearLayoutManager(builder.context)
        binding.recyclerView.adapter = adapter
        itemTouchHelper = ItemTouchHelper(DragCallback(adapter))
        itemTouchHelper.attachToRecyclerView(binding.recyclerView)
        val dialog = builder
            .setTitle(R.string.tabs_manage)
            .setView(binding.root)
            .setNeutralButton(R.string.tabs_close_all) { _, _ -> host.closeAllTabs() }
            .setNegativeButton(R.string.close, null)
            .create()
        dialogShown = dialog
        update()
        return dialog
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)

        outState.putLongArray(STATE_SELECTED_IDS, selectedIds.toLongArray())
    }

    override fun onDestroyView() {
        super.onDestroyView()

        binding = null
        adapter = null
        dialogShown = null
    }

    private val folderTabs: List<TabSpec>
        get() = host.allTabs.filter { it.id != TabsFragment.HOME_ID }

    /** Tabs showing the same folder as another one. The current tab is the one that stays. */
    private fun findDuplicateIds(): Set<Long> {
        val currentId = host.currentTabId
        return folderTabs.groupBy { it.pathUri }.values
            .flatMap { group ->
                val kept = group.find { it.id == currentId } ?: group.first()
                group.filter { it.id != kept.id }
            }
            .mapTo(mutableSetOf()) { it.id }
    }

    private fun update() {
        val binding = binding ?: return
        val folderTabs = folderTabs
        selectedIds.retainAll(folderTabs.map { it.id }.toSet())
        adapter?.replace(host.allTabs, selectedIds.toSet(), host.currentTabId)
        dialogShown?.setTitle(getString(R.string.tabs_manage_title_format, folderTabs.size))
        binding.actionBar.removeAllViews()
        val hasSelection = selectedIds.isNotEmpty()
        addAction(
            R.string.select_all, R.drawable.select_all_icon_control_normal_24dp,
            folderTabs.isNotEmpty()
        ) {
            if (selectedIds.size == folderTabs.size) {
                selectedIds.clear()
            } else {
                selectedIds.addAll(folderTabs.map { it.id })
            }
            update()
        }
        addAction(
            R.string.tabs_close_selected, R.drawable.close_icon_control_normal_24dp, hasSelection
        ) { closeTabs(selectedIds.toSet()) }
        val selectedTabs = folderTabs.filter { it.id in selectedIds }
        val shouldPin = selectedTabs.any { !it.isPinned }
        addAction(
            if (shouldPin) R.string.tabs_pin else R.string.tabs_unpin,
            R.drawable.lock_icon_white_24dp, hasSelection
        ) {
            host.setPinned(selectedIds.toSet(), shouldPin)
            selectedIds.clear()
            update()
        }
        addAction(
            R.string.tabs_bookmark_selected, R.drawable.bookmark_star_icon_24dp, hasSelection
        ) { bookmarkSelectedTabs() }
        // What does not depend on the selection comes last.
        addAction(
            R.string.tabs_reopen, R.drawable.restore_icon_control_normal_24dp, host.canReopenTabs
        ) {
            host.reopenClosedTabs()
            updateLater()
        }
        val duplicateIds = findDuplicateIds()
        addAction(
            R.string.tabs_close_duplicates, R.drawable.copy_icon_control_normal_24dp,
            duplicateIds.isNotEmpty()
        ) { closeTabs(duplicateIds) }
    }

    // The tabs bar selects the tab to be shown in a posted task, so read it after that.
    private fun updateLater() {
        binding?.root?.post { update() }
    }

    private fun addAction(
        @StringRes titleRes: Int,
        @DrawableRes iconRes: Int,
        isEnabled: Boolean,
        onClick: () -> Unit
    ) {
        val actionBar = binding!!.actionBar
        val button = actionBar.context.layoutInflater
            .inflate(R.layout.file_list_selection_action, actionBar, false) as TextView
        button.setText(titleRes)
        button.setCompoundDrawablesRelativeWithIntrinsicBounds(
            null, button.context.getDrawableCompat(iconRes), null, null
        )
        TextViewCompat.setCompoundDrawableTintList(button, button.textColors)
        button.isEnabled = isEnabled
        button.alpha = if (isEnabled) 1f else 0.4f
        button.setOnClickListener { onClick() }
        actionBar.addView(button)
    }

    private fun closeTabs(tabIds: Set<Long>) {
        host.closeTabs(tabIds)
        selectedIds.removeAll(tabIds)
        updateLater()
    }

    private fun bookmarkSelectedTabs() {
        val bookmarked = Settings.BOOKMARK_DIRECTORIES.valueCompat
            .mapTo(mutableSetOf()) { it.path }
        var count = 0
        for (tab in folderTabs.filter { it.id in selectedIds }) {
            val path = tab.path ?: continue
            if (bookmarked.add(path)) {
                BookmarkDirectories.add(BookmarkDirectory(null, path))
                ++count
            }
        }
        showToast(getString(R.string.tabs_bookmarked_format, count))
        selectedIds.clear()
        update()
    }

    private inner class DragCallback(private val adapter: TabManagerAdapter) :
        ItemTouchHelper.SimpleCallback(ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0) {
        // Dragging is started with the handle of a row.
        override fun isLongPressDragEnabled(): Boolean = false

        override fun onMove(
            recyclerView: RecyclerView,
            viewHolder: RecyclerView.ViewHolder,
            target: RecyclerView.ViewHolder
        ): Boolean {
            val fromPosition = viewHolder.bindingAdapterPosition
            val toPosition = target.bindingAdapterPosition
            // The home tab stays first.
            if (fromPosition <= 0 || toPosition <= 0) {
                return false
            }
            adapter.move(fromPosition, toPosition)
            return true
        }

        override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {}

        override fun clearView(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
            super.clearView(recyclerView, viewHolder)

            // The list may be in the middle of a layout, so apply the order afterwards.
            recyclerView.post {
                if (binding != null) {
                    host.reorderTabs(adapter.tabIds)
                    updateLater()
                }
            }
        }
    }

    companion object {
        private const val STATE_SELECTED_IDS = "selected_ids"
    }
}
