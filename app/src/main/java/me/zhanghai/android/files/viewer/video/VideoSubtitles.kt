package me.zhanghai.android.files.viewer.video

import me.zhanghai.android.files.viewer.text.LineEnding
import me.zhanghai.android.files.viewer.text.TextFormat
import java.util.Locale

/** Finds subtitle files for a video and brings them into a form that the player reads. */
object VideoSubtitles {
    // In order of preference.
    private val EXTENSIONS = listOf("smi", "srt", "ass", "ssa", "vtt")

    private val KOREAN_TAGS = listOf("ko", "kor", "kr", "korean")

    const val MAX_SIZE = 10 * 1024 * 1024

    fun isSubtitle(name: String): Boolean = extensionOf(name) in EXTENSIONS

    /**
     * Picks the subtitle for a video among the files next to it: "movie.smi" before
     * "movie.ko.smi" before "movie.en.smi". Returns null if none belongs to the video.
     */
    fun findFor(videoName: String, names: List<String>): String? {
        val videoBase = baseOf(videoName).lowercase(Locale.ROOT)
        fun rank(name: String): Int? {
            if (!isSubtitle(name)) {
                return null
            }
            val base = baseOf(name).lowercase(Locale.ROOT)
            val language = when {
                base == videoBase -> 0
                base.startsWith("$videoBase.") ->
                    if (base.substring(videoBase.length + 1) in KOREAN_TAGS) 1 else 2
                else -> return null
            }
            return language * EXTENSIONS.size + EXTENSIONS.indexOf(extensionOf(name))
        }
        return names.mapNotNull { name -> rank(name)?.let { name to it } }
            .sortedWith(compareBy<Pair<String, Int>> { it.second }.thenBy { it.first })
            .firstOrNull()?.first
    }

    /**
     * Converts a subtitle file to UTF-8. Korean subtitles are often stored as CP949, which the
     * player would otherwise show as broken characters.
     */
    fun toUtf8(bytes: ByteArray): ByteArray {
        val text = TextFormat.decode(bytes, null, LineEnding.CRLF).first
        return "﻿$text".replace("\n", "\r\n").toByteArray(Charsets.UTF_8)
    }

    fun extensionOf(name: String): String = name.substringAfterLast('.', "").lowercase(Locale.ROOT)

    private fun baseOf(name: String): String = name.substringBeforeLast('.')
}
