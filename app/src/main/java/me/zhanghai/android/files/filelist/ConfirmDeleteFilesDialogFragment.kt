/*
 * Copyright (c) 2018 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import android.app.Dialog
import android.os.Bundle
import android.widget.CheckBox
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatDialogFragment
import androidx.fragment.app.Fragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlin.math.roundToInt
import kotlinx.parcelize.Parcelize
import me.zhanghai.android.files.R
import me.zhanghai.android.files.remote.RemoteGuard
import me.zhanghai.android.files.remote.createRemoteDeleteDialog
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.trash.Trash
import me.zhanghai.android.files.util.ParcelableArgs
import me.zhanghai.android.files.util.args
import me.zhanghai.android.files.util.getQuantityString
import me.zhanghai.android.files.util.putArgs
import me.zhanghai.android.files.util.show
import me.zhanghai.android.files.util.valueCompat

class ConfirmDeleteFilesDialogFragment : AppCompatDialogFragment() {
    private val args by args<Args>()

    private val listener: Listener
        get() = requireParentFragment() as Listener

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val files = args.files
        val message = if (files.size == 1) {
            val file = files.single()
            val messageRes = if (file.attributesNoFollowLinks.isDirectory) {
                R.string.file_delete_message_directory_format
            } else {
                R.string.file_delete_message_file_format
            }
            getString(messageRes, file.name)
        } else {
            val allDirectories = files.all { it.attributesNoFollowLinks.isDirectory }
            val allFiles = files.none { it.attributesNoFollowLinks.isDirectory }
            val messageRes = when {
                allDirectories -> R.plurals.file_delete_message_multiple_directories_format
                allFiles -> R.plurals.file_delete_message_multiple_files_format
                else -> R.plurals.file_delete_message_multiple_mixed_format
            }
            getQuantityString(messageRes, files.size, files.size)
        }
        val remoteKeys = RemoteGuard.getServerKeys(files.map { it.path })
        if (remoteKeys.isNotEmpty()) {
            return createRemoteDeleteDialog(requireContext(), theme, remoteKeys, message) {
                listener.deleteFiles(files, true)
            }
        }
        val isTrashEnabled = Settings.TRASH_ENABLED.valueCompat
        val canMoveToTrash = isTrashEnabled && files.all { Trash.canMove(it.path) }
        val builder = MaterialAlertDialogBuilder(requireContext(), theme)
        var permanentlyCheckBox: CheckBox? = null
        if (canMoveToTrash) {
            val checkBox = CheckBox(builder.context)
            checkBox.setText(R.string.file_delete_permanently_option)
            permanentlyCheckBox = checkBox
            val padding = (20 * resources.displayMetrics.density).roundToInt()
            val layout = FrameLayout(builder.context)
            layout.setPadding(padding, 0, padding, 0)
            layout.addView(checkBox)
            builder.setTitle(R.string.trash_move_title).setView(layout)
        } else if (isTrashEnabled) {
            builder.setTitle(R.string.file_delete_permanently_title)
        }
        return builder
            .setMessage(message)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val permanently = permanentlyCheckBox?.isChecked ?: true
                listener.deleteFiles(files, permanently)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
    }

    companion object {
        fun show(files: FileItemSet, fragment: Fragment) {
            ConfirmDeleteFilesDialogFragment().putArgs(Args(files)).show(fragment)
        }
    }

    @Parcelize
    class Args(val files: FileItemSet) : ParcelableArgs

    interface Listener {
        fun deleteFiles(files: FileItemSet, permanently: Boolean)
    }
}
