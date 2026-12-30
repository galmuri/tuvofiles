package me.zhanghai.android.files.viewer

import android.content.ClipboardManager
import android.view.Menu
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java8.nio.file.Path
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.R
import me.zhanghai.android.files.filelist.toUserFriendlyString
import me.zhanghai.android.files.provider.common.readAttributes
import me.zhanghai.android.files.util.copyText
import java8.nio.file.attribute.BasicFileAttributes

/** "File information" in the menu of a viewer: what the file being read is and where it is. */
object FileInfoMenu {
    fun addTo(menu: Menu, activity: AppCompatActivity, path: () -> Path?) {
        menu.add(Menu.NONE, Menu.NONE, Menu.NONE, R.string.viewer_file_info)
            .setOnMenuItemClickListener {
                path()?.let { show(activity, it) }
                true
            }
    }

    private fun show(activity: AppCompatActivity, path: Path) {
        activity.lifecycleScope.launch {
            // A file on a server takes a moment to answer, or may not answer at all.
            val attributes = withContext(Dispatchers.IO) {
                try {
                    path.readAttributes(BasicFileAttributes::class.java)
                } catch (e: Exception) {
                    null
                }
            }
            val name = path.fileName?.toString() ?: path.toString()
            val folder = path.parent?.toUserFriendlyString() ?: ""
            val lines = mutableListOf(
                activity.getString(R.string.viewer_file_info_name, name),
                activity.getString(R.string.viewer_file_info_folder, folder)
            )
            if (attributes != null) {
                val bytes = attributes.size()
                lines.add(
                    activity.getString(
                        R.string.viewer_file_info_size,
                        android.text.format.Formatter.formatFileSize(activity, bytes),
                        String.format(Locale.US, "%,d", bytes)
                    )
                )
                val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
                    .format(Date(attributes.lastModifiedTime().toMillis()))
                lines.add(activity.getString(R.string.viewer_file_info_time, time))
            }
            if (activity.isFinishing || activity.isDestroyed) {
                return@launch
            }
            val dialog = ViewerDialogBuilder(activity)
                .setTitle(R.string.viewer_file_info)
                .setMessage(lines.joinToString("\n\n"))
                .setPositiveButton(android.R.string.ok, null)
                .setNeutralButton(R.string.viewer_file_info_copy_path) { _, _ ->
                    activity.getSystemService(ClipboardManager::class.java)
                        .copyText(path.toUserFriendlyString(), activity)
                }
                .show()
            dialog.findViewById<TextView>(android.R.id.message)?.setTextIsSelectable(true)
        }
    }
}
