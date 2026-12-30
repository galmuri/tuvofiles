/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.compat

import android.system.ErrnoException

// ErrnoException.functionName is not public API, but the message is built as "<function> failed: ...",
// so the name is read from there.
val ErrnoException.functionNameCompat: String
    get() = message?.substringBefore(" failed:", "") ?: ""
