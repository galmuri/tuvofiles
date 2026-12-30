package me.zhanghai.android.files.viewer.hwp

import me.zhanghai.android.files.viewer.ViewerDialogBuilder
import android.content.Context
import android.text.InputType
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import java.io.IOException
import java.util.Calendar
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.util.showToast
import org.json.JSONObject

/**
 * Words that are often put into documents, such as one's name. They are kept in a file that the
 * automatic backup of Android leaves out.
 */
private class HwpPhrases(context: Context) {
    private val file = File(context.noBackupFilesDir, "hwp_phrases.json")

    operator fun get(key: String): String =
        try {
            if (file.exists()) JSONObject(file.readText()).optString(key) else ""
        } catch (e: Exception) {
            e.printStackTrace()
            ""
        }

    @Throws(IOException::class)
    fun save(values: Map<String, String>) {
        val json = JSONObject()
        for ((key, value) in values) {
            json.put(key, value)
        }
        file.writeText(json.toString())
    }
}

private val PHRASES = listOf(
    "name" to R.string.hwp_viewer_phrase_name,
    "phone" to R.string.hwp_viewer_phrase_phone,
    "address" to R.string.hwp_viewer_phrase_address,
    "extra1" to R.string.hwp_viewer_phrase_extra1,
    "extra2" to R.string.hwp_viewer_phrase_extra2
)

internal fun Context.dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

internal fun Context.newColumn(): LinearLayout =
    LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(8), dp(20), 0)
    }

internal fun LinearLayout.addButton(label: CharSequence, action: () -> Unit) {
    val button = Button(context, null, android.R.attr.borderlessButtonStyle).apply {
        text = label
        textSize = 17f
        isAllCaps = false
        // The keyboard stays with the page.
        isFocusable = false
        setPadding(context.dp(12), 0, context.dp(12), 0)
        minWidth = context.dp(56)
        minimumWidth = context.dp(56)
        setOnClickListener { action() }
    }
    addView(button, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, context.dp(48)))
}

/**
 * Puts buttons into a row that type something at the cursor.
 *
 * @param type puts a text in at the cursor
 * @param fillBox fills the empty box that is nearest to the cursor
 * @param sealMark puts in "(인)" or "(印)", given the letter between the parentheses
 * @param stamp shows the pictures of the stamp and the signature
 */
fun AppActivity.addHwpInsertButtons(
    row: LinearLayout,
    type: (String) -> Unit,
    fillBox: () -> Unit,
    sealMark: (String) -> Unit,
    stamp: () -> Unit
) {
    val phrases = HwpPhrases(this)
    for ((key, label) in PHRASES) {
        row.addButton(getString(label)) {
            val value = phrases[key]
            if (value.isEmpty()) {
                showPhraseSettings()
            } else {
                type(value)
            }
        }
    }
    // The day on which the button is pressed, not on which the document has been opened.
    row.addButton(getString(R.string.hwp_viewer_today_dotted)) {
        type(today { year, month, day -> "$year. $month. $day." })
    }
    row.addButton(getString(R.string.hwp_viewer_today_worded)) {
        // As documents in Korean write it.
        type(today { year, month, day -> "${year}년 ${month}월 ${day}일" })
    }
    // Where a seal goes, in Korean letters or in the Chinese one.
    row.addButton("(인)") { sealMark("인") }
    row.addButton("(印)") { sealMark("印") }
    // The picture of one, rather than the mark of where it goes.
    row.addButton(getString(R.string.hwp_viewer_stamp)) { stamp() }
    row.addButton(getString(R.string.hwp_viewer_fill_box)) { fillBox() }
    row.addButton("✓") { type("✓") }
    row.addButton("○") { type("○") }
    row.addButton(getString(R.string.hwp_viewer_phrases)) { showPhraseSettings() }
}

private fun today(format: (Int, Int, Int) -> String): String {
    val today = Calendar.getInstance()
    return format(
        today.get(Calendar.YEAR), today.get(Calendar.MONTH) + 1,
        today.get(Calendar.DAY_OF_MONTH)
    )
}

private fun AppActivity.showPhraseSettings() {
    val phrases = HwpPhrases(this)
    val column = newColumn()
    column.addView(TextView(this).apply {
        setText(R.string.hwp_viewer_phrases_note)
        textSize = 15f
    })
    val edits = PHRASES.map { (key, label) ->
        key to EditText(this).apply {
            setHint(label)
            inputType = InputType.TYPE_CLASS_TEXT
            textSize = 18f
            setText(phrases[key])
            column.addView(this)
        }
    }
    ViewerDialogBuilder(this)
        .setTitle(R.string.hwp_viewer_phrases)
        .setView(ScrollView(this).apply { addView(column) })
        .setPositiveButton(R.string.pdf_viewer_save) { _, _ ->
            try {
                phrases.save(edits.associate { (key, edit) -> key to edit.text.toString() })
            } catch (e: IOException) {
                e.printStackTrace()
                showToast(e.toString())
            }
        }
        .setNegativeButton(android.R.string.cancel, null)
        .show()
}
