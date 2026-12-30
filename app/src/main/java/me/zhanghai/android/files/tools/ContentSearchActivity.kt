package me.zhanghai.android.files.tools

import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import androidx.lifecycle.lifecycleScope
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.regex.PatternSyntaxException
import java8.nio.file.Path
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.R
import me.zhanghai.android.files.filelist.toUserFriendlyString
import me.zhanghai.android.files.provider.common.newInputStream
import me.zhanghai.android.files.util.createIntent
import me.zhanghai.android.files.util.extraPath
import me.zhanghai.android.files.util.showToast
import me.zhanghai.android.files.util.startActivitySafe
import me.zhanghai.android.files.viewer.dev.LogViewerActivity
import me.zhanghai.android.files.viewer.text.TextFormat

/** Finds text inside the files of a folder. */
class ContentSearchActivity : ToolsActivity() {
    private class Found(val path: Path, val relativePath: String, val match: LineMatch)

    private class Progress {
        val found = mutableListOf<Found>()
        @Volatile var searchedCount = 0
        @Volatile var skippedCount = 0
        @Volatile var errorCount = 0
        val isLimited = AtomicBoolean()
    }

    private lateinit var root: Path

    private lateinit var queryEdit: EditText
    private lateinit var namesEdit: EditText
    private lateinit var ignoreCaseBox: CheckBox
    private lateinit var regexBox: CheckBox
    private lateinit var searchButton: Button

    private var searchJob: Job? = null

    private val preferences
        get() = getSharedPreferences("content_search", MODE_PRIVATE)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val path = intent.extraPath
        if (path == null) {
            finish()
            return
        }
        root = path
        binding.toolbar.subtitle = root.toUserFriendlyString()
        binding.header.orientation = LinearLayout.VERTICAL
        queryEdit = addEdit(binding.header, R.string.tools_search_query)
        queryEdit.imeOptions = EditorInfo.IME_ACTION_SEARCH
        queryEdit.setOnEditorActionListener { _, actionId, event ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH ||
                (event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
            ) {
                search()
                true
            } else {
                false
            }
        }
        namesEdit = addEdit(
            binding.header, R.string.tools_search_names,
            preferences.getString(KEY_NAMES, "").orEmpty()
        )
        val row = addHeaderRow()
        ignoreCaseBox = addCheckBox(
            row, R.string.tools_ignore_case, preferences.getBoolean(KEY_IGNORE_CASE, true)
        )
        regexBox = addCheckBox(row, R.string.tools_search_regex, false)
        searchButton = addButton(row, getString(R.string.tools_search_start), 1f) {
            if (searchJob?.isActive == true) {
                searchJob?.cancel()
            } else {
                search()
            }
        }
        setBottomButton(null)
        queryEdit.requestFocus()
    }

    private fun search() {
        val query = queryEdit.text.toString()
        if (query.isEmpty()) {
            return
        }
        val isIgnoringCase = ignoreCaseBox.isChecked
        val isRegex = regexBox.isChecked
        val matcher = try {
            TextMatcher(query, isRegex, isIgnoringCase)
        } catch (e: PatternSyntaxException) {
            showToast(e.toString())
            return
        }
        val names = NamePatterns(namesEdit.text.toString())
        preferences.edit()
            .putString(KEY_NAMES, namesEdit.text.toString())
            .putBoolean(KEY_IGNORE_CASE, isIgnoringCase)
            .apply()
        getSystemService(InputMethodManager::class.java)
            .hideSoftInputFromWindow(queryEdit.windowToken, 0)
        // The log viewer can only mark plain text.
        val markedQuery = if (isRegex) "" else query

        val previous = searchJob
        previous?.cancel()
        val progress = Progress()
        searchButton.setText(R.string.tools_search_stop)
        setBusy(true)
        setRows(emptyList())
        setInfo(getString(R.string.tools_search_searching))
        var job: Job? = null
        job = lifecycleScope.launch {
            val updates = launch {
                var shown = 0
                while (isActive) {
                    delay(UPDATE_MILLIS)
                    val count = synchronized(progress.found) { progress.found.size }
                    if (count != shown) {
                        shown = count
                        show(progress, markedQuery, isIgnoringCase)
                    }
                    setInfo(summary(R.string.tools_search_searching_format, progress))
                }
            }
            var error: String? = null
            try {
                withContext(Dispatchers.IO) {
                    searchFolder(matcher, names, progress) { ensureActive() }
                }
            } catch (e: CancellationException) {
                // Stopped with the button: what was found so far stays.
                if (searchJob !== job) {
                    throw e
                }
            } catch (e: Exception) {
                e.printStackTrace()
                error = e.toString()
            } finally {
                updates.cancel()
                if (searchJob === job && !isDestroyed) {
                    show(progress, markedQuery, isIgnoringCase)
                    setInfo(
                        error ?: summary(
                            if (progress.isLimited.get()) {
                                R.string.tools_search_limited_format
                            } else {
                                R.string.tools_search_done_format
                            }, progress
                        )
                    )
                    setBusy(false)
                    searchButton.setText(R.string.tools_search_start)
                }
            }
        }
        searchJob = job
    }

    private fun summary(formatRes: Int, progress: Progress): String =
        getString(
            formatRes, synchronized(progress.found) { progress.found.size },
            progress.searchedCount, progress.skippedCount + progress.errorCount
        )

    private fun searchFolder(
        matcher: TextMatcher,
        names: NamePatterns,
        progress: Progress,
        checkCancelled: () -> Unit
    ) {
        walkFolder(
            root, NamePatterns(".git; .svn"), checkCancelled, { _, _ -> ++progress.errorCount }
        ) { path, relativePath, attributes ->
            if (!attributes.isRegularFile || progress.isLimited.get() ||
                (!names.isEmpty && !names.matches(path.fileName.toString()))) {
                return@walkFolder
            }
            if (attributes.size() > MAX_FILE_SIZE) {
                ++progress.skippedCount
                return@walkFolder
            }
            try {
                var fileCount = 0
                val isText = path.newInputStream().use { input ->
                    ContentSearch.search(
                        input, matcher, TextFormat.koreanCharset, checkCancelled
                    ) { match ->
                        val total = synchronized(progress.found) {
                            progress.found += Found(path, relativePath, match)
                            progress.found.size
                        }
                        if (total >= MAX_RESULTS) {
                            progress.isLimited.set(true)
                        }
                        ++fileCount < MAX_RESULTS_PER_FILE && total < MAX_RESULTS
                    }
                }
                if (isText) {
                    ++progress.searchedCount
                } else {
                    ++progress.skippedCount
                }
            } catch (e: InterruptedIOException) {
                throw e
            } catch (e: IOException) {
                e.printStackTrace()
                ++progress.errorCount
            }
        }
    }

    private fun show(progress: Progress, markedQuery: String, isIgnoringCase: Boolean) {
        val found = synchronized(progress.found) { progress.found.toList() }
        setRows(found.map {
            val folder = it.relativePath.substringBeforeLast('/', "")
            ToolRow(
                "${it.relativePath.substringAfterLast('/')} : ${it.match.line + 1}",
                it.match.text, folder
            ) {
                startActivitySafe(
                    LogViewerActivity.createIntent(
                        it.path, it.match.line, markedQuery, isIgnoringCase
                    )
                )
            }
        }, getString(R.string.tools_search_none))
    }

    companion object {
        private const val KEY_NAMES = "names"
        private const val KEY_IGNORE_CASE = "ignore_case"
        private const val UPDATE_MILLIS = 700L
        private const val MAX_FILE_SIZE = 100L * 1024 * 1024
        private const val MAX_RESULTS = 2000
        private const val MAX_RESULTS_PER_FILE = 200

        fun createIntent(root: Path): Intent =
            ContentSearchActivity::class.createIntent().apply { extraPath = root }
    }
}
