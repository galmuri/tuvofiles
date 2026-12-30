package me.zhanghai.android.files.viewer.text

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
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
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import java.io.FileOutputStream
import java.util.concurrent.Executors

/** Prints plain text with the file name above and the page number below, like Windows Notepad. */
object TextPrinter {
    /** @param activity printing has to be started from an activity */
    fun print(activity: Context, title: String, text: String, isMonospace: Boolean) {
        val printManager = activity.getSystemService(Context.PRINT_SERVICE) as PrintManager
        printManager.print(title, Adapter(activity, title, text, isMonospace), null)
    }

    private class Adapter(
        private val context: Context,
        private val title: String,
        private val text: String,
        isMonospace: Boolean
    ) : PrintDocumentAdapter() {
        // Sizes are in points, 1/72 of an inch.
        private val bodyPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = BODY_TEXT_SIZE
            typeface = if (isMonospace) Typeface.MONOSPACE else Typeface.DEFAULT
        }

        private val edgePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.DKGRAY
            textSize = EDGE_TEXT_SIZE
            textAlign = Paint.Align.CENTER
        }

        private lateinit var attributes: PrintAttributes

        private lateinit var layout: StaticLayout

        private var pageStartLines = listOf(0)

        // Laying out and drawing a long text takes seconds, so they happen off the main thread.
        // A single thread also keeps the fields above from being used concurrently.
        private val executor = Executors.newSingleThreadExecutor()

        private val mainHandler = Handler(Looper.getMainLooper())

        override fun onFinish() {
            executor.shutdown()
        }

        override fun onLayout(
            oldAttributes: PrintAttributes?,
            newAttributes: PrintAttributes,
            cancellationSignal: CancellationSignal,
            callback: LayoutResultCallback,
            extras: Bundle?
        ) {
            executor.execute {
                try {
                    layoutPages(oldAttributes, newAttributes, cancellationSignal, callback)
                } catch (e: Exception) {
                    e.printStackTrace()
                    mainHandler.post { callback.onLayoutFailed(e.toString()) }
                }
            }
        }

        private fun layoutPages(
            oldAttributes: PrintAttributes?,
            newAttributes: PrintAttributes,
            cancellationSignal: CancellationSignal,
            callback: LayoutResultCallback
        ) {
            if (cancellationSignal.isCanceled) {
                mainHandler.post { callback.onLayoutCancelled() }
                return
            }
            attributes = newAttributes
            val document = PrintedPdfDocument(context, newAttributes)
            val contentRect = document.pageContentRect
            document.close()
            val width = contentRect.width() - 2 * MARGIN
            val height = contentRect.height() - 2 * (MARGIN + EDGE_HEIGHT)
            if (width <= 0 || height <= 0) {
                mainHandler.post { callback.onLayoutFailed(null) }
                return
            }
            layout = StaticLayout.Builder.obtain(text, 0, text.length, bodyPaint, width).build()
            val startLines = mutableListOf(0)
            var pageTop = 0
            for (line in 0..<layout.lineCount) {
                if (layout.getLineBottom(line) - pageTop > height && line > startLines.last()) {
                    startLines += line
                    pageTop = layout.getLineTop(line)
                }
            }
            pageStartLines = startLines
            val info = PrintDocumentInfo.Builder(title)
                .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
                .setPageCount(pageStartLines.size)
                .build()
            val isChanged = newAttributes != oldAttributes
            mainHandler.post { callback.onLayoutFinished(info, isChanged) }
        }

        override fun onWrite(
            pages: Array<out PageRange>,
            destination: ParcelFileDescriptor,
            cancellationSignal: CancellationSignal,
            callback: WriteResultCallback
        ) {
            executor.execute { writePages(pages, destination, cancellationSignal, callback) }
        }

        private fun writePages(
            pages: Array<out PageRange>,
            destination: ParcelFileDescriptor,
            cancellationSignal: CancellationSignal,
            callback: WriteResultCallback
        ) {
            val document = PrintedPdfDocument(context, attributes)
            try {
                for (index in pageStartLines.indices) {
                    if (pages.none { index >= it.start && index <= it.end }) {
                        continue
                    }
                    if (cancellationSignal.isCanceled) {
                        mainHandler.post { callback.onWriteCancelled() }
                        return
                    }
                    val page = document.startPage(index)
                    drawPage(page.canvas, document, index)
                    document.finishPage(page)
                }
                FileOutputStream(destination.fileDescriptor).use { document.writeTo(it) }
                mainHandler.post { callback.onWriteFinished(pages) }
            } catch (e: Exception) {
                e.printStackTrace()
                mainHandler.post { callback.onWriteFailed(e.toString()) }
            } finally {
                document.close()
            }
        }

        private fun drawPage(canvas: Canvas, document: PrintedPdfDocument, index: Int) {
            // The canvas of the page already starts at the top left corner of the content area.
            val contentRect = document.pageContentRect
            val centerX = contentRect.width() / 2f
            val width = (contentRect.width() - 2 * MARGIN).toFloat()
            val shownTitle =
                TextUtils.ellipsize(title, edgePaint, width, TextUtils.TruncateAt.MIDDLE)
            canvas.drawText(
                shownTitle.toString(), centerX, MARGIN + EDGE_TEXT_SIZE,
                edgePaint
            )
            canvas.drawText(
                "${index + 1} / ${pageStartLines.size}", centerX,
                (contentRect.height() - MARGIN).toFloat(), edgePaint
            )
            val startLine = pageStartLines[index]
            val endLine =
                if (index + 1 < pageStartLines.size) pageStartLines[index + 1] else layout.lineCount
            val top = layout.getLineTop(startLine)
            val bottom = layout.getLineTop(endLine)
            canvas.save()
            canvas.translate(
                MARGIN.toFloat(), (MARGIN + EDGE_HEIGHT - top).toFloat()
            )
            canvas.clipRect(0, top, layout.width, bottom)
            layout.draw(canvas)
            canvas.restore()
        }
    }

    private const val BODY_TEXT_SIZE = 10.5f
    private const val EDGE_TEXT_SIZE = 9f
    private const val EDGE_HEIGHT = 24
    private const val MARGIN = 40
}
