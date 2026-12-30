package me.zhanghai.android.files.viewer.pdf

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.security.MessageDigest

/** What was added to a document and hasn't been saved. */
class PdfDraft(
    /** The length of the start of the document that [tail] follows. */
    val baseLength: Long,
    val savedAt: Long,
    /** The file of the draft; what follows the document starts at [tailOffset]. */
    val file: File,
    val tailOffset: Long
) {
    fun readTail(): ByteArray =
        file.inputStream().use {
            it.skipFully(tailOffset)
            it.readBytes()
        }
}

/**
 * Keeps drafts, one for each document, in files of the app. A draft is the bytes that would follow
 * the document in a saved one, so a large document isn't copied again and again. It is only used
 * with the very document it was made from.
 */
class PdfDraftStore(private val directory: File) {
    /** @param document the file with the contents of the document that [key] names */
    @Synchronized
    fun find(key: String, document: File): PdfDraft? {
        val file = fileOf(key)
        if (!file.isFile) {
            return null
        }
        return try {
            DataInputStream(file.inputStream().buffered()).use {
                if (it.readInt() != MAGIC) {
                    return null
                }
                val documentLength = it.readLong()
                val baseLength = it.readLong()
                val savedAt = it.readLong()
                val digest = ByteArray(DIGEST_LENGTH)
                it.readFully(digest)
                if (document.length() != documentLength || baseLength !in 1..documentLength ||
                    file.length() <= HEADER_LENGTH ||
                    !digest.contentEquals(digestOf(document, baseLength))) {
                    null
                } else {
                    PdfDraft(baseLength, savedAt, file, HEADER_LENGTH)
                }
            }
        } catch (e: IOException) {
            e.printStackTrace()
            null
        }
    }

    /** Makes the document with what had been added. */
    @Synchronized
    @Throws(IOException::class)
    fun restore(draft: PdfDraft, document: File, target: File) {
        target.outputStream().use { output ->
            document.inputStream().use { it.copyTo(output, draft.baseLength) }
            draft.file.inputStream().use {
                it.skipFully(draft.tailOffset)
                it.copyTo(output)
            }
        }
    }

    @Synchronized
    @Throws(IOException::class)
    internal fun write(
        key: String,
        document: File,
        baseLength: Long,
        prefix: ByteArray,
        rest: File?
    ) {
        if (baseLength !in 1..document.length()) {
            throw IOException("A draft of $baseLength bytes doesn't fit $document")
        }
        directory.mkdirs()
        val file = fileOf(key)
        val part = File(directory, file.name + PART_SUFFIX)
        try {
            DataOutputStream(part.outputStream().buffered()).use { output ->
                output.writeInt(MAGIC)
                output.writeLong(document.length())
                output.writeLong(baseLength)
                output.writeLong(System.currentTimeMillis())
                output.write(digestOf(document, baseLength))
                output.write(prefix)
                rest?.inputStream()?.use { it.copyTo(output) }
            }
            // A draft that was there stays whole until the new one has been written.
            if (!part.renameTo(file)) {
                throw IOException("Cannot rename $part")
            }
        } finally {
            part.delete()
        }
    }

    @Synchronized
    fun delete(key: String) {
        fileOf(key).delete()
    }

    private fun fileOf(key: String): File =
        File(directory, digest(key.toByteArray()).joinToString("") {
            "%02x".format(it.toInt() and 0xFF)
        } + SUFFIX)

    /** Of the end of the start of the document, which tells whether it is still the same one. */
    private fun digestOf(document: File, baseLength: Long): ByteArray {
        val bytes = ByteArray(minOf(baseLength, SAMPLE_LENGTH).toInt())
        RandomAccessFile(document, "r").use {
            it.seek(baseLength - bytes.size)
            it.readFully(bytes)
        }
        return digest(bytes)
    }

    private fun digest(bytes: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-1").digest(bytes)

    companion object {
        private const val MAGIC = 0x50444631
        private const val DIGEST_LENGTH = 20
        private const val HEADER_LENGTH = 4L + 8 + 8 + 8 + DIGEST_LENGTH
        private const val SAMPLE_LENGTH = 64L * 1024
        private const val SUFFIX = ".draft"
        private const val PART_SUFFIX = ".part"
    }
}

/**
 * Writes the draft of the document that is shown, as the page hands it over.
 *
 * @param document the file with the contents of the document that [key] names
 * @param prefix what follows the first [prefixBase] bytes of the document in the one shown, if a
 *   draft has been restored; what the page hands over follows that
 */
class PdfDraftSession(
    private val store: PdfDraftStore,
    private val key: String,
    private val document: File,
    private val prefix: ByteArray,
    private val prefixBase: Long,
    private val temporaryDirectory: File
) {
    private var isClosed = false

    private var part: File? = null

    private var output: OutputStream? = null

    @Synchronized
    fun start() {
        discard()
        if (isClosed) {
            return
        }
        try {
            temporaryDirectory.mkdirs()
            val part = File.createTempFile("draft", ".tmp", temporaryDirectory)
            this.part = part
            output = part.outputStream()
        } catch (e: IOException) {
            e.printStackTrace()
            discard()
        }
    }

    @Synchronized
    fun add(bytes: ByteArray) {
        try {
            output?.write(bytes)
        } catch (e: IOException) {
            e.printStackTrace()
            discard()
        }
    }

    /** @param shownLength the length of the document shown, which the received bytes follow */
    @Synchronized
    fun finish(shownLength: Long, length: Long) {
        try {
            val part = part ?: return
            output?.close()
            output = null
            if (isClosed || part.length() != length) {
                return
            }
            val baseLength = shownLength - prefix.size
            if (prefix.isEmpty() && length == 0L) {
                store.delete(key)
            } else {
                store.write(key, document, baseLength, prefix, part)
            }
        } catch (e: IOException) {
            e.printStackTrace()
        } finally {
            discard()
        }
    }

    /** Nothing has been added to the document shown. */
    @Synchronized
    fun clear() {
        discard()
        if (isClosed) {
            return
        }
        try {
            if (prefix.isEmpty()) {
                store.delete(key)
            } else {
                store.write(key, document, prefixBase, prefix, null)
            }
        } catch (e: IOException) {
            e.printStackTrace()
        }
    }

    /** Removes the draft; nothing is written afterwards. */
    @Synchronized
    fun close() {
        isClosed = true
        discard()
        store.delete(key)
    }

    private fun discard() {
        try {
            output?.close()
        } catch (e: IOException) {
            e.printStackTrace()
        }
        output = null
        part?.delete()
        part = null
    }
}

private fun InputStream.skipFully(count: Long) {
    var left = count
    while (left > 0) {
        val skipped = skip(left)
        if (skipped <= 0) {
            throw IOException("Unexpected end of file")
        }
        left -= skipped
    }
}

private fun InputStream.copyTo(output: OutputStream, count: Long) {
    val buffer = ByteArray(256 * 1024)
    var left = count
    while (left > 0) {
        val read = read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
        if (read < 0) {
            throw IOException("Unexpected end of file")
        }
        output.write(buffer, 0, read)
        left -= read
    }
}
