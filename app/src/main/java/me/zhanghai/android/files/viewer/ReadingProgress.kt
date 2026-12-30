package me.zhanghai.android.files.viewer

import android.content.Context
import java8.nio.file.Path

/**
 * How far the user has read a text file or an EPUB book, as written by their viewers, so that the
 * file list can show it.
 */
object ReadingProgress {
    private const val KEY = "progress_"

    private fun key(path: Path): String = KEY + path.toUri().toString().hashCode()

    fun canHave(fileName: String): Boolean =
        fileName.endsWith(".txt", true) || fileName.endsWith(".epub", true) ||
            fileName.endsWith(".pdf", true) || isHtml(fileName)

    private fun isHtml(fileName: String): Boolean =
        fileName.endsWith(".html", true) || fileName.endsWith(".htm", true) ||
            fileName.endsWith(".xhtml", true)

    /** The percentage read (1 to 100), or null when the file has not been opened or just started. */
    fun percent(context: Context, path: Path, fileName: String): Int? {
        val preferencesName = when {
            fileName.endsWith(".epub", true) -> "epub_viewer"
            fileName.endsWith(".txt", true) -> "text_reading"
            fileName.endsWith(".pdf", true) -> "pdf_progress"
            isHtml(fileName) -> "html_reading"
            else -> return null
        }
        val fraction = context.applicationContext
            .getSharedPreferences(preferencesName, Context.MODE_PRIVATE)
            .getFloat(key(path), -1f)
        if (fraction <= 0f) {
            return null
        }
        return Math.round(fraction * 100).coerceIn(1, 100)
    }

    fun save(context: Context, preferencesName: String, path: Path, fraction: Float) {
        if (!ReadingHistory.mayRemember(context, path)) {
            return
        }
        context.applicationContext.getSharedPreferences(preferencesName, Context.MODE_PRIVATE)
            .edit().putFloat(key(path), fraction.coerceIn(0f, 1f)).apply()
    }
}
