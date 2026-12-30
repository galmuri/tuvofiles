package me.zhanghai.android.files.provider.dropbox

import java.io.IOException
import java.io.OutputStream

/**
 * Sends what is written in pieces, so that a file of any size needs only one piece of memory.
 * Nothing appears on the server until [close] succeeds: after [abort] or a failure, the file that
 * was there before stays as it was.
 */
class ChunkedOutputStream(
    private val uploader: Uploader,
    chunkSize: Int
) : OutputStream() {
    interface Uploader {
        /** Sends a file that fits in one piece. */
        @Throws(IOException::class)
        fun upload(data: ByteArray, length: Int)

        /** Begins a longer file with its first piece, and returns its session. */
        @Throws(IOException::class)
        fun start(data: ByteArray, length: Int): String

        @Throws(IOException::class)
        fun append(session: String, offset: Long, data: ByteArray, length: Int)

        @Throws(IOException::class)
        fun finish(session: String, offset: Long, data: ByteArray, length: Int)
    }

    private var buffer: ByteArray? = ByteArray(chunkSize)
    private var length = 0
    private var session: String? = null
    private var offset = 0L
    private var isFailed = false

    @Throws(IOException::class)
    override fun write(b: Int) {
        write(byteArrayOf(b.toByte()), 0, 1)
    }

    @Throws(IOException::class)
    override fun write(b: ByteArray, off: Int, len: Int) {
        val buffer = buffer ?: throw IOException("The stream is closed")
        if (isFailed) {
            throw IOException("The upload has failed")
        }
        var position = off
        var remaining = len
        while (remaining > 0) {
            // A full piece is sent only when more follows, so that the last one is never empty.
            if (length == buffer.size) {
                sendPiece(buffer)
            }
            val count = minOf(remaining, buffer.size - length)
            b.copyInto(buffer, length, position, position + count)
            length += count
            position += count
            remaining -= count
        }
    }

    private fun sendPiece(data: ByteArray) {
        var isSent = false
        try {
            val session = session
            if (session == null) {
                this.session = uploader.start(data, length)
            } else {
                uploader.append(session, offset, data, length)
            }
            isSent = true
        } finally {
            if (!isSent) {
                isFailed = true
            }
        }
        offset += length
        length = 0
    }

    /** Gives up, so that [close] keeps nothing. */
    fun abort() {
        isFailed = true
    }

    @Throws(IOException::class)
    override fun close() {
        val buffer = buffer ?: return
        this.buffer = null
        if (isFailed) {
            return
        }
        val session = session
        if (session == null) {
            uploader.upload(buffer, length)
        } else {
            uploader.finish(session, offset, buffer, length)
        }
    }
}
