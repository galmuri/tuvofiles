package me.zhanghai.android.files.viewer.firmware

// Comparing what two firmware files put into memory. Nothing here depends on Android.

enum class AddressDifference { CHANGED, ONLY_FIRST, ONLY_SECOND }

/** @param count the bytes in the range that differ; some in between may be the same */
class AddressRange(
    val type: AddressDifference,
    val start: Long,
    val length: Long,
    val count: Long
) {
    /** The address after the last byte. */
    val end: Long
        get() = start + length
}

class ImageComparison(
    val changedBytes: Long,
    val onlyFirstBytes: Long,
    val onlySecondBytes: Long,
    val rangeCount: Long,
    /** The first ranges, at most as many as asked for. */
    val ranges: List<AddressRange>
) {
    val isIdentical: Boolean
        get() = rangeCount == 0L
}

/** Changes with at most this many equal bytes between them are shown as one range. */
private const val JOIN_GAP = 8L

private const val CHECK_INTERVAL = 64 * 1024

/** The byte at [address], or -1 if the image has nothing there. */
fun FirmwareImage.byteAt(address: Long): Int {
    var low = 0
    var high = segments.size - 1
    while (low <= high) {
        val middle = (low + high) ushr 1
        val segment = segments[middle]
        when {
            address < segment.start -> high = middle - 1
            address >= segment.end -> low = middle + 1
            else -> return segment.data[(address - segment.start).toInt()].toInt() and 0xFF
        }
    }
    return -1
}

fun compareImages(
    first: FirmwareImage,
    second: FirmwareImage,
    maxRanges: Int,
    checkCancelled: () -> Unit = {}
): ImageComparison {
    // Between two neighbouring borders, each image either has all bytes or none.
    val borders = (first.segments + second.segments)
        .flatMap { listOf(it.start, it.end) }
        .distinct()
        .sorted()
    val ranges = mutableListOf<AddressRange>()
    var rangeCount = 0L
    var changed = 0L
    var onlyFirst = 0L
    var onlySecond = 0L

    var type: AddressDifference? = null
    var start = 0L
    var end = 0L
    var count = 0L
    fun finish() {
        val finished = type ?: return
        ++rangeCount
        if (ranges.size < maxRanges) {
            ranges += AddressRange(finished, start, end - start, count)
        }
        type = null
    }
    fun add(newType: AddressDifference, address: Long, length: Long, gap: Long) {
        if (type == newType && address - end <= gap) {
            end = address + length
            count += length
        } else {
            finish()
            type = newType
            start = address
            end = address + length
            count = length
        }
    }

    var firstIndex = 0
    var secondIndex = 0
    /** Addresses up to this one are in both images without a break since the last change. */
    var bothSince = -1L
    for (index in 0 until borders.size - 1) {
        checkCancelled()
        val from = borders[index]
        val to = borders[index + 1]
        while (firstIndex < first.segments.size && first.segments[firstIndex].end <= from) {
            ++firstIndex
        }
        while (secondIndex < second.segments.size && second.segments[secondIndex].end <= from) {
            ++secondIndex
        }
        val a = first.segments.getOrNull(firstIndex)?.takeIf { it.start <= from }
        val b = second.segments.getOrNull(secondIndex)?.takeIf { it.start <= from }
        when {
            a != null && b != null -> {
                if (bothSince < 0) {
                    bothSince = from
                }
                val aOffset = (from - a.start).toInt()
                val bOffset = (from - b.start).toInt()
                for (i in 0 until (to - from).toInt()) {
                    if (i % CHECK_INTERVAL == 0) {
                        checkCancelled()
                    }
                    if (a.data[aOffset + i] != b.data[bOffset + i]) {
                        ++changed
                        val address = from + i
                        // Bytes between two changes can be joined only if both have them.
                        add(
                            AddressDifference.CHANGED, address, 1,
                            if (end >= bothSince) JOIN_GAP else 0
                        )
                    }
                }
            }
            a != null -> {
                bothSince = -1
                onlyFirst += to - from
                add(AddressDifference.ONLY_FIRST, from, to - from, 0)
            }
            b != null -> {
                bothSince = -1
                onlySecond += to - from
                add(AddressDifference.ONLY_SECOND, from, to - from, 0)
            }
            else -> bothSince = -1
        }
    }
    finish()
    return ImageComparison(changed, onlyFirst, onlySecond, rangeCount, ranges)
}
