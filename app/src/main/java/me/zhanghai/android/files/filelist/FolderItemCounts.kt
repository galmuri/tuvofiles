package me.zhanghai.android.files.filelist

import android.os.Handler
import android.os.Looper
import android.util.LruCache
import java.io.File
import java.util.concurrent.Executors

/** How many folders and files a local folder holds, counted away from the screen's thread. */
object FolderItemCounts {
    private class Count(val modified: Long, val folders: Int, val files: Int)

    private val cache = LruCache<String, Count>(500)

    private val executor = Executors.newSingleThreadExecutor()

    private val handler = Handler(Looper.getMainLooper())

    /** Not called when the folder can't be read. */
    fun get(path: String, onCounted: (folders: Int, files: Int) -> Unit) {
        executor.execute {
            val directory = File(path)
            val modified = directory.lastModified()
            var count = cache.get(path)
            if (count == null || count.modified != modified) {
                // Hidden ones are left out, as they are in the list unless asked for.
                val children = directory.listFiles()?.filterNot { it.name.startsWith(".") }
                    ?: return@execute
                val folders = children.count { it.isDirectory }
                count = Count(modified, folders, children.size - folders)
                cache.put(path, count)
            }
            val result = count
            handler.post { onCounted(result.folders, result.files) }
        }
    }
}
