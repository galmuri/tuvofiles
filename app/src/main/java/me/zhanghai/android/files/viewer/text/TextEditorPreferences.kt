package me.zhanghai.android.files.viewer.text

import android.content.Context

/** View options of the text editor. */
class TextEditorPreferences(context: Context) {
    private val preferences =
        context.applicationContext.getSharedPreferences("text_editor", Context.MODE_PRIVATE)

    var textSizeSp: Int
        get() = preferences.getInt(KEY_TEXT_SIZE, DEFAULT_TEXT_SIZE_SP)
        set(value) {
            val size = value.coerceIn(MIN_TEXT_SIZE_SP, MAX_TEXT_SIZE_SP)
            preferences.edit().putInt(KEY_TEXT_SIZE, size).apply()
        }

    var isWordWrap: Boolean
        get() = preferences.getBoolean(KEY_WORD_WRAP, true)
        set(value) {
            preferences.edit().putBoolean(KEY_WORD_WRAP, value).apply()
        }

    /** Whether broken lines are shown joined. The files themselves are not changed by this. */
    var isJoinLines: Boolean
        get() = preferences.getBoolean(KEY_JOIN_LINES, false)
        set(value) {
            preferences.edit().putBoolean(KEY_JOIN_LINES, value).apply()
        }

    var isKeepScreenOn: Boolean
        get() = preferences.getBoolean(KEY_KEEP_SCREEN_ON, false)
        set(value) {
            preferences.edit().putBoolean(KEY_KEEP_SCREEN_ON, value).apply()
        }

    var isFullScreen: Boolean
        get() = preferences.getBoolean(KEY_FULL_SCREEN, false)
        set(value) {
            preferences.edit().putBoolean(KEY_FULL_SCREEN, value).apply()
        }

    var isLineNumber: Boolean
        get() = preferences.getBoolean(KEY_LINE_NUMBER, false)
        set(value) {
            preferences.edit().putBoolean(KEY_LINE_NUMBER, value).apply()
        }

    var isMonospace: Boolean
        get() = preferences.getBoolean(KEY_MONOSPACE, false)
        set(value) {
            preferences.edit().putBoolean(KEY_MONOSPACE, value).apply()
        }

    companion object {
        private const val KEY_TEXT_SIZE = "text_size"
        private const val KEY_WORD_WRAP = "word_wrap"
        private const val KEY_MONOSPACE = "monospace"
        private const val KEY_KEEP_SCREEN_ON = "keep_screen_on"
        private const val KEY_FULL_SCREEN = "full_screen"
        private const val KEY_LINE_NUMBER = "line_number"
        private const val KEY_JOIN_LINES = "join_lines"

        private const val DEFAULT_TEXT_SIZE_SP = 18
        const val MIN_TEXT_SIZE_SP = 12
        const val MAX_TEXT_SIZE_SP = 36
        const val TEXT_SIZE_STEP_SP = 2
    }
}
