package me.zhanghai.android.files.provider.dropbox

import java8.nio.file.Path

fun Authority.createDropboxRootPath(): Path =
    DropboxFileSystemProvider.getOrNewFileSystem(this).rootDirectory
