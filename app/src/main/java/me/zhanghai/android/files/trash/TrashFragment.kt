package me.zhanghai.android.files.trash

import android.os.Bundle
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.application
import me.zhanghai.android.files.databinding.TrashFragmentBinding
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.ui.ScrollingViewOnApplyWindowInsetsListener
import me.zhanghai.android.files.util.showToast
import me.zhanghai.android.files.util.valueCompat

class TrashFragment : Fragment() {
    private lateinit var binding: TrashFragmentBinding
    private val adapter = TrashAdapter(::toggleSelected)

    private var items: List<TrashItem> = emptyList()
    private val selectedKeys = mutableSetOf<String>()
    private var isBusy = false

    private val backCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            selectedKeys.clear()
            update()
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View =
        TrashFragmentBinding.inflate(inflater, container, false)
            .also { binding = it }
            .root

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        super.onActivityCreated(savedInstanceState)

        val activity = requireActivity() as AppCompatActivity
        activity.setSupportActionBar(binding.toolbar)
        activity.supportActionBar!!.setDisplayHomeAsUpEnabled(true)
        setHasOptionsMenu(true)
        activity.onBackPressedDispatcher.addCallback(viewLifecycleOwner, backCallback)
        savedInstanceState?.getStringArrayList(STATE_SELECTED_KEYS)?.let {
            selectedKeys.addAll(it)
        }
        binding.recyclerView.layoutManager = LinearLayoutManager(activity)
        binding.recyclerView.adapter = adapter
        binding.recyclerView.setOnApplyWindowInsetsListener(
            ScrollingViewOnApplyWindowInsetsListener(binding.recyclerView)
        )
        binding.selectAllButton.setOnClickListener {
            if (selectedKeys.size == items.size) {
                selectedKeys.clear()
            } else {
                items.forEach { selectedKeys.add(it.entry.directory.path) }
            }
            update()
        }
        binding.restoreButton.setOnClickListener { restore(selectedItems()) }
        binding.deleteButton.setOnClickListener { confirmDelete(selectedItems()) }
    }

    override fun onResume() {
        super.onResume()

        reload()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)

        outState.putStringArrayList(STATE_SELECTED_KEYS, ArrayList(selectedKeys))
    }

    override fun onCreateOptionsMenu(menu: Menu, inflater: MenuInflater) {
        super.onCreateOptionsMenu(menu, inflater)

        menu.add(Menu.NONE, MENU_EMPTY, Menu.NONE, R.string.trash_empty).apply {
            setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
        }
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean =
        if (item.itemId == MENU_EMPTY) {
            confirmDelete(items)
            true
        } else {
            super.onOptionsItemSelected(item)
        }

    private fun reload() {
        val context = application
        val days = Settings.TRASH_RETENTION.valueCompat.days
        TrashOperations.run({
            if (days != null) {
                Trash.deleteOlderThan(context, days)
            }
            Trash.list(context).map { TrashItem(it, it.file.isDirectory, Trash.getSize(it)) }
        }) { newItems ->
            if (view == null) {
                return@run
            }
            items = newItems
            isBusy = false
            selectedKeys.retainAll(newItems.map { it.entry.directory.path }.toSet())
            binding.progress.isVisible = false
            update()
        }
    }

    private fun update() {
        adapter.replace(items, selectedKeys.toSet())
        binding.emptyView.isVisible = items.isEmpty()
        val hasSelection = selectedKeys.isNotEmpty()
        binding.selectionBar.isVisible = hasSelection
        backCallback.isEnabled = hasSelection
        requireActivity().title = if (hasSelection) {
            getString(R.string.trash_selected_title_format, selectedKeys.size)
        } else {
            getString(R.string.trash_title)
        }
    }

    private fun toggleSelected(item: TrashItem) {
        val key = item.entry.directory.path
        if (!selectedKeys.remove(key)) {
            selectedKeys.add(key)
        }
        update()
    }

    private fun selectedItems(): List<TrashItem> =
        items.filter { it.entry.directory.path in selectedKeys }

    private fun restore(targets: List<TrashItem>) {
        runOnTargets(targets, { Trash.restore(it) != null }, R.string.trash_restored_format,
            R.string.trash_restore_failed_format)
    }

    private fun confirmDelete(targets: List<TrashItem>) {
        if (targets.isEmpty() || isBusy) {
            return
        }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.trash_delete_title)
            .setMessage(getString(R.string.trash_delete_message_format, targets.size))
            .setPositiveButton(R.string.trash_delete_permanently) { _, _ ->
                runOnTargets(targets, { Trash.deletePermanently(it) },
                    R.string.trash_deleted_format, R.string.trash_delete_failed_format)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun runOnTargets(
        targets: List<TrashItem>,
        action: (Trash.Entry) -> Boolean,
        doneRes: Int,
        failedRes: Int
    ) {
        if (targets.isEmpty() || isBusy) {
            return
        }
        isBusy = true
        binding.progress.isVisible = true
        selectedKeys.clear()
        update()
        val context = application
        TrashOperations.run({ targets.count { action(it.entry) } }) { doneCount ->
            val failedCount = targets.size - doneCount
            if (failedCount == 0) {
                context.showToast(context.getString(doneRes, doneCount))
            } else {
                context.showToast(context.getString(failedRes, failedCount))
            }
            if (view != null) {
                reload()
            }
        }
    }

    companion object {
        private const val STATE_SELECTED_KEYS = "selected_keys"
        private const val MENU_EMPTY = 1
    }
}
