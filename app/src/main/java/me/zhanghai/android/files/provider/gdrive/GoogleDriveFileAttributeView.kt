package me.zhanghai.android.files.provider.gdrive

import java8.nio.file.attribute.BasicFileAttributeView
import java8.nio.file.attribute.FileTime
import java.io.IOException

internal class GoogleDriveFileAttributeView(
    private val path: GoogleDrivePath
) : BasicFileAttributeView {
    override fun name(): String = NAME

    @Throws(IOException::class)
    override fun readAttributes(): GoogleDriveFileAttributes =
        GoogleDriveFileAttributes.from(GoogleDriveClient.getMetadata(path), path)

    override fun setTimes(
        lastModifiedTime: FileTime?,
        lastAccessTime: FileTime?,
        createTime: FileTime?
    ) {
        // Google Drive sets times only while a file is uploaded.
        throw UnsupportedOperationException()
    }

    companion object {
        private val NAME = GoogleDriveFileSystemProvider.scheme

        val SUPPORTED_NAMES = setOf("basic", NAME)
    }
}
