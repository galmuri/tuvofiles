package me.zhanghai.android.files.viewer.text

import android.view.inputmethod.EditorInfo
import androidx.core.view.isVisible
import io.github.rosemoe.sora.widget.CodeEditor
import me.zhanghai.android.files.R
import me.zhanghai.android.files.databinding.TextFindBarBinding
import me.zhanghai.android.files.util.showToast

/** Find and replace in the text editor. */
class TextFindBar(
    private val binding: TextFindBarBinding,
    private val textEdit: CodeEditor,
    private val isReadOnly: () -> Boolean,
    private val onVisibilityChanged: (Boolean) -> Unit
) {
    // The text as one string, rebuilt only after the document changes.
    private var cachedContent: Any? = null
    private var cachedVersion = 0L
    private var cachedText = ""

    private val fullText: String
        get() {
            val content = textEdit.text
            if (content !== cachedContent || content.documentVersion != cachedVersion) {
                cachedContent = content
                cachedVersion = content.documentVersion
                cachedText = content.toString()
            }
            return cachedText
        }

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
        binding.previousButton.setOnClickListener { findPrevious() }
        binding.nextButton.setOnClickListener { findNext() }
        binding.closeButton.setOnClickListener { hide() }
        binding.replaceButton.setOnClickListener { replace() }
        binding.replaceAllButton.setOnClickListener { replaceAll() }
    }

    fun show() {
        binding.root.isVisible = true
        val cursor = textEdit.cursor
        if (cursor.isSelected && cursor.right - cursor.left <= MAX_QUERY_LENGTH) {
            val selected = textEdit.text.substring(cursor.left, cursor.right)
            if ('\n' !in selected) {
                binding.findEdit.setText(selected)
            }
        }
        binding.findEdit.requestFocus()
        binding.findEdit.selectAll()
        onVisibilityChanged(true)
    }

    fun hide() {
        binding.root.isVisible = false
        cachedContent = null
        cachedText = ""
        textEdit.requestFocus()
        onVisibilityChanged(false)
    }

    private fun findNext() {
        val query = query
        if (query.isEmpty()) {
            return
        }
        val text = fullText
        var index = text.indexOf(query, textEdit.cursor.right, ignoreCase)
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
        val text = fullText
        val before = textEdit.cursor.left - 1
        var index = if (before >= 0) text.lastIndexOf(query, before, ignoreCase) else -1
        if (index < 0) {
            index = text.lastIndexOf(query, text.length, ignoreCase)
        }
        select(index, query.length)
    }

    private fun select(index: Int, length: Int) {
        if (index < 0) {
            textEdit.context.showToast(R.string.notepad_not_found)
            return
        }
        val indexer = textEdit.text.indexer
        val start = indexer.getCharPosition(index)
        val end = indexer.getCharPosition(index + length)
        // This also scrolls the match into view.
        textEdit.setSelectionRegion(start.line, start.column, end.line, end.column)
    }

    private fun setCursor(offset: Int) {
        val position = textEdit.text.indexer.getCharPosition(offset)
        textEdit.setSelection(position.line, position.column)
    }

    private fun replace() {
        if (isReadOnly()) {
            textEdit.context.showToast(R.string.notepad_reflow_read_only)
            return
        }
        val query = query
        if (query.isEmpty()) {
            return
        }
        val start = textEdit.cursor.left
        val end = textEdit.cursor.right
        val isMatch = end - start == query.length &&
            fullText.regionMatches(start, query, 0, query.length, ignoreCase)
        if (isMatch) {
            val replacement = replacement
            textEdit.text.replace(start, end, replacement)
            setCursor(start + replacement.length)
        }
        findNext()
    }

    private fun replaceAll() {
        if (isReadOnly()) {
            textEdit.context.showToast(R.string.notepad_reflow_read_only)
            return
        }
        val query = query
        if (query.isEmpty()) {
            return
        }
        val text = fullText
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
        val cursor = textEdit.cursor.left
        val content = textEdit.text
        // A batch, so that one undo brings everything back.
        content.beginBatchEdit()
        content.replace(0, content.length, text.replace(query, replacement, ignoreCase))
        content.endBatchEdit()
        setCursor(cursor.coerceAtMost(content.length))
        textEdit.context.showToast(
            textEdit.context.getString(R.string.notepad_replaced_format, count)
        )
    }

    companion object {
        private const val MAX_QUERY_LENGTH = 1000
    }
}
