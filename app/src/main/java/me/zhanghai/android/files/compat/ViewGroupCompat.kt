/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.compat

import android.graphics.PointF
import android.view.View
import android.view.ViewGroup

/** Whether a point in this view's coordinates is inside the child, as ViewGroup does it. */
fun ViewGroup.isTransformedTouchPointInViewCompat(
    x: Float,
    y: Float,
    child: View,
    outLocalPoint: PointF?
): Boolean {
    val point = floatArrayOf(x + scrollX - child.left, y + scrollY - child.top)
    if (!child.matrix.isIdentity) {
        val inverse = android.graphics.Matrix()
        if (child.matrix.invert(inverse)) {
            inverse.mapPoints(point)
        }
    }
    val isInside = point[0] >= 0f && point[1] >= 0f &&
        point[0] < child.width && point[1] < child.height
    if (isInside && outLocalPoint != null) {
        outLocalPoint.set(point[0], point[1])
    }
    return isInside
}
