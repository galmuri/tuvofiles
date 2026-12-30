package me.zhanghai.android.files.provider.gdrive

import java8.nio.file.Path

fun Authority.createGoogleDriveRootPath(): Path =
    GoogleDriveFileSystemProvider.getOrNewFileSystem(this).rootDirectory
