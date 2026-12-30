package me.zhanghai.android.files.tools

import java.io.IOException
import java.io.InterruptedIOException
import java8.nio.file.LinkOption
import java8.nio.file.Path
import java8.nio.file.attribute.BasicFileAttributes
import me.zhanghai.android.files.provider.common.newDirectoryStream
import me.zhanghai.android.files.provider.common.readAttributes

/**
 * Visits everything below [root], folders before what they contain. Links aren't followed.
 *
 * @param excludes names that are left out together with what they contain
 * @param onError called for a file or folder below [root] that can't be read
 */
@Throws(IOException::class)
fun walkFolder(
    root: Path,
    excludes: NamePatterns,
    checkCancelled: () -> Unit,
    onError: (Path, IOException) -> Unit,
    visit: (path: Path, relativePath: String, attributes: BasicFileAttributes) -> Unit
) {
    fun walk(directory: Path, prefix: String) {
        checkCancelled()
        val children = try {
            directory.newDirectoryStream().use { stream -> stream.toList() }
        } catch (e: InterruptedIOException) {
            throw e
        } catch (e: IOException) {
            if (prefix.isEmpty()) {
                throw e
            }
            onError(directory, e)
            return
        }
        for (child in children) {
            checkCancelled()
            val name = child.fileName?.toString() ?: continue
            if (excludes.matches(name)) {
                continue
            }
            val attributes = try {
                child.readAttributes(BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
            } catch (e: InterruptedIOException) {
                throw e
            } catch (e: IOException) {
                onError(child, e)
                continue
            }
            if (attributes.isSymbolicLink) {
                continue
            }
            visit(child, prefix + name, attributes)
            if (attributes.isDirectory) {
                walk(child, "$prefix$name/")
            }
        }
    }
    walk(root, "")
}
