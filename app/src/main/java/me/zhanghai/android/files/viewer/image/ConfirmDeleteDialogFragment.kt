/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.image

import android.app.Dialog
import android.os.Bundle
import androidx.appcompat.app.AppCompatDialogFragment
import androidx.fragment.app.Fragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java8.nio.file.Path
import kotlinx.parcelize.Parcelize
import kotlinx.parcelize.WriteWith
import me.zhanghai.android.files.R
import me.zhanghai.android.files.remote.RemoteGuard
import me.zhanghai.android.files.remote.createRemoteDeleteDialog
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.trash.Trash
import me.zhanghai.android.files.util.ParcelableArgs
import me.zhanghai.android.files.util.ParcelableParceler
import me.zhanghai.android.files.util.args
import me.zhanghai.android.files.util.putArgs
import me.zhanghai.android.files.util.show
import me.zhanghai.android.files.util.valueCompat

class ConfirmDeleteDialogFragment : AppCompatDialogFragment() {
    private val args by args<Args>()

    private val listener: Listener
        get() = requireParentFragment() as Listener

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val remoteKeys = RemoteGuard.getServerKeys(listOf(args.path))
        if (remoteKeys.isNotEmpty()) {
            val message =
                getString(R.string.image_viewer_delete_message_format, args.path.fileName)
            return createRemoteDeleteDialog(requireContext(), theme, remoteKeys, message) {
                listener.delete(args.path)
            }
        }
        return MaterialAlertDialogBuilder(requireContext(), theme)
            .setMessage(getMessage())
            .setPositiveButton(android.R.string.ok) { _, _ -> listener.delete(args.path) }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
    }

    private fun getMessage(): String {
        val message = getString(R.string.image_viewer_delete_message_format, args.path.fileName)
        if (!Settings.TRASH_ENABLED.valueCompat) {
            return message
        }
        val noteRes = if (Trash.canMove(args.path)) {
            R.string.image_viewer_delete_trash_note
        } else {
            R.string.image_viewer_delete_permanent_note
        }
        return "$message\n\n${getString(noteRes)}"
    }

    companion object {
        fun show(path: Path, fragment: Fragment) {
            ConfirmDeleteDialogFragment().putArgs(Args(path)).show(fragment)
        }
    }

    @Parcelize
    class Args(val path: @WriteWith<ParcelableParceler> Path) : ParcelableArgs

    interface Listener {
        fun delete(path: Path)
    }
}
