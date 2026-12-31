/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.text

import me.zhanghai.android.files.viewer.ViewerProgressLine
import me.zhanghai.android.files.viewer.ViewerPaging
import android.view.KeyEvent
import androidx.core.view.isVisible
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowCompat
import me.zhanghai.android.files.viewer.showModifiedMark
import me.zhanghai.android.files.viewer.ViewerDialogBuilder
import me.zhanghai.android.files.viewer.ViewerWood
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.text.format.Formatter
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import androidx.core.view.doOnLayout
import io.github.rosemoe.sora.event.ClickEvent
import io.github.rosemoe.sora.event.ContentChangeEvent
import io.github.rosemoe.sora.event.DoubleClickEvent
import io.github.rosemoe.sora.event.LayoutStateChangeEvent
import io.github.rosemoe.sora.widget.schemes.EditorColorScheme
import kotlin.math.roundToInt
import me.zhanghai.android.files.util.getColorByAttr
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import java8.nio.file.Path
import java8.nio.file.Paths
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.parcelize.Parcelize
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppFont
import me.zhanghai.android.files.viewer.FontPicker
import me.zhanghai.android.files.viewer.ViewerFonts
import me.zhanghai.android.files.viewer.ViewerNight
import me.zhanghai.android.files.databinding.TextEditorFragmentBinding
import me.zhanghai.android.files.file.MimeType
import me.zhanghai.android.files.filelist.FileListActivity
import me.zhanghai.android.files.remote.runWithRemoteWrite
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.util.ActionState
import me.zhanghai.android.files.util.DataState
import me.zhanghai.android.files.util.ParcelableArgs
import me.zhanghai.android.files.util.addOnBackPressedCallback
import me.zhanghai.android.files.util.args
import me.zhanghai.android.files.util.extraPath
import me.zhanghai.android.files.util.fadeInUnsafe
import me.zhanghai.android.files.util.fadeOutUnsafe
import me.zhanghai.android.files.util.isReady
import me.zhanghai.android.files.util.showToast
import me.zhanghai.android.files.util.startActivitySafe
import me.zhanghai.android.files.util.valueCompat
import me.zhanghai.android.files.util.viewModels
import java.net.URI
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class TextEditorFragment : Fragment(), ConfirmReloadDialogFragment.Listener,
    ConfirmCloseDialogFragment.Listener {
    private val args by args<Args>()

    private val isNewDocument: Boolean
        get() = args.intent.action == TextEditorActivity.ACTION_NEW_TEXT

    private lateinit var binding: TextEditorFragmentBinding

    private lateinit var findBar: TextFindBar

    private lateinit var preferences: TextEditorPreferences

    private val fontPicker = FontPicker(this, { requireContext() }, "text") {
        refreshViewOptions()
    }

    private var menu: Menu? = null

    private val viewModel by viewModels {
        { TextEditorViewModel(if (isNewDocument) null else args.intent.extraPath) }
    }

    private lateinit var onBackPressedCallback: OnBackPressedCallback

    private val findBarBackPressedCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            findBar.hide()
        }
    }

    private val openFileLauncher = registerForActivityResult(
        FileListActivity.OpenFileContract()
    ) { path -> path?.let { openInEditor(TextEditorActivity.createOpenIntent(it)) } }

    private val saveAsLauncher = registerForActivityResult(
        FileListActivity.CreateFileContract()
    ) { path ->
        if (path != null) {
            write(path)
        } else {
            viewModel.isLeavingAfterSave = false
        }
    }

    private var isSettingText = false

    private var isLargeFileNoticeShown = false

    private val readingStore by lazy { TextReadingStore(requireContext()) }

    // Set once the saved reading position has been applied to the loaded text.
    private var isPositionRestored = false

    private val fileKey: String?
        get() = viewModel.file.value?.toUri()?.toString()

    // Where to scroll once the editor has laid out its text.
    private var pendingScrollOffset: Int? = null

    private val editorText: String
        get() = binding.textEdit.text.toString()

    // Lines are shown joined, and the text of the file is set aside untouched.
    private val isJoinedView: Boolean
        get() = viewModel.sourceContent != null

    /** The first press of back only brings the bars back. */
    private val fullScreenBackCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            setFullScreen(false)
        }
    }

    // Dialogs bring the system bars back.
    private val windowFocusListener = ViewTreeObserver.OnWindowFocusChangeListener { hasFocus ->
        if (hasFocus && fullScreenBackCallback.isEnabled) {
            showSystemBars(false)
        }
    }

    private var progressLine: ViewerProgressLine? = null

    private val hidePagePopupRunnable = Runnable { binding.pagePopup.isVisible = false }

    // The page number follows scrolling, which the editor does by drawing again.
    private val pagePreDrawListener = ViewTreeObserver.OnPreDrawListener {
        updatePage()
        true
    }

    // The text is read until it is tapped twice. A new document starts out being edited.
    private val isEditing: Boolean
        get() = viewModel.isEditing.value

    // Going back returns to reading, except for a document that has no file yet.
    private val canLeaveEditing: Boolean
        get() = isEditing && viewModel.file.value != null

    /** The text of the document, which is not what is shown in the joined view. */
    private val documentText: String
        get() = viewModel.sourceContent?.toString() ?: editorText

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setHasOptionsMenu(true)

        lifecycleScope.launchWhenStarted {
            onBackPressedCallback = object : OnBackPressedCallback(false) {
                override fun handleOnBackPressed() {
                    when {
                        !canLeaveEditing ->
                            ConfirmCloseDialogFragment.show(this@TextEditorFragment)
                        viewModel.isTextChanged.value -> showSaveChangesDialog()
                        else -> leaveEditing()
                    }
                }
            }
            launch {
                viewModel.isTextChanged.collect { updateBackCallback() }
            }
            launch { viewModel.isEditing.collect { updateBackCallback() } }
            launch { viewModel.file.collect { updateBackCallback() } }
            addOnBackPressedCallback(onBackPressedCallback)
            addOnBackPressedCallback(fullScreenBackCallback)
            // Added later, so that going back closes the find bar first.
            addOnBackPressedCallback(findBarBackPressedCallback)

            launch { viewModel.file.collect { updateTitle() } }
            launch { viewModel.format.collect { onFormatChanged() } }
            launch { viewModel.readCharset.collect { updateMenu() } }
            launch { viewModel.textState.collect { onTextStateChanged(it) } }
            launch { viewModel.isTextChanged.collect { onIsTextChangedChanged(it) } }
            launch { viewModel.writeFileState.collect { onWriteFileStateChanged(it) } }
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View =
        TextEditorFragmentBinding.inflate(inflater, container, false)
            .also { binding = it }
            .root

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        if (!isNewDocument && args.intent.extraPath == null) {
            // TODO: Show a toast.
            finish()
            return
        }

        val activity = requireActivity() as AppCompatActivity
        activity.lifecycleScope.launchWhenCreated {
            activity.setSupportActionBar(binding.toolbar)
            // The name of the file is not shown, so that someone nearby does not read it.
            activity.supportActionBar!!.setDisplayShowTitleEnabled(false)
            activity.supportActionBar!!.setDisplayHomeAsUpEnabled(true)
            activity.showModifiedMark(viewModel.isTextChanged.value)
        }

        preferences = TextEditorPreferences(requireContext())
        findBar = TextFindBar(binding.findBar, binding.textEdit, { !isEditing }) {
            findBarBackPressedCallback.isEnabled = it
        }

        // TODO: Move reload-prevent here so that we can also handle save-as, etc. Or maybe just get
        //  rid of the mPathLiveData in TextEditorViewModel.
        setUpEditor()
        applyViewOptions()
        // TODO: Request storage permission if not granted.
    }

    /**
     * The editor lays out and draws only what is on the screen, which keeps large files fast (a
     * TextView measures the whole text at once).
     */
    private fun setUpEditor() {
        val editor = binding.textEdit
        // Without room after the last line, the page count matches what there is to read.
        editor.setVerticalExtraSpaceFactor(0f)
        editor.viewTreeObserver.addOnPreDrawListener(pagePreDrawListener)
        editor.viewTreeObserver.addOnWindowFocusChangeListener(windowFocusListener)
        binding.pageText.setOnClickListener { showGoToPageDialog() }
        binding.popupPageText.setOnClickListener { showGoToPageDialog() }
        binding.popupExitText.setOnClickListener { setFullScreen(false) }
        editor.setHighlightCurrentLine(false)
        editor.setHighlightBracketPair(false)
        editor.setBlockLineEnabled(false)
        editor.setCursorAnimationEnabled(false)
        // Pinching with two fingers changes the text size.
        editor.setScaleTextSizes(
            spToPx(TextEditorPreferences.MIN_TEXT_SIZE_SP),
            spToPx(TextEditorPreferences.MAX_TEXT_SIZE_SP)
        )
        // The view model keeps the text itself across recreation, however large it is.
        viewModel.editorContent?.let {
            isSettingText = true
            editor.setText(it, true, null)
            isSettingText = false
            pendingScrollOffset = viewModel.editorTopOffset
        }
        editor.setEditable(isEditing)
        // While reading, a tap near the left or right edge turns the page, and two taps elsewhere
        // start editing there instead of selecting a word.
        editor.subscribeEvent(ClickEvent::class.java) { event, _ ->
            // A tap while some text is selected only takes the selection away.
            if (!isEditing && !editor.cursor.isSelected) {
                event.intercept()
                onReadingTap(event.x)
            }
        }
        // The second tap of a quick pair comes here, so it turns a page as well at the edges.
        editor.subscribeEvent(DoubleClickEvent::class.java) { event, _ ->
            if (!isEditing) {
                event.intercept()
                if (pageDirectionAt(event.x) != 0) {
                    onReadingTap(event.x)
                } else {
                    val offset = event.index
                    editor.post { enterEditing(offset) }
                }
            }
        }
        editor.subscribeEvent(ContentChangeEvent::class.java) { _, _ -> onEditorTextChanged() }
        editor.subscribeEvent(LayoutStateChangeEvent::class.java) { _, _ -> applyPendingScroll() }
        editor.doOnLayout { editor.post { applyPendingScroll() } }
    }

    private fun onEditorTextChanged() {
        // Might happen if the animation is running and user is quick enough.
        if (isSettingText || viewModel.textState.value !is DataState.Success) {
            return
        }
        viewModel.isTextChanged.value = true
    }

    override fun onPause() {
        super.onPause()

        syncTextSize()
        saveReadingPosition()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)

        viewModel.editorContent = binding.textEdit.text
        viewModel.editorTopOffset = currentTopOffset()
    }

    override fun onDestroyView() {
        super.onDestroyView()

        binding.pagePopup.removeCallbacks(hidePagePopupRunnable)
        progressLine?.remove()
        progressLine = null
        binding.textEdit.viewTreeObserver.removeOnPreDrawListener(pagePreDrawListener)
        binding.textEdit.viewTreeObserver.removeOnWindowFocusChangeListener(windowFocusListener)
        binding.textEdit.release()
    }

    override fun onCreateOptionsMenu(menu: Menu, inflater: MenuInflater) {
        super.onCreateOptionsMenu(menu, inflater)

        inflater.inflate(R.menu.text_editor, menu)
        ViewerNight.addMenuItem(requireActivity() as AppCompatActivity, menu)
        ViewerWood.addMenuItem(requireActivity() as AppCompatActivity, menu)
        me.zhanghai.android.files.viewer.FileInfoMenu.addTo(
            menu, requireActivity() as AppCompatActivity
        ) { viewModel.file.value }
        ViewerPaging.addMenuItem(requireContext(), menu)
        this.menu = menu
    }

    override fun onPrepareOptionsMenu(menu: Menu) {
        super.onPrepareOptionsMenu(menu)

        updateMenu()
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (ViewerNight.onMenuItem(requireActivity() as AppCompatActivity, item)) {
            applyTextColor()
            return true
        }
        val appActivity = requireActivity() as AppCompatActivity
        if (ViewerWood.onMenuItem(appActivity, item, null) {
            ViewerNight.apply(
                appActivity, ViewerNight.isNativeNight(appActivity),
                appActivity.findViewById(android.R.id.content)
            )
            applyTextColor()
        }) {
            return true
        }
        when (item.itemId) {
            R.id.action_save -> save()
            R.id.action_undo -> binding.textEdit.undo()
            R.id.action_redo -> binding.textEdit.redo()
            R.id.action_new -> openInEditor(TextEditorActivity.createNewIntent(currentDirectory))
            R.id.action_open -> openFileLauncher.launch(listOf(MimeType.ANY))
            R.id.action_save_as -> saveAs()
            R.id.action_print -> printText()
            R.id.action_find -> findBar.show()
            R.id.action_go_to_line -> showGoToLineDialog()
            R.id.action_bookmarks -> showBookmarksDialog()
            R.id.action_convert_epub ->
                viewModel.file.value?.let { TextToEpub.start(requireContext(), lifecycleScope, it) }
            R.id.action_select_all -> {
                binding.textEdit.requestFocus()
                binding.textEdit.selectAll()
            }
            R.id.action_insert_date_time -> insertDateTime()
            R.id.action_word_wrap -> {
                preferences.isWordWrap = !preferences.isWordWrap
                refreshViewOptions()
            }
            R.id.action_reflow -> toggleJoinedView()
            R.id.action_text_larger ->
                changeTextSize(TextEditorPreferences.TEXT_SIZE_STEP_SP)
            R.id.action_text_smaller ->
                changeTextSize(-TextEditorPreferences.TEXT_SIZE_STEP_SP)
            R.id.action_font -> fontPicker.show()
            R.id.action_full_screen -> setFullScreen(true)
            R.id.action_volume_paging, R.id.action_one_hand ->
                ViewerPaging.toggle(requireContext(), item)
            R.id.action_keep_screen_on -> {
                preferences.isKeepScreenOn = !preferences.isKeepScreenOn
                refreshViewOptions()
            }
            R.id.action_line_number -> {
                preferences.isLineNumber = !preferences.isLineNumber
                refreshViewOptions()
            }
            R.id.action_monospace -> {
                preferences.isMonospace = !preferences.isMonospace
                refreshViewOptions()
            }
            R.id.action_reload -> onReload()
            R.id.action_read_auto -> readAs(null)
            R.id.action_read_utf8 -> readAs(StandardCharsets.UTF_8)
            R.id.action_read_korean -> readAs(TextFormat.koreanCharset)
            R.id.action_read_utf16 -> readAs(StandardCharsets.UTF_16LE)
            R.id.action_read_other -> showCharsetDialog()
            R.id.action_save_utf8 -> setSaveCharset(StandardCharsets.UTF_8, false)
            R.id.action_save_utf8_bom -> setSaveCharset(StandardCharsets.UTF_8, true)
            R.id.action_save_korean -> setSaveCharset(TextFormat.koreanCharset, false)
            R.id.action_save_utf16 -> setSaveCharset(StandardCharsets.UTF_16LE, true)
            R.id.action_line_ending_crlf -> setLineEnding(LineEnding.CRLF)
            R.id.action_line_ending_lf -> setLineEnding(LineEnding.LF)
            else -> return super.onOptionsItemSelected(item)
        }
        return true
    }

    /** The volume buttons turn pages only while reading; editing keeps them for the volume. */
    fun onKeyEvent(event: KeyEvent): Boolean =
        ViewerPaging.onKeyEvent(
            requireContext(), event,
            !isEditing && viewModel.textState.value is DataState.Success
        ) {
            turnPage(it)
            if (fullScreenBackCallback.isEnabled) {
                showPagePopup()
            }
        }

    fun onSupportNavigateUp(): Boolean {
        if (onBackPressedCallback.isEnabled) {
            onBackPressedCallback.handleOnBackPressed()
            return true
        }
        return false
    }

    override fun finish() {
        requireActivity().finish()
    }

    private val fileName: String
        get() = viewModel.file.value?.fileName?.toString()
            ?: getString(R.string.notepad_untitled)

    private val currentDirectory: Path?
        get() {
            val file = viewModel.file.value
            if (file != null) {
                // Files handed over by other apps don't have a folder that we can browse.
                return if (file.toUri().scheme == "content") null else file.parent
            }
            return args.intent.getStringExtra(TextEditorActivity.EXTRA_DIRECTORY_URI)
                ?.let { Paths.get(URI(it)) }
        }

    private fun openInEditor(intent: Intent) {
        // Nothing is lost by replacing an empty new document.
        val isEmptyNewDocument =
            viewModel.file.value == null && !viewModel.isTextChanged.value
        startActivitySafe(intent)
        if (isEmptyNewDocument) {
            finish()
        }
    }

    private fun onTextStateChanged(state: DataState<String>) {
        updateTitle()
        when (state) {
            is DataState.Loading -> {
                binding.progress.fadeInUnsafe()
                binding.errorText.fadeOutUnsafe()
                binding.textEdit.fadeOutUnsafe()
            }
            is DataState.Success -> {
                binding.progress.fadeOutUnsafe()
                binding.errorText.fadeOutUnsafe()
                binding.textEdit.fadeInUnsafe()
                if (!viewModel.isTextChanged.value) {
                    setText(state.data)
                    restoreReadingPosition()
                }
                if (state.data.length > LARGE_TEXT_LENGTH && !isLargeFileNoticeShown) {
                    isLargeFileNoticeShown = true
                    showToast(R.string.notepad_large_file)
                }
            }
            is DataState.Error -> {
                state.throwable.printStackTrace()
                binding.progress.fadeOutUnsafe()
                binding.errorText.fadeInUnsafe()
                val throwable = state.throwable
                binding.errorText.text = if (throwable is TextFileTooLargeException) {
                    val context = requireContext()
                    getString(
                        R.string.notepad_file_too_large_format,
                        Formatter.formatFileSize(context, throwable.size),
                        Formatter.formatFileSize(context, throwable.maxSize)
                    )
                } else {
                    throwable.toString()
                }
                binding.textEdit.fadeOutUnsafe()
            }
        }
        updateMenu()
        updateFullScreen()
    }

    private fun updateBackCallback() {
        onBackPressedCallback.isEnabled = viewModel.isTextChanged.value || canLeaveEditing
    }

    /** @param shownOffset where the screen was tapped */
    private fun enterEditing(shownOffset: Int) {
        if (viewModel.textState.value !is DataState.Success || isEditing) {
            return
        }
        val offset = toDocumentOffset(shownOffset)
        val wasJoined = isJoinedView
        viewModel.isEditing.value = true
        val editor = binding.textEdit
        if (wasJoined) {
            showSourceView()
        } else {
            editor.setEditable(true)
        }
        val position = editor.text.indexer.getCharPosition(offset.coerceIn(0, editor.text.length))
        editor.setSelection(position.line, position.column, !wasJoined)
        if (wasJoined) {
            // The lines moved, so bring the tapped one to the top, clear of the keyboard.
            scrollToOffset(offset)
        }
        editor.post {
            editor.requestFocus()
            val inputMethodManager =
                requireContext().getSystemService(InputMethodManager::class.java)
            inputMethodManager.restartInput(editor)
            inputMethodManager.showSoftInput(editor, InputMethodManager.SHOW_IMPLICIT)
        }
        updateFullScreen()
        updateMenu()
    }

    private fun leaveEditing() {
        viewModel.isEditing.value = false
        // Also hides the keyboard.
        binding.textEdit.setEditable(false)
        if (preferences.isJoinLines) {
            showJoinedView(false)
        }
        updateFullScreen()
        updateMenu()
    }

    private fun setFullScreen(isFullScreen: Boolean) {
        preferences.isFullScreen = isFullScreen
        updateFullScreen()
        if (isFullScreen) {
            showToast(R.string.notepad_full_screen_hint)
        }
    }

    /** Full screen is for reading; editing needs the buttons, so they stay while doing that. */
    private fun updateFullScreen() {
        if (!this::binding.isInitialized || !this::preferences.isInitialized) {
            return
        }
        val isFullScreen = preferences.isFullScreen && !isEditing &&
            viewModel.textState.value is DataState.Success
        if (isFullScreen) {
            findBar.hide()
        }
        val wasFullScreen = fullScreenBackCallback.isEnabled
        fullScreenBackCallback.isEnabled = isFullScreen
        binding.toolbar.isVisible = !isFullScreen
        if (isFullScreen && progressLine == null) {
            progressLine = ViewerProgressLine(requireActivity())
        }
        progressLine?.isVisible = isFullScreen
        if (!isFullScreen) {
            binding.pagePopup.removeCallbacks(hidePagePopupRunnable)
            binding.pagePopup.isVisible = false
        }
        if (isFullScreen != wasFullScreen) {
            showSystemBars(!isFullScreen)
        }
    }

    private fun showSystemBars(isShown: Boolean) {
        val window = requireActivity().window
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        if (isShown) {
            controller.show(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    private fun showSaveChangesDialog() {
        ViewerDialogBuilder(requireContext())
            .setMessage(R.string.notepad_save_changes)
            .setPositiveButton(R.string.notepad_save_changes_save) { _, _ ->
                viewModel.isLeavingAfterSave = true
                save()
            }
            .setNegativeButton(R.string.discard) { _, _ -> discardChanges() }
            .setNeutralButton(android.R.string.cancel, null)
            .show()
    }

    private fun discardChanges() {
        pendingScrollOffset = currentTopOffset()
        viewModel.isEditing.value = false
        binding.textEdit.setEditable(false)
        // Reads the file again, which also brings back its encoding and line endings.
        reload()
        updateMenu()
    }

    private fun toggleJoinedView() {
        if (viewModel.textState.value !is DataState.Success) {
            return
        }
        preferences.isJoinLines = !preferences.isJoinLines
        if (preferences.isJoinLines) {
            showJoinedView(true)
        } else {
            showSourceView()
        }
        updateMenu()
    }

    /**
     * Shows the lines that were broken by force (as in many text files made for old screens)
     * joined, the way the conversion to EPUB does. This is only a way of looking at the file: the
     * text itself is kept as it is, and that is what gets saved.
     */
    private fun showJoinedView(isByUser: Boolean) {
        if (isEditing) {
            if (isByUser) {
                showToast(R.string.notepad_reflow_when_reading)
            }
            return
        }
        if (isJoinedView) {
            return
        }
        // Line breaks mean something in these, so they are never joined.
        if (isLineBasedFile(fileName)) {
            if (isByUser) {
                showToast(R.string.notepad_reflow_code)
            }
            return
        }
        val content = binding.textEdit.text
        val version = content.documentVersion
        lifecycleScope.launch {
            val source = content.toString()
            val joined = withContext(Dispatchers.Default) {
                val stats = TextToEpub.analyze(source)
                if (stats.isHardWrapped) {
                    TextToEpub.reflow(source, stats)
                } else {
                    TextToEpub.joinBrokenSentences(source, stats)
                }
            }
            // The text or the choice may have changed in the meantime.
            if (!preferences.isJoinLines || isEditing || isJoinedView ||
                binding.textEdit.text !== content ||
                content.documentVersion != version) {
                return@launch
            }
            if (joined == source) {
                if (isByUser) {
                    showToast(R.string.notepad_reflow_none)
                }
                return@launch
            }
            val offset = pendingScrollOffset ?: currentTopOffset()
            viewModel.sourceContent = content
            replaceEditorText(joined)
            binding.textEdit.setEditable(false)
            scrollToOffset(mapOffset(source, joined, offset))
            updateMenu()
        }
    }

    private fun showSourceView() {
        val source = viewModel.sourceContent ?: return
        val offset = toDocumentOffset(currentTopOffset())
        viewModel.sourceContent = null
        isSettingText = true
        // The same object, so that undo still works.
        binding.textEdit.setText(source, true, null)
        isSettingText = false
        binding.textEdit.setEditable(isEditing)
        scrollToOffset(offset)
    }

    /**
     * The place in [to] that matches [offset] in [from]. The two differ only in white space, so
     * counting the other characters finds it.
     */
    private fun mapOffset(from: CharSequence, to: CharSequence, offset: Int): Int {
        var count = 0
        for (index in 0..<offset.coerceIn(0, from.length)) {
            if (!from[index].isWhitespace()) {
                ++count
            }
        }
        var index = 0
        while (index < to.length && (count > 0 || to[index].isWhitespace())) {
            if (!to[index].isWhitespace()) {
                --count
            }
            ++index
        }
        return index
    }

    private fun toDocumentOffset(shownOffset: Int): Int {
        val source = viewModel.sourceContent ?: return shownOffset
        return mapOffset(editorText, source.toString(), shownOffset)
    }

    private fun toShownOffset(documentOffset: Int): Int {
        val source = viewModel.sourceContent ?: return documentOffset
        return mapOffset(source.toString(), editorText, documentOffset)
    }

    /** Whether [name] is source code, a build or settings file, or a table or log. */
    private fun isLineBasedFile(name: String): Boolean {
        val lowerName = name.lowercase(Locale.ROOT)
        return lowerName in LINE_BASED_NAMES ||
            lowerName.substringAfterLast('.', "") in LINE_BASED_EXTENSIONS
    }

    private fun setText(text: String?) {
        // This is also called after saving because we'll be updating our state of the unchanged
        // text, but we don't want to call TextView.setText() again which resets things like cursor
        // position.
        val newText = text.orEmpty()
        if (documentText != newText) {
            viewModel.sourceContent = null
            replaceEditorText(newText)
            binding.textEdit.setEditable(isEditing)
            binding.textEdit.post { applyPendingScroll() }
        }
        viewModel.isTextChanged.value = false
        if (preferences.isJoinLines) {
            showJoinedView(false)
        }
    }

    private fun replaceEditorText(text: String) {
        isSettingText = true
        binding.textEdit.setText(text)
        isSettingText = false
    }

    private fun onIsTextChangedChanged(changed: Boolean) {
        updateTitle()
    }

    private fun updateTitle() {
        val changed = viewModel.isTextChanged.value
        requireActivity().title = getString(
            if (changed) {
                R.string.text_editor_title_changed_format
            } else {
                R.string.text_editor_title_format
            }, fileName
        )
        (requireActivity() as AppCompatActivity).showModifiedMark(changed)
        updateMenu()
    }

    private fun onFormatChanged() {
        updateMenu()
    }

    private fun updateMenu() {
        val menu = menu ?: return
        val isLoaded = viewModel.textState.value is DataState.Success
        val isReady = isLoaded && viewModel.writeFileState.value.isReady
        menu.findItem(R.id.action_save).isEnabled = isReady
        menu.findItem(R.id.action_save).setIcon(
            if (viewModel.isTextChanged.value) {
                R.drawable.save_modified_icon_24dp
            } else {
                R.drawable.save_icon_control_normal_24dp
            }
        )
        menu.findItem(R.id.action_save_as).isEnabled = isReady
        menu.findItem(R.id.action_print).isEnabled = isLoaded
        menu.findItem(R.id.action_reload).isEnabled = viewModel.file.value != null
        menu.findItem(R.id.action_convert_epub).isEnabled =
            viewModel.file.value?.toUri()?.scheme != "content" && viewModel.file.value != null
        menu.findItem(R.id.action_read_as).isEnabled = viewModel.file.value != null
        if (!this::preferences.isInitialized) {
            return
        }
        menu.findItem(R.id.action_word_wrap).isChecked = preferences.isWordWrap
        menu.findItem(R.id.action_monospace).isChecked = preferences.isMonospace
        menu.findItem(R.id.action_line_number).isChecked = preferences.isLineNumber
        menu.findItem(R.id.action_keep_screen_on).isChecked = preferences.isKeepScreenOn
        menu.findItem(R.id.action_reflow).isChecked = preferences.isJoinLines
        menu.findItem(R.id.action_full_screen).isVisible = isLoaded && !isEditing
        menu.findItem(R.id.action_undo).isVisible = isEditing
        menu.findItem(R.id.action_redo).isVisible = isEditing
        menu.findItem(R.id.action_insert_date_time).isEnabled = isEditing
        val readCharset = viewModel.readCharset.value
        val readItemId = when (readCharset) {
            null -> R.id.action_read_auto
            StandardCharsets.UTF_8 -> R.id.action_read_utf8
            TextFormat.koreanCharset -> R.id.action_read_korean
            StandardCharsets.UTF_16LE -> R.id.action_read_utf16
            else -> R.id.action_read_other
        }
        menu.findItem(readItemId).isChecked = true
        val format = viewModel.format.value
        val saveItemId = when (format.charset) {
            StandardCharsets.UTF_8 ->
                if (format.hasBom) R.id.action_save_utf8_bom else R.id.action_save_utf8
            TextFormat.koreanCharset -> R.id.action_save_korean
            StandardCharsets.UTF_16LE -> R.id.action_save_utf16
            else -> null
        }
        for (itemId in SAVE_CHARSET_ITEM_IDS) {
            menu.findItem(itemId).isChecked = itemId == saveItemId
        }
        menu.findItem(R.id.action_line_ending_crlf).isChecked =
            format.lineEnding == LineEnding.CRLF
        menu.findItem(R.id.action_line_ending_lf).isChecked = format.lineEnding == LineEnding.LF
    }

    /**
     * The theme's text colour is dark in the light theme, which cannot be read on the wood
     * picture. With the wood on and the page not darkened, the text is white; in night mode the
     * inverted view already turns the dark text light, and the dark app theme has light text.
     */
    private fun applyTextColor() {
        val activity = requireActivity() as AppCompatActivity
        val lightOnWood = ViewerWood.isOn(activity) &&
            !ViewerNight.isNativeNight(activity) &&
            !me.zhanghai.android.files.theme.night.NightModeHelper.isInNightMode(activity)
        val textColor = if (lightOnWood) {
            android.graphics.Color.WHITE
        } else {
            activity.getColorByAttr(android.R.attr.textColorPrimary)
        }
        val accentColor = activity.getColorByAttr(androidx.appcompat.R.attr.colorAccent)
        val selectionColor = if (lightOnWood) {
            0x66FFFFFF
        } else {
            (accentColor and 0x00FFFFFF) or 0x55000000
        }
        val scheme = EditorColorScheme()
        // Transparent, so that the window background shows through.
        scheme.setColor(EditorColorScheme.WHOLE_BACKGROUND, android.graphics.Color.TRANSPARENT)
        scheme.setColor(EditorColorScheme.CURRENT_LINE, android.graphics.Color.TRANSPARENT)
        scheme.setColor(EditorColorScheme.TEXT_NORMAL, textColor)
        scheme.setColor(EditorColorScheme.TEXT_SELECTED, textColor)
        scheme.setColor(EditorColorScheme.NON_PRINTABLE_CHAR, textColor)
        scheme.setColor(EditorColorScheme.SELECTED_TEXT_BACKGROUND, selectionColor)
        scheme.setColor(EditorColorScheme.SELECTION_INSERT, accentColor)
        scheme.setColor(EditorColorScheme.SELECTION_HANDLE, accentColor)
        val faintColor = (textColor and 0x00FFFFFF) or 0x99000000.toInt()
        scheme.setColor(EditorColorScheme.LINE_NUMBER, faintColor)
        scheme.setColor(EditorColorScheme.LINE_NUMBER_CURRENT, textColor)
        scheme.setColor(EditorColorScheme.LINE_NUMBER_BACKGROUND, android.graphics.Color.TRANSPARENT)
        scheme.setColor(EditorColorScheme.LINE_DIVIDER, (textColor and 0x00FFFFFF) or 0x33000000)
        binding.textEdit.setColorScheme(scheme)
    }

    private fun applyViewOptions() {
        val editor = binding.textEdit
        applyTextColor()
        editor.setTextSize(preferences.textSizeSp.toFloat())
        // A font the person chose wins over the monospace choice, which wins over the one that
        // comes with the app.
        val context = requireContext()
        val isMonospace = preferences.isMonospace
        val font = if (isMonospace && !ViewerFonts.isChosen(context, "text")) {
            null
        } else {
            ViewerFonts.typeface(context, "text")
        }
        editor.setTypefaceText(
            font ?: if (isMonospace) Typeface.MONOSPACE else AppFont.systemTypeface
        )
        editor.setWordwrap(preferences.isWordWrap)
        editor.setLineNumberEnabled(preferences.isLineNumber)
        editor.keepScreenOn = preferences.isKeepScreenOn
        updateMenu()
    }

    private fun spToPx(sp: Int): Float =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP, sp.toFloat(), resources.displayMetrics
        )

    /** Remembers the size that pinching left the text at. */
    private fun syncTextSize() {
        val size = (binding.textEdit.textSizePx / spToPx(1)).roundToInt()
        if (size != preferences.textSizeSp) {
            preferences.textSizeSp = size
        }
    }

    private fun refreshViewOptions() {
        syncTextSize()
        applyViewOptions()
    }

    private fun changeTextSize(delta: Int) {
        syncTextSize()
        preferences.textSizeSp += delta
        applyViewOptions()
    }

    private fun onReload() {
        if (viewModel.isTextChanged.value) {
            ConfirmReloadDialogFragment.show(this)
        } else {
            reload()
        }
    }

    override fun reload() {
        viewModel.isTextChanged.value = false
        viewModel.reload()
    }

    private fun readAs(charset: Charset?) {
        if (viewModel.isTextChanged.value) {
            showToast(R.string.notepad_save_before_reading)
            return
        }
        viewModel.readCharset.value = charset
    }

    private fun showCharsetDialog() {
        val charsets = Charset.availableCharsets().values.toList()
        ViewerDialogBuilder(requireContext())
            .setTitle(R.string.notepad_read_as)
            .setItems(charsets.map { it.displayName() }.toTypedArray<CharSequence>()) { _, which ->
                readAs(charsets[which])
            }
            .show()
    }

    private fun setSaveCharset(charset: Charset, hasBom: Boolean) {
        setSaveFormat(viewModel.format.value.copy(charset = charset, hasBom = hasBom))
    }

    private fun setLineEnding(lineEnding: LineEnding) {
        setSaveFormat(viewModel.format.value.copy(lineEnding = lineEnding))
    }

    private fun setSaveFormat(format: TextFormat) {
        if (viewModel.textState.value !is DataState.Success || format == viewModel.format.value) {
            return
        }
        viewModel.isTextChanged.value = true
        viewModel.format.value = format
    }

    private fun save() {
        val file = viewModel.file.value
        if (file != null) {
            write(file)
        } else {
            saveAs()
        }
    }

    private fun saveAs() {
        val directory = currentDirectory ?: Settings.FILE_LIST_DEFAULT_DIRECTORY.valueCompat
        saveAsLauncher.launch(Triple(MimeType.TEXT_PLAIN, fileName, directory))
    }

    private fun write(file: Path) {
        // Writing before the text is loaded would replace the file with nothing.
        if (viewModel.textState.value !is DataState.Success ||
            !viewModel.writeFileState.value.isReady) {
            return
        }
        val text = documentText
        if (!viewModel.format.value.canEncode(text)) {
            viewModel.isLeavingAfterSave = false
            showToast(R.string.notepad_cannot_encode)
            return
        }
        runWithRemoteWrite(listOf(file)) { viewModel.writeFile(file, text, requireContext()) }
    }

    private fun onWriteFileStateChanged(state: ActionState<Pair<Path, String>, Unit>) {
        when (state) {
            is ActionState.Ready, is ActionState.Running -> updateMenu()
            is ActionState.Success -> {
                showToast(R.string.text_editor_save_success)
                viewModel.finishWritingFile()
                viewModel.isTextChanged.value = false
                updateTitle()
                if (viewModel.isLeavingAfterSave) {
                    viewModel.isLeavingAfterSave = false
                    leaveEditing()
                }
            }
            // The error will be toasted by service so we should never show it in UI.
            is ActionState.Error -> {
                viewModel.isLeavingAfterSave = false
                viewModel.finishWritingFile()
            }
        }
    }

    private fun printText() {
        if (viewModel.textState.value !is DataState.Success) {
            return
        }
        // What is on the screen, including changes that haven't been saved.
        val text = editorText
        if (text.isEmpty()) {
            showToast(R.string.notepad_nothing_to_print)
            return
        }
        if (text.length > LARGE_PRINT_LENGTH) {
            ViewerDialogBuilder(requireContext())
                .setMessage(R.string.notepad_print_large)
                .setPositiveButton(R.string.notepad_print) { _, _ -> startPrinting(text) }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        } else {
            startPrinting(text)
        }
    }

    private fun startPrinting(text: String) {
        TextPrinter.print(requireActivity(), fileName, text, preferences.isMonospace)
    }

    private fun showGoToLineDialog() {
        val firstLine = binding.textEdit.firstVisibleLine + 1
        showNumberDialog(R.string.notepad_go_to_line, firstLine) { goToLine(it) }
    }

    private fun showNumberDialog(titleRes: Int, number: Int, onNumber: (Int) -> Unit) {
        val context = requireContext()
        val edit = EditText(context).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(number.toString())
            selectAll()
        }
        val margin = resources.getDimensionPixelSize(R.dimen.screen_edge_margin)
        val container = FrameLayout(context).apply {
            setPadding(margin, 0, margin, 0)
            addView(edit)
        }
        ViewerDialogBuilder(context)
            .setTitle(titleRes)
            .setView(container)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                edit.text.toString().toIntOrNull()?.let { onNumber(it) }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        edit.requestFocus()
    }

    /** A page is what fits on the screen, in whole rows. */
    private val pageHeight: Int
        get() {
            val editor = binding.textEdit
            val rowHeight = editor.rowHeight.coerceAtLeast(1)
            return (editor.height / rowHeight).coerceAtLeast(1) * rowHeight
        }

    private val pageCount: Int
        get() {
            val editor = binding.textEdit
            if (editor.scrollMaxY <= 0) {
                return 1
            }
            return (editor.scrollMaxY + editor.height + pageHeight - 1) / pageHeight
        }

    private val currentPage: Int
        get() {
            val editor = binding.textEdit
            val count = pageCount
            // The last page is usually shorter, so reaching the end counts as being on it.
            return if (count > 1 && editor.offsetY >= editor.scrollMaxY) {
                count
            } else {
                (editor.offsetY / pageHeight + 1).coerceIn(1, count)
            }
        }

    private fun updatePage() {
        if (binding.textEdit.height == 0 || viewModel.textState.value !is DataState.Success) {
            return
        }
        val editor = binding.textEdit
        progressLine?.fraction =
            if (editor.scrollMaxY > 0) editor.offsetY.toFloat() / editor.scrollMaxY else 1f
        val label = getString(R.string.notepad_page_format, currentPage, pageCount)
        if (binding.pageText.text.toString() != label) {
            binding.pageText.text = label
        }
        if (binding.popupPageText.text.toString() != label) {
            binding.popupPageText.text = label
        }
    }

    private fun showGoToPageDialog() {
        if (binding.textEdit.height == 0 || viewModel.textState.value !is DataState.Success) {
            return
        }
        showNumberDialog(R.string.notepad_go_to_page, currentPage) { goToPage(it) }
    }

    private fun goToPage(page: Int) {
        scrollToTop((page.coerceIn(1, pageCount) - 1).toLong() * pageHeight)
    }

    /** @param direction -1 for the page before, 1 for the next one */
    private fun turnPage(direction: Int) {
        val editor = binding.textEdit
        val rowHeight = editor.rowHeight.coerceAtLeast(1)
        // By a screenful from here, to the start of a row.
        val top = editor.offsetY + direction * pageHeight.toLong()
        scrollToTop(top / rowHeight * rowHeight)
    }

    private fun scrollToTop(top: Long) {
        val editor = binding.textEdit
        val clampedTop = top.coerceIn(0, editor.scrollMaxY.coerceAtLeast(0).toLong()).toInt()
        pendingScrollOffset = null
        editor.scroller.forceFinished(true)
        editor.scroller.startScroll(
            editor.offsetX, editor.offsetY, 0, clampedTop - editor.offsetY, 0
        )
        editor.invalidate()
    }

    private fun pageDirectionAt(x: Float): Int {
        val width = binding.textEdit.width
        return when {
            x < width * PAGE_TAP_EDGE -> -1
            x > width * (1 - PAGE_TAP_EDGE) -> 1
            else -> return 0
        }.let { if (ViewerPaging.isOneHand(requireContext())) 1 else it }
    }

    private fun onReadingTap(x: Float) {
        val direction = pageDirectionAt(x)
        if (direction != 0) {
            turnPage(direction)
        }
        // In full screen there is no bar to show where one is.
        if (fullScreenBackCallback.isEnabled) {
            showPagePopup()
        }
    }

    private fun showPagePopup() {
        val popup = binding.pagePopup
        popup.isVisible = true
        popup.removeCallbacks(hidePagePopupRunnable)
        popup.postDelayed(hidePagePopupRunnable, PAGE_POPUP_MILLIS)
    }

    /** The offset of the first character of the topmost visible line. */
    private fun currentTopOffset(): Int {
        val editor = binding.textEdit
        return editor.text.getCharIndex(editor.firstVisibleLine, 0)
    }

    /** Brings the line of [offset] to the top, once the text is laid out. */
    private fun scrollToOffset(offset: Int) {
        pendingScrollOffset = offset
        binding.textEdit.post { applyPendingScroll() }
    }

    private fun applyPendingScroll() {
        val offset = pendingScrollOffset ?: return
        val editor = binding.textEdit
        // It isn't editable while it is still breaking lines, and reports back when done.
        if (editor.height == 0) {
            return
        }
        if (!isEditing) {
            editor.setEditable(true)
        }
        val isBusy = !editor.isEditable
        if (!isEditing) {
            editor.setEditable(false)
        }
        if (isBusy) {
            return
        }
        pendingScrollOffset = null
        val position = editor.text.indexer.getCharPosition(offset.coerceIn(0, editor.text.length))
        val top = (editor.getCharOffsetY(position.line, position.column) + editor.offsetY -
            editor.rowHeight).toInt().coerceAtLeast(0)
        editor.scroller.forceFinished(true)
        editor.scroller.startScroll(editor.offsetX, editor.offsetY, 0, top - editor.offsetY, 0)
        editor.invalidate()
    }

    private fun saveReadingPosition() {
        val key = fileKey ?: return
        if (!isPositionRestored) {
            return
        }
        val offset = toDocumentOffset(currentTopOffset())
        val canRemember = viewModel.file.value?.let {
            me.zhanghai.android.files.viewer.ReadingHistory.mayRemember(requireContext(), it)
        } ?: true
        if (canRemember) {
            readingStore.setPosition(key, offset)
        }
        val length = documentText.length
        val file = viewModel.file.value
        if (file != null && length > 0) {
            me.zhanghai.android.files.viewer.ReadingProgress.save(
                requireContext(), "text_reading", file, offset.toFloat() / length
            )
            me.zhanghai.android.files.viewer.ReadingHistory.record(
                requireContext(), file, offset.toFloat() / length
            )
        }
    }

    private fun restoreReadingPosition() {
        val key = fileKey ?: return
        if (isPositionRestored) {
            return
        }
        isPositionRestored = true
        val offset = readingStore.getPosition(key)
        if (offset <= 0) {
            return
        }
        scrollToOffset(toShownOffset(offset))
    }

    private fun showBookmarksDialog() {
        val key = fileKey ?: return
        val context = requireContext()
        val bookmarks = readingStore.getBookmarks(key)
        val length = documentText.length.coerceAtLeast(1)
        val labels = bookmarks.map {
            val percent = (it.offset.toLong() * 100 / length).toInt()
            "$percent%  ${it.snippet}"
        }.toTypedArray()
        val builder = ViewerDialogBuilder(context)
            .setTitle(R.string.notepad_bookmarks)
            .setPositiveButton(R.string.notepad_bookmark_add) { _, _ -> addBookmark() }
            .setNegativeButton(android.R.string.cancel, null)
        if (bookmarks.isEmpty()) {
            builder.setMessage(R.string.notepad_bookmark_empty)
        } else {
            builder.setItems(labels) { _, which -> jumpTo(bookmarks[which].offset) }
        }
        val dialog = builder.show()
        if (bookmarks.isNotEmpty()) {
            dialog.listView.setOnItemLongClickListener { _, _, position, _ ->
                val bookmark = bookmarks[position]
                ViewerDialogBuilder(context)
                    .setMessage(R.string.notepad_bookmark_delete_message)
                    .setPositiveButton(R.string.notepad_bookmark_delete) { _, _ ->
                        readingStore.removeBookmark(key, bookmark)
                        dialog.dismiss()
                        showBookmarksDialog()
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
                true
            }
        }
    }

    private fun addBookmark() {
        val key = fileKey ?: return
        val content = binding.textEdit.text
        val offset = currentTopOffset().coerceIn(0, content.length)
        val snippet = content.substring(offset, minOf(content.length, offset + 40))
            .replace(Regex("\\s+"), " ").trim()
        readingStore.addBookmark(
            key, TextBookmark(toDocumentOffset(offset), snippet, System.currentTimeMillis())
        )
        showToast(R.string.notepad_bookmark_added)
    }

    private fun jumpTo(offset: Int) {
        scrollToOffset(toShownOffset(offset))
    }

    private fun goToLine(line: Int) {
        val editor = binding.textEdit
        editor.requestFocus()
        editor.setSelection((line - 1).coerceIn(0, editor.text.lineCount - 1), 0)
    }

    private fun insertDateTime() {
        if (viewModel.textState.value !is DataState.Success || !isEditing) {
            return
        }
        val dateTime = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date())
        val editor = binding.textEdit
        val start = editor.cursor.left
        editor.text.replace(start, editor.cursor.right, dateTime)
        val position = editor.text.indexer.getCharPosition(start + dateTime.length)
        editor.setSelection(position.line, position.column)
    }

    @Parcelize
    class Args(val intent: Intent) : ParcelableArgs

    companion object {
        // In characters. Beyond this, loading and saving take a noticeable while.
        private const val PAGE_TAP_EDGE = 0.25f
        private const val PAGE_POPUP_MILLIS = 2500L
        private const val LARGE_TEXT_LENGTH = 5_000_000

        // In characters. Beyond this, printing takes long enough to ask first.
        private const val LARGE_PRINT_LENGTH = 500_000

        private val LINE_BASED_EXTENSIONS = setOf(
            // Source code
            "c", "h", "cpp", "cc", "cxx", "hpp", "hh", "hxx", "inl", "ino", "s", "asm", "cs",
            "java", "kt", "kts", "py", "js", "ts", "go", "rs", "swift", "php", "rb", "lua", "sql",
            "sh", "bat", "cmd", "ps1", "v", "sv", "vhd",
            // Build and settings
            "mk", "mak", "cmake", "gradle", "ld", "icf", "sct", "dts", "dtsi", "overlay", "conf",
            "cfg", "ini", "properties", "toml", "yml", "yaml", "json", "xml", "html", "htm", "css",
            // Tables, logs and firmware
            "csv", "tsv", "log", "map", "lst", "hex", "srec", "diff", "patch"
        )

        private val LINE_BASED_NAMES = setOf(
            "makefile", "cmakelists.txt", "kconfig", ".gitignore"
        )

        private val SAVE_CHARSET_ITEM_IDS = intArrayOf(
            R.id.action_save_utf8, R.id.action_save_utf8_bom, R.id.action_save_korean,
            R.id.action_save_utf16
        )
    }
}
