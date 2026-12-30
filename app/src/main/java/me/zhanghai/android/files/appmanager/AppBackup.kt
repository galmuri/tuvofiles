package me.zhanghai.android.files.appmanager

import java.io.File
import java.io.IOException

// Copying the files of an installed app. Nothing here depends on Android.

/** The name of a file for an app, without what a file name may not hold. */
fun safeFileName(text: String): String =
    text.map { if (it.isLetterOrDigit() || it in " ._-()") it else '_' }
        .joinToString("")
        .trim()
        .trim('.')
        .ifEmpty { "app" }
        .take(80)

/** A file or folder name in [directory] that isn't used yet. */
fun freeName(directory: File, name: String): File {
    var target = File(directory, name)
    var number = 1
    val stem = name.substringBeforeLast('.', name)
    val suffix = if ('.' in name) "." + name.substringAfterLast('.') else ""
    while (target.exists()) {
        target = File(directory, "$stem ($number)$suffix")
        ++number
    }
    return target
}

/**
 * Copies the APK of an app to [directory]. An app of several files, as from an app bundle, goes to
 * a folder of its own. Returns what was written.
 */
fun backupApk(
    paths: List<String>,
    directory: File,
    baseName: String,
    checkCancelled: () -> Unit = {}
): File {
    if (paths.isEmpty()) {
        throw IOException("No file")
    }
    if (!directory.isDirectory && !directory.mkdirs()) {
        throw IOException("Can't make ${directory.path}")
    }
    val target = if (paths.size == 1) {
        freeName(directory, "$baseName.apk")
    } else {
        freeName(directory, baseName)
    }
    val folder = if (paths.size == 1) target.parentFile!! else target
    if (paths.size > 1 && !target.mkdirs()) {
        throw IOException("Can't make ${target.path}")
    }
    var isDone = false
    try {
        for (path in paths) {
            val source = File(path)
            val destination = if (paths.size == 1) target else File(folder, source.name)
            val temporary = File(destination.path + ".part")
            source.inputStream().use { input ->
                temporary.outputStream().use { output ->
                    val buffer = ByteArray(256 * 1024)
                    while (true) {
                        checkCancelled()
                        val count = input.read(buffer)
                        if (count < 0) {
                            break
                        }
                        output.write(buffer, 0, count)
                    }
                }
            }
            if (!temporary.renameTo(destination)) {
                temporary.delete()
                throw IOException("Can't write ${destination.path}")
            }
        }
        isDone = true
    } finally {
        if (!isDone) {
            // What was copied so far isn't a whole app.
            if (paths.size > 1) {
                target.deleteRecursively()
            } else {
                target.delete()
                File(target.path + ".part").delete()
            }
        }
    }
    return target
}
