package me.zhanghai.android.files.viewer.dev

import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContract
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.net.URI
import java8.nio.file.Path
import java8.nio.file.Paths
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.R
import me.zhanghai.android.files.databinding.DevRowBinding
import me.zhanghai.android.files.file.MimeType
import me.zhanghai.android.files.filelist.FileListActivity
import me.zhanghai.android.files.util.createIntent
import me.zhanghai.android.files.util.extraPath
import me.zhanghai.android.files.util.layoutInflater
import me.zhanghai.android.files.viewer.firmware.AddressDifference
import me.zhanghai.android.files.viewer.firmware.AddressRange
import me.zhanghai.android.files.viewer.firmware.FirmwareException
import me.zhanghai.android.files.viewer.firmware.FirmwareFormat
import me.zhanghai.android.files.viewer.firmware.FirmwareImage
import me.zhanghai.android.files.viewer.firmware.ImageComparison
import me.zhanghai.android.files.viewer.firmware.byteAt
import me.zhanghai.android.files.viewer.firmware.compareImages
import me.zhanghai.android.files.viewer.firmware.detectFormat
import me.zhanghai.android.files.viewer.firmware.parseIntelHex
import me.zhanghai.android.files.viewer.firmware.parseSRecord

/** Tells whether two files are the same, and where they differ. */
class FileCompareActivity : DevActivity() {
    private lateinit var first: Path

    private var second: Path? = null

    private var isPicking = false

    private var compareJob: Job? = null

    /** Whether both files are HEX or S-record files, which can be compared by address. */
    private var isFirmwarePair = false

    /** Compare the bytes of the files even if they can be compared by address. */
    private var isRaw = false

    /** What the two files put into memory, while they are compared by address. */
    private var images: Pair<FirmwareImage, FirmwareImage>? = null

    private var rows: List<Row> = emptyList()

    private val adapter = Adapter()

    private val pickLauncher = registerForActivityResult(PickContract()) { path ->
        isPicking = false
        if (path != null) {
            second = path
            compare()
        } else if (second == null) {
            finish()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val path = intent.extraPath
        if (path == null) {
            finish()
            return
        }
        first = path
        setTitle(R.string.dev_compare)
        binding.slider.visibility = View.GONE
        binding.recyclerView.adapter = adapter
        second = savedInstanceState?.getString(STATE_SECOND)?.let { Paths.get(URI(it)) }
        isPicking = savedInstanceState?.getBoolean(STATE_PICKING) ?: false
        isRaw = savedInstanceState?.getBoolean(STATE_RAW) ?: false
        if (second != null) {
            compare()
        } else if (!isPicking) {
            pickSecond()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)

        outState.putString(STATE_SECOND, second?.toUri()?.toString())
        outState.putBoolean(STATE_PICKING, isPicking)
        outState.putBoolean(STATE_RAW, isRaw)
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.dev_compare, menu)
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        menu.findItem(R.id.action_compare_raw).apply {
            isVisible = isFirmwarePair
            isChecked = isRaw
        }
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.action_pick_other -> pickSecond()
            R.id.action_reload -> compare()
            R.id.action_compare_raw -> {
                isRaw = !isRaw
                compare()
            }
            else -> return super.onOptionsItemSelected(item)
        }
        return true
    }

    private fun pickSecond() {
        isPicking = true
        binding.infoText.setText(R.string.dev_compare_pick)
        pickLauncher.launch(second ?: first)
    }

    private fun compare() {
        val second = second ?: return
        compareJob?.cancel()
        rows = emptyList()
        images = null
        isFirmwarePair = isFirmwareName(first) && isFirmwareName(second)
        invalidateOptionsMenu()
        adapter.notifyDataSetChanged()
        setBusy(true)
        binding.infoText.setText(R.string.dev_compare_comparing)
        compareJob = lifecycleScope.launch {
            try {
                openByteSource(this@FileCompareActivity, first).use { firstSource ->
                    openByteSource(this@FileCompareActivity, second).use { secondSource ->
                        val context: Context = this@FileCompareActivity
                        val isByAddress = isFirmwarePair && !isRaw
                        var parsed: Pair<FirmwareImage, FirmwareImage>? = null
                        var problem: String? = null
                        val result = withContext(Dispatchers.IO) {
                            if (isByAddress) {
                                var name = "A"
                                try {
                                    val a = readImage(firstSource, first)
                                    name = "B"
                                    val b = readImage(secondSource, second)
                                    if (a != null && b != null) {
                                        parsed = a to b
                                        val comparison =
                                            compareImages(a, b, MAX_RANGES, { ensureActive() })
                                        return@withContext buildAddressRows(
                                            context, second, a, b, comparison
                                        )
                                    }
                                    problem = context.getString(R.string.dev_compare_not_firmware)
                                } catch (e: FirmwareException) {
                                    problem = context.getString(
                                        R.string.dev_compare_firmware_error_format, name, e.line,
                                        e.error.name
                                    )
                                }
                            }
                            val comparison = compareSources(
                                firstSource, secondSource, MAX_RANGES, { ensureActive() }
                            )
                            buildRows(context, second, comparison, firstSource, secondSource)
                        }
                        images = parsed
                        rows = result
                        adapter.notifyDataSetChanged()
                        binding.infoText.text = problem ?: getString(
                            if (parsed != null) R.string.dev_compare_address_done
                            else R.string.dev_compare_done
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e.printStackTrace()
                binding.infoText.text = e.toString()
            }
            setBusy(false)
        }
    }

    private fun buildRows(
        context: Context,
        second: Path,
        comparison: Comparison,
        firstSource: ByteSource,
        secondSource: ByteSource
    ): List<Row> {
        val summary = StringBuilder()
        summary.append(
            context.getString(
                if (comparison.isIdentical) R.string.dev_compare_same
                else R.string.dev_compare_different
            )
        )
        summary.append("\n\nA: ").append(first).append('\n')
            .append(context.getString(R.string.dev_compare_size_format, comparison.firstSize))
        summary.append("\n\nB: ").append(second).append('\n')
            .append(context.getString(R.string.dev_compare_size_format, comparison.secondSize))
        if (!comparison.isIdentical) {
            summary.append("\n\n").append(
                context.getString(
                    R.string.dev_compare_count_format, comparison.differentBytes,
                    comparison.rangeCount
                )
            )
            if (comparison.rangeCount > comparison.ranges.size) {
                summary.append('\n').append(
                    context.getString(R.string.dev_compare_limited_format, comparison.ranges.size)
                )
            }
        }
        val rows = mutableListOf(Row(summary.toString(), -1, 0))
        fun preview(source: ByteSource, range: DifferentRange): String {
            val bytes = ByteArray(minOf(range.length, PREVIEW_LENGTH.toLong()).toInt())
            val count = source.read(range.offset, bytes, 0, bytes.size)
            val hex = (0..<count).joinToString(" ") {
                "%02X".format(bytes[it].toInt() and 0xFF)
            }
            return if (range.length > count) "$hex …" else hex
        }
        for (range in comparison.ranges) {
            val text = context.getString(
                R.string.dev_compare_range_format, formatAddress(range.offset, 8), range.length
            ) + "\nA: " + preview(firstSource, range) + "\nB: " + preview(secondSource, range)
            rows += Row(text, range.offset, range.length.coerceAtMost(MAX_MARK).toInt())
        }
        val common = minOf(comparison.firstSize, comparison.secondSize)
        if (comparison.firstSize != comparison.secondSize) {
            val rest = maxOf(comparison.firstSize, comparison.secondSize) - common
            val text = context.getString(
                if (comparison.firstSize > common) R.string.dev_compare_rest_first_format
                else R.string.dev_compare_rest_second_format,
                formatAddress(common, 8), rest
            )
            rows += Row(text, common, 1)
        }
        return rows
    }

    private fun isFirmwareName(path: Path?): Boolean =
        path?.fileName?.toString()?.substringAfterLast('.', "")?.lowercase(Locale.ROOT) in
            FIRMWARE_EXTENSIONS

    /** @return null if the file isn't a HEX or S-record file after all */
    private fun readImage(source: ByteSource, path: Path): FirmwareImage? {
        if (source.size > MAX_FIRMWARE_FILE_SIZE) {
            return null
        }
        val data = ByteArray(source.size.toInt())
        if (source.read(0, data, 0, data.size) != data.size) {
            return null
        }
        return when (detectFormat(data, path.fileName.toString())) {
            FirmwareFormat.INTEL_HEX -> parseIntelHex(data)
            FirmwareFormat.S_RECORD -> parseSRecord(data)
            else -> null
        }
    }

    private fun buildAddressRows(
        context: Context,
        second: Path,
        a: FirmwareImage,
        b: FirmwareImage,
        comparison: ImageComparison
    ): List<Row> {
        val summary = StringBuilder()
        summary.append(
            context.getString(
                if (comparison.isIdentical) R.string.dev_compare_data_same
                else R.string.dev_compare_data_different
            )
        )
        fun describe(label: String, path: Path, image: FirmwareImage) {
            summary.append("\n\n").append(label).append(": ").append(path).append('\n').append(
                context.getString(
                    R.string.dev_compare_image_format, image.dataSize,
                    formatAddress(image.start, 8),
                    formatAddress((image.end - 1).coerceAtLeast(0), 8)
                )
            )
            image.entry?.let {
                summary.append('\n').append(
                    context.getString(R.string.dev_compare_entry_format, formatAddress(it, 8))
                )
            }
            if (image.isEndMissing) {
                summary.append('\n').append(context.getString(R.string.dev_compare_end_missing))
            }
        }
        describe("A", first, a)
        describe("B", second, b)
        if (!comparison.isIdentical) {
            summary.append("\n\n").append(
                context.getString(
                    R.string.dev_compare_address_count_format, comparison.changedBytes,
                    comparison.onlyFirstBytes, comparison.onlySecondBytes, comparison.rangeCount
                )
            )
            if (comparison.rangeCount > comparison.ranges.size) {
                summary.append('\n').append(
                    context.getString(R.string.dev_compare_limited_format, comparison.ranges.size)
                )
            }
        }
        val rows = mutableListOf(Row(summary.toString(), -1, 0))
        fun preview(image: FirmwareImage, range: AddressRange): String {
            val count = minOf(range.length, PREVIEW_LENGTH.toLong()).toInt()
            val hex = (0..<count).joinToString(" ") { hexByte(image.byteAt(range.start + it)) }
            return if (range.length > count) "$hex …" else hex
        }
        for (range in comparison.ranges) {
            val text = StringBuilder()
            text.append(
                context.getString(
                    R.string.dev_compare_address_range_format, formatAddress(range.start, 8),
                    formatAddress(range.end - 1, 8), range.length
                )
            ).append('\n')
            when (range.type) {
                AddressDifference.CHANGED ->
                    text.append(
                        context.getString(R.string.dev_compare_changed_format, range.count)
                    ).append("\nA: ").append(preview(a, range))
                        .append("\nB: ").append(preview(b, range))
                AddressDifference.ONLY_FIRST ->
                    text.append(context.getString(R.string.dev_compare_only_first))
                        .append("\nA: ").append(preview(a, range))
                AddressDifference.ONLY_SECOND ->
                    text.append(context.getString(R.string.dev_compare_only_second))
                        .append("\nB: ").append(preview(b, range))
            }
            rows += Row(text.toString(), -1, 0, range)
        }
        return rows
    }

    private fun hexByte(value: Int): String = if (value < 0) "--" else "%02X".format(value)

    /** Shows the bytes of both files around a range, 8 in a line, with the differences marked. */
    private fun showAddressRange(range: AddressRange) {
        val (a, b) = images ?: return
        val text = SpannableStringBuilder()
        var address = range.start and 7L.inv()
        var lines = 0
        while (address < range.end && lines < MAX_DUMP_LINES) {
            for ((label, image) in listOf("A" to a, "B" to b)) {
                text.append(if (label == "A") formatAddress(address, 8) else "        ")
                text.append(' ').append(label)
                for (offset in 0..<8) {
                    val first = a.byteAt(address + offset)
                    val second = b.byteAt(address + offset)
                    text.append(' ')
                    val start = text.length
                    text.append(hexByte(image.byteAt(address + offset)))
                    if (first != second) {
                        text.setSpan(
                            BackgroundColorSpan(HexViewerActivity.MARK_COLOR), start, text.length,
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                        )
                    }
                }
                text.append('\n')
            }
            address += 8
            ++lines
        }
        if (address < range.end) {
            text.append("…")
        }
        val view = TextView(this).apply {
            typeface = Typeface.MONOSPACE
            textSize = 13f
            this.text = text
            setTextIsSelectable(true)
            val margin = resources.getDimensionPixelSize(R.dimen.screen_edge_margin)
            setPadding(margin, margin / 2, margin, 0)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("0x" + formatAddress(range.start, 8))
            .setView(ScrollView(this).apply { addView(view) })
            .setPositiveButton(android.R.string.ok, null)
            .setNeutralButton(android.R.string.copy) { _, _ -> copyToClipboard(text.toString()) }
            .show()
    }

    private fun showRange(row: Row) {
        val second = second ?: return
        if (row.range != null) {
            showAddressRange(row.range)
            return
        }
        if (row.offset < 0) {
            return
        }
        val names = arrayOf<CharSequence>(
            "A: " + first.fileName, "B: " + second.fileName
        )
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.dev_compare_open_in_hex)
            .setItems(names) { _, which ->
                val path = if (which == 0) first else second
                startActivity(HexViewerActivity.createIntent(path, row.offset, row.length))
            }
            .show()
    }

    private inner class Adapter : RecyclerView.Adapter<Holder>() {
        override fun getItemCount(): Int = rows.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
            Holder(DevRowBinding.inflate(parent.context.layoutInflater, parent, false))

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val row = rows[position]
            val textView: TextView = holder.binding.text
            textView.textSize = 15f
            textView.setPadding(textView.paddingLeft, 12, textView.paddingRight, 12)
            textView.text = row.text
            textView.setOnClickListener { showRange(row) }
        }
    }

    private class Holder(val binding: DevRowBinding) : RecyclerView.ViewHolder(binding.root)

    private class Row(
        val text: String,
        val offset: Long,
        val length: Int,
        val range: AddressRange? = null
    )

    /** Picks a file, starting in the folder of another one. */
    private class PickContract : ActivityResultContract<Path, Path?>() {
        private val contract = FileListActivity.OpenFileContract()

        override fun createIntent(context: Context, input: Path): Intent =
            contract.createIntent(context, listOf(MimeType.ANY)).apply {
                input.parent?.let { extraPath = it }
            }

        override fun parseResult(resultCode: Int, intent: Intent?): Path? =
            contract.parseResult(resultCode, intent)
    }

    companion object {
        private const val STATE_SECOND = "second"
        private const val STATE_PICKING = "picking"
        private const val STATE_RAW = "raw"
        private const val MAX_FIRMWARE_FILE_SIZE = 48L * 1024 * 1024
        private const val MAX_DUMP_LINES = 64
        private val FIRMWARE_EXTENSIONS =
            setOf("hex", "ihex", "ihx", "srec", "s19", "s28", "s37", "mot", "sre")
        private const val MAX_RANGES = 500
        private const val PREVIEW_LENGTH = 8
        private const val MAX_MARK = 4096L

        fun createIntent(path: Path): Intent =
            FileCompareActivity::class.createIntent().apply { extraPath = path }
    }
}
