package me.zhanghai.android.files.remote

import java8.nio.file.FileSystemException

class RemoteLockedException(
    file: String,
    reason: String,
    /** True when it is looking at the server that needs the unlock, not changing it. */
    val isRead: Boolean = false,
    val serverKey: String? = null
) : FileSystemException(file, null, reason) {
    // Errors are shown to the user as they are.
    override fun toString(): String = "$reason\n$file"
}
