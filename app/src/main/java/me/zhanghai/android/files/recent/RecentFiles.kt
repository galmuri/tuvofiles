package me.zhanghai.android.files.recent

import java.io.File

// Finding the files that were made or changed lately. Nothing here depends on Android.

enum class RecentCategory { ALL, PHOTO, MEDIA, DOCUMENT, DEVELOPMENT, ARCHIVE, APK }

class RecentFile(val file: File, val modified: Long, val size: Long) {
    val category: RecentCategory = categoryOf(file.name)
}

private val PHOTO = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif", "svg", "dng")
private val MEDIA = setOf(
    "mp4", "mkv", "avi", "mov", "wmv", "webm", "3gp", "ts", "m4v", "mp3", "m4a", "wav", "flac",
    "ogg", "aac", "amr", "opus"
)
private val DOCUMENT = setOf(
    "pdf", "hwp", "hwpx", "doc", "docx", "xls", "xlsx", "xlsm", "ppt", "pptx", "txt", "csv",
    "tsv", "md", "rtf", "odt", "ods", "log", "html", "htm", "xhtml"
)
private val DEVELOPMENT = setOf(
    "hex", "ihex", "srec", "s19", "s28", "s37", "mot", "bin", "gbl", "elf", "map", "c", "h",
    "cpp", "hpp", "py", "java", "kt", "js", "json", "xml", "ld", "ioc", "svd", "patch", "diff",
    "sh", "ini", "cfg", "yml", "yaml"
)
private val ARCHIVE = setOf("zip", "7z", "rar", "tar", "gz", "tgz", "bz2", "xz", "zst")

fun categoryOf(name: String): RecentCategory {
    val extension = name.substringAfterLast('.', "").lowercase()
    return when (extension) {
        "apk", "apks", "xapk", "aab" -> RecentCategory.APK
        in PHOTO -> RecentCategory.PHOTO
        in MEDIA -> RecentCategory.MEDIA
        in DOCUMENT -> RecentCategory.DOCUMENT
        in DEVELOPMENT -> RecentCategory.DEVELOPMENT
        in ARCHIVE -> RecentCategory.ARCHIVE
        else -> RecentCategory.ALL
    }
}

class RecentScan(val files: List<RecentFile>, val isCapped: Boolean, val scanned: Long)

/**
 * Walks through [root] and returns the files that have changed since [since], the newest first.
 * Hidden files and folders, and the folders of other apps, are left out.
 *
 * @param onProgress called now and then with the number of folders walked through
 */
fun findRecentFiles(
    root: File,
    since: Long,
    maxCount: Int = MAX_COUNT,
    checkCancelled: () -> Unit = {},
    onProgress: (Long) -> Unit = {}
): RecentScan {
    val found = ArrayList<RecentFile>()
    val stack = ArrayDeque<File>()
    stack.addLast(root)
    var folders = 0L
    var isCapped = false
    while (stack.isNotEmpty()) {
        checkCancelled()
        val directory = stack.removeLast()
        if (++folders % 200 == 0L) {
            onProgress(folders)
        }
        val children = directory.listFiles() ?: continue
        for (child in children) {
            val name = child.name
            if (name.startsWith('.')) {
                continue
            }
            if (child.isDirectory) {
                // The data of other apps can't be read anyway, and links may go around in circles.
                if (directory == root && name == "Android") {
                    continue
                }
                if (isLink(child)) {
                    continue
                }
                stack.addLast(child)
            } else {
                val modified = child.lastModified()
                if (modified >= since && child.isFile) {
                    if (found.size >= maxCount * 2) {
                        // Keeps memory low on a phone with an unusual number of changes.
                        found.sortByDescending { it.modified }
                        while (found.size > maxCount) {
                            found.removeAt(found.size - 1)
                        }
                        isCapped = true
                    }
                    found.add(RecentFile(child, modified, child.length()))
                }
            }
        }
    }
    found.sortByDescending { it.modified }
    if (found.size > maxCount) {
        isCapped = true
        while (found.size > maxCount) {
            found.removeAt(found.size - 1)
        }
    }
    return RecentScan(found, isCapped, folders)
}

private fun isLink(directory: File): Boolean =
    try {
        directory.canonicalPath != File(directory.parentFile?.canonicalPath, directory.name).path
    } catch (e: java.io.IOException) {
        true
    }

const val MAX_COUNT = 3000
