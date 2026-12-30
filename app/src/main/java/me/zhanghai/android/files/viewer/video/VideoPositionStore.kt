package me.zhanghai.android.files.viewer.video

import android.content.Context
import androidx.core.content.edit

/** Remembers where videos were left, also after the app has been closed. */
class VideoPositionStore(context: Context) {
    private val preferences =
        context.applicationContext.getSharedPreferences("video_positions", Context.MODE_PRIVATE)

    /** Returns the remembered position, or 0. */
    fun load(key: String): Long =
        preferences.getString(key, null)?.substringBefore(SEPARATOR)?.toLongOrNull() ?: 0

    fun save(key: String, position: Long, length: Long) {
        if (!VideoResume.isWorthKeeping(position, length)) {
            remove(key)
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
            putString(key, "$position$SEPARATOR${System.currentTimeMillis()}")
        }
    }

    fun remove(key: String) {
        preferences.edit { remove(key) }
    }

    companion object {
        private const val SEPARATOR = ':'
        private const val MAX_ENTRIES = 200
    }
}
