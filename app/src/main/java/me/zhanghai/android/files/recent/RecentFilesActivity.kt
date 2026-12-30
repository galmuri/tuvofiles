package me.zhanghai.android.files.recent

import android.os.Bundle
import android.os.Environment
import android.text.format.DateUtils
import android.text.format.Formatter
import android.view.LayoutInflater
import android.util.TypedValue
import android.view.View
import android.view.Menu
import android.view.MenuItem
import android.view.ViewGroup
import androidx.activity.OnBackPressedCallback
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File
import java8.nio.file.Path
import java8.nio.file.Paths
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.theme.background.BackgroundImageHelper
import me.zhanghai.android.files.theme.background.BackgroundImageScreen
import me.zhanghai.android.files.databinding.RecentFileRowBinding
import me.zhanghai.android.files.databinding.RecentFilesActivityBinding
import me.zhanghai.android.files.file.MimeType
import me.zhanghai.android.files.file.fileProviderUri
import me.zhanghai.android.files.file.guessFromPath
import me.zhanghai.android.files.filelist.FileListActivity
import me.zhanghai.android.files.provider.linux.media.MediaScanner
import me.zhanghai.android.files.trash.Trash
import me.zhanghai.android.files.util.createSendStreamIntent
import me.zhanghai.android.files.util.showToast
import me.zhanghai.android.files.util.startActivitySafe
import me.zhanghai.android.files.util.withChooser

/** The files that have been made or changed lately, newest first. */
class RecentFilesActivity : AppActivity(), BackgroundImageScreen {
    private lateinit var binding: RecentFilesActivityBinding

    private val root: File = Environment.getExternalStorageDirectory()

    private var scan: RecentScan? = null

    private var scanJob: Job? = null

    private var days = DEFAULT_DAYS

    private var category = RecentCategory.ALL

    private var shown = emptyList<RecentFile>()

    private val adapter = Adapter()

    /** The paths of the files picked to be deleted. While there are any, a tap picks a file. */
    private val selected = linkedSetOf<String>()

    /** The file whose actions are shown now; it stays marked while the dialog is open. */
    private var actionPath: String? = null

    private val selectionBackCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            clearSelection()
        }
    }

    private val preferences
        get() = getSharedPreferences("recent_files", MODE_PRIVATE)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        days = preferences.getInt(KEY_DAYS, DEFAULT_DAYS).takeIf { it in PERIODS } ?: DEFAULT_DAYS
        // The kind that was chosen last time stays chosen.
        category = preferences.getString(KEY_CATEGORY, null)
            ?.let { name -> RecentCategory.values().firstOrNull { it.name == name } }
            ?: RecentCategory.ALL
        binding = RecentFilesActivityBinding.inflate(layoutInflater)
        setContentView(binding.root)
        BackgroundImageHelper.applyToScreen(binding.root)
        setSupportActionBar(binding.toolbar)
        supportActionBar!!.setDisplayHomeAsUpEnabled(true)
        setTitle(R.string.recent_title)
        onBackPressedDispatcher.addCallback(this, selectionBackCallback)
        binding.recyclerView.layoutManager = LinearLayoutManager(this)
        binding.recyclerView.adapter = adapter
        setUpCategories()
        search()
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    private fun setUpCategories() {
        val names = listOf(
            RecentCategory.ALL to R.string.recent_all, RecentCategory.PHOTO to R.string.recent_photo,
            RecentCategory.DOCUMENT to R.string.recent_document,
            RecentCategory.DEVELOPMENT to R.string.recent_development,
            RecentCategory.MEDIA to R.string.recent_media,
            RecentCategory.ARCHIVE to R.string.recent_archive, RecentCategory.APK to R.string.recent_apk
        )
        for ((value, name) in names) {
            val chip = Chip(this).apply {
                id = View.generateViewId()
                setText(name)
                textSize = 14f
                isCheckable = true
                isChecked = value == category
                setOnClickListener {
                    category = value
                    preferences.edit().putString(KEY_CATEGORY, value.name).apply()
                    update()
                }
            }
            binding.categoryGroup.addView(chip)
        }
    }

    // Menu.

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        super.onCreateOptionsMenu(menu)

        menuInflater.inflate(R.menu.recent_files, menu)
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        val isSelecting = selected.isNotEmpty()
        menu.findItem(R.id.action_delete).isVisible = isSelecting
        menu.findItem(R.id.action_select_all).isVisible = isSelecting
        menu.findItem(R.id.action_period).isVisible = !isSelecting
        menu.findItem(R.id.action_refresh).isVisible = !isSelecting
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean =
        when (item.itemId) {
            R.id.action_delete -> {
                confirmDelete()
                true
            }
            R.id.action_select_all -> {
                selected.addAll(shown.map { it.file.path })
                onSelectionChanged()
                true
            }
            R.id.action_period -> {
                choosePeriod()
                true
            }
            R.id.action_refresh -> {
                search()
                true
            }
            else -> super.onOptionsItemSelected(item)
        }

    private fun periodName(days: Int): String =
        getString(
            when (days) {
                1 -> R.string.recent_days_1
                3 -> R.string.recent_days_3
                7 -> R.string.recent_days_7
                14 -> R.string.recent_days_14
                else -> R.string.recent_days_30
            }
        )

    private fun choosePeriod() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.recent_period)
            .setSingleChoiceItems(
                PERIODS.map { periodName(it) }.toTypedArray(), PERIODS.indexOf(days)
            ) { dialog, index ->
                dialog.dismiss()
                days = PERIODS[index]
                preferences.edit().putInt(KEY_DAYS, days).apply()
                update()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    // Searching.

    private fun search() {
        scanJob?.cancel()
        if (!root.canRead()) {
            scan = null
            update()
            return
        }
        binding.progress.isVisible = true
        binding.infoText.text = getString(R.string.recent_scanning_format, 0)
        val since = System.currentTimeMillis() - PERIODS.max() * DateUtils.DAY_IN_MILLIS
        scanJob = lifecycleScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    findRecentFiles(root, since, MAX_COUNT, { ensureActive() }) { folders ->
                        runOnUiThread {
                            if (scan == null && binding.progress.isVisible) {
                                binding.infoText.text =
                                    getString(R.string.recent_scanning_format, folders.toInt())
                            }
                        }
                    }
                }
                scan = result
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e.printStackTrace()
                showToast(e.toString())
            }
            binding.progress.isVisible = false
            update()
        }
    }

    private fun update() {
        val scan = scan
        if (scan == null) {
            shown = emptyList()
            adapter.notifyDataSetChanged()
            if (!root.canRead()) {
                binding.emptyText.setText(R.string.recent_no_access)
                binding.emptyText.isVisible = true
            }
            return
        }
        val since = System.currentTimeMillis() - days * DateUtils.DAY_IN_MILLIS
        shown = scan.files.filter {
            it.modified >= since && (category == RecentCategory.ALL || it.category == category)
        }
        selected.retainAll(shown.map { it.file.path }.toSet())
        selectionBackCallback.isEnabled = selected.isNotEmpty()
        adapter.notifyDataSetChanged()
        binding.recyclerView.scrollToPosition(0)
        binding.emptyText.setText(R.string.recent_empty)
        binding.emptyText.isVisible = shown.isEmpty()
        binding.infoText.text = if (scan.isCapped && days == PERIODS.max()) {
            getString(R.string.recent_info_capped_format, periodName(days), shown.size)
        } else {
            getString(R.string.recent_info_format, periodName(days), shown.size)
        }
    }

    // Deleting.

    private fun onSelectionChanged() {
        selectionBackCallback.isEnabled = selected.isNotEmpty()
        title = if (selected.isEmpty()) {
            getString(R.string.recent_title)
        } else {
            getString(R.string.recent_selected_format, selected.size)
        }
        invalidateOptionsMenu()
        adapter.notifyDataSetChanged()
    }

    private fun clearSelection() {
        selected.clear()
        onSelectionChanged()
    }

    private fun toggle(item: RecentFile) {
        if (!selected.remove(item.file.path)) {
            selected.add(item.file.path)
        }
        onSelectionChanged()
    }

    private fun confirmDelete(
        files: List<File> = shown.filter { it.file.path in selected }.map { it.file }
    ) {
        if (files.isEmpty()) {
            return
        }
        val message = if (files.size == 1) {
            getString(R.string.recent_delete_one_format, files[0].name)
        } else {
            getString(R.string.recent_delete_many_format, files.size)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.recent_delete)
            .setMessage(message)
            .setPositiveButton(R.string.recent_to_trash) { _, _ -> delete(files) }
            .setNeutralButton(R.string.recent_delete_forever) { _, _ -> confirmDeleteForever(files) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun confirmDeleteForever(files: List<File>) {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.recent_delete_forever)
            .setMessage(getString(R.string.recent_forever_message_format, files.size))
            .setPositiveButton(R.string.recent_delete_forever) { _, _ -> delete(files, false) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** Moves the files to the trash, from which they can be got back. */
    private fun delete(files: List<File>, toTrash: Boolean = true) {
        lifecycleScope.launch {
            val moved = withContext(Dispatchers.IO) {
                files.filter {
                    if (toTrash) {
                        Trash.move(it)
                    } else {
                        // For good: nothing can get it back.
                        val isDeleted = it.delete()
                        if (isDeleted) {
                            MediaScanner.scan(it, true)
                        }
                        isDeleted
                    }
                }.map { it.path }.toSet()
            }
            scan = scan?.let { old ->
                RecentScan(old.files.filter { it.file.path !in moved }, old.isCapped, old.scanned)
            }
            selected.clear()
            onSelectionChanged()
            update()
            showToast(
                if (moved.size == files.size) {
                    getString(
                        if (toTrash) R.string.trash_moved_format else R.string.recent_deleted_format,
                        moved.size
                    )
                } else {
                    getString(R.string.trash_move_failed_format, files.size - moved.size)
                }
            )
        }
    }

    // Opening.

    private fun pathOf(file: File): Path = Paths.get(file.path)

    private fun open(item: RecentFile) {
        // An archive is looked into from the list of files.
        openFile(item.file) { showInFolder(item) }
    }

    private fun showInFolder(item: RecentFile) {
        val parent = item.file.parentFile ?: return
        FileListActivity.showFolder(this, pathOf(parent))
    }

    private fun share(item: RecentFile) {
        val path = pathOf(item.file)
        startActivitySafe(
            path.fileProviderUri.createSendStreamIntent(MimeType.guessFromPath(item.file.path))
                .withChooser()
        )
    }

    private fun showActions(item: RecentFile) {
        val actions = listOf(
            R.string.recent_open to { open(item) },
            R.string.recent_show_folder to { showInFolder(item) },
            R.string.recent_share to { share(item) },
            R.string.recent_delete to { confirmDelete(listOf(item.file)) },
            R.string.recent_select to { toggle(item) }
        )
        actionPath = item.file.path
        adapter.notifyDataSetChanged()
        MaterialAlertDialogBuilder(this)
            .setTitle(item.file.name)
            .setItems(actions.map { getString(it.first) }.toTypedArray()) { _, index ->
                actions[index].second()
            }
            .setOnDismissListener {
                actionPath = null
                adapter.notifyDataSetChanged()
            }
            .show()
    }

    // The list.

    private inner class Adapter : RecyclerView.Adapter<Holder>() {
        override fun getItemCount(): Int = shown.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
            Holder(RecentFileRowBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val item = shown[position]
            val binding = holder.binding
            binding.nameText.text = item.file.name
            binding.detailText.text = "${DateUtils.formatDateTime(
                this@RecentFilesActivity, item.modified,
                DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or
                    DateUtils.FORMAT_ABBREV_MONTH
            )}  ·  ${Formatter.formatFileSize(this@RecentFilesActivity, item.size)}"
            binding.folderText.text =
                item.file.parent?.removePrefix(root.path)?.ifEmpty { "/" } ?: ""
            val isPicked = item.file.path in selected
            binding.checkBox.isVisible = selected.isNotEmpty()
            binding.checkBox.isChecked = isPicked
            if (isPicked || item.file.path == actionPath) {
                binding.root.setBackgroundColor(0xFFE8DCB8.toInt())
            } else {
                val value = TypedValue()
                theme.resolveAttribute(android.R.attr.selectableItemBackground, value, true)
                binding.root.setBackgroundResource(value.resourceId)
            }
            binding.root.setOnClickListener {
                if (selected.isNotEmpty()) {
                    toggle(item)
                } else {
                    open(item)
                }
            }
            binding.root.setOnLongClickListener {
                if (selected.isNotEmpty()) {
                    toggle(item)
                } else {
                    showActions(item)
                }
                true
            }
        }
    }

    private class Holder(val binding: RecentFileRowBinding) : RecyclerView.ViewHolder(binding.root)

    private companion object {
        const val KEY_DAYS = "days"
        const val KEY_CATEGORY = "category"
        const val DEFAULT_DAYS = 7
        val PERIODS = listOf(1, 3, 7, 14, 30)
    }
}
