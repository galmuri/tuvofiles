package me.zhanghai.android.files.viewer.image

import android.content.Context
import android.graphics.BitmapFactory
import android.text.format.Formatter
import androidx.exifinterface.media.ExifInterface
import java8.nio.file.Path
import java8.nio.file.attribute.BasicFileAttributes
import me.zhanghai.android.files.R
import me.zhanghai.android.files.file.formatLong
import me.zhanghai.android.files.file.lastModifiedInstant
import me.zhanghai.android.files.fileproperties.image.getAttributeDoubleOrNull
import me.zhanghai.android.files.fileproperties.image.getAttributeIntOrNull
import me.zhanghai.android.files.fileproperties.image.getAttributeNotBlank
import me.zhanghai.android.files.fileproperties.image.inferDateTimeOriginal
import me.zhanghai.android.files.provider.common.newInputStream
import me.zhanghai.android.files.provider.common.readAttributes
import kotlin.math.roundToInt

/** Describes a picture in a few lines of text. Reads the file, so not for the main thread. */
fun Path.loadImageDetails(context: Context): String {
    val attributes = readAttributes(BasicFileAttributes::class.java)
    val lines = mutableListOf<String>()
    fun add(labelRes: Int, value: String) {
        lines += "${context.getString(labelRes)}: $value"
    }

    add(R.string.image_details_name, fileName.toString())
    parent?.let { add(R.string.image_details_folder, it.toString()) }
    add(R.string.image_details_size, Formatter.formatFileSize(context, attributes.size()))
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    newInputStream().buffered().use { BitmapFactory.decodeStream(it, null, options) }
    if (options.outWidth > 0 && options.outHeight > 0) {
        add(
            R.string.file_properties_media_dimensions, context.getString(
                R.string.file_properties_media_dimensions_format, options.outWidth,
                options.outHeight
            )
        )
    }
    add(R.string.image_details_modified, attributes.lastModifiedInstant.formatLong())
    try {
        newInputStream().buffered().use {
            val exif = ExifInterface(it)
            exif.inferDateTimeOriginal(attributes.lastModifiedInstant)?.let { dateTime ->
                add(R.string.file_properties_media_date_time, dateTime.formatLong())
            }
            val make = exif.getAttributeNotBlank(ExifInterface.TAG_MAKE)
            val model = exif.getAttributeNotBlank(ExifInterface.TAG_MODEL)
            val camera = listOfNotNull(make.takeUnless { make != null &&
                model?.startsWith(make, true) == true }, model).joinToString(" ")
            if (camera.isNotEmpty()) {
                add(R.string.file_properties_image_equipment, camera)
            }
            exif.getAttributeDoubleOrNull(ExifInterface.TAG_F_NUMBER)?.let { value ->
                add(
                    R.string.file_properties_image_f_number,
                    context.getString(R.string.file_properties_image_f_number_format, value)
                )
            }
            exif.getAttributeDoubleOrNull(ExifInterface.TAG_EXPOSURE_TIME)?.let { seconds ->
                if (seconds > 0) {
                    val text = if (seconds < 1) {
                        "1/${(1 / seconds).roundToInt()}"
                    } else {
                        ((seconds * 10).roundToInt() / 10.0).toString()
                    }
                    add(R.string.file_properties_image_shutter_speed, text)
                }
            }
            exif.getAttributeDoubleOrNull(ExifInterface.TAG_FOCAL_LENGTH)?.let { value ->
                add(
                    R.string.file_properties_image_focal_length,
                    context.getString(R.string.file_properties_image_focal_length_format, value)
                )
            }
            exif.getAttributeIntOrNull(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY)?.let { value ->
                add(
                    R.string.file_properties_image_photographic_sensitivity, context.getString(
                        R.string.file_properties_image_photographic_sensitivity_format, value
                    )
                )
            }
            exif.latLong?.let { coordinates ->
                add(
                    R.string.file_properties_media_coordinates, context.getString(
                        R.string.file_properties_media_coordinates_format, coordinates[0],
                        coordinates[1]
                    )
                )
            }
        }
    } catch (e: Exception) {
        // Many formats don't carry any EXIF data.
        e.printStackTrace()
    }
    return lines.joinToString("\n")
}

/** Where the picture was taken as {latitude, longitude}, or null. Reads the file, so not for the main thread. */
fun Path.loadImageCoordinates(): DoubleArray? =
    try {
        newInputStream().buffered().use { ExifInterface(it).latLong }
    } catch (e: Exception) {
        null
    }
