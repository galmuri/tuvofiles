package me.zhanghai.android.files.viewer.text

import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import androidx.core.view.isVisible
import androidx.core.widget.NestedScrollView
import androidx.core.widget.doAfterTextChanged
import me.zhanghai.android.files.R
import me.zhanghai.android.files.databinding.TextFindBarBinding
import me.zhanghai.android.files.util.showToast

/** Find and replace in the text editor. */
class TextFindBar(
    private val binding: TextFindBarBinding,
    private val textEdit: EditText,
    private val scrollView: NestedScrollView,
    private val onVisibilityChanged: (Boolean) -> Unit
) {
    private val highlight = BackgroundColorSpan(0x99D99A2B.toInt())

    private val query: String
        get() = binding.findEdit.text.toString()

    private val replacement: String
        get() = binding.replaceEdit.text.toString()

    private val ignoreCase: Boolean
        get() = !binding.matchCaseCheck.isChecked

    val isVisible: Boolean
        get() = binding.root.isVisible

    init {
        binding.findEdit.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                findNext()
                true
            } else {
                false
            }
        }
        binding.findEdit.doAfterTextChanged { clearHighlight() }
        binding.previousButton.setOnClickListener { findPrevious() }
        binding.nextButton.setOnClickListener { findNext() }
        binding.closeButton.setOnClickListener { hide() }
        binding.replaceButton.setOnClickListener { replace() }
        binding.replaceAllButton.setOnClickListener { replaceAll() }
    }

    fun show() {
        binding.root.isVisible = true
        val start = textEdit.selectionStart.coerceAtLeast(0)
        val end = textEdit.selectionEnd.coerceAtLeast(0)
        val selected = textEdit.text.substring(minOf(start, end), maxOf(start, end))
        if (selected.isNotEmpty() && '\n' !in selected) {
            binding.findEdit.setText(selected)
        }
        binding.findEdit.requestFocus()
        binding.findEdit.selectAll()
        onVisibilityChanged(true)
    }

    fun hide() {
        clearHighlight()
        binding.root.isVisible = false
        textEdit.requestFocus()
        onVisibilityChanged(false)
    }

    fun clearHighlight() {
        textEdit.text.removeSpan(highlight)
    }

    private fun findNext() {
        val query = query
        if (query.isEmpty()) {
            return
        }
        val text = textEdit.text.toString()
        val from = maxOf(textEdit.selectionStart, textEdit.selectionEnd, 0)
        var index = text.indexOf(query, from, ignoreCase)
        if (index < 0) {
            index = text.indexOf(query, 0, ignoreCase)
        }
        select(index, query.length)
    }

    private fun findPrevious() {
        val query = query
        if (query.isEmpty()) {
            return
        }
        val text = textEdit.text.toString()
        val before = minOf(textEdit.selectionStart, textEdit.selectionEnd) - 1
        var index = if (before >= 0) text.lastIndexOf(query, before, ignoreCase) else -1
        if (index < 0) {
            index = text.lastIndexOf(query, text.length, ignoreCase)
        }
        select(index, query.length)
    }

    private fun select(index: Int, length: Int) {
        clearHighlight()
        if (index < 0) {
            textEdit.context.showToast(R.string.notepad_not_found)
            return
        }
        textEdit.setSelection(index, index + length)
        textEdit.text.setSpan(highlight, index, index + length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        scrollToOffset(index)
    }

    fun scrollToOffset(offset: Int) {
        textEdit.post {
            val layout = textEdit.layout ?: return@post
            val top = layout.getLineTop(layout.getLineForOffset(offset)) + textEdit.paddingTop
            scrollView.smoothScrollTo(0, (top - scrollView.height / 3).coerceAtLeast(0))
            textEdit.bringPointIntoView(offset)
        }
    }

    private fun replace() {
        val query = query
        if (query.isEmpty()) {
            return
        }
        val start = minOf(textEdit.selectionStart, textEdit.selectionEnd)
        val end = maxOf(textEdit.selectionStart, textEdit.selectionEnd)
        val isMatch = start >= 0 && end - start == query.length &&
            textEdit.text.toString().regionMatches(start, query, 0, query.length, ignoreCase)
        if (isMatch) {
            val replacement = replacement
            clearHighlight()
            textEdit.text.replace(start, end, replacement)
            textEdit.setSelection(start + replacement.length)
        }
        findNext()
    }

    private fun replaceAll() {
        val query = query
        if (query.isEmpty()) {
            return
        }
        val text = textEdit.text.toString()
        var count = 0
        var index = text.indexOf(query, 0, ignoreCase)
        while (index >= 0) {
            ++count
            index = text.indexOf(query, index + query.length, ignoreCase)
        }
        if (count == 0) {
            textEdit.context.showToast(R.string.notepad_not_found)
            return
        }
        clearHighlight()
        val cursor = textEdit.selectionStart.coerceAtLeast(0)
        // A single edit, so that one undo brings everything back.
        textEdit.text.replace(0, textEdit.text.length, text.replace(query, replacement, ignoreCase))
        textEdit.setSelection(cursor.coerceAtMost(textEdit.text.length))
        textEdit.context.showToast(
            textEdit.context.getString(R.string.notepad_replaced_format, count)
        )
    }
}
