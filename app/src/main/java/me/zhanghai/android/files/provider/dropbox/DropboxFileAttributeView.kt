package me.zhanghai.android.files.provider.dropbox

import java8.nio.file.attribute.BasicFileAttributeView
import java8.nio.file.attribute.FileTime
import java.io.IOException

internal class DropboxFileAttributeView(
    private val path: DropboxPath
) : BasicFileAttributeView {
    override fun name(): String = NAME

    @Throws(IOException::class)
    override fun readAttributes(): DropboxFileAttributes =
        DropboxFileAttributes.from(DropboxClient.getMetadata(path), path)

    override fun setTimes(
        lastModifiedTime: FileTime?,
        lastAccessTime: FileTime?,
        createTime: FileTime?
    ) {
        // Dropbox sets times only while a file is uploaded.
        throw UnsupportedOperationException()
    }

    companion object {
        private val NAME = DropboxFileSystemProvider.scheme

        val SUPPORTED_NAMES = setOf("basic", NAME)
    }
}
