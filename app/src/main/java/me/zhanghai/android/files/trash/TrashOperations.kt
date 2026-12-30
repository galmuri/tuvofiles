package me.zhanghai.android.files.trash

import android.os.Handler
import android.os.Looper
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.application
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.util.showToast
import me.zhanghai.android.files.util.valueCompat
import java.io.File
import java.util.concurrent.Executors

/** Runs trash work one at a time in the background, also after the screen is closed. */
object TrashOperations {
    private val executor = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())

    fun <T> run(work: () -> T, onDone: (T) -> Unit) {
        executor.execute {
            val result = work()
            handler.post { onDone(result) }
        }
    }

    /**
     * [onMoved] is given a way to put the moved files back, if any of them could be found in
     * the trash again.
     */
    fun moveToTrash(files: List<File>, onMoved: ((undo: () -> Unit) -> Unit)? = null) {
        val start = System.currentTimeMillis()
        run({
            val moved = files.filter { Trash.move(it) }
            val paths = moved.map { it.absolutePath }.toSet()
            val entries = if (onMoved != null && moved.isNotEmpty()) {
                Trash.list(application).filter { it.originalPath in paths && it.deletedTime >= start }
            } else {
                emptyList()
            }
            Pair(moved.size, entries)
        }) { (movedCount, entries) ->
            val failedCount = files.size - movedCount
            if (failedCount == 0) {
                application.showToast(application.getString(R.string.trash_moved_format, movedCount))
            } else {
                application.showToast(
                    application.getString(R.string.trash_move_failed_format, failedCount)
                )
            }
            if (onMoved != null && entries.isNotEmpty()) {
                onMoved { restore(entries) }
            }
        }
    }

    private fun restore(entries: List<Trash.Entry>) {
        run({ entries.count { Trash.restore(it) != null } }) { restoredCount ->
            application.showToast(
                application.getString(R.string.undo_restored_format, restoredCount)
            )
        }
    }

    fun emptyExpired() {
        val days = Settings.TRASH_RETENTION.valueCompat.days ?: return
        executor.execute { Trash.deleteOlderThan(application, days) }
    }
}
