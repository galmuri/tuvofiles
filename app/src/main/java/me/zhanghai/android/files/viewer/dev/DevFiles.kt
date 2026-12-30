package me.zhanghai.android.files.viewer.dev

import android.content.Context
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java8.nio.file.Path
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.provider.common.newInputStream
import me.zhanghai.android.files.provider.common.size
import me.zhanghai.android.files.provider.linux.isLinuxPath

// Copies of files that can't be read at any position, such as files on a server or in an archive.
private const val COPY_DIRECTORY = "devtools"
private const val MAX_COPY_SIZE = 1024L * 1024 * 1024
private const val COPY_LIFETIME_MILLIS = 24L * 60 * 60 * 1000

/** Opens a file for reading at any position, copying it into the cache first if necessary. */
suspend fun openByteSource(context: Context, path: Path): ByteSource {
    val cacheDirectory = context.cacheDir
    return withContext(Dispatchers.IO) {
        if (path.isLinuxPath) {
            val file = path.toFile()
            if (file.isFile && file.canRead()) {
                return@withContext ChannelByteSource(RandomAccessFile(file, "r").channel)
            }
        }
        val directory = File(cacheDirectory, COPY_DIRECTORY)
        directory.mkdirs()
        val now = System.currentTimeMillis()
        directory.listFiles()?.forEach {
            if (now - it.lastModified() > COPY_LIFETIME_MILLIS) {
                it.delete()
            }
        }
        val size = path.size()
        if (size > MAX_COPY_SIZE || size > directory.usableSpace / 2) {
            throw IOException("File is too large to be copied for viewing: $size bytes")
        }
        val copy = File.createTempFile("view", ".bin", directory)
        var isCopied = false
        try {
            path.newInputStream().use { input ->
                copy.outputStream().use { output ->
                    val buffer = ByteArray(256 * 1024)
                    var total = 0L
                    while (true) {
                        ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) {
                            break
                        }
                        total += count
                        if (total > MAX_COPY_SIZE) {
                            throw IOException("File is too large to be copied for viewing")
                        }
                        output.write(buffer, 0, count)
                    }
                }
            }
            val source = ChannelByteSource(RandomAccessFile(copy, "r").channel) { copy.delete() }
            isCopied = true
            source
        } finally {
            if (!isCopied) {
                copy.delete()
            }
        }
    }
}
