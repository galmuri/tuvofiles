package me.zhanghai.android.files.tabs

/** What a tab shows, for the icon in the tab bar. */
enum class TabKind {
    HOME,
    INTERNAL,
    SD_CARD,
    REMOTE,
    CLOUD,
    ARCHIVE,
    FOLDER
}

fun findTabKind(pathUri: String?): TabKind {
    if (pathUri == null) {
        return TabKind.HOME
    }
    return when (pathUri.substringBefore(':', "").lowercase()) {
        "ftp", "ftps", "sftp", "smb", "dav", "davs" -> TabKind.REMOTE
        "dropbox", "gdrive" -> TabKind.CLOUD
        "archive" -> TabKind.ARCHIVE
        "file" -> {
            val path = pathUri.removePrefix("file://")
            when {
                path == "/sdcard" || path.startsWith("/sdcard/") ||
                    path.startsWith("/storage/emulated/") || path.startsWith("/storage/self/") ->
                    TabKind.INTERNAL
                path.startsWith("/storage/") -> TabKind.SD_CARD
                else -> TabKind.FOLDER
            }
        }
        else -> TabKind.FOLDER
    }
}
