package me.zhanghai.android.files.tabs

import android.content.Context
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Remembers the open folder tabs so that they come back after the app is closed. */
object TabStore {
    private const val PREFERENCES_NAME = "tabs"
    private const val KEY_TABS = "tabs"
    private const val KEY_CURRENT = "current"
    private const val KEY_PATH = "path"
    private const val KEY_TITLE = "title"
    private const val KEY_PINNED = "pinned"

    class SavedTab(val pathUri: String, val title: String, val isPinned: Boolean = false)

    /** [currentIndex] counts the home tab as 0. */
    class State(val folderTabs: List<SavedTab>, val currentIndex: Int)

    private fun getPreferences(context: Context) =
        context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    fun load(context: Context): State? {
        val preferences = getPreferences(context)
        val text = preferences.getString(KEY_TABS, null) ?: return null
        return try {
            val array = JSONArray(text)
            val folderTabs = (0 until array.length()).map {
                val item = array.getJSONObject(it)
                SavedTab(
                    item.getString(KEY_PATH), item.getString(KEY_TITLE),
                    item.optBoolean(KEY_PINNED, false)
                )
            }
            State(folderTabs, preferences.getInt(KEY_CURRENT, 0))
        } catch (e: JSONException) {
            e.printStackTrace()
            null
        }
    }

    fun save(context: Context, tabs: List<TabSpec>, currentIndex: Int) {
        val array = JSONArray()
        for (tab in tabs) {
            val pathUri = tab.pathUri ?: continue
            array.put(
                JSONObject().put(KEY_PATH, pathUri).put(KEY_TITLE, tab.title)
                    .put(KEY_PINNED, tab.isPinned)
            )
        }
        getPreferences(context).edit {
            putString(KEY_TABS, array.toString())
            putInt(KEY_CURRENT, currentIndex)
        }
    }

    fun clear(context: Context) {
        getPreferences(context).edit { clear() }
    }
}
