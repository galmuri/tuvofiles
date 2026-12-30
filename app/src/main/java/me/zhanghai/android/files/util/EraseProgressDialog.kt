package me.zhanghai.android.files.util

import android.content.Context
import android.os.SystemClock
import android.text.format.Formatter
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.LinearProgressIndicator
import me.zhanghai.android.files.R

/** A dialog with a progress bar, the amount done, the speed and the time left. */
class EraseProgressDialog(
    private val context: Context,
    title: Int,
    onStop: () -> Unit
) {
    private val startTime = SystemClock.elapsedRealtime()
    private var lastUpdate = 0L

    private val textView = TextView(context).apply {
        gravity = Gravity.START
        setPadding(0, dp(12), 0, 0)
    }
    private val bar = LinearProgressIndicator(context).apply { max = 100 }
    private val dialog = MaterialAlertDialogBuilder(context)
        .setTitle(title)
        .setView(
            LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(24), dp(8), dp(24), 0)
                addView(bar)
                addView(textView)
            }
        )
        .setCancelable(false)
        .setNegativeButton(R.string.wipe_stop) { _, _ -> onStop() }
        .create()

    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()

    fun show() {
        textView.text = context.getString(R.string.erase_preparing)
        dialog.show()
    }

    /** Safe to call from any thread, and often; it redraws about twice a second. */
    fun update(done: Long, total: Long) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastUpdate < 500 && done < total) {
            return
        }
        lastUpdate = now
        val percent = if (total > 0) (done * 100 / total).toInt().coerceIn(0, 100) else 100
        val elapsed = (now - startTime).coerceAtLeast(1)
        val speed = done * 1000 / elapsed
        val remainingSeconds = if (speed > 0) ((total - done) / speed).coerceAtLeast(0) else -1
        val text = context.getString(
            R.string.erase_progress, percent, Formatter.formatFileSize(context, done),
            Formatter.formatFileSize(context, total), Formatter.formatFileSize(context, speed),
            eta(remainingSeconds)
        )
        textView.post {
            bar.setProgressCompat(percent, true)
            textView.text = text
        }
    }

    private fun eta(seconds: Long): String = when {
        seconds < 0 -> context.getString(R.string.erase_eta_unknown)
        seconds < 60 -> context.getString(R.string.erase_eta_seconds, seconds.toInt())
        seconds < 3600 -> context.getString(R.string.erase_eta_minutes, (seconds / 60).toInt())
        else -> context.getString(
            R.string.erase_eta_hours, (seconds / 3600).toInt(), (seconds % 3600 / 60).toInt()
        )
    }

    fun dismiss() {
        try {
            dialog.dismiss()
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }
}
