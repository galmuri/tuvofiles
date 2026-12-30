package me.zhanghai.android.files.settings

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.defaultSharedPreferences
import me.zhanghai.android.files.compat.PreferenceManagerCompat
import me.zhanghai.android.files.theme.background.BackgroundImage

/** Puts the settings back to their defaults, keeping what the user has added. */
object SettingsReset {
    private val OTHER_PREFERENCES_NAMES =
        listOf("text_editor", "dev_tools", "image_edit", "video_positions", "remote_guard",
            "pdf_viewer", "pdf_positions")

    fun reset(context: Context) {
        val keptKeys = setOf(
            context.getString(R.string.pref_key_storages),
            context.getString(R.string.pref_key_bookmark_directories),
            context.getString(R.string.pref_key_standard_directory_settings),
            // Used to upgrade old settings, not a setting by itself.
            "key_version_code"
        )
        removeAllExcept(defaultSharedPreferences, keptKeys)
        // View and sort options of individual folders.
        val pathPreferencesName =
            "${PreferenceManagerCompat.getDefaultSharedPreferencesName(context)}_path"
        removeAllExcept(
            context.getSharedPreferences(
                pathPreferencesName, PreferenceManagerCompat.defaultSharedPreferencesMode
            ), emptySet()
        )
        // Options of the notepad, the developer tools and the picture editor, and the places
        // where videos were left. Open tabs are kept.
        for (name in OTHER_PREFERENCES_NAMES) {
            removeAllExcept(context.getSharedPreferences(name, Context.MODE_PRIVATE), emptySet())
        }
        BackgroundImage.remove(context)
    }

    // Keys are removed one by one so that every change listener is told which setting changed.
    private fun removeAllExcept(preferences: SharedPreferences, keptKeys: Set<String>) {
        val keys = preferences.all.keys - keptKeys
        preferences.edit { keys.forEach { remove(it) } }
    }
}
