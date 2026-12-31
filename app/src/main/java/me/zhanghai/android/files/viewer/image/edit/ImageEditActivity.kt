package me.zhanghai.android.files.viewer.image.edit

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.Bundle
import android.text.InputType
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.exifinterface.media.ExifInterface
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File
import java8.nio.file.Path
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.databinding.ImageEditActivityBinding
import me.zhanghai.android.files.provider.common.exists
import me.zhanghai.android.files.provider.common.newInputStream
import me.zhanghai.android.files.remote.RemoteGuard
import me.zhanghai.android.files.remote.RemoteUnlock
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.trash.Trash
import me.zhanghai.android.files.util.createIntent
import me.zhanghai.android.files.util.extraPath
import me.zhanghai.android.files.util.showToast
import me.zhanghai.android.files.util.valueCompat

/** Turns, crops and shrinks a picture, and saves the result. */
class ImageEditActivity : AppActivity() {
    private lateinit var binding: ImageEditActivityBinding

    private lateinit var path: Path

    private var source: SourceImage? = null

    private var userDegrees = 0

    /** The largest width or height of the result, or 0 to keep the size. */
    private var longEdge = 0

    private var isSaving = false

    private val preferences
        get() = getSharedPreferences("image_edit", Context.MODE_PRIVATE)

    private val discardCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            MaterialAlertDialogBuilder(this@ImageEditActivity)
                .setMessage(R.string.image_edit_discard)
                .setPositiveButton(R.string.image_edit_discard_yes) { _, _ -> finish() }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        binding = ImageEditActivityBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setSupportActionBar(binding.toolbar)
        // The name of the file is not shown, so that someone nearby does not read it.
        supportActionBar!!.setDisplayShowTitleEnabled(false)
        supportActionBar!!.setDisplayHomeAsUpEnabled(true)
        val path = intent.extraPath
        if (path == null) {
            finish()
            return
        }
        this.path = path
        title = getString(R.string.image_edit_title)
        onBackPressedDispatcher.addCallback(this, discardCallback)
        userDegrees = savedInstanceState?.getInt(STATE_DEGREES)
            ?: intent.getIntExtra(EXTRA_DEGREES, 0)
        longEdge = savedInstanceState?.getInt(STATE_LONG_EDGE) ?: 0
        savedInstanceState?.getFloatArray(STATE_CROP)?.let {
            binding.cropView.crop = CropArea(it[0], it[1], it[2], it[3])
        }
        binding.cropView.onCropChanged = { onEdited() }
        binding.rotateLeftButton.setOnClickListener { rotate(-90) }
        binding.rotateRightButton.setOnClickListener { rotate(90) }
        binding.resizeButton.setOnClickListener { showResizeDialog() }
        binding.resetButton.setOnClickListener {
            binding.cropView.crop = CropArea.FULL
            onEdited()
        }
        setControlsEnabled(false)
        load()
    }

    private fun load() {
        binding.progress.visibility = View.VISIBLE
        lifecycleScope.launch {
            try {
                val source = withContext(Dispatchers.IO) { path.loadSourceImage() }
                if (source == null) {
                    showToast(R.string.image_edit_unsupported)
                    finish()
                    return@launch
                }
                this@ImageEditActivity.source = source
                binding.cropView.bitmap = source.preview.turned(userDegrees)
                setControlsEnabled(true)
                onEdited()
                if (source.mimeType == "image/gif") {
                    showToast(R.string.image_edit_gif)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e.printStackTrace()
                showToast(e.toString())
                finish()
            } catch (e: OutOfMemoryError) {
                showToast(R.string.image_edit_out_of_memory)
                finish()
            }
            binding.progress.visibility = View.GONE
        }
    }

    private fun setControlsEnabled(isEnabled: Boolean) {
        binding.rotateLeftButton.isEnabled = isEnabled
        binding.rotateRightButton.isEnabled = isEnabled
        binding.resizeButton.isEnabled = isEnabled
        binding.resetButton.isEnabled = isEnabled
        invalidateOptionsMenu()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)

        outState.putInt(STATE_DEGREES, userDegrees)
        outState.putInt(STATE_LONG_EDGE, longEdge)
        val crop = binding.cropView.crop
        outState.putFloatArray(
            STATE_CROP, floatArrayOf(crop.left, crop.top, crop.right, crop.bottom)
        )
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)

        binding.cropView.invalidate()
    }

    override fun onSupportNavigateUp(): Boolean {
        onBackPressedDispatcher.onBackPressed()
        return true
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.image_edit, menu)
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        menu.findItem(R.id.action_save).isEnabled = source != null && !isSaving
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == R.id.action_save) {
            prepareSaving()
            return true
        }
        return super.onOptionsItemSelected(item)
    }

    private fun rotate(delta: Int) {
        val source = source ?: return
        userDegrees = (userDegrees + delta + 360) % 360
        val crop = binding.cropView.crop.rotate(delta)
        binding.cropView.bitmap = source.preview.turned(userDegrees)
        binding.cropView.crop = crop
        onEdited()
    }

    private val shownSize: Pair<Int, Int>
        get() {
            val source = source!!
            return if ((source.degrees + userDegrees) % 180 != 0) {
                source.height to source.width
            } else {
                source.width to source.height
            }
        }

    private fun onEdited() {
        if (source == null) {
            return
        }
        val (width, height) = shownSize
        val (outputWidth, outputHeight) =
            outputSize(width, height, binding.cropView.crop, longEdge)
        binding.infoText.text = getString(
            R.string.image_edit_info_format, width, height, outputWidth, outputHeight
        )
        discardCallback.isEnabled =
            userDegrees != 0 || longEdge != 0 || !binding.cropView.crop.isFull
    }

    private fun showResizeDialog() {
        val edges = intArrayOf(0, 2560, 1920, 1280, 800, 640)
        val names = edges.map {
            if (it == 0) {
                getString(R.string.image_edit_size_original)
            } else {
                getString(R.string.image_edit_size_format, it)
            }
        } + getString(R.string.image_edit_size_custom)
        val checked = edges.indexOf(longEdge).let { if (it < 0) edges.size else it }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.image_edit_resize)
            .setSingleChoiceItems(names.toTypedArray(), checked) { dialog, which ->
                dialog.dismiss()
                if (which < edges.size) {
                    longEdge = edges[which]
                    onEdited()
                } else {
                    showCustomSizeDialog()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showCustomSizeDialog() {
        val edit = EditText(this).apply {
            setHint(R.string.image_edit_size_custom_hint)
            inputType = InputType.TYPE_CLASS_NUMBER
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.image_edit_size_custom)
            .setView(wrap(edit))
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val value = edit.text.toString().toIntOrNull()
                if (value != null && value >= 16) {
                    longEdge = value
                    onEdited()
                } else {
                    showToast(R.string.image_edit_size_too_small)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        edit.requestFocus()
    }

    private fun wrap(view: View): View {
        val margin = resources.getDimensionPixelSize(R.dimen.screen_edge_margin)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(margin, 0, margin, 0)
            addView(view)
        }
        return ScrollView(this).apply { addView(layout) }
    }

    private val outputFormat: Bitmap.CompressFormat
        get() =
            when (source!!.mimeType) {
                // Keeps transparent parts.
                "image/png", "image/gif" -> Bitmap.CompressFormat.PNG
                "image/webp" -> @Suppress("DEPRECATION") Bitmap.CompressFormat.WEBP
                else -> Bitmap.CompressFormat.JPEG
            }

    private val Bitmap.CompressFormat.extension: String
        get() =
            when (this) {
                Bitmap.CompressFormat.PNG -> "png"
                Bitmap.CompressFormat.JPEG -> "jpg"
                else -> "webp"
            }

    private fun prepareSaving() {
        if (source == null || isSaving) {
            return
        }
        val extension = outputFormat.extension
        lifecycleScope.launch {
            val name = try {
                withContext(Dispatchers.IO) { path.unusedSiblingName("_edit", extension) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e.printStackTrace()
                showToast(e.toString())
                return@launch
            }
            showSaveDialog(name)
        }
    }

    private fun showSaveDialog(suggestedName: String) {
        val format = outputFormat
        val nameEdit = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setText(suggestedName)
        }
        val qualities = listOf(
            95 to R.string.image_edit_quality_high,
            85 to R.string.image_edit_quality_medium,
            70 to R.string.image_edit_quality_low
        )
        val savedQuality = preferences.getInt(KEY_QUALITY, 95)
        val qualityGroup = RadioGroup(this)
        val qualityIds = mutableMapOf<Int, Int>()
        for ((quality, textRes) in qualities) {
            val button = RadioButton(this)
            button.id = View.generateViewId()
            button.setText(textRes)
            qualityIds[button.id] = quality
            qualityGroup.addView(button)
            if (quality == savedQuality) {
                qualityGroup.check(button.id)
            }
        }
        val removeCheck = CheckBox(this).apply {
            setText(R.string.image_edit_remove_metadata)
            isChecked = preferences.getBoolean(KEY_REMOVE_METADATA, false)
        }
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(nameEdit)
            if (format != Bitmap.CompressFormat.PNG) {
                addView(TextView(context).apply { setText(R.string.image_edit_quality) })
                addView(qualityGroup)
            }
            addView(removeCheck)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.image_edit_save)
            .setView(wrap(layout))
            .setPositiveButton(R.string.save) { _, _ ->
                var name = nameEdit.text.toString().trim()
                if (name.isEmpty() || '/' in name) {
                    showToast(R.string.image_edit_bad_name)
                    return@setPositiveButton
                }
                val extension = format.extension
                val given = name.substringAfterLast('.', "").lowercase()
                if (given != extension && !(extension == "jpg" && given == "jpeg")) {
                    name = "$name.$extension"
                }
                val quality = qualityIds[qualityGroup.checkedRadioButtonId] ?: 95
                val isRemoving = removeCheck.isChecked
                preferences.edit()
                    .putInt(KEY_QUALITY, quality)
                    .putBoolean(KEY_REMOVE_METADATA, isRemoving)
                    .apply()
                confirmAndSave(name, quality, isRemoving)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun confirmAndSave(name: String, quality: Int, isRemoving: Boolean) {
        lifecycleScope.launch {
            val target: Path
            val isExisting: Boolean
            try {
                target = path.resolveSibling(name)
                isExisting = withContext(Dispatchers.IO) { target.exists() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e.printStackTrace()
                showToast(e.toString())
                return@launch
            }
            if (!isExisting) {
                save(target, false, false, quality, isRemoving)
                return@launch
            }
            val useTrash = Settings.TRASH_ENABLED.valueCompat && Trash.canMove(target)
            MaterialAlertDialogBuilder(this@ImageEditActivity)
                .setMessage(
                    getString(
                        if (useTrash) R.string.image_edit_replace_trash_format
                        else R.string.image_edit_replace_format, name
                    )
                )
                .setPositiveButton(R.string.image_edit_replace) { _, _ ->
                    save(target, true, useTrash, quality, isRemoving)
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }

    private fun save(
        target: Path,
        replace: Boolean,
        useTrash: Boolean,
        quality: Int,
        isRemoving: Boolean
    ) {
        val source = source ?: return
        if (isSaving) {
            return
        }
        val lockedKeys = RemoteGuard.getLockedKeys(listOf(target))
        if (lockedKeys.isNotEmpty()) {
            RemoteUnlock.run(this, this, lockedKeys) {
                save(target, replace, useTrash, quality, isRemoving)
            }
            return
        }
        // Saving goes on even if the screen goes off now.
        val grant = RemoteGuard.currentGrant()
        isSaving = true
        val format = outputFormat
        val degrees = userDegrees
        val crop = binding.cropView.crop
        val edge = longEdge
        val temporaryFile = File(cacheDir, "image_edit.tmp")
        val dialog = MaterialAlertDialogBuilder(this)
            .setMessage(R.string.image_edit_saving)
            .setCancelable(false)
            .show()
        lifecycleScope.launch {
            try {
                var isInformationLost = false
                // Not to be interrupted halfway.
                val size = withContext(Dispatchers.IO + NonCancellable) {
                    val information: Map<String, String> = if (isRemoving) {
                        emptyMap()
                    } else {
                        try {
                            path.newInputStream().buffered().use { readKeptExif(ExifInterface(it)) }
                        } catch (e: Exception) {
                            e.printStackTrace()
                            isInformationLost = true
                            emptyMap()
                        }
                    }
                    try {
                        val size = path.renderImage(
                            source, degrees, crop, edge, format, quality, temporaryFile
                        )
                        if (information.isNotEmpty()) {
                            try {
                                writeKeptExif(ExifInterface(temporaryFile), information)
                            } catch (e: Exception) {
                                e.printStackTrace()
                                isInformationLost = true
                            }
                        }
                        RemoteGuard.withGrant(grant) {
                            writeImageSafely(target, replace, useTrash) { output ->
                                temporaryFile.inputStream().use { it.copyTo(output) }
                            }
                        }
                        size
                    } finally {
                        temporaryFile.delete()
                    }
                }
                showToast(
                    getString(
                        if (isInformationLost) R.string.image_edit_saved_without_info_format
                        else R.string.image_edit_saved_format,
                        target.fileName.toString(), size.first, size.second
                    )
                )
                setResult(RESULT_OK, Intent().apply { extraPath = target })
                finish()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e.printStackTrace()
                showToast(e.toString())
            } catch (e: OutOfMemoryError) {
                showToast(R.string.image_edit_out_of_memory)
            } finally {
                isSaving = false
                dialog.dismiss()
            }
        }
    }

    companion object {
        private const val EXTRA_DEGREES = "degrees"
        private const val STATE_DEGREES = "degrees"
        private const val STATE_LONG_EDGE = "long_edge"
        private const val STATE_CROP = "crop"
        private const val KEY_QUALITY = "quality"
        private const val KEY_REMOVE_METADATA = "remove_metadata"

        fun createIntent(path: Path, degrees: Int): Intent =
            ImageEditActivity::class.createIntent()
                .apply { extraPath = path }
                .putExtra(EXTRA_DEGREES, degrees)
    }
}
