package me.zhanghai.android.files.viewer.text

import me.zhanghai.android.files.viewer.ViewerDialogBuilder
import android.content.Context
import android.text.InputType
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import java8.nio.file.Files
import java8.nio.file.Path
import java8.nio.file.StandardOpenOption
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.R
import me.zhanghai.android.files.util.showToast
import java.io.BufferedOutputStream
import java.io.OutputStream
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Turns a plain text novel into an EPUB file next to the original. */
object TextToEpub {
    class Chapter(val title: String, val body: String)

    class SplitResult(val chapters: List<Chapter>, val foundHeadings: Boolean)

    private const val FALLBACK_LENGTH = 20_000
    private const val MAX_CHAPTER_LENGTH = 80_000
    private const val MAX_HEADING_LENGTH = 40

    private val HEADING_PATTERNS = listOf(
        // 제1장, 제 12 화, 제3회 ...
        Regex("^제\\s*\\d+\\s*[장화회편부권](\\s.*)?$"),
        // 第1章, 第十二话 ...
        Regex("^第\\s*[0-9一二三四五六七八九十百千零〇]+\\s*[章话話回节節卷](\\s.*)?$"),
        // Chapter 1, CHAPTER 12: ...
        Regex("^chapter\\s*\\d+([\\s.:\\-].*)?$", RegexOption.IGNORE_CASE),
        // 12화, 3장 ...
        Regex("^\\d{1,4}\\s*[화장회](\\s.*)?$"),
        Regex("^(프롤로그|에필로그|외전|후기|서문|서장|종장|작가의\\s*말)(\\s.*)?$")
    )

    // "12", "12." or "12. Title". These also appear in ordinary text (numbered lists), so they only
    // count when they run 1, 2, 3, ... in order, see below.
    private val NUMBER_ONLY = Regex("^(\\d{1,4})\\s*[.)]?(\\s+\\S.*)?$")

    /** How the lines of a text file were wrapped, found by looking at the whole file. */
    class WrapStats(
        val width: Int,
        // True when most lines are about as long as the longest ones: the file was wrapped by force.
        val isHardWrapped: Boolean,
        // True when paragraphs start with an indented line; otherwise a short line ends a paragraph.
        val isIndentMode: Boolean,
        // True when the space at a wrapping point was kept at the end of the line, so that a line
        // without one was cut inside a word.
        val keepsSpace: Boolean
    )

    private fun isIndented(raw: String): Boolean =
        raw.isNotEmpty() && (raw[0] == ' ' || raw[0] == '\t' || raw[0] == '\u3000')

    /**
     * The width of a line as it was wrapped: a wide character (Korean, Chinese, Japanese) takes two
     * columns, as in the programs that wrapped the text by columns, so lines of different numbers of
     * characters can still be equally wide.
     */
    private fun columns(line: String): Int {
        var width = 0
        for (ch in line) {
            width += if (ch.code >= 0x1100 && !Character.isISOControl(ch) &&
                (ch.code in 0x1100..0x11FF || ch.code in 0x2E80..0xD7FF ||
                    ch.code in 0xF900..0xFAFF || ch.code in 0xFE30..0xFE6F ||
                    ch.code in 0xFF00..0xFF60 || ch.code in 0xFFE0..0xFFE6)) 2 else 1
        }
        return width
    }

    fun analyze(text: String): WrapStats {
        val lines = text.split('\n').filter { it.isNotBlank() }
        if (lines.size < 20) {
            return WrapStats(0, false, true, false)
        }
        val lengths = lines.map { columns(it.trim()) }.sorted()
        val width = lengths[(lengths.size * 9 / 10).coerceAtMost(lengths.lastIndex)]
        val nearWidth = lengths.count { it >= width - 6 && it <= width + 6 }
        val isHardWrapped = width >= 30 && nearWidth * 2 >= lines.size
        val indented = lines.count { isIndented(it) }
        val full = lines.filter { columns(it.trim()) >= width - 6 }
        val trailing = full.count { it.endsWith(' ') }
        return WrapStats(
            width, isHardWrapped, indented * 10 >= lines.size,
            full.isNotEmpty() && trailing * 10 >= full.size
        )
    }

    /** Joins the lines that were broken by force into paragraphs, separated by a blank line. */
    fun reflow(text: String, stats: WrapStats): String {
        val paragraphs = ArrayList<StringBuilder>()
        var current: StringBuilder? = null
        var previousRaw = ""
        var previousShort = false
        for (raw in text.split('\n')) {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) {
                current = null
                previousRaw = ""
                continue
            }
            val startsNew = current == null || isIndented(raw) ||
                (!stats.isIndentMode && previousShort)
            if (startsNew) {
                current = StringBuilder(trimmed)
                paragraphs.add(current)
            } else if (!stats.keepsSpace || previousRaw.endsWith(' ')) {
                current!!.append(' ').append(trimmed)
            } else {
                current!!.append(trimmed)
            }
            previousRaw = raw
            previousShort = columns(trimmed) < stats.width - 8
        }
        return paragraphs.flatMap { splitLongParagraph(it.toString()) }.joinToString("\n\n")
    }

    /**
     * For text whose line lengths are too uneven for [analyze]: joins only the lines that stop in
     * the middle of a sentence, and leaves every other line break, blank lines included, as it is.
     */
    fun joinBrokenSentences(text: String, stats: WrapStats): String {
        val result = StringBuilder(text.length)
        var previous = ""
        for ((index, line) in text.split('\n').withIndex()) {
            val trimmed = line.trim()
            val joins = index > 0 && trimmed.isNotEmpty() && !isIndented(line) &&
                !LIST_MARKER.containsMatchIn(trimmed) && stopsMidSentence(previous)
            if (joins) {
                // Where the spaces at the ends of lines were kept, a line without one was cut
                // inside a word.
                if (result.last() != ' ' && !stats.keepsSpace) {
                    result.append(' ')
                }
                // The space at the end stays, for joining the line after this one.
                result.append(line.trimStart())
            } else {
                if (index > 0) {
                    result.append('\n')
                }
                result.append(line)
            }
            previous = line
        }
        return result.toString()
    }

    private fun stopsMidSentence(line: String): Boolean {
        val trimmed = line.trim()
        // Short lines are more likely titles than broken sentences.
        if (columns(trimmed) < MIN_BROKEN_COLUMNS) {
            return false
        }
        return trimmed.last() !in SENTENCE_ENDS
    }

    private const val MIN_BROKEN_COLUMNS = 20
    private const val SENTENCE_ENDS = ".?!:…。？！\"'”’」』》"
    private val LIST_MARKER = Regex("^([-*•·▶■□○●◆※#\\[]|\\d{1,3}[.)] )")

    private const val LONG_PARAGRAPH = 600
    private const val PARAGRAPH_TARGET = 300

    /**
     * Some files have lost their paragraph breaks, which leaves pages of unbroken text. Cut such a
     * paragraph after a sentence once it has grown to a readable size.
     */
    private fun splitLongParagraph(paragraph: String): List<String> {
        if (paragraph.length <= LONG_PARAGRAPH) {
            return listOf(paragraph)
        }
        val result = ArrayList<String>()
        var start = 0
        var i = 0
        while (i < paragraph.length) {
            val c = paragraph[i]
            val isSentenceEnd = (c == '.' || c == '?' || c == '!') &&
                (i + 1 >= paragraph.length || paragraph[i + 1] == ' ' || paragraph[i + 1] == '"' ||
                    paragraph[i + 1] == '\'' || paragraph[i + 1] == '\u201D')
            if (isSentenceEnd && i + 1 - start >= PARAGRAPH_TARGET &&
                paragraph.length - (i + 1) >= PARAGRAPH_TARGET / 2
            ) {
                var end = i + 1
                if (end < paragraph.length && paragraph[end] != ' ') {
                    ++end
                }
                result += paragraph.substring(start, end).trim()
                start = end
                i = end
                continue
            }
            ++i
        }
        if (start < paragraph.length) {
            result += paragraph.substring(start).trim()
        }
        return result.filter { it.isNotEmpty() }
    }

    fun split(text: String): SplitResult {
        val lines = text.split('\n')
        val patternHeadings = ArrayList<Int>()
        // Candidate chapter numbers: line index to the number written on it.
        val numbered = ArrayList<Pair<Int, Int>>()
        for (i in lines.indices) {
            val line = lines[i].trim()
            if (line.isEmpty() || line.length > MAX_HEADING_LENGTH) {
                continue
            }
            if (HEADING_PATTERNS.any { it.matches(line) }) {
                patternHeadings.add(i)
                continue
            }
            val match = NUMBER_ONLY.matchEntire(line) ?: continue
            val blankBefore = i == 0 || lines[i - 1].isBlank()
            val blankAfter = i == lines.lastIndex || lines[i + 1].isBlank()
            val hasTitle = match.groupValues[2].isNotEmpty()
            // A bare number only needs a blank line on one side (many books have none before it).
            val isCandidate = if (hasTitle) blankBefore && blankAfter else blankBefore || blankAfter
            if (isCandidate && line.length <= 30) {
                numbered.add(i to match.groupValues[1].toInt())
            }
        }
        // Keep the numbers that count up from 1 (or 0) without gaps; this drops list items in prose.
        val numberHeadings = ArrayList<Int>()
        var expected = -1
        for ((index, number) in numbered) {
            if (expected < 0) {
                if (number <= 1) {
                    numberHeadings.add(index)
                    expected = number + 1
                }
            } else if (number == expected) {
                numberHeadings.add(index)
                ++expected
            }
        }
        val headings = (patternHeadings + numberHeadings).sorted()
        val chapters = ArrayList<Chapter>()
        if (headings.size >= 2) {
            val first = headings[0]
            val preface = lines.subList(0, first).joinToString("\n").trim()
            if (preface.isNotEmpty()) {
                chapters += Chapter("", preface)
            }
            for ((n, start) in headings.withIndex()) {
                val end = if (n + 1 < headings.size) headings[n + 1] else lines.size
                val title = lines[start].trim()
                val body = lines.subList(start + 1, end).joinToString("\n").trim()
                addSplitIfLong(chapters, title, body)
            }
            return SplitResult(chapters, true)
        }
        splitByLength(text.trim(), chapters)
        return SplitResult(chapters, false)
    }

    private fun addSplitIfLong(out: MutableList<Chapter>, title: String, body: String) {
        if (body.length <= MAX_CHAPTER_LENGTH) {
            out += Chapter(title, body)
            return
        }
        val parts = ArrayList<Chapter>()
        splitByLength(body, parts)
        for ((i, part) in parts.withIndex()) {
            out += Chapter(if (i == 0) title else "$title (${i + 1})", part.body)
        }
    }

    private fun splitByLength(text: String, out: MutableList<Chapter>) {
        var start = 0
        var number = 1
        while (start < text.length) {
            var end = minOf(text.length, start + FALLBACK_LENGTH)
            if (end < text.length) {
                val newline = text.indexOf('\n', end)
                end = if (newline in 0..(end + 2000)) newline else end
            }
            out += Chapter("$number", text.substring(start, end).trim())
            start = end
            ++number
        }
    }

    private fun escape(text: String): String =
        text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    private fun ZipOutputStream.put(name: String, content: String) {
        putNextEntry(ZipEntry(name))
        write(content.toByteArray(Charsets.UTF_8))
        closeEntry()
    }

    fun write(title: String, chapters: List<Chapter>, output: OutputStream) {
        val zip = ZipOutputStream(BufferedOutputStream(output))
        // The "mimetype" entry must come first and must not be compressed.
        val mime = "application/epub+zip".toByteArray(Charsets.US_ASCII)
        val mimeCrc = CRC32().apply { update(mime) }
        zip.putNextEntry(ZipEntry("mimetype").apply {
            method = ZipEntry.STORED
            size = mime.size.toLong()
            compressedSize = mime.size.toLong()
            crc = mimeCrc.value
        })
        zip.write(mime)
        zip.closeEntry()
        zip.put(
            "META-INF/container.xml",
            """<?xml version="1.0" encoding="UTF-8"?>
<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
<rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles>
</container>
"""
        )
        val safeTitle = escape(title)
        val names = chapters.indices.map { "c%05d.xhtml".format(it + 1) }
        val labels = chapters.mapIndexed { i, c -> c.title.ifBlank { if (i == 0) title else "${i + 1}" } }
        val id = "urn:uuid:" + UUID.randomUUID()
        val manifest = StringBuilder()
        val spine = StringBuilder()
        for (i in chapters.indices) {
            manifest.append("<item id=\"c$i\" href=\"${names[i]}\" media-type=\"application/xhtml+xml\"/>\n")
            spine.append("<itemref idref=\"c$i\"/>\n")
        }
        val modified = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.US)
            .apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }
            .format(java.util.Date())
        zip.put(
            "OEBPS/content.opf",
            """<?xml version="1.0" encoding="UTF-8"?>
<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="bookid">
<metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
<dc:identifier id="bookid">$id</dc:identifier>
<dc:title>$safeTitle</dc:title>
<dc:language>ko</dc:language>
<meta property="dcterms:modified">$modified</meta>
</metadata>
<manifest>
<item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
<item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>
$manifest</manifest>
<spine toc="ncx">
$spine</spine>
</package>
"""
        )
        val navItems = StringBuilder()
        val ncxPoints = StringBuilder()
        for (i in chapters.indices) {
            val label = escape(labels[i])
            navItems.append("<li><a href=\"${names[i]}\">$label</a></li>\n")
            ncxPoints.append(
                "<navPoint id=\"n$i\" playOrder=\"${i + 1}\"><navLabel><text>$label</text></navLabel>" +
                    "<content src=\"${names[i]}\"/></navPoint>\n"
            )
        }
        zip.put(
            "OEBPS/nav.xhtml",
            """<?xml version="1.0" encoding="UTF-8"?>
<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
<head><title>$safeTitle</title></head>
<body><nav epub:type="toc"><ol>
$navItems</ol></nav></body>
</html>
"""
        )
        zip.put(
            "OEBPS/toc.ncx",
            """<?xml version="1.0" encoding="UTF-8"?>
<ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1">
<head><meta name="dtb:uid" content="$id"/></head>
<docTitle><text>$safeTitle</text></docTitle>
<navMap>
$ncxPoints</navMap>
</ncx>
"""
        )
        for ((i, chapter) in chapters.withIndex()) {
            val body = StringBuilder()
            for (line in chapter.body.split('\n')) {
                val trimmed = line.trim()
                if (trimmed.isNotEmpty()) {
                    body.append("<p>").append(escape(trimmed)).append("</p>\n")
                }
            }
            val heading = if (chapter.title.isBlank()) "" else "<h2>${escape(chapter.title)}</h2>\n"
            zip.put(
                "OEBPS/${names[i]}",
                """<?xml version="1.0" encoding="UTF-8"?>
<html xmlns="http://www.w3.org/1999/xhtml">
<head><title>${escape(labels[i])}</title></head>
<body>
$heading$body</body>
</html>
"""
            )
        }
        zip.finish()
        zip.flush()
    }

    private fun baseName(file: Path): String {
        val name = file.fileName.toString()
        val dot = name.lastIndexOf('.')
        return if (dot > 0) name.substring(0, dot) else name
    }

    /** "name.epub", or "name_2.epub" and so on when that already exists. */
    private fun freeTarget(file: Path, title: String): Path {
        val parent = file.parent ?: throw IllegalStateException("no parent folder")
        val safe = title.replace(Regex("[\\\\/:*?\"<>|]"), " ").trim().ifEmpty { baseName(file) }
        var target = parent.resolve("$safe.epub")
        var n = 2
        while (Files.exists(target)) {
            target = parent.resolve("${safe}_$n.epub")
            ++n
        }
        return target
    }

    /** Reads [file] directly (not through the editor, so there is no size limit) and asks what to do. */
    fun start(context: Context, scope: CoroutineScope, file: Path) {
        val progress = ViewerDialogBuilder(context)
            .setMessage(R.string.epub_convert_reading)
            .setCancelable(false)
            .show()
        scope.launch {
            val text = try {
                withContext(Dispatchers.IO) {
                    val bytes = file.let { Files.readAllBytes(it) }
                    TextFormat.decode(bytes, null, LineEnding.LF).first
                }
            } catch (e: Exception) {
                e.printStackTrace()
                progress.dismiss()
                context.showToast(context.getString(R.string.epub_convert_failed, e.toString()))
                return@launch
            }
            progress.dismiss()
            if (text.isBlank()) {
                context.showToast(R.string.epub_convert_empty)
                return@launch
            }
            val stats = withContext(Dispatchers.Default) { analyze(text) }
            confirm(context, scope, file, text, stats)
        }
    }

    private fun confirm(
        context: Context,
        scope: CoroutineScope,
        file: Path,
        text: String,
        stats: WrapStats
    ) {
        val density = context.resources.displayMetrics.density
        val pad = (20 * density).toInt()
        val layout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }
        val info = TextView(context)
        val reflowCheck = CheckBox(context).apply {
            setText(R.string.epub_convert_reflow)
            isChecked = stats.isHardWrapped
        }
        var result = split(if (reflowCheck.isChecked) reflow(text, stats) else text)
        fun refresh() {
            result = split(if (reflowCheck.isChecked) reflow(text, stats) else text)
            val count = result.chapters.size
            info.text = if (result.foundHeadings) {
                context.getString(R.string.epub_convert_found, count)
            } else {
                context.getString(R.string.epub_convert_split, count)
            }
        }
        refresh()
        reflowCheck.setOnCheckedChangeListener { _, _ -> refresh() }
        val edit = EditText(context).apply {
            setText(baseName(file))
            setSelectAllOnFocus(true)
            inputType = InputType.TYPE_CLASS_TEXT
            setSingleLine(true)
        }
        layout.addView(
            info,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )
        layout.addView(
            reflowCheck,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )
        layout.addView(
            edit,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )
        ViewerDialogBuilder(context)
            .setTitle(R.string.epub_convert_title)
            .setView(layout)
            .setPositiveButton(R.string.epub_convert_do) { _, _ ->
                val title = edit.text.toString().trim().ifEmpty { baseName(file) }
                scope.launch {
                    try {
                        val target = withContext(Dispatchers.IO) {
                            val target = freeTarget(file, title)
                            Files.newOutputStream(target, StandardOpenOption.CREATE_NEW).use {
                                write(title, result.chapters, it)
                            }
                            target
                        }
                        context.showToast(
                            context.getString(R.string.epub_convert_done, target.fileName.toString())
                        )
                    } catch (e: Exception) {
                        e.printStackTrace()
                        context.showToast(context.getString(R.string.epub_convert_failed, e.toString()))
                    }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }
}
