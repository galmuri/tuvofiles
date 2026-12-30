package me.zhanghai.android.files.util

import android.os.StatFs
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import kotlin.random.Random

/**
 * Overwrites files with random data once before deleting them, and fills the free space of a
 * storage with random data and removes it again. Flash storage may keep older copies of data in
 * blocks that are not reachable any more; this reduces what a recovery tool can find, it is not a
 * guarantee.
 */
object SecureErase {
    private const val BLOCK = 1024 * 1024
    private const val WIPE_FILE_BYTES = 512L * 1024 * 1024
    private const val WIPE_DIRECTORY = ".mfwipe"

    class Result {
        var files = 0
        var failed = 0

        /** Bytes overwritten so far. */
        var bytes = 0L

        /** Called with [bytes] while a file is being overwritten. */
        var onProgress: ((Long) -> Unit)? = null

        /** Checked between blocks; erasing stops when it is true. */
        var isCancelled: () -> Boolean = { false }
    }

    /** The size of everything [eraseTree] would overwrite. */
    fun totalBytes(file: File): Long {
        if (isSymbolicLink(file)) {
            return 0
        }
        if (file.isDirectory) {
            return file.listFiles()?.sumOf { totalBytes(it) } ?: 0
        }
        return file.length()
    }

    /** Overwrites and deletes [file], and everything in it when it is a folder. */
    fun eraseTree(file: File, result: Result) {
        if (result.isCancelled()) {
            return
        }
        if (isSymbolicLink(file)) {
            // Only the link goes; what it points to is not touched.
            if (file.delete()) result.files++ else result.failed++
            return
        }
        if (file.isDirectory) {
            file.listFiles()?.forEach { eraseTree(it, result) }
            if (!file.delete()) result.failed++
            return
        }
        if (eraseFile(file, result)) result.files++ else result.failed++
    }

    private fun isSymbolicLink(file: File): Boolean =
        try {
            OsConstants.S_ISLNK(Os.lstat(file.path).st_mode)
        } catch (e: Exception) {
            false
        }

    private fun eraseFile(file: File, result: Result): Boolean {
        try {
            val size = file.length()
            if (size > 0) {
                RandomAccessFile(file, "rw").use { access ->
                    val buffer = ByteArray(BLOCK)
                    var remaining = size
                    while (remaining > 0 && !result.isCancelled()) {
                        Random.nextBytes(buffer)
                        val count = minOf(remaining, BLOCK.toLong()).toInt()
                        access.write(buffer, 0, count)
                        remaining -= count
                        result.bytes += count
                        result.onProgress?.invoke(result.bytes)
                    }
                    access.fd.sync()
                    access.setLength(0)
                    access.fd.sync()
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
            // Still try to remove it below.
        }
        // A new name, so that the old name is not kept in the folder.
        val renamed = File(file.parentFile, ".del" + java.lang.Long.toHexString(Random.nextLong()))
        val last = if (file.renameTo(renamed)) renamed else file
        return last.delete()
    }

    /**
     * Fills the free space of the storage that holds [directory] with random data, leaving
     * [reserveBytes] free, then deletes it all. [onProgress] gets the bytes written so far and the
     * bytes that will be written. Stops when [isCancelled] says so. Returns the bytes written.
     */
    fun wipeFreeSpace(
        directory: File,
        reserveBytes: Long,
        isCancelled: () -> Boolean,
        onProgress: (Long, Long) -> Unit
    ): Long {
        val work = File(directory, WIPE_DIRECTORY)
        work.mkdirs()
        var written = 0L
        try {
            val total = (StatFs(directory.path).availableBytes - reserveBytes).coerceAtLeast(0)
            val buffer = ByteArray(BLOCK)
            var index = 0
            while (!isCancelled()) {
                val free = StatFs(directory.path).availableBytes - reserveBytes
                if (free <= 0) {
                    break
                }
                val target = minOf(free, WIPE_FILE_BYTES)
                var fileWritten = 0L
                try {
                    FileOutputStream(File(work, "w${index++}")).use { output ->
                        while (fileWritten < target && !isCancelled()) {
                            Random.nextBytes(buffer)
                            val count = minOf(target - fileWritten, BLOCK.toLong()).toInt()
                            output.write(buffer, 0, count)
                            fileWritten += count
                            written += count
                            onProgress(written, total)
                        }
                        output.fd.sync()
                    }
                } catch (e: IOException) {
                    // The storage is full, which is what was asked for.
                    break
                }
            }
        } finally {
            work.listFiles()?.forEach { it.delete() }
            work.delete()
        }
        return written
    }
}
