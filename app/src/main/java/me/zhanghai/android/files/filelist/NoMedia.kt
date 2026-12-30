package me.zhanghai.android.files.filelist

import android.content.Context
import android.os.SystemClock
import java8.nio.file.Path
import me.zhanghai.android.files.R
import me.zhanghai.android.files.file.FileItem
import me.zhanghai.android.files.file.isImage
import me.zhanghai.android.files.file.isMedia
import me.zhanghai.android.files.provider.linux.isLinuxPath
import me.zhanghai.android.files.provider.linux.media.MediaScanner
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.trash.Trash
import me.zhanghai.android.files.util.showToast
import me.zhanghai.android.files.util.valueCompat
import java.io.File
import java.io.IOException

/** The .nomedia file, which tells gallery and music apps to skip a folder and its subfolders. */
object NoMedia {
    private const val FILE_NAME = ".nomedia"
    private const val CACHE_MILLIS = 3000L

    private class Cached(val time: Long, val isHidden: Boolean)

    // Only used on the main thread, while binding list items.
    private val cache = mutableMapOf<String, Cached>()

    fun clearCache() {
        cache.clear()
    }

    /** Whether the user wants no thumbnail for this file because of a .nomedia file. */
    fun isThumbnailHidden(file: FileItem): Boolean {
        if (Settings.FILE_LIST_IGNORE_NOMEDIA.valueCompat) {
            return false
        }
        val path = file.path
        if (!path.isLinuxPath || !(file.mimeType.isImage || file.mimeType.isMedia)) {
            return false
        }
        val directory = path.toFile().parentFile ?: return false
        val now = SystemClock.elapsedRealtime()
        cache[directory.path]?.let {
            if (now - it.time < CACHE_MILLIS) {
                return it.isHidden
            }
        }
        val isHidden = findMarkedDirectory(directory) != null
        cache[directory.path] = Cached(now, isHidden)
        return isHidden
    }

    private fun findMarkedDirectory(directory: File): File? =
        generateSequence(directory) { it.parentFile }.firstOrNull { isMarked(it) }

    fun isMarked(directory: File): Boolean = File(directory, FILE_NAME).exists()

    /** Only folders on shared storage, but not a whole volume, can be marked. */
    fun canMark(path: Path): Boolean {
        if (!path.isLinuxPath) {
            return false
        }
        val file = path.toFile()
        val volumeRoot = Trash.getVolumeRoot(file) ?: return false
        return file != volumeRoot && Trash.DIRECTORY_NAME !in file.path.split('/')
    }

    fun setHidden(context: Context, directory: File, isHidden: Boolean) {
        val marker = File(directory, FILE_NAME)
        val isChanged = try {
            if (isHidden) {
                marker.createNewFile() || marker.exists()
            } else {
                !marker.exists() || marker.delete()
            }
        } catch (e: IOException) {
            e.printStackTrace()
            false
        }
        if (!isChanged) {
            context.showToast(R.string.gallery_change_failed)
            return
        }
        MediaScanner.scan(marker, !isHidden)
        // Scanning the folder updates what gallery apps know about the files inside.
        MediaScanner.scan(directory)
        val messageRes = when {
            isHidden -> R.string.gallery_hidden_done
            findMarkedDirectory(directory) != null -> R.string.gallery_still_hidden
            else -> R.string.gallery_shown_done
        }
        context.showToast(messageRes)
    }
}
