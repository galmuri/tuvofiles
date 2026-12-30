package me.zhanghai.android.files.viewer.pdf

import android.content.SharedPreferences
import androidx.core.content.edit
import me.zhanghai.android.files.R

/** A color or a size of a tool, as the page of the viewer knows it. */
class PdfEditChoice(val titleRes: Int, val value: String)

class PdfEditParameter(
    val name: String,
    val defaultValue: String,
    val isNumber: Boolean,
    val choices: List<PdfEditChoice>
) {
    fun load(preferences: SharedPreferences): String =
        preferences.getString(name, defaultValue) ?: defaultValue

    fun save(preferences: SharedPreferences, value: String) {
        preferences.edit { putString(name, value) }
    }

    /** The call that tells the page about a value. */
    fun call(value: String): String =
        if (isNumber) "parameter('$name', $value)" else "parameter('$name', '$value')"
}

/** The tools for adding to a document; their names are those of viewer.js. */
enum class PdfEditTool(
    val pageName: String,
    val color: PdfEditParameter?,
    val size: PdfEditParameter?,
    val hintRes: Int
) {
    SELECT("none", null, null, 0),
    HIGHLIGHT(
        "highlight",
        PdfEditParameter(
            "highlightColor", "#FFFF98", false, listOf(
                PdfEditChoice(R.string.pdf_viewer_color_yellow, "#FFFF98"),
                PdfEditChoice(R.string.pdf_viewer_color_green, "#53FFBC"),
                PdfEditChoice(R.string.pdf_viewer_color_sky, "#80EBFF"),
                PdfEditChoice(R.string.pdf_viewer_color_pink, "#FFCBE6"),
                PdfEditChoice(R.string.pdf_viewer_color_red, "#FF4F5F")
            )
        ),
        null,
        R.string.pdf_viewer_highlight_hint
    ),
    INK(
        "ink",
        PdfEditParameter("inkColor", "#d00000", false, penColors()),
        PdfEditParameter(
            "inkThickness", "3", true, listOf(
                PdfEditChoice(R.string.pdf_viewer_size_small, "1"),
                PdfEditChoice(R.string.pdf_viewer_size_medium, "3"),
                PdfEditChoice(R.string.pdf_viewer_size_large, "6"),
                PdfEditChoice(R.string.pdf_viewer_size_huge, "12")
            )
        ),
        R.string.pdf_viewer_ink_hint
    ),
    ERASER("eraser", null, null, R.string.pdf_viewer_eraser_hint),
    TEXT(
        "text",
        PdfEditParameter("textColor", "#0040d0", false, penColors()),
        PdfEditParameter(
            "textSize", "12", true, listOf(
                PdfEditChoice(R.string.pdf_viewer_size_small, "8"),
                PdfEditChoice(R.string.pdf_viewer_size_medium, "12"),
                PdfEditChoice(R.string.pdf_viewer_size_large, "16"),
                PdfEditChoice(R.string.pdf_viewer_size_huge, "24")
            )
        ),
        R.string.pdf_viewer_text_hint
    )
}

private fun penColors(): List<PdfEditChoice> =
    listOf(
        PdfEditChoice(R.string.pdf_viewer_color_red, "#d00000"),
        PdfEditChoice(R.string.pdf_viewer_color_blue, "#0040d0"),
        PdfEditChoice(R.string.pdf_viewer_color_black, "#000000"),
        PdfEditChoice(R.string.pdf_viewer_color_green, "#007a30")
    )
