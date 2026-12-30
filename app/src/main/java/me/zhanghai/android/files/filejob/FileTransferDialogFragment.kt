package me.zhanghai.android.files.filejob

import android.app.Dialog
import android.os.Bundle
import android.view.LayoutInflater
import androidx.appcompat.app.AppCompatDialogFragment
import androidx.core.view.isVisible
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import me.zhanghai.android.files.R
import me.zhanghai.android.files.databinding.FileTransferDialogBinding
import me.zhanghai.android.files.databinding.FileTransferItemBinding
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.util.valueCompat

/** Shows how far the running transfers are, how fast they go and how long they will take. */
class FileTransferDialogFragment : AppCompatDialogFragment() {
    private lateinit var binding: FileTransferDialogBinding

    private val items = mutableMapOf<Int, FileTransferItemBinding>()

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog =
        MaterialAlertDialogBuilder(requireContext(), theme)
            .setTitle(R.string.transfer_title)
            .setIcon(R.drawable.transfer_icon)
            .apply {
                binding = FileTransferDialogBinding.inflate(LayoutInflater.from(context))
                items.clear()
                binding.keepScreenOnCheck.isChecked = Settings.TRANSFER_KEEP_SCREEN_ON.valueCompat
                binding.keepScreenOnCheck.setOnCheckedChangeListener { _, isChecked ->
                    Settings.TRANSFER_KEEP_SCREEN_ON.putValue(isChecked)
                }
                setView(binding.root)
                update(FileTransfers.snapshot())
            }
            // The transfer goes on without the dialog.
            .setPositiveButton(R.string.transfer_hide, null)
            .create()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    val transfers = FileTransfers.snapshot()
                    if (transfers.isEmpty()) {
                        dismissAllowingStateLoss()
                        break
                    }
                    FileTransfers.takeUnshown(0)
                    update(transfers)
                    delay(UPDATE_INTERVAL_MILLIS)
                }
            }
        }
    }

    private fun update(transfers: List<FileTransfer>) {
        val jobIds = transfers.map { it.jobId }.toSet()
        items.keys.filter { it !in jobIds }.forEach {
            binding.itemsLayout.removeView(items.remove(it)!!.root)
        }
        val context = binding.root.context
        val isDeleting = transfers.isNotEmpty() && transfers.all { it.isDelete }
        binding.animationView.isDeleting = isDeleting
        dialog?.setTitle(if (isDeleting) R.string.delete_progress_title else R.string.transfer_title)
        for (transfer in transfers) {
            val item = items.getOrPut(transfer.jobId) {
                FileTransferItemBinding.inflate(
                    LayoutInflater.from(context), binding.itemsLayout, true
                ).also { item ->
                    item.cancelButton.setOnClickListener {
                        it.isEnabled = false
                        FileJobService.cancelJob(transfer.jobId)
                    }
                }
            }
            item.titleText.text = transfer.title
            // Nothing is sent when deleting, so there is no size or speed to tell.
            item.sizeText.isVisible = !transfer.isDelete
            item.speedText.isVisible = !transfer.isDelete
            item.remainingText.isVisible = !transfer.isDelete
            item.cancelButton.setText(
                if (transfer.isDelete) R.string.delete_progress_cancel else R.string.transfer_cancel
            )
            item.fileText.text = if (transfer.fileCount > 1) {
                getString(
                    R.string.transfer_file_format, transfer.fileIndex, transfer.fileCount,
                    transfer.fileName
                )
            } else {
                transfer.fileName
            }
            item.percentText.text = getString(R.string.transfer_percent_format, transfer.percent)
            item.progress.setProgressCompat(transfer.percent * PROGRESS_SCALE, true)
            item.sizeText.text = transfer.formatSizes(context)
            item.speedText.text = transfer.formatSpeed(context)
            item.remainingText.text = transfer.formatRemaining(context)
            item.elapsedText.text = getString(
                R.string.transfer_elapsed_format, formatClock(transfer.elapsedMillis / 1000)
            )
        }
    }

    companion object {
        private const val UPDATE_INTERVAL_MILLIS = 500L
        private const val PROGRESS_SCALE = 10
        private const val TAG = "file_transfer"

        fun show(fragmentManager: FragmentManager) {
            if (fragmentManager.findFragmentByTag(TAG) == null && !fragmentManager.isStateSaved) {
                FileTransferDialogFragment().show(fragmentManager, TAG)
            }
        }
    }
}
