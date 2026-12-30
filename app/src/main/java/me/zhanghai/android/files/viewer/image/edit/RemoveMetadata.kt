package me.zhanghai.android.files.viewer.image.edit

import android.text.format.Formatter
import androidx.exifinterface.media.ExifInterface
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.ByteArrayInputStream
import java8.nio.file.Path
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.R
import me.zhanghai.android.files.provider.common.getLastModifiedTime
import me.zhanghai.android.files.provider.common.setLastModifiedTime
import me.zhanghai.android.files.remote.RemoteGuard
import me.zhanghai.android.files.remote.runWithRemoteWrite
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.trash.Trash
import me.zhanghai.android.files.util.showToast
import me.zhanghai.android.files.util.valueCompat

private class Examined(val result: StripResult, val hasPlace: Boolean, val newName: String)

/**
 * Shows what a picture says about itself, and removes it either in a copy or in the file itself.
 * The picture isn't compressed again, so it stays exactly the same.
 */
fun Fragment.removeImageMetadata(path: Path, onSaved: (Path) -> Unit) {
    val context = requireContext()
    viewLifecycleOwner.lifecycleScope.launch {
        val examined = try {
            withContext(Dispatchers.IO) {
                val bytes = path.readImageBytes()
                val result = stripMetadata(bytes) ?: return@withContext null
                val hasPlace = try {
                    ExifInterface(ByteArrayInputStream(bytes)).latLong != null
                } catch (e: Exception) {
                    e.printStackTrace()
                    false
                }
                val extension = path.fileName.toString().substringAfterLast('.', "jpg")
                Examined(result, hasPlace, path.unusedSiblingName("_clean", extension))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            e.printStackTrace()
            showToast(e.toString())
            return@launch
        } catch (e: OutOfMemoryError) {
            showToast(R.string.image_edit_out_of_memory)
            return@launch
        }
        if (examined == null) {
            MaterialAlertDialogBuilder(context)
                .setTitle(R.string.image_metadata_title)
                .setMessage(R.string.image_metadata_unsupported)
                .setPositiveButton(android.R.string.ok, null)
                .show()
            return@launch
        }
        val result = examined.result
        if (!result.isChanged) {
            MaterialAlertDialogBuilder(context)
                .setTitle(R.string.image_metadata_title)
                .setMessage(R.string.image_metadata_none)
                .setPositiveButton(android.R.string.ok, null)
                .show()
            return@launch
        }
        val found = mutableListOf<String>()
        if (examined.hasPlace) {
            found += getString(R.string.image_metadata_place)
        }
        if (result.hasExif) {
            found += getString(R.string.image_metadata_exif)
        }
        if (result.hasXmp) {
            found += getString(R.string.image_metadata_xmp)
        }
        if (result.hasIptc || result.hasComment) {
            found += getString(R.string.image_metadata_comment)
        }
        if (result.hasOther) {
            found += getString(R.string.image_metadata_other)
        }
        if (result.trailerSize > 0) {
            found += getString(
                R.string.image_metadata_trailer_format,
                Formatter.formatFileSize(context, result.trailerSize.toLong())
            )
        }
        val message = getString(R.string.image_metadata_message) + "\n\n" +
            found.joinToString("\n") { "• $it" }

        fun saveNow(target: Path, replace: Boolean, useTrash: Boolean) {
            val grant = RemoteGuard.currentGrant()
            viewLifecycleOwner.lifecycleScope.launch {
                try {
                    withContext(Dispatchers.IO + NonCancellable) {
                        // Keeps the picture at its place in lists sorted by time.
                        val time = path.getLastModifiedTime()
                        RemoteGuard.withGrant(grant) {
                            writeImageSafely(target, replace, useTrash) { it.write(result.bytes) }
                            try {
                                target.setLastModifiedTime(time)
                            } catch (e: Exception) {
                                e.printStackTrace()
                            }
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    e.printStackTrace()
                    showToast(e.toString())
                    return@launch
                }
                showToast(
                    getString(R.string.image_metadata_removed_format, target.fileName.toString())
                )
                onSaved(target)
            }
        }

        fun save(target: Path, replace: Boolean, useTrash: Boolean) {
            runWithRemoteWrite(listOf(target)) { saveNow(target, replace, useTrash) }
        }

        fun confirmReplacing() {
            val useTrash = Settings.TRASH_ENABLED.valueCompat && Trash.canMove(path)
            MaterialAlertDialogBuilder(context)
                .setMessage(
                    if (useTrash) R.string.image_metadata_replace_trash
                    else R.string.image_metadata_replace
                )
                .setPositiveButton(R.string.image_metadata_in_original) { _, _ ->
                    save(path, true, useTrash)
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }

        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.image_metadata_title)
            .setMessage(message)
            .setPositiveButton(R.string.image_metadata_in_copy) { _, _ ->
                save(path.resolveSibling(examined.newName), false, false)
            }
            .setNeutralButton(R.string.image_metadata_in_original) { _, _ -> confirmReplacing() }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }
}
