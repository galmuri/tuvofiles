package me.zhanghai.android.files.provider.dropbox

import java8.nio.file.CopyOption
import java8.nio.file.FileAlreadyExistsException
import java8.nio.file.LinkOption
import java8.nio.file.Path
import java8.nio.file.StandardCopyOption
import java8.nio.file.attribute.FileTime
import me.zhanghai.android.files.provider.common.CopyOptions
import me.zhanghai.android.files.provider.common.EPOCH
import me.zhanghai.android.files.provider.common.ForeignCopyMove
import me.zhanghai.android.files.provider.common.copyTo
import me.zhanghai.android.files.provider.common.newInputStream
import me.zhanghai.android.files.provider.common.toCopyOptions
import me.zhanghai.android.files.remote.RemoteGuard
import java.io.IOException
import java.time.Instant

internal object DropboxCopyMove {
    /**
     * Copies a file from elsewhere into Dropbox. Unlike other places, an existing file isn't
     * deleted first: it is replaced only when all of the new one has arrived.
     */
    @Throws(IOException::class)
    fun upload(source: Path, target: Path, modifiedTime: FileTime, copyOptions: CopyOptions) {
        val targetPath = target as DropboxPath
        RemoteGuard.checkWritable(targetPath)
        val openOptions = if (copyOptions.noFollowLinks) {
            arrayOf(LinkOption.NOFOLLOW_LINKS)
        } else {
            emptyArray()
        }
        val instant: Instant? =
            if (modifiedTime != FileTime::class.EPOCH) modifiedTime.toInstant() else null
        source.newInputStream(*openOptions).use { inputStream ->
            val outputStream =
                DropboxClient.upload(targetPath, !copyOptions.replaceExisting, instant)
            var isSuccessful = false
            try {
                inputStream.copyTo(
                    outputStream, copyOptions.progressIntervalMillis, copyOptions.progressListener
                )
                isSuccessful = true
            } finally {
                if (!isSuccessful) {
                    outputStream.abort()
                }
                outputStream.close()
            }
        }
    }

    @Throws(IOException::class)
    fun copy(source: DropboxPath, target: DropboxPath, vararg options: CopyOption) {
        val copyOptions = options.toCopyOptions()
        if (copyOptions.atomicMove) {
            throw UnsupportedOperationException(StandardCopyOption.ATOMIC_MOVE.toString())
        }
        // Another account is another server.
        if (source.authority != target.authority) {
            ForeignCopyMove.copy(source, target, *options)
            return
        }
        val metadata = DropboxClient.findMetadata(source)
            ?: throw java8.nio.file.NoSuchFileException(source.toString())
        if (source == target) {
            copyOptions.progressListener?.invoke(metadata.size)
            return
        }
        if (DropboxProtocol.isCaseOnlyChange(source.toString(), target.toString())) {
            throw FileAlreadyExistsException(source.toString(), target.toString(), null)
        }
        removeTarget(source, target, copyOptions)
        // Copying a folder means only the folder here; its files are copied one by one.
        if (metadata.isDirectory) {
            DropboxClient.createFolder(target)
        } else {
            DropboxClient.copy(source, target)
        }
        copyOptions.progressListener?.invoke(metadata.size)
    }

    @Throws(IOException::class)
    fun move(source: DropboxPath, target: DropboxPath, vararg options: CopyOption) {
        val copyOptions = options.toCopyOptions()
        if (source.authority != target.authority) {
            ForeignCopyMove.move(source, target, *options)
            return
        }
        val metadata = DropboxClient.findMetadata(source)
            ?: throw java8.nio.file.NoSuchFileException(source.toString())
        if (source == target) {
            copyOptions.progressListener?.invoke(metadata.size)
            return
        }
        if (DropboxProtocol.isCaseOnlyChange(source.toString(), target.toString())) {
            changeCase(source, target)
        } else {
            removeTarget(source, target, copyOptions)
            DropboxClient.move(source, target)
        }
        copyOptions.progressListener?.invoke(metadata.size)
    }

    private fun removeTarget(source: DropboxPath, target: DropboxPath, copyOptions: CopyOptions) {
        if (DropboxClient.findMetadata(target) == null) {
            return
        }
        if (!copyOptions.replaceExisting) {
            throw FileAlreadyExistsException(source.toString(), target.toString(), null)
        }
        DropboxClient.delete(target)
    }

    /** Dropbox can't change only the case of a name, so goes through another name. */
    private fun changeCase(source: DropboxPath, target: DropboxPath) {
        val temporary = source.resolveSibling(".renaming-${System.nanoTime()}")
        DropboxClient.move(source, temporary)
        var isSuccessful = false
        try {
            DropboxClient.move(temporary, target)
            isSuccessful = true
        } finally {
            if (!isSuccessful) {
                DropboxClient.move(temporary, source)
            }
        }
    }
}
