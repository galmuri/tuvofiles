/*
 * Copyright (c) 2018 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
import androidx.annotation.RequiresApi
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.content.res.AppCompatResources
import androidx.appcompat.widget.PopupMenu
import androidx.appcompat.widget.SearchView
import androidx.appcompat.widget.Toolbar
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.DrawableCompat
import androidx.core.graphics.drawable.IconCompat
import androidx.core.view.GravityCompat
import androidx.core.view.isVisible
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import androidx.core.view.updatePaddingRelative
import androidx.drawerlayout.widget.DrawerLayout
import androidx.fragment.app.Fragment
import androidx.fragment.app.commit
import androidx.core.view.doOnLayout
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import com.leinardi.android.speeddial.SpeedDialView
import java8.nio.file.LinkOption
import java8.nio.file.Path
import java8.nio.file.Paths
import me.zhanghai.android.files.remote.RemoteGuard
import me.zhanghai.android.files.remote.RemoteLockBar
import me.zhanghai.android.files.remote.runWithRemoteWrite
import me.zhanghai.android.files.provider.common.exists
import me.zhanghai.android.files.provider.common.resolveForeign
import me.zhanghai.android.files.trash.Trash
import me.zhanghai.android.files.trash.TrashOperations
import kotlin.math.roundToInt
import kotlinx.parcelize.Parcelize
import me.zhanghai.android.files.R
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import me.zhanghai.android.files.appmanager.SplitApkInstaller
import me.zhanghai.android.files.storage.CertificateTrustDialog
import me.zhanghai.android.files.app.application
import me.zhanghai.android.files.app.clipboardManager
import me.zhanghai.android.files.compat.checkSelfPermissionCompat
import me.zhanghai.android.files.compat.setGroupDividerEnabledCompat
import me.zhanghai.android.files.databinding.FileListFragmentAppBarIncludeBinding
import me.zhanghai.android.files.databinding.FileListFragmentBinding
import me.zhanghai.android.files.databinding.FileListFragmentBottomBarIncludeBinding
import me.zhanghai.android.files.databinding.FileListFragmentContentIncludeBinding
import me.zhanghai.android.files.databinding.FileListFragmentIncludeBinding
import me.zhanghai.android.files.databinding.FileListFragmentSpeedDialIncludeBinding
import me.zhanghai.android.files.file.FileItem
import me.zhanghai.android.files.file.MimeType
import me.zhanghai.android.files.file.asMimeTypeOrNull
import me.zhanghai.android.files.file.extension
import me.zhanghai.android.files.file.fileProviderUri
import me.zhanghai.android.files.file.isApk
import me.zhanghai.android.files.file.isImage
import me.zhanghai.android.files.filejob.FileJobService
import me.zhanghai.android.files.filelist.FileSortOptions.By
import me.zhanghai.android.files.filelist.FileSortOptions.Order
import me.zhanghai.android.files.fileproperties.FilePropertiesDialogFragment
import me.zhanghai.android.files.navigation.BookmarkDirectories
import me.zhanghai.android.files.navigation.BookmarkDirectory
import me.zhanghai.android.files.navigation.NavigationFragment
import me.zhanghai.android.files.navigation.NavigationRootMapLiveData
import me.zhanghai.android.files.provider.archive.createArchiveRootPath
import me.zhanghai.android.files.provider.archive.isArchivePath
import me.zhanghai.android.files.provider.linux.isLinuxPath
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.tabs.ResumedLifecycleOwner
import me.zhanghai.android.files.tabs.TabHost
import me.zhanghai.android.files.tabs.TabsFragment
import me.zhanghai.android.files.terminal.Terminal
import me.zhanghai.android.files.theme.background.BackgroundImageHelper
import me.zhanghai.android.files.ui.ThinDividerItemDecoration
import me.zhanghai.android.files.ui.AppBarLayoutExpandHackListener
import me.zhanghai.android.files.ui.CoordinatorAppBarLayout
import me.zhanghai.android.files.ui.DrawerLayoutOnBackPressedCallback
import me.zhanghai.android.files.ui.FixQueryChangeSearchView
import me.zhanghai.android.files.ui.IgnoreFitsSystemWindowsFullyDraggableDrawerContentLayout
import me.zhanghai.android.files.ui.OverlayToolbarActionMode
import me.zhanghai.android.files.ui.PersistentBarLayout
import me.zhanghai.android.files.ui.PersistentBarLayoutToolbarActionMode
import me.zhanghai.android.files.ui.PersistentDrawerLayout
import me.zhanghai.android.files.ui.ScrollingViewOnApplyWindowInsetsListener
import me.zhanghai.android.files.ui.SpeedDialViewOnBackPressedCallback
import me.zhanghai.android.files.ui.ThemedFastScroller
import me.zhanghai.android.files.tools.BatchRenameActivity
import me.zhanghai.android.files.tools.ContentSearchActivity
import me.zhanghai.android.files.ui.ToolbarActionMode
import me.zhanghai.android.files.util.DebouncedRunnable
import me.zhanghai.android.files.util.Failure
import me.zhanghai.android.files.util.Loading
import me.zhanghai.android.files.util.ParcelableArgs
import me.zhanghai.android.files.util.Stateful
import me.zhanghai.android.files.util.Success
import me.zhanghai.android.files.util.addOnBackPressedCallback
import me.zhanghai.android.files.util.args
import me.zhanghai.android.files.util.asFileName
import me.zhanghai.android.files.util.asFileNameOrNull
import me.zhanghai.android.files.util.checkSelfPermission
import me.zhanghai.android.files.util.copyText
import me.zhanghai.android.files.util.create
import me.zhanghai.android.files.util.createInstallPackageIntent
import me.zhanghai.android.files.util.createIntent
import me.zhanghai.android.files.util.createManageAppAllFilesAccessPermissionIntent
import me.zhanghai.android.files.util.createSendStreamIntent
import me.zhanghai.android.files.util.createViewIntent
import me.zhanghai.android.files.util.extraPath
import me.zhanghai.android.files.util.extraPathList
import me.zhanghai.android.files.util.fadeToVisibilityUnsafe
import me.zhanghai.android.files.util.getDimensionDp
import me.zhanghai.android.files.util.getQuantityString
import me.zhanghai.android.files.util.hasSw600Dp
import me.zhanghai.android.files.util.isOrientationLandscape
import me.zhanghai.android.files.util.putArgs
import me.zhanghai.android.files.util.setOnEditorConfirmActionListener
import me.zhanghai.android.files.util.showToast
import me.zhanghai.android.files.util.startActivitySafe
import me.zhanghai.android.files.util.supportsExternalStorageManager
import me.zhanghai.android.files.util.takeIfNotEmpty
import me.zhanghai.android.files.util.valueCompat
import me.zhanghai.android.files.util.viewModels
import me.zhanghai.android.files.util.withChooser
import me.zhanghai.android.files.viewer.apk.ApkInfoActivity
import me.zhanghai.android.files.viewer.dev.FileCompareActivity
import me.zhanghai.android.files.viewer.dev.HexViewerActivity
import me.zhanghai.android.files.viewer.dev.LogViewerActivity
import me.zhanghai.android.files.viewer.firmware.FirmwareActivity
import me.zhanghai.android.files.viewer.hwp.HwpViewerActivity
import me.zhanghai.android.files.viewer.image.ImageViewerActivity
import me.zhanghai.android.files.viewer.epub.EpubViewerActivity
import me.zhanghai.android.files.viewer.json.JsonViewerActivity
import me.zhanghai.android.files.viewer.html.HtmlViewerActivity
import me.zhanghai.android.files.viewer.markdown.MarkdownViewerActivity
import me.zhanghai.android.files.viewer.pdf.PdfViewerActivity
import me.zhanghai.android.files.viewer.sheet.SheetViewerActivity
import me.zhanghai.android.files.viewer.video.VideoPlayerActivity
import me.zhanghai.android.files.viewer.image.edit.BatchRemoveActivity
import me.zhanghai.android.files.viewer.text.TextEditorActivity

class FileListFragment : Fragment(), BreadcrumbLayout.Listener, FileListAdapter.Listener,
    ConfirmReplaceFileDialogFragment.Listener, OpenApkDialogFragment.Listener,
    ConfirmDeleteFilesDialogFragment.Listener, CreateArchiveDialogFragment.Listener,
    RenameFileDialogFragment.Listener, CreateFileDialogFragment.Listener,
    CreateDirectoryDialogFragment.Listener, NavigateToPathDialogFragment.Listener,
    NavigationFragment.Listener, ShowRequestAllFilesAccessRationaleDialogFragment.Listener,
    ShowRequestNotificationPermissionRationaleDialogFragment.Listener,
    ShowRequestNotificationPermissionInSettingsRationaleDialogFragment.Listener,
    ShowRequestStoragePermissionRationaleDialogFragment.Listener,
    ShowRequestStoragePermissionInSettingsRationaleDialogFragment.Listener {
    private val requestAllFilesAccessLauncher = registerForActivityResult(
        RequestAllFilesAccessContract(), this::onRequestAllFilesAccessResult
    )
    private val requestStoragePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(), this::onRequestStoragePermissionResult
    )
    private val requestStoragePermissionInSettingsLauncher = registerForActivityResult(
        RequestPermissionInSettingsContract(android.Manifest.permission.WRITE_EXTERNAL_STORAGE),
        this::onRequestStoragePermissionInSettingsResult
    )
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private val requestNotificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(), this::onRequestNotificationPermissionResult
    )
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private val requestNotificationPermissionInSettingsLauncher = registerForActivityResult(
        RequestPermissionInSettingsContract(android.Manifest.permission.POST_NOTIFICATIONS),
        this::onRequestNotificationPermissionInSettingsResult
    )

    private val args by args<Args>()
    private val argsPath by lazy { args.intent.extraPath }

    private val viewModel by viewModels { { FileListViewModel() } }

    private lateinit var binding: Binding

    private lateinit var remoteLockBar: RemoteLockBar

    private lateinit var navigationFragment: NavigationFragment

    private lateinit var menuBinding: MenuBinding

    private lateinit var overlayActionMode: ToolbarActionMode

    private lateinit var bottomActionMode: ToolbarActionMode

    /** Actions for the selected files, which are shown in the bottom bar. */
    private lateinit var selectionMenu: Menu

    private lateinit var layoutManager: GridLayoutManager

    private lateinit var adapter: FileListAdapter

    /** Set when this fragment is a page inside [me.zhanghai.android.files.tabs.TabsFragment]. */
    private val tabHost: TabHost?
        get() = parentFragment as? TabHost

    private val tabId: Long
        get() = requireArguments().getLong(TabsFragment.ARGUMENT_TAB_ID)

    private var backCallbackOwner: ResumedLifecycleOwner? = null

    private val debouncedSearchRunnable = DebouncedRunnable(Handler(Looper.getMainLooper()), 1000) {
        if (!isResumed || !viewModel.isSearchViewExpanded) {
            return@DebouncedRunnable
        }
        val query = viewModel.searchViewQuery
        if (query.isEmpty()) {
            return@DebouncedRunnable
        }
        viewModel.search(query, isSearchingSubfolders)
    }

    private val searchPreferences
        get() = application.getSharedPreferences("file_search", Context.MODE_PRIVATE)

    /** Off unless chosen: a search is for the files of the folder that is shown. */
    private var isSearchingSubfolders: Boolean
        get() = searchPreferences.getBoolean("subfolders", false)
        set(value) = searchPreferences.edit().putBoolean("subfolders", value).apply()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setHasOptionsMenu(true)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View =
        Binding.inflate(inflater, container, false)
            .also { binding = it }
            .root

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        super.onActivityCreated(savedInstanceState)

        if (savedInstanceState == null) {
            navigationFragment = NavigationFragment()
            childFragmentManager.commit { add(R.id.navigationFragment, navigationFragment) }
        } else {
            navigationFragment = childFragmentManager.findFragmentById(R.id.navigationFragment)
                as NavigationFragment
        }
        navigationFragment.listener = this
        val activity = requireActivity() as AppCompatActivity
        activity.setTitle(R.string.file_list_title)
        // Pages of a tab bar share the activity, so only the resumed page owns the action bar.
        if (tabHost == null) {
            activity.setSupportActionBar(binding.toolbar)
        }
        overlayActionMode = OverlayToolbarActionMode(binding.overlayToolbar, binding.toolbar)
        bottomActionMode = PersistentBarLayoutToolbarActionMode(
            binding.persistentBarLayout, binding.bottomBarLayout, binding.bottomToolbar
        )
        // Never shown as a popup, it only holds the menu and handles its keyboard shortcuts.
        selectionMenu = PopupMenu(activity, binding.bottomBarLayout)
            .apply {
                inflate(R.menu.file_list_select)
                setOnMenuItemClickListener { onOverlayActionModeMenuItemClicked(it) }
            }
            .menu
        val contentLayoutInitialPaddingBottom = binding.contentLayout.paddingBottom
        binding.appBarLayout.addOnOffsetChangedListener { _, verticalOffset ->
            binding.contentLayout.updatePaddingRelative(
                bottom = contentLayoutInitialPaddingBottom +
                    binding.appBarLayout.totalScrollRange + verticalOffset
            )
        }
        binding.appBarLayout.syncBackgroundColorTo(binding.overlayToolbar)
        BackgroundImageHelper.applyToAppBar(binding.appBarLayout)
        binding.breadcrumbLayout.setListener(this)
        remoteLockBar = RemoteLockBar(
            this, binding.remoteLockBar, binding.remoteLockText, binding.remoteLockSettingsButton
        )
        if (!(activity.hasSw600Dp && activity.isOrientationLandscape)) {
            binding.swipeRefreshLayout.setProgressViewEndTarget(
                true, binding.swipeRefreshLayout.progressViewEndOffset
            )
        }
        binding.swipeRefreshLayout.setOnRefreshListener { this.refresh() }
        layoutManager = GridLayoutManager(activity, 1)
        binding.recyclerView.layoutManager = layoutManager
        adapter = FileListAdapter(this)
        binding.recyclerView.adapter = adapter
        binding.recyclerView.addOnScrollListener(dismissUndoOnScroll)
        binding.recyclerView.addItemDecoration(
            ThinDividerItemDecoration(activity) { _, _ -> !adapter.viewType.isGrid }
        )
        val fastScroller = ThemedFastScroller.create(binding.recyclerView)
        binding.recyclerView.setOnApplyWindowInsetsListener(
            ScrollingViewOnApplyWindowInsetsListener(binding.recyclerView, fastScroller)
        )
        binding.closeTabButton.setOnClickListener { tabHost?.closeTab(tabId) }
        // Holding the button closes all the tabs.
        binding.closeTabButton.setOnLongClickListener {
            it.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            tabHost?.closeAllTabs()
            true
        }
        binding.speedDialView.inflate(R.menu.file_list_speed_dial)
        binding.speedDialView.setOnActionSelectedListener {
            when (it.id) {
                R.id.action_create_file -> showCreateFileDialog()
                R.id.action_create_directory -> showCreateDirectoryDialog()
                R.id.action_new_memo ->
                    startActivitySafe(TextEditorActivity.createNewIntent(currentPath))
            }
            // Returning false causes the speed dial to close without animation.
            //return false
            binding.speedDialView.close()
            true
        }

        val viewLifecycleOwner = viewLifecycleOwner
        val backOwner = if (tabHost != null) {
            ResumedLifecycleOwner().also { backCallbackOwner = it }
        } else {
            viewLifecycleOwner
        }
        fun addPageBackCallback(callback: OnBackPressedCallback) {
            activity.onBackPressedDispatcher.addCallback(backOwner, callback)
        }
        addPageBackCallback(
            object : OnBackPressedCallback(false) {
                override fun handleOnBackPressed() {
                    viewModel.navigateUp()
                }
            }
                .also { callback ->
                    viewModel.breadcrumbLiveData.observe(viewLifecycleOwner) {
                        callback.isEnabled = viewModel.canNavigateUpBreadcrumb
                    }
                }
        )
        addPageBackCallback(overlayActionMode.onBackPressedCallback)
        addPageBackCallback(SpeedDialViewOnBackPressedCallback(binding.speedDialView))
        binding.drawerLayout?.let {
            addPageBackCallback(DrawerLayoutOnBackPressedCallback(it))
        }

        val tabHost = tabHost
        if (tabHost != null) {
            binding.root.findViewById<View>(R.id.drawerContentLayout)?.let {
                (it as IgnoreFitsSystemWindowsFullyDraggableDrawerContentLayout)
                    .isFullDragEnabled = false
            }
            binding.drawerLayout?.addDrawerListener(
                object : DrawerLayout.SimpleDrawerListener() {
                    override fun onDrawerOpened(drawerView: View) {
                        tabHost.setSwipeEnabled(tabId, false)
                    }

                    override fun onDrawerClosed(drawerView: View) {
                        tabHost.setSwipeEnabled(tabId, true)
                    }
                }
            )
            viewModel.breadcrumbLiveData.observe(viewLifecycleOwner) {
                val title = it.nameProducers[it.selectedIndex](requireContext())
                tabHost.onTabTitleChanged(tabId, title)
            }
            viewModel.currentPathLiveData.observe(viewLifecycleOwner) {
                tabHost.onTabPathChanged(tabId, it)
            }
        }

        if (!viewModel.hasTrail) {
            // A tab page created again shows the folder that the tab was showing last.
            var path = tabHost?.getTabPath(tabId) ?: argsPath
            val intent = args.intent
            var pickOptions: PickOptions? = null
            when (val action = intent.action) {
                Intent.ACTION_GET_CONTENT, Intent.ACTION_OPEN_DOCUMENT,
                Intent.ACTION_CREATE_DOCUMENT -> {
                    val mode = if (action == Intent.ACTION_CREATE_DOCUMENT) {
                        PickOptions.Mode.CREATE_FILE
                    } else {
                        PickOptions.Mode.OPEN_FILE
                    }
                    val mimeType = intent.type?.asMimeTypeOrNull() ?: MimeType.ANY
                    val fileName = if (mode == PickOptions.Mode.CREATE_FILE) {
                        intent.getStringExtra(Intent.EXTRA_TITLE)?.asFileNameOrNull()?.value
                            ?: mimeType.extension?.let { "file.$it" } ?: "file"
                    } else {
                        null
                    }
                    val readOnly = action == Intent.ACTION_GET_CONTENT
                    val extraMimeTypes = if (mode == PickOptions.Mode.OPEN_FILE) {
                        intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES)
                            ?.mapNotNull { it.asMimeTypeOrNull() }?.takeIfNotEmpty()
                    } else {
                        null
                    }
                    val mimeTypes = extraMimeTypes ?: listOf(mimeType)
                    val localOnly = intent.getBooleanExtra(Intent.EXTRA_LOCAL_ONLY, false)
                    val allowMultiple = mode != PickOptions.Mode.CREATE_FILE &&
                        intent.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false)
                    pickOptions =
                        PickOptions(mode, fileName, readOnly, mimeTypes, localOnly, allowMultiple)
                }
                Intent.ACTION_OPEN_DOCUMENT_TREE -> {
                    val localOnly = intent.getBooleanExtra(Intent.EXTRA_LOCAL_ONLY, false)
                    pickOptions = PickOptions(
                        PickOptions.Mode.OPEN_DIRECTORY, null, false, emptyList(), localOnly, false
                    )
                }
                ACTION_VIEW_DOWNLOADS ->
                    path = Paths.get(
                        Environment.getExternalStoragePublicDirectory(
                            Environment.DIRECTORY_DOWNLOADS
                        ).path
                    )
                else ->
                    if (path != null) {
                        val mimeType = intent.type?.asMimeTypeOrNull()
                        if (mimeType != null && path.isArchiveFile(mimeType)) {
                            path = path.createArchiveRootPath()
                        }
                    }
            }
            if (path == null) {
                path = Settings.FILE_LIST_DEFAULT_DIRECTORY.valueCompat
            }
            viewModel.resetTo(path)
            if (pickOptions != null) {
                viewModel.pickOptions = pickOptions
            }
        }
        viewModel.currentPathLiveData.observe(viewLifecycleOwner) { onCurrentPathChanged(it) }
        RemoteGuard.changes.observe(viewLifecycleOwner) {
            if (viewModel.hasTrail) {
                remoteLockBar.update(viewModel.currentPath)
                hideIfReadLocked()
            }
        }
        viewModel.searchViewExpandedLiveData.observe(viewLifecycleOwner) {
            onSearchViewExpandedChanged(it)
        }
        viewModel.breadcrumbLiveData.observe(viewLifecycleOwner) {
            binding.breadcrumbLayout.setData(it)
        }
        viewModel.viewTypeLiveData.observe(viewLifecycleOwner) { onViewTypeChanged(it) }
        // Live data only calls observeForever() on its sources when it is active, so we have to
        // make view type live data active first (so that it can load its initial value) before we
        // register another observer that needs to get the view type.
        if (binding.persistentDrawerLayout != null) {
            Settings.FILE_LIST_PERSISTENT_DRAWER_OPEN.observe(viewLifecycleOwner) {
                onPersistentDrawerOpenChanged(it)
            }
        }
        viewModel.sortOptionsLiveData.observe(viewLifecycleOwner) { onSortOptionsChanged(it) }
        viewModel.viewSortPathSpecificLiveData.observe(viewLifecycleOwner) {
            onViewSortPathSpecificChanged(it)
        }
        viewModel.pickOptionsLiveData.observe(viewLifecycleOwner) { onPickOptionsChanged(it) }
        viewModel.selectedFilesLiveData.observe(viewLifecycleOwner) { onSelectedFilesChanged(it) }
        viewModel.pasteStateLiveData.observe(viewLifecycleOwner) { onPasteStateChanged(it) }
        Settings.FILE_NAME_ELLIPSIZE.observe(viewLifecycleOwner) { onFileNameEllipsizeChanged(it) }
        viewModel.fileListLiveData.observe(viewLifecycleOwner) { onFileListChanged(it) }
        Settings.FILE_LIST_SHOW_HIDDEN_FILES.observe(viewLifecycleOwner) {
            onShowHiddenFilesChanged(it)
        }
        Settings.FILE_NAME_LINES.observe(viewLifecycleOwner) {
            adapter.nameLines = it.toIntOrNull()?.coerceIn(1, 4) ?: 4
        }
        Settings.FILE_LIST_SPACING.observe(viewLifecycleOwner) {
            adapter.spacing = it
            updateViewSortMenuItems()
        }
        Settings.FILE_LIST_IGNORE_NOMEDIA.observe(viewLifecycleOwner) { rebindThumbnails() }
        Settings.FILE_LIST_DIRECTORY_SIZE.observe(viewLifecycleOwner) {
            adapter.isDirectorySizeShown = it
        }
        Settings.FILE_LIST_FILTER_BAR.observe(viewLifecycleOwner) {
            updateAdapterFileList()
            updateViewSortMenuItems()
        }
        Settings.FILE_LIST_TEXT_SIZE.observe(viewLifecycleOwner) {
            adapter.textPercent = it.toIntOrNull() ?: 100
        }
        Settings.FILE_LIST_EXTENSION_COLUMN.observe(viewLifecycleOwner) {
            adapter.isExtensionColumnShown = it
            updateViewSortMenuItems()
        }
    }

    override fun onResume() {
        super.onResume()

        if (tabHost != null) {
            (requireActivity() as AppCompatActivity).setSupportActionBar(binding.toolbar)
            requireActivity().invalidateOptionsMenu()
            backCallbackOwner?.setActive(true)
        }
        if (!viewModel.isNotificationPermissionRequested) {
            ensureStorageAccess()
        }
        if (!viewModel.isStorageAccessRequested) {
            ensureNotificationPermission()
        }
    }

    override fun onPause() {
        super.onPause()

        backCallbackOwner?.setActive(false)
    }

    override fun onDestroyView() {
        super.onDestroyView()

        backCallbackOwner?.destroy()
        backCallbackOwner = null
    }

    override fun onCreateOptionsMenu(menu: Menu, inflater: MenuInflater) {
        super.onCreateOptionsMenu(menu, inflater)

        menuBinding = MenuBinding.inflate(menu, inflater)
        menuBinding.viewItem.subMenu!!.setGroupDividerEnabledCompat(true)
        menuBinding.sortItem.subMenu!!.setGroupDividerEnabledCompat(true)
        setUpSearchView()
    }

    private fun setUpSearchView() {
        val searchView = menuBinding.searchItem.actionView as FixQueryChangeSearchView
        searchView.queryHint = getString(R.string.file_list_search_hint)
        // MenuItem.OnActionExpandListener.onMenuItemActionExpand() is called before SearchView
        // resets the query.
        searchView.setOnSearchClickListener {
            viewModel.isSearchViewExpanded = true
            searchView.setQuery(viewModel.searchViewQuery, false)
            debouncedSearchRunnable()
        }
        // SearchView.OnCloseListener.onClose() is not always called.
        menuBinding.searchItem.setOnActionExpandListener(object : MenuItem.OnActionExpandListener {
            override fun onMenuItemActionExpand(item: MenuItem): Boolean = true

            override fun onMenuItemActionCollapse(item: MenuItem): Boolean {
                viewModel.isSearchViewExpanded = false
                viewModel.stopSearching()
                return true
            }
        })
        searchView.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
            override fun onQueryTextSubmit(query: String): Boolean {
                debouncedSearchRunnable.cancel()
                viewModel.search(query, isSearchingSubfolders)
                return true
            }

            override fun onQueryTextChange(query: String): Boolean {
                if (searchView.shouldIgnoreQueryChange) {
                    return false
                }
                viewModel.searchViewQuery = query
                debouncedSearchRunnable()
                return false
            }
        })
        binding.searchSubfoldersCheck.setOnCheckedChangeListener(null)
        binding.searchSubfoldersCheck.isChecked = isSearchingSubfolders
        binding.searchSubfoldersCheck.setOnCheckedChangeListener { _, isChecked ->
            isSearchingSubfolders = isChecked
            val query = viewModel.searchViewQuery
            if (query.isNotEmpty()) {
                debouncedSearchRunnable.cancel()
                viewModel.search(query, isChecked)
            }
        }
        if (viewModel.isSearchViewExpanded) {
            menuBinding.searchItem.expandActionView()
        }
    }

    private fun collapseSearchView() {
        if (this::menuBinding.isInitialized && menuBinding.searchItem.isActionViewExpanded) {
            menuBinding.searchItem.collapseActionView()
        }
    }

    override fun onPrepareOptionsMenu(menu: Menu) {
        super.onPrepareOptionsMenu(menu)

        updateViewSortMenuItems()
        updateSelectAllMenuItem()
        updateShowHiddenFilesMenuItem()
        updateGalleryHiddenMenuItem()
        val isPicking = viewModel.pickOptions != null
        menu.findItem(R.id.action_search_content)?.isVisible = !isPicking
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        // Every page of the tab bar is asked, in the order they were added, and the first one that
        // says yes gets the item. Only the shown page may take it; otherwise the menu button would
        // open the menu of a page that cannot be seen.
        if (tabHost != null && !isResumed) {
            return false
        }
        return when (item.itemId) {
            android.R.id.home -> {
                binding.drawerLayout?.openDrawer(GravityCompat.START)
                if (binding.persistentDrawerLayout != null) {
                    Settings.FILE_LIST_PERSISTENT_DRAWER_OPEN.putValue(
                        !Settings.FILE_LIST_PERSISTENT_DRAWER_OPEN.valueCompat
                    )
                }
                true
            }
            R.id.action_view_grid -> {
                viewModel.viewType = FileViewType.GRID
                true
            }
            R.id.action_view_grid_medium -> {
                viewModel.viewType = FileViewType.GRID_MEDIUM
                true
            }
            R.id.action_view_grid_small -> {
                viewModel.viewType = FileViewType.GRID_SMALL
                true
            }
            R.id.action_view_list_large -> {
                viewModel.viewType = FileViewType.LIST_LARGE
                true
            }
            R.id.action_view_list -> {
                viewModel.viewType = FileViewType.LIST
                true
            }
            R.id.action_view_list_small -> {
                viewModel.viewType = FileViewType.LIST_SMALL
                true
            }
            R.id.action_spacing_wide -> {
                Settings.FILE_LIST_SPACING.putValue(FileListSpacing.WIDE)
                true
            }
            R.id.action_spacing_medium -> {
                Settings.FILE_LIST_SPACING.putValue(FileListSpacing.MEDIUM)
                true
            }
            R.id.action_spacing_narrow -> {
                Settings.FILE_LIST_SPACING.putValue(FileListSpacing.NARROW)
                true
            }
            R.id.action_filter_bar -> {
                Settings.FILE_LIST_FILTER_BAR.putValue(
                    !Settings.FILE_LIST_FILTER_BAR.valueCompat
                )
                true
            }
            R.id.action_extension_column -> {
                Settings.FILE_LIST_EXTENSION_COLUMN.putValue(
                    !Settings.FILE_LIST_EXTENSION_COLUMN.valueCompat
                )
                true
            }
            R.id.action_sort_by_name -> {
                viewModel.setSortBy(By.NAME)
                true
            }
            R.id.action_sort_by_type -> {
                viewModel.setSortBy(By.TYPE)
                true
            }
            R.id.action_sort_by_size -> {
                viewModel.setSortBy(By.SIZE)
                true
            }
            R.id.action_sort_by_last_modified -> {
                viewModel.setSortBy(By.LAST_MODIFIED)
                true
            }
            R.id.action_sort_order_ascending -> {
                viewModel.setSortOrder(
                    if (!menuBinding.sortOrderAscendingItem.isChecked) {
                        Order.ASCENDING
                    } else {
                        Order.DESCENDING
                    }
                )
                true
            }
            R.id.action_sort_directories_first -> {
                viewModel.setSortDirectoriesFirst(!menuBinding.sortDirectoriesFirstItem.isChecked)
                true
            }
            R.id.action_view_sort_path_specific -> {
                viewModel.isViewSortPathSpecific = !menuBinding.viewSortPathSpecificItem.isChecked
                true
            }
            R.id.action_new_task -> {
                newTask()
                true
            }
            R.id.action_navigate_up -> {
                navigateUp()
                true
            }
            R.id.action_navigate_to -> {
                showNavigateToPathDialog()
                true
            }
            R.id.action_refresh -> {
                refresh()
                true
            }
            R.id.action_select_all -> {
                selectAllFiles()
                true
            }
            R.id.action_show_hidden_files -> {
                setShowHiddenFiles(!menuBinding.showHiddenFilesItem.isChecked)
                true
            }
            R.id.action_gallery_hidden -> {
                setGalleryHidden(viewModel.currentPath, !menuBinding.galleryHiddenItem.isChecked)
                true
            }
            R.id.action_search_content -> {
                searchContent(viewModel.currentPath)
                true
            }
            R.id.action_share -> {
                share()
                true
            }
            R.id.action_copy_path -> {
                copyPath()
                true
            }
            R.id.action_open_in_terminal -> {
                openInTerminal()
                true
            }
            R.id.action_add_bookmark -> {
                addBookmark()
                true
            }
            R.id.action_create_shortcut -> {
                createShortcut()
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }

    fun onKeyShortcut(keyCode: Int, event: KeyEvent): Boolean {
        if (bottomActionMode.isActive) {
            val menu = bottomActionMode.menu
            menu.setQwertyMode(
                KeyCharacterMap.load(event.deviceId).keyboardType != KeyCharacterMap.NUMERIC
            )
            if (menu.performShortcut(keyCode, event, 0)) {
                return true
            }
        }
        if (viewModel.selectedFiles.isNotEmpty() && viewModel.pickOptions == null) {
            selectionMenu.setQwertyMode(
                KeyCharacterMap.load(event.deviceId).keyboardType != KeyCharacterMap.NUMERIC
            )
            if (selectionMenu.performShortcut(keyCode, event, 0)) {
                return true
            }
        }
        if (overlayActionMode.isActive) {
            val menu = overlayActionMode.menu
            menu.setQwertyMode(
                KeyCharacterMap.load(event.deviceId).keyboardType != KeyCharacterMap.NUMERIC
            )
            if (menu.performShortcut(keyCode, event, 0)) {
                return true
            }
        }
        return false
    }

    private fun onPersistentDrawerOpenChanged(open: Boolean) {
        binding.persistentDrawerLayout?.let {
            if (open) {
                it.openDrawer(GravityCompat.START)
            } else {
                it.closeDrawer(GravityCompat.START)
            }
        }
        updateSpanCount()
    }

    // The folder that the list showed before, to tell going into a folder from going back.
    private var transitionPreviousPath: Path? = null

    // -1 for going back, 1 for going into a folder, 0 for none; used when the new list arrives.
    private var pendingTransitionDirection = 0

    private fun onCurrentPathChanged(path: Path) {
        val previous = transitionPreviousPath
        transitionPreviousPath = path
        pendingTransitionDirection = when {
            previous == null || previous == path -> 0
            path.startsWith(previous) -> 1
            previous.startsWith(path) -> -1
            else -> 2
        }
        remoteLockBar.update(path)
        updateGalleryHiddenMenuItem()
        updateOverlayToolbar()
        updateBottomToolbar()
    }

    private fun onSearchViewExpandedChanged(expanded: Boolean) {
        // Another tab may have changed the choice since this one was shown.
        if (expanded && binding.searchSubfoldersCheck.isChecked != isSearchingSubfolders) {
            binding.searchSubfoldersCheck.isChecked = isSearchingSubfolders
        }
        binding.searchSubfoldersCheck.isVisible = expanded
        updateViewSortMenuItems()
    }

    /**
     * What a server that asks who is reading showed before it was locked again (the screen went
     * off, say) is taken off the screen at once, instead of staying until the list is touched.
     * Returns true when the current folder is on such a locked server.
     */
    private fun isReadLockedNow(): Boolean {
        if (!viewModel.hasTrail) {
            return false
        }
        val key = RemoteGuard.getServerKey(viewModel.currentPath) ?: return false
        return RemoteGuard.isReadLocked(key)
    }

    private fun hideIfReadLocked(): Boolean {
        if (!viewModel.hasTrail) {
            return false
        }
        val path = viewModel.currentPath
        val key = RemoteGuard.getServerKey(path) ?: return false
        if (!RemoteGuard.isReadLocked(key)) {
            return false
        }
        val throwable = me.zhanghai.android.files.remote.RemoteLockedException(
            path.toString(), getString(R.string.remote_read_locked_error), true, key
        )
        viewModel.clearSelectedFiles()
        adapter.clear()
        // The list itself is hidden as well, so that nothing that fills it again shows through.
        binding.swipeRefreshLayout.isRefreshing = false
        binding.swipeRefreshLayout.visibility = View.INVISIBLE
        binding.progress.fadeToVisibilityUnsafe(false)
        binding.emptyView.fadeToVisibilityUnsafe(false)
        binding.toolbar.setSubtitle(R.string.error)
        binding.errorLayout.fadeToVisibilityUnsafe(true)
        showError(getConnectionHelp(requireContext(), path, throwable), throwable.toString())
        return true
    }

    private fun onFileListChanged(stateful: Stateful<List<FileItem>>) {
        if (hideIfReadLocked()) {
            return
        }
        binding.swipeRefreshLayout.visibility = View.VISIBLE
        val files = stateful.value
        val isSearching = viewModel.searchState.isSearching
        when {
            stateful is Failure -> binding.toolbar.setSubtitle(R.string.error)
            stateful is Loading && !isSearching -> binding.toolbar.setSubtitle(R.string.loading)
            else -> binding.toolbar.subtitle = getSubtitle(files!!)
        }
        val hasFiles = !files.isNullOrEmpty()
        binding.swipeRefreshLayout.isRefreshing = stateful is Loading && (hasFiles || isSearching)
        binding.progress.fadeToVisibilityUnsafe(stateful is Loading && !(hasFiles || isSearching))
        binding.errorLayout.fadeToVisibilityUnsafe(stateful is Failure && !hasFiles)
        val throwable = (stateful as? Failure)?.throwable
        if (throwable != null) {
            throwable.printStackTrace()
            val path = viewModel.currentPath
            val help = getConnectionHelp(requireContext(), path, throwable)
            if (hasFiles) {
                showToast(help.message)
            } else {
                showError(help, throwable.toString())
            }
        }
        binding.emptyView.fadeToVisibilityUnsafe(stateful is Success && !hasFiles)
        if (files != null) {
            updateAdapterFileList()
        } else {
            // This resets animation as well.
            adapter.clear()
        }
        if (stateful is Success) {
            viewModel.pendingState?.let { layoutManager.onRestoreInstanceState(it) }
        }
    }

    private fun getSubtitle(files: List<FileItem>): String {
        val directoryCount = files.count { it.attributes.isDirectory }
        val fileCount = files.size - directoryCount
        val directoryCountText = if (directoryCount > 0) {
            getQuantityString(
                R.plurals.file_list_subtitle_directory_count_format, directoryCount, directoryCount
            )
        } else {
            null
        }
        val fileCountText = if (fileCount > 0) {
            getQuantityString(
                R.plurals.file_list_subtitle_file_count_format, fileCount, fileCount
            )
        } else {
            null
        }
        return when {
            !directoryCountText.isNullOrEmpty() && !fileCountText.isNullOrEmpty() ->
                (directoryCountText + getString(R.string.file_list_subtitle_separator)
                    + fileCountText)
            !directoryCountText.isNullOrEmpty() -> directoryCountText
            !fileCountText.isNullOrEmpty() -> fileCountText
            else -> getString(R.string.empty)
        }
    }

    private fun onViewTypeChanged(viewType: FileViewType) {
        updateSpanCount()
        adapter.viewType = viewType
        updateViewSortMenuItems()
    }

    private fun updateSpanCount() {
        layoutManager.spanCount = when (viewModel.viewType) {
            FileViewType.LIST, FileViewType.LIST_LARGE, FileViewType.LIST_SMALL -> 1
            FileViewType.GRID, FileViewType.GRID_MEDIUM, FileViewType.GRID_SMALL -> {
                var widthDp = resources.configuration.screenWidthDp
                val persistentDrawerLayout = binding.persistentDrawerLayout
                if (persistentDrawerLayout != null &&
                    persistentDrawerLayout.isDrawerOpen(GravityCompat.START)) {
                    widthDp -= getDimensionDp(R.dimen.navigation_max_width).roundToInt()
                }
                val (cellWidthDp, minSpanCount) = when (viewModel.viewType) {
                    FileViewType.GRID_MEDIUM -> 130 to 3
                    FileViewType.GRID_SMALL -> 95 to 4
                    else -> 180 to 2
                }
                (widthDp / cellWidthDp).coerceAtLeast(minSpanCount)
            }
        }
    }

    private fun onSortOptionsChanged(sortOptions: FileSortOptions) {
        adapter.sortOptions = sortOptions
        updateViewSortMenuItems()
    }

    private fun onViewSortPathSpecificChanged(pathSpecific: Boolean) {
        updateViewSortMenuItems()
    }

    private fun updateViewSortMenuItems() {
        if (!this::menuBinding.isInitialized) {
            return
        }
        val searchViewExpanded = viewModel.isSearchViewExpanded
        menuBinding.viewItem.isVisible = !searchViewExpanded
        menuBinding.sortItem.isVisible = !searchViewExpanded
        if (searchViewExpanded) {
            return
        }
        val viewType = viewModel.viewType
        val checkedViewTypeItem = when (viewType) {
            FileViewType.GRID -> menuBinding.viewGridItem
            FileViewType.GRID_MEDIUM -> menuBinding.viewGridMediumItem
            FileViewType.GRID_SMALL -> menuBinding.viewGridSmallItem
            FileViewType.LIST_LARGE -> menuBinding.viewListLargeItem
            FileViewType.LIST -> menuBinding.viewListItem
            FileViewType.LIST_SMALL -> menuBinding.viewListSmallItem
        }
        checkedViewTypeItem.isChecked = true
        val checkedSpacingItem = when (Settings.FILE_LIST_SPACING.valueCompat) {
            FileListSpacing.WIDE -> menuBinding.spacingWideItem
            FileListSpacing.MEDIUM -> menuBinding.spacingMediumItem
            FileListSpacing.NARROW -> menuBinding.spacingNarrowItem
        }
        checkedSpacingItem.isChecked = true
        menuBinding.menu.findItem(R.id.action_filter_bar)?.isChecked =
            Settings.FILE_LIST_FILTER_BAR.valueCompat
        menuBinding.menu.findItem(R.id.action_extension_column)?.isChecked =
            Settings.FILE_LIST_EXTENSION_COLUMN.valueCompat
        val sortOptions = viewModel.sortOptions
        val checkedSortByItem = when (sortOptions.by) {
            By.NAME -> menuBinding.sortByNameItem
            By.TYPE -> menuBinding.sortByTypeItem
            By.SIZE -> menuBinding.sortBySizeItem
            By.LAST_MODIFIED -> menuBinding.sortByLastModifiedItem
        }
        checkedSortByItem.isChecked = true
        menuBinding.sortOrderAscendingItem.isChecked = sortOptions.order == Order.ASCENDING
        menuBinding.sortDirectoriesFirstItem.isChecked = sortOptions.isDirectoriesFirst
        menuBinding.viewSortPathSpecificItem.isChecked = viewModel.isViewSortPathSpecific
    }

    private fun navigateUp() {
        collapseSearchView()
        viewModel.navigateUp()
    }

    private fun showNavigateToPathDialog() {
        NavigateToPathDialogFragment.show(currentPath, this)
    }

    private fun newTask() {
        openInNewTask(currentPath)
    }

    private fun showError(help: ConnectionHelp, details: String) {
        binding.errorText.text = help.message
        val certificate = help.certificate
        val readLockedKey = help.readLockedKey
        (binding.errorRetryButton as? TextView)?.setText(
            if (readLockedKey != null) {
                R.string.remote_read_unlock_button
            } else if (certificate != null) {
                R.string.connection_help_check_certificate
            } else {
                R.string.connection_help_retry
            }
        )
        binding.errorRetryButton.setOnClickListener {
            if (readLockedKey != null) {
                unlockForReading(readLockedKey)
            } else if (certificate != null) {
                CertificateTrustDialog.show(requireContext(), certificate) { refresh() }
            } else {
                refresh()
            }
        }
        // The check is not forced on the person: it is not asked when the screen comes up, which
        // would block the other tabs, but when they tap the button or anywhere on this message, or
        // pull the list down to refresh.
        binding.errorLayout.setOnClickListener(
            if (readLockedKey != null) View.OnClickListener { unlockForReading(readLockedKey) }
            else null
        )
        binding.errorLayout.isClickable = readLockedKey != null
        // Pulling this message down asks as well, like refreshing a list.
        var pullStartY = 0f
        binding.errorLayout.setOnTouchListener(
            if (readLockedKey != null) View.OnTouchListener { _, event ->
                when (event.actionMasked) {
                    android.view.MotionEvent.ACTION_DOWN -> pullStartY = event.y
                    android.view.MotionEvent.ACTION_UP ->
                        if (event.y - pullStartY > 80 * resources.displayMetrics.density) {
                            unlockForReading(readLockedKey)
                            return@OnTouchListener true
                        }
                }
                false
            } else null
        )
        val storage = help.storage
        binding.errorSettingsButton.isVisible = storage != null
        binding.errorSettingsButton.setOnClickListener {
            storage?.let { startActivitySafe(it.createEditIntent()) }
        }
        binding.errorDetailsButton.setOnClickListener {
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.connection_help_details)
                .setMessage(details)
                .setPositiveButton(android.R.string.ok, null)
                .show()
        }
    }

    private var readUnlockAsked: String? = null

    private fun unlockForReading(key: String) {
        me.zhanghai.android.files.remote.RemoteUnlock.runRead(
            requireContext(), viewLifecycleOwner, setOf(key)
        ) {
            refresh()
        }
    }

    private fun refresh() {
        // A server that asks who is reading is unlocked first; pulling down asks for it as well.
        val lockedKey = RemoteGuard.getServerKey(viewModel.currentPath)
            ?.takeIf { RemoteGuard.isReadLocked(it) }
        if (lockedKey != null) {
            binding.swipeRefreshLayout.isRefreshing = false
            unlockForReading(lockedKey)
            return
        }
        DirectorySizes.clear()
        // Unchanged folders would otherwise not be bound again.
        adapter.notifyDataSetChanged()
        viewModel.reload()
    }

    private fun setShowHiddenFiles(showHiddenFiles: Boolean) {
        Settings.FILE_LIST_SHOW_HIDDEN_FILES.putValue(showHiddenFiles)
    }

    private fun onShowHiddenFilesChanged(showHiddenFiles: Boolean) {
        updateAdapterFileList()
        updateShowHiddenFilesMenuItem()
    }

    private fun updateAdapterFileList() {
        if (isReadLockedNow()) {
            return
        }
        var files = viewModel.fileListStateful.value ?: return
        if (!Settings.FILE_LIST_SHOW_HIDDEN_FILES.valueCompat) {
            files = files.filterNot { it.isHidden }
        }
        files = applyFilterChips(files)
        // What is found in this folder alone is sorted like the folder itself.
        val searchState = viewModel.searchState
        adapter.replaceListAndIsSearching(
            files, searchState.isSearching && searchState.includeSubfolders
        )
        if (pendingTransitionDirection != 0 && viewModel.fileListStateful is Success) {
            playFolderTransition(pendingTransitionDirection)
            pendingTransitionDirection = 0
        }
    }

    /** The list slides in from the side that matches the move: from the right going in. */
    private fun playFolderTransition(direction: Int) {
        val list = binding.recyclerView
        val shift = if (direction == 2) 0f else direction * list.width * 0.10f
        list.animate().cancel()
        list.translationX = shift
        list.alpha = 0.35f
        list.animate()
            .translationX(0f)
            .alpha(1f)
            .setDuration(220)
            .setInterpolator(android.view.animation.DecelerateInterpolator(1.6f))
            .start()
    }

    private var lastFilterChips: List<FilterChipSpec>? = null

    /**
     * Shows the filter chips for [files] and returns the files that the selected chips keep. The
     * selection is for one folder of this tab, and is not used while searching.
     */
    private fun applyFilterChips(files: List<FileItem>): List<FileItem> {
        val path = viewModel.currentPath
        if (viewModel.filterPath != path) {
            viewModel.filterPath = path
            viewModel.filterKeys = emptySet()
        }
        if (!Settings.FILE_LIST_FILTER_BAR.valueCompat || viewModel.searchState.isSearching) {
            binding.filterBar.isVisible = false
            updateQuickBar()
            return files
        }
        val summary = FileFilterSummary(files)
        // A chip that no file has anymore (after deleting, say) must not keep the list empty.
        val selected = viewModel.filterKeys.filter { it in summary.keys }.toSet()
        viewModel.filterKeys = selected
        val chips = buildFilterChips(
            summary, selected, getString(R.string.file_filter_all)
        ) { getString(it.labelRes) }
        binding.filterBar.isVisible = chips.size > 2 || selected.isNotEmpty()
        if (binding.filterBar.isVisible) {
            // With a picture chosen, a light shade behind the chips keeps them readable.
            BackgroundImageHelper.applyToRow(binding.filterBar)
            showFilterChips(chips)
        }
        updateQuickBar()
        return files.filter { it.matchesFilter(selected) }
    }

    private fun showFilterChips(chips: List<FilterChipSpec>) {
        val group = binding.filterGroup
        if (chips == lastFilterChips && group.childCount > 0) {
            return
        }
        lastFilterChips = chips
        group.removeAllViews()
        val context = requireContext()
        val density = resources.displayMetrics.density
        val textColors = context.obtainStyledAttributes(
            intArrayOf(android.R.attr.textColorPrimary, android.R.attr.textColorSecondary)
        ).let {
            val colors = it.getColor(0, 0) to it.getColor(1, 0)
            it.recycle()
            colors
        }
        val rippleValue = android.util.TypedValue()
        context.theme.resolveAttribute(android.R.attr.selectableItemBackground, rippleValue, true)
        var dividerAdded = false
        var selectedChip: View? = null
        for (spec in chips) {
            val isExtension = spec.key?.startsWith("e:") == true
            if (isExtension && !dividerAdded) {
                dividerAdded = true
                group.addView(
                    View(context).apply {
                        setBackgroundColor(
                            androidx.core.graphics.ColorUtils.setAlphaComponent(
                                textColors.second, 0x66
                            )
                        )
                    },
                    android.widget.LinearLayout.LayoutParams(
                        (1 * density).toInt().coerceAtLeast(1), (20 * density).toInt()
                    ).apply { marginStart = (6 * density).toInt() }
                )
            }
            group.addView(
                FilterTabTextView(context).apply {
                    text = spec.label
                    setTextSize(
                        android.util.TypedValue.COMPLEX_UNIT_SP, if (isExtension) 14f else 15f
                    )
                    gravity = android.view.Gravity.CENTER
                    minHeight = (40 * density).toInt()
                    setPadding((9 * density).toInt(), 0, (9 * density).toInt(), 0)
                    setTextColor(if (spec.isChecked) textColors.first else textColors.second)
                    typeface = if (spec.isChecked) {
                        android.graphics.Typeface.DEFAULT_BOLD
                    } else {
                        android.graphics.Typeface.DEFAULT
                    }
                    // The line has the color of the text, so it shows on any picture behind it.
                    isSingleLine = true
                    if (rippleValue.resourceId != 0) {
                        setBackgroundResource(rippleValue.resourceId)
                    }
                    contentDescription = spec.label
                    setOnClickListener { onFilterChipClicked(spec.key) }
                },
                android.widget.LinearLayout.LayoutParams(
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
                )
            )
            if (spec.isChecked) {
                selectedChip = group.getChildAt(group.childCount - 1)
            }
        }
        // The line has the color of the text, so it shows on any picture behind it.
        group.lineColor = textColors.first
        group.lineHeightPx = 3 * density
        val chip = selectedChip
        if (chip == null) {
            group.moveLineTo(null)
        } else {
            chip.doOnLayout { group.moveLineTo(chip) }
        }
    }

    private fun onFilterChipClicked(key: String?) {
        val keys = viewModel.filterKeys
        viewModel.filterKeys = when {
            key == null -> emptySet()
            // Only one chip at a time: choosing another replaces the previous choice.
            key in keys -> emptySet()
            else -> setOf(key)
        }
        // The chip that was tapped has already changed its own state; draw them all again.
        lastFilterChips = null
        updateAdapterFileList()
        // With a kind chosen, the list starts at its first file instead of at the folders above
        // it; choosing "all" or clearing the choice goes back to the top.
        var position = 0
        if (viewModel.filterKeys.isNotEmpty()) {
            for (index in 0 until adapter.itemCount) {
                if (!adapter.getItem(index).attributes.isDirectory) {
                    position = index
                    break
                }
            }
        }
        layoutManager.scrollToPositionWithOffset(position, 0)
    }

    private fun updateShowHiddenFilesMenuItem() {
        if (!this::menuBinding.isInitialized) {
            return
        }
        val showHiddenFiles = Settings.FILE_LIST_SHOW_HIDDEN_FILES.valueCompat
        menuBinding.showHiddenFilesItem.isChecked = showHiddenFiles
    }

    private fun share() {
        shareFile(currentPath, MimeType.DIRECTORY)
    }

    private fun copyPath() {
        copyPath(currentPath)
    }

    private fun openInTerminal() {
        val path = currentPath
        if (path.isLinuxPath) {
            Terminal.open(path.toFile().path, requireContext())
        } else {
            // TODO
        }
    }

    override fun navigateTo(path: Path) {
        collapseSearchView()
        val state = layoutManager.onSaveInstanceState()
        viewModel.navigateTo(state!!, path)
    }

    override fun copyPath(path: Path) {
        clipboardManager.copyText(path.toUserFriendlyString(), requireContext())
    }

    override fun openInNewTask(path: Path) {
        tabHost?.let {
            it.openTab(path)
            return
        }
        val intent = FileListActivity.createViewIntent(path)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
        startActivitySafe(intent)
    }

    private fun onPickOptionsChanged(pickOptions: PickOptions?) {
        val title = if (pickOptions == null) {
            getString(R.string.file_list_title)
        } else {
            val count = if (pickOptions.allowMultiple) Int.MAX_VALUE else 1
            when (pickOptions.mode) {
                PickOptions.Mode.OPEN_FILE ->
                    getQuantityString(R.plurals.file_list_title_open_file, count)
                PickOptions.Mode.CREATE_FILE -> getString(R.string.file_list_title_create_file)
                PickOptions.Mode.OPEN_DIRECTORY ->
                    getQuantityString(R.plurals.file_list_title_open_directory, count)
            }
        }
        requireActivity().title = title
        updateSelectAllMenuItem()
        updateOverlayToolbar()
        updateBottomToolbar()
        adapter.pickOptions = pickOptions
    }

    private fun updateSelectAllMenuItem() {
        if (!this::menuBinding.isInitialized) {
            return
        }
        val pickOptions = viewModel.pickOptions
        menuBinding.selectAllItem.isVisible = pickOptions == null || pickOptions.allowMultiple
    }

    private fun pickFiles(files: FileItemSet) {
        pickPaths(files.mapTo(linkedSetOf()) { it.path })
    }

    private fun pickPaths(paths: LinkedHashSet<Path>) {
        val intent = Intent().apply {
            val pickOptions = viewModel.pickOptions!!
            if (paths.size == 1) {
                val path = paths.single()
                data = path.fileProviderUri
                extraPath = path
            } else {
                val mimeTypes = pickOptions.mimeTypes.map { it.value }
                val items = paths.map { ClipData.Item(it.fileProviderUri) }
                clipData = ClipData::class.create(null, mimeTypes, items)
                extraPathList = paths.toList()
            }
            var flags =
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
            if (!pickOptions.readOnly) {
                flags = flags or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            }
            if (pickOptions.mode == PickOptions.Mode.OPEN_DIRECTORY) {
                flags = flags or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
            }
            addFlags(flags)
        }
        requireActivity().run {
            setResult(Activity.RESULT_OK, intent)
            finish()
        }
    }

    private fun onSelectedFilesChanged(files: FileItemSet) {
        updateOverlayToolbar()
        adapter.replaceSelectedFiles(files)
    }

    private fun updateOverlayToolbar() {
        updateOverlayActionMode()
        updateSelectionBar()
    }

    private fun updateOverlayActionMode() {
        val files = viewModel.selectedFiles
        if (files.isEmpty()) {
            if (overlayActionMode.isActive) {
                overlayActionMode.finish()
            }
            return
        }
        val pickOptions = viewModel.pickOptions
        if (pickOptions != null) {
            overlayActionMode.title = getString(R.string.file_list_select_title_format, files.size)
            overlayActionMode.setMenuResource(R.menu.file_list_pick)
            val menu = overlayActionMode.menu
            val isOpen = when (pickOptions.mode) {
                PickOptions.Mode.OPEN_FILE, PickOptions.Mode.OPEN_DIRECTORY -> true
                PickOptions.Mode.CREATE_FILE -> false
            }
            menu.findItem(R.id.action_open).isVisible = isOpen
            menu.findItem(R.id.action_create).isVisible = !isOpen
            menu.findItem(R.id.action_select_all).isVisible = pickOptions.allowMultiple
        } else {
            overlayActionMode.title = getString(R.string.file_list_select_title_format, files.size)
            overlayActionMode.setMenuResource(R.menu.file_list_select_top)
            val menu = selectionMenu
            val isAnyFileReadOnly = files.any { it.path.fileSystem.isReadOnly }
            menu.findItem(R.id.action_cut).isVisible = !isAnyFileReadOnly
            val areAllFilesArchivePaths = files.all { it.path.isArchivePath }
            menu.findItem(R.id.action_copy)
                .setIcon(
                    if (areAllFilesArchivePaths) {
                        R.drawable.extract_icon_control_normal_24dp
                    } else {
                        R.drawable.copy_icon_control_normal_24dp
                    }
                )
                .setTitle(
                    if (areAllFilesArchivePaths) {
                        R.string.file_list_select_action_extract
                    } else {
                        R.string.copy
                    }
                )
            menu.findItem(R.id.action_open_in_new_tab).isVisible =
                files.size == 1 && files.single().isListable
            menu.findItem(R.id.action_delete).isVisible = !isAnyFileReadOnly
            menu.findItem(R.id.action_secure_delete).isVisible = !isAnyFileReadOnly &&
                files.all { it.path.isLinuxPath }
            menu.findItem(R.id.action_rename).isVisible = files.size == 1 && !isAnyFileReadOnly
            menu.findItem(R.id.action_batch_rename).isVisible =
                files.size > 1 && !isAnyFileReadOnly
            val areAllFilesArchiveFiles = files.all { it.isArchiveFile }
            menu.findItem(R.id.action_extract).isVisible = areAllFilesArchiveFiles
            val isCurrentPathReadOnly = viewModel.currentPath.fileSystem.isReadOnly
            menu.findItem(R.id.action_archive).isVisible = !isCurrentPathReadOnly
            menu.findItem(R.id.action_remove_metadata).isVisible =
                !isAnyFileReadOnly && files.any { it.isPicture }
        }
        if (!overlayActionMode.isActive) {
            binding.appBarLayout.setExpanded(true)
            binding.appBarLayout.addOnOffsetChangedListener(
                AppBarLayoutExpandHackListener(binding.recyclerView)
            )
            overlayActionMode.start(object : ToolbarActionMode.Callback {
                override fun onToolbarActionModeMenuItemClicked(
                    toolbarActionMode: ToolbarActionMode,
                    item: MenuItem
                ): Boolean = onOverlayActionModeMenuItemClicked(item)

                override fun onToolbarActionModeFinished(toolbarActionMode: ToolbarActionMode) {
                    onOverlayActionModeFinished()
                }
            })
        }
    }

    private fun onOverlayActionModeMenuItemClicked(item: MenuItem): Boolean =
        when (item.itemId) {
            R.id.action_open -> {
                pickFiles(viewModel.selectedFiles)
                true
            }
            R.id.action_create -> {
                confirmReplaceFile(viewModel.selectedFiles.single())
                true
            }
            R.id.action_cut -> {
                cutFiles(viewModel.selectedFiles)
                true
            }
            R.id.action_copy -> {
                copyFiles(viewModel.selectedFiles)
                true
            }
            R.id.action_open_in_new_tab -> {
                val file = viewModel.selectedFiles.single()
                viewModel.clearSelectedFiles()
                openInNewTab(file)
                true
            }
            R.id.action_rename -> {
                showRenameFileDialog(viewModel.selectedFiles.single())
                true
            }
            R.id.action_batch_rename -> {
                batchRename(viewModel.selectedFiles)
                true
            }
            R.id.action_delete -> {
                confirmDeleteFiles(viewModel.selectedFiles)
                true
            }
            R.id.action_secure_delete -> {
                confirmSecureDelete(viewModel.selectedFiles)
                true
            }
            R.id.action_extract -> {
                extractFiles(viewModel.selectedFiles)
                true
            }
            R.id.action_archive -> {
                showCreateArchiveDialog(viewModel.selectedFiles)
                true
            }
            R.id.action_remove_metadata -> {
                removeMetadata(viewModel.selectedFiles)
                true
            }
            R.id.action_share -> {
                shareFiles(viewModel.selectedFiles)
                true
            }
            R.id.action_select_all -> {
                selectAllFiles()
                true
            }
            else -> false
        }

    private fun onOverlayActionModeFinished() {
        viewModel.clearSelectedFiles()
    }

    private fun confirmReplaceFile(file: FileItem, setFileName: Boolean = true) {
        if (setFileName) {
            val fileName = file.name
            binding.bottomCreateFileNameEdit.setText(fileName)
            binding.bottomCreateFileNameEdit.setSelection(
                0, fileName.asFileName().baseName.length
            )
        }
        ConfirmReplaceFileDialogFragment.show(file, this)
    }

    override fun replaceFile(file: FileItem) {
        pickFiles(fileItemSetOf(file))
    }

    /** The folders of the other tabs, other than the one shown here. */
    private fun otherFolderTabs(): List<Pair<String, Path>> =
        tabHost?.getOtherFolderTabs(tabId)?.filter { it.second != viewModel.currentPath }
            ?: emptyList()

    /** Copies or moves the files to the folder of another tab, which the person picks. */
    private fun sendToTab(files: FileItemSet, isCopy: Boolean) {
        val targets = otherFolderTabs()
        if (targets.isEmpty()) {
            return
        }
        val sources = makePathListForJob(files)
        val names = targets.map { "${it.first}\n${it.second.toUserFriendlyString()}" }
            .toTypedArray()
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(if (isCopy) R.string.copy_to_tab else R.string.move_to_tab)
            .setItems(names) { _, which ->
                val target = targets[which].second
                val changed = if (isCopy) listOf(target) else sources + listOf(target)
                runWithRemoteWrite(changed) {
                    if (isCopy) {
                        FileJobService.copy(sources, target, requireContext())
                    } else {
                        FileJobService.move(sources, target, requireContext())
                    }
                    viewModel.selectFiles(files, false)
                    // Stays here; the person can look at the other tab if they want to.
                    view?.let { root ->
                        Snackbar.make(
                            root,
                            getString(
                                if (isCopy) R.string.tabs_sent_copy_format
                                else R.string.tabs_sent_move_format,
                                targets[which].first
                            ),
                            Snackbar.LENGTH_LONG
                        ).setAction(R.string.tabs_sent_show) { tabHost?.showFolderTab(target) }
                            .show()
                    }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun cutFiles(files: FileItemSet) {
        runWithRemoteWrite(files.map { it.path }) {
            viewModel.addToPasteState(false, files)
            viewModel.selectFiles(files, false)
        }
    }

    private fun copyFiles(files: FileItemSet) {
        viewModel.addToPasteState(true, files)
        viewModel.selectFiles(files, false)
    }

    private fun confirmDeleteFiles(files: FileItemSet) {
        runWithRemoteWrite(files.map { it.path }) {
            ConfirmDeleteFilesDialogFragment.show(files, this)
        }
    }

    override fun secureDeleteFile(file: FileItem) {
        confirmSecureDelete(fileItemSetOf(file))
    }

    private fun confirmSecureDelete(files: FileItemSet) {
        val context = requireContext()
        if (!files.all { it.path.isLinuxPath }) {
            context.showToast(R.string.secure_delete_local_only)
            return
        }
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.secure_delete_title)
            .setMessage(context.getString(R.string.secure_delete_message, files.size))
            .setPositiveButton(R.string.secure_delete_confirm) { _, _ ->
                runSecureDelete(files)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun runSecureDelete(files: FileItemSet) {
        val activity = requireActivity()
        val appContext = activity.applicationContext
        val targets = files.map { it.path.toFile() }
        viewModel.selectFiles(files, false)
        var cancelled = false
        val progress = me.zhanghai.android.files.util.EraseProgressDialog(
            activity, R.string.secure_delete_menu
        ) { cancelled = true }
        progress.show()
        kotlinx.coroutines.CoroutineScope(
            kotlinx.coroutines.SupervisorJob() + Dispatchers.IO
        ).launch {
            val total = targets.sumOf { me.zhanghai.android.files.util.SecureErase.totalBytes(it) }
            val result = me.zhanghai.android.files.util.SecureErase.Result().apply {
                isCancelled = { cancelled }
                onProgress = { done -> progress.update(done, total) }
            }
            for (target in targets) {
                me.zhanghai.android.files.util.SecureErase.eraseTree(target, result)
            }
            withContext(Dispatchers.Main) {
                progress.dismiss()
                appContext.showToast(
                    if (result.failed == 0) {
                        appContext.getString(R.string.secure_delete_done, result.files)
                    } else {
                        appContext.getString(
                            R.string.secure_delete_done_failed, result.files, result.failed
                        )
                    }
                )
                if (isAdded) {
                    refresh()
                }
            }
        }
    }

    override fun deleteFiles(files: FileItemSet, permanently: Boolean) {
        val paths = makePathListForJob(files)
        // The screen may have gone off while the question was shown.
        runWithRemoteWrite(paths) {
            if (!permanently && paths.all { Trash.canMove(it) }) {
                TrashOperations.moveToTrash(paths.map { it.toFile() }) { undo ->
                    if (isAdded) {
                        showUndo(R.string.undo_delete, undo)
                    }
                }
            } else {
                FileJobService.delete(paths, requireContext())
            }
            viewModel.selectFiles(files, false)
        }
    }

    private fun extractFiles(files: FileItemSet) {
        copyFiles(files.mapTo(fileItemSetOf()) { it.createDummyArchiveRoot() })
        viewModel.selectFiles(files, false)
    }

    private fun showCreateArchiveDialog(files: FileItemSet) {
        runWithRemoteWrite(listOf(currentPath)) {
            CreateArchiveDialogFragment.show(files, this)
        }
    }

    override fun archive(
        files: FileItemSet,
        name: String,
        format: Int,
        filter: Int,
        password: String?
    ) {
        val archiveFile = viewModel.currentPath.resolve(name)
        runWithRemoteWrite(listOf(archiveFile)) {
            FileJobService.archive(
                makePathListForJob(files), archiveFile, format, filter, password, requireContext()
            )
            viewModel.selectFiles(files, false)
        }
    }

    private fun batchRename(files: FileItemSet) {
        startActivitySafe(BatchRenameActivity.createIntent(files.map { it.path }))
        viewModel.selectFiles(files, false)
    }

    private fun searchContent(path: Path) {
        startActivitySafe(ContentSearchActivity.createIntent(path))
    }

    override fun searchContent(file: FileItem) {
        searchContent(file.listablePath)
    }

    private fun shareFiles(files: FileItemSet) {
        shareFiles(files.map { it.path }, files.map { it.mimeType })
        viewModel.selectFiles(files, false)
    }

    private val FileItem.isPicture: Boolean
        get() = !attributes.isDirectory && mimeType.isImage

    private fun removeMetadata(files: FileItemSet) {
        val paths = files.filter { it.isPicture }.map { it.path }.sortedBy { it.toString() }
        runWithRemoteWrite(paths) {
            startActivitySafe(BatchRemoveActivity.createIntent(paths))
            viewModel.selectFiles(files, false)
        }
    }

    private fun selectAllFiles() {
        adapter.selectAllFiles()
    }

    private fun onPasteStateChanged(pasteState: PasteState) {
        adapter.cutPaths = if (pasteState.copy) {
            emptySet()
        } else {
            pasteState.files.mapTo(hashSetOf()) { it.path }
        }
        updateBottomToolbar()
    }

    private fun updateBottomToolbar() {
        updateBottomActionMode()
        // Starting or finishing the bottom action mode also shows or hides the shared bar.
        updateSelectionBar()
    }

    /** Shows the first files again, for a tab that is tapped while it is shown. */
    fun scrollToTop() {
        if (!isAdded || !::binding.isInitialized) {
            return
        }
        binding.recyclerView.scrollToPosition(0)
        binding.appBarLayout.setExpanded(true, true)
    }

    /** Whether pinching may close this tab now: not while files are selected. */
    val canPinchCloseTab: Boolean
        get() = isAdded && viewModel.selectedFiles.isEmpty()

    private fun updateSelectionBar() {
        val hasSelectionActions =
            viewModel.selectedFiles.isNotEmpty() && viewModel.pickOptions == null
        // The create button would only get in the way while files are selected.
        binding.speedDialView.isVisible = !hasSelectionActions
        binding.closeTabButton.isVisible = !hasSelectionActions && tabHost != null
        if (hasSelectionActions) {
            SelectionActionBar.bind(binding.selectionBar, selectionMenu) {
                if (viewModel.selectedFiles.isNotEmpty()) {
                    onOverlayActionModeMenuItemClicked(it)
                }
            }
            binding.bottomToolbar.isVisible = false
            binding.selectionBar.isVisible = true
            binding.persistentBarLayout.showBar(binding.bottomBarLayout)
        } else if (binding.selectionBar.isVisible) {
            if (bottomActionMode.isActive) {
                binding.selectionBar.isVisible = false
                binding.bottomToolbar.isVisible = true
                binding.persistentBarLayout.showBar(binding.bottomBarLayout)
            } else {
                // Keep the buttons while the bar slides out.
                binding.persistentBarLayout.hideBar(binding.bottomBarLayout)
            }
        }
        updateQuickBar()
    }

    // Where the filter chips sit at the top, to put them back when the bottom setting is turned off.
    private var filterBarHome: ViewGroup? = null
    private var filterBarHomeIndex = 0
    private var filterBarHomeParams: ViewGroup.LayoutParams? = null

    /** Moves the filter chips between the top bar and the bottom bar. */
    private fun placeFilterBar(atBottom: Boolean) {
        val bar = binding.filterBar as ViewGroup
        val isAtBottom = bar.parent === binding.quickBar
        if (atBottom == isAtBottom) {
            return
        }
        // The last child is the gap below the chips that keeps the list away; the bottom needs none.
        val gap = bar.getChildAt(bar.childCount - 1)
        if (atBottom) {
            val home = bar.parent as? ViewGroup ?: return
            filterBarHome = home
            filterBarHomeIndex = home.indexOfChild(bar)
            filterBarHomeParams = bar.layoutParams
            home.removeView(bar)
            gap.isVisible = false
            binding.quickBar.addView(
                bar,
                android.widget.LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        } else {
            val home = filterBarHome ?: return
            binding.quickBar.removeView(bar)
            gap.isVisible = true
            home.addView(bar, filterBarHomeIndex, filterBarHomeParams)
        }
    }

    /**
     * With the bottom bar setting on, the filter chips are at the bottom. That bar is shared with
     * the selection buttons and the paste/pick toolbar, so the chips only show there while none of
     * those is in use, and only when there are chips to show.
     */
    private fun updateQuickBar() {
        if (!::binding.isInitialized) {
            return
        }
        // The filter chips always sit at the bottom.
        val atBottom = true
        placeFilterBar(atBottom)
        val isFree = viewModel.pickOptions == null && viewModel.selectedFiles.isEmpty() &&
            !bottomActionMode.isActive
        val canShow = atBottom && isFree && binding.filterBar.isVisible
        val bar = binding.quickBar
        if (canShow) {
            binding.selectionBar.isVisible = false
            binding.bottomToolbar.isVisible = false
            bar.isVisible = true
            binding.persistentBarLayout.showBar(binding.bottomBarLayout)
        } else if (bar.isVisible) {
            bar.isVisible = false
            if (bottomActionMode.isActive) {
                binding.bottomToolbar.isVisible = true
            } else if (isFree) {
                binding.persistentBarLayout.hideBar(binding.bottomBarLayout)
                binding.bottomToolbar.isVisible = true
            }
        }
        // The buttons that float above the list stay above the chips.
        val shift = if (canShow) -48 * resources.displayMetrics.density else 0f
        binding.speedDialView.translationY = shift
        binding.closeTabButton.translationY = shift
    }

    private fun updateBottomActionMode() {
        val pickOptions = viewModel.pickOptions
        if (pickOptions != null) {
            bottomActionMode.setMenuResource(R.menu.file_list_pick_bottom)
            val menu = bottomActionMode.menu
            when (pickOptions.mode) {
                PickOptions.Mode.CREATE_FILE -> {
                    bottomActionMode.title = null
                    binding.bottomCreateFileNameEdit.isVisible = true
                    val createMenuItem = menu.findItem(R.id.action_create)
                    binding.bottomCreateFileNameEdit.setOnEditorConfirmActionListener {
                        onBottomActionModeMenuItemClicked(createMenuItem)
                    }
                    if (!viewModel.isCreateFileNameEditInitialized) {
                        val fileName = pickOptions.fileName!!
                        binding.bottomCreateFileNameEdit.setText(fileName)
                        binding.bottomCreateFileNameEdit.setSelection(
                            0, fileName.asFileName().baseName.length
                        )
                        binding.bottomCreateFileNameEdit.requestFocus()
                        viewModel.isCreateFileNameEditInitialized = true
                    }
                    menu.findItem(R.id.action_open).isVisible = false
                    createMenuItem.isVisible = true
                }
                PickOptions.Mode.OPEN_DIRECTORY -> {
                    val path = viewModel.currentPath
                    val navigationRoot = NavigationRootMapLiveData.valueCompat[path]
                    val name = navigationRoot?.getName(requireContext()) ?: path.name
                    bottomActionMode.title =
                        getString(R.string.file_list_open_current_directory_format, name)
                    binding.bottomCreateFileNameEdit.isVisible = false
                    menu.findItem(R.id.action_open).isVisible = true
                    menu.findItem(R.id.action_create).isVisible = false
                }
                else -> {
                    if (bottomActionMode.isActive) {
                        bottomActionMode.finish()
                    }
                    return
                }
            }
        } else {
            val pasteState = viewModel.pasteState
            val files = pasteState.files
            if (files.isEmpty()) {
                if (bottomActionMode.isActive) {
                    bottomActionMode.finish()
                }
                return
            }
            val areAllFilesArchivePaths = files.all { it.path.isArchivePath }
            bottomActionMode.title = getString(
                if (pasteState.copy) {
                    if (areAllFilesArchivePaths) {
                        R.string.file_list_paste_extract_title_format
                    } else {
                        R.string.file_list_paste_copy_title_format
                    }
                } else {
                    R.string.file_list_paste_move_title_format
                }, files.size
            )
            binding.bottomCreateFileNameEdit.isVisible = false
            bottomActionMode.setMenuResource(R.menu.file_list_paste)
            val isCurrentPathReadOnly = viewModel.currentPath.fileSystem.isReadOnly
            val pasteItem = bottomActionMode.menu.findItem(R.id.action_paste)
                .setTitle(
                    if (areAllFilesArchivePaths) {
                        R.string.file_list_paste_action_extract_here
                    } else {
                        R.string.paste
                    }
                )
                .setEnabled(!isCurrentPathReadOnly)
            bindPasteButton(
                pasteItem,
                if (areAllFilesArchivePaths) {
                    R.drawable.extract_icon_control_normal_24dp
                } else {
                    R.drawable.paste_icon_control_normal_24dp
                }
            )
        }
        binding.selectionBar.isVisible = false
        binding.bottomToolbar.isVisible = true
        if (!bottomActionMode.isActive) {
            bottomActionMode.start(object : ToolbarActionMode.Callback {
                override fun onToolbarNavigationIconClicked(toolbarActionMode: ToolbarActionMode) {
                    onBottomToolbarNavigationIconClicked()
                }

                override fun onToolbarActionModeMenuItemClicked(
                    toolbarActionMode: ToolbarActionMode,
                    item: MenuItem
                ): Boolean = onBottomActionModeMenuItemClicked(item)

                override fun onToolbarActionModeFinished(toolbarActionMode: ToolbarActionMode) {
                    onBottomActionModeFinished()
                }
            })
        }
    }

    private fun bindPasteButton(item: MenuItem, @DrawableRes iconRes: Int) {
        val button = item.actionView!!.findViewById<TextView>(R.id.pasteButton)
        button.text = item.title
        val icon = AppCompatResources.getDrawable(button.context, iconRes)!!.mutate()
        DrawableCompat.setTint(icon, button.currentTextColor)
        button.setCompoundDrawablesRelativeWithIntrinsicBounds(icon, null, null, null)
        button.isEnabled = item.isEnabled
        button.alpha = if (item.isEnabled) 1f else 0.4f
        // A view of its own doesn't report clicks to the menu.
        button.setOnClickListener { onBottomActionModeMenuItemClicked(item) }
    }

    private fun onBottomToolbarNavigationIconClicked() {
        val pickOptions = viewModel.pickOptions
        if (pickOptions != null) {
            requireActivity().finish()
        } else {
            bottomActionMode.finish()
        }
    }

    private fun onBottomActionModeMenuItemClicked(item: MenuItem): Boolean =
        when (item.itemId) {
            R.id.action_open -> {
                pickPaths(linkedSetOf(viewModel.currentPath))
                true
            }
            R.id.action_create -> {
                val fileName = binding.bottomCreateFileNameEdit.text.toString()
                if (fileName.isEmpty()) {
                    showToast(R.string.file_list_create_file_name_error_empty)
                } else if (fileName.asFileNameOrNull() == null) {
                    showToast(R.string.file_list_create_file_name_error_invalid)
                } else {
                    val file = getFileWithName(fileName)
                    if (file != null) {
                        confirmReplaceFile(file, false)
                    } else {
                        val path = viewModel.currentPath.resolve(fileName)
                        pickPaths(linkedSetOf(path))
                    }
                }
                true
            }
            R.id.action_paste -> {
                pasteFiles(currentPath)
                true
            }
            else -> false
        }

    private fun onBottomActionModeFinished() {
        val pickOptions = viewModel.pickOptions
        if (pickOptions == null) {
            viewModel.clearPasteState()
        }
    }

    private fun pasteFiles(targetDirectory: Path) {
        val pasteState = viewModel.pasteState
        val isCopy = pasteState.copy
        val sources = makePathListForJob(pasteState.files)
        // Moving also changes where the files come from. A path is itself a list of its names, so
        // "sources + targetDirectory" would add those names, which throws, instead of the path.
        val changed = if (isCopy) listOf(targetDirectory) else sources + listOf(targetDirectory)
        runWithRemoteWrite(changed) {
            if (isCopy) {
                FileJobService.copy(sources, targetDirectory, requireContext())
            } else {
                FileJobService.move(sources, targetDirectory, requireContext())
                showUndo(R.string.undo_move) { undoMove(sources, targetDirectory) }
            }
            viewModel.clearPasteState()
        }
    }

    private fun makePathListForJob(files: FileItemSet): List<Path> =
        files.map { it.path }.sortedBy { it.toUri() }

    private fun onFileNameEllipsizeChanged(fileNameEllipsize: TextUtils.TruncateAt) {
        adapter.nameEllipsize = fileNameEllipsize
    }

    override fun clearSelectedFiles() {
        viewModel.clearSelectedFiles()
    }

    override fun selectFile(file: FileItem, selected: Boolean) {
        viewModel.selectFile(file, selected)
    }

    override fun selectFiles(files: FileItemSet, selected: Boolean) {
        viewModel.selectFiles(files, selected)
    }

    override fun openFile(file: FileItem) {
        val pickOptions = viewModel.pickOptions
        if (pickOptions != null) {
            if (file.attributes.isDirectory) {
                navigateTo(file.path)
            } else {
                when (pickOptions.mode) {
                    PickOptions.Mode.OPEN_FILE -> pickFiles(fileItemSetOf(file))
                    PickOptions.Mode.CREATE_FILE -> confirmReplaceFile(file)
                    PickOptions.Mode.OPEN_DIRECTORY -> {}
                }
            }
            return
        }
        if (file.mimeType.isApk) {
            openApk(file)
            return
        }
        if (file.isListable) {
            navigateTo(file.listablePath)
            return
        }
        openFileWithIntent(file, false)
    }

    private fun openApk(file: FileItem) {
        if (!file.isListable) {
            installApk(file)
            return
        }
        when (Settings.OPEN_APK_DEFAULT_ACTION.valueCompat) {
            OpenApkDefaultAction.INSTALL -> installApk(file)
            OpenApkDefaultAction.VIEW -> viewApk(file)
            OpenApkDefaultAction.ASK -> OpenApkDialogFragment.show(file, this)
        }
    }

    override fun installApk(file: FileItem) {
        val path = file.path
        val uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            if (!path.isArchivePath) path.fileProviderUri else null
        } else {
            // PackageInstaller only supports file URI before N.
            if (path.isLinuxPath) Uri.fromFile(path.toFile()) else null
        }
        if (uri != null) {
            startActivitySafe(uri.createInstallPackageIntent())
        } else {
            FileJobService.installApk(path, requireContext())
        }
    }

    override fun viewApk(file: FileItem) {
        navigateTo(file.listablePath)
    }

    override fun convertToEpub(file: FileItem) {
        me.zhanghai.android.files.viewer.text.TextToEpub.start(
            requireContext(), viewLifecycleOwner.lifecycleScope, file.path
        )
    }

    override fun installSplitApks(file: FileItem) {
        val context = requireContext()
        val apks = SplitApkInstaller.findApks(file.path.toFile())
        if (apks.isEmpty()) {
            showToast(R.string.split_apk_install_none)
            return
        }
        showToast(getString(R.string.split_apk_install_started_format, apks.size))
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) { SplitApkInstaller.install(context, apks) }
            } catch (e: Exception) {
                e.printStackTrace()
                showToast(getString(R.string.split_apk_install_failed_format, e.toString()))
            }
        }
    }

    override fun openApkInfo(file: FileItem) {
        startActivitySafe(ApkInfoActivity.createIntent(file.path))
    }

    override fun openInFirmwareViewer(file: FileItem) {
        startActivitySafe(FirmwareActivity.createIntent(file.path))
    }

    override fun openInHexViewer(file: FileItem) {
        startActivitySafe(HexViewerActivity.createIntent(file.path))
    }

    override fun openInLogViewer(file: FileItem) {
        startActivitySafe(LogViewerActivity.createIntent(file.path))
    }

    override fun compareFile(file: FileItem) {
        startActivitySafe(FileCompareActivity.createIntent(file.path))
    }

    override fun openInNewTab(file: FileItem) {
        openInNewTask(file.listablePath)
    }

    override fun openFileWith(file: FileItem) {
        openFileWithIntent(file, true)
    }

    private fun openFileWithIntent(file: FileItem, withChooser: Boolean) {
        val path = file.path
        val mimeType = file.mimeType
        if (path.isArchivePath) {
            FileJobService.open(path, mimeType, withChooser, requireContext())
        } else {
            val intent = path.fileProviderUri.createViewIntent(mimeType)
                .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                .apply {
                    extraPath = path
                    maybeAddImageViewerActivityExtras(this, path, mimeType)
                    if (!withChooser && Settings.IMAGE_OPEN_IN_APP.valueCompat &&
                        ImageViewerActivity.canShow(mimeType)) {
                        setClass(requireContext(), ImageViewerActivity::class.java)
                    }
                    if (!withChooser && Settings.PDF_OPEN_IN_APP.valueCompat &&
                        mimeType == MimeType.PDF) {
                        setClass(requireContext(), PdfViewerActivity::class.java)
                    }
                    if (!withChooser && HwpViewerActivity.canShow(file.name)) {
                        setClass(requireContext(), HwpViewerActivity::class.java)
                    }
                    if (!withChooser && FirmwareActivity.canShow(file.name)) {
                        setClass(requireContext(), FirmwareActivity::class.java)
                    }
                    if (!withChooser && JsonViewerActivity.canShow(file.name)) {
                        setClass(requireContext(), JsonViewerActivity::class.java)
                    }
                    if (!withChooser && EpubViewerActivity.canShow(file.name)) {
                        setClass(requireContext(), EpubViewerActivity::class.java)
                    }
                    if (!withChooser && MarkdownViewerActivity.canShow(file.name)) {
                        setClass(requireContext(), MarkdownViewerActivity::class.java)
                    }
                    if (!withChooser && HtmlViewerActivity.canShow(file.name)) {
                        setClass(requireContext(), HtmlViewerActivity::class.java)
                    }
                    if (!withChooser && SheetViewerActivity.canShow(file.name)) {
                        setClass(requireContext(), SheetViewerActivity::class.java)
                    }
                    if (!withChooser && Settings.VIDEO_OPEN_IN_APP.valueCompat &&
                        VideoPlayerActivity.canShow(mimeType)) {
                        setClass(requireContext(), VideoPlayerActivity::class.java)
                    }
                }
                .let {
                    if (withChooser) {
                        it.withChooser(
                            EditFileActivity::class.createIntent()
                                .putArgs(EditFileActivity.Args(path, mimeType)),
                            OpenFileAsDialogActivity::class.createIntent()
                                .putArgs(OpenFileAsDialogFragment.Args(path))
                        )
                    } else {
                        it
                    }
                }
            startActivitySafe(intent)
        }
    }

    private fun maybeAddImageViewerActivityExtras(intent: Intent, path: Path, mimeType: MimeType) {
        if (!mimeType.isImage) {
            return
        }
        var paths = mutableListOf<Path>()
        // We need the ordered list from our adapter instead of the list from FileListLiveData.
        for (index in 0..<adapter.itemCount) {
            val file = adapter.getItem(index)
            val filePath = file.path
            if (file.mimeType.isImage || filePath == path) {
                paths.add(filePath)
            }
        }
        var position = paths.indexOf(path)
        if (position == -1) {
            return
        }
        // HACK: Don't send too many paths to avoid TransactionTooLargeException.
        if (paths.size > IMAGE_VIEWER_ACTIVITY_PATH_LIST_SIZE_MAX) {
            val start = (position - IMAGE_VIEWER_ACTIVITY_PATH_LIST_SIZE_MAX / 2)
                .coerceIn(0, paths.size - IMAGE_VIEWER_ACTIVITY_PATH_LIST_SIZE_MAX)
            paths = paths.subList(start, start + IMAGE_VIEWER_ACTIVITY_PATH_LIST_SIZE_MAX)
            position -= start
        }
        ImageViewerActivity.putExtras(intent, paths, position)
    }

    override fun cutFile(file: FileItem) {
        cutFiles(fileItemSetOf(file))
    }

    override fun copyFile(file: FileItem) {
        copyFiles(fileItemSetOf(file))
    }

    override fun toggleGalleryHidden(file: FileItem) {
        setGalleryHidden(file.path, !NoMedia.isMarked(file.path.toFile()))
    }

    private fun setGalleryHidden(path: Path, hidden: Boolean) {
        NoMedia.setHidden(requireContext().applicationContext, path.toFile(), hidden)
        rebindThumbnails()
        updateGalleryHiddenMenuItem()
    }

    private fun rebindThumbnails() {
        NoMedia.clearCache()
        adapter.notifyDataSetChanged()
    }

    private fun updateGalleryHiddenMenuItem() {
        if (!this::menuBinding.isInitialized) {
            return
        }
        val path = viewModel.currentPath
        val item = menuBinding.galleryHiddenItem
        item.isVisible = NoMedia.canMark(path)
        item.isChecked = item.isVisible && NoMedia.isMarked(path.toFile())
    }

    override fun confirmDeleteFile(file: FileItem) {
        confirmDeleteFiles(fileItemSetOf(file))
    }

    override fun showRenameFileDialog(file: FileItem) {
        runWithRemoteWrite(listOf(file.path)) { RenameFileDialogFragment.show(file, this) }
    }

    override fun hasFileWithName(name: String): Boolean = getFileWithName(name) != null

    private fun getFileWithName(name: String): FileItem? {
        val fileListData = viewModel.fileListStateful
        if (fileListData !is Success) {
            return null
        }
        return fileListData.value.find { it.name == name }
    }

    override fun renameFile(file: FileItem, newName: String) {
        runWithRemoteWrite(listOf(file.path)) {
            FileJobService.rename(file.path, newName, requireContext())
            viewModel.selectFile(file, false)
            val renamedPath = file.path.resolveSibling(newName)
            val oldName = file.path.fileName.toString()
            showUndo(R.string.undo_rename) {
                runWithRemoteWrite(listOf(renamedPath)) {
                    FileJobService.rename(renamedPath, oldName, requireContext())
                }
            }
        }
    }

    /** A note at the bottom, with a button to take back what has just been done. */
    private var undoSnackbar: Snackbar? = null

    /**
     * The message with "undo" is kept out of the way: it sits above the bottom bar instead of on
     * it, goes away after a few seconds, when it is tapped, and as soon as the list is scrolled,
     * so that it never has to be waited out.
     */
    private fun showUndo(messageRes: Int, onUndo: () -> Unit) {
        val root = view ?: return
        undoSnackbar?.dismiss()
        val snackbar = Snackbar.make(root, messageRes, UNDO_DURATION_MILLIS)
            .setAction(R.string.undo_action) { onUndo() }
        if (binding.bottomBarLayout.isVisible) {
            snackbar.anchorView = binding.bottomBarLayout
        }
        snackbar.view.setOnClickListener { snackbar.dismiss() }
        snackbar.addCallback(object : Snackbar.Callback() {
            override fun onDismissed(transientBottomBar: Snackbar?, event: Int) {
                if (undoSnackbar === snackbar) {
                    undoSnackbar = null
                }
            }
        })
        undoSnackbar = snackbar
        snackbar.show()
    }

    private val dismissUndoOnScroll = object : RecyclerView.OnScrollListener() {
        override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
            if (newState == RecyclerView.SCROLL_STATE_DRAGGING) {
                undoSnackbar?.dismiss()
            }
        }
    }

    /**
     * Puts moved files back where they came from. Only the ones that are now at the target and
     * are gone from where they were are moved, so a file that was skipped, renamed on the way
     * or is still being moved is left alone.
     */
    private fun undoMove(sources: List<Path>, targetDirectory: Path) {
        val handler = Handler(Looper.getMainLooper())
        Thread {
            val back = sources.mapNotNull { source ->
                val parent = source.parent ?: return@mapNotNull null
                try {
                    val moved = targetDirectory.resolveForeign(source.fileName)
                    if (moved.exists(LinkOption.NOFOLLOW_LINKS)
                        && !source.exists(LinkOption.NOFOLLOW_LINKS)) {
                        parent to moved
                    } else {
                        null
                    }
                } catch (e: Exception) {
                    null
                }
            }
            handler.post {
                if (!isAdded) {
                    return@post
                }
                if (back.isEmpty()) {
                    showToast(R.string.undo_nothing)
                    return@post
                }
                for ((parent, group) in back.groupBy({ it.first }, { it.second })) {
                    runWithRemoteWrite(group + listOf(parent)) {
                        FileJobService.move(group, parent, requireContext())
                    }
                }
            }
        }.start()
    }

    override fun extractFile(file: FileItem) {
        copyFile(file.createDummyArchiveRoot())
    }

    override fun showCreateArchiveDialog(file: FileItem) {
        showCreateArchiveDialog(fileItemSetOf(file))
    }

    override fun shareFile(file: FileItem) {
        shareFile(file.path, file.mimeType)
    }

    private fun shareFile(path: Path, mimeType: MimeType) {
        shareFiles(listOf(path), listOf(mimeType))
    }

    private fun shareFiles(paths: List<Path>, mimeTypes: List<MimeType>) {
        val uris = paths.map { it.fileProviderUri }
        val intent = uris.createSendStreamIntent(mimeTypes)
            .withChooser()
        startActivitySafe(intent)
    }

    override fun copyPath(file: FileItem) {
        copyPath(file.path)
    }

    override fun addBookmark(file: FileItem) {
        addBookmark(file.path)
    }

    private fun addBookmark() {
        addBookmark(currentPath)
    }

    private fun addBookmark(path: Path) {
        BookmarkDirectories.add(BookmarkDirectory(null, path))
        showToast(R.string.file_add_bookmark_success)
    }

    override fun createShortcut(file: FileItem) {
        createShortcut(file.path, file.mimeType)
    }

    private fun createShortcut() {
        createShortcut(currentPath, MimeType.DIRECTORY)
    }

    private fun createShortcut(path: Path, mimeType: MimeType) {
        val context = requireContext()
        val isDirectory = mimeType == MimeType.DIRECTORY
        val shortcutInfo = ShortcutInfoCompat.Builder(context, path.toString())
            .setShortLabel(path.name)
            .setIntent(
                if (isDirectory) {
                    FileListActivity.createViewIntent(path)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                } else {
                    OpenFileActivity.createIntent(path, mimeType)
                }
            )
            .setIcon(
                IconCompat.createWithResource(
                    context, if (isDirectory) {
                        R.mipmap.directory_shortcut_icon
                    } else {
                        R.mipmap.file_shortcut_icon
                    }
                )
            )
            .build()
        ShortcutManagerCompat.requestPinShortcut(context, shortcutInfo, null)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            showToast(R.string.shortcut_created)
        }
    }

    override fun showPropertiesDialog(file: FileItem) {
        FilePropertiesDialogFragment.show(file, this)
    }

    private fun showCreateFileDialog() {
        runWithRemoteWrite(listOf(currentPath)) { CreateFileDialogFragment.show(this) }
    }

    override fun createFile(name: String) {
        val path = currentPath.resolve(name)
        runWithRemoteWrite(listOf(path)) { FileJobService.create(path, false, requireContext()) }
    }

    private fun showCreateDirectoryDialog() {
        runWithRemoteWrite(listOf(currentPath)) { CreateDirectoryDialogFragment.show(this) }
    }

    override fun createDirectory(name: String) {
        val path = currentPath.resolve(name)
        runWithRemoteWrite(listOf(path)) { FileJobService.create(path, true, requireContext()) }
    }

    override val currentPath: Path
        get() = viewModel.currentPath

    override fun navigateToRoot(path: Path) {
        collapseSearchView()
        viewModel.resetTo(path)
    }

    override fun navigateToDefaultRoot() {
        navigateToRoot(Settings.FILE_LIST_DEFAULT_DIRECTORY.valueCompat)
    }

    override fun observeCurrentPath(owner: LifecycleOwner, observer: (Path) -> Unit) {
        viewModel.currentPathLiveData.observe(owner, observer)
    }

    override fun closeNavigationDrawer() {
        binding.drawerLayout?.closeDrawer(GravityCompat.START)
    }

    private fun ensureStorageAccess() {
        if (viewModel.isStorageAccessRequested) {
            return
        }
        if (Environment::class.supportsExternalStorageManager()) {
            if (!Environment.isExternalStorageManager()) {
                ShowRequestAllFilesAccessRationaleDialogFragment.show(this)
                viewModel.isStorageAccessRequested = true
            }
        } else if (checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            if (shouldShowRequestPermissionRationale(
                    android.Manifest.permission.WRITE_EXTERNAL_STORAGE
                )) {
                ShowRequestStoragePermissionRationaleDialogFragment.show(this)
            } else {
                requestStoragePermission()
            }
            viewModel.isStorageAccessRequested = true
        }
    }

    override fun onShowRequestAllFilesAccessRationaleResult(shouldRequest: Boolean) {
        if (shouldRequest) {
            requestAllFilesAccess()
        } else {
            viewModel.isStorageAccessRequested = false
            // This isn't an onActivityResult() callback so it's not delivered before calling
            // onResume(), and we need to do this manually.
            ensureNotificationPermission()
        }
    }

    private fun requestAllFilesAccess() {
        requestAllFilesAccessLauncher.launch(Unit)
    }

    private fun onRequestAllFilesAccessResult(isGranted: Boolean) {
        viewModel.isStorageAccessRequested = false
        if (isGranted) {
            refresh()
        }
    }

    override fun onShowRequestStoragePermissionRationaleResult(shouldRequest: Boolean) {
        if (shouldRequest) {
            requestStoragePermission()
        } else {
            viewModel.isStorageAccessRequested = false
        }
    }

    private fun requestStoragePermission() {
        requestStoragePermissionLauncher.launch(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
    }

    private fun onRequestStoragePermissionResult(isGranted: Boolean) {
        if (isGranted) {
            viewModel.isStorageAccessRequested = false
            refresh()
        } else if (shouldShowRequestPermissionRationale(
            android.Manifest.permission.WRITE_EXTERNAL_STORAGE
        )) {
            ShowRequestStoragePermissionRationaleDialogFragment.show(this)
        } else {
            ShowRequestStoragePermissionInSettingsRationaleDialogFragment.show(this)
        }
    }

    override fun onShowRequestStoragePermissionInSettingsRationaleResult(shouldRequest: Boolean) {
        if (shouldRequest) {
            requestStoragePermissionInSettings()
        } else {
            viewModel.isStorageAccessRequested = false
        }
    }

    private fun requestStoragePermissionInSettings() {
        requestStoragePermissionInSettingsLauncher.launch(Unit)
    }

    private fun onRequestStoragePermissionInSettingsResult(isGranted: Boolean) {
        viewModel.isStorageAccessRequested = false
        if (isGranted) {
            refresh()
        }
    }

    private fun ensureNotificationPermission() {
        if (viewModel.isNotificationPermissionRequested) {
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED) {
                if (shouldShowRequestPermissionRationale(
                        android.Manifest.permission.POST_NOTIFICATIONS
                    )) {
                    ShowRequestNotificationPermissionRationaleDialogFragment.show(this)
                } else {
                    requestNotificationPermission()
                }
                viewModel.isNotificationPermissionRequested = true
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    override fun onShowRequestNotificationPermissionRationaleResult(shouldRequest: Boolean) {
        if (shouldRequest) {
            requestNotificationPermission()
        } else {
            viewModel.isNotificationPermissionRequested = false
        }
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun requestNotificationPermission() {
        requestNotificationPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun onRequestNotificationPermissionResult(isGranted: Boolean) {
        if (isGranted) {
            viewModel.isNotificationPermissionRequested = false
        } else if (shouldShowRequestPermissionRationale(
            android.Manifest.permission.POST_NOTIFICATIONS
        )) {
            ShowRequestNotificationPermissionRationaleDialogFragment.show(this)
        } else {
            ShowRequestNotificationPermissionInSettingsRationaleDialogFragment.show(this)
        }
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    override fun onShowRequestNotificationPermissionInSettingsRationaleResult(
        shouldRequest: Boolean
    ) {
        if (shouldRequest) {
            requestNotificationPermissionInSettings()
        } else {
            viewModel.isNotificationPermissionRequested = false
        }
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun requestNotificationPermissionInSettings() {
        requestNotificationPermissionInSettingsLauncher.launch(Unit)
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun onRequestNotificationPermissionInSettingsResult(isGranted: Boolean) {
        if (isGranted) {
            viewModel.isNotificationPermissionRequested = false
        }
    }

    companion object {
        private const val UNDO_DURATION_MILLIS = 6000

        private const val ACTION_VIEW_DOWNLOADS =
            "me.zhanghai.android.files.intent.action.VIEW_DOWNLOADS"

        private const val IMAGE_VIEWER_ACTIVITY_PATH_LIST_SIZE_MAX = 1000
    }

    private class RequestAllFilesAccessContract : ActivityResultContract<Unit, Boolean>() {
        @RequiresApi(Build.VERSION_CODES.R)
        override fun createIntent(context: Context, input: Unit): Intent =
            Environment::class.createManageAppAllFilesAccessPermissionIntent(context.packageName)

        @RequiresApi(Build.VERSION_CODES.R)
        override fun parseResult(resultCode: Int, intent: Intent?): Boolean =
            Environment.isExternalStorageManager()
    }

    private class RequestPermissionInSettingsContract(private val permissionName: String)
        : ActivityResultContract<Unit, Boolean>() {
        override fun createIntent(context: Context, input: Unit): Intent =
            Intent(
                android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", context.packageName, null)
            )

        override fun parseResult(resultCode: Int, intent: Intent?): Boolean =
            application.checkSelfPermissionCompat(permissionName) ==
                PackageManager.PERMISSION_GRANTED
    }

    @Parcelize
    class Args(val intent: Intent) : ParcelableArgs

    private class Binding private constructor(
        val root: View,
        val drawerLayout: DrawerLayout? = null,
        val persistentDrawerLayout: PersistentDrawerLayout? = null,
        val persistentBarLayout: PersistentBarLayout,
        val appBarLayout: CoordinatorAppBarLayout,
        val toolbar: Toolbar,
        val overlayToolbar: Toolbar,
        val breadcrumbLayout: BreadcrumbLayout,
        val searchSubfoldersCheck: CheckBox,
        val filterBar: View,
        val filterGroup: FilterGroupLayout,
        val remoteLockBar: View,
        val remoteLockText: TextView,
        val remoteLockSettingsButton: View,
        val contentLayout: ViewGroup,
        val progress: ProgressBar,
        val errorLayout: View,
        val errorText: TextView,
        val errorRetryButton: View,
        val errorSettingsButton: View,
        val errorDetailsButton: View,
        val emptyView: View,
        val swipeRefreshLayout: SwipeRefreshLayout,
        val recyclerView: RecyclerView,
        val bottomBarLayout: ViewGroup,
        val bottomToolbar: Toolbar,
        val bottomCreateFileNameEdit: EditText,
        val selectionBar: ViewGroup,
        val quickBar: ViewGroup,
        val speedDialView: SpeedDialView,
        val closeTabButton: View
    ) {
        companion object {
            fun inflate(
                inflater: LayoutInflater,
                root: ViewGroup?,
                attachToRoot: Boolean
            ): Binding {
                val binding = FileListFragmentBinding.inflate(inflater, root, attachToRoot)
                val bindingRoot = binding.root
                val includeBinding = FileListFragmentIncludeBinding.bind(bindingRoot)
                val appBarBinding = FileListFragmentAppBarIncludeBinding.bind(bindingRoot)
                val contentBinding = FileListFragmentContentIncludeBinding.bind(bindingRoot)
                val bottomBarBinding = FileListFragmentBottomBarIncludeBinding.bind(bindingRoot)
                val speedDialBinding = FileListFragmentSpeedDialIncludeBinding.bind(bindingRoot)
                return Binding(
                    bindingRoot, includeBinding.drawerLayout, includeBinding.persistentDrawerLayout,
                    includeBinding.persistentBarLayout, appBarBinding.appBarLayout,
                    appBarBinding.toolbar, appBarBinding.overlayToolbar,
                    appBarBinding.breadcrumbLayout, appBarBinding.searchSubfoldersCheck,
                    appBarBinding.filterBar,
                    appBarBinding.filterGroup, appBarBinding.remoteLockBar,
                    appBarBinding.remoteLockText, appBarBinding.remoteLockSettingsButton,
                    contentBinding.contentLayout,
                    contentBinding.progress, contentBinding.errorLayout, contentBinding.errorText,
                    contentBinding.errorRetryButton, contentBinding.errorSettingsButton,
                    contentBinding.errorDetailsButton, contentBinding.emptyView,
                    contentBinding.swipeRefreshLayout, contentBinding.recyclerView,
                    bottomBarBinding.bottomBarLayout, bottomBarBinding.bottomToolbar,
                    bottomBarBinding.bottomCreateFileNameEdit, bottomBarBinding.selectionBar,
                    bottomBarBinding.quickBar,
                    speedDialBinding.speedDialView, speedDialBinding.closeTabButton
                )
            }
        }
    }

    private class MenuBinding private constructor(
        val menu: Menu,
        val searchItem: MenuItem,
        val viewItem: MenuItem,
        val sortItem: MenuItem,
        val viewGridItem: MenuItem,
        val viewGridMediumItem: MenuItem,
        val viewGridSmallItem: MenuItem,
        val viewListLargeItem: MenuItem,
        val viewListItem: MenuItem,
        val viewListSmallItem: MenuItem,
        val spacingWideItem: MenuItem,
        val spacingMediumItem: MenuItem,
        val spacingNarrowItem: MenuItem,
        val sortByNameItem: MenuItem,
        val sortByTypeItem: MenuItem,
        val sortBySizeItem: MenuItem,
        val sortByLastModifiedItem: MenuItem,
        val sortOrderAscendingItem: MenuItem,
        val sortDirectoriesFirstItem: MenuItem,
        val viewSortPathSpecificItem: MenuItem,
        val selectAllItem: MenuItem,
        val showHiddenFilesItem: MenuItem,
        val galleryHiddenItem: MenuItem
    ) {
        companion object {
            fun inflate(menu: Menu, inflater: MenuInflater): MenuBinding {
                inflater.inflate(R.menu.file_list, menu)
                return MenuBinding(
                    menu, menu.findItem(R.id.action_search), menu.findItem(R.id.action_view),
                    menu.findItem(R.id.action_sort),
                    menu.findItem(R.id.action_view_grid),
                    menu.findItem(R.id.action_view_grid_medium),
                    menu.findItem(R.id.action_view_grid_small),
                    menu.findItem(R.id.action_view_list_large),
                    menu.findItem(R.id.action_view_list),
                    menu.findItem(R.id.action_view_list_small),
                    menu.findItem(R.id.action_spacing_wide),
                    menu.findItem(R.id.action_spacing_medium),
                    menu.findItem(R.id.action_spacing_narrow),
                    menu.findItem(R.id.action_sort_by_name),
                    menu.findItem(R.id.action_sort_by_type),
                    menu.findItem(R.id.action_sort_by_size),
                    menu.findItem(R.id.action_sort_by_last_modified),
                    menu.findItem(R.id.action_sort_order_ascending),
                    menu.findItem(R.id.action_sort_directories_first),
                    menu.findItem(R.id.action_view_sort_path_specific),
                    menu.findItem(R.id.action_select_all),
                    menu.findItem(R.id.action_show_hidden_files),
                    menu.findItem(R.id.action_gallery_hidden)
                )
            }
        }
    }
}
