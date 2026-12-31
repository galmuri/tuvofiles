package me.zhanghai.android.files.viewer.epub

import me.zhanghai.android.files.viewer.ViewerPaging
import me.zhanghai.android.files.viewer.ViewerDialogBuilder
import me.zhanghai.android.files.util.IosMotion
import me.zhanghai.android.files.viewer.ViewerLoading
import me.zhanghai.android.files.viewer.ViewerWood
import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.text.format.Formatter
import android.view.KeyEvent
import android.view.Menu
import android.view.MenuItem
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.JavascriptInterface
import android.webkit.WebView
import androidx.activity.OnBackPressedCallback
import androidx.core.view.isVisible
import org.json.JSONArray
import org.json.JSONObject
import me.zhanghai.android.files.util.showToast
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import java.util.Locale
import java8.nio.file.Path
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.databinding.MdViewerActivityBinding
import me.zhanghai.android.files.file.asMimeType
import me.zhanghai.android.files.file.fileProviderUri
import me.zhanghai.android.files.util.createSendStreamIntent
import me.zhanghai.android.files.viewer.FontPicker
import me.zhanghai.android.files.viewer.ViewerNight
import me.zhanghai.android.files.viewer.ViewerFonts
import me.zhanghai.android.files.util.createViewIntent
import me.zhanghai.android.files.util.extraPath
import me.zhanghai.android.files.util.startActivitySafe
import me.zhanghai.android.files.util.withChooser
import me.zhanghai.android.files.viewer.pdf.PdfSource
import me.zhanghai.android.files.viewer.pdf.PdfWebClient
import me.zhanghai.android.files.viewer.print.WebPrinter

/** Reads an EPUB book. Nothing is changed. */
class EpubViewerActivity : AppActivity() {
    private lateinit var binding: MdViewerActivityBinding

    private lateinit var path: Path

    private lateinit var client: PdfWebClient

    private var webView: WebView? = null

    private var isShown = false

    private var hasPageAnswered = false

    private var query = ""

    private val fontPicker = FontPicker(this, { this }, FONT_VIEWER) {
        client.font = ViewerFonts.selected(this, FONT_VIEWER)
        runInPage("font(${ViewerFonts.version(this, FONT_VIEWER)})")
    }

    private val preferences
        get() = getSharedPreferences("epub_viewer", MODE_PRIVATE)

    private val searchBackCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            closeSearch()
        }
    }

    private val tocBackCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            runInPage("toc()")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val intentPath = intent.extraPath
        if (intentPath == null) {
            finish()
            return
        }
        path = intentPath
        title = path.fileName?.toString() ?: path.toString()
        binding = MdViewerActivityBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setSupportActionBar(binding.toolbar)
        // The name of the file is not shown, so that someone nearby does not read it.
        supportActionBar!!.setDisplayShowTitleEnabled(false)
        applyChromeNight()
        supportActionBar!!.setDisplayHomeAsUpEnabled(true)
        onBackPressedDispatcher.addCallback(this, searchBackCallback)
        onBackPressedDispatcher.addCallback(this, tocBackCallback)
        applyKeepScreenOn()
        setUpSearch()
        client = PdfWebClient(
            applicationContext, { startActivitySafe(Intent(Intent.ACTION_VIEW, it)) },
            ::onViewerGone, "epubviewer"
        )
        client.font = ViewerFonts.selected(this, FONT_VIEWER)
        if (!createWebView()) {
            showError(getString(R.string.pdf_viewer_no_web_view))
            return
        }
        load()
    }

    override fun onDestroy() {
        destroyWebView()
        super.onDestroy()
    }

    override fun onSupportNavigateUp(): Boolean {
        onBackPressedDispatcher.onBackPressed()
        return true
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createWebView(): Boolean {
        val webView = try {
            WebView(this)
        } catch (e: Exception) {
            // The web view of the system may be missing or being updated.
            e.printStackTrace()
            return false
        }
        webView.settings.apply {
            javaScriptEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            textZoom = 100
        }
        webView.webViewClient = client
        webView.addJavascriptInterface(Bridge(), "Native")
        webView.setFindListener { active, count, isDone ->
            if (isDone && query.isNotEmpty()) {
                showMatches(active, count)
            }
        }
        binding.webContainer.addView(
            webView, ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        ViewerWood.onWebViewCreated(this, webView)
        this.webView = webView
        ViewerLoading.applyBackground(webView, isNight, 0xFF1C1A18.toInt())
        return true
    }

    private fun destroyWebView() {
        val webView = webView ?: return
        this.webView = null
        (webView.parent as? ViewGroup)?.removeView(webView)
        webView.destroy()
    }

    private fun load() {
        showStatus(getString(R.string.pdf_viewer_opening), -1)
        lifecycleScope.launch {
            val file = try {
                PdfSource.open(applicationContext, path) { copied, size ->
                    runOnUiThread { showReceiving(copied, size) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e.printStackTrace()
                showError(e.toString())
                return@launch
            }
            client.document = file
            webView?.loadUrl(PdfWebClient.pageUrl(1, isNight) + "&size=$size&gap=$gap&chapter=$savedChapter" +
                    "&at=$savedFraction&font=${ViewerFonts.version(this@EpubViewerActivity, FONT_VIEWER)}" +
                    "&lang=${Locale.getDefault().language}")
            delay(PAGE_TIMEOUT_MILLIS)
            if (!hasPageAnswered && webView != null) {
                showError(getString(R.string.pdf_viewer_old_web_view))
            }
        }
    }

    private fun showReceiving(copied: Long, size: Long) {
        if (isShown || isDestroyed) {
            return
        }
        val copiedText = Formatter.formatFileSize(this, copied)
        if (size > 0) {
            showStatus(
                getString(
                    R.string.pdf_viewer_receiving_format, copiedText,
                    Formatter.formatFileSize(this, size)
                ), (copied * 100 / size).toInt().coerceIn(0, 100)
            )
        } else {
            showStatus(getString(R.string.pdf_viewer_receiving_unknown_format, copiedText), -1)
        }
    }

    private fun showStatus(message: String, percent: Int) {
        binding.statusLayout.isVisible = true
        binding.statusProgress.isVisible = true
        if (percent < 0) {
            binding.statusProgress.isIndeterminate = true
        } else {
            binding.statusProgress.isIndeterminate = false
            binding.statusProgress.progress = percent
        }
        binding.statusText.text = message
    }

    private fun showError(message: String) {
        binding.statusLayout.isVisible = true
        binding.statusProgress.isVisible = false
        binding.statusText.text = message
    }

    private fun onViewerGone() {
        isShown = false
        destroyWebView()
        closeSearch()
        invalidateOptionsMenu()
        showError(getString(R.string.pdf_viewer_out_of_memory))
    }

    // Menu.

    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        ViewerPaging.onKeyEvent(this, event, webView != null) { runInPage("turn($it)") } ||
            super.dispatchKeyEvent(event)

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        super.onCreateOptionsMenu(menu)

        menuInflater.inflate(R.menu.epub_viewer, menu)
        me.zhanghai.android.files.viewer.FileInfoMenu.addTo(menu, this) {
            if (::path.isInitialized) path else null
        }
        ViewerPaging.addMenuItem(this, menu)
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        for (id in intArrayOf(
            R.id.action_search, R.id.action_toc, R.id.action_bookmarks, R.id.action_larger, R.id.action_smaller,
            R.id.action_night, R.id.action_gap_more, R.id.action_gap_less, R.id.action_print
        )) {
            menu.findItem(id).isEnabled = isShown
        }
        menu.findItem(R.id.action_night).isChecked = isNight
        menu.findItem(R.id.action_keep_screen_on).isChecked = isKeepingScreenOn
        ViewerWood.addMenuItem(this, menu)
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean =
        when (item.itemId) {
            R.id.action_volume_paging, R.id.action_one_hand -> {
                ViewerPaging.toggle(this, item)
                true
            }
            R.id.action_search -> {
                openSearch()
                true
            }
            R.id.action_larger -> {
                runInPage("sizeBy(2)")
                true
            }
            R.id.action_smaller -> {
                runInPage("sizeBy(-2)")
                true
            }
            R.id.action_font -> {
                fontPicker.show()
                true
            }
            R.id.action_night -> {
                val night = !isNight
                preferences.edit().putBoolean(KEY_NIGHT, night).apply()
                runInPage("night($night)")
                ViewerLoading.applyBackground(webView, night, 0xFF1C1A18.toInt())
                applyChromeNight()
                invalidateOptionsMenu()
                true
            }
            R.id.action_keep_screen_on -> {
                preferences.edit().putBoolean(KEY_KEEP_SCREEN_ON, !isKeepingScreenOn).apply()
                applyKeepScreenOn()
                invalidateOptionsMenu()
                true
            }
            R.id.action_toc -> {
                runInPage("toc()")
                true
            }
            R.id.action_bookmarks -> {
                showBookmarksDialog()
                true
            }
            R.id.action_gap_more -> {
                runInPage("gapBy(15)")
                true
            }
            R.id.action_gap_less -> {
                runInPage("gapBy(-15)")
                true
            }
            R.id.action_print -> {
                webView?.let { WebPrinter.print(this, it, title.toString()) }
                true
            }
            R.id.action_share -> {
                startActivitySafe(
                    path.fileProviderUri.createSendStreamIntent(MIME_TYPE.asMimeType())
                        .withChooser()
                )
                true
            }
            R.id.action_open_with -> {
                val intent = path.fileProviderUri.createViewIntent(MIME_TYPE.asMimeType())
                    .apply { extraPath = path }
                    .withChooser()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    intent.putExtra(
                        Intent.EXTRA_EXCLUDE_COMPONENTS,
                        arrayOf(ComponentName(this, EpubViewerActivity::class.java))
                    )
                }
                startActivitySafe(intent)
                true
            }
            else -> ViewerWood.onMenuItem(this, item, webView) { applyChromeNight() } ||
                super.onOptionsItemSelected(item)
        }

    // The number of chapters of the book that is open, to turn the position into a percentage.
    private var spineCount = 0

    private class EpubBookmark(val chapter: Int, val fraction: Double, val snippet: String)

    private val bookmarksKey: String
        get() = "bookmarks_" + path.toUri().toString().hashCode()

    private fun loadBookmarks(): List<EpubBookmark> {
        val json = preferences.getString(bookmarksKey, null) ?: return emptyList()
        return try {
            val array = JSONArray(json)
            (0 until array.length()).map {
                val item = array.getJSONObject(it)
                EpubBookmark(item.getInt("c"), item.getDouble("f"), item.optString("s"))
            }.sortedWith(compareBy({ it.chapter }, { it.fraction }))
        } catch (e: Exception) {
            emptyList()
        }
    }

    private fun saveBookmarks(list: List<EpubBookmark>) {
        val array = JSONArray()
        for (item in list) {
            array.put(
                JSONObject().put("c", item.chapter).put("f", item.fraction).put("s", item.snippet)
            )
        }
        preferences.edit().putString(bookmarksKey, array.toString()).apply()
    }

    private fun showBookmarksDialog() {
        val bookmarks = loadBookmarks()
        val builder = ViewerDialogBuilder(this)
            .setTitle(R.string.notepad_bookmarks)
            .setPositiveButton(R.string.notepad_bookmark_add) { _, _ ->
                runInPage("bookmarkNow()")
            }
            .setNegativeButton(android.R.string.cancel, null)
        if (bookmarks.isEmpty()) {
            builder.setMessage(R.string.notepad_bookmark_empty)
        } else {
            val labels = bookmarks.map {
                "${it.chapter + 1}  ·  ${Math.round(it.fraction * 100)}%  ${it.snippet}"
            }.toTypedArray()
            builder.setItems(labels) { _, which ->
                val bookmark = bookmarks[which]
                runInPage("jumpTo(${bookmark.chapter}, ${bookmark.fraction})")
            }
        }
        val dialog = builder.show()
        if (bookmarks.isNotEmpty()) {
            dialog.listView.setOnItemLongClickListener { _, _, position, _ ->
                val bookmark = bookmarks[position]
                ViewerDialogBuilder(this)
                    .setMessage(R.string.notepad_bookmark_delete_message)
                    .setPositiveButton(R.string.notepad_bookmark_delete) { _, _ ->
                        saveBookmarks(loadBookmarks().filterNot {
                            it.chapter == bookmark.chapter && it.fraction == bookmark.fraction
                        })
                        dialog.dismiss()
                        showBookmarksDialog()
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
                true
            }
        }
    }

    private fun runInPage(call: String) {
        webView?.evaluateJavascript("window.epubViewerPage.$call", null)
    }

    private val isNight: Boolean
        get() = preferences.getBoolean(KEY_NIGHT, false)

    private val isKeepingScreenOn: Boolean
        get() = preferences.getBoolean(KEY_KEEP_SCREEN_ON, false)

    private val size: Int
        get() = preferences.getInt(KEY_SIZE, DEFAULT_SIZE)

    private val gap: Int
        get() = preferences.getInt(KEY_GAP, DEFAULT_GAP)

    // Where the reading stopped last time, as "chapter:fraction".
    private val positionKey: String
        get() = "position_" + path.toUri().toString().hashCode()

    private val savedChapter: Int
        get() = preferences.getString(positionKey, null)?.substringBefore(':')?.toIntOrNull() ?: 0

    private val savedFraction: Float
        get() = preferences.getString(positionKey, null)?.substringAfter(':')?.toFloatOrNull() ?: 0f

    /** The title bar, search bar and bottom bars go dark together with the page. */
    private fun applyChromeNight() {
        // With the background picture on, the text is light, so the bars around it go dark too.
        ViewerNight.apply(
            this, isNight || ViewerWood.isOn(this),
            binding.appBarLayout,
            binding.statusLayout
        )
    }

    private fun applyKeepScreenOn() {
        if (isKeepingScreenOn) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    // Searching, which the web view does by itself.

    private fun setUpSearch() {
        binding.caseCheck.isVisible = false
        binding.searchEdit.doAfterTextChanged { find() }
        binding.searchEdit.setOnEditorActionListener { _, actionId, event ->
            val isEnter = event != null && event.keyCode == KeyEvent.KEYCODE_ENTER
            if (actionId == EditorInfo.IME_ACTION_SEARCH || isEnter) {
                if (event == null || event.action == KeyEvent.ACTION_DOWN) {
                    webView?.findNext(true)
                    hideKeyboard()
                }
                true
            } else {
                false
            }
        }
        binding.previousButton.setOnClickListener { webView?.findNext(false) }
        binding.nextButton.setOnClickListener { webView?.findNext(true) }
        binding.closeButton.setOnClickListener { closeSearch() }
    }

    private fun openSearch() {
        if (!isShown) {
            return
        }
        IosMotion.prepareSlide(binding.searchLayout, android.view.Gravity.TOP)
        binding.searchLayout.isVisible = true
        searchBackCallback.isEnabled = true
        binding.appBarLayout.setExpanded(true)
        binding.searchEdit.requestFocus()
        binding.searchEdit.selectAll()
        inputMethodManager.showSoftInput(binding.searchEdit, 0)
        find()
    }

    private fun closeSearch() {
        if (!binding.searchLayout.isVisible) {
            return
        }
        hideKeyboard()
        IosMotion.prepareSlide(binding.searchLayout, android.view.Gravity.TOP)
        binding.searchLayout.isVisible = false
        searchBackCallback.isEnabled = false
        query = ""
        binding.countText.text = ""
        webView?.clearMatches()
    }

    private fun find() {
        if (!binding.searchLayout.isVisible) {
            return
        }
        query = binding.searchEdit.text.toString()
        if (query.isEmpty()) {
            binding.countText.text = ""
            webView?.clearMatches()
        } else {
            webView?.findAllAsync(query)
        }
    }

    private fun showMatches(active: Int, count: Int) {
        binding.countText.text = if (count == 0) {
            getString(R.string.pdf_viewer_not_found)
        } else {
            getString(R.string.pdf_viewer_matches_format, active + 1, count)
        }
    }

    private val inputMethodManager: InputMethodManager
        get() = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager

    private fun hideKeyboard() {
        inputMethodManager.hideSoftInputFromWindow(binding.searchEdit.windowToken, 0)
    }

    private fun postFromPage(action: () -> Unit) {
        runOnUiThread {
            if (!isDestroyed && !isFinishing) {
                hasPageAnswered = true
                action()
            }
        }
    }

    /** What the page tells the app. These are called on a thread of the web view. */
    private inner class Bridge {
        @JavascriptInterface
        fun isOneHand(): Boolean = ViewerPaging.isOneHand(this@EpubViewerActivity)

        /** A small tick of the phone when letting go would turn the chapter. */
        @JavascriptInterface
        fun onTick() {
            postFromPage {
                webView?.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
            }
        }

        @JavascriptInterface
        fun onReady() {
            postFromPage {}
        }

        @JavascriptInterface
        fun onLoaded(bookTitle: String, count: Int) {
            postFromPage {
                if (bookTitle.isNotBlank()) {
                    title = bookTitle
                }
                spineCount = count
                isShown = true
                ViewerLoading.hideWhenDrawn(webView, binding.statusLayout) { isShown }
                invalidateOptionsMenu()
            }
        }

        @JavascriptInterface
        fun onFailed(code: String, message: String) {
            postFromPage {
                isShown = false
                invalidateOptionsMenu()
                showError(
                    when (code) {
                        "big" -> getString(R.string.md_viewer_big)
                        "damaged", "unsupported", "empty" -> getString(R.string.epub_viewer_damaged)
                        else -> getString(R.string.pdf_viewer_error_format, message)
                    }
                )
            }
        }

        @JavascriptInterface
        fun onLook(size: Int, gap: Int) {
            postFromPage {
                preferences.edit().putInt(KEY_SIZE, size).putInt(KEY_GAP, gap).apply()
            }
        }

        @JavascriptInterface
        fun onPosition(chapter: Int, fraction: Double) {
            postFromPage {
                if (me.zhanghai.android.files.viewer.ReadingHistory.mayRemember(
                        this@EpubViewerActivity, path
                    )
                ) {
                    preferences.edit().putString(positionKey, "$chapter:$fraction").apply()
                }
                if (spineCount > 0) {
                    me.zhanghai.android.files.viewer.ReadingProgress.save(
                        this@EpubViewerActivity, "epub_viewer", path,
                        ((chapter + fraction) / spineCount).toFloat()
                    )
                    me.zhanghai.android.files.viewer.ReadingHistory.record(
                        this@EpubViewerActivity, path, ((chapter + fraction) / spineCount).toFloat()
                    )
                }
            }
        }

        @JavascriptInterface
        fun onBookmark(chapter: Int, fraction: Double, snippet: String) {
            postFromPage {
                val list = loadBookmarks().filterNot {
                    it.chapter == chapter && Math.abs(it.fraction - fraction) < 0.01
                }
                saveBookmarks(list + EpubBookmark(chapter, fraction, snippet))
                showToast(R.string.notepad_bookmark_added)
            }
        }

        @JavascriptInterface
        fun onToc(isOpen: Boolean) {
            postFromPage { tocBackCallback.isEnabled = isOpen }
        }
    }

    companion object {
        private const val KEY_NIGHT = "night"
        private const val FONT_VIEWER = "epub"
        private const val KEY_KEEP_SCREEN_ON = "keep_screen_on"
        private const val KEY_SIZE = "size"
        private const val KEY_GAP = "gap"
        private const val DEFAULT_SIZE = 20
        private const val DEFAULT_GAP = 175
        private const val PAGE_TIMEOUT_MILLIS = 20_000L
        private const val MIME_TYPE = "application/epub+zip"

        /** Whether a file of this name is shown here. */
        fun canShow(name: String): Boolean = name.endsWith(".epub", true)
    }
}
