package me.zhanghai.android.files.viewer.pdf

/**
 * Pages chosen by their numbers, as in "10-29, 35". The ranges are in the order of the document,
 * and none of them overlaps or touches another.
 */
class PdfPageRanges(val ranges: List<IntRange>) {
    val count: Int
        get() = ranges.sumOf { it.last - it.first + 1 }

    /** For the name of a file, such as "p10-29_35". */
    val label: String
        get() = if (ranges.size <= MAX_LABEL_RANGES) {
            ranges.joinToString("_", "p") { it.toText() }
        } else {
            "p${ranges.first().first}-${ranges.last().last}_n$count"
        }

    /** Can be read by [parse] again. */
    fun toText(): String = ranges.joinToString(",") { it.toText() }

    /** For the page, which takes an array of first and last pages. */
    fun toJson(): String = ranges.joinToString(",", "[", "]") { "[${it.first},${it.last}]" }

    private fun IntRange.toText(): String = if (first == last) "$first" else "$first-$last"

    companion object {
        private const val MAX_LABEL_RANGES = 3

        // Keyboards for numbers differ in what they offer.
        private val DASH = Regex("\\s*[-~–—]\\s*")
        private val SEPARATOR = Regex("[\\s,.;/，、]+")
        private val ITEM = Regex("(\\d+)(-(\\d*))?")

        /**
         * Returns null if nothing is chosen, or something isn't a page of a document with
         * [pageCount] pages. "850-" reaches to the last page.
         */
        fun parse(text: String, pageCount: Int): PdfPageRanges? {
            val items = text.replace(DASH, "-").split(SEPARATOR).filter { it.isNotEmpty() }
            val ranges = items.map { item ->
                val match = ITEM.matchEntire(item) ?: return null
                val (first, dash, last) = match.destructured
                val start = first.toIntOrNull() ?: return null
                val end = when {
                    dash.isEmpty() -> start
                    last.isEmpty() -> pageCount
                    else -> last.toIntOrNull() ?: return null
                }
                if (start !in 1..pageCount || end !in 1..pageCount) {
                    return null
                }
                minOf(start, end)..maxOf(start, end)
            }
            if (ranges.isEmpty()) {
                return null
            }
            val merged = mutableListOf<IntRange>()
            for (range in ranges.sortedBy { it.first }) {
                val previous = merged.lastOrNull()
                if (previous != null && range.first <= previous.last + 1) {
                    merged[merged.lastIndex] = previous.first..maxOf(previous.last, range.last)
                } else {
                    merged += range
                }
            }
            return PdfPageRanges(merged)
        }
    }
}
