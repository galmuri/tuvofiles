/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.app

import android.content.Context
import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import me.zhanghai.android.files.compat.recreateCompat
import kotlinx.coroutines.launch
import me.zhanghai.android.files.filejob.FileTransfers
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.theme.background.BackgroundImageHelper
import me.zhanghai.android.files.theme.background.BackgroundImageScreen
import me.zhanghai.android.files.theme.custom.CustomThemeHelper
import me.zhanghai.android.files.theme.night.NightModeHelper
import me.zhanghai.android.files.util.valueCompat

abstract class AppActivity : AppCompatActivity() {
    private var isDelegateCreated = false

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(UiScale.wrap(newBase))
    }

    override fun getDelegate(): AppCompatDelegate {
        val delegate = super.getDelegate()

        if (!isDelegateCreated) {
            isDelegateCreated = true
            NightModeHelper.apply(this)
        }
        return delegate
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        CustomThemeHelper.apply(this)

        super.onCreate(savedInstanceState)

        if (this is BackgroundImageScreen) {
            applyBackgroundImage()
        }
        keepScreenOnDuringTransfers()
        recreateOnUiScaleChange()
    }

    override fun onPostCreate(savedInstanceState: Bundle?) {
        super.onPostCreate(savedInstanceState)

        AppFont.install(this)
    }

    private fun recreateOnUiScaleChange() {
        var initial: String? = null
        Settings.UI_SCALE.observe(this) { value ->
            if (initial == null) {
                initial = value
            } else if (initial != value) {
                initial = value
                recreateCompat()
            }
        }
    }

    private fun keepScreenOnDuringTransfers() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (true) {
                    // The window's own view, so that what other views ask for stays as it is.
                    window.decorView.keepScreenOn = FileTransfers.isActive
                        && Settings.TRANSFER_KEEP_SCREEN_ON.valueCompat
                    delay(TRANSFER_CHECK_INTERVAL_MILLIS)
                }
            }
        }
    }

    private fun applyBackgroundImage() {
        // Calls ensureSubDecor(), after which the window background can be replaced.
        findViewById<View>(android.R.id.content)
        BackgroundImageHelper.applyToWindow(this)
        supportFragmentManager.registerFragmentLifecycleCallbacks(
            object : FragmentManager.FragmentLifecycleCallbacks() {
                override fun onFragmentViewCreated(
                    fragmentManager: FragmentManager,
                    fragment: Fragment,
                    view: View,
                    savedInstanceState: Bundle?
                ) {
                    BackgroundImageHelper.applyToScreen(view)
                }
            }, true
        )
    }

    override fun onSupportNavigateUp(): Boolean {
        if (!super.onSupportNavigateUp()) {
            finish()
        }
        return true
    }

    companion object {
        private const val TRANSFER_CHECK_INTERVAL_MILLIS = 1_000L
    }
}
