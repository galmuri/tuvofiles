/*
 * Copyright (c) 2018 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.navigation

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Environment
import android.os.storage.StorageVolume
import androidx.annotation.DrawableRes
import androidx.annotation.Size
import androidx.annotation.StringRes
import java8.nio.file.Path
import java8.nio.file.Paths
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import me.zhanghai.android.files.R
import me.zhanghai.android.files.remote.RemoteGuard
import me.zhanghai.android.files.util.showToast
import me.zhanghai.android.files.app.application
import me.zhanghai.android.files.recent.createReadingIntent
import me.zhanghai.android.files.viewer.ReadingEntry
import me.zhanghai.android.files.viewer.ReadingHistory
import me.zhanghai.android.files.analysis.StorageAnalysisActivity
import me.zhanghai.android.files.brokenimages.BrokenImagesActivity
import me.zhanghai.android.files.appmanager.AppManagerActivity
import me.zhanghai.android.files.recent.ReadingHistoryActivity
import me.zhanghai.android.files.recent.RecentFilesActivity
import me.zhanghai.android.files.about.AboutActivity
import me.zhanghai.android.files.compat.getDescriptionCompat
import me.zhanghai.android.files.compat.isPrimaryCompat
import me.zhanghai.android.files.compat.pathCompat
import me.zhanghai.android.files.file.JavaFile
import me.zhanghai.android.files.file.asFileSize
import me.zhanghai.android.files.filelist.isRemotePath
import me.zhanghai.android.files.filelist.toUserFriendlyString
import me.zhanghai.android.files.ftpserver.FtpServerActivity
import me.zhanghai.android.files.navigation.NavigationItem.Style
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.settings.SettingsActivity
import me.zhanghai.android.files.settings.StandardDirectoryListActivity
import me.zhanghai.android.files.storage.AddStorageDialogActivity
import me.zhanghai.android.files.storage.FileSystemRoot
import me.zhanghai.android.files.storage.Storage
import me.zhanghai.android.files.storage.StorageVolumeListLiveData
import me.zhanghai.android.files.trash.TrashActivity
import me.zhanghai.android.files.util.createIntent
import me.zhanghai.android.files.util.isMounted
import me.zhanghai.android.files.util.putArgs
import me.zhanghai.android.files.util.supportsExternalStorageManager
import me.zhanghai.android.files.util.valueCompat
import me.zhanghai.android.files.viewer.text.TextEditorActivity

val navigationItems: List<NavigationItem?>
    get() =
        mutableListOf<NavigationItem?>().apply {
            // The documents that are being read come first, to be continued with one tap.
            val continueItems = continueReadingItems
            if (continueItems.isNotEmpty()) {
                addAll(continueItems)
                add(null)
            }
            val allStorageItems = storageItems
            addAll(allStorageItems.filter { !it.isRemoteStorage })
            if (Environment::class.supportsExternalStorageManager()) {
                // Starting with R, we can get read/write access to non-primary storage volumes with
                // MANAGE_EXTERNAL_STORAGE. However before R, we only have read-only access to them
                // and need to use the Storage Access Framework instead, so hide them in this case
                // to avoid confusion.
                addAll(storageVolumeItems)
            }
            val remoteItems = allStorageItems.filter { it.isRemoteStorage }
            if (remoteItems.isNotEmpty()) {
                val collapsed = Settings.NAV_REMOTE_COLLAPSED.valueCompat
                // Lines before and after, and the items shifted right, show where the group ends.
                add(null)
                add(RemoteHeaderItem(remoteItems.size, collapsed))
                if (!collapsed) {
                    addAll(remoteItems)
                }
                add(null)
            }
            add(AddStorageItem())
            // The bookmarks come before the standard folders, so that they are close to the top.
            val bookmarkDirectoryItems = bookmarkDirectoryItems
            if (bookmarkDirectoryItems.isNotEmpty()) {
                add(null)
                add(BookmarkHeaderItem(bookmarkDirectoryItems.size))
                addAll(bookmarkDirectoryItems)
            }
            val standardDirectoryItems = standardDirectoryItems
            if (standardDirectoryItems.isNotEmpty()) {
                add(null)
                addAll(standardDirectoryItems)
            }
            add(null)
            // The tools first; the settings and the information about the app are set apart.
            val menuItems = menuItems
            addAll(menuItems.dropLast(2))
            add(null)
            addAll(menuItems.takeLast(2))
        }

private val storageItems: List<NavigationItem>
    @Size(min = 0)
    get() =
        Settings.STORAGES.valueCompat.filter { it.isVisible }.map {
            if (it.path != null) PathStorageItem(it) else IntentStorageItem(it)
        }

private val continueReadingItems: List<NavigationItem>
    get() = try {
        if (!ReadingHistory.isHomeShortcutEnabled(application)) {
            emptyList()
        } else {
            ReadingHistory.getUnfinished(application, 2).map { (entry, path) ->
            ContinueReadingItem(entry, path)
        }
        }
    } catch (e: Exception) {
        emptyList()
    }

/** A document that was left unfinished; choosing it goes on reading from where it stopped. */
class ContinueReadingItem(
    val entry: ReadingEntry,
    private val path: Path
) : NavigationItem() {
    override val id: Long = ("continue:" + entry.uri).hashCode().toLong()

    override val isGrouped: Boolean
        get() = true

    @DrawableRes
    override val iconRes: Int = R.drawable.file_icon_white_24dp

    override fun getTitle(context: Context): String = entry.name

    val isPinned: Boolean
        get() = ReadingHistory.isPinned(application, entry.uri)

    override fun getSubtitle(context: Context): String? {
        val mark = if (isPinned) "\uD83D\uDCCC " else ""
        return mark +
            context.getString(R.string.reading_continue_subtitle, entry.getDetail(context)) +
            "\n" + getFolderLabel(context)
    }

    /** Where the file is, short enough for one line: the start and the last folders. */
    private fun getFolderLabel(context: Context): String {
        var folder = path.parent?.toString() ?: ""
        val serverKey = try {
            RemoteGuard.getServerKey(path)
        } catch (e: Exception) {
            null
        }
        val root = if (serverKey != null) {
            RemoteGuard.getServerName(context, serverKey)
        } else if (folder.startsWith("/storage/emulated/0")) {
            folder = folder.removePrefix("/storage/emulated/0")
            context.getString(R.string.reading_folder_internal)
        } else if (folder.startsWith("/storage/")) {
            folder = folder.removePrefix("/storage/").substringAfter('/', "")
            context.getString(R.string.reading_folder_sd_card)
        } else {
            ""
        }
        var names = folder.split('/').filter { it.isNotEmpty() }
        if (names.size > 2) {
            names = listOf("\u2026") + names.takeLast(2)
        }
        return (listOf(root) + names).joinToString("/")
    }

    /** Pinning, going to the folder of the file, and taking it off the list. */
    fun showActions(context: Context, listener: Listener) {
        val isPinned = isPinned
        val actions = arrayOf(
            context.getString(
                if (isPinned) R.string.reading_history_unpin else R.string.reading_history_pin
            ),
            context.getString(R.string.reading_history_open_folder),
            context.getString(R.string.reading_history_remove)
        )
        MaterialAlertDialogBuilder(context)
            .setTitle(entry.name)
            .setItems(actions) { _, which ->
                when (which) {
                    0 -> if (!ReadingHistory.setPinned(application, entry.uri, !isPinned)) {
                        application.showToast(R.string.reading_history_pin_full)
                    }
                    1 -> path.parent?.let {
                        listener.navigateTo(it)
                        listener.closeNavigationDrawer()
                    }
                    else -> ReadingHistory.remove(application, entry.uri)
                }
                NavigationItemListLiveData.reload()
            }
            .show()
    }

    override fun onClick(listener: Listener) {
        listener.launchIntent(createReadingIntent(application, path))
        listener.closeNavigationDrawer()
    }
}

private val NavigationItem.isRemoteStorage: Boolean
    get() = this is PathStorageItem && storagePath.isRemotePath

/** One line for all remote storages; choosing it folds or unfolds them. */
private class RemoteHeaderItem(
    private val count: Int,
    private val collapsed: Boolean
) : NavigationItem() {
    override val id: Long = R.string.navigation_remote_header.toLong()

    override val isGrouped: Boolean
        get() = true

    @DrawableRes
    override val iconRes: Int = R.drawable.tab_cloud_icon_24dp

    override fun getTitle(context: Context): String =
        context.getString(
            R.string.navigation_remote_header, count, if (collapsed) "\u25B8" else "\u25BE"
        )

    override fun onClick(listener: Listener) {
        Settings.NAV_REMOTE_COLLAPSED.putValue(!collapsed)
    }
}

private abstract class PathItem(val path: Path) : NavigationItem() {
    override fun isChecked(listener: Listener): Boolean = listener.currentPath == path

    override fun onClick(listener: Listener) {
        if (this is NavigationRoot) {
            listener.navigateToRoot(path)
        } else {
            listener.navigateTo(path)
        }
        listener.closeNavigationDrawer()
    }
}

private class PathStorageItem(
    private val storage: Storage
) : PathItem(storage.path!!), NavigationRoot {
    val storagePath: Path
        get() = path

    override val isIndented: Boolean
        get() = path.isRemotePath

    override val isGrouped: Boolean
        get() = path.isRemotePath

    init {
        require(storage.isVisible)
    }

    override val id: Long
        get() = storage.id

    override val iconRes: Int
        @DrawableRes
        get() = storage.iconRes

    override fun getTitle(context: Context): String = storage.getName(context)

    override fun getSubtitle(context: Context): String? =
        storage.linuxPath?.let { getStorageSubtitle(it, context) }

    override fun onLongClick(listener: Listener): Boolean {
        listener.launchIntent(storage.createEditIntent())
        return true
    }

    override fun getName(context: Context): String = getTitle(context)
}

private class IntentStorageItem(
    private val storage: Storage
) : NavigationItem() {
    init {
        require(storage.isVisible)
    }

    override val id: Long
        get() = storage.id

    override val iconRes: Int
        @DrawableRes
        get() = storage.iconRes

    override fun getTitle(context: Context): String = storage.getName(context)

    override fun onClick(listener: Listener) {
        listener.launchIntent(storage.createIntent()!!)
        listener.closeNavigationDrawer()
    }

    override fun onLongClick(listener: Listener): Boolean {
        listener.launchIntent(storage.createEditIntent())
        return true
    }
}

private val storageVolumeItems: List<NavigationItem>
    @Size(min = 0)
    get() =
        StorageVolumeListLiveData.valueCompat.filter { !it.isPrimaryCompat && it.isMounted }
            .map { StorageVolumeItem(it) }

private class StorageVolumeItem(
    private val storageVolume: StorageVolume
) : PathItem(Paths.get(storageVolume.pathCompat)), NavigationRoot {
    override val id: Long
        get() = storageVolume.hashCode().toLong()

    override val iconRes: Int
        @DrawableRes
        get() = R.drawable.sd_card_icon_white_24dp

    override fun getTitle(context: Context): String = storageVolume.getDescriptionCompat(context)

    override fun getSubtitle(context: Context): String? =
        getStorageSubtitle(storageVolume.pathCompat, context)

    override fun getName(context: Context): String = getTitle(context)
}

private fun getStorageSubtitle(linuxPath: String, context: Context): String? {
    var totalSpace = JavaFile.getTotalSpace(linuxPath)
    val freeSpace: Long
    when {
        totalSpace != 0L -> freeSpace = JavaFile.getFreeSpace(linuxPath)
        linuxPath == FileSystemRoot.LINUX_PATH -> {
            // Root directory may not be an actual partition on legacy Android versions (can be
            // a ramdisk instead). On modern Android the system partition will be mounted as
            // root instead so let's try with the system partition again.
            // @see https://source.android.com/devices/bootloader/system-as-root
            val systemPath = Environment.getRootDirectory().path
            totalSpace = JavaFile.getTotalSpace(systemPath)
            freeSpace = JavaFile.getFreeSpace(systemPath)
        }
        else -> freeSpace = 0
    }
    if (totalSpace == 0L) {
        return null
    }
    val freeSpaceString = freeSpace.asFileSize().formatHumanReadable(context)
    val totalSpaceString = totalSpace.asFileSize().formatHumanReadable(context)
    return context.getString(
        R.string.navigation_storage_subtitle_format, freeSpaceString, totalSpaceString
    )
}

private class AddStorageItem : NavigationItem() {
    override val id: Long = R.string.navigation_add_storage.toLong()

    @DrawableRes
    override val iconRes: Int = R.drawable.add_icon_white_24dp

    override fun getTitle(context: Context): String =
        context.getString(R.string.navigation_add_storage)

    override fun onClick(listener: Listener) {
        listener.launchIntent(AddStorageDialogActivity::class.createIntent())
    }
}

private val standardDirectoryItems: List<NavigationItem>
    @Size(min = 0)
    get() =
        StandardDirectoriesLiveData.valueCompat
            .filter { it.isEnabled }
            .map { StandardDirectoryItem(it) }

private class StandardDirectoryItem(
    private val standardDirectory: StandardDirectory
) : PathItem(Paths.get(getExternalStorageDirectory(standardDirectory.relativePath))) {
    init {
        require(standardDirectory.isEnabled)
    }

    override val id: Long
        get() = standardDirectory.id

    override val iconRes: Int
        @DrawableRes
        get() = standardDirectory.iconRes

    override fun getTitle(context: Context): String = standardDirectory.getTitle(context)

    override fun onLongClick(listener: Listener): Boolean {
        listener.launchIntent(StandardDirectoryListActivity::class.createIntent())
        return true
    }
}

val standardDirectories: List<StandardDirectory>
    get() {
        val settingsMap = Settings.STANDARD_DIRECTORY_SETTINGS.valueCompat.associateBy { it.id }
        return defaultStandardDirectories.map {
            val settings = settingsMap[it.key]
            if (settings != null) it.withSettings(settings) else it
        }
    }

private const val relativePathSeparator = ":"

private val defaultStandardDirectories: List<StandardDirectory>
    // HACK: Show QQ, TIM and WeChat standard directories based on whether the directory exists.
    get() =
        DEFAULT_STANDARD_DIRECTORIES.mapNotNull {
            when (it.iconRes) {
                R.drawable.qq_icon_white_24dp, R.drawable.tim_icon_white_24dp,
                R.drawable.wechat_icon_white_24dp -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        // Direct access to Android/data is blocked since Android 11.
                        null
                    } else {
                        for (relativePath in it.relativePath.split(relativePathSeparator)) {
                            val path = getExternalStorageDirectory(relativePath)
                            if (JavaFile.isDirectory(path)) {
                                return@mapNotNull it.copy(relativePath = relativePath)
                            }
                        }
                        null
                    }
                }
                else -> it
            }
        }

// @see android.os.Environment#STANDARD_DIRECTORIES
private val DEFAULT_STANDARD_DIRECTORIES = listOf(
    StandardDirectory(
        R.drawable.alarm_icon_white_24dp, R.string.navigation_standard_directory_alarms,
        Environment.DIRECTORY_ALARMS, false
    ),
    StandardDirectory(
        R.drawable.camera_icon_white_24dp, R.string.navigation_standard_directory_dcim,
        Environment.DIRECTORY_DCIM, true
    ),
    StandardDirectory(
        R.drawable.document_icon_white_24dp, R.string.navigation_standard_directory_documents,
        Environment.DIRECTORY_DOCUMENTS, false),
    StandardDirectory(
        R.drawable.download_icon_white_24dp, R.string.navigation_standard_directory_downloads,
        Environment.DIRECTORY_DOWNLOADS, true
    ),
    StandardDirectory(
        R.drawable.video_icon_white_24dp, R.string.navigation_standard_directory_movies,
        Environment.DIRECTORY_MOVIES, true
    ),
    StandardDirectory(
        R.drawable.audio_icon_white_24dp, R.string.navigation_standard_directory_music,
        Environment.DIRECTORY_MUSIC, true
    ),
    StandardDirectory(
        R.drawable.notification_icon_white_24dp,
        R.string.navigation_standard_directory_notifications, Environment.DIRECTORY_NOTIFICATIONS,
        false
    ),
    StandardDirectory(
        R.drawable.image_icon_white_24dp, R.string.navigation_standard_directory_pictures,
        Environment.DIRECTORY_PICTURES, true
    ),
    StandardDirectory(
        R.drawable.podcast_icon_white_24dp, R.string.navigation_standard_directory_podcasts,
        Environment.DIRECTORY_PODCASTS, false
    ),
    StandardDirectory(
        R.drawable.ringtone_icon_white_24dp, R.string.navigation_standard_directory_ringtones,
        Environment.DIRECTORY_RINGTONES, false
    ),
    StandardDirectory(
        R.drawable.qq_icon_white_24dp, R.string.navigation_standard_directory_qq,
        listOf("Android/data/com.tencent.mobileqq/Tencent/QQfile_recv", "Tencent/QQfile_recv")
            .joinToString(relativePathSeparator), true
    ),
    StandardDirectory(
        R.drawable.tim_icon_white_24dp, R.string.navigation_standard_directory_tim,
        listOf("Android/data/com.tencent.tim/Tencent/TIMfile_recv", "Tencent/TIMfile_recv")
            .joinToString(relativePathSeparator), true
    ),
    StandardDirectory(
        R.drawable.wechat_icon_white_24dp, R.string.navigation_standard_directory_wechat,
        listOf("Android/data/com.tencent.mm/MicroMsg/Download", "Tencent/MicroMsg/Download")
            .joinToString(relativePathSeparator), true
    )
)

internal fun getExternalStorageDirectory(relativePath: String): String =
    @Suppress("DEPRECATION")
    Environment.getExternalStoragePublicDirectory(relativePath).path

private val bookmarkDirectoryItems: List<NavigationItem>
    @Size(min = 0)
    get() = Settings.BOOKMARK_DIRECTORIES.valueCompat.map { BookmarkDirectoryItem(it) }

private class BookmarkDirectoryItem(
    private val bookmarkDirectory: BookmarkDirectory
) : PathItem(bookmarkDirectory.path) {
    // We cannot simply use super.getId() because different bookmark directories may have
    // the same path.
    override val id: Long
        get() = bookmarkDirectory.id

    @DrawableRes
    override val iconRes: Int = R.drawable.bookmark_star_icon_24dp

    override val style: Style
        get() = Style.BOOKMARK

    override fun getTitle(context: Context): String = bookmarkDirectory.name

    override fun getSubtitle(context: Context): String = bookmarkDirectory.path.toUserFriendlyString()

    override fun onLongClick(listener: Listener): Boolean {
        listener.launchIntent(
            EditBookmarkDirectoryDialogActivity::class.createIntent()
                .putArgs(EditBookmarkDirectoryDialogFragment.Args(bookmarkDirectory))
        )
        return true
    }
}

/** Title of the bookmarks section; choosing it removes several bookmarks at once. */
private class BookmarkHeaderItem(private val count: Int) : NavigationItem() {
    override val id: Long = R.string.navigation_bookmarks.toLong()

    @DrawableRes
    override val iconRes: Int = R.drawable.bookmark_star_icon_24dp

    override val style: Style
        get() = Style.BOOKMARK_HEADER

    override fun getTitle(context: Context): String =
        context.getString(R.string.navigation_bookmarks_count_format, count)

    override fun onClick(listener: Listener) {
        listener.launchIntent(RemoveBookmarkDirectoriesDialogActivity::class.createIntent())
    }
}

private val menuItems: List<NavigationItem>
    @Size(10)
    get() = listOf(
        IntentMenuItem(
            R.drawable.file_icon_white_24dp, R.string.recent_title,
            RecentFilesActivity::class.createIntent()
        ),
        IntentMenuItem(
            R.drawable.file_icon_white_24dp, R.string.reading_history_title,
            ReadingHistoryActivity::class.createIntent()
        ),
        IntentMenuItem(
            R.drawable.trash_icon_white_24dp, R.string.trash_title,
            TrashActivity::class.createIntent()
        ),
        IntentMenuItem(
            R.drawable.file_icon_white_24dp, R.string.analysis_title,
            StorageAnalysisActivity::class.createIntent()
        ),
        IntentMenuItem(
            R.drawable.file_icon_white_24dp, R.string.broken_title,
            BrokenImagesActivity::class.createIntent()
        ),
        IntentMenuItem(
            R.drawable.file_icon_white_24dp, R.string.apps_title,
            AppManagerActivity::class.createIntent()
        ),
        IntentMenuItem(
            R.drawable.text_file_icon_white_24dp, R.string.notepad_title,
            TextEditorActivity.createNewIntent()
        ),
        IntentMenuItem(
            R.drawable.shared_directory_icon_white_24dp, R.string.navigation_ftp_server,
            FtpServerActivity::class.createIntent()
        ),
        IntentMenuItem(
            R.drawable.settings_icon_white_24dp, R.string.navigation_settings,
            SettingsActivity::class.createIntent()
        ),
        IntentMenuItem(
            R.drawable.about_icon_white_24dp, R.string.navigation_about,
            AboutActivity::class.createIntent()
        )
    )

private abstract class MenuItem(
    @DrawableRes override val iconRes: Int,
    @StringRes val titleRes: Int
) : NavigationItem() {
    override fun getTitle(context: Context): String = context.getString(titleRes)
}

private class IntentMenuItem(
    @DrawableRes iconRes: Int,
    @StringRes titleRes: Int,
    private val intent: Intent
) : MenuItem(iconRes, titleRes) {
    override val id: Long
        get() = intent.component.hashCode().toLong()

    override fun onClick(listener: Listener) {
        listener.launchIntent(intent)
        listener.closeNavigationDrawer()
    }
}
