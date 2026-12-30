package me.zhanghai.android.files.provider.ftp

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java8.nio.file.LinkOption
import java8.nio.file.NoSuchFileException
import java8.nio.file.Path
import java8.nio.file.StandardOpenOption
import java8.nio.file.attribute.BasicFileAttributes
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.application
import me.zhanghai.android.files.provider.common.CopyOptions
import me.zhanghai.android.files.provider.common.ResumeRules
import me.zhanghai.android.files.provider.common.copyTo
import me.zhanghai.android.files.provider.common.deleteIfExists
import me.zhanghai.android.files.provider.common.moveTo
import me.zhanghai.android.files.provider.common.newByteChannel
import me.zhanghai.android.files.provider.common.newInputStream
import me.zhanghai.android.files.provider.common.newOutputStream
import me.zhanghai.android.files.provider.common.readAttributes
import me.zhanghai.android.files.provider.common.readFully
import me.zhanghai.android.files.provider.ftp.client.Client
import me.zhanghai.android.files.provider.linux.isLinuxPath

/**
 * Copies a file from an FTP server to this phone so that a copy which was cut off is gone on with
 * later, instead of transferring everything again. Copies to a server aren't resumed.
 */
internal object FtpResume {
    private class Streams(val input: InputStream, val output: OutputStream, val offset: Long)

    /** Returns the path to write to until the copy is complete, or `null` to copy as usual. */
    fun getPartPath(
        source: Path,
        target: Path,
        sourceAttributes: BasicFileAttributes,
        options: CopyOptions
    ): Path? {
        // Only copies asked for by the user are kept when they are cut off.
        if (options.resumeListener == null) {
            return null
        }
        val isDownload = source.isFtpPath && target.isLinuxPath
        val size = sourceAttributes.size()
        if (!isDownload || size < ResumeRules.MIN_SIZE) {
            return null
        }
        val name = target.fileName?.toString() ?: return null
        val partName = ResumeRules.getPartName(
            name, size, sourceAttributes.lastModifiedTime().toMillis() / 1000
        ) ?: return null
        return target.resolveSibling(partName)
    }

    @Throws(IOException::class)
    fun copy(
        source: Path,
        target: Path,
        part: Path,
        sourceSize: Long,
        options: CopyOptions
    ) {
        val partSize = getSize(part)
        val streams = (if (partSize != null && ResumeRules.canContinue(partSize, sourceSize)) {
            continueStreams(source, part, partSize)
        } else {
            null
        }) ?: startStreams(source, part)
        var isCopied = false
        try {
            if (streams.offset > 0) {
                options.resumeListener?.invoke(streams.offset)
            }
            streams.input.copyTo(
                streams.output, options.progressIntervalMillis, options.progressListener
            )
            isCopied = true
        } finally {
            close(streams, isCopied)
        }
        // A connection that was lost can look like the end of the file.
        val size = getSize(part)
        if (size != sourceSize) {
            if (size != null && size > sourceSize) {
                part.deleteIfExists()
            }
            throw IOException(
                application.getString(
                    R.string.resume_incomplete_format, size ?: 0L, sourceSize
                )
            )
        }
        // The old file stays until the new one is complete.
        if (options.replaceExisting) {
            target.deleteIfExists()
        }
        part.moveTo(target)
    }

    private fun startStreams(source: Path, part: Path): Streams {
        val input = source.newInputStream()
        var isOpened = false
        try {
            val output = part.newOutputStream(
                StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING,
                StandardOpenOption.WRITE
            )
            isOpened = true
            return Streams(input, output, 0)
        } finally {
            if (!isOpened) {
                input.close()
            }
        }
    }

    /**
     * Opens the source where the part ends, or returns `null` if the part has to be started over
     * because the server can't do this or its end differs from the source.
     */
    private fun continueStreams(source: Path, part: Path, partSize: Long): Streams? {
        if (!Client.supportsRestart(source as FtpPath)) {
            return null
        }
        val checkSize = ResumeRules.getCheckSize(partSize)
        val checkStart = partSize - checkSize
        val expected = readLocal(part, checkStart, checkSize) ?: return null
        // The same connection goes on with the rest after the compared bytes.
        val input = Client.retrieveFile(source, checkStart)
        var isOpened = false
        return try {
            if (!input.startsWith(expected)) {
                return null
            }
            val output = part.newOutputStream(StandardOpenOption.WRITE, StandardOpenOption.APPEND)
            isOpened = true
            Streams(input, output, partSize)
        } finally {
            if (!isOpened) {
                input.close()
            }
        }
    }

    private fun InputStream.startsWith(expected: ByteArray): Boolean {
        val actual = ByteArray(expected.size)
        return readFully(actual, 0, actual.size) == actual.size && actual.contentEquals(expected)
    }

    private fun openLocalAt(path: Path, position: Long): InputStream {
        val channel = path.newByteChannel(StandardOpenOption.READ)
        var isOpened = false
        try {
            channel.position(position)
            val input = channel.newInputStream()
            isOpened = true
            return input
        } finally {
            if (!isOpened) {
                channel.close()
            }
        }
    }

    private fun readLocal(path: Path, position: Long, size: Int): ByteArray? =
        openLocalAt(path, position).use {
            val bytes = ByteArray(size)
            if (it.readFully(bytes, 0, size) == size) bytes else null
        }

    private fun getSize(path: Path): Long? =
        try {
            // A listing seen earlier may be out of date.
            if (path is FtpPath) {
                Client.forget(path)
            }
            val attributes =
                path.readAttributes(BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
            if (attributes.isRegularFile) attributes.size() else null
        } catch (e: NoSuchFileException) {
            null
        } catch (e: IOException) {
            e.printStackTrace()
            null
        }

    private fun close(streams: Streams, isCopied: Boolean) {
        try {
            try {
                streams.output.close()
            } finally {
                streams.input.close()
            }
        } catch (e: IOException) {
            // Don't hide the error that cut the copy off.
            if (isCopied) {
                throw e
            }
            e.printStackTrace()
        }
    }
}
