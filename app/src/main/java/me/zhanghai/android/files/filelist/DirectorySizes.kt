package me.zhanghai.android.files.filelist

import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.util.concurrent.Executors

/**
 * Adds up the sizes of the files in directories in the background. Results are remembered for a
 * while. All functions must be called on the main thread.
 */
object DirectorySizes {
    private const val MAX_AGE_MILLIS = 60_000L

    private class Entry(val size: Long?, val time: Long)

    private val entries = mutableMapOf<String, Entry>()
    private val pending = mutableMapOf<String, MutableList<(Long?) -> Unit>>()
    private val handler = Handler(Looper.getMainLooper())
    private val executor = Executors.newFixedThreadPool(2) { runnable ->
        Thread {
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            runnable.run()
        }
    }

    /**
     * Returns the remembered size, or null if there is none. [onResult] is called later if the size
     * has to be calculated again.
     */
    fun get(directory: String, onResult: (Long?) -> Unit): Long? {
        val entry = entries[directory]
        if (entry == null || SystemClock.elapsedRealtime() - entry.time > MAX_AGE_MILLIS) {
            val callbacks = pending[directory]
            if (callbacks != null) {
                callbacks += onResult
            } else {
                pending[directory] = mutableListOf(onResult)
                executor.execute {
                    val size = calculate(directory)
                    handler.post {
                        entries[directory] = Entry(size, SystemClock.elapsedRealtime())
                        pending.remove(directory)?.forEach { it(size) }
                    }
                }
            }
        }
        return entry?.size
    }

    /** Returns the remembered size without starting a calculation. */
    fun peek(directory: String): Long? = entries[directory]?.size

    /** Whether a size, possibly unknown, has been calculated. */
    fun isCalculated(directory: String): Boolean = directory in entries

    fun clear() {
        entries.clear()
    }

    /** Returns null if the directory cannot be read. Unreadable subdirectories are left out. */
    private fun calculate(directory: String): Long? {
        if (File(directory).list() == null) {
            return null
        }
        var total = 0L
        val directories = mutableListOf(directory)
        while (directories.isNotEmpty()) {
            val parent = directories.removeAt(directories.lastIndex)
            for (name in File(parent).list() ?: continue) {
                val path = "$parent/$name"
                try {
                    // Symbolic links are not followed, so nothing is counted twice.
                    val stat = Os.lstat(path)
                    if (OsConstants.S_ISDIR(stat.st_mode)) {
                        directories += path
                    } else if (OsConstants.S_ISREG(stat.st_mode)) {
                        total += stat.st_size
                    }
                } catch (e: ErrnoException) {
                    e.printStackTrace()
                }
            }
        }
        return total
    }
}
