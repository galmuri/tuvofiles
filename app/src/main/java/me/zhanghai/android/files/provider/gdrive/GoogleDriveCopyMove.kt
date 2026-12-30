package me.zhanghai.android.files.provider.gdrive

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

internal object GoogleDriveCopyMove {
    /**
     * Copies a file from elsewhere into Google Drive. Unlike other places, an existing file isn't
     * deleted first: it is replaced only when all of the new one has arrived.
     */
    @Throws(IOException::class)
    fun upload(source: Path, target: Path, modifiedTime: FileTime, copyOptions: CopyOptions) {
        val targetPath = target as GoogleDrivePath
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
                GoogleDriveClient.upload(targetPath, !copyOptions.replaceExisting, instant)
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
    fun copy(source: GoogleDrivePath, target: GoogleDrivePath, vararg options: CopyOption) {
        val copyOptions = options.toCopyOptions()
        if (copyOptions.atomicMove) {
            throw UnsupportedOperationException(StandardCopyOption.ATOMIC_MOVE.toString())
        }
        // Another account is another server.
        if (source.authority != target.authority) {
            ForeignCopyMove.copy(source, target, *options)
            return
        }
        val metadata = GoogleDriveClient.findMetadata(source)
            ?: throw java8.nio.file.NoSuchFileException(source.toString())
        if (source == target) {
            copyOptions.progressListener?.invoke(metadata.size)
            return
        }
        removeTarget(source, target, copyOptions)
        // Copying a folder means only the folder here; its files are copied one by one.
        if (metadata.isDirectory) {
            GoogleDriveClient.createFolder(target)
        } else {
            GoogleDriveClient.copy(source, target)
        }
        copyOptions.progressListener?.invoke(metadata.size)
    }

    @Throws(IOException::class)
    fun move(source: GoogleDrivePath, target: GoogleDrivePath, vararg options: CopyOption) {
        val copyOptions = options.toCopyOptions()
        if (source.authority != target.authority) {
            ForeignCopyMove.move(source, target, *options)
            return
        }
        val metadata = GoogleDriveClient.findMetadata(source)
            ?: throw java8.nio.file.NoSuchFileException(source.toString())
        if (source == target) {
            copyOptions.progressListener?.invoke(metadata.size)
            return
        }
        removeTarget(source, target, copyOptions)
        GoogleDriveClient.move(source, target)
        copyOptions.progressListener?.invoke(metadata.size)
    }

    private fun removeTarget(source: GoogleDrivePath, target: GoogleDrivePath, copyOptions: CopyOptions) {
        if (GoogleDriveClient.findMetadata(target) == null) {
            return
        }
        if (!copyOptions.replaceExisting) {
            throw FileAlreadyExistsException(source.toString(), target.toString(), null)
        }
        GoogleDriveClient.delete(target)
    }
}
