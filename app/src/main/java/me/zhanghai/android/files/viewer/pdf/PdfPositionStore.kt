package me.zhanghai.android.files.viewer.pdf

import android.content.Context
import androidx.core.content.edit

/** Remembers the page a document was left on, also after the app has been closed. */
class PdfPositionStore(context: Context) {
    private val preferences =
        context.applicationContext.getSharedPreferences("pdf_positions", Context.MODE_PRIVATE)

    /** Returns the remembered page, or 1. */
    fun load(key: String): Int =
        preferences.getString(key, null)?.substringBefore(SEPARATOR)?.toIntOrNull() ?: 1

    fun save(key: String, page: Int) {
        if (page <= 1) {
            preferences.edit { remove(key) }
            return
        }
        val excess = preferences.all
            .filterKeys { it != key }
            .entries
            .sortedByDescending {
                (it.value as? String)?.substringAfter(SEPARATOR)?.toLongOrNull() ?: 0
            }
            .drop(MAX_ENTRIES - 1)
            .map { it.key }
        preferences.edit {
            excess.forEach { remove(it) }
            putString(key, "$page$SEPARATOR${System.currentTimeMillis()}")
        }
    }

    private val viewPreferences =
        context.applicationContext.getSharedPreferences("pdf_viewstate", Context.MODE_PRIVATE)

    /** How a document was shown when it was left: which page, how far zoomed, and where. */
    class View(val page: Int, val scale: Float, val left: Float, val top: Float)

    fun loadView(key: String): View? {
        val parts = viewPreferences.getString(key, null)?.split(SEPARATOR) ?: return null
        if (parts.size < 4) {
            return null
        }
        return View(
            parts[0].toIntOrNull() ?: return null, parts[1].toFloatOrNull() ?: return null,
            parts[2].toFloatOrNull() ?: return null, parts[3].toFloatOrNull() ?: return null
        )
    }

    /** [View.scale] is 0 when the pages fill the width of the screen. */
    fun saveView(key: String, view: View) {
        if (view.page <= 1 && view.scale <= 0f) {
            viewPreferences.edit { remove(key) }
            return
        }
        val excess = viewPreferences.all
            .filterKeys { it != key }
            .entries
            .sortedByDescending {
                (it.value as? String)?.split(SEPARATOR)?.getOrNull(4)?.toLongOrNull() ?: 0
            }
            .drop(MAX_ENTRIES - 1)
            .map { it.key }
        viewPreferences.edit {
            excess.forEach { remove(it) }
            putString(
                key,
                listOf(view.page, view.scale, view.left, view.top, System.currentTimeMillis())
                    .joinToString(SEPARATOR.toString())
            )
        }
    }

    companion object {
        private const val SEPARATOR = ':'
        private const val MAX_ENTRIES = 200
    }
}
