package me.zhanghai.android.files.viewer.hwp

/**
 * Makes a picture of a stamp or a signature on paper into one that can be laid over a document:
 * the paper becomes see-through and what is empty around is cut off. Only works on numbers.
 */
object HwpStampImage {
    /** Pixels as 0xAARRGGBB, row after row. */
    class Picture(val pixels: IntArray, val width: Int, val height: Int)

    // How much darker than the paper around it something must be to begin to show, and to show
    // fully, in the channel where it differs most.
    private const val FAINT = 40
    private const val CLEAR = 90

    // The paper is looked at in this many parts each way, as it is seldom lit evenly.
    private const val PARTS = 6

    /** Returns null if nothing is on the paper. */
    fun cutOut(picture: Picture): Picture? {
        val isSeeThrough = picture.pixels.count { it ushr 24 < 128 } > picture.pixels.size / 20
        // One that is see-through already only needs cutting.
        return crop(if (isSeeThrough) picture else clearPaper(picture))
    }

    private fun clearPaper(picture: Picture): Picture {
        val width = picture.width
        val height = picture.height
        val papers = Array(3) { channel -> paperOf(picture, 16 - 8 * channel) }
        val result = IntArray(picture.pixels.size)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val pixel = picture.pixels[y * width + x]
                var darker = 0
                for (channel in 0 until 3) {
                    val value = pixel shr (16 - 8 * channel) and 0xFF
                    darker = maxOf(darker, at(papers[channel], x, y, width, height) - value)
                }
                val alpha = ((darker - FAINT) * 255 / (CLEAR - FAINT)).coerceIn(0, 255)
                result[y * width + x] = if (alpha == 0) 0 else alpha shl 24 or (pixel and 0xFFFFFF)
            }
        }
        return Picture(result, width, height)
    }

    /** How bright the paper is in each part: what most of the brighter pixels of the part are. */
    private fun paperOf(picture: Picture, shift: Int): Array<IntArray> {
        val values = Array(PARTS) { row ->
            IntArray(PARTS) { column ->
                val counts = IntArray(256)
                var total = 0
                for (y in row * picture.height / PARTS until (row + 1) * picture.height / PARTS) {
                    for (x in column * picture.width / PARTS until
                        (column + 1) * picture.width / PARTS) {
                        counts[picture.pixels[y * picture.width + x] shr shift and 0xFF]++
                        total++
                    }
                }
                var value = 255
                var above = counts[255]
                while (value > 0 && above <= total / 10) {
                    value--
                    above += counts[value]
                }
                value
            }
        }
        // A part that is mostly ink isn't taken for dark paper.
        val all = values.flatMap { it.asList() }.sorted()
        val least = all[all.size / 2] - 70
        return Array(PARTS) { row -> IntArray(PARTS) { maxOf(values[row][it], least) } }
    }

    /** The value at a pixel, going smoothly from the middle of one part to that of the next. */
    private fun at(parts: Array<IntArray>, x: Int, y: Int, width: Int, height: Int): Int {
        val column = ((x + 0.5f) * PARTS / width - 0.5f).coerceIn(0f, PARTS - 1f)
        val row = ((y + 0.5f) * PARTS / height - 0.5f).coerceIn(0f, PARTS - 1f)
        val left = column.toInt()
        val top = row.toInt()
        val right = minOf(left + 1, PARTS - 1)
        val bottom = minOf(top + 1, PARTS - 1)
        val across = column - left
        val down = row - top
        val upper = parts[top][left] * (1 - across) + parts[top][right] * across
        val lower = parts[bottom][left] * (1 - across) + parts[bottom][right] * across
        return (upper * (1 - down) + lower * down).toInt()
    }

    private fun crop(picture: Picture): Picture? {
        val width = picture.width
        val height = picture.height
        val columns = IntArray(width)
        val rows = IntArray(height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                if (picture.pixels[y * width + x] ushr 24 >= 128) {
                    columns[x]++
                    rows[y]++
                }
            }
        }
        // A speck of dirt on the paper doesn't count.
        val least = 2
        val left = columns.indexOfFirst { it >= least }
        val top = rows.indexOfFirst { it >= least }
        if (left < 0 || top < 0) {
            return null
        }
        val right = columns.indexOfLast { it >= least }
        val bottom = rows.indexOfLast { it >= least }
        val margin = maxOf(right - left, bottom - top) / 50 + 1
        val fromX = maxOf(left - margin, 0)
        val fromY = maxOf(top - margin, 0)
        val newWidth = minOf(right + margin + 1, width) - fromX
        val newHeight = minOf(bottom + margin + 1, height) - fromY
        val pixels = IntArray(newWidth * newHeight)
        for (y in 0 until newHeight) {
            val from = (fromY + y) * width + fromX
            picture.pixels.copyInto(pixels, y * newWidth, from, from + newWidth)
        }
        return Picture(pixels, newWidth, newHeight)
    }
}
