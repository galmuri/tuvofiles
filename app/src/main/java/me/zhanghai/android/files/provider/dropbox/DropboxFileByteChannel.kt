package me.zhanghai.android.files.provider.dropbox

import me.zhanghai.android.files.provider.common.AbstractFileByteChannel
import me.zhanghai.android.files.provider.common.ReadOnlyFileSystemException
import java.io.IOException
import java.nio.ByteBuffer

/** Reads parts of a file, for players and other apps that jump around in it. */
internal class DropboxFileByteChannel(
    private val path: DropboxPath,
    private val fileSize: Long
) : AbstractFileByteChannel(false) {
    @Throws(IOException::class)
    override fun onRead(position: Long, size: Int): ByteBuffer {
        val destination = ByteBuffer.allocate(size)
        var length = 0
        if (position < fileSize) {
            DropboxClient.download(path, position, size).use {
                while (length < size) {
                    val read = it.read(destination.array(), length, size - length)
                    if (read == -1) {
                        break
                    }
                    length += read
                }
            }
        }
        destination.limit(length)
        return destination
    }

    override fun onWrite(position: Long, source: ByteBuffer) {
        throw ReadOnlyFileSystemException(path.toString())
    }

    override fun onTruncate(size: Long) {
        throw ReadOnlyFileSystemException(path.toString())
    }

    override fun onSize(): Long = fileSize
}
