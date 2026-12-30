package me.zhanghai.android.files.viewer.image.edit

import java.io.IOException
import java.io.OutputStream
import java8.nio.file.Path
import java8.nio.file.StandardCopyOption
import java8.nio.file.StandardOpenOption
import me.zhanghai.android.files.provider.common.deleteIfExists
import me.zhanghai.android.files.provider.common.exists
import me.zhanghai.android.files.provider.common.moveTo
import me.zhanghai.android.files.provider.common.newInputStream
import me.zhanghai.android.files.provider.common.newOutputStream
import me.zhanghai.android.files.trash.Trash

// All of these read or write files, so not for the main thread.

private const val MAX_IMAGE_FILE_SIZE = 100 * 1024 * 1024

fun Path.readImageBytes(): ByteArray =
    newInputStream().use { input ->
        val output = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(256 * 1024)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) {
                break
            }
            output.write(buffer, 0, count)
            if (output.size() > MAX_IMAGE_FILE_SIZE) {
                throw IOException("The picture is too large: over 100 MB")
            }
        }
        output.toByteArray()
    }

/** A name next to this file that isn't taken yet, such as "photo_edit.jpg". */
fun Path.unusedSiblingName(suffix: String, extension: String): String {
    val name = fileName.toString()
    val base = name.substringBeforeLast('.').ifEmpty { name } + suffix
    var candidate = "$base.$extension"
    var number = 2
    while (resolveSibling(candidate).exists()) {
        candidate = "$base ($number).$extension"
        ++number
    }
    return candidate
}

/**
 * Writes a file completely under another name before giving it its name, so that a failure never
 * leaves a half written picture.
 *
 * @param replace whether an existing file may be replaced
 * @param useTrash whether the replaced file is kept in the trash
 */
fun writeImageSafely(target: Path, replace: Boolean, useTrash: Boolean,
    write: (OutputStream) -> Unit) {
    val temporary = target.resolveSibling(".saving-${System.nanoTime()}.tmp")
    var isWritten = false
    try {
        temporary.newOutputStream(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)
            .use(write)
        isWritten = true
    } finally {
        if (!isWritten) {
            try {
                temporary.deleteIfExists()
            } catch (e: IOException) {
                e.printStackTrace()
            }
        }
    }
    try {
        if (replace && useTrash && target.exists() && !Trash.move(target.toFile())) {
            throw IOException("Could not move the original to the trash")
        }
        if (replace) {
            temporary.moveTo(target, StandardCopyOption.REPLACE_EXISTING)
        } else {
            temporary.moveTo(target)
        }
    } catch (e: IOException) {
        // The new picture is the only copy if the old one is already gone, so keep it then.
        if (target.exists()) {
            temporary.deleteIfExists()
            throw e
        }
        throw IOException("The new picture was left as ${temporary.fileName}: ${e.message}", e)
    }
}
