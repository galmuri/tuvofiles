package me.zhanghai.android.files.tools

import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// The logic of the folder tools. Nothing here depends on Android, so that it can be tested alone.

/** Names given as wildcards separated by ";" or ",", such as "*.c; *.h; build". */
class NamePatterns(text: String) {
    private val patterns = text.split(';', ',')
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .map { wildcardToRegex(it) }

    val isEmpty: Boolean
        get() = patterns.isEmpty()

    fun matches(name: String): Boolean = patterns.any { it.matches(name) }

    private fun wildcardToRegex(wildcard: String): Regex {
        val regex = StringBuilder()
        for (char in wildcard) {
            when (char) {
                '*' -> regex.append(".*")
                '?' -> regex.append('.')
                else -> regex.append(Regex.escape(char.toString()))
            }
        }
        return Regex(regex.toString(), RegexOption.IGNORE_CASE)
    }
}

// Renaming many files

class RenameRule(
    /** The new name without extension. May contain {name}, {n}, {n:3}, {date} and {time}. */
    val template: String,
    val find: String,
    val replacement: String,
    val start: Int,
    val isIgnoringCase: Boolean
)

class RenameItem(val name: String, val isDirectory: Boolean, val lastModified: Long)

enum class RenameProblem { NONE, UNCHANGED, EMPTY, INVALID, DUPLICATE, EXISTS }

class RenamePreview(val oldName: String, val newName: String, val problem: RenameProblem)

object BatchRename {
    private val TOKEN = Regex("\\{(name|n|date|time)(?::(\\d))?\\}")

    private const val INVALID_CHARS = "/\\:*?\"<>|"

    fun newName(rule: RenameRule, item: RenameItem, index: Int): String {
        val dot = if (item.isDirectory) -1 else item.name.lastIndexOf('.')
        val base = if (dot > 0) item.name.substring(0, dot) else item.name
        val extension = if (dot > 0) item.name.substring(dot) else ""
        val replaced = if (rule.find.isEmpty()) {
            base
        } else {
            base.replace(rule.find, rule.replacement, rule.isIgnoringCase)
        }
        val date = Date(item.lastModified)
        val result = TOKEN.replace(rule.template.ifEmpty { "{name}" }) { match ->
            when (match.groupValues[1]) {
                "name" -> replaced
                "n" -> (rule.start + index).toString()
                    .padStart(match.groupValues[2].toIntOrNull() ?: 1, '0')
                "date" -> SimpleDateFormat("yyyyMMdd", Locale.US).format(date)
                else -> SimpleDateFormat("HHmmss", Locale.US).format(date)
            }
        }
        return if (result.isEmpty()) "" else result + extension
    }

    /**
     * @param otherNames the names in the same folders that aren't being renamed, as pairs of folder
     *     and name
     * @param folders the folder of each item
     */
    fun preview(
        rule: RenameRule,
        items: List<RenameItem>,
        folders: List<String>,
        otherNames: Set<Pair<String, String>>
    ): List<RenamePreview> {
        val newNames = items.mapIndexed { index, item -> newName(rule, item, index) }
        // Names are compared ignoring case, as the phone's storage and Dropbox do.
        val taken = otherNames.mapTo(hashSetOf()) { it.first to it.second.lowercase(Locale.ROOT) }
        val counts = hashMapOf<Pair<String, String>, Int>()
        newNames.forEachIndexed { index, name ->
            val key = folders[index] to name.lowercase(Locale.ROOT)
            counts[key] = (counts[key] ?: 0) + 1
        }
        return items.mapIndexed { index, item ->
            val newName = newNames[index]
            val key = folders[index] to newName.lowercase(Locale.ROOT)
            val problem = when {
                newName.isEmpty() -> RenameProblem.EMPTY
                newName == "." || newName == ".." || newName.any { it in INVALID_CHARS } ->
                    RenameProblem.INVALID
                counts.getValue(key) > 1 -> RenameProblem.DUPLICATE
                key in taken -> RenameProblem.EXISTS
                newName == item.name -> RenameProblem.UNCHANGED
                else -> RenameProblem.NONE
            }
            RenamePreview(item.name, newName, problem)
        }
    }
}

// Searching inside files

class TextMatcher(query: String, isRegex: Boolean, isIgnoringCase: Boolean) {
    private val text = query
    private val ignoreCase = isIgnoringCase
    private val regex = if (isRegex) {
        Regex(query, if (isIgnoringCase) setOf(RegexOption.IGNORE_CASE) else emptySet())
    } else {
        null
    }

    /** Where the first match starts, or -1. */
    fun indexIn(line: String): Int =
        regex?.let { it.find(line)?.range?.first ?: -1 } ?: line.indexOf(text, 0, ignoreCase)
}

class LineMatch(
    /** Counted from 0. */
    val line: Int,
    val text: String
)

object ContentSearch {
    private const val HEAD_SIZE = 64 * 1024
    private const val MAX_LINE_BYTES = 64 * 1024
    private const val SHOWN_BEFORE = 40
    private const val SHOWN_LENGTH = 200

    /**
     * Calls [onMatch] for each line that matches, until it returns false.
     *
     * @return false if the file wasn't searched because it isn't text
     */
    @Throws(IOException::class)
    fun search(
        input: InputStream,
        matcher: TextMatcher,
        fallbackCharset: Charset,
        checkCancelled: () -> Unit,
        onMatch: (LineMatch) -> Boolean
    ): Boolean {
        val head = ByteArray(HEAD_SIZE)
        var headLength = 0
        while (headLength < head.size) {
            val count = input.read(head, headLength, head.size - headLength)
            if (count < 0) {
                break
            }
            headLength += count
        }
        // A zero byte means a binary file, or UTF-16 which the log viewer can't show either.
        for (index in 0 until headLength) {
            if (head[index] == 0.toByte()) {
                return false
            }
        }
        val charset = if (isUtf8(head, headLength, headLength == head.size)) {
            Charsets.UTF_8
        } else {
            fallbackCharset
        }

        var line = ByteArray(256)
        var length = 0
        var number = 0
        fun finishLine(): Boolean {
            var end = length
            if (end > 0 && line[end - 1] == '\r'.code.toByte()) {
                --end
            }
            var text = String(line, 0, end, charset)
            if (number == 0) {
                text = text.removePrefix("﻿")
            }
            length = 0
            val index = matcher.indexIn(text)
            val result = index < 0 || onMatch(LineMatch(number, excerpt(text, index)))
            ++number
            return result
        }
        val buffer = ByteArray(64 * 1024)
        var chunk = head
        var chunkLength = headLength
        while (chunkLength >= 0) {
            checkCancelled()
            for (index in 0 until chunkLength) {
                val byte = chunk[index]
                if (byte == '\n'.code.toByte()) {
                    if (!finishLine()) {
                        return true
                    }
                } else if (length < MAX_LINE_BYTES) {
                    if (length == line.size) {
                        line = line.copyOf(line.size * 2)
                    }
                    line[length++] = byte
                }
            }
            chunk = buffer
            chunkLength = input.read(buffer)
        }
        if (length > 0) {
            finishLine()
        }
        return true
    }

    private fun excerpt(line: String, matchIndex: Int): String {
        val start = (matchIndex - SHOWN_BEFORE).coerceAtLeast(0)
        val end = (start + SHOWN_LENGTH).coerceAtMost(line.length)
        val text = line.substring(start, end).trim()
        return (if (start > 0) "…" else "") + text + (if (end < line.length) "…" else "")
    }

    private fun isUtf8(bytes: ByteArray, length: Int, isCut: Boolean): Boolean {
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        val input = ByteBuffer.wrap(bytes, 0, length)
        val output = java.nio.CharBuffer.allocate(length + 1)
        return try {
            // A character cut off at the end of the part read isn't an error.
            val result = decoder.decode(input, output, !isCut)
            if (result.isError) {
                result.throwException()
            }
            true
        } catch (e: CharacterCodingException) {
            false
        }
    }
}
