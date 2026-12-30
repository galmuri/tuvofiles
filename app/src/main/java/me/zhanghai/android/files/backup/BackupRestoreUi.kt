package me.zhanghai.android.files.backup

import android.content.Context
import android.net.Uri
import android.text.InputType
import android.widget.EditText
import android.widget.LinearLayout
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.R
import me.zhanghai.android.files.util.launchSafe
import me.zhanghai.android.files.util.showToast
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/** The dialogs and file pickers for backing up and restoring settings. */
class BackupRestoreUi(private val fragment: Fragment) {
    // Chosen before the file picker is shown. An empty password means no encryption.
    private var backupPassword: String? = null

    private val createLauncher = fragment.registerForActivityResult(
        me.zhanghai.android.files.filelist.FileListActivity.CreateFileUriContract(), ::writeBackup
    )

    private val openLauncher = fragment.registerForActivityResult(
        me.zhanghai.android.files.filelist.FileListActivity.OpenFileUriContract(), ::readBackup
    )

    private val context: Context
        get() = fragment.requireContext()

    fun startBackup() {
        val passwordEdit = createPasswordEdit(R.string.backup_password_hint)
        val confirmEdit = createPasswordEdit(R.string.backup_password_confirm_hint)
        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(R.string.backup_title)
            .setMessage(R.string.backup_password_message)
            .setView(createLayout(passwordEdit, confirmEdit))
            .setPositiveButton(R.string.backup_choose_location, null)
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        // Set after showing so that a mistake does not close the dialog.
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val password = passwordEdit.text.toString()
            when {
                password != password.trim() ->
                    passwordEdit.error = fragment.getString(R.string.backup_password_space)
                password != confirmEdit.text.toString() ->
                    confirmEdit.error = fragment.getString(R.string.backup_password_mismatch)
                else -> {
                    dialog.dismiss()
                    backupPassword = password
                    val time = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())
                    createLauncher.launchSafe("MyFiles-backup-$time.mfbackup", fragment)
                }
            }
        }
    }

    private fun writeBackup(uri: Uri?) {
        val password = backupPassword
        backupPassword = null
        if (uri == null) {
            return
        }
        val context = context.applicationContext
        if (password == null) {
            context.showToast(R.string.backup_failed)
            return
        }
        fragment.lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val bytes = SettingsBackup.create(context, password)
                    val output = context.contentResolver.openOutputStream(uri, "wt")
                        ?: throw IOException("Cannot open $uri")
                    output.use { it.write(bytes) }
                }
                context.showToast(R.string.backup_done)
            } catch (e: Exception) {
                e.printStackTrace()
                context.showToast(R.string.backup_failed)
            }
        }
    }

    fun startRestore() {
        openLauncher.launchSafe(arrayOf("*/*"), fragment)
    }

    private fun readBackup(uri: Uri?) {
        if (uri == null) {
            return
        }
        val context = context.applicationContext
        fragment.lifecycleScope.launch {
            try {
                val (bytes, isEncrypted) = withContext(Dispatchers.IO) {
                    val bytes = readBytes(context, uri)
                    bytes to SettingsBackup.isEncrypted(bytes)
                }
                if (isEncrypted) {
                    askPassword(bytes)
                } else {
                    openContents(bytes, "")
                }
            } catch (e: Exception) {
                e.printStackTrace()
                context.showToast(R.string.restore_invalid)
            }
        }
    }

    @Throws(IOException::class)
    private fun readBytes(context: Context, uri: Uri): ByteArray {
        val input = context.contentResolver.openInputStream(uri)
            ?: throw IOException("Cannot open $uri")
        input.use {
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val count = it.read(buffer)
                if (count < 0) {
                    break
                }
                output.write(buffer, 0, count)
                // A wrongly chosen large file must not use up the memory.
                if (output.size() > MAX_BACKUP_SIZE) {
                    throw IOException("The file is too large")
                }
            }
            return output.toByteArray()
        }
    }

    private fun askPassword(bytes: ByteArray) {
        val passwordEdit = createPasswordEdit(R.string.restore_password_hint)
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.restore_password_title)
            .setView(createLayout(passwordEdit))
            .setPositiveButton(android.R.string.ok) { _, _ ->
                openContents(bytes, passwordEdit.text.toString())
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun openContents(bytes: ByteArray, password: String) {
        val context = context.applicationContext
        fragment.lifecycleScope.launch {
            try {
                val contents = withContext(Dispatchers.Default) {
                    SettingsBackup.read(context, bytes, password)
                }
                confirmRestore(contents)
            } catch (e: SettingsBackup.WrongPasswordException) {
                context.showToast(R.string.restore_wrong_password)
                askPassword(bytes)
            } catch (e: Exception) {
                e.printStackTrace()
                context.showToast(R.string.restore_invalid)
            }
        }
    }

    private fun confirmRestore(contents: SettingsBackup.Contents) {
        val time = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
            .format(Date(contents.time))
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.restore_title)
            .setMessage(fragment.getString(R.string.restore_message_format, time))
            .setPositiveButton(R.string.restore_confirm) { _, _ -> restore(contents) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun restore(contents: SettingsBackup.Contents) {
        val activity = fragment.requireActivity()
        val context = activity.applicationContext
        try {
            SettingsBackup.apply(context, contents)
        } catch (e: Exception) {
            e.printStackTrace()
            context.showToast(R.string.restore_failed)
            return
        }
        context.showToast(R.string.restore_done)
        // Closing is simpler than refreshing every preference shown here.
        activity.finish()
    }

    private fun createPasswordEdit(hintRes: Int): EditText =
        EditText(context).apply {
            setHint(hintRes)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }

    private fun createLayout(vararg edits: EditText): LinearLayout {
        val padding = (24 * context.resources.displayMetrics.density).roundToInt()
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, 0, padding, 0)
            edits.forEach { addView(it) }
        }
    }

    companion object {
        private const val MAX_BACKUP_SIZE = 100 * 1024 * 1024
    }
}
