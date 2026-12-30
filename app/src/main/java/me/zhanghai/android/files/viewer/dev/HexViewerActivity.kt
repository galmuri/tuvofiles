package me.zhanghai.android.files.viewer.dev

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Bundle
import android.text.SpannableString
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.util.TypedValue
import android.view.Menu
import android.view.MenuItem
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.view.doOnLayout
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.nio.charset.Charset
import java8.nio.file.Path
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import me.zhanghai.android.files.R
import me.zhanghai.android.files.databinding.DevRowBinding
import me.zhanghai.android.files.util.createIntent
import me.zhanghai.android.files.util.extraPath
import me.zhanghai.android.files.util.layoutInflater
import me.zhanghai.android.files.util.showToast
import me.zhanghai.android.files.viewer.text.TextFormat

class HexViewerActivity : DevActivity() {
    private var source: ByteSource? = null

    private lateinit var bytes: CachedBytes

    private var bytesPerRow = 8

    private var textSizePx = 0f

    /** The bytes marked as found, or -1. */
    private var markStart = -1L
    private var markLength = 0

    private var pattern: List<ByteArray> = emptyList()

    private var query = ""

    private var pendingOffset = 0L

    private val adapter = Adapter()

    private val preferences
        get() = getSharedPreferences("dev_tools", Context.MODE_PRIVATE)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val path = intent.extraPath
        if (path == null) {
            finish()
            return
        }
        title = path.fileName?.toString() ?: path.toString()
        bytesPerRow = preferences.getInt(KEY_BYTES_PER_ROW, 8)
        if (savedInstanceState != null) {
            pendingOffset = savedInstanceState.getLong(STATE_OFFSET)
            markStart = savedInstanceState.getLong(STATE_MARK_START, -1)
            markLength = savedInstanceState.getInt(STATE_MARK_LENGTH)
        } else {
            pendingOffset = intent.getLongExtra(EXTRA_OFFSET, 0)
            val length = intent.getIntExtra(EXTRA_LENGTH, 0)
            if (length > 0) {
                markStart = pendingOffset
                markLength = length
            }
        }
        load(path)
    }

    private fun load(path: Path) {
        setBusy(true)
        lifecycleScope.launch {
            try {
                val source = openByteSource(this@HexViewerActivity, path)
                this@HexViewerActivity.source = source
                bytes = CachedBytes(source)
                binding.recyclerView.doOnLayout {
                    updateTextSize()
                    binding.recyclerView.adapter = adapter
                    scrollToOffset(pendingOffset)
                    updateInfo()
                }
                invalidateOptionsMenu()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e.printStackTrace()
                binding.infoText.text = e.toString()
            } finally {
                setBusy(false)
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()

        source?.close()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)

        outState.putLong(
            STATE_OFFSET,
            if (binding.recyclerView.adapter != null) firstRow.toLong() * bytesPerRow
            else pendingOffset
        )
        outState.putLong(STATE_MARK_START, markStart)
        outState.putInt(STATE_MARK_LENGTH, markLength)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)

        binding.recyclerView.post {
            updateTextSize()
            adapter.notifyDataSetChanged()
        }
    }

    /** Makes a whole row fit across the screen. */
    private fun updateTextSize() {
        val source = source ?: return
        val length = addressDigits(source.size) + 2 + bytesPerRow * 4 + 1
        val paint = Paint().apply {
            typeface = Typeface.MONOSPACE
            textSize = 100f
        }
        val width = binding.recyclerView.width - 2 * ROW_PADDING_DP * resources.displayMetrics.density
        val fitting = width * 100f / paint.measureText("0".repeat(length)) * 0.98f
        val largest = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP, 19f, resources.displayMetrics
        )
        textSizePx = fitting.coerceAtMost(largest)
    }

    private val rowCount: Int
        get() {
            val size = source?.size ?: return 0
            return ((size + bytesPerRow - 1) / bytesPerRow).coerceAtMost(Int.MAX_VALUE.toLong())
                .toInt()
        }

    private fun scrollToOffset(offset: Long) {
        val row = (offset / bytesPerRow).coerceAtMost((rowCount - 1).toLong()).coerceAtLeast(0)
        // Leave a little context above.
        scrollToRow((row.toInt() - 2).coerceAtLeast(0))
    }

    override fun onRowsScrolled() {
        updateInfo()
    }

    private fun updateInfo() {
        val source = source ?: return
        val position = firstRow.toLong() * bytesPerRow
        var info = getString(
            R.string.dev_hex_info_format, source.size, formatAddress(source.size, 1),
            formatAddress(position, 1)
        )
        if (markStart >= 0) {
            info += "\n" + getString(
                R.string.dev_hex_mark_format, formatAddress(markStart, 1), markStart
            )
        }
        if (binding.infoText.text.toString() != info) {
            binding.infoText.text = info
        }
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.dev_hex, menu)
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        val isLoaded = source != null
        for (index in 0..<menu.size()) {
            menu.getItem(index).isEnabled = isLoaded
        }
        menu.findItem(R.id.action_find_next).isVisible = pattern.isNotEmpty()
        menu.findItem(R.id.action_wide).isChecked = bytesPerRow == 16
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.action_go_to_address -> showAddressDialog()
            R.id.action_find -> showFindDialog()
            R.id.action_find_next -> findNext()
            R.id.action_go_to_start -> scrollToRow(0)
            R.id.action_go_to_end -> scrollToRow((rowCount - 1).coerceAtLeast(0))
            R.id.action_wide -> {
                val offset = firstRow.toLong() * bytesPerRow
                bytesPerRow = if (bytesPerRow == 16) 8 else 16
                preferences.edit().putInt(KEY_BYTES_PER_ROW, bytesPerRow).apply()
                updateTextSize()
                adapter.notifyDataSetChanged()
                scrollToRow((offset / bytesPerRow).toInt())
                invalidateOptionsMenu()
            }
            else -> return super.onOptionsItemSelected(item)
        }
        return true
    }

    private fun showAddressDialog() {
        val (edit, view) = createDialogEdit(R.string.dev_hex_address_hint)
        fun go(radix: Int) {
            val size = source?.size ?: return
            val offset = parseOffset(edit.text.toString(), radix)
            if (offset == null || offset >= size) {
                showToast(R.string.dev_hex_bad_address)
                return
            }
            markStart = offset
            markLength = 1
            adapter.notifyDataSetChanged()
            scrollToOffset(offset)
            binding.recyclerView.post { updateInfo() }
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.dev_hex_go_to_address)
            .setView(view)
            .setPositiveButton(R.string.dev_hex_go_hex) { _, _ -> go(16) }
            .setNeutralButton(R.string.dev_hex_go_decimal) { _, _ -> go(10) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        edit.requestFocus()
    }

    private fun showFindDialog() {
        val (edit, view) = createDialogEdit(R.string.dev_hex_find_hint, query)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.dev_find)
            .setView(view)
            .setPositiveButton(R.string.dev_hex_find_hex) { _, _ ->
                val value = parseHexBytes(edit.text.toString())
                if (value == null) {
                    showToast(R.string.dev_hex_bad_pattern)
                } else {
                    startFinding(edit.text.toString(), listOf(value))
                }
            }
            .setNeutralButton(R.string.dev_hex_find_text) { _, _ ->
                val text = edit.text.toString()
                if (text.isNotEmpty()) {
                    // Korean text may be stored either way.
                    val encodings: List<Charset> = listOf(Charsets.UTF_8, TextFormat.koreanCharset)
                    startFinding(
                        text,
                        encodings.map { text.toByteArray(it) }.distinctBy { it.contentToString() }
                    )
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        edit.requestFocus()
    }

    private fun startFinding(text: String, values: List<ByteArray>) {
        query = text
        pattern = values
        invalidateOptionsMenu()
        find(firstRow.toLong() * bytesPerRow)
    }

    private fun findNext() {
        val first = firstRow.toLong() * bytesPerRow
        val last = (layoutManager.findLastVisibleItemPosition() + 1L) * bytesPerRow
        // Continue after the last match, unless the user has since moved elsewhere.
        find(if (markStart in first..<last) markStart + 1 else first)
    }

    private fun find(from: Long) {
        val source = source ?: return
        val values = pattern
        runCancellable(R.string.dev_searching, { checkCancelled ->
            fun search(start: Long): Pair<Long, Int>? =
                values.mapNotNull { value ->
                    findBytes(source, value, start, checkCancelled)
                        .takeIf { it >= 0 }?.let { it to value.size }
                }.minByOrNull { it.first }
            val found = search(from)
            if (found != null) {
                found to false
            } else {
                (if (from > 0) search(0) else null) to true
            }
        }) { (found, isWrapped) ->
            if (found == null) {
                showToast(R.string.notepad_not_found)
                return@runCancellable
            }
            if (isWrapped) {
                showToast(R.string.dev_wrapped)
            }
            markStart = found.first
            markLength = found.second
            adapter.notifyDataSetChanged()
            scrollToOffset(markStart)
            binding.recyclerView.post { updateInfo() }
        }
    }

    private inner class Adapter : RecyclerView.Adapter<Holder>() {
        override fun getItemCount(): Int = rowCount

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
            Holder(DevRowBinding.inflate(parent.context.layoutInflater, parent, false)).also {
                it.binding.text.setHorizontallyScrolling(true)
            }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val offset = position.toLong() * bytesPerRow
            val digits = addressDigits(source!!.size)
            val row = try {
                formatHexRow(offset, bytes.get(offset, bytesPerRow), bytesPerRow, digits)
            } catch (e: Exception) {
                e.printStackTrace()
                HexRow(formatAddress(offset, digits) + "  " + e.message, 0, 0)
            }
            val text = SpannableString(row.text)
            if (markStart >= 0) {
                for (index in 0..<bytesPerRow) {
                    if (offset + index >= markStart && offset + index < markStart + markLength) {
                        for (range in listOf(row.hexRange(index), row.asciiRange(index))) {
                            if (range.last < text.length) {
                                text.setSpan(
                                    BackgroundColorSpan(MARK_COLOR), range.first, range.last + 1,
                                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                                )
                            }
                        }
                    }
                }
            }
            holder.binding.text.setTextSize(TypedValue.COMPLEX_UNIT_PX, textSizePx)
            holder.binding.text.text = text
            holder.binding.text.setOnLongClickListener {
                copyToClipboard(row.text)
                true
            }
        }
    }

    private class Holder(val binding: DevRowBinding) : RecyclerView.ViewHolder(binding.root)

    companion object {
        private const val EXTRA_OFFSET = "offset"
        private const val EXTRA_LENGTH = "length"
        private const val STATE_OFFSET = "offset"
        private const val STATE_MARK_START = "mark_start"
        private const val STATE_MARK_LENGTH = "mark_length"
        private const val KEY_BYTES_PER_ROW = "hex_bytes_per_row"
        private const val ROW_PADDING_DP = 8

        const val MARK_COLOR = 0x99D99A2B.toInt()

        fun createIntent(path: Path, offset: Long = 0, length: Int = 0): Intent =
            HexViewerActivity::class.createIntent()
                .apply { extraPath = path }
                .putExtra(EXTRA_OFFSET, offset)
                .putExtra(EXTRA_LENGTH, length)
    }
}
