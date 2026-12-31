package me.zhanghai.android.files.viewer.firmware

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.os.Environment
import android.text.InputType
import android.view.Menu
import android.view.MenuItem
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java8.nio.file.Path
import java8.nio.file.Paths
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.theme.background.BackgroundImageHelper
import me.zhanghai.android.files.theme.background.BackgroundImageScreen
import me.zhanghai.android.files.databinding.FirmwareActivityBinding
import me.zhanghai.android.files.file.asMimeType
import me.zhanghai.android.files.file.fileProviderUri
import me.zhanghai.android.files.filelist.FileListActivity
import me.zhanghai.android.files.provider.common.exists
import me.zhanghai.android.files.provider.common.newInputStream
import me.zhanghai.android.files.provider.linux.isLinuxPath
import me.zhanghai.android.files.remote.RemoteGuard
import me.zhanghai.android.files.remote.RemoteUnlock
import me.zhanghai.android.files.util.createIntent
import me.zhanghai.android.files.util.createSendStreamIntent
import me.zhanghai.android.files.util.extraPath
import me.zhanghai.android.files.util.showToast
import me.zhanghai.android.files.util.startActivitySafe
import me.zhanghai.android.files.util.withChooser
import me.zhanghai.android.files.viewer.dev.HexViewerActivity
import me.zhanghai.android.files.viewer.dev.runCancellable
import me.zhanghai.android.files.viewer.image.edit.writeImageSafely
import me.zhanghai.android.files.viewer.text.TextEditorActivity

/**
 * Tells what is in a firmware file, converts between HEX, S-record and binary, and calculates
 * checksums. The file itself is never changed.
 */
class FirmwareActivity : AppActivity(), BackgroundImageScreen {
    private lateinit var binding: FirmwareActivityBinding

    private lateinit var path: Path

    private var firmware: Firmware? = null

    /** Where a binary goes. */
    private var base = 0L

    private var report = ""

    /** What is written once the place for it has been chosen. */
    private var pendingSave: Save? = null

    private val createFileLauncher =
        registerForActivityResult(FileListActivity.CreateFileContract(), ::onSavePlaceChosen)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val intentPath = intent.extraPath
        if (intentPath == null) {
            finish()
            return
        }
        path = intentPath
        title = path.fileName?.toString() ?: path.toString()
        base = savedInstanceState?.getLong(STATE_BASE) ?: 0
        // The app may have been closed while the place for saving was being chosen.
        pendingSave = savedInstanceState?.getLongArray(STATE_SAVE)?.let {
            Save(FirmwareFormat.entries[it[0].toInt()], it[1], it[2], it[3].toByte())
        }
        binding = FirmwareActivityBinding.inflate(layoutInflater)
        setContentView(binding.root)
        BackgroundImageHelper.applyToScreen(binding.root)
        setSupportActionBar(binding.toolbar)
        // The name of the file is not shown, so that someone nearby does not read it.
        supportActionBar!!.setDisplayShowTitleEnabled(false)
        supportActionBar!!.setDisplayHomeAsUpEnabled(true)
        binding.binButton.setOnClickListener { saveAsBinary() }
        binding.hexButton.setOnClickListener { save(Save(FirmwareFormat.INTEL_HEX)) }
        binding.srecButton.setOnClickListener { save(Save(FirmwareFormat.S_RECORD)) }
        binding.checksumButton.setOnClickListener { chooseChecksumRange() }
        load()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)

        outState.putLong(STATE_BASE, base)
        pendingSave?.let {
            outState.putLongArray(
                STATE_SAVE,
                longArrayOf(it.format.ordinal.toLong(), it.from, it.to, it.fill.toLong())
            )
        }
    }

    override fun onSupportNavigateUp(): Boolean {
        onBackPressedDispatcher.onBackPressed()
        return true
    }

    private fun load() {
        binding.progress.isVisible = true
        binding.buttons.isVisible = false
        binding.reportText.text = getString(R.string.firmware_reading)
        lifecycleScope.launch {
            try {
                val loaded = withContext(Dispatchers.IO) {
                    val data = readFile { ensureActive() }
                    val firmware = parse(data)
                    firmware to firmwareReport(firmware)
                }
                show(loaded.first, loaded.second)
            } catch (e: CancellationException) {
                throw e
            } catch (e: FirmwareException) {
                showError(errorText(e))
            } catch (e: OutOfMemoryError) {
                showError(getString(R.string.firmware_error_too_large))
            } catch (e: Exception) {
                e.printStackTrace()
                showError(e.toString())
            }
        }
    }

    private fun readFile(checkCancelled: () -> Unit): ByteArray =
        path.newInputStream().use { input ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(256 * 1024)
            while (true) {
                checkCancelled()
                val count = input.read(buffer)
                if (count < 0) {
                    break
                }
                if (output.size() + count > MAX_FILE_SIZE) {
                    throw FirmwareException(FirmwareError.TOO_LARGE)
                }
                output.write(buffer, 0, count)
            }
            output.toByteArray()
        }

    private fun parse(data: ByteArray): Firmware {
        if (data.isEmpty()) {
            throw FirmwareException(FirmwareError.NO_DATA)
        }
        return when (val format = detectFormat(data, title.toString())) {
            FirmwareFormat.INTEL_HEX ->
                Firmware(format, data.size, parseIntelHex(data), null, null, null)
            FirmwareFormat.S_RECORD ->
                Firmware(format, data.size, parseSRecord(data), null, null, null)
            FirmwareFormat.GBL -> {
                val gbl = parseGbl(data)
                Firmware(format, data.size, gbl.image, null, gbl, data)
            }
            FirmwareFormat.BINARY -> {
                if (data.size > MAX_DATA_SIZE) {
                    throw FirmwareException(FirmwareError.TOO_LARGE)
                }
                Firmware(format, data.size, binaryImage(data, base), parseEsp(data), null, data)
            }
        }
    }

    private fun show(firmware: Firmware, report: String) {
        this.firmware = firmware
        this.report = report
        binding.progress.isVisible = false
        binding.reportText.text = report
        binding.buttons.isVisible = firmware.image != null
        invalidateOptionsMenu()
    }

    private fun showError(message: String) {
        binding.progress.isVisible = false
        binding.reportText.text = message
        invalidateOptionsMenu()
    }

    private fun errorText(exception: FirmwareException): String {
        val message = getString(
            when (exception.error) {
                FirmwareError.NOT_A_RECORD -> R.string.firmware_error_not_a_record
                FirmwareError.BAD_DIGIT -> R.string.firmware_error_digit
                FirmwareError.BAD_LENGTH -> R.string.firmware_error_length
                FirmwareError.BAD_CHECKSUM -> R.string.firmware_error_checksum
                FirmwareError.BAD_TYPE -> R.string.firmware_error_type
                FirmwareError.NO_DATA -> R.string.firmware_error_no_data
                FirmwareError.TOO_LARGE -> R.string.firmware_error_too_large
            }
        )
        return if (exception.line > 0) {
            getString(R.string.firmware_error_line_format, exception.line, message)
        } else {
            message
        }
    }

    // Menu.

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        super.onCreateOptionsMenu(menu)

        menuInflater.inflate(R.menu.firmware, menu)
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        val format = firmware?.format
        menu.findItem(R.id.action_base).isVisible = format == FirmwareFormat.BINARY
        menu.findItem(R.id.action_copy_report).isVisible = firmware != null
        menu.findItem(R.id.action_open_as_text).isVisible =
            format != FirmwareFormat.BINARY && format != FirmwareFormat.GBL
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean =
        when (item.itemId) {
            R.id.action_base -> {
                chooseBase()
                true
            }
            R.id.action_copy_report -> {
                copy(report)
                true
            }
            R.id.action_open_hex -> {
                startActivitySafe(HexViewerActivity.createIntent(path))
                true
            }
            R.id.action_open_as_text -> {
                startActivitySafe(TextEditorActivity.createOpenIntent(path))
                true
            }
            R.id.action_share -> {
                startActivitySafe(
                    path.fileProviderUri
                        .createSendStreamIntent("application/octet-stream".asMimeType())
                        .withChooser()
                )
                true
            }
            else -> super.onOptionsItemSelected(item)
        }

    private fun copy(text: String) {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText(null, text))
        showToast(R.string.firmware_copied)
    }

    // Dialogs.

    private fun createEdit(parent: LinearLayout, label: Int, text: String): EditText {
        parent.addView(TextView(this).apply {
            setText(label)
            textSize = 16f
        })
        return EditText(this).also {
            it.setText(text)
            it.textSize = 20f
            it.typeface = Typeface.MONOSPACE
            it.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
                InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            parent.addView(it)
        }
    }

    private fun createForm(): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val margin = resources.getDimensionPixelSize(R.dimen.screen_edge_margin)
            setPadding(margin, margin / 2, margin, 0)
        }

    /** @param onOk returns whether what has been typed is fine and the dialog may close */
    private fun showForm(title: Int, form: LinearLayout, onOk: () -> Boolean) {
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setView(ScrollView(this).apply { addView(form) })
            .setPositiveButton(android.R.string.ok, null)
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            if (onOk()) {
                dialog.dismiss()
            }
        }
    }

    /** Reads a hexadecimal number, with or without 0x in front. */
    private fun hexOf(edit: EditText, maximum: Long): Long? {
        val text = edit.text.toString().trim().removePrefix("0x").removePrefix("0X")
            .replace("_", "")
        val value = text.toLongOrNull(16)?.takeIf { it in 0..maximum }
        if (value == null) {
            edit.error = getString(R.string.firmware_bad_number)
        }
        return value
    }

    private fun chooseBase() {
        val data = firmware?.data ?: return
        val form = createForm()
        val edit = createEdit(form, R.string.firmware_base_hint, "%X".format(base))
        showForm(R.string.firmware_base, form) {
            val value = hexOf(edit, 0x1_0000_0000L - data.size)
            if (value != null) {
                base = value
                val binary = Firmware(
                    FirmwareFormat.BINARY, data.size, binaryImage(data, base), firmware?.esp,
                    null, data
                )
                show(binary, firmwareReport(binary))
            }
            value != null
        }
    }

    /** Asks for the part of the image to use, and what stands where it has nothing. */
    private fun chooseRange(title: Int, onChosen: (Long, Long, Byte) -> Unit) {
        val image = firmware?.image ?: return
        val form = createForm()
        val fromEdit = createEdit(form, R.string.firmware_from, "%X".format(image.start))
        val toEdit = createEdit(form, R.string.firmware_to, "%X".format(image.end - 1))
        val fillEdit = createEdit(form, R.string.firmware_fill, "FF")
        showForm(title, form) {
            val from = hexOf(fromEdit, 0xFFFFFFFFL)
            val last = hexOf(toEdit, 0xFFFFFFFFL)
            val fill = hexOf(fillEdit, 0xFF)
            when {
                from == null || last == null || fill == null -> false
                last < from -> {
                    toEdit.error = getString(R.string.firmware_bad_number)
                    false
                }
                last - from >= MAX_RANGE_SIZE -> {
                    toEdit.error = getString(R.string.firmware_range_too_large)
                    false
                }
                else -> {
                    onChosen(from, last + 1, fill.toByte())
                    true
                }
            }
        }
    }

    private fun chooseChecksumRange() {
        chooseRange(R.string.firmware_checksums) { from, to, fill ->
            val image = firmware?.image ?: return@chooseRange
            runCancellable(R.string.firmware_calculating, { checkCancelled ->
                checksumsOf(image, from, to, fill, checkCancelled)
            }) { showChecksums(from, to, fill, it) }
        }
    }

    private fun showChecksums(from: Long, to: Long, fill: Byte, checksums: Checksums) {
        val text = listOf(
            "${addressText(from)} – ${addressText(to - 1)}",
            getString(R.string.firmware_range_summary, "%,d".format(to - from),
                "%02X".format(fill.toInt() and 0xFF)),
            "",
            "CRC32 (zip)",
            "  0x%08X".format(checksums.crc32),
            "CRC16 CCITT-FALSE",
            "  0x%04X".format(checksums.crc16CcittFalse),
            "CRC16 XMODEM",
            "  0x%04X".format(checksums.crc16Xmodem),
            "CRC16 MODBUS",
            "  0x%04X".format(checksums.crc16Modbus),
            "CRC8 (0x07)",
            "  0x%02X".format(checksums.crc8),
            getString(R.string.firmware_sum),
            "  0x%08X (8bit 0x%02X)".format(
                checksums.sum and 0xFFFFFFFFL, checksums.sum and 0xFF
            ),
            "MD5",
            "  ${checksums.md5}",
            "SHA-256",
            "  ${checksums.sha256}"
        ).joinToString("\n")
        val view = TextView(this).apply {
            this.text = text
            textSize = 17f
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
            val margin = resources.getDimensionPixelSize(R.dimen.screen_edge_margin)
            setPadding(margin, margin / 2, margin, 0)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.firmware_checksums)
            .setView(ScrollView(this).apply { addView(view) })
            .setPositiveButton(android.R.string.ok, null)
            .setNeutralButton(android.R.string.copy) { _, _ -> copy(text) }
            .show()
    }

    // Saving.

    /** @param from the part of the image for a binary, unused for the other formats */
    private class Save(
        val format: FirmwareFormat,
        val from: Long = 0,
        val to: Long = 0,
        val fill: Byte = 0
    )

    private fun saveAsBinary() {
        chooseRange(R.string.firmware_save_binary) { from, to, fill ->
            save(Save(FirmwareFormat.BINARY, from, to, fill))
        }
    }

    private fun save(save: Save) {
        pendingSave = save
        val name = path.fileName?.toString() ?: "firmware"
        val stem = name.substringBeforeLast('.').ifEmpty { name }
        val newName = when (save.format) {
            FirmwareFormat.BINARY -> "%s_0x%08X.bin".format(stem, save.from)
            FirmwareFormat.INTEL_HEX -> "$stem.hex"
            else -> "$stem.srec"
        }
        // Next to the original if that is on the phone and can be written to.
        val parent = path.parent
        val directory = if (parent != null && path.isLinuxPath && parent.toFile().canWrite()) {
            parent
        } else {
            Paths.get(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                    .path
            )
        }
        createFileLauncher.launch(
            Triple("application/octet-stream".asMimeType(), newName, directory)
        )
    }

    private fun onSavePlaceChosen(target: Path?) {
        val save = pendingSave ?: return
        if (target == null) {
            pendingSave = null
            return
        }
        // The file may still be read again if the app has been closed in the meantime.
        if (firmware?.image == null) {
            showToast(R.string.firmware_save_again, Toast.LENGTH_LONG)
            return
        }
        write(target, save)
    }

    /** Writes the new file, which takes the place of another one only once it is complete. */
    private fun write(target: Path, save: Save) {
        val image = firmware?.image ?: return
        val lockedKeys = RemoteGuard.getLockedKeys(listOf(target))
        if (lockedKeys.isNotEmpty()) {
            RemoteUnlock.run(this, this, lockedKeys) { write(target, save) }
            return
        }
        // Saving goes on even if the screen goes off now.
        val grant = RemoteGuard.currentGrant()
        val name = path.fileName?.toString() ?: ""
        runCancellable(R.string.pdf_viewer_saving, { checkCancelled ->
            if (target == path) {
                throw IOException(getString(R.string.firmware_not_over_original))
            }
            RemoteGuard.withGrant(grant) {
                writeImageSafely(target, target.exists(), false) { output ->
                    val buffered = output.buffered(256 * 1024)
                    writeAs(image, name, save, buffered, checkCancelled)
                    buffered.flush()
                }
            }
        }) {
            pendingSave = null
            showToast(
                getString(R.string.pdf_viewer_saved_format, target.fileName?.toString()),
                Toast.LENGTH_LONG
            )
        }
    }

    private fun writeAs(
        image: FirmwareImage,
        name: String,
        save: Save,
        output: OutputStream,
        checkCancelled: () -> Unit
    ) {
        when (save.format) {
            FirmwareFormat.INTEL_HEX -> writeIntelHex(image, output, checkCancelled)
            FirmwareFormat.S_RECORD -> writeSRecord(image, name, output, checkCancelled)
            else -> image.forRange(save.from, save.to, save.fill) { data, offset, length ->
                checkCancelled()
                output.write(data, offset, length)
            }
        }
    }

    companion object {
        private const val STATE_BASE = "base"
        private const val STATE_SAVE = "save"
        private const val MAX_FILE_SIZE = 48 * 1024 * 1024

        /** Whether a file of this name is opened here when tapped. */
        fun canShow(name: String): Boolean {
            val extension = name.substringAfterLast('.', "").lowercase()
            return extension in HEX_EXTENSIONS || extension in S_RECORD_EXTENSIONS ||
                extension == "gbl"
        }

        fun createIntent(path: Path): Intent =
            FirmwareActivity::class.createIntent().apply { extraPath = path }
    }
}
