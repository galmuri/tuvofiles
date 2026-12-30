package me.zhanghai.android.files.viewer.firmware

import java.io.OutputStream

// Reading and writing of firmware files. Nothing here depends on Android.

/** What a file is, as far as its contents tell. */
enum class FirmwareFormat { INTEL_HEX, S_RECORD, BINARY, GBL }

enum class FirmwareError {
    NOT_A_RECORD, BAD_DIGIT, BAD_LENGTH, BAD_CHECKSUM, BAD_TYPE, NO_DATA, TOO_LARGE
}

/** @param line the line of the file that is wrong, or 0 */
class FirmwareException(val error: FirmwareError, val line: Int = 0) :
    Exception("$error in line $line")

/** Bytes without a gap. Addresses have 32 bits and are kept in a Long. */
class Segment(val start: Long, val data: ByteArray) {
    /** The address after the last byte. */
    val end: Long
        get() = start + data.size
}

class FirmwareImage(
    /** In the order of their addresses, without overlaps and not touching each other. */
    val segments: List<Segment>,
    /** Where execution starts, if the file says so. */
    val entry: Long? = null,
    /** Whether the entry is a pair of CS and IP of an 8086. */
    val isEntrySegmented: Boolean = false,
    /** The text of the S0 record. */
    val header: String? = null,
    /** How many bytes were given more than once. The last one counts. */
    val overlapped: Long = 0,
    /** Whether the record that ends the file is missing. */
    val isEndMissing: Boolean = false
) {
    val dataSize: Long = segments.sumOf { it.data.size.toLong() }

    val start: Long
        get() = segments.firstOrNull()?.start ?: 0

    val end: Long
        get() = segments.lastOrNull()?.end ?: 0

    /**
     * Passes on the bytes from [from] up to but without [to] in pieces, with [fill] wherever the
     * image has nothing.
     */
    fun forRange(from: Long, to: Long, fill: Byte, consume: (ByteArray, Int, Int) -> Unit) {
        val filler = ByteArray(FILL_SIZE) { fill }
        fun fillUp(count: Long) {
            var left = count
            while (left > 0) {
                val size = minOf(left, filler.size.toLong()).toInt()
                consume(filler, 0, size)
                left -= size
            }
        }
        var position = from
        for (segment in segments) {
            if (segment.end <= position) {
                continue
            }
            if (segment.start >= to) {
                break
            }
            if (segment.start > position) {
                fillUp(segment.start - position)
                position = segment.start
            }
            val offset = (position - segment.start).toInt()
            val size = (minOf(segment.end, to) - position).toInt()
            consume(segment.data, offset, size)
            position += size
        }
        if (position < to) {
            fillUp(to - position)
        }
    }

    private companion object {
        const val FILL_SIZE = 64 * 1024
    }
}

/** The most data a file may hold. */
const val MAX_DATA_SIZE = 32 * 1024 * 1024

/** The most that is written or checked in one go, gaps included. */
const val MAX_RANGE_SIZE = 64L * 1024 * 1024

private const val ADDRESS_LIMIT = 0x1_0000_0000L

/** Puts pieces that arrive in any order together to segments. */
private class Collector {
    private var data = ByteArray(64 * 1024)
    private var size = 0
    private var starts = LongArray(1024)
    private var offsets = IntArray(1024)
    private var lengths = IntArray(1024)
    private var count = 0

    fun add(address: Long, bytes: ByteArray, offset: Int, length: Int) {
        if (length == 0) {
            return
        }
        if (size + length > MAX_DATA_SIZE) {
            throw FirmwareException(FirmwareError.TOO_LARGE)
        }
        if (size + length > data.size) {
            data = data.copyOf(maxOf(data.size * 2, size + length))
        }
        bytes.copyInto(data, size, offset, offset + length)
        // Records mostly follow each other, so they are joined right away.
        if (count > 0 && starts[count - 1] + lengths[count - 1] == address) {
            lengths[count - 1] += length
        } else {
            if (count == starts.size) {
                starts = starts.copyOf(count * 2)
                offsets = offsets.copyOf(count * 2)
                lengths = lengths.copyOf(count * 2)
            }
            starts[count] = address
            offsets[count] = size
            lengths[count] = length
            ++count
        }
        size += length
    }

    fun build(): Pair<List<Segment>, Long> {
        if (count == 0) {
            return emptyList<Segment>() to 0L
        }
        val order = (0 until count).sortedBy { starts[it] }
        val ranges = mutableListOf<LongArray>()
        for (piece in order) {
            val start = starts[piece]
            val end = start + lengths[piece]
            val last = ranges.lastOrNull()
            if (last != null && start <= last[1]) {
                last[1] = maxOf(last[1], end)
            } else {
                ranges.add(longArrayOf(start, end))
            }
        }
        val buffers = ranges.map { ByteArray((it[1] - it[0]).toInt()) }
        // In the order of the file, so that what comes later takes the place of what was there.
        for (piece in 0 until count) {
            var low = 0
            var high = ranges.size - 1
            while (low < high) {
                val middle = (low + high + 1) / 2
                if (ranges[middle][0] <= starts[piece]) {
                    low = middle
                } else {
                    high = middle - 1
                }
            }
            data.copyInto(
                buffers[low], (starts[piece] - ranges[low][0]).toInt(), offsets[piece],
                offsets[piece] + lengths[piece]
            )
        }
        val segments = ranges.mapIndexed { index, range -> Segment(range[0], buffers[index]) }
        return segments to size - segments.sumOf { it.data.size.toLong() }
    }
}

/** Calls [action] with the start, end and number of every line that isn't blank. */
private fun forEachLine(text: ByteArray, action: (Int, Int, Int) -> Boolean) {
    var position = 0
    // The mark that some editors put at the start of a file.
    if (text.size >= 3 && text[0] == 0xEF.toByte() && text[1] == 0xBB.toByte() &&
        text[2] == 0xBF.toByte()) {
        position = 3
    }
    var number = 0
    while (position < text.size) {
        var end = position
        while (end < text.size && text[end] != '\n'.code.toByte() &&
            text[end] != '\r'.code.toByte()) {
            ++end
        }
        ++number
        var from = position
        var to = end
        while (from < to && isBlank(text[from])) {
            ++from
        }
        while (to > from && isBlank(text[to - 1])) {
            --to
        }
        if (from < to && !action(from, to, number)) {
            return
        }
        position = end + 1
        if (end < text.size && text[end] == '\r'.code.toByte() && position < text.size &&
            text[position] == '\n'.code.toByte()) {
            ++position
        }
    }
}

private fun isBlank(byte: Byte): Boolean =
    byte == ' '.code.toByte() || byte == '\t'.code.toByte() || byte.toInt() == 0 ||
        byte.toInt() == 0x1A

private fun digit(byte: Byte, line: Int): Int {
    val digit = Character.digit(byte.toInt().toChar(), 16)
    if (digit < 0) {
        throw FirmwareException(FirmwareError.BAD_DIGIT, line)
    }
    return digit
}

/** Turns the digits from [from] up to [to] into bytes in [into] and returns their number. */
private fun decode(text: ByteArray, from: Int, to: Int, into: ByteArray, line: Int): Int {
    val length = to - from
    if (length % 2 != 0 || length / 2 > into.size) {
        throw FirmwareException(FirmwareError.BAD_LENGTH, line)
    }
    for (index in 0 until length / 2) {
        into[index] = (digit(text[from + index * 2], line) * 16 +
            digit(text[from + index * 2 + 1], line)).toByte()
    }
    return length / 2
}

private fun bigEndian(bytes: ByteArray, offset: Int, length: Int): Long {
    var value = 0L
    for (index in offset until offset + length) {
        value = value * 256 + (bytes[index].toInt() and 0xFF)
    }
    return value
}

fun parseIntelHex(text: ByteArray): FirmwareImage {
    val collector = Collector()
    val record = ByteArray(5 + 255)
    var base = 0L
    var isLinear = true
    var entry: Long? = null
    var isEntrySegmented = false
    var isEnded = false
    forEachLine(text) { from, to, line ->
        if (text[from] != ':'.code.toByte()) {
            throw FirmwareException(FirmwareError.NOT_A_RECORD, line)
        }
        val size = decode(text, from + 1, to, record, line)
        if (size < 5 || size != 5 + (record[0].toInt() and 0xFF)) {
            throw FirmwareException(FirmwareError.BAD_LENGTH, line)
        }
        var sum = 0
        for (index in 0 until size) {
            sum += record[index].toInt()
        }
        if (sum and 0xFF != 0) {
            throw FirmwareException(FirmwareError.BAD_CHECKSUM, line)
        }
        val length = size - 5
        val address = bigEndian(record, 1, 2)
        fun value(expected: Int): Long {
            if (length != expected) {
                throw FirmwareException(FirmwareError.BAD_LENGTH, line)
            }
            return bigEndian(record, 4, expected)
        }
        when (record[3].toInt() and 0xFF) {
            0 -> {
                if (isLinear) {
                    if (base + address + length > ADDRESS_LIMIT) {
                        throw FirmwareException(FirmwareError.BAD_LENGTH, line)
                    }
                    collector.add(base + address, record, 4, length)
                } else {
                    // The offset goes around within the 64 KB of a segment.
                    val first = minOf(length.toLong(), 0x10000 - address).toInt()
                    collector.add(base + address, record, 4, first)
                    collector.add(base, record, 4 + first, length - first)
                }
            }
            1 -> isEnded = true
            2 -> {
                base = value(2) * 16
                isLinear = false
            }
            3 -> {
                entry = value(4)
                isEntrySegmented = true
            }
            4 -> {
                base = value(2) * 0x10000
                isLinear = true
            }
            5 -> {
                entry = value(4)
                isEntrySegmented = false
            }
            else -> throw FirmwareException(FirmwareError.BAD_TYPE, line)
        }
        !isEnded
    }
    val (segments, overlapped) = collector.build()
    if (segments.isEmpty()) {
        throw FirmwareException(FirmwareError.NO_DATA)
    }
    return FirmwareImage(segments, entry, isEntrySegmented, null, overlapped, !isEnded)
}

fun parseSRecord(text: ByteArray): FirmwareImage {
    val collector = Collector()
    val record = ByteArray(1 + 255)
    var entry: Long? = null
    var header: String? = null
    var isEnded = false
    forEachLine(text) { from, to, line ->
        if (to - from < 4 || (text[from] != 'S'.code.toByte() &&
                text[from] != 's'.code.toByte())) {
            // Some tools put lines with symbols between the records.
            if (text[from] == '$'.code.toByte()) {
                return@forEachLine true
            }
            throw FirmwareException(FirmwareError.NOT_A_RECORD, line)
        }
        val type = text[from + 1] - '0'.code.toByte()
        val addressSize = when (type) {
            0, 1, 5, 9 -> 2
            2, 6, 8 -> 3
            3, 7 -> 4
            else -> throw FirmwareException(FirmwareError.BAD_TYPE, line)
        }
        val size = decode(text, from + 2, to, record, line)
        if (size != 1 + (record[0].toInt() and 0xFF) || size < 2 + addressSize) {
            throw FirmwareException(FirmwareError.BAD_LENGTH, line)
        }
        var sum = 0
        for (index in 0 until size) {
            sum += record[index].toInt() and 0xFF
        }
        if (sum and 0xFF != 0xFF) {
            throw FirmwareException(FirmwareError.BAD_CHECKSUM, line)
        }
        val address = bigEndian(record, 1, addressSize)
        val length = size - 2 - addressSize
        when (type) {
            0 -> header = String(record, 1 + addressSize, length, Charsets.ISO_8859_1)
                .map { if (it < ' ' || it > '~') ' ' else it }
                .joinToString("")
                .trim()
                .ifEmpty { null }
            1, 2, 3 -> {
                if (address + length > ADDRESS_LIMIT) {
                    throw FirmwareException(FirmwareError.BAD_LENGTH, line)
                }
                collector.add(address, record, 1 + addressSize, length)
            }
            7, 8, 9 -> {
                entry = address
                isEnded = true
            }
        }
        !isEnded
    }
    val (segments, overlapped) = collector.build()
    if (segments.isEmpty()) {
        throw FirmwareException(FirmwareError.NO_DATA)
    }
    return FirmwareImage(segments, entry, false, header, overlapped, !isEnded)
}

fun binaryImage(data: ByteArray, base: Long): FirmwareImage {
    if (data.isEmpty()) {
        throw FirmwareException(FirmwareError.NO_DATA)
    }
    if (base < 0 || base + data.size > ADDRESS_LIMIT) {
        throw FirmwareException(FirmwareError.TOO_LARGE)
    }
    return FirmwareImage(listOf(Segment(base, data)))
}

/** Whether the first line that isn't blank is a good record of the given kind. */
private fun startsAs(data: ByteArray, parse: (ByteArray) -> FirmwareImage): Boolean {
    val head = data.copyOf(minOf(data.size, 4096))
    var isGood = false
    forEachLine(head) { from, to, _ ->
        isGood = try {
            parse(head.copyOfRange(from, to))
            true
        } catch (e: FirmwareException) {
            // A record without data is a good record too.
            e.error == FirmwareError.NO_DATA
        }
        false
    }
    return isGood
}

/** @param name tells what is meant by a file whose first line is damaged */
fun detectFormat(data: ByteArray, name: String): FirmwareFormat {
    if (isGbl(data)) {
        return FirmwareFormat.GBL
    }
    val extension = name.substringAfterLast('.', "").lowercase()
    var position = if (data.size >= 3 && data[0] == 0xEF.toByte()) 3 else 0
    while (position < data.size && position < 4096 &&
        (isBlank(data[position]) || data[position] == '\n'.code.toByte() ||
            data[position] == '\r'.code.toByte())) {
        ++position
    }
    val first = if (position < data.size) data[position].toInt().toChar() else ' '
    if (first == ':' && (extension in HEX_EXTENSIONS || startsAs(data, ::parseIntelHex))) {
        return FirmwareFormat.INTEL_HEX
    }
    if ((first == 'S' || first == 's') &&
        (extension in S_RECORD_EXTENSIONS || startsAs(data, ::parseSRecord))) {
        return FirmwareFormat.S_RECORD
    }
    return FirmwareFormat.BINARY
}

val HEX_EXTENSIONS = listOf("hex", "ihex", "ihx")

val S_RECORD_EXTENSIONS = listOf("srec", "s19", "s28", "s37", "mot", "sre")

private const val RECORD_SIZE = 16

private const val DIGITS = "0123456789ABCDEF"

private class RecordWriter(private val output: OutputStream) {
    private val line = StringBuilder()

    var sum = 0
        private set

    fun begin(start: String) {
        line.setLength(0)
        line.append(start)
        sum = 0
    }

    fun byte(value: Int) {
        line.append(DIGITS[value shr 4 and 0xF]).append(DIGITS[value and 0xF])
        sum += value and 0xFF
    }

    fun number(value: Long, size: Int) {
        for (index in size - 1 downTo 0) {
            byte((value shr (index * 8)).toInt() and 0xFF)
        }
    }

    fun end(checksum: Int) {
        byte(checksum and 0xFF)
        line.append("\r\n")
        output.write(line.toString().toByteArray(Charsets.US_ASCII))
    }
}

fun writeIntelHex(image: FirmwareImage, output: OutputStream, checkCancelled: () -> Unit = {}) {
    val writer = RecordWriter(output)
    fun record(type: Int, address: Int, length: Int, data: () -> Unit) {
        writer.begin(":")
        writer.byte(length)
        writer.number(address.toLong(), 2)
        writer.byte(type)
        data()
        writer.end(-writer.sum)
    }
    var upper = 0L
    var records = 0
    for (segment in image.segments) {
        var offset = 0
        while (offset < segment.data.size) {
            if (++records % 4096 == 0) {
                checkCancelled()
            }
            val address = segment.start + offset
            if (address shr 16 != upper) {
                upper = address shr 16
                record(4, 0, 2) { writer.number(upper, 2) }
            }
            val low = (address and 0xFFFF).toInt()
            val length = minOf(RECORD_SIZE, segment.data.size - offset, 0x10000 - low)
            val from = offset
            record(0, low, length) {
                for (index in from until from + length) {
                    writer.byte(segment.data[index].toInt() and 0xFF)
                }
            }
            offset += length
        }
    }
    val entry = image.entry
    if (entry != null) {
        record(if (image.isEntrySegmented) 3 else 5, 0, 4) { writer.number(entry, 4) }
    }
    record(1, 0, 0) {}
}

fun writeSRecord(
    image: FirmwareImage,
    name: String,
    output: OutputStream,
    checkCancelled: () -> Unit = {}
) {
    val writer = RecordWriter(output)
    // An 8086 start address turns into the plain address that it means.
    val entry = image.entry?.let {
        if (image.isEntrySegmented) (it shr 16) * 16 + (it and 0xFFFF) else it
    }
    val highest = maxOf(image.end - 1, entry ?: 0)
    val addressSize = when {
        highest <= 0xFFFF -> 2
        highest <= 0xFFFFFF -> 3
        else -> 4
    }
    fun record(type: Int, address: Long, size: Int, length: Int, data: () -> Unit) {
        writer.begin("S$type")
        writer.byte(size + length + 1)
        writer.number(address, size)
        data()
        writer.end(writer.sum.inv())
    }
    val title = (image.header ?: name).map { if (it < ' ' || it > '~') '_' else it }
        .joinToString("")
        .take(40)
    record(0, 0, 2, title.length) { title.forEach { writer.byte(it.code) } }
    var records = 0
    for (segment in image.segments) {
        var offset = 0
        while (offset < segment.data.size) {
            if (++records % 4096 == 0) {
                checkCancelled()
            }
            val length = minOf(RECORD_SIZE, segment.data.size - offset)
            val from = offset
            record(addressSize - 1, segment.start + offset, addressSize, length) {
                for (index in from until from + length) {
                    writer.byte(segment.data[index].toInt() and 0xFF)
                }
            }
            offset += length
        }
    }
    if (records <= 0xFFFF) {
        record(5, records.toLong(), 2, 0) {}
    } else {
        record(6, records.toLong(), 3, 0) {}
    }
    record(11 - addressSize, entry ?: 0, addressSize, 0) {}
}
