package me.zhanghai.android.files.viewer.pdf

import android.content.Context
import android.graphics.pdf.LoadParams
import android.graphics.pdf.PdfRenderer
import android.os.Build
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
import androidx.annotation.RequiresApi
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.Executors

/**
 * Hands a document to the printing of Android as it is, which keeps text and drawings sharp. Which
 * pages are printed is chosen on the screen of Android.
 */
object PdfPrinter {
    private const val COPY_DIRECTORY = "pdf_print"

    /**
     * Makes a copy of a document without its password, as the printing of Android can't ask for one.
     * Copies made before are deleted.
     */
    @RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
    @Throws(IOException::class)
    fun removePassword(context: Context, file: File, password: String): File {
        val directory = File(context.cacheDir, COPY_DIRECTORY)
        directory.deleteRecursively()
        directory.mkdirs()
        val copy = File.createTempFile("print", ".pdf", directory)
        var isDone = false
        try {
            val renderer = PdfRenderer(
                ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY),
                LoadParams.Builder().setPassword(password).build()
            )
            try {
                ParcelFileDescriptor.open(copy, ParcelFileDescriptor.MODE_READ_WRITE).use {
                    renderer.write(it, true)
                }
            } finally {
                renderer.close()
            }
            isDone = true
        } finally {
            if (!isDone) {
                copy.delete()
            }
        }
        return copy
    }

    /**
     * @param activity printing has to be started from an activity
     * @param isTemporary whether [file] is deleted when the printing is over
     */
    fun print(
        activity: Context,
        title: String,
        file: File,
        pageCount: Int,
        isTemporary: Boolean = false
    ) {
        val printManager = activity.getSystemService(Context.PRINT_SERVICE) as PrintManager
        printManager.print(title, Adapter(title, file, pageCount, isTemporary), null)
    }

    private class Adapter(
        private val title: String,
        private val file: File,
        private val pageCount: Int,
        private val isTemporary: Boolean
    ) : PrintDocumentAdapter() {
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
            val info = PrintDocumentInfo.Builder(title)
                .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
                .setPageCount(
                    if (pageCount > 0) pageCount else PrintDocumentInfo.PAGE_COUNT_UNKNOWN
                )
                .build()
            callback.onLayoutFinished(info, newAttributes != oldAttributes)
        }

        override fun onWrite(
            pages: Array<out PageRange>,
            destination: ParcelFileDescriptor,
            cancellationSignal: CancellationSignal,
            callback: WriteResultCallback
        ) {
            executor.execute {
                try {
                    file.inputStream().use { input ->
                        FileOutputStream(destination.fileDescriptor).use { output ->
                            val buffer = ByteArray(256 * 1024)
                            while (true) {
                                if (cancellationSignal.isCanceled) {
                                    mainHandler.post { callback.onWriteCancelled() }
                                    return@execute
                                }
                                val count = input.read(buffer)
                                if (count < 0) {
                                    break
                                }
                                output.write(buffer, 0, count)
                            }
                        }
                    }
                    mainHandler.post { callback.onWriteFinished(arrayOf(PageRange.ALL_PAGES)) }
                } catch (e: Exception) {
                    e.printStackTrace()
                    mainHandler.post { callback.onWriteFailed(e.toString()) }
                }
            }
        }

        override fun onFinish() {
            if (isTemporary) {
                // After a write that may still be running.
                executor.execute { file.delete() }
            }
            executor.shutdown()
        }
    }
}
