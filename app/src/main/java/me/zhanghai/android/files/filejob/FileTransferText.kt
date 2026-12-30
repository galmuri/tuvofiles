package me.zhanghai.android.files.filejob

import android.content.Context
import me.zhanghai.android.files.R
import me.zhanghai.android.files.file.asFileSize

fun FileTransfer.formatSizes(context: Context): String =
    context.getString(
        R.string.transfer_sizes_format,
        doneBytes.asFileSize().formatHumanReadable(context),
        totalBytes.asFileSize().formatHumanReadable(context)
    )

fun FileTransfer.formatSpeed(context: Context): String {
    val speed = bytesPerSecond ?: return context.getString(R.string.transfer_speed_unknown)
    return context.getString(
        R.string.transfer_speed_format, speed.asFileSize().formatHumanReadable(context)
    )
}

fun FileTransfer.formatRemaining(context: Context): String {
    val seconds = remainingSeconds ?: return context.getString(R.string.transfer_remaining_unknown)
    return when {
        seconds >= 3600 -> context.getString(
            R.string.transfer_remaining_hours_format, seconds / 3600, seconds / 60 % 60
        )
        seconds >= 60 -> context.getString(
            R.string.transfer_remaining_minutes_format, seconds / 60, seconds % 60
        )
        else -> context.getString(R.string.transfer_remaining_seconds_format, seconds)
    }
}
