package me.zhanghai.android.files.viewer

import android.content.res.ColorStateList
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import me.zhanghai.android.files.R

/**
 * Shows "*" in the toolbar while there are unsaved changes, and nothing otherwise, as
 * the name of the file is not shown.
 */
fun AppCompatActivity.showModifiedMark(isModified: Boolean) {
    val actionBar = supportActionBar ?: return
    if (isModified) {
        // In the same colour as the save button.
        actionBar.title = SpannableString(getString(R.string.viewer_modified_mark)).apply {
            setSpan(
                ForegroundColorSpan(MODIFIED_COLOR), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }
    }
    actionBar.setDisplayShowTitleEnabled(isModified)
}

/** Makes a save button stand out while there are unsaved changes. */
fun TextView.showModifiedColor(isModified: Boolean) {
    val normalColors = tag as? ColorStateList ?: textColors.also { tag = it }
    setTextColor(if (isModified) ColorStateList.valueOf(MODIFIED_COLOR) else normalColors)
}

private const val MODIFIED_COLOR = 0xFFFF8F00.toInt()
