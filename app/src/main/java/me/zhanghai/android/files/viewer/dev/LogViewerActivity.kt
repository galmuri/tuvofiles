package me.zhanghai.android.files.viewer.dev

import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.view.Menu
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.MenuItem
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import androidx.activity.OnBackPressedCallback
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.nio.charset.Charset
import java8.nio.file.Path
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.R
import me.zhanghai.android.files.databinding.DevRowBinding
import me.zhanghai.android.files.util.createIntent
import me.zhanghai.android.files.util.extraPath
import me.zhanghai.android.files.util.layoutInflater
import me.zhanghai.android.files.util.showToast
import me.zhanghai.android.files.viewer.text.TextFormat

/** Reads text files of any size, such as logs, a part at a time. */
class LogViewerActivity : DevActivity() {
    private lateinit var path: Path

    private var source: ByteSource? = null

    private var log: LogText? = null

    /** The line numbers shown while filtering, or null to show all lines. */
    private var filtered: IntArray? = null

    private var filterQuery = ""

    private var query = ""

    private var isIgnoringCase = true

    private var foundLine = -1

    /** The line to mark when the file has been read for the first time, or -1. */
    private var openingLine = -1

    private var chosenCharset: Charset? = null

    /** The saved keywords that are marked in the lines, empty while marking is off. */
    private var keywords: List<String> = emptyList()

    private var isIgnoringKeywordCase = true

    private var loadJob: Job? = null

    private val adapter = Adapter()

    private val preferences
        get() = getSharedPreferences("dev_tools", Context.MODE_PRIVATE)

    private var textSizeSp = 15

    private val filterBackCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            clearFilter(null)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val path = intent.extraPath
        if (path == null) {
            finish()
            return
        }
        this.path = path
        title = path.fileName?.toString() ?: path.toString()
        textSizeSp = preferences.getInt(KEY_TEXT_SIZE, 15)
        setUpPinchZoom()
        loadKeywords()
        onBackPressedDispatcher.addCallback(this, filterBackCallback)
        query = savedInstanceState?.getString(STATE_QUERY)
            ?: intent.getStringExtra(EXTRA_QUERY).orEmpty()
        isIgnoringCase = intent.getBooleanExtra(EXTRA_IGNORE_CASE, isIgnoringCase)
        if (savedInstanceState == null) {
            openingLine = intent.getIntExtra(EXTRA_LINE, -1)
        }
        chosenCharset = savedInstanceState?.getString(STATE_CHARSET)?.let { Charset.forName(it) }
        load(savedInstanceState?.getInt(STATE_LINE) ?: 0)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)

        if (log != null) {
            outState.putInt(STATE_LINE, lineOfRow(firstRow))
        }
        outState.putString(STATE_QUERY, query)
        outState.putString(STATE_CHARSET, chosenCharset?.name())
    }

    override fun onDestroy() {
        super.onDestroy()

        loadJob?.cancel()
        source?.close()
    }

    /** @param line the line to show afterwards, or -1 for the end */
    private fun load(line: Int) {
        loadJob?.cancel()
        log = null
        filtered = null
        filterBackCallback.isEnabled = false
        foundLine = -1
        binding.recyclerView.adapter = null
        source?.close()
        source = null
        setBusy(true)
        binding.infoText.setText(R.string.dev_log_reading)
        invalidateOptionsMenu()
        loadJob = lifecycleScope.launch {
            try {
                val source = openByteSource(this@LogViewerActivity, path)
                this@LogViewerActivity.source = source
                val log = withContext(Dispatchers.IO) {
                    val start = ByteArray(2)
                    if (source.read(0, start, 0, 2) == 2 &&
                        ((start[0] == 0xFF.toByte() && start[1] == 0xFE.toByte()) ||
                            (start[0] == 0xFE.toByte() && start[1] == 0xFF.toByte()))) {
                        null
                    } else {
                        val charset =
                            chosenCharset ?: detectLogCharset(source, TextFormat.koreanCharset)
                        LogText(source, LineIndex.build(source, { ensureActive() }), charset)
                    }
                }
                if (log == null) {
                    binding.infoText.setText(R.string.dev_log_utf16)
                } else {
                    this@LogViewerActivity.log = log
                    binding.recyclerView.adapter = adapter
                    val last = (log.lineCount - 1).coerceAtLeast(0)
                    scrollToRow(if (line < 0) last else line.coerceAtMost(last))
                    if (openingLine >= 0) {
                        foundLine = openingLine.coerceAtMost(last)
                        openingLine = -1
                        scrollToRow((foundLine - 2).coerceAtLeast(0))
                    }
                    updateInfo()
                }
                invalidateOptionsMenu()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e.printStackTrace()
                binding.infoText.text = e.toString()
            }
            setBusy(false)
        }
    }

    private fun lineOfRow(row: Int): Int {
        val filtered = filtered ?: return row
        return if (filtered.isEmpty()) 0 else filtered[row.coerceIn(0, filtered.size - 1)]
    }

    private fun updateInfo() {
        val log = log ?: return
        val filtered = filtered
        binding.infoText.text = if (filtered != null) {
            getString(
                if (filtered.size >= FILTER_LIMIT) {
                    R.string.dev_log_filter_limited_format
                } else {
                    R.string.dev_log_filter_format
                }, filterQuery, filtered.size
            )
        } else {
            getString(R.string.dev_log_info_format, log.lineCount, log.charset.displayName())
        }
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.dev_log, menu)
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        val log = log
        for (index in 0..<menu.size()) {
            menu.getItem(index).isEnabled = log != null
        }
        menu.findItem(R.id.action_reload).isEnabled = true
        menu.findItem(R.id.action_find_next).isVisible = query.isNotEmpty()
        menu.findItem(R.id.action_find_previous).isVisible = query.isNotEmpty()
        menu.findItem(R.id.action_clear_filter).isVisible = filtered != null
        menu.findItem(
            if (log?.charset == TextFormat.koreanCharset) R.id.action_read_korean
            else R.id.action_read_utf8
        ).isChecked = true
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        val log = log
        when (item.itemId) {
            R.id.action_find -> showQueryDialog(R.string.dev_find) { find(true, true) }
            R.id.action_find_next -> find(true, false)
            R.id.action_find_previous -> find(false, false)
            R.id.action_filter -> showQueryDialog(R.string.dev_log_filter) { filter() }
            R.id.action_clear_filter -> clearFilter(null)
            R.id.action_keywords -> showKeywordDialog()
            R.id.action_go_to_line -> showLineDialog()
            R.id.action_go_to_start -> scrollToRow(0)
            R.id.action_go_to_end -> scrollToRow((adapter.itemCount - 1).coerceAtLeast(0))
            R.id.action_reload -> {
                // Stay at the end of a growing log.
                val isAtEnd = log != null && filtered == null &&
                    layoutManager.findLastVisibleItemPosition() >= log.lineCount - 1
                load(if (isAtEnd) -1 else lineOfRow(firstRow))
            }
            R.id.action_text_larger -> changeTextSize(1)
            R.id.action_text_smaller -> changeTextSize(-1)
            R.id.action_read_utf8 -> setCharset(Charsets.UTF_8)
            R.id.action_read_korean -> setCharset(TextFormat.koreanCharset)
            else -> return super.onOptionsItemSelected(item)
        }
        return true
    }

    /** Two fingers on the lines make the letters larger or smaller. */
    private fun setUpPinchZoom() {
        var startSize = 0
        var factor = 1f
        val detector = ScaleGestureDetector(
            this,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                    startSize = textSizeSp
                    factor = 1f
                    return true
                }

                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    factor *= detector.scaleFactor
                    val next = Math.round(startSize * factor).coerceIn(9, 29)
                    if (next != textSizeSp) {
                        textSizeSp = next
                        adapter.notifyDataSetChanged()
                    }
                    return true
                }

                override fun onScaleEnd(detector: ScaleGestureDetector) {
                    preferences.edit().putInt(KEY_TEXT_SIZE, textSizeSp).apply()
                }
            }
        )
        binding.recyclerView.addOnItemTouchListener(object : RecyclerView.OnItemTouchListener {
            override fun onInterceptTouchEvent(view: RecyclerView, event: MotionEvent): Boolean {
                detector.onTouchEvent(event)
                return detector.isInProgress
            }

            override fun onTouchEvent(view: RecyclerView, event: MotionEvent) {
                detector.onTouchEvent(event)
            }

            override fun onRequestDisallowInterceptTouchEvent(disallowIntercept: Boolean) {}
        })
    }

    private fun changeTextSize(delta: Int) {
        textSizeSp = (textSizeSp + delta * 2).coerceIn(9, 29)
        preferences.edit().putInt(KEY_TEXT_SIZE, textSizeSp).apply()
        adapter.notifyDataSetChanged()
    }

    private fun setCharset(charset: Charset) {
        val log = log ?: return
        chosenCharset = charset
        log.charset = charset
        log.clearCache()
        adapter.notifyDataSetChanged()
        updateInfo()
        invalidateOptionsMenu()
    }

    private fun showQueryDialog(titleRes: Int, action: () -> Unit) {
        val (edit, view) = createDialogEdit(R.string.notepad_find_hint, query)
        val matchCase = CheckBox(this).apply {
            setText(R.string.notepad_match_case)
            isChecked = !isIgnoringCase
        }
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(view)
            val margin = resources.getDimensionPixelSize(R.dimen.screen_edge_margin)
            addView(
                matchCase, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = margin }
            )
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(titleRes)
            .setView(layout)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val text = edit.text.toString()
                if (text.isNotEmpty()) {
                    query = text
                    isIgnoringCase = !matchCase.isChecked
                    invalidateOptionsMenu()
                    action()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        edit.requestFocus()
    }

    private fun find(isForward: Boolean, isNew: Boolean) {
        if (filtered != null) {
            clearFilter(lineOfRow(firstRow))
            binding.recyclerView.post { find(isForward, isNew) }
            return
        }
        val log = log ?: return
        val first = firstRow
        val isFoundVisible = foundLine in first..layoutManager.findLastVisibleItemPosition()
        // Continue from the last match, unless the user has since moved elsewhere.
        val from = when {
            isNew || !isFoundVisible -> first
            isForward -> foundLine + 1
            else -> foundLine - 1
        }
        val query = query
        val ignoreCase = isIgnoringCase
        runCancellable(R.string.dev_searching, { checkCancelled ->
            val found = log.find(query, ignoreCase, from, isForward, checkCancelled)
            if (found >= 0) {
                found to false
            } else {
                val start = if (isForward) 0 else log.lineCount - 1
                log.find(query, ignoreCase, start, isForward, checkCancelled) to true
            }
        }) { (found, isWrapped) ->
            if (found < 0) {
                showToast(R.string.notepad_not_found)
                return@runCancellable
            }
            if (isWrapped) {
                showToast(R.string.dev_wrapped)
            }
            foundLine = found
            adapter.notifyDataSetChanged()
            scrollToRow((found - 2).coerceAtLeast(0))
        }
    }

    private fun filter() {
        filter(listOf(query), isIgnoringCase, query)
    }

    /** Shows only the lines containing any of [queries]. */
    private fun filter(queries: List<String>, ignoreCase: Boolean, label: String) {
        val log = log ?: return
        runCancellable(R.string.dev_searching, { checkCancelled ->
            log.filter(queries, ignoreCase, FILTER_LIMIT, checkCancelled)
        }) { result ->
            if (result.isEmpty()) {
                showToast(R.string.notepad_not_found)
                return@runCancellable
            }
            filterQuery = label
            filtered = result
            filterBackCallback.isEnabled = true
            adapter.notifyDataSetChanged()
            scrollToRow(0)
            updateInfo()
            invalidateOptionsMenu()
        }
    }

    private fun loadKeywords() {
        isIgnoringKeywordCase = preferences.getBoolean(KEY_KEYWORD_IGNORE_CASE, true)
        keywords = if (preferences.getBoolean(KEY_KEYWORDS_ON, false)) {
            parseKeywords(preferences.getString(KEY_KEYWORDS, null) ?: DEFAULT_KEYWORDS)
        } else {
            emptyList()
        }
    }

    private fun showKeywordDialog() {
        val edit = EditText(this).apply {
            setHint(R.string.dev_keywords_hint)
            setText(preferences.getString(KEY_KEYWORDS, null) ?: DEFAULT_KEYWORDS)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            typeface = Typeface.MONOSPACE
            textSize = 17f
            minLines = 4
            maxLines = 8
        }
        val matchCase = CheckBox(this).apply {
            setText(R.string.notepad_match_case)
            isChecked = !preferences.getBoolean(KEY_KEYWORD_IGNORE_CASE, true)
        }
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val margin = resources.getDimensionPixelSize(R.dimen.screen_edge_margin)
            setPadding(margin, 0, margin, 0)
            addView(edit)
            addView(matchCase)
        }
        fun save(isOn: Boolean) {
            preferences.edit()
                .putString(KEY_KEYWORDS, edit.text.toString())
                .putBoolean(KEY_KEYWORD_IGNORE_CASE, !matchCase.isChecked)
                .putBoolean(KEY_KEYWORDS_ON, isOn)
                .apply()
            loadKeywords()
            adapter.notifyDataSetChanged()
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.dev_keywords)
            .setView(layout)
            .setPositiveButton(R.string.dev_keywords_filter) { _, _ ->
                save(true)
                if (keywords.isNotEmpty()) {
                    filter(
                        keywords, isIgnoringKeywordCase,
                        getString(R.string.dev_keywords_label_format, keywords.size)
                    )
                }
            }
            .setNeutralButton(R.string.dev_keywords_mark) { _, _ ->
                save(true)
                clearFilter(null)
            }
            .setNegativeButton(R.string.dev_keywords_off) { _, _ ->
                save(false)
                clearFilter(null)
            }
            .show()
    }

    private fun mark(
        text: SpannableStringBuilder,
        content: String,
        contentStart: Int,
        word: String,
        ignoreCase: Boolean,
        color: Int
    ) {
        var index = content.indexOf(word, 0, ignoreCase)
        while (index >= 0) {
            text.setSpan(
                BackgroundColorSpan(color), contentStart + index,
                contentStart + index + word.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
            index = content.indexOf(word, index + word.length, ignoreCase)
        }
    }

    /** @param line the line to show among all lines, or null for the one at the top */
    private fun clearFilter(line: Int?) {
        if (filtered == null) {
            return
        }
        val target = line ?: lineOfRow(firstRow)
        filtered = null
        filterBackCallback.isEnabled = false
        adapter.notifyDataSetChanged()
        scrollToRow((target - 2).coerceAtLeast(0))
        updateInfo()
        invalidateOptionsMenu()
    }

    private fun showLineDialog() {
        val (edit, view) = createDialogEdit(R.string.notepad_go_to_line, isNumber = true)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.notepad_go_to_line)
            .setView(view)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val log = log ?: return@setPositiveButton
                val number = edit.text.toString().toLongOrNull() ?: return@setPositiveButton
                val line = (number - 1).coerceIn(0, (log.lineCount - 1).coerceAtLeast(0).toLong())
                    .toInt()
                foundLine = line
                clearFilter(line)
                adapter.notifyDataSetChanged()
                scrollToRow((line - 2).coerceAtLeast(0))
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        edit.requestFocus()
    }

    private inner class Adapter : RecyclerView.Adapter<Holder>() {
        override fun getItemCount(): Int = filtered?.size ?: log?.lineCount ?: 0

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
            Holder(DevRowBinding.inflate(parent.context.layoutInflater, parent, false))

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val line = lineOfRow(position)
            val content = try {
                log!!.line(line)
            } catch (e: Exception) {
                e.printStackTrace()
                e.toString()
            }
            val text = SpannableStringBuilder()
            text.append((line + 1).toString()).append("  ")
            val contentStart = text.length
            text.setSpan(
                ForegroundColorSpan(NUMBER_COLOR), 0, contentStart,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
            text.append(content)
            keywords.forEachIndexed { index, keyword ->
                mark(
                    text, content, contentStart, keyword, isIgnoringKeywordCase,
                    KEYWORD_COLORS[index % KEYWORD_COLORS.size]
                )
            }
            // The searched text goes over the keywords.
            if (query.isNotEmpty()) {
                mark(
                    text, content, contentStart, query, isIgnoringCase,
                    HexViewerActivity.MARK_COLOR
                )
            }
            holder.binding.text.apply {
                typeface = Typeface.MONOSPACE
                textSize = textSizeSp.toFloat()
                this.text = text
                setBackgroundColor(if (filtered == null && line == foundLine) LINE_COLOR else 0)
                // Tapping a filtered line shows what surrounds it.
                setOnClickListener {
                    if (filtered != null) {
                        foundLine = line
                        clearFilter(line)
                    }
                }
                setOnLongClickListener {
                    copyToClipboard(content)
                    true
                }
            }
        }
    }

    private class Holder(val binding: DevRowBinding) : RecyclerView.ViewHolder(binding.root)

    companion object {
        private const val EXTRA_LINE = "log_line"
        private const val EXTRA_QUERY = "log_query"
        private const val EXTRA_IGNORE_CASE = "log_ignore_case"
        private const val STATE_LINE = "line"
        private const val STATE_QUERY = "query"
        private const val STATE_CHARSET = "charset"
        private const val KEY_TEXT_SIZE = "log_text_size"
        private const val KEY_KEYWORDS = "log_keywords"
        private const val KEY_KEYWORDS_ON = "log_keywords_on"
        private const val KEY_KEYWORD_IGNORE_CASE = "log_keywords_ignore_case"
        private const val DEFAULT_KEYWORDS = "ERROR\nFAIL\nWARN\n+CME ERROR\n+QIURC"
        // Half transparent, so that letters stay readable on a light and on a dark background.
        private val KEYWORD_COLORS = intArrayOf(
            0x66E53935, 0x66FB8C00, 0x66FDD835, 0x6643A047, 0x661E88E5, 0x668E24AA
        )
        private const val FILTER_LIMIT = 100_000
        private const val NUMBER_COLOR = 0xFF9E9E9E.toInt()
        private const val LINE_COLOR = 0x33D99A2B

        fun createIntent(path: Path): Intent =
            LogViewerActivity::class.createIntent().apply { extraPath = path }

        /** Opens at a line, counted from 0, with [query] marked. */
        fun createIntent(path: Path, line: Int, query: String, isIgnoringCase: Boolean): Intent =
            createIntent(path)
                .putExtra(EXTRA_LINE, line)
                .putExtra(EXTRA_QUERY, query)
                .putExtra(EXTRA_IGNORE_CASE, isIgnoringCase)
    }
}
