/*
 * Copyright (c) 2021 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.ftp.client

import android.util.Log
import me.zhanghai.android.files.compat.nullInputStream
import me.zhanghai.android.files.provider.common.AbstractFileByteChannel
import me.zhanghai.android.files.provider.common.ByteBufferInputStream
import me.zhanghai.android.files.provider.common.readFully
import me.zhanghai.android.files.viewer.video.VideoEngine
import org.apache.commons.net.ftp.FTPClient
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer

class FileByteChannel(
    private val client: FTPClient,
    private val releaseClient: (FTPClient) -> Unit,
    private val path: String,
    isAppend: Boolean
) : AbstractFileByteChannel(isAppend, joinCancelledRead = true, isReadSizeAdaptive = true) {
    private val clientLock = Any()

    // The download is left open from one read to the next, as opening one costs several round
    // trips (and a TLS handshake). No other command can be sent while it is open.
    private var stream: InputStream? = null
    private var streamPosition = 0L

    private var cachedSize: Long? = null

    @Throws(IOException::class)
    override fun onRead(position: Long, size: Int): ByteBuffer {
        val destination = ByteBuffer.allocate(size)
        synchronized(clientLock) {
            val fileSize = getSizeLocked()
            var length = 0
            if (stream != null && streamPosition == position) {
                // The server may have closed the download during a long pause, which shows as
                // an error or an early end. A new one is opened for the rest then.
                length = try {
                    readFromStream(destination.array(), 0, size)
                } catch (e: IOException) {
                    e.printStackTrace()
                    0
                }
                if (length < size && position + length < fileSize) {
                    closeStream()
                }
            }
            if (length < size && position + length < fileSize) {
                openStream(position + length)
                length += readFromStream(destination.array(), length, size - length)
            }
            // Frees the connection for other commands at the end of the file.
            if (position + length >= fileSize) {
                closeStream()
            }
            destination.limit(length)
        }
        return destination
    }

    @Throws(IOException::class)
    private fun openStream(position: Long) {
        closeStream()
        if (VideoEngine.IS_TIME_LOG_ON) {
            Log.i("FtpRead", "download from $position")
        }
        client.restartOffset = position
        stream = client.retrieveFileStream(path) ?: client.throwNegativeReplyCodeException()
        streamPosition = position
    }

    @Throws(IOException::class)
    private fun readFromStream(array: ByteArray, offset: Int, length: Int): Int {
        try {
            val count = stream!!.readFully(array, offset, length)
            streamPosition += count
            return count
        } catch (e: IOException) {
            // Where the stream stands is unknown now.
            closeStream()
            throw e
        }
    }

    private fun closeStream() {
        val openStream = stream ?: return
        stream = null
        try {
            openStream.close()
            // We will likely close the input stream before the file is fully
            // read and it will result in a false return value here, but that's
            // totally fine.
            client.completePendingCommand()
        } catch (e: IOException) {
            e.printStackTrace()
            // A reply may still be on its way, so this connection can't be used again.
            try {
                client.disconnect()
            } catch (e2: IOException) {
                e2.printStackTrace()
            }
        }
    }

    @Throws(IOException::class)
    override fun onWrite(position: Long, source: ByteBuffer) {
        synchronized(clientLock) {
            closeStream()
            cachedSize = null
            client.restartOffset = position
            ByteBufferInputStream(source).use {
                if (!client.storeFile(path, it)) {
                    client.throwNegativeReplyCodeException()
                }
            }
        }
    }

    @Throws(IOException::class)
    override fun onAppend(source: ByteBuffer) {
        synchronized(clientLock) {
            closeStream()
            cachedSize = null
            ByteBufferInputStream(source).use {
                if (!client.appendFile(path, it)) {
                    client.throwNegativeReplyCodeException()
                }
            }
        }
    }

    @Throws(IOException::class)
    override fun onTruncate(size: Long) {
        synchronized(clientLock) {
            closeStream()
            cachedSize = null
            client.restartOffset = size
            InputStream::class.nullInputStream().use {
                if (!client.storeFile(path, it)) {
                    client.throwNegativeReplyCodeException()
                }
            }
        }
    }

    @Throws(IOException::class)
    override fun onSize(): Long = synchronized(clientLock) { getSizeLocked() }

    /** Asks the server once, until this channel changes the file. */
    @Throws(IOException::class)
    private fun getSizeLocked(): Long {
        cachedSize?.let { return it }
        closeStream()
        val sizeString = client.getSize(path) ?: client.throwNegativeReplyCodeException()
        val size = sizeString.toLongOrNull() ?: throw IOException("Invalid size $sizeString")
        cachedSize = size
        return size
    }

    @Throws(IOException::class)
    override fun onClose() {
        synchronized(clientLock) {
            closeStream()
            client.restartOffset = 0
            releaseClient(client)
        }
    }
}
