package me.zhanghai.android.files.brokenimages

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.text.format.DateUtils
import android.text.format.Formatter
import android.util.TypedValue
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
import me.zhanghai.android.files.ui.CheckableItemBackground
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.theme.background.BackgroundImageHelper
import me.zhanghai.android.files.theme.background.BackgroundImageScreen
import me.zhanghai.android.files.databinding.BrokenImagesActivityBinding
import me.zhanghai.android.files.databinding.RecentFileRowBinding
import me.zhanghai.android.files.filelist.FileListActivity
import me.zhanghai.android.files.provider.linux.isLinuxPath
import me.zhanghai.android.files.provider.linux.media.MediaScanner
import me.zhanghai.android.files.trash.Trash
import me.zhanghai.android.files.util.showToast

/** Finds the pictures that can't be opened, such as ones cut off while being copied. */
class BrokenImagesActivity : AppActivity(), BackgroundImageScreen {
    private lateinit var binding: BrokenImagesActivityBinding

    private var folder: File = Environment.getExternalStorageDirectory()

    private var scanJob: Job? = null

    private var broken = emptyList<BrokenImage>()

    private var checkedCount = 0

    private var hasScanned = false

    private val selected = linkedSetOf<String>()

    private val adapter = Adapter()

    private val chooseFolder = registerForActivityResult(FileListActivity.OpenDirectoryContract()) {
        if (it != null) {
            if (it.isLinuxPath) {
                folder = it.toFile()
                search()
            } else {
                showToast(R.string.broken_only_phone)
            }
        }
    }

    private val selectionBackCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            selected.clear()
            onSelectionChanged()
        }
    }

    private val preferences
        get() = getSharedPreferences("broken_images", MODE_PRIVATE)

    private var isDeep: Boolean
        get() = preferences.getBoolean(KEY_DEEP, true)
        set(value) {
            preferences.edit().putBoolean(KEY_DEEP, value).apply()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        binding = BrokenImagesActivityBinding.inflate(layoutInflater)
        setContentView(binding.root)
        BackgroundImageHelper.applyToScreen(binding.root)
        setSupportActionBar(binding.toolbar)
        supportActionBar!!.setDisplayHomeAsUpEnabled(true)
        setTitle(R.string.broken_title)
        onBackPressedDispatcher.addCallback(this, selectionBackCallback)
        binding.recyclerView.layoutManager = LinearLayoutManager(this)
        binding.recyclerView.adapter = adapter
        search()
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    // Menu.

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        super.onCreateOptionsMenu(menu)

        menuInflater.inflate(R.menu.broken_images, menu)
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        menu.findItem(R.id.action_delete).isVisible = selected.isNotEmpty()
        menu.findItem(R.id.action_select_all).isVisible = broken.isNotEmpty()
        menu.findItem(R.id.action_deep).isChecked = isDeep
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean =
        when (item.itemId) {
            R.id.action_delete -> {
                confirmDelete()
                true
            }
            R.id.action_select_all -> {
                selected.addAll(broken.map { it.file.path })
                onSelectionChanged()
                true
            }
            R.id.action_folder -> {
                chooseFolder.launch(null)
                true
            }
            R.id.action_deep -> {
                isDeep = !isDeep
                invalidateOptionsMenu()
                search()
                true
            }
            R.id.action_rescan -> {
                search()
                true
            }
            else -> super.onOptionsItemSelected(item)
        }

    // Searching.

    private fun search() {
        scanJob?.cancel()
        selected.clear()
        broken = emptyList()
        hasScanned = false
        onSelectionChanged()
        binding.emptyText.isVisible = false
        if (!folder.canRead()) {
            binding.emptyText.setText(R.string.broken_no_access)
            binding.emptyText.isVisible = true
            return
        }
        val deep = isDeep
        val start = folder
        binding.progress.isVisible = true
        binding.infoText.text = getString(R.string.broken_listing_format, 0)
        scanJob = lifecycleScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    val images = findImages(start, { ensureActive() }) { count ->
                        runOnUiThread {
                            binding.infoText.text = getString(R.string.broken_listing_format, count)
                        }
                    }
                    val found = ArrayList<BrokenImage>()
                    for ((index, image) in images.withIndex()) {
                        ensureActive()
                        val reason = checkImage(image, deep, ::canDecode)
                        if (reason != null) {
                            found.add(BrokenImage(image, reason, image.length(), image.lastModified()))
                        }
                        if (index % 25 == 0) {
                            val count = found.size
                            runOnUiThread {
                                binding.infoText.text = getString(
                                    R.string.broken_checking_format, index + 1, images.size, count
                                )
                            }
                        }
                    }
                    checkedCount = images.size
                    found
                }
                broken = result.sortedBy { it.file.path }
                hasScanned = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e.printStackTrace()
                showToast(e.toString())
            }
            binding.progress.isVisible = false
            showResult()
        }
    }

    private fun showResult() {
        selected.retainAll(broken.map { it.file.path }.toSet())
        adapter.notifyDataSetChanged()
        binding.infoText.text = getString(
            R.string.broken_result_format,
            folder.path.removePrefix(Environment.getExternalStorageDirectory().path).ifEmpty { "/" },
            checkedCount, broken.size
        )
        binding.emptyText.setText(R.string.broken_none)
        binding.emptyText.isVisible = hasScanned && broken.isEmpty()
        onSelectionChanged()
    }

    /** Whether the phone can decode the whole picture, in a small size to be quick. */
    private fun canDecode(file: File): Boolean =
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
                    // A picture that is cut off is an error and not a half picture.
                    decoder.setOnPartialImageListener { false }
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    decoder.setTargetSampleSize(
                        maxOf(1, maxOf(info.size.width, info.size.height) / 256)
                    )
                }
                bitmap.recycle()
                true
            } else {
                val options = BitmapFactory.Options().apply { inSampleSize = 8 }
                val bitmap: Bitmap? = BitmapFactory.decodeFile(file.path, options)
                if (bitmap == null) {
                    false
                } else {
                    bitmap.recycle()
                    val isJpeg = file.name.endsWith(".jpg", true) || file.name.endsWith(".jpeg", true)
                    !isJpeg || jpegEndsProperly(file)
                }
            }
        } catch (e: OutOfMemoryError) {
            // The picture is large, not broken.
            true
        } catch (e: Exception) {
            false
        }

    // Deleting.

    private fun onSelectionChanged() {
        selectionBackCallback.isEnabled = selected.isNotEmpty()
        title = if (selected.isEmpty()) {
            getString(R.string.broken_title)
        } else {
            getString(R.string.broken_selected_format, selected.size)
        }
        invalidateOptionsMenu()
        adapter.notifyDataSetChanged()
    }

    private fun toggle(item: BrokenImage) {
        if (!selected.remove(item.file.path)) {
            selected.add(item.file.path)
        }
        onSelectionChanged()
    }

    private fun confirmDelete(
        files: List<File> = broken.filter { it.file.path in selected }.map { it.file }
    ) {
        if (files.isEmpty()) {
            return
        }
        val message = if (files.size == 1) {
            getString(R.string.broken_delete_one_format, files[0].name)
        } else {
            getString(R.string.broken_delete_many_format, files.size)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.broken_delete)
            .setMessage(message)
            .setPositiveButton(R.string.broken_to_trash) { _, _ -> delete(files) }
            .setNeutralButton(R.string.broken_delete_forever) { _, _ -> confirmDeleteForever(files) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun confirmDeleteForever(files: List<File>) {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.broken_delete_forever)
            .setMessage(getString(R.string.broken_forever_message_format, files.size))
            .setPositiveButton(R.string.broken_delete_forever) { _, _ -> delete(files, false) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun delete(files: List<File>, toTrash: Boolean = true) {
        lifecycleScope.launch {
            val moved = withContext(Dispatchers.IO) {
                files.filter {
                    if (toTrash) {
                        Trash.move(it)
                    } else {
                        val isDeleted = it.delete()
                        if (isDeleted) {
                            MediaScanner.scan(it, true)
                        }
                        isDeleted
                    }
                }.map { it.path }.toSet()
            }
            broken = broken.filter { it.file.path !in moved }
            selected.clear()
            showResult()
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

    private fun showInFolder(item: BrokenImage) {
        val parent = item.file.parentFile ?: return
        FileListActivity.showFolder(this, Paths.get(parent.path))
    }

    private fun showActions(item: BrokenImage) {
        val actions = listOf(
            R.string.broken_show_folder to { showInFolder(item) },
            R.string.broken_delete to { confirmDelete(listOf(item.file)) }
        )
        MaterialAlertDialogBuilder(this)
            .setTitle(item.file.name)
            .setItems(actions.map { getString(it.first) }.toTypedArray()) { _, index ->
                actions[index].second()
            }
            .show()
    }

    // The list.

    private inner class Adapter : RecyclerView.Adapter<Holder>() {
        override fun getItemCount(): Int = broken.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
            Holder(RecentFileRowBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val item = broken[position]
            val binding = holder.binding
            binding.nameText.text = item.file.name
            val reason = getString(
                when (item.reason) {
                    BrokenReason.EMPTY -> R.string.broken_reason_empty
                    BrokenReason.NOT_IMAGE -> R.string.broken_reason_not_image
                    BrokenReason.INCOMPLETE -> R.string.broken_reason_incomplete
                    BrokenReason.UNREADABLE -> R.string.broken_reason_unreadable
                }
            )
            binding.detailText.text = "$reason  ·  ${Formatter.formatFileSize(
                this@BrokenImagesActivity, item.size
            )}  ·  ${DateUtils.formatDateTime(
                this@BrokenImagesActivity, item.modified,
                DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH or
                    DateUtils.FORMAT_SHOW_YEAR
            )}"
            binding.folderText.text = item.file.parent
                ?.removePrefix(Environment.getExternalStorageDirectory().path)?.ifEmpty { "/" } ?: ""
            val isPicked = item.file.path in selected
            binding.checkBox.isVisible = true
            binding.checkBox.isChecked = isPicked
            if (isPicked) {
                binding.root.setBackgroundColor(CheckableItemBackground.checkedColor(binding.root.context))
            } else {
                val value = TypedValue()
                theme.resolveAttribute(android.R.attr.selectableItemBackground, value, true)
                binding.root.setBackgroundResource(value.resourceId)
            }
            binding.root.setOnClickListener { toggle(item) }
            binding.root.setOnLongClickListener {
                showActions(item)
                true
            }
        }
    }

    private class Holder(val binding: RecentFileRowBinding) : RecyclerView.ViewHolder(binding.root)

    private companion object {
        const val KEY_DEEP = "deep"
    }
}
