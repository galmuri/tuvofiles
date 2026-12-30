package me.zhanghai.android.files.viewer.hwp

import me.zhanghai.android.files.viewer.ViewerDialogBuilder
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.net.Uri
import android.os.Build
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.annotation.RequiresApi
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.exifinterface.media.ExifInterface
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File
import java.io.IOException
import kotlin.math.max
import kotlin.math.roundToInt
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.util.showToast

enum class HwpStampKind(
    private val key: String,
    @StringRes val label: Int,
    private val defaultWidthMm: Float,
    val ink: Int
) {
    SEAL("seal", R.string.hwp_viewer_stamp_seal, 18f, 0xFFC62828.toInt()),
    SIGNATURE("signature", R.string.hwp_viewer_stamp_signature, 35f, 0xFF101010.toInt());

    /** Where its picture is kept, which the automatic backup of Android leaves out. */
    fun file(context: Context): File = File(File(context.noBackupFilesDir, "hwp_stamps"), "$key.png")

    /** How wide it was when it was last put into a document. */
    fun getWidthMm(context: Context): Float =
        preferencesOf(context).getFloat(key, defaultWidthMm)

    fun setWidthMm(context: Context, width: Float) {
        preferencesOf(context).edit().putFloat(key, width).apply()
    }

    private fun preferencesOf(context: Context) =
        context.getSharedPreferences("hwp_stamp_widths", Context.MODE_PRIVATE)
}

// A photo is made smaller for looking for what is on it, and what is found once more for keeping.
private const val PHOTO_SIZE = 1600
private const val KEPT_SIZE = 600

/**
 * Makes the picture of a stamp out of a photo. Returns null if nothing is found on it. Reads the
 * photo, so it isn't for the main thread.
 */
@Throws(IOException::class)
fun hwpStampFromPhoto(context: Context, uri: Uri): Bitmap? =
    cutOutStamp(
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            decodePhoto(context, uri)
        } else {
            decodeOldPhoto(context, uri)
        }
    )

@RequiresApi(Build.VERSION_CODES.P)
private fun decodePhoto(context: Context, uri: Uri): Bitmap =
    // This also turns it the way it was taken.
    ImageDecoder.decodeBitmap(
        ImageDecoder.createSource(context.contentResolver, uri)
    ) { decoder, info, _ ->
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        val longest = max(info.size.width, info.size.height)
        if (longest > PHOTO_SIZE) {
            decoder.setTargetSize(
                max(info.size.width * PHOTO_SIZE / longest, 1),
                max(info.size.height * PHOTO_SIZE / longest, 1)
            )
        }
    }

private fun decodeOldPhoto(context: Context, uri: Uri): Bitmap {
    fun open() = context.contentResolver.openInputStream(uri) ?: throw IOException(uri.toString())
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    open().use { BitmapFactory.decodeStream(it, null, options) }
    var sample = 1
    while (max(options.outWidth, options.outHeight) / sample > PHOTO_SIZE) {
        sample *= 2
    }
    options.inJustDecodeBounds = false
    options.inSampleSize = sample
    val bitmap = open().use { BitmapFactory.decodeStream(it, null, options) }
        ?: throw IOException(uri.toString())
    val degrees = open().use { ExifInterface(it).rotationDegrees }
    if (degrees == 0) {
        return bitmap
    }
    val matrix = Matrix().apply { postRotate(degrees.toFloat()) }
    return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
}

private fun cutOutStamp(bitmap: Bitmap): Bitmap? {
    val pixels = IntArray(bitmap.width * bitmap.height)
    bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
    val cut = HwpStampImage.cutOut(HwpStampImage.Picture(pixels, bitmap.width, bitmap.height))
        ?: return null
    val result = Bitmap.createBitmap(cut.pixels, cut.width, cut.height, Bitmap.Config.ARGB_8888)
    val longest = max(cut.width, cut.height)
    if (longest <= KEPT_SIZE) {
        return result
    }
    return Bitmap.createScaledBitmap(
        result, max(cut.width * KEPT_SIZE / longest, 1),
        max(cut.height * KEPT_SIZE / longest, 1), true
    )
}

/**
 * Shows the pictures of the stamp and the signature, to put one into the document or to make one.
 *
 * @param place puts the picture of a kind into the document
 * @param choosePhoto asks for a photo to make the picture of a kind from
 */
fun AppActivity.showHwpStamps(
    place: (HwpStampKind) -> Unit,
    choosePhoto: (HwpStampKind) -> Unit
) {
    val column = newColumn()
    var dialog: AlertDialog? = null
    for (kind in HwpStampKind.values()) {
        column.addView(TextView(this).apply {
            setText(kind.label)
            textSize = 18f
            setPadding(0, dp(8), 0, dp(4))
        })
        val file = kind.file(this)
        val picture = if (file.exists()) BitmapFactory.decodeFile(file.path) else null
        if (picture != null) {
            column.addView(newPreview(picture).apply {
                contentDescription = getString(R.string.hwp_viewer_stamp_put)
                setOnClickListener {
                    dialog?.dismiss()
                    place(kind)
                }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(88)))
            column.addView(newRow().apply {
                addButton(getString(R.string.hwp_viewer_stamp_put)) {
                    dialog?.dismiss()
                    place(kind)
                }
                addButton(getString(R.string.hwp_viewer_stamp_delete)) {
                    dialog?.dismiss()
                    confirmDeletion(kind) { showHwpStamps(place, choosePhoto) }
                }
            })
        } else {
            column.addView(TextView(this).apply {
                setText(R.string.hwp_viewer_stamp_none)
                textSize = 15f
            })
        }
        column.addView(newRow().apply {
            addButton(getString(R.string.hwp_viewer_stamp_photo)) {
                dialog?.dismiss()
                choosePhoto(kind)
            }
            addButton(getString(R.string.hwp_viewer_stamp_draw)) {
                dialog?.dismiss()
                drawStamp(kind, place)
            }
        })
    }
    column.addView(TextView(this).apply {
        setText(R.string.hwp_viewer_stamp_note)
        textSize = 15f
        setPadding(0, dp(8), 0, 0)
    })
    dialog = MaterialAlertDialogBuilder(this)
        .setTitle(R.string.hwp_viewer_stamp)
        .setView(ScrollView(this).apply { addView(column) })
        .setNegativeButton(R.string.close, null)
        .show()
}

/** Shows what has been made of a photo, and keeps it and puts it in if that is wanted. */
fun AppActivity.confirmHwpStamp(
    kind: HwpStampKind,
    picture: Bitmap,
    place: (HwpStampKind) -> Unit
) {
    val column = newColumn()
    column.addView(
        newPreview(picture),
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(180))
    )
    MaterialAlertDialogBuilder(this)
        .setTitle(kind.label)
        .setMessage(R.string.hwp_viewer_stamp_check)
        .setView(column)
        .setPositiveButton(R.string.pdf_viewer_save) { _, _ -> keepStamp(kind, picture, place) }
        .setNegativeButton(android.R.string.cancel, null)
        .show()
}

private fun AppActivity.keepStamp(
    kind: HwpStampKind,
    picture: Bitmap,
    place: (HwpStampKind) -> Unit
) {
    try {
        val file = kind.file(this)
        file.parentFile!!.mkdirs()
        file.outputStream().use {
            if (!picture.compress(Bitmap.CompressFormat.PNG, 100, it)) {
                throw IOException(file.path)
            }
        }
    } catch (e: IOException) {
        e.printStackTrace()
        showToast(e.toString())
        return
    }
    place(kind)
}

private fun AppActivity.drawStamp(kind: HwpStampKind, place: (HwpStampKind) -> Unit) {
    val pad = HwpDrawPad(this, kind.ink)
    val column = newColumn()
    column.addView(
        pad, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(240))
    )
    val dialog = MaterialAlertDialogBuilder(this)
        .setTitle(getString(R.string.hwp_viewer_stamp_draw_title_format, getString(kind.label)))
        .setView(column)
        .setPositiveButton(R.string.pdf_viewer_save, null)
        .setNegativeButton(android.R.string.cancel, null)
        .setNeutralButton(R.string.hwp_viewer_stamp_clear, null)
        .create()
    // A stroke that ends beside the dialog mustn't throw away what has been drawn.
    dialog.setCanceledOnTouchOutside(false)
    dialog.show()
    // These leave the dialog open.
    dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { pad.clear() }
    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
        val picture = if (pad.isEmpty) null else cutOutStamp(pad.toBitmap())
        if (picture == null) {
            showToast(R.string.hwp_viewer_stamp_empty)
            return@setOnClickListener
        }
        dialog.dismiss()
        keepStamp(kind, picture, place)
    }
}

private fun AppActivity.confirmDeletion(kind: HwpStampKind, then: () -> Unit) {
    ViewerDialogBuilder(this)
        .setMessage(getString(R.string.hwp_viewer_stamp_delete_format, getString(kind.label)))
        .setPositiveButton(R.string.hwp_viewer_stamp_delete) { _, _ ->
            kind.file(this).delete()
            then()
        }
        .setNegativeButton(android.R.string.cancel) { _, _ -> then() }
        .show()
}

private fun Context.newRow(): LinearLayout =
    LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }

private fun Context.newPreview(picture: Bitmap): ImageView =
    ImageView(this).apply {
        // As on paper, even when the app is dark.
        setBackgroundColor(Color.WHITE)
        setPadding(dp(8), dp(8), dp(8), dp(8))
        scaleType = ImageView.ScaleType.FIT_CENTER
        setImageBitmap(picture)
    }

/** A white area that a signature is written on with a finger or a pen. */
private class HwpDrawPad(context: Context, ink: Int) : View(context) {
    private val path = Path()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ink
        style = Paint.Style.STROKE
        strokeWidth = context.dp(4).toFloat()
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    val isEmpty: Boolean
        get() = path.isEmpty

    init {
        setBackgroundColor(Color.WHITE)
    }

    fun clear() {
        path.reset()
        invalidate()
    }

    /** What has been drawn, on nothing. */
    fun toBitmap(): Bitmap {
        val factor = minOf(1f, PHOTO_SIZE.toFloat() / max(width, height))
        val bitmap = Bitmap.createBitmap(
            max((width * factor).roundToInt(), 1), max((height * factor).roundToInt(), 1),
            Bitmap.Config.ARGB_8888
        )
        Canvas(bitmap).apply {
            scale(factor, factor)
            drawPath(path, paint)
        }
        return bitmap
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // The dialog mustn't scroll instead.
                parent.requestDisallowInterceptTouchEvent(true)
                path.moveTo(event.x, event.y)
                // So that a dot shows.
                path.lineTo(event.x + 0.1f, event.y)
            }
            MotionEvent.ACTION_MOVE -> {
                for (index in 0 until event.historySize) {
                    path.lineTo(event.getHistoricalX(index), event.getHistoricalY(index))
                }
                path.lineTo(event.x, event.y)
            }
        }
        invalidate()
        return true
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        canvas.drawPath(path, paint)
    }
}
