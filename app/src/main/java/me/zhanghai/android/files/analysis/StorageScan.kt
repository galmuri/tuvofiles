package me.zhanghai.android.files.analysis

import java.io.File
import java.io.IOException
import java.util.PriorityQueue

// Adding up what takes the space of a folder. Nothing here depends on Android.

class FileEntry(val file: File, val size: Long, val modified: Long)

/** A folder with the size of everything in it. */
class DirNode(val file: File, val parent: DirNode?) {
    var size = 0L
    var fileCount = 0L
    var dirCount = 0L
    var isUnreadable = false
    val dirs = ArrayList<DirNode>()

    /** The largest files directly in this folder. */
    var files: List<FileEntry> = emptyList()

    /** What is directly in this folder and not among the files above. */
    var restSize = 0L
    var restCount = 0L
}

class StorageScan(val root: DirNode, val biggest: List<FileEntry>)

private const val FILES_PER_FOLDER = 300
private const val BIGGEST_COUNT = 300

/**
 * Walks through everything below [root]. Links are not followed. Folders that can't be read count
 * as empty and are marked.
 *
 * @param onProgress called now and then with the number of files seen and their total size
 */
fun scanStorage(
    root: File,
    checkCancelled: () -> Unit = {},
    onProgress: (Long, Long) -> Unit = { _, _ -> }
): StorageScan {
    val top = DirNode(root, null)
    val order = ArrayList<DirNode>()
    val stack = ArrayDeque<DirNode>()
    stack.addLast(top)
    // The smallest of the biggest files is on top, to be thrown out first.
    val biggest = PriorityQueue<FileEntry>(compareBy { it.size })
    var seen = 0L
    var total = 0L
    while (stack.isNotEmpty()) {
        checkCancelled()
        val node = stack.removeLast()
        order.add(node)
        val children = node.file.listFiles()
        if (children == null) {
            node.isUnreadable = true
            continue
        }
        val own = ArrayList<FileEntry>()
        for (child in children) {
            if (child.isDirectory) {
                if (isLink(child)) {
                    continue
                }
                val childNode = DirNode(child, node)
                node.dirs.add(childNode)
                stack.addLast(childNode)
            } else {
                val size = child.length()
                val entry = FileEntry(child, size, child.lastModified())
                own.add(entry)
                node.size += size
                ++node.fileCount
                total += size
                if (size > 0 && (biggest.size < BIGGEST_COUNT || size > biggest.peek()!!.size)) {
                    biggest.add(entry)
                    if (biggest.size > BIGGEST_COUNT) {
                        biggest.poll()
                    }
                }
            }
        }
        seen += own.size
        if (own.size > FILES_PER_FOLDER) {
            own.sortByDescending { it.size }
            val kept = own.subList(0, FILES_PER_FOLDER)
            node.restSize = own.subList(FILES_PER_FOLDER, own.size).sumOf { it.size }
            node.restCount = (own.size - FILES_PER_FOLDER).toLong()
            node.files = ArrayList(kept)
        } else {
            own.sortByDescending { it.size }
            node.files = own
        }
        if (order.size % 100 == 0) {
            onProgress(seen, total)
        }
    }
    // Children come after their parent, so going backwards adds up from the bottom.
    for (node in order.asReversed()) {
        val parent = node.parent ?: continue
        parent.size += node.size
        parent.fileCount += node.fileCount
        parent.dirCount += node.dirCount + 1
    }
    for (node in order) {
        node.dirs.sortByDescending { it.size }
    }
    return StorageScan(top, biggest.sortedByDescending { it.size })
}

private fun isLink(directory: File): Boolean =
    try {
        directory.canonicalPath != File(directory.parentFile?.canonicalPath, directory.name).path
    } catch (e: IOException) {
        true
    }
