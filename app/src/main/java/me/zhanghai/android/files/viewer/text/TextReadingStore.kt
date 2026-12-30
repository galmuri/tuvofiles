package me.zhanghai.android.files.viewer.text

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** One bookmark of a text file. */
data class TextBookmark(val offset: Int, val snippet: String, val timeMillis: Long)

/**
 * Remembers where the user stopped reading each text file, and the bookmarks they added.
 * The last position is automatic; bookmarks are explicit and kept separately.
 */
class TextReadingStore(context: Context) {
    private val preferences =
        context.applicationContext.getSharedPreferences("text_reading", Context.MODE_PRIVATE)

    fun getPosition(fileKey: String): Int = preferences.getInt(KEY_POSITION + fileKey.hashCode(), 0)

    fun setPosition(fileKey: String, offset: Int) {
        preferences.edit().putInt(KEY_POSITION + fileKey.hashCode(), offset).apply()
    }

    fun getBookmarks(fileKey: String): List<TextBookmark> {
        val json = preferences.getString(KEY_BOOKMARKS + fileKey.hashCode(), null)
            ?: return emptyList()
        return try {
            val array = JSONArray(json)
            (0 until array.length()).map {
                val item = array.getJSONObject(it)
                TextBookmark(item.getInt("o"), item.optString("s"), item.optLong("t"))
            }.sortedBy { it.offset }
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun addBookmark(fileKey: String, bookmark: TextBookmark) {
        // Replace the one at (almost) the same place so that repeated taps don't pile up.
        val list = getBookmarks(fileKey).filter { kotlin.math.abs(it.offset - bookmark.offset) > 20 }
        save(fileKey, list + bookmark)
    }

    fun removeBookmark(fileKey: String, bookmark: TextBookmark) {
        save(fileKey, getBookmarks(fileKey).filter { it.offset != bookmark.offset })
    }

    private fun save(fileKey: String, list: List<TextBookmark>) {
        val array = JSONArray()
        for (item in list) {
            array.put(
                JSONObject().put("o", item.offset).put("s", item.snippet).put("t", item.timeMillis)
            )
        }
        preferences.edit().putString(KEY_BOOKMARKS + fileKey.hashCode(), array.toString()).apply()
    }

    companion object {
        private const val KEY_POSITION = "position_"
        private const val KEY_BOOKMARKS = "bookmarks_"
    }
}
