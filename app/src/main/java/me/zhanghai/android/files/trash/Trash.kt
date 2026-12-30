package me.zhanghai.android.files.trash

import android.content.Context
import java8.nio.file.FileVisitResult
import java8.nio.file.Files
import java8.nio.file.Path
import java8.nio.file.Paths
import java8.nio.file.SimpleFileVisitor
import java8.nio.file.attribute.BasicFileAttributes
import me.zhanghai.android.files.provider.common.delete
import me.zhanghai.android.files.provider.linux.isLinuxPath
import me.zhanghai.android.files.provider.linux.media.MediaScanner
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * A recycle bin in a hidden folder at the root of each shared storage volume. Moving there is only
 * a rename within the volume, so it is immediate and needs no extra space. The functions here do
 * file system work and should not be called on the main thread when avoidable.
 */
object Trash {
    const val DIRECTORY_NAME = ".MyFilesTrash"
    private const val INFO_NAME = "info.json"
    private const val CONTENT_NAME = "content"
    private const val KEY_PATH = "path"
    private const val KEY_TIME = "deletedTime"

    private val VOLUME_ROOT_REGEX =
        Regex("^(/storage/emulated/\\d+|/storage/(?!emulated(?:/|$)|self(?:/|$))[^/]+)(?=/|$)")

    class Entry(
        /** The folder holding the deleted file and its information. */
        val directory: File,
        val file: File,
        val originalPath: String,
        val deletedTime: Long
    )

    fun getVolumeRoot(file: File): File? =
        VOLUME_ROOT_REGEX.find(file.absolutePath)?.let { File(it.value) }

    /** Remote files, archives, system files and the trash itself can only be deleted for good. */
    fun canMove(path: Path): Boolean = path.isLinuxPath && canMove(path.toFile())

    private fun canMove(file: File): Boolean {
        val volumeRoot = getVolumeRoot(file) ?: return false
        val names = file.absolutePath.removePrefix(volumeRoot.path).split('/')
            .filter { it.isNotEmpty() }
        if (names.isEmpty() || ".." in names || names.first() == DIRECTORY_NAME) {
            return false
        }
        // Android does not allow moving the private folders of other apps.
        if (names.first() == "Android" && (names.size == 1 || names[1] != "media")) {
            return false
        }
        return true
    }

    /** Returns false, leaving the file where it is, if it cannot be moved. */
    fun move(file: File): Boolean {
        if (!canMove(file)) {
            return false
        }
        val volumeRoot = getVolumeRoot(file)!!
        val trashDirectory = File(volumeRoot, DIRECTORY_NAME)
        val time = System.currentTimeMillis()
        val directory = File(trashDirectory, "$time-${UUID.randomUUID().toString().take(8)}")
        val contentDirectory = File(directory, CONTENT_NAME)
        val infoFile = File(directory, INFO_NAME)
        val target = File(contentDirectory, file.name)
        try {
            if (!contentDirectory.mkdirs()) {
                return false
            }
            // Keeps deleted pictures out of gallery apps.
            File(trashDirectory, ".nomedia").createNewFile()
            infoFile.writeText(
                JSONObject().put(KEY_PATH, file.absolutePath).put(KEY_TIME, time).toString()
            )
            if (file.renameTo(target)) {
                MediaScanner.scan(file, true)
                return true
            }
        } catch (e: IOException) {
            e.printStackTrace()
        } catch (e: JSONException) {
            e.printStackTrace()
        }
        removeEmptyEntry(directory)
        return false
    }

    // File.delete() only removes empty folders, so nothing can be lost here.
    private fun removeEmptyEntry(directory: File) {
        File(directory, INFO_NAME).delete()
        File(directory, CONTENT_NAME).delete()
        directory.delete()
    }

    private fun getVolumeRoots(context: Context): List<File> =
        context.getExternalFilesDirs(null).filterNotNull()
            .mapNotNull { getVolumeRoot(it) }
            .distinct()

    /** Returns the deleted files of all volumes, the most recently deleted first. */
    fun list(context: Context): List<Entry> =
        getVolumeRoots(context)
            .flatMap { File(it, DIRECTORY_NAME).listFiles()?.toList().orEmpty() }
            .mapNotNull { readEntry(it) }
            .sortedByDescending { it.deletedTime }

    private fun readEntry(directory: File): Entry? {
        val file = File(directory, CONTENT_NAME).listFiles()?.singleOrNull() ?: return null
        return try {
            val info = JSONObject(File(directory, INFO_NAME).readText())
            Entry(directory, file, info.getString(KEY_PATH), info.getLong(KEY_TIME))
        } catch (e: IOException) {
            e.printStackTrace()
            null
        } catch (e: JSONException) {
            e.printStackTrace()
            null
        }
    }

    /**
     * Moves the file back to where it was, adding a number to its name if that is taken. Returns
     * the restored file, or null if it could not be restored.
     */
    fun restore(entry: Entry): File? {
        val originalFile = File(entry.originalPath)
        if (!canMove(originalFile)
            || getVolumeRoot(originalFile) != getVolumeRoot(entry.directory)) {
            return null
        }
        val parent = originalFile.parentFile ?: return null
        if (!parent.isDirectory && !parent.mkdirs()) {
            return null
        }
        val target = getUnusedFile(originalFile, entry.file.isDirectory)
        if (!entry.file.renameTo(target)) {
            return null
        }
        removeEmptyEntry(entry.directory)
        MediaScanner.scan(target)
        return target
    }

    private fun getUnusedFile(file: File, isDirectory: Boolean): File {
        if (!file.exists()) {
            return file
        }
        val name = file.name
        val dotIndex = name.lastIndexOf('.')
        val hasExtension = !isDirectory && dotIndex > 0
        val baseName = if (hasExtension) name.substring(0, dotIndex) else name
        val extension = if (hasExtension) name.substring(dotIndex) else ""
        var number = 1
        while (true) {
            val candidate = File(file.parentFile, "$baseName ($number)$extension")
            if (!candidate.exists()) {
                return candidate
            }
            ++number
        }
    }

    /** Symbolic links are deleted themselves and never followed. */
    fun deletePermanently(entry: Entry): Boolean =
        try {
            Files.walkFileTree(
                Paths.get(entry.directory.path), object : SimpleFileVisitor<Path>() {
                    override fun visitFile(
                        file: Path,
                        attributes: BasicFileAttributes
                    ): FileVisitResult {
                        file.delete()
                        return FileVisitResult.CONTINUE
                    }

                    override fun postVisitDirectory(
                        directory: Path,
                        exception: IOException?
                    ): FileVisitResult {
                        if (exception != null) {
                            throw exception
                        }
                        directory.delete()
                        return FileVisitResult.CONTINUE
                    }
                }
            )
            true
        } catch (e: IOException) {
            e.printStackTrace()
            false
        }

    fun getSize(entry: Entry): Long {
        var size = 0L
        try {
            Files.walkFileTree(
                Paths.get(entry.file.path), object : SimpleFileVisitor<Path>() {
                    override fun visitFile(
                        file: Path,
                        attributes: BasicFileAttributes
                    ): FileVisitResult {
                        size += attributes.size()
                        return FileVisitResult.CONTINUE
                    }

                    override fun visitFileFailed(
                        file: Path,
                        exception: IOException
                    ): FileVisitResult = FileVisitResult.CONTINUE
                }
            )
        } catch (e: IOException) {
            e.printStackTrace()
        }
        return size
    }

    fun deleteOlderThan(context: Context, days: Int) {
        val limit = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(days.toLong())
        list(context).filter { it.deletedTime < limit }.forEach { deletePermanently(it) }
    }
}
