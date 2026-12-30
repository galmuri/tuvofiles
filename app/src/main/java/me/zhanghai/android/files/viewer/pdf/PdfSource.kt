package me.zhanghai.android.files.viewer.pdf

import android.content.Context
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java8.nio.file.Path
import java8.nio.file.attribute.BasicFileAttributes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.provider.common.newInputStream
import me.zhanghai.android.files.provider.common.readAttributes
import me.zhanghai.android.files.provider.linux.isLinuxPath

/**
 * The local file a document is shown from. A document that is somewhere else, such as on a server,
 * is copied into the cache first. The copy is kept for some days, so that a large document doesn't
 * have to be received again when it hasn't changed.
 */
object PdfSource {
    private const val DIRECTORY = "pdf"
    private const val SUFFIX = ".pdf"
    private const val PART_SUFFIX = ".part"
    private const val MAX_SIZE = 1024L * 1024 * 1024
    private const val MAX_TOTAL_SIZE = 500L * 1024 * 1024
    private const val SPARE_SPACE = 50L * 1024 * 1024
    private const val LIFETIME_MILLIS = 7L * 24 * 60 * 60 * 1000
    private const val PART_LIFETIME_MILLIS = 24L * 60 * 60 * 1000
    private const val PROGRESS_INTERVAL_NANOS = 200_000_000L

    /** @param onProgress called on a background thread; the size is -1 if it isn't known */
    suspend fun open(context: Context, path: Path, onProgress: (Long, Long) -> Unit): File {
        val cacheDirectory = context.cacheDir
        return withContext(Dispatchers.IO) {
            if (path.isLinuxPath) {
                val file = path.toFile()
                if (file.isFile && file.canRead()) {
                    return@withContext file
                }
            }
            val directory = File(cacheDirectory, DIRECTORY)
            directory.mkdirs()
            val attributes = try {
                path.readAttributes(BasicFileAttributes::class.java)
            } catch (e: IOException) {
                e.printStackTrace()
                null
            }
            val size = attributes?.size() ?: -1L
            val time = attributes?.lastModifiedTime()?.toMillis() ?: 0L
            val name = hash("${path.toUri()}\n$size\n$time")
            val copy = File(directory, name + SUFFIX)
            // Without a size and a time there is no telling whether the document has changed.
            if (size > 0 && time > 0 && copy.isFile && copy.length() == size) {
                copy.setLastModified(System.currentTimeMillis())
                clean(directory, copy)
                return@withContext copy
            }
            clean(directory, null)
            if (size > MAX_SIZE || size > directory.usableSpace - SPARE_SPACE) {
                throw IOException("Not enough space for a copy of $size bytes")
            }
            val part = File.createTempFile(name, PART_SUFFIX, directory)
            try {
                var total = 0L
                path.newInputStream().use { input ->
                    part.outputStream().use { output ->
                        val buffer = ByteArray(256 * 1024)
                        var reportTime = System.nanoTime() - PROGRESS_INTERVAL_NANOS
                        while (true) {
                            ensureActive()
                            val count = input.read(buffer)
                            if (count < 0) {
                                break
                            }
                            total += count
                            if (total > MAX_SIZE) {
                                throw IOException("The document is too large")
                            }
                            output.write(buffer, 0, count)
                            val now = System.nanoTime()
                            if (now - reportTime >= PROGRESS_INTERVAL_NANOS) {
                                reportTime = now
                                onProgress(total, size)
                            }
                        }
                    }
                }
                // A connection that breaks off may look like the end of the file.
                if (size > 0 && total < size) {
                    throw IOException("Only $total of $size bytes have been received")
                }
                if (!part.renameTo(copy)) {
                    throw IOException("Cannot rename $part")
                }
                copy
            } finally {
                part.delete()
            }
        }
    }

    private fun clean(directory: File, keep: File?) {
        val now = System.currentTimeMillis()
        val copies = mutableListOf<File>()
        directory.listFiles()?.forEach {
            val age = now - it.lastModified()
            when {
                it == keep -> {}
                it.name.endsWith(PART_SUFFIX) -> if (age > PART_LIFETIME_MILLIS) it.delete()
                age > LIFETIME_MILLIS -> it.delete()
                else -> copies.add(it)
            }
        }
        var total = (keep?.length() ?: 0) + copies.sumOf { it.length() }
        for (copy in copies.sortedBy { it.lastModified() }) {
            if (total <= MAX_TOTAL_SIZE) {
                break
            }
            val length = copy.length()
            if (copy.delete()) {
                total -= length
            }
        }
    }

    private fun hash(text: String): String =
        MessageDigest.getInstance("SHA-1").digest(text.toByteArray())
            .joinToString("") { "%02x".format(it.toInt() and 0xFF) }
}
