package me.zhanghai.android.files.tabs

import android.os.Parcelable
import java8.nio.file.Path
import java8.nio.file.Paths
import kotlinx.parcelize.Parcelize
import java.net.URI

/** One page of the tab bar. The home tab has no folder. */
@Parcelize
data class TabSpec(
    val id: Long,
    /** The folder shown at present, as a URI. */
    var pathUri: String?,
    var title: String,
    /** A pinned tab is never replaced or closed to make room for another one. */
    var isPinned: Boolean = false
) : Parcelable {
    /** Null for the home tab, and for a folder that can no longer be understood. */
    val path: Path?
        get() = pathUri?.let {
            try {
                Paths.get(URI(it))
            } catch (e: Exception) {
                e.printStackTrace()
                null
            }
        }
}
