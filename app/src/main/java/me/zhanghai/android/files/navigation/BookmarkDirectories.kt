/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.navigation

import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.util.removeFirst
import me.zhanghai.android.files.util.valueCompat

object BookmarkDirectories {
    fun add(bookmarkDirectory: BookmarkDirectory) {
        val bookmarkDirectories = Settings.BOOKMARK_DIRECTORIES.valueCompat.toMutableList()
            .apply { add(bookmarkDirectory) }
        Settings.BOOKMARK_DIRECTORIES.putValue(bookmarkDirectories)
    }

    fun move(fromPosition: Int, toPosition: Int) {
        val bookmarkDirectories = Settings.BOOKMARK_DIRECTORIES.valueCompat.toMutableList()
            .apply { add(toPosition, removeAt(fromPosition)) }
        Settings.BOOKMARK_DIRECTORIES.putValue(bookmarkDirectories)
    }

    fun replace(bookmarkDirectory: BookmarkDirectory) {
        val bookmarkDirectories = Settings.BOOKMARK_DIRECTORIES.valueCompat.toMutableList()
            .apply { this[indexOfFirst { it.id == bookmarkDirectory.id }] = bookmarkDirectory }
        Settings.BOOKMARK_DIRECTORIES.putValue(bookmarkDirectories)
    }

    /** Puts the bookmarks in the order of [ids]. */
    fun reorder(ids: List<Long>) {
        val current = Settings.BOOKMARK_DIRECTORIES.valueCompat
        val byId = current.associateBy { it.id }
        val reordered = ids.mapNotNull { byId[it] } + current.filterNot { it.id in ids }
        if (reordered != current) {
            Settings.BOOKMARK_DIRECTORIES.putValue(reordered)
        }
    }

    /** Brings back removed bookmarks, keeping the ones added since [previous]. */
    fun restore(previous: List<BookmarkDirectory>) {
        val previousIds = previous.mapTo(mutableSetOf()) { it.id }
        val added = Settings.BOOKMARK_DIRECTORIES.valueCompat.filterNot { it.id in previousIds }
        Settings.BOOKMARK_DIRECTORIES.putValue(previous + added)
    }

    fun removeAll(ids: Set<Long>) {
        val bookmarkDirectories = Settings.BOOKMARK_DIRECTORIES.valueCompat
            .filterNot { it.id in ids }
        Settings.BOOKMARK_DIRECTORIES.putValue(bookmarkDirectories)
    }

    fun remove(bookmarkDirectory: BookmarkDirectory) {
        val bookmarkDirectories = Settings.BOOKMARK_DIRECTORIES.valueCompat.toMutableList()
            .apply { removeFirst { it.id == bookmarkDirectory.id } }
        Settings.BOOKMARK_DIRECTORIES.putValue(bookmarkDirectories)
    }
}
