package me.zhanghai.android.files.viewer.image.edit

import kotlin.math.max
import kotlin.math.roundToInt

// Nothing here depends on Android.

/** A part of a picture, as fractions of its width and height. */
data class CropArea(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val isFull: Boolean
        get() = left <= 0f && top <= 0f && right >= 1f && bottom >= 1f

    val width: Float
        get() = right - left

    val height: Float
        get() = bottom - top

    /** The same part after turning the picture clockwise by a multiple of 90 degrees. */
    fun rotate(degrees: Int): CropArea =
        when (((degrees % 360) + 360) % 360) {
            90 -> CropArea(1 - bottom, left, 1 - top, right)
            180 -> CropArea(1 - right, 1 - bottom, 1 - left, 1 - top)
            270 -> CropArea(top, 1 - right, bottom, 1 - left)
            else -> this
        }

    /** The same part after mirroring the picture left to right. */
    fun mirror(): CropArea = CropArea(1 - right, top, 1 - left, bottom)

    companion object {
        val FULL = CropArea(0f, 0f, 1f, 1f)
    }
}

class PixelArea(val x: Int, val y: Int, val width: Int, val height: Int)

fun CropArea.toPixels(width: Int, height: Int): PixelArea {
    val x = (left * width).roundToInt().coerceIn(0, width - 1)
    val y = (top * height).roundToInt().coerceIn(0, height - 1)
    val right = (right * width).roundToInt().coerceIn(x + 1, width)
    val bottom = (bottom * height).roundToInt().coerceIn(y + 1, height)
    return PixelArea(x, y, right - x, bottom - y)
}

/**
 * The size of the result, from the size of the picture as it is shown.
 *
 * @param longEdge the largest allowed width or height, or 0 to keep the size
 */
fun outputSize(width: Int, height: Int, crop: CropArea, longEdge: Int): Pair<Int, Int> {
    val area = crop.toPixels(width, height)
    val longest = max(area.width, area.height)
    if (longEdge <= 0 || longest <= longEdge) {
        return area.width to area.height
    }
    val scale = longEdge.toDouble() / longest
    return (area.width * scale).roundToInt().coerceAtLeast(1) to
        (area.height * scale).roundToInt().coerceAtLeast(1)
}

/**
 * How much a picture can be shrunk while being read, as a power of 2.
 *
 * @param needed the part of the original resolution that the result needs, at most 1
 */
fun sampleSize(width: Int, height: Int, needed: Double, maxPixels: Long): Int {
    var sample = 1
    while (needed * sample * 2 <= 1.0) {
        sample *= 2
    }
    while ((width.toLong() / sample) * (height.toLong() / sample) > maxPixels) {
        sample *= 2
    }
    return sample
}
