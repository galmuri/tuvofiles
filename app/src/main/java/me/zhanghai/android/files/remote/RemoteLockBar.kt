package me.zhanghai.android.files.remote

import android.view.View
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java8.nio.file.Path
import me.zhanghai.android.files.R

/** The line under the path that shows whether the server being looked at can be changed. */
class RemoteLockBar(
    private val fragment: Fragment,
    private val bar: View,
    private val textView: TextView,
    private val settingsButton: View
) {
    private var key: String? = null

    init {
        textView.setOnClickListener { toggle() }
        settingsButton.setOnClickListener { showProtectionDialog() }
    }

    fun update(path: Path) {
        val key = RemoteGuard.getServerKey(path)
        this.key = key
        bar.visibility = if (key != null) View.VISIBLE else View.GONE
        if (key == null) {
            return
        }
        val isProtected = RemoteGuard.isProtected(key)
        val isLocked = RemoteGuard.isLocked(key)
        textView.setText(
            when {
                !isProtected -> R.string.remote_bar_unprotected
                isLocked -> R.string.remote_bar_locked
                else -> R.string.remote_bar_unlocked
            }
        )
        textView.setCompoundDrawablesRelativeWithIntrinsicBounds(
            if (isLocked) R.drawable.remote_locked_icon else R.drawable.remote_unlocked_icon,
            0, 0, 0
        )
        val context = bar.context
        bar.setBackgroundColor(
            ContextCompat.getColor(
                context,
                if (isLocked) R.color.remote_bar_locked else R.color.remote_bar_unlocked
            )
        )
    }

    private fun toggle() {
        val key = key ?: return
        when {
            !RemoteGuard.isProtected(key) -> showProtectionDialog()
            RemoteGuard.isLocked(key) -> unlock(key) {}
            else -> RemoteGuard.lock(key)
        }
    }

    private fun unlock(key: String, action: () -> Unit) {
        RemoteUnlock.run(
            fragment.requireContext(), fragment.viewLifecycleOwner, setOf(key), action
        )
    }

    private fun showProtectionDialog() {
        val key = key ?: return
        val context = fragment.requireContext()
        val isProtected = RemoteGuard.isProtected(key)
        MaterialAlertDialogBuilder(context)
            .setTitle(RemoteGuard.getServerName(context, key))
            .setMessage(
                if (isProtected) R.string.remote_protection_on_message
                else R.string.remote_protection_off_message
            )
            .setPositiveButton(
                if (isProtected) R.string.remote_protection_turn_off
                else R.string.remote_protection_turn_on
            ) { _, _ ->
                if (isProtected) {
                    // Turning the protection off asks who it is, even while unlocked.
                    unlock(key) { RemoteGuard.setProtected(key, false) }
                } else {
                    RemoteGuard.setProtected(key, true)
                }
            }
            .setNegativeButton(R.string.close, null)
            .setNeutralButton(
                if (RemoteGuard.isReadProtected(key)) R.string.remote_read_protection_turn_off
                else R.string.remote_read_protection_turn_on
            ) { _, _ ->
                if (RemoteGuard.isReadProtected(key)) {
                    // Turning the check off asks who it is first.
                    RemoteUnlock.runRead(
                        fragment.requireContext(), fragment.viewLifecycleOwner, setOf(key)
                    ) { RemoteGuard.setReadProtected(key, false) }
                } else {
                    RemoteGuard.setReadProtected(key, true)
                }
            }
            .show()
    }
}
