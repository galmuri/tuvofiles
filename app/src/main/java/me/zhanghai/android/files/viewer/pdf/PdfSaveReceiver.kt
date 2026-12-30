package me.zhanghai.android.files.viewer.pdf

import android.util.Base64
import java.io.File
import java.io.IOException
import java.io.OutputStream

/**
 * Collects a document that the page hands over in pieces into a file in the cache. All of this is
 * called on the thread of the web view that calls into the app.
 */
class PdfSaveReceiver(private val cacheDirectory: File) {
    private var file: File? = null

    private var output: OutputStream? = null

    private var error: Exception? = null

    fun start() {
        discard()
        error = null
        try {
            val directory = File(cacheDirectory, "pdf")
            directory.mkdirs()
            val file = File.createTempFile("edit", ".pdf", directory)
            this.file = file
            output = file.outputStream()
        } catch (e: IOException) {
            error = e
        }
    }

    fun add(base64: String) {
        if (error != null) {
            return
        }
        try {
            output?.write(Base64.decode(base64, Base64.DEFAULT))
        } catch (e: IOException) {
            error = e
        } catch (e: IllegalArgumentException) {
            error = e
        }
    }

    /** Returns the file, which now belongs to the caller. */
    @Throws(Exception::class)
    fun finish(length: Int): File {
        try {
            output?.close()
            output = null
            error?.let { throw it }
            val file = file ?: throw IOException("Nothing has been received")
            if (file.length() != length.toLong()) {
                throw IOException("Only ${file.length()} of $length bytes have been received")
            }
            this.file = null
            return file
        } finally {
            discard()
        }
    }

    fun discard() {
        try {
            output?.close()
        } catch (e: IOException) {
            e.printStackTrace()
        }
        output = null
        file?.delete()
        file = null
    }
}
