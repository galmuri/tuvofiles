/*
 * Copyright (c) 2018 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.settings

import android.os.Environment
import android.text.TextUtils
import java8.nio.file.Path
import java8.nio.file.Paths
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.application
import me.zhanghai.android.files.compat.EnvironmentCompat2
import me.zhanghai.android.files.filelist.FileListSpacing
import me.zhanghai.android.files.filelist.FileSortOptions
import me.zhanghai.android.files.filelist.FileViewType
import me.zhanghai.android.files.filelist.OpenApkDefaultAction
import me.zhanghai.android.files.navigation.BookmarkDirectory
import me.zhanghai.android.files.navigation.StandardDirectorySettings
import me.zhanghai.android.files.provider.root.RootStrategy
import me.zhanghai.android.files.storage.FileSystemRoot
import me.zhanghai.android.files.storage.PrimaryStorageVolume
import me.zhanghai.android.files.storage.Storage
import me.zhanghai.android.files.theme.custom.ThemeColor
import me.zhanghai.android.files.theme.night.NightMode
import me.zhanghai.android.files.trash.TrashRetention
import java.io.File

object Settings {
    val STORAGES: SettingLiveData<List<Storage>> =
        ParcelValueSettingLiveData(
            R.string.pref_key_storages,
            listOf(FileSystemRoot(null, true), PrimaryStorageVolume(null, true)),
            encrypted = true
        )

    val FILE_LIST_DEFAULT_DIRECTORY: SettingLiveData<Path> =
        ParcelValueSettingLiveData(
            R.string.pref_key_file_list_default_directory,
            @Suppress("DEPRECATION")
            Paths.get(Environment.getExternalStorageDirectory().absolutePath)
        )

    val FILE_LIST_PERSISTENT_DRAWER_OPEN: SettingLiveData<Boolean> =
        BooleanSettingLiveData(
            R.string.pref_key_file_list_persistent_drawer_open,
            R.bool.pref_default_value_file_list_persistent_drawer_open
        )

    val FILE_LIST_SHOW_HIDDEN_FILES: SettingLiveData<Boolean> =
        BooleanSettingLiveData(
            R.string.pref_key_file_list_show_hidden_files,
            R.bool.pref_default_value_file_list_show_hidden_files
        )

    val FILE_LIST_VIEW_TYPE: SettingLiveData<FileViewType> =
        EnumSettingLiveData(
            R.string.pref_key_file_list_view_type, R.string.pref_default_value_file_list_view_type,
            FileViewType::class.java
        )

    val FILE_LIST_SORT_OPTIONS: SettingLiveData<FileSortOptions> =
        ParcelValueSettingLiveData(
            R.string.pref_key_file_list_sort_options,
            FileSortOptions(FileSortOptions.By.NAME, FileSortOptions.Order.ASCENDING, true)
        )

    val CREATE_ARCHIVE_TYPE: SettingLiveData<Int> =
        ResourceIdSettingLiveData(R.string.pref_key_create_archive_type, R.id.zipRadio)

    val FTP_SERVER_ANONYMOUS_LOGIN: SettingLiveData<Boolean> =
        BooleanSettingLiveData(
            R.string.pref_key_ftp_server_anonymous_login,
            R.bool.pref_default_value_ftp_server_anonymous_login
        )

    val FTP_SERVER_USERNAME: SettingLiveData<String> =
        StringSettingLiveData(
            R.string.pref_key_ftp_server_username, R.string.pref_default_value_ftp_server_username
        )

    val FTP_SERVER_PASSWORD: SettingLiveData<String> =
        StringSettingLiveData(
            R.string.pref_key_ftp_server_password, R.string.pref_default_value_empty
        )

    val FTP_SERVER_PORT: SettingLiveData<Int> =
        IntegerSettingLiveData(
            R.string.pref_key_ftp_server_port, R.integer.pref_default_value_ftp_server_port
        )

    val FTP_SERVER_HOME_DIRECTORY: SettingLiveData<Path> =
        ParcelValueSettingLiveData(
            R.string.pref_key_ftp_server_home_directory,
            @Suppress("DEPRECATION")
            Paths.get(Environment.getExternalStorageDirectory().absolutePath)
        )

    val FTP_SERVER_WRITABLE: SettingLiveData<Boolean> =
        BooleanSettingLiveData(
            R.string.pref_key_ftp_server_writable, R.bool.pref_default_value_ftp_server_writable
        )

    val THEME_COLOR: SettingLiveData<ThemeColor> =
        EnumSettingLiveData(
            R.string.pref_key_theme_color, R.string.pref_default_value_theme_color,
            ThemeColor::class.java
        )

    val MATERIAL_DESIGN_3: SettingLiveData<Boolean> =
        BooleanSettingLiveData(
            R.string.pref_key_material_design_3, R.bool.pref_default_value_material_design_3
        )

    val NIGHT_MODE: SettingLiveData<NightMode> =
        EnumSettingLiveData(
            R.string.pref_key_night_mode, R.string.pref_default_value_night_mode,
            NightMode::class.java
        )

    val BLACK_NIGHT_MODE: SettingLiveData<Boolean> =
        BooleanSettingLiveData(
            R.string.pref_key_black_night_mode, R.bool.pref_default_value_black_night_mode
        )

    /** 0 when no background picture is chosen, otherwise changes with every new picture. */
    val BACKGROUND_IMAGE_VERSION: SettingLiveData<Long> =
        LongSettingLiveData(
            R.string.pref_key_background_image_version,
            R.string.pref_default_value_background_image_version
        )

    val FILE_LIST_SPACING: SettingLiveData<FileListSpacing> =
        EnumSettingLiveData(
            R.string.pref_key_file_list_spacing, R.string.pref_default_value_file_list_spacing,
            FileListSpacing::class.java
        )

    val FILE_LIST_DIRECTORY_SIZE: SettingLiveData<Boolean> =
        BooleanSettingLiveData(
            R.string.pref_key_file_list_directory_size,
            R.bool.pref_default_value_file_list_directory_size
        )

    /** Whether the extension of a file is shown in its own column at the right of the list. */
    val FILE_LIST_EXTENSION_COLUMN: SettingLiveData<Boolean> =
        BooleanSettingLiveData(
            R.string.pref_key_file_list_extension_column,
            R.bool.pref_default_value_file_list_extension_column
        )

    /** Whether the chips that filter the files by kind and extension are shown above the list. */
    val FILE_LIST_FILTER_BAR: SettingLiveData<Boolean> =
        BooleanSettingLiveData(
            R.string.pref_key_file_list_filter_bar,
            R.bool.pref_default_value_file_list_filter_bar
        )

    /** Whether search, view and sort are buttons in a bar at the bottom, within reach of the thumb. */
    val FILE_LIST_QUICK_BAR: SettingLiveData<Boolean> =
        BooleanSettingLiveData(
            R.string.pref_key_file_list_quick_bar,
            R.bool.pref_default_value_file_list_quick_bar
        )

    /** Whether pictures and videos in folders marked with .nomedia still get thumbnails. */
    val FILE_LIST_IGNORE_NOMEDIA: SettingLiveData<Boolean> =
        BooleanSettingLiveData(
            R.string.pref_key_file_list_ignore_nomedia,
            R.bool.pref_default_value_file_list_ignore_nomedia
        )

    val IMAGE_OPEN_IN_APP: SettingLiveData<Boolean> =
        BooleanSettingLiveData(
            R.string.pref_key_image_open_in_app, R.bool.pref_default_value_image_open_in_app
        )

    val PDF_OPEN_IN_APP: SettingLiveData<Boolean> =
        BooleanSettingLiveData(
            R.string.pref_key_pdf_open_in_app, R.bool.pref_default_value_pdf_open_in_app
        )

    val VIDEO_OPEN_IN_APP: SettingLiveData<Boolean> =
        BooleanSettingLiveData(
            R.string.pref_key_video_open_in_app, R.bool.pref_default_value_video_open_in_app
        )

    val VIDEO_AUTO_NEXT: SettingLiveData<Boolean> =
        BooleanSettingLiveData(
            R.string.pref_key_video_auto_next, R.bool.pref_default_value_video_auto_next
        )

    val TRANSFER_KEEP_SCREEN_ON: SettingLiveData<Boolean> =
        BooleanSettingLiveData(
            R.string.pref_key_transfer_keep_screen_on,
            R.bool.pref_default_value_transfer_keep_screen_on
        )

    /** Whether the remote storages in the navigation drawer are folded into one line. */
    val NAV_REMOTE_COLLAPSED: SettingLiveData<Boolean> =
        BooleanSettingLiveData(
            R.string.pref_key_nav_remote_collapsed, R.bool.pref_default_value_nav_remote_collapsed
        )

    /** Whether files put on an FTP server go under a temporary name and are checked afterwards. */
    val FTP_UPLOAD_CHECK: SettingLiveData<Boolean> =
        BooleanSettingLiveData(
            R.string.pref_key_ftp_upload_check, R.bool.pref_default_value_ftp_upload_check
        )

    val TRASH_ENABLED: SettingLiveData<Boolean> =
        BooleanSettingLiveData(
            R.string.pref_key_trash_enabled, R.bool.pref_default_value_trash_enabled
        )

    val TRASH_RETENTION: SettingLiveData<TrashRetention> =
        EnumSettingLiveData(
            R.string.pref_key_trash_retention, R.string.pref_default_value_trash_retention,
            TrashRetention::class.java
        )

    val TABS_RESTORE: SettingLiveData<Boolean> =
        BooleanSettingLiveData(
            R.string.pref_key_tabs_restore, R.bool.pref_default_value_tabs_restore
        )

    /** How many folder tabs may be open, not counting the home tab; a number as text. */
    val FILE_LIST_TEXT_SIZE: SettingLiveData<String> =
        StringSettingLiveData(
            R.string.pref_key_file_list_text_size, R.string.pref_default_value_file_list_text_size
        )

    /** "auto" or a percent; how much larger everything is drawn, for big screens. */
    val UI_SCALE: SettingLiveData<String> =
        StringSettingLiveData(R.string.pref_key_ui_scale, R.string.pref_default_value_ui_scale)

    val TABS_MAX: SettingLiveData<String> =
        StringSettingLiveData(R.string.pref_key_tabs_max, R.string.pref_default_value_tabs_max)

    val FILE_LIST_ANIMATION: SettingLiveData<Boolean> =
        BooleanSettingLiveData(
            R.string.pref_key_file_list_animation, R.bool.pref_default_value_file_list_animation
        )

    val FILE_NAME_ELLIPSIZE: SettingLiveData<TextUtils.TruncateAt> =
        EnumSettingLiveData(
            R.string.pref_key_file_name_ellipsize, R.string.pref_default_value_file_name_ellipsize,
            TextUtils.TruncateAt::class.java
        )

    val FILE_NAME_LINES: SettingLiveData<String> =
        StringSettingLiveData(
            R.string.pref_key_file_name_lines, R.string.pref_default_value_file_name_lines
        )

    val STANDARD_DIRECTORY_SETTINGS: SettingLiveData<List<StandardDirectorySettings>> =
        ParcelValueSettingLiveData(R.string.pref_key_standard_directory_settings, emptyList())

    val BOOKMARK_DIRECTORIES: SettingLiveData<List<BookmarkDirectory>> =
        ParcelValueSettingLiveData(
            R.string.pref_key_bookmark_directories, listOf(
                BookmarkDirectory(
                    application.getString(R.string.settings_bookmark_directory_screenshots),
                    Paths.get(
                        File(
                            @Suppress("DEPRECATION")
                            Environment.getExternalStoragePublicDirectory(
                                Environment.DIRECTORY_PICTURES
                            ), EnvironmentCompat2.DIRECTORY_SCREENSHOTS
                        ).absolutePath
                    )
                )
            )
        )

    val ROOT_STRATEGY: SettingLiveData<RootStrategy> =
        EnumSettingLiveData(
            R.string.pref_key_root_strategy, R.string.pref_default_value_root_strategy,
            RootStrategy::class.java
        )

    val ARCHIVE_FILE_NAME_ENCODING: SettingLiveData<String> =
        StringSettingLiveData(
            R.string.pref_key_archive_file_name_encoding,
            R.string.pref_default_value_archive_file_name_encoding
        )

    val OPEN_APK_DEFAULT_ACTION: SettingLiveData<OpenApkDefaultAction> =
        EnumSettingLiveData(
            R.string.pref_key_open_apk_default_action,
            R.string.pref_default_value_open_apk_default_action,
            OpenApkDefaultAction::class.java
        )

    val SHOW_PDF_THUMBNAIL_PRE_28: SettingLiveData<Boolean> = BooleanSettingLiveData(
        R.string.pref_key_show_pdf_thumbnail_pre_28,
        R.bool.pref_default_value_show_pdf_thumbnail_pre_28
    )

    val READ_REMOTE_FILES_FOR_THUMBNAIL: SettingLiveData<Boolean> =
        BooleanSettingLiveData(
            R.string.pref_key_read_remote_files_for_thumbnail,
            R.bool.pref_default_value_read_remote_files_for_thumbnail
        )
}
