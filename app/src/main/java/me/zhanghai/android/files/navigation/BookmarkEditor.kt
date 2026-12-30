package me.zhanghai.android.files.navigation

import androidx.recyclerview.widget.RecyclerView

/** Lets a navigation list select and reorder bookmarks in place. */
interface BookmarkEditor {
    val isEditing: Boolean

    fun isSelected(id: Long): Boolean

    fun toggleSelected(id: Long)

    fun toggleEditing()

    fun onBookmarkLongClick(holder: RecyclerView.ViewHolder, id: Long)
}
