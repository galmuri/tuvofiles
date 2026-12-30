package me.zhanghai.android.files.viewer.image.edit

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import androidx.activity.OnBackPressedCallback
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java8.nio.file.Path
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.theme.background.BackgroundImageHelper
import me.zhanghai.android.files.theme.background.BackgroundImageScreen
import me.zhanghai.android.files.databinding.BatchRemoveActivityBinding
import me.zhanghai.android.files.provider.common.getLastModifiedTime
import me.zhanghai.android.files.provider.common.setLastModifiedTime
import me.zhanghai.android.files.remote.RemoteGuard
import me.zhanghai.android.files.remote.RemoteUnlock
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.trash.Trash
import me.zhanghai.android.files.util.createIntent
import me.zhanghai.android.files.util.extraPathList
import me.zhanghai.android.files.util.valueCompat

private enum class Outcome { REMOVED, NOTHING, UNSUPPORTED }

/** Removes the place, or all information, from many pictures one after another. */
class BatchRemoveActivity : AppActivity(), BackgroundImageScreen {
    private lateinit var binding: BatchRemoveActivityBinding

    private lateinit var paths: List<Path>

    private var job: Job? = null

    private val stopCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            confirmStopping()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        binding = BatchRemoveActivityBinding.inflate(layoutInflater)
        setContentView(binding.root)
        BackgroundImageHelper.applyToScreen(binding.root)
        setSupportActionBar(binding.toolbar)
        supportActionBar!!.setDisplayHomeAsUpEnabled(true)
        setTitle(R.string.image_metadata_title)
        paths = intent.extraPathList
        if (paths.isEmpty()) {
            finish()
            return
        }
        onBackPressedDispatcher.addCallback(this, stopCallback)
        binding.countText.text = getString(R.string.batch_remove_count_format, paths.size)
        binding.startButton.setOnClickListener {
            if (job?.isActive == true) {
                confirmStopping()
            } else if (binding.originalRadio.isChecked) {
                confirmChangingOriginals()
            } else {
                start()
            }
        }
    }

    override fun onSupportNavigateUp(): Boolean {
        onBackPressedDispatcher.onBackPressed()
        return true
    }

    private fun confirmStopping() {
        MaterialAlertDialogBuilder(this)
            .setMessage(R.string.batch_remove_stop_question)
            .setPositiveButton(R.string.batch_remove_stop) { _, _ -> job?.cancel() }
            .setNegativeButton(R.string.batch_remove_continue, null)
            .show()
    }

    private val isUsingTrash: Boolean
        get() = Settings.TRASH_ENABLED.valueCompat

    private fun confirmChangingOriginals() {
        val useTrash = isUsingTrash && paths.all { Trash.canMove(it) }
        MaterialAlertDialogBuilder(this)
            .setMessage(
                getString(
                    if (useTrash) R.string.batch_remove_replace_trash_format
                    else R.string.batch_remove_replace_format, paths.size
                )
            )
            .setPositiveButton(R.string.image_metadata_in_original) { _, _ -> start() }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun setChoicesEnabled(isEnabled: Boolean) {
        for (view in listOf(
            binding.locationRadio, binding.allRadio, binding.copyRadio, binding.originalRadio
        )) {
            view.isEnabled = isEnabled
        }
    }

    private fun start() {
        if (job?.isActive == true) {
            return
        }
        val lockedKeys = RemoteGuard.getLockedKeys(paths)
        if (lockedKeys.isNotEmpty()) {
            RemoteUnlock.run(this, this, lockedKeys) { start() }
            return
        }
        // The pictures left are still done if the screen goes off now.
        val grant = RemoteGuard.currentGrant()
        val isLocationOnly = binding.locationRadio.isChecked
        val isReplacing = binding.originalRadio.isChecked
        val isTrashEnabled = isUsingTrash
        setChoicesEnabled(false)
        binding.startButton.setText(R.string.batch_remove_stop)
        binding.progress.max = paths.size
        binding.progress.progress = 0
        binding.progress.visibility = View.VISIBLE
        stopCallback.isEnabled = true
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val counts = IntArray(Outcome.values().size)
        val failures = mutableListOf<String>()
        var done = 0
        job = lifecycleScope.launch {
            var isStopped = false
            try {
                for (path in paths) {
                    ensureActive()
                    binding.resultText.text = getString(
                        R.string.batch_remove_progress_format, done + 1, paths.size,
                        path.fileName.toString()
                    )
                    // A file is never left half done.
                    withContext(Dispatchers.IO + NonCancellable) {
                        try {
                            val outcome = RemoteGuard.withGrant(grant) {
                                remove(path, isLocationOnly, isReplacing, isTrashEnabled)
                            }
                            ++counts[outcome.ordinal]
                        } catch (e: Exception) {
                            e.printStackTrace()
                            failures += "${path.fileName}: ${e.message ?: e.toString()}"
                        } catch (e: OutOfMemoryError) {
                            failures += "${path.fileName}: " +
                                getString(R.string.image_edit_out_of_memory)
                        }
                    }
                    ++done
                    binding.progress.progress = done
                }
            } catch (e: CancellationException) {
                isStopped = true
                throw e
            } finally {
                showResult(isStopped, done, counts, failures)
            }
        }
    }

    private fun remove(
        path: Path,
        isLocationOnly: Boolean,
        isReplacing: Boolean,
        isTrashEnabled: Boolean
    ): Outcome {
        val data = path.readImageBytes()
        val bytes: ByteArray
        if (isLocationOnly) {
            val result = removeLocation(data) ?: return Outcome.UNSUPPORTED
            if (!result.hadLocation) {
                return Outcome.NOTHING
            }
            bytes = result.bytes
        } else {
            val result = stripMetadata(data) ?: return Outcome.UNSUPPORTED
            if (!result.isChanged) {
                return Outcome.NOTHING
            }
            bytes = result.bytes
        }
        val target = if (isReplacing) {
            path
        } else {
            val extension = path.fileName.toString().substringAfterLast('.', "jpg")
            path.resolveSibling(path.unusedSiblingName("_clean", extension))
        }
        // Keeps the picture at its place in lists sorted by time.
        val time = path.getLastModifiedTime()
        writeImageSafely(target, isReplacing, isReplacing && isTrashEnabled && Trash.canMove(path)) {
            it.write(bytes)
        }
        try {
            target.setLastModifiedTime(time)
        } catch (e: Exception) {
            e.printStackTrace()
        }
        return Outcome.REMOVED
    }

    private fun showResult(isStopped: Boolean, done: Int, counts: IntArray, failures: List<String>) {
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        stopCallback.isEnabled = false
        binding.startButton.visibility = View.GONE
        val text = StringBuilder()
        text.append(
            getString(
                if (isStopped) R.string.batch_remove_stopped_format
                else R.string.batch_remove_finished_format, done, paths.size
            )
        )
        text.append("\n\n").append(
            getString(R.string.batch_remove_removed_format, counts[Outcome.REMOVED.ordinal])
        )
        text.append('\n').append(
            getString(R.string.batch_remove_nothing_format, counts[Outcome.NOTHING.ordinal])
        )
        if (counts[Outcome.UNSUPPORTED.ordinal] > 0) {
            text.append('\n').append(
                getString(
                    R.string.batch_remove_unsupported_format, counts[Outcome.UNSUPPORTED.ordinal]
                )
            )
        }
        if (failures.isNotEmpty()) {
            text.append('\n')
                .append(getString(R.string.batch_remove_failed_format, failures.size))
            for (failure in failures.take(SHOWN_FAILURES)) {
                text.append("\n• ").append(failure)
            }
        }
        binding.resultText.text = text
    }

    companion object {
        private const val SHOWN_FAILURES = 20

        fun createIntent(paths: List<Path>): Intent =
            BatchRemoveActivity::class.createIntent().apply { extraPathList = paths }
    }
}
