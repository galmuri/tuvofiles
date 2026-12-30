package me.zhanghai.android.files.theme.background

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.graphics.ColorUtils
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.util.valueCompat
import java.io.File
import java.io.IOException
import kotlin.math.max

/**
 * The file list background: a picture chosen by the user, or else the default picture put into
 * the assets folder before building, if any. A private copy of a chosen picture is kept so that it
 * stays available after the original is moved or deleted.
 */
object BackgroundImage {
    private const val FILE_NAME = "background_image"
    private const val SAMPLE_SIZE = 16
    private val DEFAULT_ASSET_NAMES = listOf("default_background.png", "default_background.jpg")

    private var cachedVersion: Long? = null
    private var cachedBitmap: Bitmap? = null

    fun getFile(context: Context): File = File(context.filesDir, FILE_NAME)

    /** Copies the picture. Must not be called on the main thread. */
    @Throws(IOException::class)
    fun copyFrom(context: Context, uri: Uri) {
        val temporaryFile = File(context.filesDir, "$FILE_NAME.tmp")
        try {
            val inputStream = context.contentResolver.openInputStream(uri)
                ?: throw IOException("Cannot open $uri")
            inputStream.use { input ->
                temporaryFile.outputStream().use { output -> input.copyTo(output) }
            }
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(temporaryFile.path, options)
            if (options.outWidth <= 0 || options.outHeight <= 0) {
                throw IOException("Not a supported picture: $uri")
            }
            if (!temporaryFile.renameTo(getFile(context))) {
                throw IOException("Cannot save the picture")
            }
        } finally {
            temporaryFile.delete()
        }
    }

    /** Must be called on the main thread after [copyFrom] succeeds. */
    fun onChanged() {
        Settings.BACKGROUND_IMAGE_VERSION.putValue(System.currentTimeMillis())
    }

    /**
     * Puts the picture from a backup in place, or removes the current one if the backup has none.
     * Returns the version to be saved in the settings.
     */
    @Throws(IOException::class)
    fun replace(context: Context, bytes: ByteArray?): Long {
        if (bytes != null) {
            getFile(context).writeBytes(bytes)
        } else {
            getFile(context).delete()
        }
        cachedBitmap = null
        cachedVersion = null
        return if (bytes != null) System.currentTimeMillis() else 0L
    }

    fun remove(context: Context) {
        getFile(context).delete()
        cachedBitmap = null
        cachedVersion = null
        Settings.BACKGROUND_IMAGE_VERSION.putValue(0L)
    }

    /**
     * Returns the night mode whose text color is readable on the picture: light text on a dark
     * picture and dark text on a light one. Returns null if no picture can be loaded.
     */
    fun getNightMode(context: Context): Int? {
        val bitmap = load(context) ?: return null
        val sample = Bitmap.createScaledBitmap(bitmap, SAMPLE_SIZE, SAMPLE_SIZE, true)
        val pixels = IntArray(SAMPLE_SIZE * SAMPLE_SIZE)
        sample.getPixels(pixels, 0, SAMPLE_SIZE, 0, 0, SAMPLE_SIZE, SAMPLE_SIZE)
        // 0.18 is the luminance at which white and black text have about the same contrast.
        val luminance = pixels.map { ColorUtils.calculateLuminance(it) }.average()
        return if (luminance < 0.18) {
            AppCompatDelegate.MODE_NIGHT_YES
        } else {
            AppCompatDelegate.MODE_NIGHT_NO
        }
    }

    /** Returns the picture scaled down to about the screen size, or null if there is none. */
    fun load(context: Context): Bitmap? {
        val version = Settings.BACKGROUND_IMAGE_VERSION.valueCompat
        if (version == cachedVersion) {
            return cachedBitmap
        }
        val displayMetrics = context.resources.displayMetrics
        val targetSize = max(displayMetrics.widthPixels, displayMetrics.heightPixels)
        val bitmap = try {
            if (version != 0L) {
                decode(getFile(context), targetSize)
            } else {
                loadDefault(context, targetSize)
            }
        } catch (e: IOException) {
            e.printStackTrace()
            null
        }
        cachedBitmap = bitmap
        cachedVersion = version
        return bitmap
    }

    @Throws(IOException::class)
    private fun loadDefault(context: Context, targetSize: Int): Bitmap? {
        val assetNames = context.assets.list("").orEmpty()
        val assetName = DEFAULT_ASSET_NAMES.firstOrNull { it in assetNames } ?: return null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            return decode(ImageDecoder.createSource(context.assets, assetName), targetSize)
        }
        return context.assets.open(assetName).use { BitmapFactory.decodeStream(it) }
    }

    @Throws(IOException::class)
    private fun decode(file: File, targetSize: Int): Bitmap? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            return decode(ImageDecoder.createSource(file), targetSize)
        }
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, options)
        options.inSampleSize = max(1, max(options.outWidth, options.outHeight) / targetSize)
        options.inJustDecodeBounds = false
        return BitmapFactory.decodeFile(file.path, options)
    }

    /** ImageDecoder applies the EXIF orientation of photos. */
    @RequiresApi(Build.VERSION_CODES.P)
    @Throws(IOException::class)
    private fun decode(source: ImageDecoder.Source, targetSize: Int): Bitmap =
        ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            val size = max(info.size.width, info.size.height)
            decoder.setTargetSampleSize(max(1, size / targetSize))
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
}
