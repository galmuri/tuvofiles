package me.zhanghai.android.files.viewer.html

import me.zhanghai.android.files.util.IosMotion
import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.os.Environment
import android.view.View
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.os.Build
import android.os.Bundle
import android.view.GestureDetector
import android.view.Gravity
import android.view.KeyEvent
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.WebView
import androidx.activity.OnBackPressedCallback
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import java8.nio.file.Path
import kotlin.math.abs
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.databinding.MdViewerActivityBinding
import me.zhanghai.android.files.file.asMimeType
import me.zhanghai.android.files.file.fileProviderUri
import me.zhanghai.android.files.util.createSendStreamIntent
import me.zhanghai.android.files.viewer.FontPicker
import me.zhanghai.android.files.viewer.ViewerFonts
import me.zhanghai.android.files.viewer.ViewerNight
import me.zhanghai.android.files.viewer.ReadingHistory
import me.zhanghai.android.files.viewer.ReadingProgress
import org.json.JSONException
import org.json.JSONObject
import me.zhanghai.android.files.util.createViewIntent
import me.zhanghai.android.files.util.extraPath
import me.zhanghai.android.files.util.startActivitySafe
import me.zhanghai.android.files.util.withChooser
import me.zhanghai.android.files.viewer.text.TextEditorActivity
import me.zhanghai.android.files.viewer.print.WebPrinter

/** Shows an HTML file as a browser would. Nothing is changed. */
class HtmlViewerActivity : AppActivity() {
    private lateinit var binding: MdViewerActivityBinding

    private lateinit var path: Path

    private lateinit var client: HtmlWebClient

    private var webView: WebView? = null

    private var isShown = false

    private var query = ""

    private val fontPicker = FontPicker(
        this, { this }, FONT_VIEWER, R.string.html_viewer_original_font
    ) {
        applyFont()
        webView?.reload()
    }

    /** Where to go once the page is there, or null when that has been done. */
    private var pendingPlace: Place? = null

    private class Place(
        val pagePath: String,
        val x: Int,
        val y: Int,
        val scale: Float,
        /** For pages that scroll a part of themselves: which element, and how far; -1 if none. */
        val element: Int,
        val elementTop: Int,
        val elementLeft: Int,
        /** Where on the page the screen was, as the page counts; -1 if the page couldn't tell. */
        val viewX: Float,
        val viewY: Float
    )

    /** The part of the page that was last seen to be scrolled, and how far. */
    private var element = -1

    private var elementTop = 0

    private var elementLeft = 0

    private var viewX = -1f

    private var viewY = -1f

    /** For a file holding numbered pages of its own, the one last seen and how many; else 0. */
    private var pageNumber = 0

    private var pageTotal = 0

    /** Buttons over the page that press those of the page for the one before and after. */
    private var previousButton: TextView? = null

    private var nextButton: TextView? = null

    /** Whether the page has something for each of those buttons to press. */
    private var hasPreviousPage = false

    private var hasNextPage = false

    /** The buttons over the page are only there for a moment after it has been touched. */
    private var areButtonsShown = false

    private val hideButtons = Runnable {
        areButtonsShown = false
        updateButtons()
    }

    /** How the next page is to be shown, while going there with one of the buttons. */
    private var turningPlace: Place? = null

    private val watchElement = object : Runnable {
        override fun run() {
            val webView = webView ?: return
            if (isShown && pendingPlace == null) {
                webView.evaluateJavascript(FIND_SCROLLED_ELEMENT) { result ->
                    val parts = result.trim('"').split(',')
                    element = parts.getOrNull(0)?.toIntOrNull() ?: -1
                    elementTop = parts.getOrNull(1)?.toIntOrNull() ?: 0
                    elementLeft = parts.getOrNull(2)?.toIntOrNull() ?: 0
                    viewX = parts.getOrNull(3)?.toFloatOrNull() ?: -1f
                    viewY = parts.getOrNull(4)?.toFloatOrNull() ?: -1f
                }
            }
            if (isShown) {
                findPageButtons(webView)
                findPageNumber(webView)
            }
            webView.postDelayed(this, WATCH_DELAY_MILLIS)
        }
    }

    private val places
        get() = getSharedPreferences("html_reading", MODE_PRIVATE)

    private val placeKey: String
        get() = "position_" + path.toUri().toString().hashCode()

    private val preferences
        get() = getSharedPreferences("html_viewer", MODE_PRIVATE)

    private val searchBackCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            closeSearch()
        }
    }

    private var exitFullScreenButton: TextView? = null

    /** The first press of back only brings the bars back. */
    private val fullScreenBackCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            setFullScreen(false)
        }
    }

    private val pageBackCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            webView?.goBack()
            // Off again at once; the end of loading turns it on if there is more to go back to.
            isEnabled = webView?.canGoBack() == true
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
        // The last one added comes first.
        onBackPressedDispatcher.addCallback(this, pageBackCallback)
        onBackPressedDispatcher.addCallback(this, fullScreenBackCallback)
        onBackPressedDispatcher.addCallback(this, searchBackCallback)
        applyKeepScreenOn()
        setUpSearch()
        val folder = path.parent?.toString()
        // Right in the storage of the phone there would be everything below.
        @Suppress("DEPRECATION")
        val mayReadFolders = folder != Environment.getExternalStorageDirectory().path
        client = HtmlWebClient(
            path, mayReadFolders, { startActivitySafe(it.createViewIntent()) }, ::onPageShown,
            { showError(getString(R.string.pdf_viewer_error_format, it)) }, ::onViewerGone
        )
        client.isNetworkAllowed = isNetworkAllowed
        applyFont()
        if (!createWebView()) {
            showError(getString(R.string.pdf_viewer_no_web_view))
            return
        }
        load()
        // As it was left the last time.
        if (preferences.getBoolean(KEY_FULL_SCREEN, false)) {
            setFullScreen(true)
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)

        // Dialogs and the keyboard bring the system bars back.
        if (hasFocus && fullScreenBackCallback.isEnabled) {
            showSystemBars(false)
        }
    }

    /** Leaves only the page on the screen: no title bar, status bar or navigation bar. */
    private fun setFullScreen(isFullScreen: Boolean) {
        if (isFullScreen) {
            closeSearch()
        }
        preferences.edit().putBoolean(KEY_FULL_SCREEN, isFullScreen).apply()
        fullScreenBackCallback.isEnabled = isFullScreen
        // The bar around it stays and only gets empty, which keeps the page laid out right.
        binding.toolbar.isVisible = !isFullScreen
        showSystemBars(!isFullScreen)
        if (isFullScreen) {
            binding.appBarLayout.setExpanded(true)
            if (exitFullScreenButton == null) {
                exitFullScreenButton = addExitFullScreenButton()
            }
        }
        // Shows for a moment where the way back is.
        showButtonsForAWhile()
    }

    private fun showSystemBars(isShown: Boolean) {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        if (isShown) {
            controller.show(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    private fun addExitFullScreenButton(): TextView {
        val density = resources.displayMetrics.density
        fun pixels(value: Int): Int = (value * density).toInt()
        val button = TextView(this).apply {
            text = "\u2715"
            contentDescription = getString(R.string.html_viewer_exit_full_screen)
            textSize = 18f
            setTextColor(Color.WHITE)
            setShadowLayer(3f * density, 0f, 0f, Color.BLACK)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0x55303030)
            }
            setOnClickListener { setFullScreen(false) }
        }
        val params = FrameLayout.LayoutParams(pixels(40), pixels(40), Gravity.TOP or Gravity.END)
        params.setMargins(pixels(8), pixels(8), pixels(8), pixels(8))
        (binding.webContainer.parent as ViewGroup).addView(button, 1, params)
        return button
    }

    override fun onResume() {
        super.onResume()

        webView?.removeCallbacks(watchElement)
        webView?.postDelayed(watchElement, WATCH_DELAY_MILLIS)
    }

    override fun onPause() {
        super.onPause()

        webView?.removeCallbacks(watchElement)
        savePlace()
    }

    private fun loadPlace(): Place? {
        val text = places.getString(placeKey, null) ?: return null
        return try {
            val json = JSONObject(text)
            Place(
                json.getString("u"), json.getInt("x"), json.getInt("y"),
                json.getDouble("s").toFloat(), json.optInt("e", -1), json.optInt("t", 0),
                json.optInt("l", 0), json.optDouble("vx", -1.0).toFloat(),
                json.optDouble("vy", -1.0).toFloat()
            )
        } catch (e: JSONException) {
            e.printStackTrace()
            null
        }
    }

    private fun savePlace() {
        val webView = webView ?: return
        // Not before the place of the last time has been reached, which would be lost.
        if (!isShown || pendingPlace != null || !ReadingHistory.mayRemember(this, path)) {
            return
        }
        val pagePath = client.pagePathOf(webView.url) ?: return
        @Suppress("DEPRECATION")
        val scale = webView.scale
        val json = JSONObject().put("u", pagePath).put("x", webView.scrollX)
            .put("y", webView.scrollY).put("s", scale.toDouble())
            .put("e", element).put("t", elementTop).put("l", elementLeft)
        if (isScriptAllowed) {
            json.put("vx", viewX.toDouble()).put("vy", viewY.toDouble())
        }
        places.edit().putString(placeKey, json.toString()).apply()
        @Suppress("DEPRECATION")
        val range = (webView.contentHeight * webView.scale).toInt() - webView.height
        val hasPages = isScriptAllowed && pageTotal > 1 && pageNumber in 1..pageTotal
        val fraction = if (hasPages) {
            pageNumber.toFloat() / pageTotal
        } else if (range > 0) {
            (webView.scrollY.toFloat() / range).coerceIn(0f, 1f)
        } else {
            1f
        }
        ReadingProgress.save(this, "html_reading", path, fraction)
        if (hasPages) {
            ReadingHistory.record(this, path, fraction, pageNumber, pageTotal)
        } else {
            ReadingHistory.record(this, path, fraction)
        }
    }

    /**
     * Zooms and scrolls to where the page was left. The page may still be growing, or put itself
     * back to the top after loading, so this is done again until it stays.
     */
    private fun restorePlace(webView: WebView, place: Place, attempt: Int) {
        webView.postDelayed({
            if (this.webView !== webView || pendingPlace !== place) {
                return@postDelayed
            }
            @Suppress("DEPRECATION")
            val scale = webView.scale
            val isZoomed = place.scale <= 0f || abs(scale / place.scale - 1f) < 0.02f
            val isThere = isZoomed && abs(webView.scrollY - place.y) <= 4
            if ((isThere && attempt > MIN_RESTORE_ATTEMPTS) || attempt > MAX_RESTORE_ATTEMPTS) {
                pendingPlace = null
                return@postDelayed
            }
            if (!isZoomed) {
                webView.zoomBy((place.scale / scale).coerceIn(0.02f, 50f))
            } else {
                if (isScriptAllowed && place.viewX >= 0f && place.viewY >= 0f) {
                    // Scrolling the view from here doesn't move what is zoomed in on sideways;
                    // bringing a mark at that place into sight does.
                    viewX = place.viewX
                    viewY = place.viewY
                    webView.evaluateJavascript(
                        "(function(){var m=document.createElement('div');" +
                            "m.style.cssText='position:absolute;width:1px;height:1px;margin:0;" +
                            "left:${place.viewX}px;top:${place.viewY}px';" +
                            "document.documentElement.appendChild(m);" +
                            "m.scrollIntoView({block:'start',inline:'start',behavior:'instant'});" +
                            "m.remove()})()", null
                    )
                } else {
                    @Suppress("DEPRECATION")
                    val range = (webView.contentHeight * webView.scale).toInt() - webView.height
                    webView.scrollTo(place.x, place.y.coerceAtMost(range.coerceAtLeast(0)))
                }
                if (place.element >= 0) {
                    element = place.element
                    elementTop = place.elementTop
                    elementLeft = place.elementLeft
                    webView.evaluateJavascript(
                        "var e=document.getElementsByTagName('*')[${place.element}];" +
                            "if(e){e.scrollTop=${place.elementTop};" +
                            "e.scrollLeft=${place.elementLeft}}", null
                    )
                }
            }
            restorePlace(webView, place, attempt + 1)
        }, RESTORE_DELAY_MILLIS)
    }

    override fun onDestroy() {
        destroyWebView()
        super.onDestroy()
    }

    override fun onSupportNavigateUp(): Boolean {
        onBackPressedDispatcher.onBackPressed()
        return true
    }

    @SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
    private fun createWebView(): Boolean {
        val webView = try {
            WebView(this)
        } catch (e: Exception) {
            // The web view of the system may be missing or being updated.
            e.printStackTrace()
            return false
        }
        webView.settings.let {
            it.javaScriptEnabled = isScriptAllowed
            it.domStorageEnabled = true
            it.allowFileAccess = false
            it.allowContentAccess = false
            it.textZoom = textZoom
            it.useWideViewPort = true
            it.loadWithOverviewMode = true
            it.builtInZoomControls = true
            it.displayZoomControls = false
            it.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        }
        webView.webViewClient = client
        // Lets a script show its messages.
        webView.webChromeClient = WebChromeClient()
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
        // Whoever has started to move the page is not moved away from there.
        webView.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN && isShown) {
                pendingPlace = null
            }
            tapDetector.onTouchEvent(event)
            false
        }
        this.webView = webView
        previousButton = addPageButton(R.string.html_viewer_previous_page, Gravity.END, false)
        nextButton = addPageButton(R.string.html_viewer_next_page, Gravity.START, true)
        applyPageNight()
        return true
    }

    private fun applyFont() {
        client.font = ViewerFonts.selected(this, FONT_VIEWER)
        client.fontVersion = ViewerFonts.version(this, FONT_VIEWER)
    }

    private fun addPageButton(text: Int, side: Int, isNext: Boolean): TextView {
        val density = resources.displayMetrics.density
        fun pixels(value: Int): Int = (value * density).toInt()
        val button = TextView(this).apply {
            setText(text)
            textSize = 17f
            setTextColor(Color.WHITE)
            // Faint enough to read the page behind; the shadow keeps the words visible.
            setShadowLayer(3f * density, 0f, 0f, Color.BLACK)
            gravity = Gravity.CENTER
            minWidth = pixels(96)
            minHeight = pixels(48)
            background = GradientDrawable().apply {
                setColor(0x55303030)
                cornerRadius = pixels(24).toFloat()
            }
            isVisible = false
            setOnClickListener { turnPage(isNext) }
        }
        val params = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or side
        )
        params.setMargins(pixels(16), pixels(16), pixels(16), pixels(16))
        binding.webContainer.addView(button, params)
        return button
    }

    /** Shows each button only while the page has something for it to press. */
    private fun findPageButtons(webView: WebView) {
        webView.evaluateJavascript(
            "(function(){$FIND_PAGE_LINK" +
                "return (find(false)?1:0)+','+(find(true)?1:0)})()"
        ) { result ->
            val parts = result.trim('"').split(',')
            hasPreviousPage = isScriptAllowed && parts.getOrNull(0) == "1"
            hasNextPage = isScriptAllowed && parts.getOrNull(1) == "1"
            updateButtons()
        }
    }

    /** Reads the list of pages ("3 / 80") that such a file has for choosing one. */
    private fun findPageNumber(webView: WebView) {
        webView.evaluateJavascript(FIND_PAGE_NUMBER) { result ->
            val parts = result.trim('"').split(',')
            pageNumber = parts.getOrNull(0)?.toIntOrNull() ?: 0
            pageTotal = parts.getOrNull(1)?.toIntOrNull() ?: 0
        }
    }

    private fun updateButtons() {
        previousButton?.isVisible = areButtonsShown && hasPreviousPage
        nextButton?.isVisible = areButtonsShown && hasNextPage
        exitFullScreenButton?.isVisible = areButtonsShown && fullScreenBackCallback.isEnabled
    }

    private fun showButtonsForAWhile() {
        areButtonsShown = true
        updateButtons()
        binding.webContainer.removeCallbacks(hideButtons)
        binding.webContainer.postDelayed(hideButtons, BUTTONS_SHOWN_MILLIS)
    }

    /** Tells a short touch, which brings the buttons, from moving or zooming the page. */
    private val tapDetector by lazy {
        GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapUp(e: MotionEvent): Boolean {
                showButtonsForAWhile()
                return false
            }

            // While the page is being moved they are out of the way at once.
            override fun onScroll(
                e1: MotionEvent?,
                e2: MotionEvent,
                distanceX: Float,
                distanceY: Float
            ): Boolean {
                hideButtonsNow()
                return false
            }
        }).apply {
            // A finger that is held is not a tap.
            setIsLongpressEnabled(true)
        }
    }

    private fun hideButtonsNow() {
        if (areButtonsShown) {
            binding.webContainer.removeCallbacks(hideButtons)
            hideButtons.run()
        }
    }

    private fun turnPage(isNext: Boolean) {
        // Still there for going on to the one after.
        showButtonsForAWhile()
        val webView = webView ?: return
        val url = webView.url
        // The next page is shown as large as this one, from its top.
        @Suppress("DEPRECATION")
        val place = Place("", webView.scrollX, 0, webView.scale, -1, 0, 0, viewX, 0f)
        pendingPlace = null
        turningPlace = place
        webView.evaluateJavascript(
            "(function(){$FIND_PAGE_LINK" +
                "var e=find($isNext);if(!e)return;" +
                "if(e.tagName=='LINK')location.href=e.href;else e.click()})()", null
        )
        webView.postDelayed({
            // A page that changes what it shows without going elsewhere.
            if (this.webView === webView && turningPlace === place && webView.url == url) {
                turningPlace = null
                pendingPlace = place
                restorePlace(webView, place, 1)
            }
        }, TURN_CHECK_DELAY_MILLIS)
    }

    private fun destroyWebView() {
        val webView = webView ?: return
        this.webView = null
        previousButton?.let { binding.webContainer.removeView(it) }
        previousButton = null
        nextButton?.let { binding.webContainer.removeView(it) }
        nextButton = null
        turningPlace = null
        (webView.parent as? ViewGroup)?.removeView(webView)
        webView.destroy()
    }

    private fun load() {
        binding.statusLayout.isVisible = true
        binding.statusProgress.isVisible = true
        binding.statusProgress.isIndeterminate = true
        binding.statusText.text = getString(R.string.pdf_viewer_opening)
        val webView = webView ?: return
        val place = if (ReadingHistory.mayRemember(this, path)) loadPlace() else null
        pendingPlace = place
        webView.loadUrl(place?.let { client.urlOf(it.pagePath) } ?: client.pageUrl)
    }

    private fun onPageShown() {
        val webView = webView ?: return
        if (isDestroyed) {
            return
        }
        pageBackCallback.isEnabled = webView.canGoBack()
        // The progress is hidden when an error is shown, which stays.
        if (binding.statusProgress.isVisible) {
            binding.statusLayout.isVisible = false
        }
        if (!isShown) {
            isShown = true
            invalidateOptionsMenu()
            pendingPlace?.let { restorePlace(webView, it, 1) }
        }
        turningPlace?.let {
            turningPlace = null
            pendingPlace = it
            restorePlace(webView, it, 1)
        }
        findPageButtons(webView)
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

    /** The page is shown with its colors turned around. */
    private fun applyPageNight() {
        val webView = webView ?: return
        if (isNight) {
            val matrix = ColorMatrix(
                floatArrayOf(
                    -0.88f, 0f, 0f, 0f, 240f,
                    0f, -0.88f, 0f, 0f, 240f,
                    0f, 0f, -0.88f, 0f, 240f,
                    0f, 0f, 0f, 1f, 0f
                )
            )
            val paint = Paint().apply { colorFilter = ColorMatrixColorFilter(matrix) }
            webView.setLayerType(View.LAYER_TYPE_HARDWARE, paint)
        } else {
            webView.setLayerType(View.LAYER_TYPE_NONE, null)
        }
    }

    // Menu.

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        super.onCreateOptionsMenu(menu)

        menuInflater.inflate(R.menu.html_viewer, menu)
        me.zhanghai.android.files.viewer.FileInfoMenu.addTo(menu, this) {
            if (::path.isInitialized) path else null
        }
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        for (id in intArrayOf(
            R.id.action_search, R.id.action_larger, R.id.action_smaller, R.id.action_night,
            R.id.action_print
        )) {
            menu.findItem(id).isEnabled = isShown
        }
        menu.findItem(R.id.action_night).isChecked = isNight
        menu.findItem(R.id.action_allow_script).isChecked = isScriptAllowed
        menu.findItem(R.id.action_allow_network).isChecked = isNetworkAllowed
        menu.findItem(R.id.action_keep_screen_on).isChecked = isKeepingScreenOn
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean =
        when (item.itemId) {
            R.id.action_full_screen -> {
                setFullScreen(true)
                true
            }
            R.id.action_search -> {
                openSearch()
                true
            }
            R.id.action_larger -> {
                zoomTextBy(10)
                true
            }
            R.id.action_smaller -> {
                zoomTextBy(-10)
                true
            }
            R.id.action_font -> {
                fontPicker.show()
                true
            }
            R.id.action_allow_script -> {
                val isAllowed = !isScriptAllowed
                preferences.edit().putBoolean(KEY_SCRIPT, isAllowed).apply()
                webView?.settings?.javaScriptEnabled = isAllowed
                webView?.reload()
                invalidateOptionsMenu()
                true
            }
            R.id.action_allow_network -> {
                val isAllowed = !isNetworkAllowed
                preferences.edit().putBoolean(KEY_NETWORK, isAllowed).apply()
                client.isNetworkAllowed = isAllowed
                webView?.clearCache(true)
                webView?.reload()
                invalidateOptionsMenu()
                true
            }
            R.id.action_night -> {
                val night = !isNight
                preferences.edit().putBoolean(KEY_NIGHT, night).apply()
                applyPageNight()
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
                startActivitySafe(TextEditorActivity.createOpenIntent(path))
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
                        arrayOf(ComponentName(this, HtmlViewerActivity::class.java))
                    )
                }
                startActivitySafe(intent)
                true
            }
            else -> super.onOptionsItemSelected(item)
        }

    private val isNight: Boolean
        get() = preferences.getBoolean(KEY_NIGHT, false)

    private val isKeepingScreenOn: Boolean
        get() = preferences.getBoolean(KEY_KEEP_SCREEN_ON, false)

    private val isScriptAllowed: Boolean
        get() = preferences.getBoolean(KEY_SCRIPT, true)

    private val isNetworkAllowed: Boolean
        get() = preferences.getBoolean(KEY_NETWORK, true)

    private val textZoom: Int
        get() = preferences.getInt(KEY_TEXT_ZOOM, 100)

    private fun zoomTextBy(amount: Int) {
        val value = (textZoom + amount).coerceIn(50, 300)
        preferences.edit().putInt(KEY_TEXT_ZOOM, value).apply()
        webView?.settings?.textZoom = value
    }

    /** The title bar, search bar and bottom bars go dark together with the page. */
    private fun applyChromeNight() {
        ViewerNight.apply(
            this, isNight,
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

    companion object {
        private const val KEY_NIGHT = "night"
        private const val FONT_VIEWER = "html"
        private const val KEY_KEEP_SCREEN_ON = "keep_screen_on"
        private const val KEY_SCRIPT = "allow_script"
        private const val KEY_NETWORK = "allow_network"
        private const val KEY_TEXT_ZOOM = "text_zoom"
        private const val MIME_TYPE = "text/html"
        private const val KEY_FULL_SCREEN = "full_screen"
        private const val BUTTONS_SHOWN_MILLIS = 2500L
        private const val TURN_CHECK_DELAY_MILLIS = 600L
        // find(isNext): what the page offers for going on or back, or null. Words are looked for
        // before arrows, which may be in other places too.
        private const val FIND_PAGE_LINK =
            "function find(x){var r=document.querySelector(" +
                "x?'a[rel~=next],link[rel~=next]':'a[rel~=prev],link[rel~=prev]');" +
                "if(r&&r.href)return r;" +
                "var w=x?[/다음|next/i,/^\\s*(▶|▷|→|»|›|>>|>)|(▶|▷|→|»|›|>>)\\s*$/]:" +
                "[/이전|prev/i,/^\\s*(◀|◁|←|«|‹|<<|<)|(◀|◁|←|«|‹|<<)\\s*$/];" +
                "var a=document.querySelectorAll(" +
                "'a[href],button,input[type=button],input[type=submit],[onclick]');" +
                "for(var k=0;k<2;k++)for(var i=0;i<a.length;i++){var e=a[i];" +
                "var m=e.querySelector('img[alt]');" +
                "var t=((e.textContent||e.value||'').trim()||e.title||" +
                "e.getAttribute('aria-label')||(m?m.alt:'')||'').trim();" +
                "if(t.length<=20&&!e.disabled&&w[k].test(t))return e}return null}"
        // "number,total" from a list to choose from in which every entry begins like "3 / 80".
        private const val FIND_PAGE_NUMBER =
            "(function(){var a=document.getElementsByTagName('select');" +
                "for(var i=0;i<a.length;i++){var s=a[i],o=s.options,n=o.length;if(n<2)continue;" +
                "var k=0;while(k<n&&/^\\s*\\d+\\s*\\/\\s*\\d+/.test(o[k].text))k++;" +
                "if(k==n)return (s.selectedIndex+1)+','+n}return '0,0'})()"
        private const val RESTORE_DELAY_MILLIS = 200L
        private const val MIN_RESTORE_ATTEMPTS = 6
        private const val MAX_RESTORE_ATTEMPTS = 25
        private const val WATCH_DELAY_MILLIS = 400L
        // "number,scrollTop,scrollLeft" of the largest element that is scrolled, or "-1,0,0",
        // followed by ",x,y" of the screen on the page.
        private const val FIND_SCROLLED_ELEMENT =
            "(function(){var a=document.getElementsByTagName('*'),n=-1,t=0,l=0,h=0;" +
                "for(var i=0;i<a.length&&i<20000;i++){var e=a[i];" +
                "if(e!==document.documentElement&&e!==document.body&&" +
                "(e.scrollTop>0||e.scrollLeft>0)&&e.clientWidth*e.clientHeight>h){n=i;" +
                "t=Math.round(e.scrollTop);l=Math.round(e.scrollLeft);" +
                "h=e.clientWidth*e.clientHeight}}var v=window.visualViewport;" +
                "return n+','+t+','+l+','+(v?v.pageLeft:window.scrollX)+','+" +
                "(v?v.pageTop:window.scrollY)})()"

        /** Whether a file of this name is shown here. */
        fun canShow(name: String): Boolean =
            name.endsWith(".html", true) || name.endsWith(".htm", true) ||
                name.endsWith(".xhtml", true)
    }
}
