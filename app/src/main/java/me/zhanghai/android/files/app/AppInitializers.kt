/*
 * Copyright (c) 2020 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.app

import android.os.AsyncTask
import android.os.Build
import android.webkit.WebView
import jcifs.context.SingletonContext
import me.zhanghai.android.files.BuildConfig
import me.zhanghai.android.files.coil.initializeCoil
import me.zhanghai.android.files.filejob.fileJobNotificationTemplate
import me.zhanghai.android.files.ftpserver.ftpServerServiceNotificationTemplate
import me.zhanghai.android.files.hiddenapi.HiddenApi
import me.zhanghai.android.files.provider.FileSystemProviders
import me.zhanghai.android.files.remote.RemoteRelock
import me.zhanghai.android.files.R
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.util.valueCompat
import me.zhanghai.android.files.storage.FtpServerAuthenticator
import me.zhanghai.android.files.storage.SftpServerAuthenticator
import me.zhanghai.android.files.storage.SmbServerAuthenticator
import me.zhanghai.android.files.storage.StorageVolumeListLiveData
import me.zhanghai.android.files.storage.WebDavServerAuthenticator
import me.zhanghai.android.files.theme.custom.CustomThemeHelper
import me.zhanghai.android.files.theme.night.NightModeHelper
import java.util.Properties
import me.zhanghai.android.files.provider.ftp.client.Client as FtpClient
import me.zhanghai.android.files.provider.sftp.client.Client as SftpClient
import me.zhanghai.android.files.provider.smb.client.Client as SmbClient
import me.zhanghai.android.files.provider.webdav.client.Client as WebDavClient
import me.zhanghai.android.files.viewer.video.VideoEngine

val appInitializers = listOf(
    ::disableHiddenApiChecks,
    ::initializeAppFont,
    ::initializeWebViewDebugging,
    ::initializeCoil,
    ::initializeFileSystemProviders,
    ::upgradeApp,
    // After the upgraders, which read the stored storages as they were saved by older versions.
    ::migrateStorageSecrets,
    ::initializeLiveDataObjects,
    ::initializeCustomTheme,
    ::initializeNightMode,
    ::createNotificationChannels,
    ::initializeRemoteRelock,
    ::prepareVideoEngine
)

private fun migrateStorageSecrets() {
    // Storages saved before the passwords were encrypted are written again, encrypted.
    try {
        val preferences = androidx.preference.PreferenceManager.getDefaultSharedPreferences(application)
        val key = application.getString(R.string.pref_key_storages)
        val raw = preferences.getString(key, null)
        if (raw != null && !me.zhanghai.android.files.util.SecretBox.isEncrypted(raw)) {
            Settings.STORAGES.putValue(Settings.STORAGES.valueCompat)
        }
    } catch (e: Exception) {
        e.printStackTrace()
    }
}

// What follows is not needed for the app to run, and it touches things that a newer Android may
// have changed or closed, so a failure here (an Error such as UnsatisfiedLinkError included) must
// not stop the app from starting.
private inline fun optional(action: () -> Unit) {
    try {
        action()
    } catch (e: Throwable) {
        e.printStackTrace()
    }
}

private fun initializeAppFont() {
    optional { AppFont.installSystemWide(application) }
}

private fun initializeRemoteRelock() {
    optional { RemoteRelock.install(application) }
}

private fun prepareVideoEngine() {
    optional { VideoEngine.prepareLater() }
}

private fun disableHiddenApiChecks() {
    optional { HiddenApi.disableHiddenApiChecks() }
}

private fun initializeWebViewDebugging() {
    if (BuildConfig.DEBUG) {
        optional { WebView.setWebContentsDebuggingEnabled(true) }
    }
}

private fun initializeFileSystemProviders() {
    FileSystemProviders.install()
    FileSystemProviders.overflowWatchEvents = true
    // SingletonContext.init() calls NameServiceClientImpl.initCache() which connects to network.
    AsyncTask.THREAD_POOL_EXECUTOR.execute {
        SingletonContext.init(
            Properties().apply {
                setProperty("jcifs.netbios.cachePolicy", "0")
                setProperty("jcifs.smb.client.maxVersion", "SMB1")
            }
        )
    }
    FtpClient.authenticator = FtpServerAuthenticator
    SftpClient.authenticator = SftpServerAuthenticator
    SmbClient.authenticator = SmbServerAuthenticator
    WebDavClient.authenticator = WebDavServerAuthenticator
}

private fun initializeLiveDataObjects() {
    // Force initialization of LiveData objects so that it won't happen on a background thread.
    StorageVolumeListLiveData.value
    Settings.FILE_LIST_DEFAULT_DIRECTORY.value
}

private fun initializeCustomTheme() {
    CustomThemeHelper.initialize(application)
}

private fun initializeNightMode() {
    NightModeHelper.initialize(application)
}

private fun createNotificationChannels() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        notificationManager.createNotificationChannels(
            listOf(
                backgroundActivityStartNotificationTemplate.channelTemplate,
                fileJobNotificationTemplate.channelTemplate,
                ftpServerServiceNotificationTemplate.channelTemplate
            ).map { it.create(application) }
        )
    }
}
