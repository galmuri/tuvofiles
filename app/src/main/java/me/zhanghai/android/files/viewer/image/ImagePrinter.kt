package me.zhanghai.android.files.viewer.image

import android.content.Context
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import android.print.pdf.PrintedPdfDocument
import coil.imageLoader
import coil.request.CachePolicy
import coil.request.ErrorResult
import coil.request.ImageRequest
import coil.request.SuccessResult
import java.io.FileOutputStream
import java.util.concurrent.Executors
import java8.nio.file.Path
import java8.nio.file.attribute.BasicFileAttributes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.provider.common.readAttributes

/** Prints one picture, as large as it fits on one page. */
object ImagePrinter {
    // About 300 dots per inch on the long side of an A4 page.
    private const val MAX_SIZE_PX = 3508

    private const val MARGIN = 18

    suspend fun load(context: Context, path: Path): Drawable {
        val attributes = withContext(Dispatchers.IO) {
            path.readAttributes(BasicFileAttributes::class.java)
        }
        val request = ImageRequest.Builder(context)
            .data(path to attributes)
            .size(MAX_SIZE_PX)
            // Hardware bitmaps can't be drawn into a PDF.
            .allowHardware(false)
            .memoryCachePolicy(CachePolicy.DISABLED)
            .build()
        return when (val result = context.imageLoader.execute(request)) {
            is SuccessResult -> result.drawable
            is ErrorResult -> throw result.throwable
        }
    }

    /** @param activity printing has to be started from an activity */
    fun print(activity: Context, title: String, drawable: Drawable, degrees: Int) {
        val isSideways = degrees % 180 != 0
        val width = if (isSideways) drawable.intrinsicHeight else drawable.intrinsicWidth
        val height = if (isSideways) drawable.intrinsicWidth else drawable.intrinsicHeight
        val mediaSize = if (width > height) {
            PrintAttributes.MediaSize.UNKNOWN_LANDSCAPE
        } else {
            PrintAttributes.MediaSize.UNKNOWN_PORTRAIT
        }
        val attributes = PrintAttributes.Builder().setMediaSize(mediaSize).build()
        val printManager = activity.getSystemService(Context.PRINT_SERVICE) as PrintManager
        printManager.print(title, Adapter(activity, title, drawable, degrees), attributes)
    }

    private class Adapter(
        private val context: Context,
        private val title: String,
        private val drawable: Drawable,
        private val degrees: Int
    ) : PrintDocumentAdapter() {
        private lateinit var attributes: PrintAttributes

        private val executor = Executors.newSingleThreadExecutor()

        private val mainHandler = Handler(Looper.getMainLooper())

        override fun onLayout(
            oldAttributes: PrintAttributes?,
            newAttributes: PrintAttributes,
            cancellationSignal: CancellationSignal,
            callback: LayoutResultCallback,
            extras: Bundle?
        ) {
            if (cancellationSignal.isCanceled) {
                callback.onLayoutCancelled()
                return
            }
            attributes = newAttributes
            val info = PrintDocumentInfo.Builder(title)
                .setContentType(PrintDocumentInfo.CONTENT_TYPE_PHOTO)
                .setPageCount(1)
                .build()
            callback.onLayoutFinished(info, newAttributes != oldAttributes)
        }

        override fun onWrite(
            pages: Array<out PageRange>,
            destination: ParcelFileDescriptor,
            cancellationSignal: CancellationSignal,
            callback: WriteResultCallback
        ) {
            val writeAttributes = attributes
            executor.execute {
                val document = PrintedPdfDocument(context, writeAttributes)
                try {
                    if (cancellationSignal.isCanceled) {
                        mainHandler.post { callback.onWriteCancelled() }
                        return@execute
                    }
                    val page = document.startPage(0)
                    drawPage(page.canvas, document)
                    document.finishPage(page)
                    FileOutputStream(destination.fileDescriptor).use { document.writeTo(it) }
                    mainHandler.post { callback.onWriteFinished(arrayOf(PageRange(0, 0))) }
                } catch (e: Exception) {
                    e.printStackTrace()
                    mainHandler.post { callback.onWriteFailed(e.toString()) }
                } finally {
                    document.close()
                }
            }
        }

        override fun onFinish() {
            executor.shutdown()
        }

        private fun drawPage(canvas: android.graphics.Canvas, document: PrintedPdfDocument) {
            // The canvas of the page already starts at the top left corner of the content area.
            val contentRect = document.pageContentRect
            val rotated = if (degrees == 0) drawable else RotatedDrawable(drawable, degrees)
            val width = rotated.intrinsicWidth
            val height = rotated.intrinsicHeight
            check(width > 0 && height > 0) { "Picture without a size" }
            val scale = minOf(
                (contentRect.width() - 2 * MARGIN).toFloat() / width,
                (contentRect.height() - 2 * MARGIN).toFloat() / height
            )
            canvas.translate(
                (contentRect.width() - width * scale) / 2,
                (contentRect.height() - height * scale) / 2
            )
            canvas.scale(scale, scale)
            rotated.setBounds(0, 0, width, height)
            rotated.draw(canvas)
        }
    }
}
