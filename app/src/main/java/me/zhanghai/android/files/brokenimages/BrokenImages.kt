package me.zhanghai.android.files.brokenimages

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

// Finding the pictures that can't be opened. Nothing here depends on Android; the part that needs
// the decoders of the phone is passed in.

enum class BrokenReason { EMPTY, NOT_IMAGE, INCOMPLETE, UNREADABLE }

class BrokenImage(val file: File, val reason: BrokenReason, val size: Long, val modified: Long)

val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif")

enum class ImageKind { JPEG, PNG, GIF, WEBP, BMP, HEIF }

fun isImageName(name: String): Boolean =
    name.substringAfterLast('.', "").lowercase() in IMAGE_EXTENSIONS

private fun startsWith(bytes: ByteArray, count: Int, offset: Int, vararg expected: Int): Boolean {
    if (offset + expected.size > count) {
        return false
    }
    return expected.indices.all { bytes[offset + it].toInt() and 0xFF == expected[it] }
}

/** The kind of picture the first bytes belong to, whatever the name says. */
fun sniffImage(head: ByteArray, count: Int = head.size): ImageKind? =
    when {
        startsWith(head, count, 0, 0xFF, 0xD8, 0xFF) -> ImageKind.JPEG
        startsWith(head, count, 0, 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) -> ImageKind.PNG
        startsWith(head, count, 0, 'G'.code, 'I'.code, 'F'.code, '8'.code) -> ImageKind.GIF
        startsWith(head, count, 0, 'R'.code, 'I'.code, 'F'.code, 'F'.code) &&
            startsWith(head, count, 8, 'W'.code, 'E'.code, 'B'.code, 'P'.code) -> ImageKind.WEBP
        startsWith(head, count, 0, 'B'.code, 'M'.code) -> ImageKind.BMP
        startsWith(head, count, 4, 'f'.code, 't'.code, 'y'.code, 'p'.code) -> ImageKind.HEIF
        else -> null
    }

private fun littleEndian(bytes: ByteArray, offset: Int): Long {
    var value = 0L
    for (i in 3 downTo 0) {
        value = value shl 8 or (bytes[offset + i].toLong() and 0xFF)
    }
    return value
}

private fun contains(bytes: ByteArray, count: Int, text: String): Boolean {
    val wanted = text.toByteArray(Charsets.US_ASCII)
    for (start in 0..count - wanted.size) {
        if (wanted.indices.all { bytes[start + it] == wanted[it] }) {
            return true
        }
    }
    return false
}

/**
 * Tells why a picture can't be opened, or null when it can.
 *
 * The first and last bytes are looked at always, which is quick. With [deep] the picture is also
 * decoded by [decode], which finds damage in the middle too.
 */
fun checkImage(file: File, deep: Boolean, decode: (File) -> Boolean): BrokenReason? {
    val length = file.length()
    if (length == 0L) {
        return BrokenReason.EMPTY
    }
    var kind: ImageKind? = null
    var early: BrokenReason? = null
    try {
        RandomAccessFile(file, "r").use { access ->
            val head = ByteArray(minOf(16L, length).toInt())
            access.readFully(head)
            val sniffed = sniffImage(head)
            if (sniffed == null) {
                early = BrokenReason.NOT_IMAGE
                return@use
            }
            kind = sniffed
            val tail = ByteArray(minOf(64L, length).toInt())
            access.seek(length - tail.size)
            access.readFully(tail)
            val isIncomplete = when (sniffed) {
                ImageKind.PNG -> !contains(tail, tail.size, "IEND")
                // The trailer of a GIF may be followed by zeros.
                ImageKind.GIF -> tail.none { it.toInt() == 0x3B }
                ImageKind.WEBP -> head.size < 8 || littleEndian(head, 4) + 8 > length
                ImageKind.BMP -> head.size >= 6 && littleEndian(head, 2) > length
                // A JPEG may be followed by other data, such as the video of a motion photo, so the
                // end is not looked at; decoding tells.
                ImageKind.JPEG, ImageKind.HEIF -> false
            }
            if (isIncomplete) {
                early = BrokenReason.INCOMPLETE
            }
        }
    } catch (e: IOException) {
        return BrokenReason.UNREADABLE
    }
    early?.let { return it }
    if (deep && kind != ImageKind.HEIF && !decode(file)) {
        return BrokenReason.UNREADABLE
    }
    return null
}

/** Whether a JPEG has its end marker near the end; for phones whose decoder does not tell. */
fun jpegEndsProperly(file: File): Boolean =
    try {
        RandomAccessFile(file, "r").use { access ->
            val length = access.length()
            val tail = ByteArray(minOf(64L, length).toInt())
            access.seek(length - tail.size)
            access.readFully(tail)
            (0 until tail.size - 1).any {
                tail[it].toInt() and 0xFF == 0xFF && tail[it + 1].toInt() and 0xFF == 0xD9
            }
        }
    } catch (e: IOException) {
        false
    }

/** Lists the pictures under [root]. Hidden folders and the folders of other apps are left out. */
fun findImages(
    root: File,
    checkCancelled: () -> Unit = {},
    onProgress: (Int) -> Unit = {}
): List<File> {
    val found = ArrayList<File>()
    val stack = ArrayDeque<File>()
    stack.addLast(root)
    while (stack.isNotEmpty()) {
        checkCancelled()
        val directory = stack.removeLast()
        val children = directory.listFiles() ?: continue
        for (child in children) {
            val name = child.name
            if (name.startsWith('.')) {
                continue
            }
            if (child.isDirectory) {
                if (name == "Android" && directory == root) {
                    continue
                }
                if (isLink(child)) {
                    continue
                }
                stack.addLast(child)
            } else if (isImageName(name) && child.isFile) {
                found.add(child)
                if (found.size % 200 == 0) {
                    onProgress(found.size)
                }
            }
        }
    }
    return found
}

private fun isLink(directory: File): Boolean =
    try {
        directory.canonicalPath != File(directory.parentFile?.canonicalPath, directory.name).path
    } catch (e: IOException) {
        true
    }
