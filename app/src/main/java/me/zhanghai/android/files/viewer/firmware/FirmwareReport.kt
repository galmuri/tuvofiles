package me.zhanghai.android.files.viewer.firmware

import android.content.Context
import me.zhanghai.android.files.R

/** What has been read from a file. */
class Firmware(
    val format: FirmwareFormat,
    val fileSize: Int,
    /** What can be saved in another format, if anything. */
    val image: FirmwareImage?,
    val esp: EspFile?,
    val gbl: GblFile?,
    /** The contents of a binary or GBL file. */
    val data: ByteArray?
)

fun addressText(address: Long): String = "0x%08X".format(address)

private fun Context.sizeText(size: Long): String {
    val bytes = getString(R.string.firmware_bytes_format, "%,d".format(size))
    return if (size < 1024) bytes else "$bytes (%,.1f KB)".format(size / 1024.0)
}

/** The text that tells about a file. Lines are kept short for the screen of a phone. */
fun Context.firmwareReport(firmware: Firmware): String {
    val report = StringBuilder()
    fun line(text: String = "") {
        report.append(text).append('\n')
    }
    fun item(label: Int, value: String) {
        line("${getString(label)}: $value")
    }
    fun title(text: String) {
        line()
        line("■ $text")
    }
    item(
        R.string.firmware_format, when (firmware.format) {
            FirmwareFormat.INTEL_HEX -> "Intel HEX"
            FirmwareFormat.S_RECORD -> "Motorola S-record"
            FirmwareFormat.BINARY -> getString(R.string.firmware_binary)
            FirmwareFormat.GBL -> "Gecko bootloader (GBL)"
        }
    )
    item(R.string.firmware_file_size, sizeText(firmware.fileSize.toLong()))
    firmware.gbl?.let { gbl ->
        val data = firmware.data!!
        title("GBL")
        item(R.string.firmware_version, "0x%08X".format(gbl.version))
        item(R.string.firmware_encrypted, yesNo(gbl.isEncrypted))
        item(R.string.firmware_signed, yesNo(gbl.isSigned))
        item(
            R.string.firmware_integrity, when (gbl.isCrcGood) {
                true -> getString(R.string.firmware_good)
                false -> getString(R.string.firmware_bad)
                null -> getString(R.string.firmware_cut_off)
            }
        )
        gbl.application?.let {
            title(getString(R.string.firmware_application))
            item(R.string.firmware_version, "${it.version} (0x%08X)".format(it.version))
            item(R.string.firmware_type, "0x%08X".format(it.type))
            item(R.string.firmware_capabilities, "0x%08X".format(it.capabilities))
            item(R.string.firmware_product_id, "\n  ${it.product}")
        }
        gbl.bootloader?.let { (version, address) ->
            title("Bootloader")
            item(
                R.string.firmware_version,
                "${version shr 24}.${version shr 16 and 0xFF}.${version and 0xFFFF}"
            )
            item(R.string.firmware_address, addressText(address))
        }
        gbl.secureElement?.let {
            title("SE")
            item(R.string.firmware_version, "0x%08X".format(it))
        }
        title(getString(R.string.firmware_tags))
        for (tag in gbl.tags) {
            line(gblTagName(tag.id))
            val address = gblAddressOf(data, tag)?.let { "${addressText(it)}  " } ?: ""
            line("  $address${sizeText(tag.length.toLong())}")
        }
        if (gbl.image == null) {
            line()
            line(getString(R.string.firmware_gbl_no_image))
        }
    }
    firmware.esp?.let { esp ->
        if (esp.partitions.isNotEmpty()) {
            title(getString(R.string.firmware_partitions, addressText(esp.partitionOffset.toLong())))
            for (partition in esp.partitions) {
                line("${partition.label}  [${espPartitionKind(partition.type, partition.subtype)}]")
                line("  ${addressText(partition.offset)}  ${sizeText(partition.size)}")
            }
        }
        for (image in esp.images) {
            title(getString(R.string.firmware_esp_image, addressText(image.offset.toLong())))
            item(R.string.firmware_chip, espChipName(image.chipId))
            item(
                R.string.firmware_flash, "${espFlashModeName(image.flashMode)}, " +
                    "${espFlashSpeedName(image.chipId, image.flashSpeed)}, " +
                    espFlashSizeName(image.flashSize)
            )
            item(R.string.firmware_entry, addressText(image.entry))
            item(R.string.firmware_image_size, sizeText(image.length.toLong()))
            item(R.string.firmware_checksum, goodBad(image.isChecksumGood))
            image.isHashGood?.let { item(R.string.firmware_hash, goodBad(it)) }
            image.app?.let {
                item(R.string.firmware_project, it.projectName)
                item(R.string.firmware_version, it.version)
                item(R.string.firmware_built, "${it.date} ${it.time}")
                item(R.string.firmware_idf, it.idfVersion)
                item(R.string.firmware_elf, "\n  ${it.elfSha256}")
            }
            line(getString(R.string.firmware_load_segments))
            for (segment in image.segments) {
                line("  ${addressText(segment.address)}  ${sizeText(segment.length.toLong())}")
            }
        }
    }
    val image = firmware.image ?: return report.toString()
    title(getString(R.string.firmware_addresses))
    item(R.string.firmware_range, "\n  ${addressText(image.start)} – ${addressText(image.end - 1)}")
    item(R.string.firmware_data_size, sizeText(image.dataSize))
    if (image.segments.size > 1) {
        item(R.string.firmware_span, sizeText(image.end - image.start))
    }
    image.entry?.let {
        item(
            R.string.firmware_entry, if (image.isEntrySegmented) {
                "${addressText((it shr 16) * 16 + (it and 0xFFFF))} " +
                    "(CS:IP %04X:%04X)".format(it shr 16, it and 0xFFFF)
            } else {
                addressText(it)
            }
        )
    }
    image.header?.let { item(R.string.firmware_header, it) }
    if (image.overlapped > 0) {
        line("⚠ " + getString(R.string.firmware_overlapped, sizeText(image.overlapped)))
    }
    if (image.isEndMissing) {
        line("⚠ " + getString(R.string.firmware_end_missing))
    }
    title(getString(R.string.firmware_segments, image.segments.size))
    var previous: Segment? = null
    for ((index, segment) in image.segments.withIndex()) {
        if (index == MAX_LISTED) {
            line("…")
            break
        }
        previous?.let {
            line("    ┆ " + getString(R.string.firmware_gap, sizeText(segment.start - it.end)))
        }
        line("${index + 1}. ${addressText(segment.start)} – ${addressText(segment.end - 1)}")
        val region = when (segment.start) {
            in 0x10001000L..0x100013FFL -> "  · UICR (nRF52)"
            in 0x0FE00000L..0x0FE00FFFL -> "  · User data (EFR32)"
            else -> ""
        }
        line("    ${sizeText(segment.data.size.toLong())}$region")
        previous = segment
    }
    // A binary doesn't say where it goes unless the user has.
    val isAddressKnown = firmware.format != FirmwareFormat.BINARY || image.start != 0L
    if (firmware.esp == null) {
        val tables = image.segments.asSequence()
            .take(MAX_LISTED)
            .mapNotNull { vectorTableOf(it, isAddressKnown) }
            .take(8)
            .toList()
        if (tables.isNotEmpty()) {
            title(getString(R.string.firmware_vectors))
            for (table in tables) {
                if (isAddressKnown) {
                    line("@ ${addressText(table.address)}")
                }
                line("  Initial SP : ${addressText(table.stack)}")
                line("  Reset      : ${addressText(table.reset)}")
            }
        }
    }
    return report.toString()
}

private const val MAX_LISTED = 200

private fun Context.yesNo(value: Boolean): String =
    getString(if (value) R.string.firmware_yes else R.string.firmware_no)

private fun Context.goodBad(value: Boolean): String =
    getString(if (value) R.string.firmware_good else R.string.firmware_bad)
