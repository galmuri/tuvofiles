package me.zhanghai.android.files.viewer.image.edit

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.io.IOException
import java8.nio.file.Path
import kotlin.math.max
import me.zhanghai.android.files.provider.common.newInputStream

// All of these read files, so not for the main thread.

private const val PREVIEW_SIZE = 2048

class SourceImage(
    /** As stored in the file. */
    val width: Int,
    val height: Int,
    val mimeType: String,
    /** How the stored pixels must be mirrored and then turned to be shown. */
    val isMirrored: Boolean,
    val degrees: Int,
    /** A smaller copy, already the right way up. */
    val preview: Bitmap
)

private fun Path.decode(options: BitmapFactory.Options): Bitmap? =
    newInputStream().buffered().use { BitmapFactory.decodeStream(it, null, options) }

private fun Bitmap.transform(isMirrored: Boolean, degrees: Int): Bitmap {
    if (!isMirrored && degrees % 360 == 0) {
        return this
    }
    val matrix = Matrix()
    if (isMirrored) {
        matrix.postScale(-1f, 1f)
    }
    matrix.postRotate(degrees.toFloat())
    return Bitmap.createBitmap(this, 0, 0, width, height, matrix, true)
}

fun Bitmap.turned(degrees: Int): Bitmap = transform(false, degrees)

/** @return null if the picture can't be read */
fun Path.loadSourceImage(): SourceImage? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    decode(bounds)
    val width = bounds.outWidth
    val height = bounds.outHeight
    val mimeType = bounds.outMimeType
    if (width <= 0 || height <= 0 || mimeType == null) {
        return null
    }
    var isMirrored = false
    var degrees = 0
    // Other formats are already turned while being read.
    if (mimeType == "image/jpeg") {
        newInputStream().buffered().use {
            val exif = ExifInterface(it)
            isMirrored = exif.isFlipped
            degrees = exif.rotationDegrees
        }
    }
    var sample = 1
    while (max(width, height) / sample > PREVIEW_SIZE) {
        sample *= 2
    }
    val preview = decode(BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
    return SourceImage(
        width, height, mimeType, isMirrored, degrees, preview.transform(isMirrored, degrees)
    )
}

/**
 * Makes the edited picture and writes it into a file.
 *
 * @param userDegrees how far the user turned the picture as it was shown
 * @param crop the part to keep, of the turned picture
 * @return the size of the result
 */
fun Path.renderImage(
    source: SourceImage,
    userDegrees: Int,
    crop: CropArea,
    longEdge: Int,
    format: Bitmap.CompressFormat,
    quality: Int,
    output: File
): Pair<Int, Int> {
    val degrees = (source.degrees + userDegrees) % 360
    val isSideways = degrees % 180 != 0
    val shownWidth = if (isSideways) source.height else source.width
    val shownHeight = if (isSideways) source.width else source.height
    val cropPixels = crop.toPixels(shownWidth, shownHeight)
    val (outputWidth, outputHeight) = outputSize(shownWidth, shownHeight, crop, longEdge)
    val needed = max(outputWidth, outputHeight).toDouble() /
        max(cropPixels.width, cropPixels.height)
    // Reading and the result must both fit in memory, at 4 bytes per pixel.
    val maxPixels = Runtime.getRuntime().maxMemory() / 12
    val sample = sampleSize(source.width, source.height, needed, maxPixels)
    val bitmap = decode(BitmapFactory.Options().apply { inSampleSize = sample })
        ?: throw IOException("The picture can't be read")
    var storedCrop = crop.rotate(360 - degrees)
    if (source.isMirrored) {
        storedCrop = storedCrop.mirror()
    }
    val area = storedCrop.toPixels(bitmap.width, bitmap.height)
    val turnedWidth = if (isSideways) area.height else area.width
    val turnedHeight = if (isSideways) area.width else area.height
    var scaleX = outputWidth.toFloat() / turnedWidth
    var scaleY = outputHeight.toFloat() / turnedHeight
    // Never enlarge, even if the picture had to be read smaller to fit in memory.
    if (scaleX > 1.02f || scaleY > 1.02f) {
        scaleX = 1f
        scaleY = 1f
    }
    val matrix = Matrix()
    if (source.isMirrored) {
        matrix.postScale(-1f, 1f)
    }
    matrix.postRotate(degrees.toFloat())
    matrix.postScale(scaleX, scaleY)
    val result =
        Bitmap.createBitmap(bitmap, area.x, area.y, area.width, area.height, matrix, true)
    if (result !== bitmap) {
        bitmap.recycle()
    }
    val size = result.width to result.height
    output.outputStream().use {
        if (!result.compress(format, quality, it)) {
            throw IOException("The picture can't be written")
        }
    }
    result.recycle()
    return size
}
