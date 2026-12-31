package me.zhanghai.android.files.viewer.json

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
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
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.util.Locale
import me.zhanghai.android.files.viewer.showModifiedMark
import me.zhanghai.android.files.viewer.ViewerLoading
import org.json.JSONObject
import java8.nio.file.Path
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.databinding.MdViewerActivityBinding
import me.zhanghai.android.files.file.asMimeType
import me.zhanghai.android.files.file.fileProviderUri
import me.zhanghai.android.files.provider.linux.isLinuxPath
import me.zhanghai.android.files.util.createSendStreamIntent
import me.zhanghai.android.files.util.createViewIntent
import me.zhanghai.android.files.util.extraPath
import me.zhanghai.android.files.util.showToast
import me.zhanghai.android.files.util.startActivitySafe
import me.zhanghai.android.files.util.withChooser
import me.zhanghai.android.files.viewer.image.edit.writeImageSafely
import me.zhanghai.android.files.viewer.pdf.PdfSource
import me.zhanghai.android.files.viewer.pdf.PdfWebClient
import me.zhanghai.android.files.viewer.text.TextEditorActivity
import me.zhanghai.android.files.viewer.print.WebPrinter

/** Shows a JSON file as a tree, and changes it as text with the errors pointed out. */
class JsonViewerActivity : AppActivity() {
    private lateinit var binding: MdViewerActivityBinding

    private lateinit var path: Path

    private lateinit var client: PdfWebClient

    private var webView: WebView? = null

    private var isShown = false

    private var hasPageAnswered = false

    private var query = ""

    private val preferences
        get() = getSharedPreferences("json_viewer", MODE_PRIVATE)

    private val searchBackCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            closeSearch()
        }
    }

    private var isDirty = false

    /** While the page asks for a value, Back closes that question first. */
    private val dialogBackCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            runInPage("closeDialog()")
        }
    }

    /** Leaving with changes that were not saved asks first. */
    private val dirtyBackCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            MaterialAlertDialogBuilder(this@JsonViewerActivity)
                .setTitle(R.string.json_discard_title)
                .setMessage(R.string.json_discard_message)
                .setPositiveButton(R.string.json_discard) { _, _ ->
                    isEnabled = false
                    finish()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }

    /** Writes the text over the file; the old file goes to the trash where that can be done. */
    private fun save(text: String) {
        lifecycleScope.launch {
            val failure = withContext(Dispatchers.IO) {
                try {
                    writeImageSafely(path, true, path.isLinuxPath) {
                        it.write(text.toByteArray(Charsets.UTF_8))
                    }
                    null
                } catch (e: Exception) {
                    e.printStackTrace()
                    e.toString()
                }
            }
            if (failure == null) {
                runInPage("saved(true, '')")
                showToast(R.string.json_saved)
            } else {
                runInPage("saved(false, ${JSONObject.quote(failure)})")
            }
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
        supportActionBar!!.setDisplayHomeAsUpEnabled(true)
        onBackPressedDispatcher.addCallback(this, searchBackCallback)
        onBackPressedDispatcher.addCallback(this, dirtyBackCallback)
        onBackPressedDispatcher.addCallback(this, dialogBackCallback)
        applyKeepScreenOn()
        setUpSearch()
        client = PdfWebClient(
            applicationContext, { startActivitySafe(Intent(Intent.ACTION_VIEW, it)) },
            ::onViewerGone, "jsonviewer"
        )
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
        this.webView = webView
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
            webView?.loadUrl(PdfWebClient.pageUrl(1, false) + "&size=$size&lang=${Locale.getDefault().language}")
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

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        super.onCreateOptionsMenu(menu)

        menuInflater.inflate(R.menu.json_viewer, menu)
        me.zhanghai.android.files.viewer.FileInfoMenu.addTo(menu, this) {
            if (::path.isInitialized) path else null
        }
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        for (id in intArrayOf(
            R.id.action_search, R.id.action_larger, R.id.action_smaller, R.id.action_print,
            R.id.action_expand, R.id.action_collapse, R.id.action_mode_tree, R.id.action_mode_edit
        )) {
            menu.findItem(id).isEnabled = isShown
        }
        menu.findItem(R.id.action_keep_screen_on).isChecked = isKeepingScreenOn
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean =
        when (item.itemId) {
            R.id.action_search -> {
                openSearch()
                true
            }
            R.id.action_expand -> {
                runInPage("expandAll()")
                true
            }
            R.id.action_collapse -> {
                runInPage("collapseAll()")
                true
            }
            R.id.action_mode_tree -> {
                runInPage("showTree()")
                true
            }
            R.id.action_mode_edit -> {
                runInPage("showEdit()")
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
            R.id.action_keep_screen_on -> {
                preferences.edit().putBoolean(KEY_KEEP_SCREEN_ON, !isKeepingScreenOn).apply()
                applyKeepScreenOn()
                invalidateOptionsMenu()
                true
            }
            R.id.action_open_as_text -> {
                startActivitySafe(TextEditorActivity.createOpenIntent(path))
                true
            }
            R.id.action_print -> {
                // The page lays the document out for paper, and then tells that it is ready.
                runInPage("preparePrint()")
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
                        arrayOf(ComponentName(this, JsonViewerActivity::class.java))
                    )
                }
                startActivitySafe(intent)
                true
            }
            else -> super.onOptionsItemSelected(item)
        }

    private fun runInPage(call: String) {
        webView?.evaluateJavascript("window.jsonViewerPage.$call", null)
    }

    private val isKeepingScreenOn: Boolean
        get() = preferences.getBoolean(KEY_KEEP_SCREEN_ON, false)

    private val size: Int
        get() = preferences.getInt(KEY_SIZE, DEFAULT_SIZE)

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
        fun onReady() {
            postFromPage {}
        }

        @JavascriptInterface
        fun onLoaded(kind: String) {
            postFromPage {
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
                    if (code == "big") {
                        getString(R.string.json_viewer_big)
                    } else {
                        getString(R.string.pdf_viewer_error_format, message)
                    }
                )
            }
        }

        @JavascriptInterface
        fun onCopy(text: String) {
            postFromPage {
                val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText(null, text))
                showToast(R.string.json_copied)
            }
        }

        @JavascriptInterface
        fun onDirty(isChanged: Boolean) {
            postFromPage {
                isDirty = isChanged
                dirtyBackCallback.isEnabled = isChanged
                showModifiedMark(isChanged)
            }
        }

        @JavascriptInterface
        fun onDialog(isOpen: Boolean) {
            postFromPage { dialogBackCallback.isEnabled = isOpen }
        }

        @JavascriptInterface
        fun onMode(mode: String) {
            postFromPage {}
        }

        @JavascriptInterface
        fun onSave(text: String) {
            postFromPage { save(text) }
        }

        @JavascriptInterface
        fun onPrintReady(isLandscape: Boolean) {
            postFromPage {
                webView?.let { WebPrinter.print(this@JsonViewerActivity, it, title.toString(), isLandscape) }
            }
        }

        @JavascriptInterface
        fun onSize(value: Int) {
            postFromPage { preferences.edit().putInt(KEY_SIZE, value).apply() }
        }
    }

    companion object {
        private const val KEY_KEEP_SCREEN_ON = "keep_screen_on"
        private const val KEY_SIZE = "size"
        private const val DEFAULT_SIZE = 19
        private const val PAGE_TIMEOUT_MILLIS = 20_000L
        private const val MIME_TYPE = "application/json"

        /** Whether a file of this name is shown here. */
        fun canShow(name: String): Boolean = name.endsWith(".json", true)
    }
}
