package me.zhanghai.android.files.viewer.hwp

import me.zhanghai.android.files.viewer.ViewerFullScreen
import me.zhanghai.android.files.viewer.ViewerPaging
import me.zhanghai.android.files.viewer.showModifiedColor
import me.zhanghai.android.files.viewer.showModifiedMark
import me.zhanghai.android.files.viewer.ViewerDialogBuilder
import me.zhanghai.android.files.viewer.ViewerLoading
import me.zhanghai.android.files.viewer.ViewerWood
import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintManager
import android.text.InputType
import android.text.format.Formatter
import android.util.Base64
import android.view.KeyEvent
import android.view.Menu
import android.view.MenuItem
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import java.io.File
import java.io.IOException
import java.net.URI
import java8.nio.file.Path
import java8.nio.file.Paths
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.databinding.HwpViewerActivityBinding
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
import me.zhanghai.android.files.viewer.pdf.PdfPositionStore
import me.zhanghai.android.files.viewer.pdf.PdfSaveReceiver
import me.zhanghai.android.files.viewer.pdf.PdfSource
import me.zhanghai.android.files.viewer.pdf.PdfWebClient
import org.json.JSONObject

/**
 * Shows an HWP or HWPX document, with searching and printing. Text can be typed right into its
 * lines and table cells, and saved. The pages are laid out and drawn by rhwp in a web view, see
 * assets/hwpviewer.
 */
class HwpViewerActivity : AppActivity() {
    private lateinit var binding: HwpViewerActivityBinding

    private lateinit var path: Path

    private lateinit var client: PdfWebClient

    private var webView: WebView? = null

    private var documentFile: File? = null

    /** 0 until the document is shown. */
    private var pageCount = 0

    private var currentPage = 1
    private lateinit var fullScreen: ViewerFullScreen

    private var hasPageAnswered = false

    private var query = ""

    /** Whether the pages are being made ready for printing, or are being printed. */
    private var isPreparingPrint = false

    private var isPrinting = false

    /** Whether a tap on a page puts a cursor there. */
    private var isEditing = false

    private var canUndo = false

    /** The stamp or signature that is being moved to its place, or null. */
    private var placingStamp: HwpStampKind? = null

    /** What a photo is being chosen for. */
    private var photoKind: HwpStampKind? = null

    /** Whether something has been put in that hasn't been saved. */
    private var isModified = false

    /** Whether the page is being asked for the document, to save it. */
    private var isSaving = false

    private var isOverwriting = false

    private var isClosingAfterSave = false

    /** The document with what has been put in, while it is being saved. */
    private var pendingFile: File? = null

    /** Which state of the page [pendingFile] holds. */
    private var pendingRevision = 0

    /** Whether the page doesn't hold [pendingFile], because the screen has been made anew. */
    private var isPendingFileRestored = false

    /** The document that has been opened. */
    private lateinit var originalPath: Path

    private val saveReceiver by lazy { PdfSaveReceiver(applicationContext.cacheDir) }

    private val createFileLauncher =
        registerForActivityResult(FileListActivity.CreateFileContract(), ::onSavePlaceChosen)

    private val choosePhotoLauncher =
        registerForActivityResult(FileListActivity.OpenFileUriContract(), ::onStampPhotoChosen)

    private val preferences
        get() = getSharedPreferences("hwp_viewer", MODE_PRIVATE)

    private val positionStore by lazy { PdfPositionStore(this) }

    private val positionKey: String
        get() = path.toUri().toString()

    private val editBackCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            if (placingStamp != null) {
                cancelStamp()
            } else if (isEditing) {
                stopEditing()
            } else {
                confirmClose()
            }
        }
    }

    private val searchBackCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            closeSearch()
        }
    }

    private val printBackCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            cancelPrint()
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
        // Another document after what has been put in was saved.
        path = savedInstanceState?.getString(STATE_PATH)?.let { Paths.get(URI.create(it)) }
            ?: intentPath
        pendingFile = savedInstanceState?.getString(STATE_PENDING_FILE)?.let { File(it) }
        isPendingFileRestored = pendingFile != null
        isClosingAfterSave = savedInstanceState?.getBoolean(STATE_CLOSING) == true
        if (savedInstanceState?.getBoolean(STATE_MODIFIED) == true && pendingFile == null) {
            showCenterToast(R.string.hwp_viewer_lost, Toast.LENGTH_LONG)
        }
        photoKind = savedInstanceState?.getString(STATE_PHOTO_KIND)?.let { HwpStampKind.valueOf(it) }
        title = path.fileName?.toString() ?: path.toString()
        binding = HwpViewerActivityBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setSupportActionBar(binding.toolbar)
        // The name of the file is not shown, so that someone nearby does not read it.
        supportActionBar!!.setDisplayShowTitleEnabled(false)
        applyChromeNight()
        supportActionBar!!.setDisplayHomeAsUpEnabled(true)
        // The last one added comes first.
        onBackPressedDispatcher.addCallback(this, editBackCallback)
        onBackPressedDispatcher.addCallback(this, searchBackCallback)
        onBackPressedDispatcher.addCallback(this, printBackCallback)
        fullScreen = ViewerFullScreen(
            this, "hwp_full_screen", listOf(binding.toolbar, binding.pageBar)
        )
        currentPage = savedInstanceState?.getInt(STATE_PAGE) ?: positionStore.load(positionKey)
        applyKeepScreenOn()
        setUpSearch()
        binding.pageText.setOnClickListener { showGoToPage() }
        binding.searchButton.setOnClickListener { openSearch() }
        binding.editButton.setOnClickListener { startEditing() }
        binding.undoButton.setOnClickListener { runInPage("undo()") }
        binding.saveButton.setOnClickListener { chooseHowToSave(false) }
        binding.doneButton.setOnClickListener { stopEditing() }
        addHwpInsertButtons(
            binding.insertRow, { runInPage("type(${JSONObject.quote(it)})") },
            { runInPage("fillBox()") }, { runInPage("sealMark(${JSONObject.quote(it)})") },
            ::showStamps
        )
        binding.smallerButton.setOnClickListener { runInPage("stampSize(${1 / STAMP_STEP})") }
        binding.largerButton.setOnClickListener { runInPage("stampSize($STAMP_STEP)") }
        binding.placeButton.setOnClickListener { runInPage("placeStamp()") }
        binding.cancelStampButton.setOnClickListener { cancelStamp() }
        updateEditing()
        updateBottomBar()
        client = PdfWebClient(applicationContext, {}, ::onViewerGone, "hwpviewer")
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
        outState.putBoolean(STATE_MODIFIED, isModified)
        outState.putString(STATE_PHOTO_KIND, photoKind?.name)
    }

    override fun onPause() {
        super.onPause()

        if (pageCount > 0) {
            if (me.zhanghai.android.files.viewer.ReadingHistory.mayRemember(this, path)) {
                positionStore.save(positionKey, currentPage)
            }
            me.zhanghai.android.files.viewer.ReadingHistory.record(
                this, path, currentPage.toFloat() / pageCount, currentPage, pageCount
            )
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
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
            // Pages are pictures; large letters of the phone must not change what is measured.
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
            documentFile = file
            client.document = file
            showStatus(getString(R.string.pdf_viewer_opening), -1)
            webView?.loadUrl(
                PdfWebClient.pageUrl(currentPage, isNight) + "&trim=" + if (isTrimmed) 1 else 0
            )
            delay(PAGE_TIMEOUT_MILLIS)
            if (!hasPageAnswered && webView != null) {
                showError(getString(R.string.pdf_viewer_old_web_view))
            }
        }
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
        isPreparingPrint = false
        isPrinting = false
        printBackCallback.isEnabled = false
        isEditing = false
        isSaving = false
        isModified = false
        canUndo = false
        saveReceiver.discard()
        destroyWebView()
        updateEditing()
        updateBottomBar()
        closeSearch()
        invalidateOptionsMenu()
        showError(getString(R.string.pdf_viewer_out_of_memory))
    }

    private fun updateBottomBar() {
        val isShown = pageCount > 0
        binding.pageText.text =
            if (isShown) getString(R.string.pdf_viewer_page_format, currentPage, pageCount) else ""
        binding.pageText.isEnabled = isShown
        binding.searchButton.isEnabled = isShown
        binding.editButton.isEnabled = isShown && !isEditing
        if (::fullScreen.isInitialized) {
            fullScreen.update(
                pageCount > 0 && !isEditing, currentPage.toFloat() / pageCount.coerceAtLeast(1)
            )
        }
    }

    private fun runInPage(call: String) {
        webView?.evaluateJavascript("window.hwpViewerPage.$call", null)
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

        menuInflater.inflate(R.menu.hwp_viewer, menu)
        me.zhanghai.android.files.viewer.FileInfoMenu.addTo(menu, this) {
            if (::path.isInitialized) path else null
        }
        ViewerPaging.addMenuItem(this, menu)
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        val isShown = pageCount > 0
        menu.findItem(R.id.action_full_screen).isVisible = pageCount > 0 && !isEditing
        menu.findItem(R.id.action_edit).isEnabled = isShown && !isEditing
        for (id in intArrayOf(
            R.id.action_search, R.id.action_go_to_page, R.id.action_trim, R.id.action_night
        )) {
            menu.findItem(id).isEnabled = isShown
        }
        menu.findItem(R.id.action_print).isEnabled = isShown && !isPreparingPrint && !isPrinting
        menu.findItem(R.id.action_trim).isChecked = isTrimmed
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
            R.id.action_edit -> {
                startEditing()
                true
            }
            R.id.action_search -> {
                openSearch()
                true
            }
            R.id.action_go_to_page -> {
                showGoToPage()
                true
            }
            R.id.action_trim -> {
                val trimmed = !isTrimmed
                preferences.edit().putBoolean(KEY_TRIM, trimmed).apply()
                runInPage("trim($trimmed)")
                invalidateOptionsMenu()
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
            R.id.action_print -> {
                preparePrint()
                true
            }
            R.id.action_share -> {
                if (!askToSaveFirst()) {
                    startActivitySafe(
                        path.fileProviderUri.createSendStreamIntent(mimeType).withChooser()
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

    // Putting text in. The page finds what has been tapped, the app lets its text be changed.

    private fun startEditing() {
        if (pageCount == 0 || isEditing) {
            return
        }
        closeSearch()
        runInPage("startEditing()")
    }

    private fun stopEditing() {
        isEditing = false
        placingStamp = null
        runInPage("stopEditing()")
        hideKeyboard()
        updateEditing()
    }

    private fun updateEditing() {
        binding.editLayout.isVisible = isEditing && placingStamp == null
        binding.stampLayout.isVisible = isEditing && placingStamp != null
        // The room is needed while the keyboard is there.
        binding.pageBar.isVisible = !isEditing
        binding.undoButton.isEnabled = canUndo && !isSaving
        binding.saveButton.isEnabled = isModified && !isSaving
        binding.editButton.isEnabled = pageCount > 0 && !isEditing
        editBackCallback.isEnabled = isEditing || isModified
        showModifiedMark(isModified)
        binding.saveButton.showModifiedColor(isModified)
        invalidateOptionsMenu()
        updateBottomBar()
    }

    private fun onEditing(isAllowed: Boolean) {
        if (!isAllowed) {
            showCenterToast(R.string.hwp_viewer_edit_refused, Toast.LENGTH_LONG)
            return
        }
        isEditing = true
        updateEditing()
        showCenterToast(R.string.hwp_viewer_edit_hint, Toast.LENGTH_LONG)
    }

    /** A cursor has been put into the page, which has taken the focus for what is typed. */
    private fun onCursor() {
        val webView = webView ?: return
        if (!isEditing || isSaving) {
            return
        }
        webView.requestFocus()
        // The page asks for the keyboard itself, but not every web view brings it up then.
        inputMethodManager.showSoftInput(webView, InputMethodManager.SHOW_IMPLICIT)
    }

    private fun onEditFailed(message: String) {
        showCenterToast(getString(R.string.hwp_viewer_edit_failed_format, message), Toast.LENGTH_LONG)
    }

    // A seal or a signature, which the page lets one move to its place.

    private fun showStamps() {
        if (isEditing && !isSaving) {
            hideKeyboard()
            showHwpStamps(::placeStamp, ::chooseStampPhoto)
        }
    }

    private fun placeStamp(kind: HwpStampKind) {
        if (!isEditing || isSaving) {
            return
        }
        val data = try {
            Base64.encodeToString(kind.file(this).readBytes(), Base64.NO_WRAP)
        } catch (e: IOException) {
            e.printStackTrace()
            showCenterToast(e.toString())
            return
        }
        placingStamp = kind
        hideKeyboard()
        updateEditing()
        runInPage("startStamp(${JSONObject.quote(data)}, ${kind.getWidthMm(this)})")
    }

    private fun cancelStamp() {
        runInPage("cancelStamp()")
        endStamp()
    }

    private fun endStamp() {
        placingStamp = null
        updateEditing()
    }

    private fun onStamped(widthMm: Float) {
        placingStamp?.setWidthMm(this, widthMm)
        endStamp()
    }

    private fun onStampFailed(message: String) {
        showCenterToast(R.string.hwp_viewer_stamp_not_here, Toast.LENGTH_LONG)
        if (message.isNotEmpty()) {
            onEditFailed(message)
        }
    }

    private fun chooseStampPhoto(kind: HwpStampKind) {
        photoKind = kind
        try {
            choosePhotoLauncher.launch(arrayOf("image/*"))
        } catch (e: ActivityNotFoundException) {
            e.printStackTrace()
            showCenterToast(e.toString())
        }
    }

    private fun onStampPhotoChosen(uri: Uri?) {
        val kind = photoKind ?: return
        photoKind = null
        if (uri == null) {
            return
        }
        lifecycleScope.launch {
            val picture = try {
                withContext(Dispatchers.IO) { hwpStampFromPhoto(applicationContext, uri) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e.printStackTrace()
                showCenterToast(
                    getString(R.string.hwp_viewer_stamp_failed_format, e.toString()),
                    Toast.LENGTH_LONG
                )
                return@launch
            }
            if (picture == null) {
                showCenterToast(R.string.hwp_viewer_stamp_nothing, Toast.LENGTH_LONG)
                return@launch
            }
            confirmHwpStamp(kind, picture, ::placeStamp)
        }
    }

    // Saving.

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
            .setNegativeButton(R.string.pdf_viewer_discard) { _, _ -> finish() }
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
        if (pageCount == 0 || isSaving) {
            return
        }
        if (!canOverwrite) {
            requestSave(false, isClosing)
            return
        }
        ViewerDialogBuilder(this)
            .setTitle(R.string.pdf_viewer_save)
            .setMessage(getString(R.string.pdf_viewer_how_to_save_format, title))
            .setPositiveButton(R.string.pdf_viewer_overwrite) { _, _ ->
                requestSave(true, isClosing)
            }
            .setNegativeButton(R.string.pdf_viewer_save_new) { _, _ ->
                requestSave(false, isClosing)
            }
            .setNeutralButton(android.R.string.cancel, null)
            .show()
    }

    /** Asks the page for the document with everything that has been put in. */
    private fun requestSave(isOverwrite: Boolean, isClosing: Boolean) {
        if (pageCount == 0 || isSaving) {
            return
        }
        isSaving = true
        isOverwriting = isOverwrite
        isClosingAfterSave = isClosing
        isPendingFileRestored = false
        updateEditing()
        showStatus(getString(R.string.pdf_viewer_preparing), -1)
        runInPage("save()")
    }

    private fun onDocumentCollected(file: File, isChanged: Boolean, revision: Int, isHwpx: Boolean) {
        if (!isSaving) {
            file.delete()
            return
        }
        endCollecting()
        val proceed = {
            pendingFile = file
            pendingRevision = revision
            if (isOverwriting) {
                writeDocument(path, file)
            } else {
                chooseSavePlace(isHwpx)
            }
        }
        if (!isChanged) {
            proceed()
            return
        }
        ViewerDialogBuilder(this)
            .setMessage(R.string.hwp_viewer_changed)
            .setPositiveButton(R.string.pdf_viewer_save) { _, _ -> proceed() }
            .setNegativeButton(android.R.string.cancel) { _, _ -> file.delete() }
            .setOnCancelListener { file.delete() }
            .show()
    }

    private fun endCollecting() {
        isSaving = false
        binding.statusLayout.isVisible = false
        updateEditing()
    }

    private fun onCollectingFailed(message: String) {
        endCollecting()
        ViewerDialogBuilder(this)
            .setTitle(R.string.pdf_viewer_save_failed)
            .setMessage(message)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun chooseSavePlace(isHwpx: Boolean) {
        val name = originalPath.fileName?.toString() ?: "document"
        val base = if (canShow(name)) name.substringBeforeLast('.') else name
        val suffix = getString(R.string.hwp_viewer_edited_suffix)
        val newName = (if (base.endsWith(suffix)) base else base + suffix) +
            if (isHwpx) ".hwpx" else ".hwp"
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
        val type = if (isHwpx) "application/hwp+zip" else "application/x-hwp"
        createFileLauncher.launch(Triple(type.asMimeType(), newName, directory))
    }

    private fun onSavePlaceChosen(target: Path?) {
        val file = pendingFile ?: return
        if (target == null) {
            pendingFile = null
            isClosingAfterSave = false
            file.delete()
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
        // From now on the saved document is the one that is shared and written over.
        path = target
        documentFile = file
        title = target.fileName?.toString() ?: target.toString()
        showCenterToast(getString(R.string.pdf_viewer_saved_format, title), Toast.LENGTH_LONG)
        if (isClosingAfterSave) {
            finish()
            return
        }
        if (isPendingFileRestored) {
            // What is shown is still the document without what has been saved.
            isModified = false
            recreate()
            return
        }
        runInPage("saved($pendingRevision)")
    }

    // Printing. The page lays out every page of the document for paper, and Android prints it.

    private fun preparePrint() {
        // A stamp that is still being moved isn't a part of the document yet.
        if (placingStamp != null) {
            cancelStamp()
        }
        if (pageCount == 0 || isPreparingPrint || isPrinting) {
            return
        }
        isPreparingPrint = true
        printBackCallback.isEnabled = true
        closeSearch()
        showPrintProgress(0, pageCount)
        invalidateOptionsMenu()
        runInPage("preparePrint()")
    }

    private fun showPrintProgress(page: Int, count: Int) {
        showStatus(
            getString(R.string.hwp_viewer_print_preparing_format, page, count),
            page * 100 / count.coerceAtLeast(1)
        )
    }

    private fun endPreparingPrint() {
        isPreparingPrint = false
        printBackCallback.isEnabled = false
        binding.statusLayout.isVisible = false
        invalidateOptionsMenu()
    }

    private fun cancelPrint() {
        endPreparingPrint()
        runInPage("endPrint()")
    }

    /** @param width of most of the pages, 96 to an inch */
    private fun startPrinting(width: Double, height: Double) {
        val webView = webView ?: return
        endPreparingPrint()
        val name = title.toString().substringBeforeLast('.')
        try {
            val adapter = webView.createPrintDocumentAdapter(name)
            val attributes = PrintAttributes.Builder()
                .setMediaSize(mediaSizeOf(width, height))
                .setMinMargins(PrintAttributes.Margins.NO_MARGINS)
                .build()
            val printManager = getSystemService(PRINT_SERVICE) as PrintManager
            isPrinting = true
            printManager.print(name, WebPrintAdapter(adapter), attributes)
        } catch (e: Exception) {
            e.printStackTrace()
            isPrinting = false
            runInPage("endPrint()")
            showCenterToast(e.toString())
        }
        invalidateOptionsMenu()
    }

    /** The common paper that is nearest to the pages, which can still be changed when printing. */
    private fun mediaSizeOf(width: Double, height: Double): PrintAttributes.MediaSize {
        val short = minOf(width, height) * 1000 / 96
        val long = maxOf(width, height) * 1000 / 96
        val size = listOf(
            PrintAttributes.MediaSize.ISO_A4, PrintAttributes.MediaSize.ISO_A3,
            PrintAttributes.MediaSize.ISO_A5, PrintAttributes.MediaSize.JIS_B4,
            PrintAttributes.MediaSize.JIS_B5, PrintAttributes.MediaSize.ISO_B4,
            PrintAttributes.MediaSize.ISO_B5, PrintAttributes.MediaSize.NA_LETTER
        ).minBy { abs(it.widthMils - short) + abs(it.heightMils - long) }
        return if (width > height) size.asLandscape() else size.asPortrait()
    }

    /** Lets the page forget what has been laid out for paper once printing is over. */
    private inner class WebPrintAdapter(
        private val adapter: PrintDocumentAdapter
    ) : PrintDocumentAdapter() {
        override fun onStart() {
            adapter.onStart()
        }

        override fun onLayout(
            oldAttributes: PrintAttributes?,
            newAttributes: PrintAttributes,
            cancellationSignal: CancellationSignal,
            callback: LayoutResultCallback,
            extras: Bundle?
        ) {
            adapter.onLayout(oldAttributes, newAttributes, cancellationSignal, callback, extras)
        }

        override fun onWrite(
            pages: Array<out PageRange>,
            destination: ParcelFileDescriptor,
            cancellationSignal: CancellationSignal,
            callback: WriteResultCallback
        ) {
            adapter.onWrite(pages, destination, cancellationSignal, callback)
        }

        override fun onFinish() {
            adapter.onFinish()
            isPrinting = false
            if (!isDestroyed) {
                runInPage("endPrint()")
                invalidateOptionsMenu()
            }
        }
    }

    private val isTrimmed: Boolean
        get() = preferences.getBoolean(KEY_TRIM, false)

    private val isNight: Boolean
        get() = preferences.getBoolean(KEY_NIGHT, false)

    private val isKeepingScreenOn: Boolean
        get() = preferences.getBoolean(KEY_KEEP_SCREEN_ON, false)

    /** The title bar, search bar and bottom bars go dark together with the page. */
    private fun applyChromeNight() {
        // With the background picture on, the text is light, so the bars around it go dark too.
        ViewerNight.apply(
            this, isNight || ViewerWood.isOn(this),
            binding.appBarLayout,
            binding.statusLayout,
            binding.pageBar,
            binding.editLayout,
            binding.stampLayout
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
        get() = if (title.toString().endsWith(".hwpx", true)) {
            "application/hwp+zip".asMimeType()
        } else {
            "application/x-hwp".asMimeType()
        }

    private fun openWith() {
        val intent = path.fileProviderUri.createViewIntent(mimeType)
            .apply { extraPath = path }
            .withChooser()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            intent.putExtra(
                Intent.EXTRA_EXCLUDE_COMPONENTS,
                arrayOf(ComponentName(this, HwpViewerActivity::class.java))
            )
        }
        startActivitySafe(intent)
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

    private fun askPassword(isWrong: Boolean) {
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
                runInPage("password(${JSONObject.quote(edit.text.toString())})")
            }
            .setNegativeButton(android.R.string.cancel) { _, _ -> finish() }
            .setOnCancelListener { finish() }
            .show()
        dialog.setCanceledOnTouchOutside(false)
        dialog.window!!.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        edit.requestFocus()
    }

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
        fun isOneHand(): Boolean = ViewerPaging.isOneHand(this@HwpViewerActivity)

        @JavascriptInterface
        fun onReady() {
            postFromPage {}
        }

        @JavascriptInterface
        fun onPasswordNeeded(isWrong: Boolean) {
            postFromPage { askPassword(isWrong) }
        }

        @JavascriptInterface
        fun onLoaded(count: Int) {
            postFromPage {
                pageCount = count
                currentPage = currentPage.coerceIn(1, count.coerceAtLeast(1))
                ViewerLoading.hideWhenDrawn(webView, binding.statusLayout) { pageCount > 0 }
                updateBottomBar()
                invalidateOptionsMenu()
            }
        }

        @JavascriptInterface
        fun onFailed(message: String) {
            postFromPage { showError(message) }
        }

        @JavascriptInterface
        fun onPage(page: Int) {
            postFromPage {
                if (pageCount > 0) {
                    currentPage = page
                    updateBottomBar()
                }
            }
        }

        @JavascriptInterface
        fun onPrintProgress(page: Int, count: Int) {
            postFromPage {
                if (isPreparingPrint) {
                    showPrintProgress(page, count)
                }
            }
        }

        @JavascriptInterface
        fun onPrintReady(width: Double, height: Double) {
            postFromPage {
                if (isPreparingPrint) {
                    startPrinting(width, height)
                }
            }
        }

        @JavascriptInterface
        fun onPrintFailed(message: String) {
            postFromPage {
                if (isPreparingPrint) {
                    endPreparingPrint()
                    showCenterToast(getString(R.string.hwp_viewer_print_failed_format, message))
                }
            }
        }

        @JavascriptInterface
        fun onEditing(isAllowed: Boolean) {
            postFromPage { this@HwpViewerActivity.onEditing(isAllowed) }
        }

        @JavascriptInterface
        fun onCursor() {
            postFromPage { this@HwpViewerActivity.onCursor() }
        }

        @JavascriptInterface
        fun onNoCursor() {
            postFromPage { showCenterToast(R.string.hwp_viewer_no_cursor) }
        }

        @JavascriptInterface
        fun onNoBox() {
            postFromPage { showCenterToast(R.string.hwp_viewer_no_box) }
        }

        @JavascriptInterface
        fun onEdited(canTakeBack: Boolean, isChanged: Boolean) {
            postFromPage {
                canUndo = canTakeBack
                isModified = isChanged
                updateEditing()
            }
        }

        @JavascriptInterface
        fun onEditFailed(message: String) {
            postFromPage { this@HwpViewerActivity.onEditFailed(message) }
        }

        @JavascriptInterface
        fun onStamped(widthMm: Double) {
            postFromPage { this@HwpViewerActivity.onStamped(widthMm.toFloat()) }
        }

        @JavascriptInterface
        fun onStampFailed(message: String) {
            postFromPage { this@HwpViewerActivity.onStampFailed(message) }
        }

        /** The picture couldn't be shown for moving it. */
        @JavascriptInterface
        fun onStampEnded() {
            postFromPage { endStamp() }
        }

        /** The number of pages after a change. */
        @JavascriptInterface
        fun onPages(count: Int) {
            postFromPage {
                if (pageCount > 0) {
                    pageCount = count
                    currentPage = currentPage.coerceIn(1, count.coerceAtLeast(1))
                    updateBottomBar()
                }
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
        fun onSaveEnd(
            length: Int, losses: Int, isDifferent: Boolean, revision: Int, isHwpx: Boolean
        ) {
            try {
                val file = saveReceiver.finish(length)
                postFromPage {
                    onDocumentCollected(file, losses > 0 || isDifferent, revision, isHwpx)
                }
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
        fun onFind(current: Int, total: Int, isPending: Boolean, isNotFound: Boolean) {
            postFromPage { showMatches(current, total, isPending, isNotFound) }
        }
    }

    companion object {
        private const val STATE_PAGE = "page"
        private const val STATE_PATH = "path"
        private const val STATE_PENDING_FILE = "pending_file"
        private const val STATE_CLOSING = "closing"
        private const val STATE_MODIFIED = "modified"
        private const val STATE_PHOTO_KIND = "photo_kind"
        private const val STAMP_STEP = 1.15
        private const val KEY_TRIM = "trim"
        private const val KEY_NIGHT = "night"
        private const val KEY_KEEP_SCREEN_ON = "keep_screen_on"
        private const val PAGE_TIMEOUT_MILLIS = 20_000L

        /** Whether a file of this name is shown here. */
        fun canShow(name: String): Boolean =
            name.endsWith(".hwp", true) || name.endsWith(".hwpx", true)
    }
}
