/*
 * Copyright (c) 2023 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

/** The ordinal is saved in the settings, so new types must be added at the end. */
enum class FileViewType {
    /** Details, medium size. */
    LIST,
    /** Large icons. */
    GRID,
    LIST_LARGE,
    LIST_SMALL,
    GRID_MEDIUM,
    GRID_SMALL;

    val isGrid: Boolean
        get() = this == GRID || this == GRID_MEDIUM || this == GRID_SMALL
}
