package me.zhanghai.android.files.provider.ftp

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java8.nio.file.AccessDeniedException
import java8.nio.file.LinkOption
import java8.nio.file.Path
import java8.nio.file.StandardOpenOption
import java8.nio.file.attribute.BasicFileAttributes
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.application
import me.zhanghai.android.files.provider.common.CopyOptions
import me.zhanghai.android.files.provider.common.copyTo
import me.zhanghai.android.files.provider.common.deleteIfExists
import me.zhanghai.android.files.provider.common.moveTo
import me.zhanghai.android.files.provider.common.newInputStream
import me.zhanghai.android.files.provider.common.newOutputStream
import me.zhanghai.android.files.provider.common.readAttributes
import me.zhanghai.android.files.provider.ftp.client.Client
import me.zhanghai.android.files.remote.RemoteLockedException
import me.zhanghai.android.files.util.showToast

/**
 * Puts a file onto an FTP server under another name first, and lets it take the place of the file
 * with the real name only after the server turns out to have all of it.
 */
internal object FtpUpload {
    private const val SUFFIX = ".mfupload"

    private const val TOAST_INTERVAL_MILLIS = 5000L

    private var lastToastTime = 0L

    /** How often a step is tried again, after 1, 2 and 4 seconds. */
    private const val MAX_RETRIES = 3
    private const val RETRY_DELAY_MILLIS = 1000L

    @Throws(IOException::class)
    fun copy(source: Path, target: Path, sourceSize: Long, options: CopyOptions) {
        val partName = target.fileName.toString() + SUFFIX
        var part = target.resolveSibling(partName)
        val usedParts = mutableListOf<Path>()
        val progress = Progress(options.progressListener)
        val checkedWith = retrying { attempt ->
            // The server may still hold the file of the try that was cut off and refuse to open it
            // again, so each further try sends under a name of its own.
            if (attempt > 1) {
                part = target.resolveSibling(partName + attempt)
            }
            usedParts.add(part)
            progress.restart()
            sendAndVerify(source, part, sourceSize, options, progress::add)
        }
        // The old file stays until here. If this fails, the new one stays under the other name.
        retrying<Unit> { attempt ->
            if (attempt > 1) {
                // The reply may have been lost after the server did what was asked, and the old
                // file is only deleted while the new one is known to be there to take its place.
                if (findSize(part) == null) {
                    if (findSize(target) == sourceSize) {
                        return@retrying
                    }
                    throw IOException("Upload step \"renaming\" failed: $part is not there")
                }
            }
            if (options.replaceExisting) {
                phase("deleting the old file") { target.deleteIfExists() }
            }
            phase("renaming") { part.moveTo(target) }
        }
        // What earlier tries left behind, if the server lets go of it by now.
        for (leftover in usedParts.dropLast(1)) {
            try {
                leftover.deleteIfExists()
            } catch (e: IOException) {
                e.printStackTrace()
            }
        }
        report(checkedWith)
    }

    /** Sends the file as [part], which is deleted again if it can't be shown to be complete. */
    @Throws(IOException::class)
    private fun sendAndVerify(
        source: Path,
        part: Path,
        sourceSize: Long,
        options: CopyOptions,
        listener: (Long) -> Unit
    ): FtpHashAlgorithm? {
        var isVerified = false
        val checkedWith: FtpHashAlgorithm?
        try {
            // Asked first, as the hashes are computed while sending.
            val methods = phase("FEAT") { Client.getHashMethods(part as FtpPath) }
            val sent = send(source, part, methods, options, listener)
            checkedWith = try {
                verifyAgain(part as FtpPath, sourceSize, methods, sent.hashes)
            } catch (e: IOException) {
                val closeError = sent.closeError
                if (closeError != null) {
                    // Both the end of the upload and the check failed; tell about the first.
                    closeError.addSuppressed(e)
                    throw closeError
                }
                throw e
            }
            // Everything was sent and the server holds the same bytes, even if it dropped the
            // connection before saying so.
            sent.closeError?.printStackTrace()
            isVerified = true
        } finally {
            if (!isVerified) {
                // Fails as well when the connection is lost, and the part stays on the server then.
                try {
                    part.deleteIfExists()
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }
        }
        return checkedWith
    }

    /** Runs [block], again after a pause if it fails in a way that may not happen twice. */
    private fun <T> retrying(block: (attempt: Int) -> T): T {
        var attempt = 1
        while (true) {
            try {
                return block(attempt)
            } catch (e: IOException) {
                if (attempt > MAX_RETRIES || !isWorthRetrying(e)) {
                    throw e
                }
                Log.w("FtpUpload", "Trying again after attempt $attempt", e)
            }
            try {
                Thread.sleep(RETRY_DELAY_MILLIS shl (attempt - 1))
            } catch (e: InterruptedException) {
                throw InterruptedIOException()
            }
            ++attempt
        }
    }

    /** Not after being cancelled, and not where the next try is sure to be refused as well. */
    private fun isWorthRetrying(exception: IOException): Boolean {
        if (Thread.currentThread().isInterrupted ||
            // A timeout is an InterruptedIOException too, but it is what retrying is for.
            (exception is InterruptedIOException && exception !is SocketTimeoutException)) {
            return false
        }
        return generateSequence<Throwable>(exception) { it.cause }
            .none { it is AccessDeniedException || it is RemoteLockedException }
    }

    private fun findSize(path: Path): Long? =
        try {
            Client.forget(path as FtpPath)
            path.readAttributes(BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS).size()
        } catch (e: IOException) {
            e.printStackTrace()
            null
        }

    /** Keeps the bytes of a file that is sent again from being counted a second time. */
    private class Progress(private val listener: ((Long) -> Unit)?) {
        private var reported = 0L
        private var attempted = 0L

        fun restart() {
            attempted = 0
        }

        fun add(size: Long) {
            attempted += size
            val newSize = (attempted - reported).coerceAtLeast(0)
            reported += newSize
            listener?.invoke(newSize)
        }
    }

    /**
     * @param hashes the hashes of what was sent
     * @param closeError what went wrong after the last byte was sent (the server may close the
     * connection without its final reply), to be forgotten only if the check shows it all arrived
     */
    private class Sent(val hashes: Map<FtpHashAlgorithm, String>, val closeError: IOException?)

    /** Says which step of the upload failed, as the error alone does not. */
    private inline fun <T> phase(step: String, block: () -> T): T =
        try {
            block()
        } catch (e: MismatchException) {
            throw e
        } catch (e: InterruptedIOException) {
            throw e
        } catch (e: IOException) {
            throw IOException("Upload step \"$step\" failed: $e", e)
        }

    /** The server does not have what was sent; not worth trying the check again. */
    private class MismatchException(message: String) : IOException(message)

    @Throws(IOException::class)
    private fun send(
        source: Path,
        part: Path,
        methods: List<FtpHashMethod>,
        options: CopyOptions,
        listener: (Long) -> Unit
    ): Sent {
        val hashes = FtpHashes(methods.map { it.algorithm }.distinct())
        var closeError: IOException? = null
        HashingInputStream(source.newInputStream(), hashes).use { input ->
            val output = part.newOutputStream(
                StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING,
                StandardOpenOption.WRITE
            )
            var isSent = false
            try {
                input.copyTo(output, options.progressIntervalMillis, listener)
                isSent = true
            } finally {
                try {
                    output.close()
                } catch (e: IOException) {
                    // Don't hide the error that cut the copy off.
                    if (!isSent) {
                        e.printStackTrace()
                    } else {
                        closeError = e
                    }
                }
            }
        }
        return Sent(hashes.finish(), closeError)
    }

    /** The check opens a new connection if needed, and is tried once more if it is cut off. */
    @Throws(IOException::class)
    private fun verifyAgain(
        part: FtpPath,
        sourceSize: Long,
        methods: List<FtpHashMethod>,
        hashes: Map<FtpHashAlgorithm, String>
    ): FtpHashAlgorithm? =
        try {
            verify(part, sourceSize, methods, hashes)
        } catch (e: MismatchException) {
            throw e
        } catch (e: IOException) {
            e.printStackTrace()
            verify(part, sourceSize, methods, hashes)
        }

    /** @return how the contents were compared, or `null` if only the size could be */
    private fun verify(
        part: FtpPath,
        sourceSize: Long,
        methods: List<FtpHashMethod>,
        hashes: Map<FtpHashAlgorithm, String>
    ): FtpHashAlgorithm? {
        // A listing seen earlier may be out of date.
        Client.forget(part)
        val size = phase("size check") {
            part.readAttributes(BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS).size()
        }
        if (size != sourceSize) {
            throw MismatchException(
                application.getString(R.string.upload_size_differs_format, size, sourceSize)
            )
        }
        // A server may name a command and still refuse it, so the next one is tried then.
        for (method in methods) {
            // Some servers drop the connection on a command they do not really handle. The size
            // matched, so that method is left out and the next one is tried on a new connection.
            val serverHash = try {
                Client.getHash(part, method)
            } catch (e: InterruptedIOException) {
                throw e
            } catch (e: IOException) {
                e.printStackTrace()
                null
            } ?: continue
            val hash = hashes.getValue(method.algorithm)
            if (serverHash != hash) {
                throw MismatchException(
                    application.getString(
                        R.string.upload_hash_differs_format, method.algorithm.label, serverHash,
                        hash
                    )
                )
            }
            return method.algorithm
        }
        return null
    }

    /**
     * Says how the file was checked, but not for each of many small files. A check by size only
     * (the server has no hash command) is the usual case there and is not worth a message; a
     * difference is reported as an error instead.
     */
    @Synchronized
    private fun report(checkedWith: FtpHashAlgorithm?) {
        if (checkedWith == null) {
            return
        }
        val now = SystemClock.elapsedRealtime()
        if (now - lastToastTime < TOAST_INTERVAL_MILLIS) {
            return
        }
        lastToastTime = now
        Handler(Looper.getMainLooper()).post {
            application.showToast(
                application.getString(R.string.upload_verified_hash_format, checkedWith.label)
            )
        }
    }

    /** Feeds what is read to [hashes]. */
    private class HashingInputStream(
        inputStream: InputStream,
        private val hashes: FtpHashes
    ) : FilterInputStream(inputStream) {
        override fun read(): Int {
            val byte = super.read()
            if (byte >= 0) {
                hashes.update(byteArrayOf(byte.toByte()), 0, 1)
            }
            return byte
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val count = super.read(b, off, len)
            if (count > 0) {
                hashes.update(b, off, count)
            }
            return count
        }
    }
}
