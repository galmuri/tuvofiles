package me.zhanghai.android.files.viewer.dev

import java.io.Closeable
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

// The logic of the developer tools. Nothing here depends on Android.

private const val CHUNK_SIZE = 256 * 1024

/** Bytes that can be read from any position, from any thread. */
interface ByteSource : Closeable {
    val size: Long

    /** Reads as much as possible and returns the number of bytes read, 0 at the end. */
    fun read(offset: Long, buffer: ByteArray, bufferOffset: Int, length: Int): Int
}

class ChannelByteSource(
    private val channel: FileChannel,
    private val onClose: () -> Unit = {}
) : ByteSource {
    // Fixed when opened, so that a log that keeps growing stays consistent until reloaded.
    override val size: Long = channel.size()

    override fun read(offset: Long, buffer: ByteArray, bufferOffset: Int, length: Int): Int {
        val count = minOf(length.toLong(), size - offset).coerceAtLeast(0).toInt()
        val byteBuffer = ByteBuffer.wrap(buffer, bufferOffset, count)
        var total = 0
        while (byteBuffer.hasRemaining()) {
            val read = channel.read(byteBuffer, offset + total)
            if (read < 0) {
                break
            }
            total += read
        }
        return total
    }

    override fun close() {
        try {
            channel.close()
        } finally {
            onClose()
        }
    }
}

/** Reads small pieces quickly, for showing rows on screen. Not thread safe. */
class CachedBytes(private val source: ByteSource) {
    private val blocks = object : LinkedHashMap<Long, ByteArray>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, ByteArray>): Boolean =
            size > 16
    }

    private fun block(index: Long): ByteArray =
        blocks.getOrPut(index) {
            val offset = index * BLOCK_SIZE
            val bytes = ByteArray(minOf(BLOCK_SIZE.toLong(), source.size - offset).toInt())
            val count = source.read(offset, bytes, 0, bytes.size)
            if (count == bytes.size) bytes else bytes.copyOf(count)
        }

    fun get(offset: Long, length: Int): ByteArray {
        val count = minOf(length.toLong(), source.size - offset).coerceAtLeast(0).toInt()
        val result = ByteArray(count)
        var done = 0
        while (done < count) {
            val position = offset + done
            val block = block(position / BLOCK_SIZE)
            val start = (position % BLOCK_SIZE).toInt()
            val part = minOf(count - done, block.size - start)
            if (part <= 0) {
                return result.copyOf(done)
            }
            block.copyInto(result, done, start, start + part)
            done += part
        }
        return result
    }

    companion object {
        private const val BLOCK_SIZE = 16 * 1024
    }
}

/** @return the position of the first match at or after [from], or -1 */
fun findBytes(
    source: ByteSource,
    pattern: ByteArray,
    from: Long,
    checkCancelled: () -> Unit = {}
): Long {
    if (pattern.isEmpty() || pattern.size > CHUNK_SIZE) {
        return -1
    }
    val buffer = ByteArray(CHUNK_SIZE + pattern.size - 1)
    var position = from.coerceAtLeast(0)
    while (position + pattern.size <= source.size) {
        checkCancelled()
        val count = source.read(position, buffer, 0, buffer.size)
        val last = count - pattern.size
        if (last < 0) {
            break
        }
        val first = pattern[0]
        for (index in 0..last) {
            if (buffer[index] != first) {
                continue
            }
            var matched = 1
            while (matched < pattern.size && buffer[index + matched] == pattern[matched]) {
                ++matched
            }
            if (matched == pattern.size) {
                return position + index
            }
        }
        position += last + 1
    }
    return -1
}

/** Accepts "48 65 6C", "48656c" and "0x48, 0x65". */
fun parseHexBytes(text: String): ByteArray? {
    val tokens = text.trim().split(Regex("[\\s,:\\-]+")).filter { it.isNotEmpty() }
    if (tokens.isEmpty()) {
        return null
    }
    val digits = StringBuilder()
    for (token in tokens) {
        var value = if (token.startsWith("0x", true)) token.substring(2) else token
        if (value.isEmpty() || value.any { Character.digit(it, 16) < 0 }) {
            return null
        }
        // A lone digit is one byte, such as the "1" of "0 1 2".
        if (tokens.size > 1 && value.length == 1) {
            value = "0$value"
        }
        if (value.length % 2 != 0) {
            return null
        }
        digits.append(value)
    }
    return ByteArray(digits.length / 2) {
        digits.substring(it * 2, it * 2 + 2).toInt(16).toByte()
    }
}

fun parseOffset(text: String, radix: Int): Long? {
    var value = text.trim().replace("_", "").replace(",", "")
    var actualRadix = radix
    if (value.startsWith("0x", true)) {
        value = value.substring(2)
        actualRadix = 16
    }
    return value.toLongOrNull(actualRadix)?.takeIf { it >= 0 }
}

private const val HEX_DIGITS = "0123456789ABCDEF"

fun formatAddress(offset: Long, digits: Int): String =
    java.lang.Long.toHexString(offset).uppercase().padStart(digits, '0')

fun addressDigits(size: Long): Int = if (size > 0xFFFFFFFFL) 10 else 8

/**
 * One line of a hex dump: address, bytes and their ASCII characters. [hexStart] and [asciiStart]
 * give where the first byte appears.
 */
class HexRow(val text: String, private val hexStart: Int, private val asciiStart: Int) {
    fun hexRange(index: Int): IntRange = (hexStart + index * 3).let { it..it + 1 }

    fun asciiRange(index: Int): IntRange = (asciiStart + index).let { it..it }
}

fun formatHexRow(offset: Long, bytes: ByteArray, bytesPerRow: Int, digits: Int): HexRow {
    val builder = StringBuilder()
    builder.append(formatAddress(offset, digits)).append("  ")
    val hexStart = builder.length
    for (index in 0..<bytesPerRow) {
        if (index < bytes.size) {
            val value = bytes[index].toInt() and 0xFF
            builder.append(HEX_DIGITS[value shr 4]).append(HEX_DIGITS[value and 0xF])
        } else {
            builder.append("  ")
        }
        builder.append(' ')
    }
    builder.append(' ')
    val asciiStart = builder.length
    for (byte in bytes) {
        val value = byte.toInt() and 0xFF
        builder.append(if (value in 0x20..0x7E) value.toChar() else '.')
    }
    return HexRow(builder.toString(), hexStart, asciiStart)
}

class DifferentRange(val offset: Long, val length: Long)

class Comparison(
    val firstSize: Long,
    val secondSize: Long,
    /** Within the length that both files have. */
    val differentBytes: Long,
    val rangeCount: Long,
    /** The first ranges that differ, at most as many as asked for. */
    val ranges: List<DifferentRange>
) {
    val isIdentical: Boolean
        get() = firstSize == secondSize && differentBytes == 0L
}

private fun ByteSource.readFully(offset: Long, buffer: ByteArray, length: Int) {
    if (read(offset, buffer, 0, length) != length) {
        throw IOException("The file became shorter while reading")
    }
}

fun compareSources(
    first: ByteSource,
    second: ByteSource,
    maxRanges: Int,
    checkCancelled: () -> Unit = {}
): Comparison {
    val common = minOf(first.size, second.size)
    val firstBuffer = ByteArray(CHUNK_SIZE)
    val secondBuffer = ByteArray(CHUNK_SIZE)
    var position = 0L
    var different = 0L
    var rangeCount = 0L
    val ranges = mutableListOf<DifferentRange>()
    var rangeStart = -1L
    fun endRange(end: Long) {
        if (rangeStart >= 0) {
            ++rangeCount
            if (ranges.size < maxRanges) {
                ranges += DifferentRange(rangeStart, end - rangeStart)
            }
            rangeStart = -1
        }
    }
    while (position < common) {
        checkCancelled()
        val length = minOf(CHUNK_SIZE.toLong(), common - position).toInt()
        first.readFully(position, firstBuffer, length)
        second.readFully(position, secondBuffer, length)
        for (index in 0..<length) {
            if (firstBuffer[index] != secondBuffer[index]) {
                ++different
                if (rangeStart < 0) {
                    rangeStart = position + index
                }
            } else if (rangeStart >= 0) {
                endRange(position + index)
            }
        }
        position += length
    }
    endRange(common)
    return Comparison(first.size, second.size, different, rangeCount, ranges)
}

/**
 * Calls [action] for each line starting in [start] until [end], which must both be at line starts.
 * Only the first [maxLength] bytes of long lines are kept. Stops when [action] returns false.
 */
fun forEachLine(
    source: ByteSource,
    start: Long,
    end: Long,
    maxLength: Int,
    checkCancelled: () -> Unit = {},
    action: (bytes: ByteArray, length: Int, isTruncated: Boolean) -> Boolean
) {
    if (start >= end) {
        return
    }
    val buffer = ByteArray(minOf(CHUNK_SIZE.toLong(), end - start).toInt())
    var line = ByteArray(256)
    var length = 0
    var isTruncated = false
    var hasPending = false
    var position = start
    fun append(from: Int, to: Int) {
        val count = minOf(to - from, maxLength - length)
        if (count < to - from) {
            isTruncated = true
        }
        if (count > 0) {
            if (length + count > line.size) {
                line = line.copyOf(maxOf(line.size * 2, length + count))
            }
            buffer.copyInto(line, length, from, from + count)
            length += count
        }
    }
    fun finishLine(): Boolean {
        var shown = length
        if (!isTruncated && shown > 0 && line[shown - 1] == '\r'.code.toByte()) {
            --shown
        }
        val result = action(line, shown, isTruncated)
        length = 0
        isTruncated = false
        hasPending = false
        return result
    }
    while (position < end) {
        checkCancelled()
        val wanted = minOf(buffer.size.toLong(), end - position).toInt()
        val count = source.read(position, buffer, 0, wanted)
        if (count <= 0) {
            break
        }
        var from = 0
        for (index in 0..<count) {
            if (buffer[index] == '\n'.code.toByte()) {
                append(from, index)
                if (!finishLine()) {
                    return
                }
                from = index + 1
            }
        }
        if (from < count) {
            append(from, count)
            hasPending = true
        }
        position += count
    }
    if (hasPending) {
        finishLine()
    }
}

/** Where the lines of a text file are. Only every [STEP]th position is kept, to save memory. */
class LineIndex(val lineCount: Int, private val starts: LongArray, private val size: Long) {
    val blockCount: Int
        get() = starts.size

    fun blockStart(block: Int): Long = starts[block]

    fun blockEnd(block: Int): Long = if (block + 1 < starts.size) starts[block + 1] else size

    companion object {
        const val STEP = 64

        fun build(
            source: ByteSource,
            checkCancelled: () -> Unit = {},
            onProgress: (Long) -> Unit = {}
        ): LineIndex {
            var starts = LongArray(1024)
            var startCount = 0
            var lineCount = 0L
            val buffer = ByteArray(CHUNK_SIZE)
            var position = 0L
            var isAtLineStart = true
            while (position < source.size) {
                checkCancelled()
                val count = source.read(position, buffer, 0, buffer.size)
                if (count <= 0) {
                    break
                }
                for (index in 0..<count) {
                    if (isAtLineStart) {
                        if (lineCount % STEP == 0L) {
                            if (startCount == starts.size) {
                                starts = starts.copyOf(starts.size * 2)
                            }
                            starts[startCount++] = position + index
                        }
                        ++lineCount
                        if (lineCount > Int.MAX_VALUE - STEP) {
                            throw IOException("Too many lines")
                        }
                        isAtLineStart = false
                    }
                    if (buffer[index] == '\n'.code.toByte()) {
                        isAtLineStart = true
                    }
                }
                position += count
                onProgress(position)
            }
            return LineIndex(lineCount.toInt(), starts.copyOf(startCount), source.size)
        }
    }
}

/** The lines of a large text file, read when needed. */
class LogText(
    private val source: ByteSource,
    val index: LineIndex,
    @Volatile var charset: Charset
) {
    private val blocks = object : LinkedHashMap<Int, List<String>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, List<String>>): Boolean =
            size > 24
    }

    val lineCount: Int
        get() = index.lineCount

    private fun decode(bytes: ByteArray, length: Int, isTruncated: Boolean, charset: Charset,
        isFirst: Boolean): String {
        var offset = 0
        if (isFirst && length >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() &&
            bytes[2] == 0xBF.toByte()) {
            offset = 3
        }
        val text = String(bytes, offset, length - offset, charset)
        return if (isTruncated) "$text …" else text
    }

    private fun readBlock(block: Int): List<String> {
        val lines = ArrayList<String>(LineIndex.STEP)
        val charset = charset
        forEachLine(source, index.blockStart(block), index.blockEnd(block), SHOWN_LINE_LENGTH) {
                bytes, length, isTruncated ->
            lines += decode(bytes, length, isTruncated, charset, block == 0 && lines.isEmpty())
            true
        }
        return lines
    }

    /** For the main thread only, because of the cache. */
    fun line(number: Int): String =
        blocks.getOrPut(number / LineIndex.STEP) { readBlock(number / LineIndex.STEP) }
            .getOrElse(number % LineIndex.STEP) { "" }

    fun clearCache() {
        blocks.clear()
    }

    private fun matchLines(
        block: Int,
        matches: (String) -> Boolean,
        checkCancelled: () -> Unit,
        action: (Int) -> Boolean
    ) {
        var number = block * LineIndex.STEP
        val charset = charset
        forEachLine(
            source, index.blockStart(block), index.blockEnd(block), SEARCHED_LINE_LENGTH,
            checkCancelled
        ) { bytes, length, isTruncated ->
            val text = decode(bytes, length, isTruncated, charset, number == 0)
            val result = !matches(text) || action(number)
            ++number
            result
        }
    }

    /** @return the nearest line containing [query] starting at [from] in the direction, or -1 */
    fun find(
        query: String,
        ignoreCase: Boolean,
        from: Int,
        isForward: Boolean,
        checkCancelled: () -> Unit = {}
    ): Int {
        if (query.isEmpty() || from < 0 || from >= lineCount) {
            return -1
        }
        var block = from / LineIndex.STEP
        while (block in 0..<index.blockCount) {
            checkCancelled()
            var found = -1
            matchLines(block, { it.contains(query, ignoreCase) }, checkCancelled) { number ->
                if (isForward) {
                    if (number >= from) {
                        found = number
                    }
                    found < 0
                } else {
                    if (number <= from) {
                        found = number
                    }
                    number < from
                }
            }
            if (found >= 0) {
                return found
            }
            block += if (isForward) 1 else -1
        }
        return -1
    }

    /** @return the numbers of the lines containing [query], at most [limit] */
    fun filter(
        query: String,
        ignoreCase: Boolean,
        limit: Int,
        checkCancelled: () -> Unit = {}
    ): IntArray = filter(listOf(query), ignoreCase, limit, checkCancelled)

    /** @return the numbers of the lines containing any of [queries], at most [limit] */
    fun filter(
        queries: List<String>,
        ignoreCase: Boolean,
        limit: Int,
        checkCancelled: () -> Unit = {}
    ): IntArray {
        var result = IntArray(256)
        var count = 0
        var block = 0
        while (block < index.blockCount && count < limit) {
            checkCancelled()
            matchLines(
                block, { line -> queries.any { line.contains(it, ignoreCase) } }, checkCancelled
            ) { number ->
                if (count == result.size) {
                    result = result.copyOf(result.size * 2)
                }
                result[count++] = number
                count < limit
            }
            ++block
        }
        return result.copyOf(count)
    }

    companion object {
        private const val SHOWN_LINE_LENGTH = 4000
        private const val SEARCHED_LINE_LENGTH = 64 * 1024
    }
}

/** One keyword per line. Blank lines and lines starting with # are left out. */
fun parseKeywords(text: String): List<String> =
    text.split('\n').map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.distinct()

/** UTF-8 if the beginning of the file is valid UTF-8, otherwise the Korean encoding of Windows. */
fun detectLogCharset(source: ByteSource, korean: Charset): Charset {
    val sample = ByteArray(minOf(source.size, 64 * 1024L).toInt())
    var length = source.read(0, sample, 0, sample.size)
    if (length < source.size) {
        // Don't judge a character cut in half at the end of the sample.
        while (length > 0 && sample[length - 1] != '\n'.code.toByte()) {
            --length
        }
        if (length == 0) {
            length = sample.size - 4
        }
    }
    return try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(sample, 0, length))
        Charsets.UTF_8
    } catch (e: java.nio.charset.CharacterCodingException) {
        korean
    }
}
