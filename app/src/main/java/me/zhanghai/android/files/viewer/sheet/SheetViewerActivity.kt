package me.zhanghai.android.files.viewer.sheet

import me.zhanghai.android.files.viewer.ViewerDialogBuilder
import me.zhanghai.android.files.viewer.ViewerLoading
import me.zhanghai.android.files.viewer.ViewerWood
import android.annotation.SuppressLint
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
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
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import java8.nio.file.Path
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.databinding.SheetViewerActivityBinding
import me.zhanghai.android.files.file.MimeType
import me.zhanghai.android.files.file.asMimeType
import me.zhanghai.android.files.file.fileProviderUri
import me.zhanghai.android.files.util.copyText
import me.zhanghai.android.files.viewer.ViewerNight
import me.zhanghai.android.files.util.createSendStreamIntent
import me.zhanghai.android.files.util.createViewIntent
import me.zhanghai.android.files.util.extraPath
import me.zhanghai.android.files.util.startActivitySafe
import me.zhanghai.android.files.util.withChooser
import me.zhanghai.android.files.viewer.pdf.PdfPositionStore
import me.zhanghai.android.files.viewer.pdf.PdfSource
import me.zhanghai.android.files.viewer.pdf.PdfWebClient
import me.zhanghai.android.files.viewer.text.TextEditorActivity
import org.json.JSONObject
import me.zhanghai.android.files.viewer.print.WebPrinter

/** Shows XLSX and CSV files as tables. The page reads and draws them, nothing is changed. */
class SheetViewerActivity : AppActivity() {
    private lateinit var binding: SheetViewerActivityBinding

    private lateinit var path: Path

    private lateinit var client: PdfWebClient

    private var webView: WebView? = null

    private var isDocumentReady = false

    private var isShown = false

    private var isCsv = false

    /** The characters of a CSV file, or "" to let the page find out. */
    private var encoding = ""

    private var sheetIndex = -1

    private var isRowHeld = false

    private var isColumnHeld = false

    private var hasHidden = false

    private var isShowingHidden = false

    private var hasPageAnswered = false

    private var query = ""

    private val preferences
        get() = getSharedPreferences("sheet_viewer", MODE_PRIVATE)

    private val positionStore by lazy { PdfPositionStore(this) }

    private val positionKey: String
        get() = path.toUri().toString()

    private val searchBackCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            closeSearch()
        }
    }

    private val graphBackCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            runInPage("graph()")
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
        binding = SheetViewerActivityBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setSupportActionBar(binding.toolbar)
        // The name of the file is not shown, so that someone nearby does not read it.
        supportActionBar!!.setDisplayShowTitleEnabled(false)
        applyChromeNight()
        supportActionBar!!.setDisplayHomeAsUpEnabled(true)
        onBackPressedDispatcher.addCallback(this, searchBackCallback)
        onBackPressedDispatcher.addCallback(this, graphBackCallback)
        applyKeepScreenOn()
        setUpSearch()
        client = PdfWebClient(applicationContext, {}, ::onViewerGone, "sheetviewer")
        if (!createWebView()) {
            showError(getString(R.string.pdf_viewer_no_web_view))
            return
        }
        load()
    }

    override fun onPause() {
        super.onPause()

        if (isShown && sheetIndex >= 0) {
            // 1 stands for nothing remembered, so that the file says which sheet comes first.
            positionStore.save(positionKey, sheetIndex + 2)
        }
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
            useWideViewPort = true
            // The page changes the size of its table by itself.
            setSupportZoom(false)
            textZoom = 100
            minimumFontSize = 1
            minimumLogicalFontSize = 1
        }
        webView.webViewClient = client
        webView.addJavascriptInterface(Bridge(), "Native")
        binding.webContainer.addView(
            webView, ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        ViewerWood.onWebViewCreated(this, webView)
        this.webView = webView
        ViewerLoading.applyBackground(webView, isNight, 0xFF1A1A1A.toInt())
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
            isDocumentReady = true
            client.document = file
            showStatus(getString(R.string.pdf_viewer_opening), -1)
            val saved = positionStore.load(positionKey)
            val sheet = if (saved >= 2) "&sheet=${saved - 2}" else ""
            webView?.loadUrl(
                PdfWebClient.pageUrl(1, isNight) + "&zoom=$zoom&copy=" +
                    Uri.encode(getString(android.R.string.copy)) + sheet
            )
            delay(PAGE_TIMEOUT_MILLIS)
            if (!hasPageAnswered && webView != null) {
                showError(getString(R.string.pdf_viewer_old_web_view))
            }
        }
    }

    private fun showReceiving(copied: Long, size: Long) {
        if (isDocumentReady || isDestroyed) {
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

    /** @param percent -1 if it isn't known how far it is */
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

    private fun onFailed(code: String, message: String) {
        isShown = false
        closeSearch()
        invalidateOptionsMenu()
        showError(
            when (code) {
                "old" -> getString(R.string.sheet_viewer_old)
                "big" -> getString(R.string.sheet_viewer_big)
                "damaged", "unsupported", "empty" -> getString(R.string.sheet_viewer_damaged)
                else -> getString(R.string.pdf_viewer_error_format, message)
            }
        )
    }

    private fun runInPage(call: String) {
        webView?.evaluateJavascript("window.sheetViewerPage.$call", null)
    }

    // Menu.

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        super.onCreateOptionsMenu(menu)

        menuInflater.inflate(R.menu.sheet_viewer, menu)
        me.zhanghai.android.files.viewer.FileInfoMenu.addTo(menu, this) {
            if (::path.isInitialized) path else null
        }
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        for (id in intArrayOf(
            R.id.action_search, R.id.action_hold_row, R.id.action_hold_column,
            R.id.action_larger, R.id.action_smaller, R.id.action_night, R.id.action_graph,
            R.id.action_print
        )) {
            menu.findItem(id).isEnabled = isShown
        }
        menu.findItem(R.id.action_hold_row).isChecked = isRowHeld
        menu.findItem(R.id.action_hold_column).isChecked = isColumnHeld
        menu.findItem(R.id.action_hidden).apply {
            isVisible = isShown && hasHidden
            isChecked = isShowingHidden
        }
        menu.findItem(R.id.action_encoding).isVisible = isShown && isCsv
        menu.findItem(R.id.action_open_as_text).isVisible = isShown && isCsv
        menu.findItem(R.id.action_night).isChecked = isNight
        menu.findItem(R.id.action_keep_screen_on).isChecked = isKeepingScreenOn
        ViewerWood.addMenuItem(this, menu)
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean =
        when (item.itemId) {
            R.id.action_graph -> {
                runInPage("graph()")
                true
            }
            R.id.action_search -> {
                openSearch()
                true
            }
            R.id.action_hold_row -> {
                runInPage("holdRow(${!isRowHeld})")
                true
            }
            R.id.action_hold_column -> {
                runInPage("holdColumn(${!isColumnHeld})")
                true
            }
            R.id.action_hidden -> {
                isShowingHidden = !isShowingHidden
                runInPage("showHidden($isShowingHidden)")
                invalidateOptionsMenu()
                true
            }
            R.id.action_larger -> {
                runInPage("zoomBy($ZOOM_STEP)")
                true
            }
            R.id.action_smaller -> {
                runInPage("zoomBy(${1 / ZOOM_STEP})")
                true
            }
            R.id.action_encoding -> {
                chooseEncoding()
                true
            }
            R.id.action_night -> {
                val night = !isNight
                preferences.edit().putBoolean(KEY_NIGHT, night).apply()
                runInPage("night($night)")
                ViewerLoading.applyBackground(webView, night, 0xFF1A1A1A.toInt())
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
            R.id.action_open_as_text -> {
                openAsText()
                true
            }
            R.id.action_print -> {
                // The page lays the document out for paper, and then tells that it is ready.
                runInPage("preparePrint()")
                true
            }
            R.id.action_share -> {
                startActivitySafe(
                    path.fileProviderUri.createSendStreamIntent(mimeType).withChooser()
                )
                true
            }
            R.id.action_open_with -> {
                openWith()
                true
            }
            else -> ViewerWood.onMenuItem(this, item, webView) { applyChromeNight() } ||
                super.onOptionsItemSelected(item)
        }

    private fun chooseEncoding() {
        val names = arrayOf(
            getString(R.string.sheet_viewer_encoding_auto), "UTF-8", "CP949 (EUC-KR)", "UTF-16"
        )
        val values = arrayOf("", "utf-8", "euc-kr", "utf-16le")
        ViewerDialogBuilder(this)
            .setTitle(R.string.sheet_viewer_encoding)
            .setSingleChoiceItems(names, values.indexOf(encoding)) { dialog, index ->
                dialog.dismiss()
                encoding = values[index]
                closeSearch()
                runInPage("encoding(${JSONObject.quote(encoding)})")
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private val isNight: Boolean
        get() = preferences.getBoolean(KEY_NIGHT, false)

    private val isKeepingScreenOn: Boolean
        get() = preferences.getBoolean(KEY_KEEP_SCREEN_ON, false)

    private val zoom: Float
        get() = preferences.getFloat(KEY_ZOOM, DEFAULT_ZOOM)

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
        // A flag of the window, because AppActivity sets what the view of the window asks for.
        if (isKeepingScreenOn) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    private val mimeType: MimeType
        get() {
            val name = title.toString().lowercase()
            return when {
                name.endsWith(".csv") -> "text/csv"
                name.endsWith(".tsv") -> "text/tab-separated-values"
                name.endsWith(".xlsm") -> "application/vnd.ms-excel.sheet.macroEnabled.12"
                else -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
            }.asMimeType()
        }

    private fun openAsText() {
        startActivitySafe(TextEditorActivity.createOpenIntent(path))
    }

    private fun openWith() {
        val intent = path.fileProviderUri.createViewIntent(mimeType)
            .apply { extraPath = path }
            .withChooser()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            intent.putExtra(
                Intent.EXTRA_EXCLUDE_COMPONENTS,
                arrayOf(ComponentName(this, SheetViewerActivity::class.java))
            )
        }
        startActivitySafe(intent)
    }

    // Searching.

    private fun setUpSearch() {
        binding.searchEdit.doAfterTextChanged {
            // A large table isn't searched again at every letter.
            binding.searchEdit.removeCallbacks(findRunnable)
            binding.searchEdit.postDelayed(findRunnable, FIND_DELAY_MILLIS)
        }
        binding.searchEdit.setOnEditorActionListener { _, actionId, event ->
            // A key of a keyboard arrives twice, when pressed and when released.
            val isEnter = event != null && event.keyCode == KeyEvent.KEYCODE_ENTER
            if (actionId == EditorInfo.IME_ACTION_SEARCH || isEnter) {
                if (event == null || event.action == KeyEvent.ACTION_DOWN) {
                    findAgain(false)
                }
                true
            } else {
                false
            }
        }
        binding.caseCheck.setOnCheckedChangeListener { _, _ -> find() }
        binding.previousButton.setOnClickListener { findAgain(true) }
        binding.nextButton.setOnClickListener { findAgain(false) }
        binding.closeButton.setOnClickListener { closeSearch() }
    }

    private val findRunnable = Runnable { find() }

    private fun openSearch() {
        if (!isShown) {
            return
        }
        binding.searchLayout.isVisible = true
        searchBackCallback.isEnabled = true
        binding.appBarLayout.setExpanded(true)
        binding.searchEdit.requestFocus()
        binding.searchEdit.selectAll()
        inputMethodManager.showSoftInput(binding.searchEdit, 0)
        if (binding.searchEdit.text.isNotEmpty()) {
            find()
        }
    }

    private fun closeSearch() {
        if (!binding.searchLayout.isVisible) {
            return
        }
        binding.searchEdit.removeCallbacks(findRunnable)
        hideKeyboard()
        binding.searchLayout.isVisible = false
        searchBackCallback.isEnabled = false
        query = ""
        binding.countText.text = ""
        runInPage("closeFind()")
    }

    private fun find() {
        binding.searchEdit.removeCallbacks(findRunnable)
        if (!binding.searchLayout.isVisible) {
            return
        }
        query = binding.searchEdit.text.toString()
        if (query.isEmpty()) {
            binding.countText.text = ""
        }
        runInPage("find(${JSONObject.quote(query)}, ${binding.caseCheck.isChecked})")
    }

    private fun findAgain(isPrevious: Boolean) {
        // What has been typed may not have been searched for yet.
        if (binding.searchEdit.text.toString() != query) {
            find()
        } else if (query.isNotEmpty()) {
            runInPage("findAgain($isPrevious)")
        }
        hideKeyboard()
    }

    private fun showMatches(current: Int, total: Int, isMore: Boolean) {
        binding.countText.text = when {
            query.isEmpty() -> ""
            total == 0 -> getString(R.string.pdf_viewer_not_found)
            isMore -> getString(R.string.pdf_viewer_matches_format, current, total) + "+"
            else -> getString(R.string.pdf_viewer_matches_format, current, total)
        }
    }

    private val inputMethodManager: InputMethodManager
        get() = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager

    private fun hideKeyboard() {
        inputMethodManager.hideSoftInputFromWindow(binding.searchEdit.windowToken, 0)
    }

    private fun copy(text: String) {
        (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).copyText(text, this)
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
        fun onReady() {
            postFromPage {}
        }

        @JavascriptInterface
        fun onLoaded(kind: String, usedEncoding: String) {
            postFromPage {
                isShown = true
                isCsv = kind == "csv"
                ViewerLoading.hideWhenDrawn(webView, binding.statusLayout) { isShown }
                invalidateOptionsMenu()
            }
        }

        @JavascriptInterface
        fun onFailed(code: String, message: String) {
            postFromPage { this@SheetViewerActivity.onFailed(code, message) }
        }

        @JavascriptInterface
        fun onState(isRowHeld: Boolean, isColumnHeld: Boolean, hasHidden: Boolean) {
            postFromPage {
                this@SheetViewerActivity.isRowHeld = isRowHeld
                this@SheetViewerActivity.isColumnHeld = isColumnHeld
                this@SheetViewerActivity.hasHidden = hasHidden
                invalidateOptionsMenu()
            }
        }

        @JavascriptInterface
        fun onGraph(isOpen: Boolean) {
            postFromPage { graphBackCallback.isEnabled = isOpen }
        }

        @JavascriptInterface
        fun onSheet(index: Int) {
            postFromPage { sheetIndex = index }
        }

        @JavascriptInterface
        fun onPrintReady(isLandscape: Boolean) {
            postFromPage {
                webView?.let { WebPrinter.print(this@SheetViewerActivity, it, title.toString(), isLandscape) }
            }
        }

        @JavascriptInterface
        fun onZoom(value: Double) {
            postFromPage { preferences.edit().putFloat(KEY_ZOOM, value.toFloat()).apply() }
        }

        @JavascriptInterface
        fun onFind(current: Int, total: Int, isMore: Boolean) {
            postFromPage { showMatches(current, total, isMore) }
        }

        @JavascriptInterface
        fun onCopy(text: String) {
            postFromPage { copy(text) }
        }
    }

    companion object {
        private const val KEY_NIGHT = "night"
        private const val KEY_KEEP_SCREEN_ON = "keep_screen_on"
        private const val KEY_ZOOM = "zoom"
        private const val DEFAULT_ZOOM = 1.2f
        private const val ZOOM_STEP = 1.2
        private const val FIND_DELAY_MILLIS = 400L
        private const val PAGE_TIMEOUT_MILLIS = 20_000L

        /** Whether a file of this name is shown here. */
        fun canShow(name: String): Boolean =
            arrayOf(".xlsx", ".xlsm", ".csv", ".tsv").any { name.endsWith(it, true) }
    }
}
