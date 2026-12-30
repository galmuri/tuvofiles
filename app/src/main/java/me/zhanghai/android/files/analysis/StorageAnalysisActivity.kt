package me.zhanghai.android.files.analysis

import android.os.Bundle
import android.os.Environment
import android.os.StatFs
import android.text.format.Formatter
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.ViewGroup
import androidx.activity.OnBackPressedCallback
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File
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
import me.zhanghai.android.files.databinding.StorageAnalysisActivityBinding
import me.zhanghai.android.files.databinding.StorageRowBinding
import me.zhanghai.android.files.filelist.FileListActivity
import me.zhanghai.android.files.recent.openFile
import me.zhanghai.android.files.util.showToast
import me.zhanghai.android.files.util.startActivitySafe

/** Shows which folders and files take the most space, going down one folder at a time. */
class StorageAnalysisActivity : AppActivity(), BackgroundImageScreen {
    private lateinit var binding: StorageAnalysisActivityBinding

    private val root: File = Environment.getExternalStorageDirectory()

    private var scan: StorageScan? = null

    private var scanJob: Job? = null

    private var current: DirNode? = null

    private var isShowingBiggest = false

    private var rows = emptyList<Row>()

    private val adapter = Adapter()

    private val upCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            goUp()
        }
    }

    /** A folder or a file, or the line for the files that aren't listed. */
    private class Row(
        val name: String,
        val size: Long,
        val detail: String,
        val node: DirNode? = null,
        val entry: FileEntry? = null
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        binding = StorageAnalysisActivityBinding.inflate(layoutInflater)
        setContentView(binding.root)
        BackgroundImageHelper.applyToScreen(binding.root)
        setSupportActionBar(binding.toolbar)
        supportActionBar!!.setDisplayHomeAsUpEnabled(true)
        setTitle(R.string.analysis_title)
        onBackPressedDispatcher.addCallback(this, upCallback)
        binding.recyclerView.layoutManager = LinearLayoutManager(this)
        binding.recyclerView.adapter = adapter
        measure()
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    private fun confirmWipeFreeSpace() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.wipe_title)
            .setMessage(R.string.wipe_message)
            .setPositiveButton(R.string.wipe_start) { _, _ -> wipeFreeSpace() }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun wipeFreeSpace() {
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        var cancelled = false
        val progress = me.zhanghai.android.files.util.EraseProgressDialog(
            this, R.string.wipe_menu
        ) { cancelled = true }
        progress.show()
        lifecycleScope.launch {
            val written = withContext(Dispatchers.IO) {
                me.zhanghai.android.files.util.SecureErase.wipeFreeSpace(
                    root, WIPE_RESERVE_BYTES, { cancelled }
                ) { done, total -> progress.update(done, total) }
            }
            progress.dismiss()
            window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            showToast(
                getString(
                    R.string.wipe_done,
                    Formatter.formatFileSize(this@StorageAnalysisActivity, written)
                )
            )
            measure()
        }
    }

    // Menu.

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        super.onCreateOptionsMenu(menu)

        menuInflater.inflate(R.menu.storage_analysis, menu)
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        menu.findItem(R.id.action_mode).setTitle(
            if (isShowingBiggest) R.string.analysis_show_folders else R.string.analysis_show_biggest
        )
        menu.findItem(R.id.action_mode).isEnabled = scan != null
        menu.findItem(R.id.action_up).isVisible = !isShowingBiggest && current?.parent != null
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean =
        when (item.itemId) {
            R.id.action_mode -> {
                isShowingBiggest = !isShowingBiggest
                show()
                true
            }
            R.id.action_up -> {
                goUp()
                true
            }
            R.id.action_refresh -> {
                measure()
                true
            }
            R.id.action_wipe_free_space -> {
                confirmWipeFreeSpace()
                true
            }
            else -> super.onOptionsItemSelected(item)
        }

    private fun goUp() {
        current?.parent?.let {
            current = it
            show()
        }
    }

    // Measuring.

    private fun measure() {
        scanJob?.cancel()
        scan = null
        current = null
        rows = emptyList()
        adapter.notifyDataSetChanged()
        binding.emptyText.isVisible = false
        if (!root.canRead()) {
            binding.emptyText.setText(R.string.analysis_no_access)
            binding.emptyText.isVisible = true
            return
        }
        binding.progress.isVisible = true
        binding.pathText.text = ""
        binding.infoText.text = getString(R.string.analysis_scanning_format, 0, "0")
        invalidateOptionsMenu()
        scanJob = lifecycleScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    scanStorage(root, { ensureActive() }) { files, size ->
                        runOnUiThread {
                            if (scan == null) {
                                binding.infoText.text = getString(
                                    R.string.analysis_scanning_format, files.toInt(),
                                    Formatter.formatFileSize(this@StorageAnalysisActivity, size)
                                )
                            }
                        }
                    }
                }
                scan = result
                current = result.root
            } catch (e: CancellationException) {
                throw e
            } catch (e: OutOfMemoryError) {
                showToast(R.string.pdf_viewer_out_of_memory)
            } catch (e: Exception) {
                e.printStackTrace()
                showToast(e.toString())
            }
            binding.progress.isVisible = false
            show()
        }
    }

    // Showing.

    private fun sizeText(size: Long): String = Formatter.formatFileSize(this, size)

    private fun relative(file: File): String = file.path.removePrefix(root.path).ifEmpty { "/" }

    private fun show() {
        val scan = scan
        val node = current
        if (scan == null || node == null) {
            return
        }
        upCallback.isEnabled = !isShowingBiggest && node.parent != null
        rows = if (isShowingBiggest) {
            binding.pathText.setText(R.string.analysis_title)
            binding.infoText.text = getString(R.string.analysis_biggest_format, scan.biggest.size)
            scan.biggest.map {
                Row(it.file.name, it.size, relative(it.file.parentFile ?: it.file), entry = it)
            }
        } else {
            binding.pathText.text = relative(node.file)
            binding.infoText.text = if (node.parent == null) {
                storageText(node)
            } else {
                getString(R.string.analysis_folder_format, sizeText(node.size), node.fileCount)
            }
            folderRows(node)
        }
        adapter.notifyDataSetChanged()
        binding.recyclerView.scrollToPosition(0)
        binding.emptyText.setText(R.string.analysis_empty)
        binding.emptyText.isVisible = rows.isEmpty()
        invalidateOptionsMenu()
    }

    private fun storageText(node: DirNode): String =
        try {
            val stat = StatFs(root.path)
            val total = stat.totalBytes
            val free = stat.availableBytes
            getString(
                R.string.analysis_storage_format, sizeText(total - free), sizeText(total),
                sizeText(free)
            ) + "\n" + getString(R.string.analysis_folder_format, sizeText(node.size), node.fileCount)
        } catch (e: IllegalArgumentException) {
            getString(R.string.analysis_folder_format, sizeText(node.size), node.fileCount)
        }

    private fun folderRows(node: DirNode): List<Row> {
        val rows = ArrayList<Row>()
        for (child in node.dirs) {
            val detail = if (child.isUnreadable) {
                getString(R.string.analysis_unreadable)
            } else {
                getString(R.string.analysis_folder_format, "", child.fileCount).removePrefix(" · ")
            }
            rows.add(Row("📁 " + child.file.name, child.size, detail, node = child))
        }
        for (entry in node.files) {
            rows.add(Row(entry.file.name, entry.size, "", entry = entry))
        }
        if (node.restCount > 0) {
            rows.add(
                Row(
                    "…", node.restSize, getString(R.string.analysis_rest_format, node.restCount)
                )
            )
        }
        rows.sortByDescending { it.size }
        return rows
    }

    // Opening.

    private fun showInFolder(file: File) {
        FileListActivity.showFolder(this, Paths.get(file.path))
    }

    private fun onRowClicked(row: Row) {
        val node = row.node
        val entry = row.entry
        when {
            node != null && !isShowingBiggest -> {
                current = node
                show()
            }
            entry != null -> openFile(entry.file) { showInFolder(entry.file.parentFile ?: entry.file) }
        }
    }

    private fun onRowLongClicked(row: Row) {
        val file = row.node?.file ?: row.entry?.file ?: return
        val actions = mutableListOf(R.string.analysis_show_folder to {
            showInFolder(if (row.node != null) file else file.parentFile ?: file)
        })
        if (row.entry != null) {
            actions.add(0, R.string.analysis_open to {
                openFile(file) { showInFolder(file.parentFile ?: file) }
            })
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(file.name)
            .setItems(actions.map { getString(it.first) }.toTypedArray()) { _, index ->
                actions[index].second()
            }
            .show()
    }

    private inner class Adapter : RecyclerView.Adapter<Holder>() {
        override fun getItemCount(): Int = rows.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
            Holder(StorageRowBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val row = rows[position]
            val binding = holder.binding
            val total = if (isShowingBiggest) {
                scan?.biggest?.firstOrNull()?.size ?: 1L
            } else {
                current?.size ?: 1L
            }
            binding.nameText.text = row.name
            binding.sizeText.text = sizeText(row.size)
            binding.bar.progress =
                if (total > 0) (row.size * 1000 / total).toInt().coerceIn(0, 1000) else 0
            binding.detailText.text = row.detail
            binding.detailText.isVisible = row.detail.isNotEmpty()
            binding.root.setOnClickListener { onRowClicked(row) }
            binding.root.setOnLongClickListener {
                onRowLongClicked(row)
                true
            }
        }
    }

    private class Holder(val binding: StorageRowBinding) : RecyclerView.ViewHolder(binding.root)

    companion object {
        /** Free space that the cleaning leaves alone, so that other apps can still save. */
        private const val WIPE_RESERVE_BYTES = 300L * 1024 * 1024
    }
}
