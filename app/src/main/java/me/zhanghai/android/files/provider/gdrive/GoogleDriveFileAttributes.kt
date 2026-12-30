package me.zhanghai.android.files.provider.gdrive

import android.os.Parcelable
import java8.nio.file.attribute.FileTime
import kotlinx.parcelize.Parcelize
import kotlinx.parcelize.WriteWith
import me.zhanghai.android.files.provider.common.AbstractBasicFileAttributes
import me.zhanghai.android.files.provider.common.BasicFileType
import me.zhanghai.android.files.provider.common.EPOCH
import me.zhanghai.android.files.provider.common.FileTimeParceler

@Parcelize
internal data class GoogleDriveFileAttributes(
    override val lastModifiedTime: @WriteWith<FileTimeParceler> FileTime,
    override val lastAccessTime: @WriteWith<FileTimeParceler> FileTime,
    override val creationTime: @WriteWith<FileTimeParceler> FileTime,
    override val type: BasicFileType,
    override val size: Long,
    override val fileKey: Parcelable
) : AbstractBasicFileAttributes() {
    companion object {
        fun from(metadata: GoogleDriveClient.Metadata, path: GoogleDrivePath): GoogleDriveFileAttributes {
            // GoogleDrive gives no time for folders.
            val time = metadata.modifiedTime?.let { FileTime.from(it) } ?: FileTime::class.EPOCH
            val type = if (metadata.isDirectory) {
                BasicFileType.DIRECTORY
            } else {
                BasicFileType.REGULAR_FILE
            }
            return GoogleDriveFileAttributes(time, time, time, type, metadata.size, path)
        }
    }
}
