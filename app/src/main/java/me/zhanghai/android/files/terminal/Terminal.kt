/*
 * Copyright (c) 2018 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.terminal

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.clipboardManager
import me.zhanghai.android.files.app.packageManager
import me.zhanghai.android.files.util.copyText
import me.zhanghai.android.files.util.showToast
import me.zhanghai.android.files.util.startActivitySafe

object Terminal {
    private const val TERMUX = "com.termux"

    fun open(path: String, context: Context) {
        // Terminal Emulator (and forks) can start in a folder directly.
        val termHere = packageManager
            .queryIntentActivities(Intent(Intent.ACTION_SEND).setType("*/*"), 0)
            .firstOrNull { it.activityInfo.name.endsWith(".TermHere") }?.activityInfo
        if (termHere != null) {
            val intent = Intent()
                .setComponent(ComponentName(termHere.packageName, termHere.name))
                .setAction(Intent.ACTION_SEND)
                .putExtra(Intent.EXTRA_STREAM, Uri.parse(path))
            context.startActivitySafe(intent)
            return
        }
        // Termux cannot be told a folder, so the command to go there is copied for pasting.
        val launch = packageManager.getLaunchIntentForPackage(TERMUX)
        if (launch != null) {
            clipboardManager.copyText("cd '" + path.replace("'", "'\\''") + "'", context)
            context.showToast(R.string.terminal_termux_paste)
            context.startActivitySafe(launch)
            return
        }
        context.showToast(R.string.terminal_not_found)
    }
}
