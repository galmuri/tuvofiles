package me.zhanghai.android.files.viewer.pdf

import me.zhanghai.android.files.viewer.ViewerFullScreen
import me.zhanghai.android.files.viewer.ViewerPaging
import me.zhanghai.android.files.viewer.showModifiedColor
import me.zhanghai.android.files.viewer.showModifiedMark
import me.zhanghai.android.files.viewer.ViewerDialogBuilder
import me.zhanghai.android.files.util.IosMotion
import me.zhanghai.android.files.viewer.ViewerWood
import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.text.InputType
import android.text.format.DateUtils
import android.text.format.Formatter
import android.util.Base64
import android.view.KeyEvent
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.annotation.RequiresApi
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import java.io.File
import java.io.IOException
import java.net.URI
import java8.nio.file.Path
import java8.nio.file.Paths
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.databinding.PdfExtractDialogBinding
import me.zhanghai.android.files.databinding.PdfViewerActivityBinding
import me.zhanghai.android.files.file.MimeType
import me.zhanghai.android.files.file.asMimeType
import me.zhanghai.android.files.file.fileProviderUri
import me.zhanghai.android.files.filelist.FileListActivity
import me.zhanghai.android.files.provider.common.exists
import me.zhanghai.android.files.provider.document.isDocumentPath
import me.zhanghai.android.files.provider.dropbox.isDropboxPath
import me.zhanghai.android.files.provider.ftp.isFtpPath
import me.zhanghai.android.files.provider.gdrive.isGoogleDrivePath
import me.zhanghai.android.files.provider.linux.isLinuxPath
import me.zhanghai.android.files.provider.sftp.isSftpPath
import me.zhanghai.android.files.provider.smb.isSmbPath
import me.zhanghai.android.files.provider.webdav.isWebDavPath
import me.zhanghai.android.files.remote.RemoteGuard
import me.zhanghai.android.files.remote.RemoteUnlock
import me.zhanghai.android.files.util.createSendStreamIntent
import me.zhanghai.android.files.viewer.ViewerNight
import me.zhanghai.android.files.util.createViewIntent
import me.zhanghai.android.files.util.extraPath
import me.zhanghai.android.files.util.showCenterToast
import me.zhanghai.android.files.util.startActivitySafe
import me.zhanghai.android.files.util.withChooser
import me.zhanghai.android.files.viewer.dev.createDialogEdit
import me.zhanghai.android.files.viewer.dev.runCancellable
import me.zhanghai.android.files.viewer.image.edit.writeImageSafely
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Shows a PDF document, with searching, printing, highlighting, drawing with a pen or a finger,
 * erasing, memos and saving some of its pages. What is added is also kept as a draft until it has
 * been saved. The pages are drawn by PDF.js in a web view, see assets/pdfviewer.
 */
class PdfViewerActivity : AppActivity() {
    private lateinit var binding: PdfViewerActivityBinding

    private lateinit var path: Path

    private lateinit var client: PdfWebClient

    private var webView: WebView? = null

    private var documentFile: File? = null

    /** 0 until the document is shown. */
    private var pageCount = 0

    private var currentPage = 1
    private lateinit var fullScreen: ViewerFullScreen

    /** How many places left by a jump the page can go back to. */
    private var historyCount = 0

    private var hasPassword = false

    /** What was typed last to open a document with a password. */
    private var password: String? = null

    private var hasPageAnswered = false

    /** Whether the document allows adding to it. */
    private var isEditable = false

    /** Whether the document allows putting its pages into another one. */
    private var isExtractable = false

    /** The pages that [pendingFile] or the document being collected is made of, or null. */
    private var extractedPages: PdfPageRanges? = null

    /** Whether something has been added or filled in that hasn't been saved. */
    private var isModified = false

    private var tool = PdfEditTool.SELECT

    /** What the document that is being collected from the page is for, or null. */
    private var savePurpose: SavePurpose? = null

    /** The edited document while the place for it is being chosen. */
    private var pendingFile: File? = null

    private var isClosingAfterSave = false

    /** The document that has been opened. */
    private lateinit var originalPath: Path

    private val saveReceiver by lazy { PdfSaveReceiver(applicationContext.cacheDir) }

    private val draftStore by lazy {
        PdfDraftStore(File(applicationContext.filesDir, DRAFT_DIRECTORY))
    }

    /** Keeps what is added to the document that is shown, until it has been saved. */
    @Volatile
    private var draftSession: PdfDraftSession? = null

    private val createFileLauncher =
        registerForActivityResult(FileListActivity.CreateFileContract(), ::onSavePlaceChosen)

    private var query = ""

    private val preferences
        get() = getSharedPreferences("pdf_viewer", MODE_PRIVATE)

    private val positionStore by lazy { PdfPositionStore(this) }

    /** How the document was shown when it was left the last time, until it is shown again. */
    private var viewState: PdfPositionStore.View? = null

    private val positionKey: String
        get() = path.toUri().toString()

    private val searchBackCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            closeSearch()
        }
    }

    private val editBackCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            if (binding.editLayout.isVisible) {
                closeEditing()
            } else {
                confirmClose()
            }
        }
    }

    private val thumbnailsBackCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            runInPage("closeThumbnails()")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val intentPath = intent.extraPath
        if (intentPath == null) {
            finish()
            return
        }
        originalPath = intentPath
        // Another document after the edited one has been saved.
        val path = savedInstanceState?.getString(STATE_PATH)?.let { Paths.get(URI.create(it)) }
            ?: intentPath
        this.path = path
        pendingFile = savedInstanceState?.getString(STATE_PENDING_FILE)?.let { File(it) }
        isClosingAfterSave = savedInstanceState?.getBoolean(STATE_CLOSING) == true
        extractedPages = savedInstanceState?.getString(STATE_EXTRACTED)
            ?.let { PdfPageRanges.parse(it, Int.MAX_VALUE) }
        title = path.fileName?.toString() ?: path.toString()
        binding = PdfViewerActivityBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setSupportActionBar(binding.toolbar)
        // The name of the file is not shown, so that someone nearby does not read it.
        supportActionBar!!.setDisplayShowTitleEnabled(false)
        applyChromeNight()
        supportActionBar!!.setDisplayHomeAsUpEnabled(true)
        // The last one added comes first.
        onBackPressedDispatcher.addCallback(this, editBackCallback)
        onBackPressedDispatcher.addCallback(this, searchBackCallback)
        onBackPressedDispatcher.addCallback(this, thumbnailsBackCallback)
        fullScreen = ViewerFullScreen(
            this, "pdf_full_screen", listOf(binding.toolbar, binding.pageBar)
        )
        currentPage = savedInstanceState?.getInt(STATE_PAGE) ?: positionStore.load(positionKey)
        // The zoom and the place on the page, which go with the page that was left.
        viewState = positionStore.loadView(positionKey)
        viewState?.let { currentPage = it.page }
        applyKeepScreenOn()
        setUpSearch()
        setUpEditing()
        binding.pageText.setOnClickListener { showGoToPage() }
        binding.searchButton.setOnClickListener { openSearch() }
        binding.goBackButton.setOnClickListener { runInPage("back()") }
        binding.thumbnailsButton.setOnClickListener { showThumbnails() }
        binding.bookmarksButton.setOnClickListener { showBookmarks() }
        updateBottomBar()
        client = PdfWebClient(applicationContext, ::confirmLink, ::onViewerGone)
        if (!createWebView()) {
            showError(getString(R.string.pdf_viewer_no_web_view))
            return
        }
        load()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)

        outState.putInt(STATE_PAGE, currentPage)
        if (::path.isInitialized) {
            outState.putString(STATE_PATH, path.toUri().toString())
        }
        outState.putString(STATE_PENDING_FILE, pendingFile?.path)
        outState.putBoolean(STATE_CLOSING, isClosingAfterSave)
        outState.putString(STATE_EXTRACTED, extractedPages?.toText())
    }

    override fun onPause() {
        super.onPause()

        if (pageCount > 0) {
            if (me.zhanghai.android.files.viewer.ReadingHistory.mayRemember(this, path)) {
                positionStore.save(positionKey, currentPage)
            }
            val fraction = currentPage.toFloat() / pageCount
            me.zhanghai.android.files.viewer.ReadingProgress.save(
                this, "pdf_progress", path, fraction
            )
            me.zhanghai.android.files.viewer.ReadingHistory.record(
                this, path, fraction, currentPage, pageCount
            )
            runInPage("flushView()")
            runInPage("flushDraft()")
        }
    }

    override fun onDestroy() {
        destroyWebView()
        super.onDestroy()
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
            setSupportZoom(false)
            // Text lies invisibly over the drawn pages and has to keep its size, also when large
            // letters are set for the phone.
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
        applyWebViewBackground()
        return true
    }

    private fun destroyWebView() {
        val webView = webView ?: return
        this.webView = null
        (webView.parent as? ViewGroup)?.removeView(webView)
        webView.destroy()
    }

    private fun load() {
        historyCount = 0
        thumbnailsBackCallback.isEnabled = false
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
            val shown = try {
                openDraft(file)
            } catch (e: IOException) {
                e.printStackTrace()
                showError(e.toString())
                return@launch
            }
            documentFile = shown
            client.document = shown
            showStatus(getString(R.string.pdf_viewer_opening), -1)
            val view = viewState
            webView?.loadUrl(
                PdfWebClient.pageUrl(currentPage, isNight) +
                    if (view != null && view.scale > 0f) {
                        "&scale=${view.scale}&left=${view.left}&top=${view.top}"
                    } else {
                        ""
                    }
            )
            invalidateOptionsMenu()
            delay(PAGE_TIMEOUT_MILLIS)
            if (!hasPageAnswered && webView != null) {
                showError(getString(R.string.pdf_viewer_old_web_view))
            }
        }
    }

    /**
     * Offers to go on with what was added last time and hasn't been saved, and returns the file to
     * show.
     */
    private suspend fun openDraft(file: File): File {
        val key = positionKey
        val temporaryDirectory = File(applicationContext.cacheDir, "pdf")
        val draft = withContext(Dispatchers.IO) { draftStore.find(key, file) }
        if (draft != null) {
            if (askToResume(draft.savedAt)) {
                val (restored, tail) = withContext(Dispatchers.IO) {
                    temporaryDirectory.mkdirs()
                    val restored = File.createTempFile("resume", ".pdf", temporaryDirectory)
                    draftStore.restore(draft, file, restored)
                    restored to draft.readTail()
                }
                draftSession = PdfDraftSession(
                    draftStore, key, file, tail, draft.baseLength, temporaryDirectory
                )
                isModified = true
                updateEditBackCallback()
                return restored
            }
            draftStore.delete(key)
        }
        draftSession = PdfDraftSession(draftStore, key, file, ByteArray(0), 0, temporaryDirectory)
        return file
    }

    private suspend fun askToResume(savedAt: Long): Boolean =
        suspendCancellableCoroutine { continuation ->
            val time = DateUtils.formatDateTime(
                this, savedAt, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME
            )
            val dialog = ViewerDialogBuilder(this)
                .setMessage(getString(R.string.pdf_viewer_draft_found_format, time))
                .setPositiveButton(R.string.pdf_viewer_draft_resume) { _, _ ->
                    continuation.resume(true)
                }
                .setNegativeButton(R.string.pdf_viewer_discard) { _, _ ->
                    continuation.resume(false)
                }
                // Leaving keeps what was added.
                .setOnCancelListener { finish() }
                .show()
            dialog.setCanceledOnTouchOutside(false)
            continuation.invokeOnCancellation { dialog.dismiss() }
        }

    private fun closeDraft() {
        draftSession?.close()
        draftSession = null
    }

    private fun showReceiving(copied: Long, size: Long) {
        if (documentFile != null || isDestroyed) {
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
        binding.statusText.text = getString(R.string.pdf_viewer_error_format, message)
    }

    private fun onViewerGone() {
        pageCount = 0
        isModified = false
        savePurpose = null
        destroyWebView()
        updateBottomBar()
        closeSearch()
        IosMotion.prepareSlide(binding.editLayout, android.view.Gravity.BOTTOM)
        binding.editLayout.isVisible = false
        updateEditBackCallback()
        invalidateOptionsMenu()
        showError(getString(R.string.pdf_viewer_out_of_memory))
    }

    private fun updateBottomBar() {
        val isShown = pageCount > 0
        binding.pageText.text =
            if (isShown) getString(R.string.pdf_viewer_page_format, currentPage, pageCount) else ""
        binding.pageText.isEnabled = isShown
        binding.searchButton.isEnabled = isShown
        binding.editButton.isEnabled = isShown && isEditable
        binding.goBackButton.isVisible = isShown && historyCount > 0
        binding.thumbnailsButton.isEnabled = isShown
        binding.bookmarksButton.isEnabled = isShown
        if (::fullScreen.isInitialized) {
            fullScreen.update(
                pageCount > 0 && !binding.editLayout.isVisible, currentPage.toFloat() / pageCount.coerceAtLeast(1)
            )
        }
    }

    /** What shows before the page is there, which would flash white in the night mode. */
    private fun applyWebViewBackground() {
        if (ViewerWood.active) {
            return
        }
        webView?.setBackgroundColor(if (isNight) 0xFF1C1A18.toInt() else 0xFF6B655D.toInt())
    }

    private fun runInPage(call: String) {
        webView?.evaluateJavascript("window.pdfViewerPage.$call", null)
    }

    // Menu.

    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        ViewerPaging.onKeyEvent(this, event, webView != null) { runInPage("turn($it)") } ||
            super.dispatchKeyEvent(event)

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)

        if (::fullScreen.isInitialized) {
            fullScreen.onWindowFocusChanged(hasFocus)
        }
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        super.onCreateOptionsMenu(menu)

        menuInflater.inflate(R.menu.pdf_viewer, menu)
        me.zhanghai.android.files.viewer.FileInfoMenu.addTo(menu, this) {
            if (::path.isInitialized) path else null
        }
        ViewerPaging.addMenuItem(this, menu)
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        val isShown = pageCount > 0
        menu.findItem(R.id.action_full_screen).isVisible = pageCount > 0 && !binding.editLayout.isVisible
        for (id in intArrayOf(
            R.id.action_search, R.id.action_outline, R.id.action_go_to_page, R.id.action_night,
            R.id.action_fit_width, R.id.action_fit_page, R.id.action_rotate,
            R.id.action_bookmarks, R.id.action_thumbnails, R.id.action_share_screen
        )) {
            menu.findItem(id).isEnabled = isShown
        }
        menu.findItem(R.id.action_go_back).isEnabled = isShown && historyCount > 0
        // Taking the password off for the printing of Android needs Android 15.
        menu.findItem(R.id.action_print).isEnabled = isShown &&
            (!hasPassword || Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM)
        menu.findItem(R.id.action_edit).isEnabled = isShown && isEditable
        menu.findItem(R.id.action_save_as).isEnabled = isShown
        menu.findItem(R.id.action_extract_pages).isEnabled = isShown
        menu.findItem(R.id.action_finger_draws).apply {
            isEnabled = isShown && isEditable
            isChecked = isFingerDrawing
        }
        menu.findItem(R.id.action_night).isChecked = isNight
        menu.findItem(R.id.action_keep_screen_on).isChecked = isKeepingScreenOn
        ViewerWood.addMenuItem(this, menu)
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean =
        when (item.itemId) {
            R.id.action_full_screen -> {
                fullScreen.enter()
                true
            }
            R.id.action_volume_paging, R.id.action_one_hand -> {
                ViewerPaging.toggle(this, item)
                true
            }
            R.id.action_search -> {
                openSearch()
                true
            }
            R.id.action_edit -> {
                openEditing()
                true
            }
            R.id.action_edit_help -> {
                showEditHelp()
                true
            }
            R.id.action_finger_draws -> {
                setFingerDrawing(!isFingerDrawing)
                true
            }
            R.id.action_save_as -> {
                requestSave(SavePurpose.SAVE)
                true
            }
            R.id.action_extract_pages -> {
                choosePagesToExtract()
                true
            }
            R.id.action_go_back -> {
                runInPage("back()")
                true
            }
            R.id.action_bookmarks -> {
                showBookmarks()
                true
            }
            R.id.action_thumbnails -> {
                showThumbnails()
                true
            }
            R.id.action_share_screen -> {
                shareScreen()
                true
            }
            R.id.action_outline -> {
                runInPage("showOutline()")
                true
            }
            R.id.action_go_to_page -> {
                showGoToPage()
                true
            }
            R.id.action_night -> {
                val night = !isNight
                preferences.edit().putBoolean(KEY_NIGHT, night).apply()
                runInPage("night($night)")
                applyWebViewBackground()
                applyChromeNight()
                invalidateOptionsMenu()
                true
            }
            R.id.action_fit_width -> {
                runInPage("fit('page-width')")
                true
            }
            R.id.action_fit_page -> {
                runInPage("fit('page-fit')")
                true
            }
            R.id.action_rotate -> {
                runInPage("rotate()")
                true
            }
            R.id.action_keep_screen_on -> {
                preferences.edit().putBoolean(KEY_KEEP_SCREEN_ON, !isKeepingScreenOn).apply()
                applyKeepScreenOn()
                invalidateOptionsMenu()
                true
            }
            R.id.action_print -> {
                printDocument()
                true
            }
            R.id.action_share -> {
                if (!askToSaveFirst()) {
                    startActivitySafe(
                        path.fileProviderUri.createSendStreamIntent(MimeType.PDF).withChooser()
                    )
                }
                true
            }
            R.id.action_open_with -> {
                if (!askToSaveFirst()) {
                    openWith()
                }
                true
            }
            else -> ViewerWood.onMenuItem(this, item, webView) { applyChromeNight() } ||
                super.onOptionsItemSelected(item)
        }

    private val isNight: Boolean
        get() = preferences.getBoolean(KEY_NIGHT, false)

    private val isKeepingScreenOn: Boolean
        get() = preferences.getBoolean(KEY_KEEP_SCREEN_ON, false)

    /** Whether fingers draw and erase too, rather than only moving the pages. */
    private val isFingerDrawing: Boolean
        get() = preferences.getBoolean(KEY_FINGER_DRAWS, true)

    private val hasSeenPen: Boolean
        get() = preferences.getBoolean(KEY_PEN_SEEN, false)

    private fun setFingerDrawing(isDrawing: Boolean) {
        preferences.edit().putBoolean(KEY_FINGER_DRAWS, isDrawing).apply()
        runInPage("fingerDraws($isDrawing)")
        updateTools()
        invalidateOptionsMenu()
    }

    private fun onPenSeen() {
        if (hasSeenPen) {
            return
        }
        preferences.edit().putBoolean(KEY_PEN_SEEN, true).apply()
        // The first time, unless something else has been chosen before.
        if (!preferences.contains(KEY_FINGER_DRAWS)) {
            setFingerDrawing(false)
            showCenterToast(R.string.pdf_viewer_pen_found, Toast.LENGTH_LONG)
        } else {
            updateTools()
        }
    }

    /** The title bar, search bar and bottom bars go dark together with the page. */
    private fun applyChromeNight() {
        // With the background picture on, the text is light, so the bars around it go dark too.
        ViewerNight.apply(
            this, isNight || ViewerWood.isOn(this),
            binding.appBarLayout,
            binding.statusLayout,
            binding.pageBar,
            binding.editLayout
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

    private fun printDocument() {
        if (isModified) {
            // What has been added is printed too.
            requestSave(SavePurpose.PRINT)
        } else {
            documentFile?.let { printFile(it) }
        }
    }

    private fun printFile(file: File) {
        if (hasPassword) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
                printWithoutPassword(file)
            }
            return
        }
        startPrinting(file, false)
    }

    @RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
    private fun printWithoutPassword(file: File) {
        val password = password ?: return
        lifecycleScope.launch {
            val copy = try {
                withContext(Dispatchers.IO) {
                    PdfPrinter.removePassword(applicationContext, file, password)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e.printStackTrace()
                showCenterToast(e.toString())
                return@launch
            }
            startPrinting(copy, true)
        }
    }

    private fun startPrinting(file: File, isTemporary: Boolean) {
        try {
            PdfPrinter.print(this, title.toString(), file, pageCount, isTemporary)
        } catch (e: Exception) {
            e.printStackTrace()
            showCenterToast(e.toString())
        }
    }

    private fun openWith() {
        val intent = path.fileProviderUri.createViewIntent(MimeType.PDF)
            .apply { extraPath = path }
            .withChooser()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            intent.putExtra(
                Intent.EXTRA_EXCLUDE_COMPONENTS,
                arrayOf(ComponentName(this, PdfViewerActivity::class.java))
            )
        }
        startActivitySafe(intent)
    }

    private fun confirmLink(uri: Uri) {
        ViewerDialogBuilder(this)
            .setTitle(R.string.pdf_viewer_link_title)
            .setMessage(uri.toString())
            .setPositiveButton(R.string.pdf_viewer_link_open) { _, _ ->
                startActivitySafe(uri.createViewIntent())
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** Shares what is on the screen of the document, as a picture. */
    private fun shareScreen() {
        val webView = webView ?: return
        if (pageCount == 0 || webView.width <= 0 || webView.height <= 0) {
            return
        }
        // After the menu has gone from the screen.
        webView.postDelayed({
            if (isDestroyed || isFinishing || this.webView !== webView) {
                return@postDelayed
            }
            val bitmap = Bitmap.createBitmap(webView.width, webView.height, Bitmap.Config.ARGB_8888)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val location = IntArray(2)
                webView.getLocationInWindow(location)
                val area = Rect(
                    location[0], location[1], location[0] + webView.width,
                    location[1] + webView.height
                )
                PixelCopy.request(window, area, bitmap, { result ->
                    if (result == PixelCopy.SUCCESS) {
                        sharePicture(bitmap)
                    } else {
                        showCenterToast(R.string.pdf_viewer_share_screen_failed)
                    }
                }, Handler(Looper.getMainLooper()))
            } else {
                webView.draw(Canvas(bitmap))
                sharePicture(bitmap)
            }
        }, SCREEN_SHARE_DELAY_MILLIS)
    }

    private fun sharePicture(bitmap: Bitmap) {
        val name = path.fileName.toString().substringBeforeLast('.').take(60) +
            "_p$currentPage.png"
        lifecycleScope.launch {
            val file = try {
                withContext(Dispatchers.IO) {
                    val directory = File(applicationContext.cacheDir, "pdf_share")
                    directory.mkdirs()
                    // Those shared before have been read by now.
                    val dayAgo = System.currentTimeMillis() - DateUtils.DAY_IN_MILLIS
                    directory.listFiles()?.filter { it.lastModified() < dayAgo }
                        ?.forEach { it.delete() }
                    File(directory, name).also { file ->
                        file.outputStream().use {
                            if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) {
                                throw IOException("Can't make the picture")
                            }
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e.printStackTrace()
                showCenterToast(e.toString())
                return@launch
            }
            val uri = Paths.get(file.absolutePath).fileProviderUri
            startActivitySafe(uri.createSendStreamIntent("image/png".asMimeType()).withChooser())
        }
    }

    private fun showThumbnails() {
        if (pageCount == 0) {
            return
        }
        hideKeyboard()
        runInPage("thumbnails()")
    }

    // Bookmarks: pages with a name, kept for each document.

    private val bookmarkPreferences
        get() = getSharedPreferences("pdf_bookmarks", MODE_PRIVATE)

    private fun loadBookmarks(): List<Pair<Int, String>> {
        val json = bookmarkPreferences.getString(positionKey, null) ?: return emptyList()
        return try {
            val array = JSONArray(json)
            (0 until array.length()).map {
                val item = array.getJSONObject(it)
                item.getInt("p") to item.getString("n")
            }
        } catch (e: JSONException) {
            e.printStackTrace()
            emptyList()
        }
    }

    private fun saveBookmarks(bookmarks: List<Pair<Int, String>>) {
        val array = JSONArray()
        for ((page, name) in bookmarks.sortedBy { it.first }) {
            array.put(JSONObject().put("p", page).put("n", name))
        }
        val editor = bookmarkPreferences.edit()
        if (bookmarks.isEmpty()) {
            editor.remove(positionKey)
        } else {
            editor.putString(positionKey, array.toString())
        }
        editor.apply()
    }

    private fun showBookmarks() {
        if (pageCount == 0) {
            return
        }
        val bookmarks = loadBookmarks()
        val builder = ViewerDialogBuilder(this)
            .setTitle(R.string.pdf_viewer_bookmarks)
            .setPositiveButton(R.string.pdf_viewer_bookmark_add) { _, _ -> addBookmark() }
            .setNegativeButton(android.R.string.cancel, null)
        if (bookmarks.isEmpty()) {
            builder.setMessage(R.string.pdf_viewer_bookmarks_empty)
        } else {
            val titles = Array<CharSequence>(bookmarks.size) {
                val (page, name) = bookmarks[it]
                getString(R.string.pdf_viewer_bookmark_item_format, name, page)
            }
            builder.setItems(titles) { _, which ->
                runInPage("goToPage(${bookmarks[which].first})")
            }
                .setNeutralButton(R.string.pdf_viewer_bookmark_delete) { _, _ ->
                    deleteBookmarks(bookmarks, titles)
                }
        }
        builder.show()
    }

    private fun addBookmark() {
        val page = currentPage
        val name = loadBookmarks().find { it.first == page }?.second
            ?: getString(R.string.pdf_viewer_bookmark_default_format, page)
        val (edit, container) = createDialogEdit(R.string.pdf_viewer_bookmark_name, name)
        ViewerDialogBuilder(this)
            .setTitle(R.string.pdf_viewer_bookmark_add)
            .setView(container)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val newName = edit.text.toString().trim().ifEmpty { name }
                saveBookmarks(loadBookmarks().filter { it.first != page } + (page to newName))
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
            .window!!.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        edit.requestFocus()
    }

    private fun deleteBookmarks(
        bookmarks: List<Pair<Int, String>>,
        titles: Array<CharSequence>
    ) {
        val checked = BooleanArray(bookmarks.size)
        ViewerDialogBuilder(this)
            .setTitle(R.string.pdf_viewer_bookmark_delete)
            .setMultiChoiceItems(titles, checked) { _, which, isChecked ->
                checked[which] = isChecked
            }
            .setPositiveButton(R.string.pdf_viewer_bookmark_delete) { _, _ ->
                saveBookmarks(bookmarks.filterIndexed { index, _ -> !checked[index] })
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showGoToPage() {
        if (pageCount == 0) {
            return
        }
        val (edit, container) = createDialogEdit(R.string.pdf_viewer_page_number, "", true)
        ViewerDialogBuilder(this)
            .setTitle(getString(R.string.pdf_viewer_go_to_page_format, pageCount))
            .setView(container)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val page = edit.text.toString().toIntOrNull() ?: return@setPositiveButton
                runInPage("goToPage(${page.coerceIn(1, pageCount)})")
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
            .window!!.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        edit.requestFocus()
    }

    private fun choosePagesToExtract() {
        if (pageCount == 0 || savePurpose != null) {
            return
        }
        if (!isExtractable) {
            showCenterToast(R.string.pdf_viewer_not_extractable, Toast.LENGTH_LONG)
            return
        }
        val content = PdfExtractDialogBinding.inflate(layoutInflater)
        val edit = content.pagesEdit
        edit.setText(currentPage.toString())
        edit.selectAll()
        // After the selected number rather than instead of it.
        fun type(text: String) {
            val position = edit.selectionEnd.coerceAtLeast(0)
            edit.text.insert(position, text)
            edit.setSelection((position + text.length).coerceAtMost(edit.length()))
        }
        content.dashButton.setOnClickListener { type("-") }
        content.commaButton.setOnClickListener { type(",") }
        val dialog = ViewerDialogBuilder(this)
            .setTitle(R.string.pdf_viewer_extract)
            .setMessage(getString(R.string.pdf_viewer_extract_message_format, pageCount))
            .setView(content.root)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                PdfPageRanges.parse(edit.text.toString(), pageCount)?.let { requestExtract(it) }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        val button = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        fun update() {
            val pages = PdfPageRanges.parse(edit.text.toString(), pageCount)
            button.isEnabled = pages != null
            button.text = if (pages != null) {
                getString(R.string.pdf_viewer_extract_count_format, pages.count)
            } else {
                getString(R.string.pdf_viewer_extract_invalid)
            }
        }
        edit.doAfterTextChanged { update() }
        update()
        dialog.window!!.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        edit.requestFocus()
    }

    private fun requestExtract(pages: PdfPageRanges) {
        if (pageCount == 0 || savePurpose != null) {
            return
        }
        extractedPages = pages
        savePurpose = SavePurpose.EXTRACT
        hideKeyboard()
        showStatus(getString(R.string.pdf_viewer_extracting), -1)
        runInPage("extract(${pages.toJson()})")
    }

    private fun showOutline(json: String) {
        val entries = JSONArray(json)
        if (entries.length() == 0) {
            showCenterToast(R.string.pdf_viewer_no_outline)
            return
        }
        val titles = Array<CharSequence>(entries.length()) {
            val entry = entries.getJSONObject(it)
            "\u3000".repeat(entry.getInt("level").coerceAtMost(6)) + entry.getString("title")
        }
        ViewerDialogBuilder(this)
            .setTitle(R.string.pdf_viewer_outline)
            .setItems(titles) { _, which -> runInPage("goToOutline($which)") }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun askPassword(isWrong: Boolean) {
        hasPassword = true
        val (edit, container) = createDialogEdit(R.string.pdf_viewer_password)
        edit.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        val dialog = ViewerDialogBuilder(this)
            .setTitle(
                if (isWrong) {
                    R.string.pdf_viewer_password_wrong
                } else {
                    R.string.pdf_viewer_password_needed
                }
            )
            .setView(container)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val value = edit.text.toString()
                password = value
                runInPage("password(${JSONObject.quote(value)})")
            }
            .setNegativeButton(android.R.string.cancel) { _, _ -> finish() }
            .setOnCancelListener { finish() }
            .show()
        dialog.setCanceledOnTouchOutside(false)
        dialog.window!!.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        edit.requestFocus()
    }

    // Editing and saving.

    override fun onSupportNavigateUp(): Boolean {
        // Leaving asks about changes in the same way as the back key.
        onBackPressedDispatcher.onBackPressed()
        return true
    }

    private fun setUpEditing() {
        binding.editButton.setOnClickListener {
            if (binding.editLayout.isVisible) {
                closeEditing()
            } else {
                openEditing()
            }
        }
        binding.selectToolButton.setOnClickListener { runInPage("tool('none')") }
        binding.highlightToolButton.setOnClickListener {
            // Marks the selected text, or else lets marks be tapped and changed.
            runInPage("highlight()")
        }
        binding.inkToolButton.setOnClickListener { runInPage("tool('ink')") }
        binding.eraserToolButton.setOnClickListener { runInPage("tool('eraser')") }
        binding.textToolButton.setOnClickListener { runInPage("tool('text')") }
        binding.fingerDrawsCheck.setOnClickListener {
            setFingerDrawing(binding.fingerDrawsCheck.isChecked)
        }
        binding.closeEditButton.setOnClickListener { closeEditing() }
        binding.colorButton.setOnClickListener { chooseColor() }
        binding.sizeButton.setOnClickListener { chooseSize() }
        binding.undoButton.setOnClickListener { runInPage("undo()") }
        binding.redoButton.setOnClickListener { runInPage("redo()") }
        binding.removeButton.setOnClickListener { runInPage("remove()") }
        binding.saveButton.setOnClickListener { chooseHowToSave(false) }
        updateTools()
    }

    private fun openEditing() {
        if (pageCount == 0) {
            return
        }
        if (!isEditable) {
            showCenterToast(R.string.pdf_viewer_not_editable)
            return
        }
        closeSearch()
        IosMotion.prepareSlide(binding.editLayout, android.view.Gravity.BOTTOM)
        binding.editLayout.isVisible = true
        updateEditBackCallback()
    }

    private fun closeEditing() {
        if (!binding.editLayout.isVisible) {
            return
        }
        runInPage("tool('none')")
        hideKeyboard()
        IosMotion.prepareSlide(binding.editLayout, android.view.Gravity.BOTTOM)
        binding.editLayout.isVisible = false
        updateEditBackCallback()
    }

    private fun updateEditBackCallback() {
        editBackCallback.isEnabled = binding.editLayout.isVisible || isModified
        showModifiedMark(isModified)
        binding.saveButton.showModifiedColor(isModified)
    }

    private fun showTool(tool: PdfEditTool) {
        this.tool = tool
        updateTools()
    }

    /** How the tools are used, shown when asked for rather than over what is being edited. */
    private fun showEditHelp() {
        val message = listOf(
            PdfEditTool.HIGHLIGHT to R.string.pdf_viewer_tool_highlight,
            PdfEditTool.INK to R.string.pdf_viewer_tool_ink,
            PdfEditTool.ERASER to R.string.pdf_viewer_tool_eraser,
            PdfEditTool.TEXT to R.string.pdf_viewer_tool_text
        ).joinToString("\n\n") { (tool, titleRes) ->
            "■ ${getString(titleRes)}\n${getString(tool.hintRes)}"
        }
        ViewerDialogBuilder(this)
            .setTitle(R.string.pdf_viewer_edit_help)
            .setMessage(message)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun updateTools() {
        binding.selectToolButton.isSelected = tool == PdfEditTool.SELECT
        binding.highlightToolButton.isSelected = tool == PdfEditTool.HIGHLIGHT
        binding.inkToolButton.isSelected = tool == PdfEditTool.INK
        binding.eraserToolButton.isSelected = tool == PdfEditTool.ERASER
        binding.textToolButton.isSelected = tool == PdfEditTool.TEXT
        binding.colorButton.isEnabled = tool != PdfEditTool.ERASER
        binding.sizeButton.isEnabled = tool.size != null
        binding.fingerDrawsCheck.isVisible = (hasSeenPen || !isFingerDrawing) &&
            (tool == PdfEditTool.HIGHLIGHT || tool == PdfEditTool.INK ||
                tool == PdfEditTool.ERASER)
        binding.fingerDrawsCheck.isChecked = isFingerDrawing
    }

    private fun sendParameters() {
        for (tool in PdfEditTool.entries) {
            for (parameter in listOfNotNull(tool.color, tool.size)) {
                runInPage(parameter.call(parameter.load(preferences)))
            }
        }
    }

    private fun chooseColor() {
        // Without a tool, the color of highlighting selected text.
        val colored = if (tool == PdfEditTool.SELECT) PdfEditTool.HIGHLIGHT else tool
        val parameter = colored.color ?: return
        choose(R.string.pdf_viewer_color, parameter)
    }

    private fun chooseSize() {
        val parameter = tool.size ?: return
        choose(R.string.pdf_viewer_size, parameter)
    }

    private fun choose(titleRes: Int, parameter: PdfEditParameter) {
        val value = parameter.load(preferences)
        val titles = parameter.choices.map { getString(it.titleRes) }.toTypedArray<CharSequence>()
        ViewerDialogBuilder(this)
            .setTitle(titleRes)
            .setSingleChoiceItems(
                titles, parameter.choices.indexOfFirst { it.value == value }
            ) { dialog, which ->
                val newValue = parameter.choices[which].value
                parameter.save(preferences, newValue)
                runInPage(parameter.call(newValue))
                dialog.dismiss()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** Returns whether there are changes, which only a saved document would contain. */
    private fun askToSaveFirst(): Boolean {
        if (isModified) {
            showCenterToast(R.string.pdf_viewer_save_first, Toast.LENGTH_LONG)
        }
        return isModified
    }

    private fun confirmClose() {
        ViewerDialogBuilder(this)
            .setMessage(R.string.pdf_viewer_unsaved)
            .setPositiveButton(R.string.pdf_viewer_save) { _, _ -> chooseHowToSave(true) }
            .setNegativeButton(R.string.pdf_viewer_discard) { _, _ ->
                closeDraft()
                finish()
            }
            .setNeutralButton(android.R.string.cancel, null)
            .show()
    }

    /**
     * Whether the document that is shown can be written over. One that another app has handed over
     * or that is inside an archive can't.
     */
    private val canOverwrite: Boolean
        get() = when {
            path.isLinuxPath -> path.toFile().let {
                it.canWrite() && it.parentFile?.canWrite() == true
            }
            else -> path.isFtpPath || path.isSftpPath || path.isSmbPath || path.isWebDavPath ||
                path.isDocumentPath || path.isDropboxPath || path.isGoogleDrivePath
        }

    private fun chooseHowToSave(isClosing: Boolean) {
        if (pageCount == 0 || savePurpose != null) {
            return
        }
        val saveAs = if (isClosing) SavePurpose.SAVE_AND_CLOSE else SavePurpose.SAVE
        if (!canOverwrite) {
            requestSave(saveAs)
            return
        }
        ViewerDialogBuilder(this)
            .setTitle(R.string.pdf_viewer_save)
            .setMessage(getString(R.string.pdf_viewer_how_to_save_format, title))
            .setPositiveButton(R.string.pdf_viewer_overwrite) { _, _ ->
                requestSave(
                    if (isClosing) SavePurpose.OVERWRITE_AND_CLOSE else SavePurpose.OVERWRITE
                )
            }
            .setNegativeButton(R.string.pdf_viewer_save_new) { _, _ -> requestSave(saveAs) }
            .setNeutralButton(android.R.string.cancel, null)
            .show()
    }

    /** Asks the page for the document with everything that has been added. */
    private fun requestSave(purpose: SavePurpose) {
        if (pageCount == 0 || savePurpose != null) {
            return
        }
        savePurpose = purpose
        extractedPages = null
        hideKeyboard()
        showStatus(getString(R.string.pdf_viewer_preparing), -1)
        runInPage("save()")
    }

    private fun onDocumentCollected(file: File) {
        val purpose = savePurpose
        savePurpose = null
        binding.statusLayout.isVisible = false
        when (purpose) {
            SavePurpose.PRINT -> printFile(file)
            SavePurpose.SAVE, SavePurpose.SAVE_AND_CLOSE -> {
                pendingFile = file
                isClosingAfterSave = purpose == SavePurpose.SAVE_AND_CLOSE
                chooseSavePlace()
            }
            SavePurpose.OVERWRITE, SavePurpose.OVERWRITE_AND_CLOSE -> {
                pendingFile = file
                isClosingAfterSave = purpose == SavePurpose.OVERWRITE_AND_CLOSE
                writeDocument(path, file)
            }
            SavePurpose.EXTRACT -> {
                pendingFile = file
                isClosingAfterSave = false
                chooseSavePlace()
            }
            null -> file.delete()
        }
    }

    private fun onCollectingFailed(message: String) {
        savePurpose = null
        binding.statusLayout.isVisible = false
        ViewerDialogBuilder(this)
            .setTitle(R.string.pdf_viewer_save_failed)
            .setMessage(message)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun chooseSavePlace() {
        val name = originalPath.fileName?.toString() ?: "document.pdf"
        val base = if (name.endsWith(".pdf", true)) name.dropLast(4) else name
        val pages = extractedPages
        val newName = if (pages != null) {
            "${base}_${pages.label}.pdf"
        } else {
            val suffix = getString(R.string.pdf_viewer_edited_suffix)
            (if (base.endsWith(suffix)) base else base + suffix) + ".pdf"
        }
        // Next to the original if that is on the phone and can be written to.
        val parent = originalPath.parent
        val directory = if (parent != null && originalPath.isLinuxPath &&
            parent.toFile().canWrite()) {
            parent
        } else {
            Paths.get(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                    .path
            )
        }
        createFileLauncher.launch(Triple(MimeType.PDF, newName, directory))
    }

    private fun onSavePlaceChosen(target: Path?) {
        val file = pendingFile ?: return
        if (target == null) {
            pendingFile = null
            extractedPages = null
            isClosingAfterSave = false
            file.delete()
            return
        }
        // Some of the pages must not take the place of a whole document that is in use.
        if (extractedPages != null && (target == originalPath || target == path)) {
            showCenterToast(R.string.pdf_viewer_keep_original, Toast.LENGTH_LONG)
            chooseSavePlace()
            return
        }
        writeDocument(target, file)
    }

    /** Writes the collected document, which takes the place of a file only once it is complete. */
    private fun writeDocument(target: Path, file: File) {
        val lockedKeys = RemoteGuard.getLockedKeys(listOf(target))
        if (lockedKeys.isNotEmpty()) {
            RemoteUnlock.run(this, this, lockedKeys) { writeDocument(target, file) }
            return
        }
        // Saving goes on even if the screen goes off now.
        val grant = RemoteGuard.currentGrant()
        runCancellable(R.string.pdf_viewer_saving, { checkCancelled ->
            RemoteGuard.withGrant(grant) {
                writeImageSafely(target, target.exists(), false) { output ->
                    file.inputStream().use { input ->
                        val buffer = ByteArray(256 * 1024)
                        while (true) {
                            checkCancelled()
                            val count = input.read(buffer)
                            if (count < 0) {
                                break
                            }
                            output.write(buffer, 0, count)
                        }
                    }
                }
            }
        }) { onSaved(target, file) }
    }

    private fun onSaved(target: Path, file: File) {
        pendingFile = null
        val pages = extractedPages
        if (pages != null) {
            extractedPages = null
            file.delete()
            showExtracted(target, pages)
            return
        }
        // What had been added is now in the saved document.
        if (draftSession == null) {
            draftStore.delete(positionKey)
        }
        closeDraft()
        // From now on the saved document is the one that is printed and shared.
        path = target
        documentFile = file
        title = target.fileName?.toString() ?: target.toString()
        isModified = false
        updateEditBackCallback()
        showCenterToast(getString(R.string.pdf_viewer_saved_format, title), Toast.LENGTH_LONG)
        if (isClosingAfterSave) {
            finish()
            return
        }
        // What is added from now on follows the saved document.
        val session = PdfDraftSession(
            draftStore, positionKey, file, ByteArray(0), 0,
            File(applicationContext.cacheDir, "pdf")
        )
        webView?.evaluateJavascript("window.pdfViewerPage.saved()") { draftSession = session }
    }

    /** The document stays open; the new one of some of its pages can be opened over it. */
    private fun showExtracted(target: Path, pages: PdfPageRanges) {
        val name = target.fileName?.toString() ?: target.toString()
        ViewerDialogBuilder(this)
            .setMessage(getString(R.string.pdf_viewer_extracted_format, pages.count, name))
            .setPositiveButton(R.string.pdf_viewer_extract_open) { _, _ ->
                startActivitySafe(
                    Intent(this, PdfViewerActivity::class.java).apply { extraPath = target }
                )
            }
            .setNegativeButton(R.string.pdf_viewer_extract_stay, null)
            .show()
    }

    // Searching.

    private fun setUpSearch() {
        binding.searchEdit.doAfterTextChanged { find() }
        binding.searchEdit.setOnEditorActionListener { _, actionId, event ->
            // A key of a keyboard arrives twice, when pressed and when released.
            val isEnter = event != null && event.keyCode == KeyEvent.KEYCODE_ENTER
            if (actionId == EditorInfo.IME_ACTION_SEARCH || isEnter) {
                if (event == null || event.action == KeyEvent.ACTION_DOWN) {
                    findAgain(false)
                    hideKeyboard()
                }
                true
            } else {
                false
            }
        }
        binding.caseCheck.setOnCheckedChangeListener { _, _ -> find() }
        binding.previousButton.setOnClickListener {
            findAgain(true)
            hideKeyboard()
        }
        binding.nextButton.setOnClickListener {
            findAgain(false)
            hideKeyboard()
        }
        binding.closeButton.setOnClickListener { closeSearch() }
    }

    private fun openSearch() {
        if (pageCount == 0) {
            return
        }
        closeEditing()
        IosMotion.prepareSlide(binding.searchLayout, android.view.Gravity.TOP)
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
        hideKeyboard()
        IosMotion.prepareSlide(binding.searchLayout, android.view.Gravity.TOP)
        binding.searchLayout.isVisible = false
        searchBackCallback.isEnabled = false
        query = ""
        binding.countText.text = ""
        runInPage("closeFind()")
    }

    private fun find() {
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
        if (query.isNotEmpty()) {
            runInPage("findAgain($isPrevious)")
        }
    }

    private fun showMatches(current: Int, total: Int, isPending: Boolean, isNotFound: Boolean) {
        binding.countText.text = when {
            query.isEmpty() -> ""
            isPending -> getString(R.string.pdf_viewer_searching_format, current, total)
            isNotFound && total == 0 -> getString(R.string.pdf_viewer_not_found)
            else -> getString(R.string.pdf_viewer_matches_format, current, total)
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
        fun isOneHand(): Boolean = ViewerPaging.isOneHand(this@PdfViewerActivity)

        @JavascriptInterface
        fun onReady() {
            postFromPage {}
        }

        @JavascriptInterface
        fun onPasswordNeeded(isWrong: Boolean) {
            postFromPage { askPassword(isWrong) }
        }

        @JavascriptInterface
        fun onLoadProgress(percent: Int) {
            postFromPage {
                if (pageCount == 0) {
                    showStatus(getString(R.string.pdf_viewer_opening), percent)
                }
            }
        }

        @JavascriptInterface
        fun onError(message: String) {
            postFromPage { showError(message) }
        }

        @JavascriptInterface
        fun onLoaded(count: Int) {
            postFromPage {
                pageCount = count
                currentPage = currentPage.coerceIn(1, count.coerceAtLeast(1))
                // The opening screen goes when the first page has been drawn; if that is not
                // reported, it goes after a while.
                binding.statusLayout.postDelayed({
                    if (pageCount > 0 && binding.statusLayout.isVisible) {
                        IosMotion.prepareFade(binding.statusLayout)
                        binding.statusLayout.isVisible = false
                    }
                }, 3000)
                updateBottomBar()
                invalidateOptionsMenu()
                runInPage("fingerDraws($isFingerDrawing)")
                sendParameters()
            }
        }

        @JavascriptInterface
        fun onFirstPaint() {
            postFromPage {
                if (pageCount > 0 && binding.statusLayout.isVisible) {
                    IosMotion.prepareFade(binding.statusLayout)
                    binding.statusLayout.isVisible = false
                }
            }
        }

        @JavascriptInterface
        fun onHistory(count: Int) {
            postFromPage {
                historyCount = count
                updateBottomBar()
                invalidateOptionsMenu()
            }
        }

        @JavascriptInterface
        fun onThumbnails(isOpen: Boolean) {
            postFromPage { thumbnailsBackCallback.isEnabled = isOpen }
        }

        @JavascriptInterface
        fun onEditable(canEdit: Boolean) {
            postFromPage { isEditable = canEdit }
        }

        @JavascriptInterface
        fun onExtractable(canExtract: Boolean) {
            postFromPage { isExtractable = canExtract }
        }

        @JavascriptInterface
        fun onModified() {
            postFromPage {
                isModified = true
                updateEditBackCallback()
            }
        }

        @JavascriptInterface
        fun onTool(name: String) {
            postFromPage {
                PdfEditTool.entries.find { it.pageName == name }?.let { showTool(it) }
            }
        }

        // The pieces of a document are written right here, on the thread of the web view.

        @JavascriptInterface
        fun onSaveStart() {
            saveReceiver.start()
        }

        @JavascriptInterface
        fun onSaveChunk(base64: String) {
            saveReceiver.add(base64)
        }

        @JavascriptInterface
        fun onSaveEnd(length: Int) {
            try {
                val file = saveReceiver.finish(length)
                postFromPage { onDocumentCollected(file) }
            } catch (e: Exception) {
                e.printStackTrace()
                postFromPage { onCollectingFailed(e.toString()) }
            }
        }

        @JavascriptInterface
        fun onSaveFailed(message: String) {
            saveReceiver.discard()
            postFromPage { onCollectingFailed(message) }
        }

        @JavascriptInterface
        fun onPen() {
            postFromPage { onPenSeen() }
        }

        // A draft is written on the thread of the web view as well. A session that is closed in
        // the meantime ignores the rest.

        private var receivingDraft: PdfDraftSession? = null

        @JavascriptInterface
        fun onDraftStart() {
            receivingDraft = draftSession
            receivingDraft?.start()
        }

        @JavascriptInterface
        fun onDraftChunk(base64: String) {
            receivingDraft?.add(Base64.decode(base64, Base64.DEFAULT))
        }

        @JavascriptInterface
        fun onDraftEnd(shownLength: Int, length: Int) {
            receivingDraft?.finish(shownLength.toLong(), length.toLong())
            receivingDraft = null
        }

        @JavascriptInterface
        fun onDraftEmpty() {
            draftSession?.clear()
        }

        @JavascriptInterface
        fun onDraftUnsupported() {
            postFromPage { showCenterToast(R.string.pdf_viewer_draft_unsupported, Toast.LENGTH_LONG) }
        }

        @JavascriptInterface
        fun onPage(page: Int) {
            postFromPage {
                // The first page is reported before the remembered one has been restored.
                if (pageCount > 0) {
                    currentPage = page
                    updateBottomBar()
                }
            }
        }

        @JavascriptInterface
        fun onView(page: Int, scale: Double, left: Double, top: Double) {
            postFromPage {
                if (pageCount > 0 &&
                    me.zhanghai.android.files.viewer.ReadingHistory.mayRemember(
                        this@PdfViewerActivity, path
                    )
                ) {
                    positionStore.saveView(positionKey, PdfPositionStore.View(page, scale.toFloat(), left.toFloat(), top.toFloat()))
                }
            }
        }

        @JavascriptInterface
        fun onFind(current: Int, total: Int, isPending: Boolean, isNotFound: Boolean) {
            postFromPage { showMatches(current, total, isPending, isNotFound) }
        }

        @JavascriptInterface
        fun onOutline(json: String) {
            postFromPage { showOutline(json) }
        }
    }

    private enum class SavePurpose {
        SAVE,
        SAVE_AND_CLOSE,
        OVERWRITE,
        OVERWRITE_AND_CLOSE,
        PRINT,
        EXTRACT
    }

    companion object {
        private const val STATE_PAGE = "page"
        private const val STATE_PATH = "path"
        private const val STATE_PENDING_FILE = "pending_file"
        private const val STATE_CLOSING = "closing"
        private const val STATE_EXTRACTED = "extracted"
        private const val KEY_NIGHT = "night"
        private const val KEY_FINGER_DRAWS = "finger_draws"
        private const val KEY_PEN_SEEN = "pen_seen"
        private const val DRAFT_DIRECTORY = "pdf_drafts"
        private const val KEY_KEEP_SCREEN_ON = "keep_screen_on"
        private const val PAGE_TIMEOUT_MILLIS = 20_000L
        private const val SCREEN_SHARE_DELAY_MILLIS = 300L
    }
}
