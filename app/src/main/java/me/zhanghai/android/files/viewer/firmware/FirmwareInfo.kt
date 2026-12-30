package me.zhanghai.android.files.viewer.firmware

import java.security.MessageDigest
import java.util.zip.CRC32

// What can be told about a firmware beyond its addresses. Nothing here depends on Android.

class Checksums(
    val crc32: Long,
    val crc16CcittFalse: Int,
    val crc16Xmodem: Int,
    val crc16Modbus: Int,
    val crc8: Int,
    val sum: Long,
    val md5: String,
    val sha256: String
)

fun checksumsOf(
    image: FirmwareImage,
    from: Long,
    to: Long,
    fill: Byte,
    checkCancelled: () -> Unit = {}
): Checksums {
    val crc32 = CRC32()
    var ccitt = 0xFFFF
    var xmodem = 0
    var modbus = 0xFFFF
    var crc8 = 0
    var sum = 0L
    val md5 = MessageDigest.getInstance("MD5")
    val sha256 = MessageDigest.getInstance("SHA-256")
    val ccittTable = IntArray(256) { index ->
        var value = index shl 8
        repeat(8) {
            value = if (value and 0x8000 != 0) (value shl 1) xor 0x1021 else value shl 1
        }
        value and 0xFFFF
    }
    val modbusTable = IntArray(256) { index ->
        var value = index
        repeat(8) { value = if (value and 1 != 0) (value ushr 1) xor 0xA001 else value ushr 1 }
        value
    }
    val crc8Table = IntArray(256) { index ->
        var value = index
        repeat(8) { value = if (value and 0x80 != 0) (value shl 1) xor 0x07 else value shl 1 }
        value and 0xFF
    }
    var done = 0L
    image.forRange(from, to, fill) { data, offset, length ->
        var position = offset
        while (position < offset + length) {
            checkCancelled()
            val end = minOf(offset + length, position + 64 * 1024)
            crc32.update(data, position, end - position)
            md5.update(data, position, end - position)
            sha256.update(data, position, end - position)
            for (index in position until end) {
                val byte = data[index].toInt() and 0xFF
                ccitt = (ccitt shl 8 and 0xFFFF) xor ccittTable[(ccitt shr 8) xor byte]
                xmodem = (xmodem shl 8 and 0xFFFF) xor ccittTable[(xmodem shr 8) xor byte]
                modbus = (modbus ushr 8) xor modbusTable[(modbus xor byte) and 0xFF]
                crc8 = crc8Table[crc8 xor byte]
                sum += byte
            }
            done += end - position
            position = end
        }
    }
    return Checksums(
        crc32.value, ccitt, xmodem, modbus, crc8, sum, toHex(md5.digest()),
        toHex(sha256.digest())
    )
}

fun toHex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it.toInt() and 0xFF) }

private fun little(data: ByteArray, offset: Int, length: Int): Long {
    var value = 0L
    for (index in offset + length - 1 downTo offset) {
        value = value * 256 + (data[index].toInt() and 0xFF)
    }
    return value
}

private fun text(data: ByteArray, offset: Int, length: Int): String {
    var end = offset
    while (end < offset + length && data[end].toInt() != 0) {
        ++end
    }
    return String(data, offset, end - offset, Charsets.UTF_8)
}

// Cortex-M.

/** The first two words of a vector table. */
class VectorTable(val address: Long, val stack: Long, val reset: Long)

/**
 * Looks for what could be the vector table of a Cortex-M at the start of a segment: a stack in the
 * RAM and a Thumb address to start at.
 *
 * @param isAddressKnown whether the start of the segment is where it really goes
 */
fun vectorTableOf(segment: Segment, isAddressKnown: Boolean): VectorTable? {
    if (segment.data.size < 64) {
        return null
    }
    val stack = little(segment.data, 0, 4)
    val reset = little(segment.data, 4, 4)
    if (stack < 0x20000000L || stack > 0x20100000L || stack % 4 != 0L) {
        return null
    }
    if (reset % 2 != 1L || reset >= 0x20000000L) {
        return null
    }
    if (isAddressKnown && (reset < segment.start || reset >= segment.end)) {
        return null
    }
    return VectorTable(segment.start, stack, reset - 1)
}

// ESP32.

class EspSegment(val address: Long, val offset: Int, val length: Int)

class EspApp(
    val projectName: String,
    val version: String,
    val date: String,
    val time: String,
    val idfVersion: String,
    val elfSha256: String
)

class EspImage(
    /** Where in the file the image starts. */
    val offset: Int,
    val chipId: Int,
    val flashMode: Int,
    val flashSpeed: Int,
    val flashSize: Int,
    val entry: Long,
    val segments: List<EspSegment>,
    val isChecksumGood: Boolean,
    /** Null if the image has no hash. */
    val isHashGood: Boolean?,
    /** Bytes that the image takes up, with checksum and hash. */
    val length: Int,
    val app: EspApp?
)

class EspPartition(
    val label: String,
    val type: Int,
    val subtype: Int,
    val offset: Long,
    val size: Long
)

class EspFile(
    val images: List<EspImage>,
    val partitions: List<EspPartition>,
    /** Where in the file the partition table is, or -1. */
    val partitionOffset: Int
)

private val ESP_CHIPS = mapOf(
    0 to "ESP32", 2 to "ESP32-S2", 5 to "ESP32-C3", 9 to "ESP32-S3", 12 to "ESP32-C2",
    13 to "ESP32-C6", 16 to "ESP32-H2", 18 to "ESP32-P4", 20 to "ESP32-C61", 23 to "ESP32-C5"
)

fun espChipName(id: Int): String = ESP_CHIPS[id] ?: "ID $id"

fun espFlashModeName(mode: Int): String =
    listOf("QIO", "QOUT", "DIO", "DOUT", "FAST READ", "SLOW READ").getOrNull(mode) ?: "$mode"

/** The meaning of this number differs between chips, so only known ones are named. */
fun espFlashSpeedName(chipId: Int, speed: Int): String {
    val name = if (chipId in listOf(0, 2, 5, 9)) {
        mapOf(0 to "40 MHz", 1 to "26 MHz", 2 to "20 MHz", 15 to "80 MHz")[speed]
    } else {
        null
    }
    return name ?: "0x%X".format(speed)
}

fun espFlashSizeName(size: Int): String = if (size <= 7) "${1 shl size} MB" else "0x%X".format(size)

private fun parseEspImage(data: ByteArray, offset: Int): EspImage? {
    if (offset + 24 > data.size || data[offset] != 0xE9.toByte()) {
        return null
    }
    val count = data[offset + 1].toInt() and 0xFF
    val mode = data[offset + 2].toInt() and 0xFF
    val chipId = little(data, offset + 12, 2).toInt()
    val hasHash = data[offset + 23].toInt()
    if (count < 1 || count > 16 || mode > 5 || hasHash !in 0..1 || chipId !in ESP_CHIPS &&
        chipId > 64) {
        return null
    }
    var position = offset + 24
    var checksum = 0xEF
    val segments = mutableListOf<EspSegment>()
    for (index in 0 until count) {
        if (position + 8 > data.size) {
            return null
        }
        val address = little(data, position, 4)
        val length = little(data, position + 4, 4)
        position += 8
        if (length > data.size - position) {
            return null
        }
        segments.add(EspSegment(address, position, length.toInt()))
        for (byte in position until position + length.toInt()) {
            checksum = checksum xor (data[byte].toInt() and 0xFF)
        }
        position += length.toInt()
    }
    // The checksum is the last byte of the next block of 16.
    val end = offset + (position - offset) / 16 * 16 + 16
    if (end > data.size) {
        return null
    }
    val isChecksumGood = (data[end - 1].toInt() and 0xFF) == checksum
    var length = end - offset
    var isHashGood: Boolean? = null
    if (hasHash == 1 && end + 32 <= data.size) {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(data, offset, end - offset)
        isHashGood = digest.digest().contentEquals(data.copyOfRange(end, end + 32))
        length += 32
    }
    var app: EspApp? = null
    val first = segments.first()
    if (first.length >= 176 && little(data, first.offset, 4) == 0xABCD5432L) {
        val at = first.offset
        app = EspApp(
            text(data, at + 48, 32), text(data, at + 16, 32), text(data, at + 96, 16),
            text(data, at + 80, 16), text(data, at + 112, 32),
            toHex(data.copyOfRange(at + 144, at + 176))
        )
    }
    val flash = data[offset + 3].toInt() and 0xFF
    return EspImage(
        offset, chipId, mode, flash and 0xF, flash shr 4, little(data, offset + 4, 4), segments,
        isChecksumGood, isHashGood, length, app
    )
}

private fun parsePartitions(data: ByteArray, offset: Int): List<EspPartition> {
    val partitions = mutableListOf<EspPartition>()
    var position = offset
    while (position + 32 <= data.size && partitions.size < 95 &&
        little(data, position, 2) == 0x50AAL) {
        partitions.add(
            EspPartition(
                text(data, position + 12, 16), data[position + 2].toInt() and 0xFF,
                data[position + 3].toInt() and 0xFF, little(data, position + 4, 4),
                little(data, position + 8, 4)
            )
        )
        position += 32
    }
    return partitions
}

/**
 * Reads a binary of an ESP32: an application or a boot loader, a partition table, or a whole flash
 * with all of them. Returns null if it is none of these.
 */
fun parseEsp(data: ByteArray): EspFile? {
    val images = mutableListOf<EspImage>()
    var partitions = emptyList<EspPartition>()
    var partitionOffset = -1
    // A table by itself, or in a flash that starts at address 0.
    for (offset in intArrayOf(0, 0x8000)) {
        val found = parsePartitions(data, offset)
        if (found.isNotEmpty()) {
            partitions = found
            partitionOffset = offset
            break
        }
    }
    parseEspImage(data, 0)?.let { images.add(it) }
    if (partitionOffset == 0x8000) {
        // The boot loader of an ESP32 and an ESP32-S2 begins at 0x1000.
        if (images.isEmpty()) {
            parseEspImage(data, 0x1000)?.let { images.add(it) }
        }
        for (partition in partitions) {
            if (partition.type == 0 && partition.offset < data.size) {
                parseEspImage(data, partition.offset.toInt())?.let { images.add(it) }
            }
        }
    }
    return if (images.isEmpty() && partitions.isEmpty()) {
        null
    } else {
        EspFile(images, partitions, partitionOffset)
    }
}

fun espPartitionKind(type: Int, subtype: Int): String =
    when (type) {
        0 -> when (subtype) {
            0 -> "app factory"
            in 0x10..0x1F -> "app ota_${subtype - 0x10}"
            0x20 -> "app test"
            else -> "app 0x%02X".format(subtype)
        }
        1 -> "data " + (mapOf(
            0 to "ota", 1 to "phy", 2 to "nvs", 3 to "coredump", 4 to "nvs_keys",
            5 to "efuse", 6 to "undefined", 0x80 to "esphttpd", 0x81 to "fat", 0x82 to "spiffs",
            0x83 to "littlefs"
        )[subtype] ?: "0x%02X".format(subtype))
        else -> "0x%02X 0x%02X".format(type, subtype)
    }

// Gecko bootloader files of Silicon Labs.

class GblTag(
    val id: Long,
    /** Where in the file the contents are. */
    val offset: Int,
    val length: Int
)

class GblApplication(val type: Long, val version: Long, val capabilities: Long, val product: String)

class GblFile(
    val version: Long,
    val type: Long,
    val tags: List<GblTag>,
    val application: GblApplication?,
    /** The version and address of a bootloader that the file brings. */
    val bootloader: Pair<Long, Long>?,
    /** The version of the firmware of the secure element that the file brings. */
    val secureElement: Long?,
    /** Null if the file ends before its end tag. */
    val isCrcGood: Boolean?,
    /** What the application consists of, if it is neither encrypted nor compressed. */
    val image: FirmwareImage?
) {
    val isEncrypted: Boolean
        get() = type and 1 != 0L

    val isSigned: Boolean
        get() = type and 0x100 != 0L
}

private const val GBL_HEADER = 0x03A617EBL
private const val GBL_APPLICATION = 0xF40A0AF4L
private const val GBL_SE_UPGRADE = 0x5EA617EBL
private const val GBL_BOOTLOADER = 0xF50909F5L
private const val GBL_PROGRAM = 0xFE0101FEL
private const val GBL_ERASE_PROGRAM = 0xFD0303FDL
private const val GBL_PROGRAM_LZ4 = 0xFD0505FDL
private const val GBL_PROGRAM_LZMA = 0xFD0707FDL
private const val GBL_END = 0xFC0404FCL

private val GBL_NAMES = mapOf(
    GBL_HEADER to "Header", 0x76A617EBL to "Version dependency", GBL_APPLICATION to "Application",
    GBL_SE_UPGRADE to "SE upgrade", GBL_BOOTLOADER to "Bootloader", GBL_PROGRAM to "Program",
    GBL_ERASE_PROGRAM to "Erase & program", GBL_PROGRAM_LZ4 to "Program (LZ4)",
    GBL_PROGRAM_LZMA to "Program (LZMA)", 0xF80A0AF8L to "Delta", 0xF80B0BF8L to "Delta (LZ4)",
    0xF80C0CF8L to "Delta (LZMA)", 0xF60808F6L to "Metadata", 0xF30B0BF3L to "Certificate",
    0xF70A0AF7L to "Signature", GBL_END to "End", 0xFA0606FAL to "Encryption init",
    0xF90707F9L to "Encrypted data"
)

fun gblTagName(id: Long): String = GBL_NAMES[id] ?: "0x%08X".format(id)

/** The address that a tag writes to, or null if it isn't one that says so. */
fun gblAddressOf(data: ByteArray, tag: GblTag): Long? =
    when (tag.id) {
        GBL_PROGRAM, GBL_ERASE_PROGRAM, GBL_PROGRAM_LZ4, GBL_PROGRAM_LZMA ->
            if (tag.length >= 4) little(data, tag.offset, 4) else null
        GBL_BOOTLOADER -> if (tag.length >= 8) little(data, tag.offset + 4, 4) else null
        else -> null
    }

fun isGbl(data: ByteArray): Boolean = data.size >= 16 && little(data, 0, 4) == GBL_HEADER

fun parseGbl(data: ByteArray): GblFile {
    if (!isGbl(data)) {
        throw FirmwareException(FirmwareError.NOT_A_RECORD)
    }
    val tags = mutableListOf<GblTag>()
    var version = 0L
    var type = 0L
    var application: GblApplication? = null
    var bootloader: Pair<Long, Long>? = null
    var secureElement: Long? = null
    var isCrcGood: Boolean? = null
    val programs = mutableListOf<Segment>()
    var isPlain = true
    var position = 0
    while (position + 8 <= data.size && tags.size < 10000) {
        val id = little(data, position, 4)
        val length = little(data, position + 4, 4)
        val offset = position + 8
        if (length > data.size - offset) {
            break
        }
        val tag = GblTag(id, offset, length.toInt())
        tags.add(tag)
        when {
            id == GBL_HEADER && length >= 8 -> {
                version = little(data, offset, 4)
                type = little(data, offset + 4, 4)
            }
            id == GBL_APPLICATION && length >= 28 -> application = GblApplication(
                little(data, offset, 4), little(data, offset + 4, 4),
                little(data, offset + 8, 4), toHex(data.copyOfRange(offset + 12, offset + 28))
            )
            id == GBL_BOOTLOADER && length >= 8 ->
                bootloader = little(data, offset, 4) to little(data, offset + 4, 4)
            id == GBL_SE_UPGRADE && length >= 8 -> secureElement = little(data, offset + 4, 4)
            (id == GBL_PROGRAM || id == GBL_ERASE_PROGRAM) && length > 4 -> programs.add(
                Segment(little(data, offset, 4), data.copyOfRange(offset + 4, offset + tag.length))
            )
            id == GBL_PROGRAM_LZ4 || id == GBL_PROGRAM_LZMA || id == 0xF80A0AF8L ||
                id == 0xF80B0BF8L || id == 0xF80C0CF8L || id == 0xF90707F9L -> isPlain = false
            id == GBL_END && length >= 4 -> {
                val crc = CRC32()
                crc.update(data, 0, offset)
                isCrcGood = crc.value == little(data, offset, 4)
            }
        }
        position = offset + tag.length
        if (id == GBL_END) {
            break
        }
    }
    val image = if (isPlain && programs.isNotEmpty()) joined(programs) else null
    return GblFile(
        version, type, tags, application, bootloader, secureElement, isCrcGood, image
    )
}

/** Puts the pieces in order and joins those that touch. */
private fun joined(pieces: List<Segment>): FirmwareImage? {
    val ordered = pieces.sortedBy { it.start }
    val segments = mutableListOf<Segment>()
    for (piece in ordered) {
        val last = segments.lastOrNull()
        when {
            last == null || piece.start > last.end -> segments.add(piece)
            piece.start == last.end ->
                segments[segments.size - 1] = Segment(last.start, last.data + piece.data)
            // Pieces that cover each other aren't an application that can be put together.
            else -> return null
        }
    }
    return FirmwareImage(segments)
}
