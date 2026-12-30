/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer

import android.content.Context
import androidx.appcompat.app.AlertDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/** A dialog of a viewer, which is dark while the viewer around it is. */
class ViewerDialogBuilder(context: Context) : MaterialAlertDialogBuilder(context) {
    private val viewerContext = context

    override fun show(): AlertDialog =
        super.show().also { ViewerNight.darkenDialog(viewerContext, it) }
}
