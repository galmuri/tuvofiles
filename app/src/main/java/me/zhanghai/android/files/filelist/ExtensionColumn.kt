package me.zhanghai.android.files.filelist

import androidx.annotation.ColorRes
import me.zhanghai.android.files.R
import me.zhanghai.android.files.recent.RecentCategory

/**
 * The part of a file name after its last dot, or an empty string when there is none. A leading dot
 * (".bashrc") and a trailing dot do not start an extension; "a.tar.gz" has the extension "gz".
 */
fun String.fileExtensionOrEmpty(): String {
    val dot = lastIndexOf('.')
    return if (dot <= 0 || dot == length - 1) "" else substring(dot + 1)
}

/** The color of the extension column for a category, or null to keep the secondary text color. */
@ColorRes
fun extensionColorRes(category: RecentCategory): Int? = when (category) {
    RecentCategory.PHOTO -> R.color.ext_photo
    RecentCategory.MEDIA -> R.color.ext_media
    RecentCategory.DOCUMENT -> R.color.ext_document
    RecentCategory.DEVELOPMENT -> R.color.ext_development
    RecentCategory.ARCHIVE -> R.color.ext_archive
    RecentCategory.APK -> R.color.ext_apk
    RecentCategory.ALL -> null
}
