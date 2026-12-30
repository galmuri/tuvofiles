/*
 * Copyright (c) 2018 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import android.content.Context
import android.net.Uri
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import androidx.activity.result.contract.ActivityResultContract
import androidx.fragment.app.Fragment
import androidx.fragment.app.commit
import java8.nio.file.Path
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.trash.TrashOperations
import me.zhanghai.android.files.app.application as appInstance
import me.zhanghai.android.files.compat.recreateCompat
import me.zhanghai.android.files.file.MimeType
import me.zhanghai.android.files.file.fileProviderUri
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.tabs.TabsFragment
import me.zhanghai.android.files.theme.background.BackgroundImage
import me.zhanghai.android.files.theme.background.BackgroundImageHelper
import me.zhanghai.android.files.theme.night.NightModeHelper
import me.zhanghai.android.files.util.createIntent
import me.zhanghai.android.files.util.extraPath
import me.zhanghai.android.files.util.putArgs
import me.zhanghai.android.files.util.valueCompat

class FileListActivity : AppActivity(), NightModeHelper.NightModeOverride {
    private lateinit var fragment: Fragment

    // This is read while the activity is being attached, before getApplication() is available.
    override val nightModeOverride: Int?
        get() = BackgroundImage.getNightMode(appInstance)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val backgroundImageVersion = Settings.BACKGROUND_IMAGE_VERSION.valueCompat
        Settings.BACKGROUND_IMAGE_VERSION.observe(this) {
            if (it != backgroundImageVersion) {
                recreateCompat()
            }
        }

        // Calls ensureSubDecor().
        findViewById<View>(android.R.id.content)
        BackgroundImageHelper.applyToWindow(this)
        if (savedInstanceState == null) {
            // Tabs are used when started from the launcher. Picking files and viewing a folder for
            // another app keep the single page.
            val viewPath = if (intent.action == Intent.ACTION_VIEW) intent.extraPath else null
            fragment = if (intent.action == null || intent.action == Intent.ACTION_MAIN) {
                TabsFragment()
            } else if (viewPath != null) {
                // A folder of this app is shown among the tabs, with the home tab next to it, and
                // not alone on a page that looks as if the other tabs were lost.
                TabsFragment().apply {
                    arguments = Bundle().apply {
                        putString(TabsFragment.ARGUMENT_OPEN_URI, viewPath.toUri().toString())
                    }
                }
            } else {
                FileListFragment().putArgs(FileListFragment.Args(intent))
            }
            supportFragmentManager.commit { add(android.R.id.content, fragment) }
            TrashOperations.emptyExpired()
        } else {
            fragment = supportFragmentManager.findFragmentById(android.R.id.content)!!
        }
    }

    override fun onKeyShortcut(keyCode: Int, event: KeyEvent): Boolean {
        val isHandled = when (val fragment = fragment) {
            is TabsFragment -> fragment.onKeyShortcut(keyCode, event)
            is FileListFragment -> fragment.onKeyShortcut(keyCode, event)
            else -> false
        }
        if (isHandled) {
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    companion object {
        /**
         * Shows a folder as a tab of the page that is already open, which is brought to the front;
         * or on a new page when there is none.
         */
        fun showFolder(context: Context, path: Path) {
            val host = TabsFragment.live
            if (host != null && host.isAdded) {
                host.openTab(path)
                context.startActivity(
                    Intent(context, FileListActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                )
            } else {
                context.startActivity(createViewIntent(path))
            }
        }

        fun createViewIntent(path: Path): Intent =
            FileListActivity::class.createIntent()
                .setAction(Intent.ACTION_VIEW)
                .apply { extraPath = path }
    }

    class OpenFileContract : ActivityResultContract<List<MimeType>, Path?>() {
        override fun createIntent(context: Context, input: List<MimeType>): Intent =
            FileListActivity::class.createIntent()
                .setAction(Intent.ACTION_OPEN_DOCUMENT)
                .setType(MimeType.ANY.value)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .putExtra(Intent.EXTRA_MIME_TYPES, input.map { it.value }.toTypedArray())

        override fun parseResult(resultCode: Int, intent: Intent?): Path? =
            if (resultCode == RESULT_OK) intent?.extraPath else null
    }

    /**
     * Chooses a file in this app's own file list instead of the system picker, so that the picker
     * looks like the rest of the app, and returns it as a URI of this app's file provider.
     */
    class OpenFileUriContract : ActivityResultContract<Array<String>, Uri?>() {
        override fun createIntent(context: Context, input: Array<String>): Intent =
            FileListActivity::class.createIntent()
                .setAction(Intent.ACTION_OPEN_DOCUMENT)
                .setType(MimeType.ANY.value)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .putExtra(Intent.EXTRA_MIME_TYPES, input)

        override fun parseResult(resultCode: Int, intent: Intent?): Uri? =
            if (resultCode == RESULT_OK) intent?.extraPath?.fileProviderUri else null
    }

    /** Chooses where to save a file in this app's own file list. See [OpenFileUriContract]. */
    class CreateFileUriContract : ActivityResultContract<String, Uri?>() {
        override fun createIntent(context: Context, input: String): Intent =
            FileListActivity::class.createIntent()
                .setAction(Intent.ACTION_CREATE_DOCUMENT)
                .setType(MimeType.ANY.value)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .putExtra(Intent.EXTRA_TITLE, input)

        override fun parseResult(resultCode: Int, intent: Intent?): Uri? =
            if (resultCode == RESULT_OK) intent?.extraPath?.fileProviderUri else null
    }

    class CreateFileContract : ActivityResultContract<Triple<MimeType, String?, Path?>, Path?>() {
        override fun createIntent(
            context: Context,
            input: Triple<MimeType, String?, Path?>
        ): Intent =
            FileListActivity::class.createIntent()
                .setAction(Intent.ACTION_CREATE_DOCUMENT)
                .setType(input.first.value)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .apply {
                    input.second?.let { putExtra(Intent.EXTRA_TITLE, it) }
                    input.third?.let { extraPath = it }
                }

        override fun parseResult(resultCode: Int, intent: Intent?): Path? =
            if (resultCode == RESULT_OK) intent?.extraPath else null
    }

    class OpenDirectoryContract : ActivityResultContract<Path?, Path?>() {
        override fun createIntent(context: Context, input: Path?): Intent =
            FileListActivity::class.createIntent()
                .setAction(Intent.ACTION_OPEN_DOCUMENT_TREE)
                .apply { input?.let { extraPath = it } }

        override fun parseResult(resultCode: Int, intent: Intent?): Path? =
            if (resultCode == RESULT_OK) intent?.extraPath else null
    }
}
