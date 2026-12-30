package me.zhanghai.android.files.remote

import android.content.Context
import android.content.DialogInterface
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.widget.CheckBox
import android.widget.FrameLayout
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlin.math.roundToInt
import me.zhanghai.android.files.R

/**
 * Asks about deleting from a server, where nothing can be brought back. The button to delete only
 * works after the user has ticked that they know this.
 */
fun createRemoteDeleteDialog(
    context: Context,
    theme: Int,
    keys: Set<String>,
    message: CharSequence,
    onDelete: () -> Unit
): AlertDialog {
    val builder = MaterialAlertDialogBuilder(context, theme)
    val serverNames = keys.joinToString(", ") { RemoteGuard.getServerName(context, it) }
    val text = SpannableStringBuilder()
        .append(context.getString(R.string.remote_delete_server_format, serverNames))
        .append("\n\n")
        .append(message)
        .append("\n\n")
    val warningStart = text.length
    text.append(context.getString(R.string.remote_delete_warning))
    val warningColor = ContextCompat.getColor(builder.context, R.color.remote_delete_warning)
    for (span in listOf(ForegroundColorSpan(warningColor), StyleSpan(Typeface.BOLD))) {
        text.setSpan(span, warningStart, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
    val checkBox = CheckBox(builder.context).apply {
        setText(R.string.remote_delete_acknowledge)
        textSize = 17f
    }
    val padding = (20 * context.resources.displayMetrics.density).roundToInt()
    val layout = FrameLayout(builder.context).apply {
        setPadding(padding, 0, padding, 0)
        addView(checkBox)
    }
    val dialog = builder
        .setTitle(R.string.remote_delete_title)
        .setMessage(text)
        .setView(layout)
        .setPositiveButton(R.string.remote_delete_button) { _, _ -> onDelete() }
        .setNegativeButton(android.R.string.cancel, null)
        .create()
    dialog.setOnShowListener {
        val button = dialog.getButton(DialogInterface.BUTTON_POSITIVE)
        button.isEnabled = checkBox.isChecked
        checkBox.setOnCheckedChangeListener { _, isChecked -> button.isEnabled = isChecked }
    }
    return dialog
}
