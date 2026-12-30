/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.text

import me.zhanghai.android.files.viewer.ViewerDialogBuilder
import me.zhanghai.android.files.viewer.ViewerWood
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.text.TextUtils
import android.text.format.Formatter
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.doOnNextLayout
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import java8.nio.file.Path
import java8.nio.file.Paths
import kotlinx.coroutines.launch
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
import me.zhanghai.android.files.ui.ThemedFastScroller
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
        applyViewOptions()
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
    ) { path -> path?.let { write(it) } }

    private var isSettingText = false

    private var isLargeFileNoticeShown = false

    private val readingStore by lazy { TextReadingStore(requireContext()) }

    // Set once the saved reading position has been applied to the loaded text.
    private var isPositionRestored = false

    private val fileKey: String?
        get() = viewModel.file.value?.toUri()?.toString()

    private val updateStatusRunnable = Runnable { updateStatusNow() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setHasOptionsMenu(true)

        lifecycleScope.launchWhenStarted {
            onBackPressedCallback = object : OnBackPressedCallback(false) {
                override fun handleOnBackPressed() {
                    ConfirmCloseDialogFragment.show(this@TextEditorFragment)
                }
            }
            launch {
                viewModel.isTextChanged.collect {
                    onBackPressedCallback.isEnabled = viewModel.isTextChanged.value
                }
            }
            addOnBackPressedCallback(onBackPressedCallback)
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
            activity.supportActionBar!!.setDisplayHomeAsUpEnabled(true)
        }

        preferences = TextEditorPreferences(requireContext())
        findBar = TextFindBar(binding.findBar, binding.textEdit, binding.scrollView) {
            findBarBackPressedCallback.isEnabled = it
        }

        // TODO: Move reload-prevent here so that we can also handle save-as, etc. Or maybe just get
        //  rid of the mPathLiveData in TextEditorViewModel.
        ThemedFastScroller.create(binding.scrollView)
        applyViewOptions()
        setUpPinchZoom()
        // Manually save and restore state in view model to avoid TransactionTooLargeException.
        binding.textEdit.isSaveEnabled = false
        val textEditSavedState = viewModel.removeEditTextSavedState()
        if (textEditSavedState != null) {
            binding.textEdit.onRestoreInstanceState(textEditSavedState)
        }
        binding.textEdit.doAfterTextChanged {
            if (isSettingText) {
                return@doAfterTextChanged
            }
            // Might happen if the animation is running and user is quick enough.
            if (viewModel.textState.value !is DataState.Success) {
                return@doAfterTextChanged
            }
            findBar.clearHighlight()
            viewModel.isTextChanged.value = true
            updateStatus()
        }
        binding.textEdit.selectionChangedListener = {
            updateStatus()
            // Without word wrap, the view doesn't follow the cursor sideways by itself.
            if (!preferences.isWordWrap && binding.textEdit.hasFocus()) {
                binding.textEdit.post {
                    binding.textEdit.bringPointIntoView(binding.textEdit.selectionEnd)
                }
            }
        }

        // TODO: Request storage permission if not granted.
    }

    override fun onPause() {
        super.onPause()

        saveReadingPosition()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)

        viewModel.setEditTextSavedState(binding.textEdit.onSaveInstanceState())
    }

    override fun onCreateOptionsMenu(menu: Menu, inflater: MenuInflater) {
        super.onCreateOptionsMenu(menu, inflater)

        inflater.inflate(R.menu.text_editor, menu)
        ViewerNight.addMenuItem(requireActivity() as AppCompatActivity, menu)
        ViewerWood.addMenuItem(requireActivity() as AppCompatActivity, menu)
        me.zhanghai.android.files.viewer.FileInfoMenu.addTo(
            menu, requireActivity() as AppCompatActivity
        ) { viewModel.file.value }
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
            R.id.action_undo -> binding.textEdit.onTextContextMenuItem(android.R.id.undo)
            R.id.action_redo -> binding.textEdit.onTextContextMenuItem(android.R.id.redo)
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
                applyViewOptions()
            }
            R.id.action_reflow -> reflowLines()
            R.id.action_text_larger ->
                changeTextSize(TextEditorPreferences.TEXT_SIZE_STEP_SP)
            R.id.action_text_smaller ->
                changeTextSize(-TextEditorPreferences.TEXT_SIZE_STEP_SP)
            R.id.action_font -> fontPicker.show()
            R.id.action_monospace -> {
                preferences.isMonospace = !preferences.isMonospace
                applyViewOptions()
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
                updateStatus()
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
    }

    /**
     * Joins the lines that were broken by force (as in many text files made for old screens), the
     * way the conversion to EPUB does. The file is not changed until it is saved, and the change
     * can be taken back from the message that appears.
     */
    private fun reflowLines() {
        if (viewModel.textState.value !is DataState.Success) {
            return
        }
        val old = binding.textEdit.text.toString()
        val stats = TextToEpub.analyze(old)
        if (!stats.isHardWrapped) {
            android.widget.Toast.makeText(
                requireContext(), R.string.notepad_reflow_none, android.widget.Toast.LENGTH_SHORT
            ).show()
            return
        }
        val wasChanged = viewModel.isTextChanged.value
        isSettingText = true
        binding.textEdit.setText(TextToEpub.reflow(old, stats))
        isSettingText = false
        viewModel.isTextChanged.value = true
        updateStatus()
        com.google.android.material.snackbar.Snackbar.make(
            binding.root, R.string.notepad_reflow_done, 10000
        ).setAction(R.string.undo_action) {
            isSettingText = true
            binding.textEdit.setText(old)
            isSettingText = false
            viewModel.isTextChanged.value = wasChanged
            updateStatus()
        }.show()
    }

    private fun setText(text: String?) {
        // This is also called after saving because we'll be updating our state of the unchanged
        // text, but we don't want to call TextView.setText() again which resets things like cursor
        // position.
        if (binding.textEdit.text.toString() != text) {
            isSettingText = true
            binding.textEdit.setText(text)
            isSettingText = false
        }
        viewModel.isTextChanged.value = false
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
    }

    private fun onFormatChanged() {
        updateStatus()
        updateMenu()
    }

    private fun updateStatus() {
        val text = binding.textEdit.text ?: return
        binding.statusText.removeCallbacks(updateStatusRunnable)
        if (text.length > LARGE_TEXT_LENGTH) {
            // Counting lines takes a while here, so wait until typing or scrolling pauses.
            binding.statusText.postDelayed(updateStatusRunnable, STATUS_DELAY_MILLIS)
        } else {
            updateStatusNow()
        }
    }

    private fun updateStatusNow() {
        val text = binding.textEdit.text ?: return
        val position = binding.textEdit.selectionEnd.coerceIn(0, text.length)
        var line = 1
        var lineStart = 0
        // Copying in blocks is much faster than reading the editable text one character at a time.
        val buffer = CharArray(STATUS_BUFFER_SIZE)
        var start = 0
        while (start < position) {
            val end = minOf(start + buffer.size, position)
            TextUtils.getChars(text, start, end, buffer, 0)
            for (index in 0..<end - start) {
                if (buffer[index] == '\n') {
                    ++line
                    lineStart = start + index + 1
                }
            }
            start = end
        }
        val format = viewModel.format.value
        binding.statusText.text = getString(
            R.string.notepad_status_format, line, position - lineStart + 1, text.length,
            format.charsetLabel, format.lineEnding.label
        )
    }

    private fun updateMenu() {
        val menu = menu ?: return
        val isLoaded = viewModel.textState.value is DataState.Success
        val isReady = isLoaded && viewModel.writeFileState.value.isReady
        menu.findItem(R.id.action_save).isEnabled = isReady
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

    private var defaultTextColors: android.content.res.ColorStateList? = null

    /**
     * The theme's text colour is dark in the light theme, which cannot be read on the wood
     * picture. With the wood on and the page not darkened, the text is white; in night mode the
     * inverted view already turns the dark text light, and the dark app theme has light text.
     */
    private fun applyTextColor() {
        val activity = requireActivity() as AppCompatActivity
        val textEdit = binding.textEdit
        val defaults = defaultTextColors
            ?: textEdit.textColors.also { defaultTextColors = it }
        val lightOnWood = ViewerWood.isOn(activity) &&
            !ViewerNight.isNativeNight(activity) &&
            !me.zhanghai.android.files.theme.night.NightModeHelper.isInNightMode(activity)
        if (lightOnWood) {
            textEdit.setTextColor(android.graphics.Color.WHITE)
            textEdit.highlightColor = 0x66FFFFFF
        } else {
            textEdit.setTextColor(defaults)
        }
    }

    private fun applyViewOptions() {
        applyTextColor()
        binding.textEdit.setTextSize(TypedValue.COMPLEX_UNIT_SP, preferences.textSizeSp.toFloat())
        // A font the person chose wins over the monospace choice, which wins over the one that
        // comes with the app.
        val context = requireContext()
        val isMonospace = preferences.isMonospace
        val font = if (isMonospace && !ViewerFonts.isChosen(context, "text")) {
            null
        } else {
            ViewerFonts.typeface(context, "text")
        }
        binding.textEdit.typeface = font
            ?: if (isMonospace) Typeface.MONOSPACE else AppFont.systemTypeface
        val isWordWrap = preferences.isWordWrap
        binding.textEdit.setHorizontallyScrolling(!isWordWrap)
        if (isWordWrap) {
            binding.textEdit.scrollTo(0, 0)
        }
        updateMenu()
    }

    /** Two fingers on the text make the letters larger or smaller. */
    private fun setUpPinchZoom() {
        var startSize = 0
        var current = 0
        var factor = 1f
        var isCancelled = false
        val detector = ScaleGestureDetector(
            requireContext(),
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                    startSize = preferences.textSizeSp
                    current = startSize
                    factor = 1f
                    binding.textEdit.parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }

                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    factor *= detector.scaleFactor
                    val next = Math.round(startSize * factor).coerceIn(
                        TextEditorPreferences.MIN_TEXT_SIZE_SP,
                        TextEditorPreferences.MAX_TEXT_SIZE_SP
                    )
                    if (next != current) {
                        current = next
                        binding.textEdit.setTextSize(TypedValue.COMPLEX_UNIT_SP, next.toFloat())
                    }
                    return true
                }

                override fun onScaleEnd(detector: ScaleGestureDetector) {
                    preferences.textSizeSp = current
                }
            }
        )
        binding.textEdit.setOnTouchListener { view, event ->
            detector.onTouchEvent(event)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                    isCancelled = false
            }
            if (detector.isInProgress) {
                if (!isCancelled) {
                    // The text must not take the two fingers for a selection.
                    isCancelled = true
                    val cancel = MotionEvent.obtain(event)
                    cancel.action = MotionEvent.ACTION_CANCEL
                    view.onTouchEvent(cancel)
                    cancel.recycle()
                }
                true
            } else {
                false
            }
        }
    }

    private fun changeTextSize(delta: Int) {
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
        val text = binding.textEdit.text.toString()
        if (!viewModel.format.value.canEncode(text)) {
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
            }
            // The error will be toasted by service so we should never show it in UI.
            is ActionState.Error -> viewModel.finishWritingFile()
        }
    }

    private fun printText() {
        if (viewModel.textState.value !is DataState.Success) {
            return
        }
        // What is on the screen, including changes that haven't been saved.
        val text = binding.textEdit.text.toString()
        if (text.isEmpty()) {
            showToast(R.string.notepad_nothing_to_print)
            return
        }
        if (text.length > LARGE_TEXT_LENGTH) {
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
        val context = requireContext()
        val edit = EditText(context).apply { inputType = InputType.TYPE_CLASS_NUMBER }
        val margin = resources.getDimensionPixelSize(R.dimen.screen_edge_margin)
        val container = FrameLayout(context).apply {
            setPadding(margin, 0, margin, 0)
            addView(edit)
        }
        ViewerDialogBuilder(context)
            .setTitle(R.string.notepad_go_to_line)
            .setView(container)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                edit.text.toString().toIntOrNull()?.let { goToLine(it) }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        edit.requestFocus()
    }

    /** The offset of the first character of the topmost visible line. */
    private fun currentTopOffset(): Int {
        val layout = binding.textEdit.layout ?: return 0
        val y = (binding.scrollView.scrollY - binding.textEdit.paddingTop).coerceAtLeast(0)
        return layout.getLineStart(layout.getLineForVertical(y))
    }

    private fun saveReadingPosition() {
        val key = fileKey ?: return
        if (!isPositionRestored) {
            return
        }
        val offset = currentTopOffset()
        val canRemember = viewModel.file.value?.let {
            me.zhanghai.android.files.viewer.ReadingHistory.mayRemember(requireContext(), it)
        } ?: true
        if (canRemember) {
            readingStore.setPosition(key, offset)
        }
        val length = binding.textEdit.text?.length ?: 0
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
        binding.textEdit.doOnNextLayout {
            val layout = binding.textEdit.layout ?: return@doOnNextLayout
            val length = binding.textEdit.text?.length ?: 0
            val line = layout.getLineForOffset(offset.coerceIn(0, length))
            binding.scrollView.scrollTo(0, layout.getLineTop(line) + binding.textEdit.paddingTop)
        }
    }

    private fun showBookmarksDialog() {
        val key = fileKey ?: return
        val context = requireContext()
        val bookmarks = readingStore.getBookmarks(key)
        val length = binding.textEdit.text?.length?.coerceAtLeast(1) ?: 1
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
        val text = binding.textEdit.text?.toString() ?: return
        val offset = currentTopOffset().coerceIn(0, text.length)
        val snippet = text.substring(offset, minOf(text.length, offset + 40))
            .replace(Regex("\\s+"), " ").trim()
        readingStore.addBookmark(key, TextBookmark(offset, snippet, System.currentTimeMillis()))
        showToast(R.string.notepad_bookmark_added)
    }

    private fun jumpTo(offset: Int) {
        val length = binding.textEdit.text?.length ?: 0
        val line = binding.textEdit.layout?.getLineForOffset(offset.coerceIn(0, length)) ?: return
        val top = binding.textEdit.layout.getLineTop(line) + binding.textEdit.paddingTop
        binding.scrollView.scrollTo(0, top)
    }

    private fun goToLine(line: Int) {
        val text = binding.textEdit.text.toString()
        var offset = 0
        var current = 1
        while (current < line) {
            val index = text.indexOf('\n', offset)
            if (index < 0) {
                break
            }
            offset = index + 1
            ++current
        }
        binding.textEdit.requestFocus()
        binding.textEdit.setSelection(offset)
        findBar.scrollToOffset(offset)
    }

    private fun insertDateTime() {
        if (viewModel.textState.value !is DataState.Success) {
            return
        }
        val dateTime = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date())
        val start = binding.textEdit.selectionStart.coerceAtLeast(0)
        val end = binding.textEdit.selectionEnd.coerceAtLeast(0)
        binding.textEdit.text!!.replace(minOf(start, end), maxOf(start, end), dateTime)
    }

    @Parcelize
    class Args(val intent: Intent) : ParcelableArgs

    companion object {
        // In characters. Beyond this, the editor and printing become noticeably slower.
        private const val LARGE_TEXT_LENGTH = 500_000

        private const val STATUS_DELAY_MILLIS = 300L

        private const val STATUS_BUFFER_SIZE = 8192

        private val SAVE_CHARSET_ITEM_IDS = intArrayOf(
            R.id.action_save_utf8, R.id.action_save_utf8_bom, R.id.action_save_korean,
            R.id.action_save_utf16
        )
    }
}
