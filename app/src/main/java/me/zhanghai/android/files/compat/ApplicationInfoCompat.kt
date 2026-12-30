/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.compat

import android.content.pm.ApplicationInfo
import java.io.File

// The version code of an ApplicationInfo is not public API. This is only used to tell apart icons
// in a cache, so the time the APK was last changed does as well, as it changes with each update.
val ApplicationInfo.longVersionCodeCompat: Long
    get() = sourceDir?.let { File(it).lastModified() } ?: 0L
