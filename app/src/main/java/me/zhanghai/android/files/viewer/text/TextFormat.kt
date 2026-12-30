package me.zhanghai.android.files.viewer.text

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

enum class LineEnding(val chars: String, val label: String) {
    CRLF("\r\n", "CRLF"),
    LF("\n", "LF"),
    CR("\r", "CR")
}

/** How a text file is stored. The text being edited always uses "\n" and has no byte order mark. */
data class TextFormat(
    val charset: Charset,
    val hasBom: Boolean,
    val lineEnding: LineEnding
) {
    val charsetLabel: String
        get() =
            when {
                charset == koreanCharset -> "CP949"
                hasBom -> "${charset.name()} BOM"
                else -> charset.name()
            }

    fun canEncode(text: String): Boolean = charset.newEncoder().canEncode(text)

    fun encode(text: String): ByteArray {
        var stored = if (lineEnding == LineEnding.LF) text else text.replace("\n", lineEnding.chars)
        // The "UTF-16" encoder writes a byte order mark by itself.
        if (hasBom && charset != StandardCharsets.UTF_16) {
            stored = "$BOM$stored"
        }
        return stored.toByteArray(charset)
    }

    companion object {
        private const val BOM = '\uFEFF'

        /** Same as Windows Notepad. */
        val NEW = TextFormat(StandardCharsets.UTF_8, false, LineEnding.CRLF)

        /** The encoding of "ANSI" files made on Korean Windows. */
        val koreanCharset: Charset by lazy {
            Charset.forName(
                listOf("x-windows-949", "windows-949", "EUC-KR")
                    .first { Charset.isSupported(it) }
            )
        }

        /**
         * @param charset the encoding to use, or null to detect it
         * @param fallbackLineEnding used when the text has no line break
         */
        fun decode(
            bytes: ByteArray,
            charset: Charset?,
            fallbackLineEnding: LineEnding
        ): Pair<String, TextFormat> {
            val actualCharset = charset ?: detectCharset(bytes)
            var text = String(bytes, actualCharset)
            val hasBom = text.startsWith(BOM)
            if (hasBom) {
                text = text.substring(1)
            }
            val lineEnding = when {
                text.contains("\r\n") -> LineEnding.CRLF
                text.contains('\n') -> LineEnding.LF
                text.contains('\r') -> LineEnding.CR
                else -> fallbackLineEnding
            }
            if (text.contains('\r')) {
                text = text.replace("\r\n", "\n").replace('\r', '\n')
            }
            return text to TextFormat(actualCharset, hasBom, lineEnding)
        }

        private fun detectCharset(bytes: ByteArray): Charset {
            fun startsWith(vararg prefix: Int): Boolean =
                bytes.size >= prefix.size &&
                    prefix.indices.all { bytes[it] == prefix[it].toByte() }
            return when {
                startsWith(0xEF, 0xBB, 0xBF) -> StandardCharsets.UTF_8
                startsWith(0xFF, 0xFE) -> StandardCharsets.UTF_16LE
                startsWith(0xFE, 0xFF) -> StandardCharsets.UTF_16BE
                isValidUtf8(bytes) -> StandardCharsets.UTF_8
                else -> koreanCharset
            }
        }

        private fun isValidUtf8(bytes: ByteArray): Boolean =
            try {
                StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                true
            } catch (e: CharacterCodingException) {
                false
            }
    }
}
