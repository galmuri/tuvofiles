/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.text

import android.view.KeyEvent
import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.fragment.app.commit
import java8.nio.file.Path
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.util.createIntent
import me.zhanghai.android.files.util.extraPath
import me.zhanghai.android.files.util.putArgs
import me.zhanghai.android.files.viewer.ViewerNight

class TextEditorActivity : AppActivity() {
    private lateinit var fragment: TextEditorFragment

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Calls ensureSubDecor().
        findViewById<View>(android.R.id.content)
        if (savedInstanceState == null) {
            fragment = TextEditorFragment().putArgs(TextEditorFragment.Args(intent))
            supportFragmentManager.commit { add(android.R.id.content, fragment) }
        } else {
            fragment = supportFragmentManager.findFragmentById(android.R.id.content)
                as TextEditorFragment
        }
        ViewerNight.applySaved(this)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        (this::fragment.isInitialized && fragment.onKeyEvent(event)) ||
            super.dispatchKeyEvent(event)

    override fun onSupportNavigateUp(): Boolean {
        if (fragment.onSupportNavigateUp()) {
            return true
        }
        return super.onSupportNavigateUp()
    }

    companion object {
        const val ACTION_NEW_TEXT = "me.zhanghai.android.files.intent.action.NEW_TEXT"
        const val EXTRA_DIRECTORY_URI = "me.zhanghai.android.files.intent.extra.DIRECTORY_URI"

        /** @param directory where saving the new document starts, or null for the default folder */
        fun createNewIntent(directory: Path? = null): Intent =
            TextEditorActivity::class.createIntent()
                .setAction(ACTION_NEW_TEXT)
                .apply { directory?.let { putExtra(EXTRA_DIRECTORY_URI, it.toUri().toString()) } }

        fun createOpenIntent(path: Path): Intent =
            TextEditorActivity::class.createIntent()
                .setAction(Intent.ACTION_VIEW)
                .apply { extraPath = path }
    }
}
