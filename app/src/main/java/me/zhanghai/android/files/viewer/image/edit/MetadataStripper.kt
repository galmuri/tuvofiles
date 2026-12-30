package me.zhanghai.android.files.viewer.image.edit

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.CRC32

// Removes information about a picture without decoding it, so that the picture itself stays exactly
// the same. Nothing here depends on Android.

class StripResult(
    val bytes: ByteArray,
    /** EXIF: date, place, camera and a small copy of the picture. */
    val hasExif: Boolean,
    /** XMP: editing history and similar. */
    val hasXmp: Boolean,
    /** IPTC: captions, author and similar. */
    val hasIptc: Boolean,
    val hasComment: Boolean,
    val hasOther: Boolean,
    /** Data after the end of the picture, such as the video of a motion photo. */
    val trailerSize: Int
) {
    val isChanged: Boolean
        get() = hasExif || hasXmp || hasIptc || hasComment || hasOther || trailerSize > 0
}

private class Found {
    var exif = false
    var xmp = false
    var iptc = false
    var comment = false
    var other = false
    var trailer = 0

    fun result(bytes: ByteArray) = StripResult(bytes, exif, xmp, iptc, comment, other, trailer)
}

/** @return null if the format isn't supported, which are all but JPEG, PNG and WebP */
fun stripMetadata(data: ByteArray): StripResult? =
    when {
        isJpeg(data) -> stripJpeg(data)
        isPng(data) -> stripPng(data)
        isWebP(data) -> stripWebP(data)
        else -> null
    }

private val PNG_SIGNATURE = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

fun isJpeg(data: ByteArray): Boolean =
    data.size > 3 && data[0] == 0xFF.toByte() && data[1] == 0xD8.toByte()

private fun isPng(data: ByteArray): Boolean = data.size > 8 && data.matches(0, PNG_SIGNATURE)

private fun isWebP(data: ByteArray): Boolean =
    data.size > 12 && data.matches(0, "RIFF") && data.matches(8, "WEBP")

private fun ByteArray.matches(offset: Int, expected: ByteArray): Boolean =
    offset >= 0 && offset + expected.size <= size &&
        expected.indices.all { this[offset + it] == expected[it] }

private fun ByteArray.matches(offset: Int, expected: String): Boolean =
    matches(offset, expected.toByteArray(Charsets.ISO_8859_1))

private fun ByteArray.unsigned(offset: Int): Int = this[offset].toInt() and 0xFF

private fun ByteArray.number(offset: Int, length: Int, isLittleEndian: Boolean): Long {
    if (offset < 0 || offset + length > size) {
        throw IOException("The file is damaged")
    }
    var value = 0L
    for (index in 0..<length) {
        val position = if (isLittleEndian) offset + length - 1 - index else offset + index
        value = value shl 8 or unsigned(position).toLong()
    }
    return value
}

/** The orientation of the EXIF data starting at the TIFF header, or 1. */
private fun tiffOrientation(data: ByteArray, tiff: Int, end: Int): Int {
    if (tiff + 8 > end) {
        return 1
    }
    val isLittleEndian = data.matches(tiff, "II")
    if (!isLittleEndian && !data.matches(tiff, "MM")) {
        return 1
    }
    val directory = tiff + data.number(tiff + 4, 4, isLittleEndian)
    if (directory < tiff + 8 || directory + 2 > end) {
        return 1
    }
    val count = data.number(directory.toInt(), 2, isLittleEndian).toInt()
    for (index in 0..<count) {
        val entry = directory.toInt() + 2 + index * 12
        if (entry + 12 > end) {
            break
        }
        if (data.number(entry, 2, isLittleEndian) == 0x0112L) {
            val value = data.number(entry + 8, 2, isLittleEndian).toInt()
            return if (value in 1..8) value else 1
        }
    }
    return 1
}

/** A JPEG segment of EXIF data saying nothing but which way up the picture is. */
private fun orientationSegment(orientation: Int): ByteArray =
    byteArrayOf(
        0xFF.toByte(), 0xE1.toByte(), 0, 34,
        'E'.code.toByte(), 'x'.code.toByte(), 'i'.code.toByte(), 'f'.code.toByte(), 0, 0,
        'M'.code.toByte(), 'M'.code.toByte(), 0, 42, 0, 0, 0, 8,
        0, 1,
        0x01, 0x12, 0, 3, 0, 0, 0, 1, 0, orientation.toByte(), 0, 0,
        0, 0, 0, 0
    )

private fun stripJpeg(data: ByteArray): StripResult {
    val found = Found()
    val head = ByteArrayOutputStream()
    val body = ByteArrayOutputStream(data.size)
    head.write(data, 0, 2)
    var orientation = 1
    var position = 2
    var isFirst = true
    while (position < data.size) {
        if (data[position] != 0xFF.toByte()) {
            throw IOException("The file is damaged")
        }
        // Markers may be padded with more 0xFF.
        while (position + 1 < data.size && data[position + 1] == 0xFF.toByte()) {
            ++position
        }
        if (position + 1 >= data.size) {
            break
        }
        val marker = data.unsigned(position + 1)
        if (marker == 0xD9) {
            body.write(data, position, 2)
            found.trailer = data.size - position - 2
            break
        }
        if (marker == 0x01 || marker in 0xD0..0xD8) {
            body.write(data, position, 2)
            position += 2
            continue
        }
        val length = data.number(position + 2, 2, false).toInt()
        val end = position + 2 + length
        if (length < 2 || end > data.size) {
            throw IOException("The file is damaged")
        }
        val content = position + 4
        val keep = when (marker) {
            0xE0 -> data.matches(content, "JFIF\u0000").also { if (!it) found.other = true }
            0xE1 -> {
                if (data.matches(content, "Exif\u0000\u0000")) {
                    orientation = tiffOrientation(data, content + 6, end)
                    val isOurs = orientation != 1 &&
                        data.copyOfRange(position, end)
                            .contentEquals(orientationSegment(orientation))
                    if (!isOurs) {
                        found.exif = true
                    }
                } else if (data.matches(content, "http://ns.adobe.com/x")) {
                    found.xmp = true
                } else {
                    found.other = true
                }
                false
            }
            // Colors are described here, and must stay.
            0xE2 -> data.matches(content, "ICC_PROFILE\u0000").also { if (!it) found.other = true }
            0xEE -> true
            0xED -> {
                found.iptc = true
                false
            }
            in 0xE3..0xEF -> {
                found.other = true
                false
            }
            0xFE -> {
                found.comment = true
                false
            }
            else -> true
        }
        if (keep) {
            (if (marker == 0xE0 && isFirst) head else body).write(data, position, end - position)
        }
        isFirst = false
        position = end
        if (marker == 0xDA) {
            // The compressed picture follows, up to the next real marker.
            var next = position
            while (next < data.size) {
                if (data[next] == 0xFF.toByte() && next + 1 < data.size) {
                    val value = data.unsigned(next + 1)
                    if (value != 0 && value != 0xFF && value !in 0xD0..0xD7) {
                        break
                    }
                }
                ++next
            }
            body.write(data, position, next - position)
            position = next
        }
    }
    val output = ByteArrayOutputStream(data.size)
    head.writeTo(output)
    if (orientation != 1) {
        output.write(orientationSegment(orientation))
    }
    body.writeTo(output)
    return found.result(output.toByteArray())
}

private fun stripPng(data: ByteArray): StripResult {
    val found = Found()
    val output = ByteArrayOutputStream(data.size)
    output.write(data, 0, 8)
    var position = 8
    while (position < data.size) {
        val length = data.number(position, 4, false)
        val end = position + 12 + length
        if (end > data.size) {
            throw IOException("The file is damaged")
        }
        val type = String(data, position + 4, 4, Charsets.ISO_8859_1)
        val keep = when (type) {
            "eXIf" -> {
                found.exif = true
                false
            }
            "iTXt" -> {
                if (data.matches(position + 8, "XML:com.adobe.xmp")) {
                    found.xmp = true
                } else {
                    found.comment = true
                }
                false
            }
            "tEXt", "zTXt" -> {
                found.comment = true
                false
            }
            "tIME" -> {
                found.other = true
                false
            }
            else -> true
        }
        if (keep) {
            output.write(data, position, (end - position).toInt())
        }
        position = end.toInt()
        if (type == "IEND") {
            found.trailer = data.size - position
            break
        }
    }
    return found.result(output.toByteArray())
}

private fun stripWebP(data: ByteArray): StripResult {
    val found = Found()
    val riffEnd = 8 + data.number(4, 4, true)
    if (riffEnd > data.size) {
        throw IOException("The file is damaged")
    }
    val chunks = ByteArrayOutputStream(data.size)
    var position = 12
    while (position + 8 <= riffEnd) {
        val size = data.number(position + 4, 4, true)
        if (position + 8 + size > riffEnd) {
            throw IOException("The file is damaged")
        }
        val end = minOf(position + 8 + size + (size and 1), riffEnd).toInt()
        val type = String(data, position, 4, Charsets.ISO_8859_1)
        when (type) {
            "EXIF" -> found.exif = true
            "XMP " -> found.xmp = true
            "VP8X" -> {
                val chunk = data.copyOfRange(position, end)
                // Clear the flags saying that EXIF and XMP are present.
                chunk[8] = (chunk[8].toInt() and (0x08 or 0x04).inv()).toByte()
                chunks.write(chunk)
            }
            else -> chunks.write(data, position, end - position)
        }
        position = end
    }
    found.trailer = (data.size - riffEnd).toInt()
    val output = ByteArrayOutputStream(chunks.size() + 12)
    output.write(data, 0, 4)
    val riffSize = chunks.size() + 4
    for (index in 0..<4) {
        output.write(riffSize shr (index * 8) and 0xFF)
    }
    output.write(data, 8, 4)
    chunks.writeTo(output)
    return found.result(output.toByteArray())
}

class LocationResult(val bytes: ByteArray, val hadLocation: Boolean)

/**
 * Removes only where a picture was taken, keeping the date, the camera and so on.
 *
 * @return null if the format isn't supported, as with [stripMetadata]
 */
fun removeLocation(data: ByteArray): LocationResult? =
    when {
        isJpeg(data) -> removeJpegLocation(data)
        isPng(data) -> removePngLocation(data)
        isWebP(data) -> removeWebPLocation(data)
        else -> null
    }

private fun ByteArray.contains(from: Int, to: Int, expected: ByteArray): Boolean {
    for (index in from..to - expected.size) {
        if (matches(index, expected)) {
            return true
        }
    }
    return false
}

private fun ByteArray.mentionsGps(from: Int, to: Int): Boolean =
    contains(from, to, "GPS".toByteArray(Charsets.ISO_8859_1))

/** Where videos, such as those of motion photos, say where they were taken. */
private fun ByteArray.hasVideoLocation(from: Int): Boolean =
    contains(from, size, byteArrayOf(0xA9.toByte(), 'x'.code.toByte(), 'y'.code.toByte(),
        'z'.code.toByte()))

/** Sizes of the TIFF value types, by their numbers. */
private val TIFF_TYPE_SIZES = intArrayOf(0, 1, 1, 2, 4, 8, 1, 1, 2, 4, 8, 4, 8, 4)

private fun ByteArray.putNumber(offset: Int, length: Int, isLittleEndian: Boolean, value: Long) {
    for (index in 0..<length) {
        val position = if (isLittleEndian) offset + index else offset + length - 1 - index
        this[position] = (value shr (index * 8)).toByte()
    }
}

/**
 * Erases the GPS directory of the EXIF data starting at the TIFF header, changing [data] itself
 * without moving anything else.
 *
 * @return whether there was one
 * @throws IOException if the data can't be understood, so that nothing is claimed to be removed
 */
private fun eraseGps(data: ByteArray, tiff: Int, end: Int): Boolean {
    fun damaged(): Nothing = throw IOException("The EXIF data is damaged")
    if (tiff + 8 > end) {
        damaged()
    }
    val isLittleEndian = data.matches(tiff, "II")
    if (!isLittleEndian && !data.matches(tiff, "MM")) {
        damaged()
    }
    fun read(offset: Int, length: Int): Long {
        if (offset < tiff || offset + length > end) {
            damaged()
        }
        return data.number(offset, length, isLittleEndian)
    }
    fun position(offset: Long): Int {
        if (offset < 8 || offset > end - tiff) {
            damaged()
        }
        return tiff + offset.toInt()
    }
    val directory = position(read(tiff + 4, 4))
    var isFound = false
    while (true) {
        val count = read(directory, 2).toInt()
        val entriesEnd = directory + 2 + count * 12
        if (entriesEnd > end) {
            damaged()
        }
        val entry = (0..<count).map { directory + 2 + it * 12 }
            .firstOrNull { read(it, 2) == 0x8825L } ?: return isFound
        val pointer = read(entry + 8, 4)
        if (pointer != 0L) {
            val gps = position(pointer)
            val gpsCount = read(gps, 2).toInt()
            val gpsEnd = gps + 2 + gpsCount * 12
            if (gpsEnd > end) {
                damaged()
            }
            for (index in 0..<gpsCount) {
                val item = gps + 2 + index * 12
                val type = read(item + 2, 2).toInt()
                val size = (TIFF_TYPE_SIZES.getOrNull(type) ?: 0) * read(item + 4, 4)
                if (size > 4) {
                    val value = position(read(item + 8, 4))
                    if (value + size > end) {
                        damaged()
                    }
                    data.fill(0, value, value + size.toInt())
                }
            }
            data.fill(0, gps, minOf(gpsEnd + 4, end))
        }
        // Close the gap left by the pointer, including the position of the next directory.
        val tail = minOf(entriesEnd + 4, end)
        data.copyInto(data, entry, entry + 12, tail)
        data.fill(0, tail - 12, tail)
        data.putNumber(directory, 2, isLittleEndian, count - 1L)
        isFound = true
    }
}

private fun removeJpegLocation(original: ByteArray): LocationResult {
    val data = original.copyOf()
    var hadLocation = false
    val output = ByteArrayOutputStream(data.size)
    output.write(data, 0, 2)
    // Pictures stored after the first one, listed here, are given up together with the rest.
    val listings = mutableListOf<IntRange>()
    var position = 2
    var trailerStart = data.size
    while (position < data.size) {
        if (data[position] != 0xFF.toByte()) {
            throw IOException("The file is damaged")
        }
        while (position + 1 < data.size && data[position + 1] == 0xFF.toByte()) {
            ++position
        }
        if (position + 1 >= data.size) {
            break
        }
        val marker = data.unsigned(position + 1)
        if (marker == 0xD9) {
            output.write(data, position, 2)
            trailerStart = position + 2
            break
        }
        if (marker == 0x01 || marker in 0xD0..0xD8) {
            output.write(data, position, 2)
            position += 2
            continue
        }
        val length = data.number(position + 2, 2, false).toInt()
        var end = position + 2 + length
        if (length < 2 || end > data.size) {
            throw IOException("The file is damaged")
        }
        val content = position + 4
        var keep = true
        if (marker == 0xE1) {
            if (data.matches(content, "Exif\u0000\u0000")) {
                if (eraseGps(data, content + 6, end)) {
                    hadLocation = true
                }
            } else if (data.matches(content, "http://ns.adobe.com/x") &&
                data.mentionsGps(content, end)) {
                hadLocation = true
                keep = false
            }
        } else if (marker == 0xE2 && data.matches(content, "MPF\u0000")) {
            listings += output.size()..<output.size() + (end - position)
        }
        if (keep) {
            output.write(data, position, end - position)
        }
        position = end
        if (marker == 0xDA) {
            var next = position
            while (next < data.size) {
                if (data[next] == 0xFF.toByte() && next + 1 < data.size) {
                    val value = data.unsigned(next + 1)
                    if (value != 0 && value != 0xFF && value !in 0xD0..0xD7) {
                        break
                    }
                }
                ++next
            }
            output.write(data, position, next - position)
            position = next
        }
    }
    if (trailerStart < data.size && data.hasVideoLocation(trailerStart)) {
        hadLocation = true
    }
    if (!hadLocation) {
        return LocationResult(original, false)
    }
    var bytes = output.toByteArray()
    for (range in listings.asReversed()) {
        bytes = bytes.copyOfRange(0, range.first) + bytes.copyOfRange(range.last + 1, bytes.size)
    }
    return LocationResult(bytes, true)
}

private fun removePngLocation(data: ByteArray): LocationResult {
    var hadLocation = false
    val output = ByteArrayOutputStream(data.size)
    output.write(data, 0, 8)
    var position = 8
    var trailerStart = data.size
    while (position < data.size) {
        val length = data.number(position, 4, false)
        if (position + 12 + length > data.size) {
            throw IOException("The file is damaged")
        }
        val end = (position + 12 + length).toInt()
        val type = String(data, position + 4, 4, Charsets.ISO_8859_1)
        var chunk: ByteArray? = data.copyOfRange(position, end)
        if (type == "eXIf") {
            val copy = chunk!!
            if (eraseGps(copy, 8, copy.size - 4)) {
                hadLocation = true
                val checksum = CRC32()
                checksum.update(copy, 4, copy.size - 8)
                copy.putNumber(copy.size - 4, 4, false, checksum.value)
            }
        } else if (type == "iTXt" || type == "tEXt" || type == "zTXt") {
            val isProfile = data.matches(position + 8, "Raw profile type")
            val isXmp = data.matches(position + 8, "XML:com.adobe.xmp\u0000")
            // A compressed one can't be looked into.
            val isCompressedXmp = isXmp && type == "iTXt" &&
                position + 26 < end && data[position + 26] != 0.toByte()
            if (isProfile || isCompressedXmp || data.mentionsGps(position + 8, end - 4)) {
                hadLocation = true
                chunk = null
            }
        }
        chunk?.let { output.write(it) }
        position = end
        if (type == "IEND") {
            trailerStart = position
            break
        }
    }
    if (trailerStart < data.size && data.hasVideoLocation(trailerStart)) {
        hadLocation = true
    }
    return if (hadLocation) {
        LocationResult(output.toByteArray(), true)
    } else {
        LocationResult(data, false)
    }
}

private fun removeWebPLocation(data: ByteArray): LocationResult {
    val riffEnd = 8 + data.number(4, 4, true)
    if (riffEnd > data.size) {
        throw IOException("The file is damaged")
    }
    var hadLocation = false
    var isXmpRemoved = false
    val chunks = mutableListOf<ByteArray>()
    var position = 12
    while (position + 8 <= riffEnd) {
        val size = data.number(position + 4, 4, true)
        if (position + 8 + size > riffEnd) {
            throw IOException("The file is damaged")
        }
        val end = minOf(position + 8 + size + (size and 1), riffEnd).toInt()
        val type = String(data, position, 4, Charsets.ISO_8859_1)
        val chunk = data.copyOfRange(position, end)
        var keep = true
        if (type == "EXIF") {
            val start = if (chunk.matches(8, "Exif\u0000\u0000")) 14 else 8
            if (eraseGps(chunk, start, 8 + size.toInt())) {
                hadLocation = true
            }
        } else if (type == "XMP " && chunk.mentionsGps(8, chunk.size)) {
            hadLocation = true
            isXmpRemoved = true
            keep = false
        }
        if (keep) {
            chunks += chunk
        }
        position = end
    }
    if (riffEnd < data.size && data.hasVideoLocation(riffEnd.toInt())) {
        hadLocation = true
    }
    if (!hadLocation) {
        return LocationResult(data, false)
    }
    if (isXmpRemoved) {
        chunks.filter { it.matches(0, "VP8X") }.forEach {
            it[8] = (it[8].toInt() and 0x04.inv()).toByte()
        }
    }
    val output = ByteArrayOutputStream(data.size)
    output.write(data, 0, 12)
    chunks.forEach { output.write(it) }
    val bytes = output.toByteArray()
    bytes.putNumber(4, 4, true, bytes.size - 8L)
    return LocationResult(bytes, true)
}
