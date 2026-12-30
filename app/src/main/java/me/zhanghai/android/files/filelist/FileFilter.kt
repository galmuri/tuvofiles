package me.zhanghai.android.files.filelist

import androidx.annotation.StringRes
import me.zhanghai.android.files.R
import me.zhanghai.android.files.file.FileItem

// The filter chips above the file list: kinds of files that are in the folder, and the most common
// extensions. Nothing here depends on the views.

/** The order is the order of the chips: kinds that are alike are next to each other. */
enum class FileFilterCategory(@StringRes val labelRes: Int, val extensions: Set<String>) {
    DOCUMENT(
        R.string.file_filter_document,
        setOf(
            "pdf", "hwp", "hwpx", "doc", "docx", "xls", "xlsx", "xlsm", "ppt", "pptx", "rtf",
            "odt", "ods", "odp", "txt", "md", "html", "htm", "xhtml"
        )
    ),
    PHOTO(
        R.string.file_filter_photo,
        setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif", "svg", "dng")
    ),
    MEDIA(
        R.string.file_filter_media,
        setOf(
            "mp4", "mkv", "avi", "mov", "wmv", "webm", "3gp", "m4v", "mp3", "m4a", "wav", "flac",
            "ogg", "aac", "amr", "opus"
        )
    ),
    ARCHIVE(
        R.string.file_filter_archive,
        setOf(
            "zip", "7z", "rar", "tar", "gz", "tgz", "bz2", "xz", "zst", "apk", "apks", "xapk",
            "aab"
        )
    ),
    DEVELOPMENT(
        R.string.file_filter_development,
        setOf(
            "c", "h", "cpp", "hpp", "cc", "cxx", "s", "asm", "py", "java", "kt", "js", "ts", "sh",
            "ld", "mk", "cmake", "gradle", "xml", "yml", "yaml", "ini", "cfg", "ioc", "svd",
            "patch", "diff", "hex", "ihex", "ihx", "srec", "s19", "s28", "s37", "mot", "sre",
            "bin", "gbl", "elf", "axf", "map", "uf2", "dfu", "log", "csv", "tsv", "json"
        )
    );

    val key: String
        get() = "c:$name"
}

private val extensionToCategory: Map<String, FileFilterCategory> =
    FileFilterCategory.entries.flatMap { category -> category.extensions.map { it to category } }
        .toMap()

fun filterCategoryOf(extension: String): FileFilterCategory? = extensionToCategory[extension]

fun filterExtensionKey(extension: String): String = "e:$extension"

/** The extension in lower case, or an empty string. */
val FileItem.filterExtension: String
    get() = if (attributes.isDirectory) "" else name.fileExtensionOrEmpty().lowercase()

/** What the chips are made from: the files of a folder (not the folders). */
class FileFilterSummary(files: List<FileItem>) {
    val fileCount: Int
    val categoryCounts: Map<FileFilterCategory, Int>
    val extensionCounts: Map<String, Int>
    val categoryExtensions: Map<FileFilterCategory, Set<String>>
    /** The keys of all the chips that could be made, to drop a selection that no file has. */
    val keys: Set<String>

    init {
        var count = 0
        val categories = mutableMapOf<FileFilterCategory, Int>()
        val extensions = mutableMapOf<String, Int>()
        val inCategory = mutableMapOf<FileFilterCategory, MutableSet<String>>()
        for (file in files) {
            if (file.attributes.isDirectory) {
                continue
            }
            count++
            val extension = file.filterExtension
            if (extension.isEmpty()) {
                continue
            }
            extensions[extension] = (extensions[extension] ?: 0) + 1
            val category = filterCategoryOf(extension) ?: continue
            categories[category] = (categories[category] ?: 0) + 1
            inCategory.getOrPut(category) { mutableSetOf() }.add(extension)
        }
        fileCount = count
        categoryCounts = categories
        extensionCounts = extensions
        categoryExtensions = inCategory
        keys = categories.keys.map { it.key }.toSet() + extensions.keys.map { filterExtensionKey(it) }
    }
}

/** One chip. A null [key] is the chip for all the files. */
data class FilterChipSpec(val key: String?, val label: String, val isChecked: Boolean)

private const val MAX_EXTENSION_CHIPS = 5

fun buildFilterChips(
    summary: FileFilterSummary,
    selected: Set<String>,
    allLabel: String,
    categoryLabel: (FileFilterCategory) -> String
): List<FilterChipSpec> {
    val chips = mutableListOf<FilterChipSpec>()
    chips += FilterChipSpec(null, "$allLabel ${summary.fileCount}", selected.isEmpty())
    for (category in FileFilterCategory.entries) {
        val count = summary.categoryCounts[category] ?: continue
        chips += FilterChipSpec(
            category.key, "${categoryLabel(category)} $count", category.key in selected
        )
    }
    // An extension chip is left out when the chip of its category would show the same files.
    val extensionChips = summary.extensionCounts.entries
        .filter { (extension, count) ->
            val category = filterCategoryOf(extension)
            val sameAsCategory = category != null &&
                summary.categoryExtensions[category]?.size == 1
            (count >= 2 && !sameAsCategory) || filterExtensionKey(extension) in selected
        }
        .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
    var shown = 0
    for ((extension, count) in extensionChips) {
        val key = filterExtensionKey(extension)
        if (key !in selected && shown >= MAX_EXTENSION_CHIPS) {
            continue
        }
        if (key !in selected) {
            shown++
        }
        chips += FilterChipSpec(key, ".$extension $count", key in selected)
    }
    return chips
}

/** Folders always stay; a file stays when it has any of the selected keys. */
fun FileItem.matchesFilter(selected: Set<String>): Boolean {
    if (selected.isEmpty() || attributes.isDirectory) {
        return true
    }
    val extension = filterExtension
    if (extension.isEmpty()) {
        return false
    }
    if (filterExtensionKey(extension) in selected) {
        return true
    }
    val category = filterCategoryOf(extension)
    return category != null && category.key in selected
}
