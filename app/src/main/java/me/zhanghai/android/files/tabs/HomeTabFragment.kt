package me.zhanghai.android.files.tabs

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.core.view.isVisible
import androidx.core.widget.TextViewCompat
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.snackbar.Snackbar
import java8.nio.file.Path
import java8.nio.file.Paths
import me.zhanghai.android.files.R
import me.zhanghai.android.files.compat.getDrawableCompat
import me.zhanghai.android.files.databinding.HomeTabFragmentBinding
import me.zhanghai.android.files.navigation.BookmarkDirectories
import me.zhanghai.android.files.navigation.BookmarkEditor
import me.zhanghai.android.files.navigation.EditBookmarkDirectoryDialogActivity
import me.zhanghai.android.files.navigation.EditBookmarkDirectoryDialogFragment
import me.zhanghai.android.files.navigation.NavigationItem
import me.zhanghai.android.files.navigation.NavigationItemListLiveData
import me.zhanghai.android.files.navigation.NavigationListAdapter
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.ui.BookmarkSectionDecoration
import me.zhanghai.android.files.ui.ThinDividerItemDecoration
import me.zhanghai.android.files.util.createIntent
import me.zhanghai.android.files.util.layoutInflater
import me.zhanghai.android.files.util.putArgs
import me.zhanghai.android.files.util.startActivitySafe
import me.zhanghai.android.files.util.valueCompat

/**
 * Lists storages, folders and bookmarks. Choosing a folder opens it in a new tab. Long pressing a
 * bookmark selects it and lets it be dragged to another place among the bookmarks.
 */
class HomeTabFragment : Fragment(), NavigationItem.Listener, BookmarkEditor {
    private var binding: HomeTabFragmentBinding? = null
    private var adapter: NavigationListAdapter? = null
    private var itemTouchHelper: ItemTouchHelper? = null

    override var isEditing = false
        private set
    private val selectedIds = mutableSetOf<Long>()
    /**
     * The bars of the editing mode wait for the finger to lift: showing them moves the list, which
     * a row being dragged takes for a movement of the finger and changes places by itself.
     */
    private var isWaitingForDrop = false

    private val finishEditingCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            finishEditing()
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View =
        HomeTabFragmentBinding.inflate(inflater, container, false)
            .also { binding = it }
            .root

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val binding = binding!!
        val context = requireContext()
        binding.recyclerView.layoutManager = LinearLayoutManager(context)
        val adapter = NavigationListAdapter(this, context, this)
        this.adapter = adapter
        binding.recyclerView.adapter = adapter
        // No line next to the divider items between sections, which already are lines.
        binding.recyclerView.addItemDecoration(
            ThinDividerItemDecoration(context) { parent, child ->
                val position = parent.getChildAdapterPosition(child)
                child.id == R.id.itemLayout && position != RecyclerView.NO_POSITION &&
                    (position + 1 >= adapter.itemCount ||
                        adapter.getItemViewType(position + 1) == adapter.getItemViewType(position))
            }
        )
        binding.recyclerView.addItemDecoration(
            BookmarkSectionDecoration(context) { parent, child ->
                val position = parent.getChildAdapterPosition(child)
                position != RecyclerView.NO_POSITION && adapter.isBookmarkRow(position)
            }
        )
        itemTouchHelper = ItemTouchHelper(
            BookmarkDragCallback(adapter, { removeContinueReading(it) }) { onRowDropped() }
        )
            .also { it.attachToRecyclerView(binding.recyclerView) }
        requireActivity().onBackPressedDispatcher
            .addCallback(viewLifecycleOwner, finishEditingCallback)
        NavigationItemListLiveData.observe(viewLifecycleOwner) {
            adapter.replace(it)
            val bookmarkIds = adapter.bookmarkIds
            selectedIds.retainAll(bookmarkIds.toSet())
            if (bookmarkIds.isEmpty()) {
                isEditing = false
            }
            updateEditViews()
        }
    }

    override fun onResume() {
        super.onResume()

        // The documents to continue reading may have changed in a viewer.
        NavigationItemListLiveData.reload()
        // Refresh the free space shown for each storage.
        adapter?.let { it.notifyItemRangeChanged(0, it.itemCount) }
    }

    override fun onPause() {
        super.onPause()

        // Also keeps the back callback of this page from acting while another tab is shown.
        finishEditing()
    }

    override fun onDestroyView() {
        super.onDestroyView()

        itemTouchHelper = null
        adapter = null
        binding = null
    }

    override fun isSelected(id: Long): Boolean = id in selectedIds

    override fun toggleSelected(id: Long) {
        if (!selectedIds.remove(id)) {
            selectedIds.add(id)
        }
        updateEditState()
    }

    override fun toggleEditing() {
        if (isEditing) {
            finishEditing()
        } else {
            isEditing = true
            updateEditState()
        }
    }

    override fun onBookmarkLongClick(holder: RecyclerView.ViewHolder, id: Long) {
        // Start dragging while the finger is still down, before the row is bound again.
        itemTouchHelper?.let {
            // While editing already, the bars are there and nothing moves.
            isWaitingForDrop = !isEditing
            it.startDrag(holder)
        }
        isEditing = true
        selectedIds.add(id)
        updateEditState()
    }

    private fun finishEditing() {
        if (!isEditing) {
            return
        }
        isEditing = false
        isWaitingForDrop = false
        selectedIds.clear()
        updateEditState()
    }

    private fun updateEditState() {
        adapter?.notifyCheckedChanged()
        updateEditViews()
    }

    private fun updateEditViews() {
        finishEditingCallback.isEnabled = isEditing
        val binding = binding ?: return
        val isBarShown = isEditing && !isWaitingForDrop
        binding.editBar.isVisible = isBarShown
        if (!isBarShown) {
            return
        }
        binding.editBar.removeAllViews()
        addEditAction(
            R.string.select_all, R.drawable.select_all_icon_control_normal_24dp, true
        ) {
            selectedIds.addAll(adapter?.bookmarkIds.orEmpty())
            updateEditState()
        }
        addEditAction(
            R.string.navigation_bookmarks_edit, R.drawable.rename_icon_control_normal_24dp,
            selectedIds.size == 1
        ) { editSelectedBookmark() }
        addEditAction(
            R.string.delete, R.drawable.delete_icon_control_normal_24dp, selectedIds.isNotEmpty()
        ) { removeSelectedBookmarks() }
        addEditAction(
            R.string.navigation_bookmarks_done, R.drawable.check_icon_control_normal_24dp, true
        ) { finishEditing() }
    }

    private fun addEditAction(
        @StringRes titleRes: Int,
        @DrawableRes iconRes: Int,
        isEnabled: Boolean,
        onClick: () -> Unit
    ) {
        val editBar = binding!!.editBar
        val button = editBar.context.layoutInflater
            .inflate(R.layout.file_list_selection_action, editBar, false) as TextView
        button.setText(titleRes)
        button.setCompoundDrawablesRelativeWithIntrinsicBounds(
            null, button.context.getDrawableCompat(iconRes), null, null
        )
        TextViewCompat.setCompoundDrawableTintList(button, button.textColors)
        button.isEnabled = isEnabled
        button.alpha = if (isEnabled) 1f else 0.4f
        button.setOnClickListener { onClick() }
        editBar.addView(button)
    }

    private fun editSelectedBookmark() {
        val id = selectedIds.singleOrNull() ?: return
        val bookmarkDirectory = Settings.BOOKMARK_DIRECTORIES.valueCompat.find { it.id == id }
            ?: return
        finishEditing()
        startActivitySafe(
            EditBookmarkDirectoryDialogActivity::class.createIntent()
                .putArgs(EditBookmarkDirectoryDialogFragment.Args(bookmarkDirectory))
        )
    }

    /** Removes at once, and offers to undo instead of asking first. */
    private fun removeSelectedBookmarks() {
        if (selectedIds.isEmpty()) {
            return
        }
        val previous = Settings.BOOKMARK_DIRECTORIES.valueCompat.toList()
        val ids = selectedIds.toSet()
        finishEditing()
        BookmarkDirectories.removeAll(ids)
        val binding = binding ?: return
        Snackbar.make(
            binding.root, getString(R.string.navigation_bookmarks_removed_format, ids.size),
            Snackbar.LENGTH_LONG
        )
            .setAction(R.string.navigation_bookmarks_undo) { BookmarkDirectories.restore(previous) }
            .show()
    }

    private fun removeContinueReading(item: me.zhanghai.android.files.navigation.ContinueReadingItem) {
        me.zhanghai.android.files.viewer.ReadingHistory.remove(requireContext(), item.entry.uri)
        NavigationItemListLiveData.reload()
    }

    private fun onRowDropped() {
        isWaitingForDrop = false
        saveBookmarkOrder()
        updateEditViews()
    }

    private fun saveBookmarkOrder() {
        val adapter = adapter ?: return
        BookmarkDirectories.reorder(adapter.bookmarkIds)
    }

    /** Nothing is highlighted on the home tab. */
    override val currentPath: Path
        get() = Paths.get("")

    override fun navigateTo(path: Path) {
        (parentFragment as TabHost).openTab(path)
    }

    override fun navigateToRoot(path: Path) {
        (parentFragment as TabHost).openTab(path)
    }

    override fun launchIntent(intent: Intent) {
        startActivitySafe(intent)
    }

    override fun closeNavigationDrawer() {}
}
