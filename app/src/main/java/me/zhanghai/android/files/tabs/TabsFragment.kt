package me.zhanghai.android.files.tabs

import com.google.android.material.dialog.MaterialAlertDialogBuilder
import me.zhanghai.android.files.filejob.FileJobService
import android.os.Bundle
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.OnBackPressedCallback
import androidx.core.os.BundleCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.annotation.DrawableRes
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.viewpager2.adapter.FragmentStateAdapter
import androidx.viewpager2.widget.ViewPager2
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.tabs.TabLayoutMediator
import java8.nio.file.Path
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import me.zhanghai.android.files.R
import me.zhanghai.android.files.databinding.TabItemBinding
import me.zhanghai.android.files.databinding.TabsFragmentBinding
import me.zhanghai.android.files.filejob.FileTransfer
import me.zhanghai.android.files.filejob.FileTransferDialogFragment
import me.zhanghai.android.files.filejob.FileTransfers
import me.zhanghai.android.files.filejob.formatRemaining
import me.zhanghai.android.files.filejob.formatSpeed
import me.zhanghai.android.files.filelist.toUserFriendlyString
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.util.addOnBackPressedCallback
import me.zhanghai.android.files.util.showToast
import me.zhanghai.android.files.util.valueCompat

class TabsFragment : Fragment(), TabHost {
    private val tabs = mutableListOf<TabSpec>()
    private var nextId = HOME_ID + 1

    private var binding: TabsFragmentBinding? = null
    private var mediator: TabLayoutMediator? = null

    /** The tab to be shown once the restored tabs have their pages. */
    private var restoredPosition = 0

    /** Tabs closed last, with their positions, so that closing can be undone. */
    private var closedTabs: List<Pair<Int, TabSpec>> = emptyList()

    /** The tabs in the order they were shown, the one shown last at the end. */
    private val visited = mutableListOf<Long>()

    private fun noteShown(tabId: Long) {
        visited.remove(tabId)
        visited.add(tabId)
    }

    /** The tab shown before [tabId] that is still open, or the home tab. */
    private fun tabBefore(tabId: Long, leaving: Set<Long> = setOf(tabId)): Long =
        visited.lastOrNull { id -> id !in leaving && tabs.any { it.id == id } } ?: HOME_ID

    /** Tabs that currently must not be swiped away, e.g. because their drawer is open. */
    private val swipeBlockers = mutableSetOf<Long>()

    private val leaveTabCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            if (Settings.TABS_RESTORE.valueCompat) {
                // Leaving the app with the back button must not close the tabs to be restored.
                // Back goes to the tab that was shown before this one.
                val current = currentTabId
                val target = tabBefore(current)
                visited.remove(current)
                selectTab(target)
            } else if (tabs.find { it.id == currentTabId }?.isPinned == true) {
                // A pinned tab is not closed by going back.
                selectTab(tabBefore(currentTabId))
            } else {
                closeTabs(setOf(currentTabId))
            }
        }
    }

    val allTabs: List<TabSpec>
        get() = tabs.toList()

    val currentTabId: Long
        get() = binding?.let { tabs.getOrNull(it.viewPager.currentItem)?.id } ?: HOME_ID

    val canReopenTabs: Boolean
        get() = closedTabs.isNotEmpty()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (savedInstanceState != null) {
            tabs += BundleCompat.getParcelableArrayList(
                savedInstanceState, STATE_TABS, TabSpec::class.java
            )!!
            nextId = savedInstanceState.getLong(STATE_NEXT_ID)
        } else {
            tabs += TabSpec(HOME_ID, null, getString(R.string.tabs_home))
            restoreTabs()
            openRequestedFolder()
        }
    }

    /** A folder asked for when the page was started is shown in its own tab, or in the one it has. */
    private fun openRequestedFolder() {
        val uri = arguments?.getString(ARGUMENT_OPEN_URI) ?: return
        val existing = tabs.indexOfFirst { it.pathUri == uri }
        if (existing != -1) {
            restoredPosition = existing
            return
        }
        if (tabs.size >= maxTabs) {
            return
        }
        val spec = TabSpec(nextId, uri, "")
        val path = spec.path ?: return
        spec.title = path.fileName?.toString() ?: path.toUserFriendlyString()
        tabs += spec
        ++nextId
        restoredPosition = tabs.lastIndex
    }

    private fun restoreTabs() {
        if (!Settings.TABS_RESTORE.valueCompat) {
            return
        }
        val state = TabStore.load(requireContext()) ?: return
        for (savedTab in state.folderTabs.take(maxTabs - 1)) {
            val tab = TabSpec(nextId, savedTab.pathUri, savedTab.title, savedTab.isPinned)
            if (tab.path != null) {
                tabs += tab
                ++nextId
            }
        }
        restoredPosition = state.currentIndex.coerceIn(0, tabs.lastIndex)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)

        outState.putParcelableArrayList(STATE_TABS, ArrayList(tabs))
        outState.putLong(STATE_NEXT_ID, nextId)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View =
        TabsFragmentBinding.inflate(inflater, container, false)
            .also { binding = it }
            .root

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        live = this
        val binding = binding!!
        // Handle the system bars once here, so that the pages below don't apply them again.
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { root, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
                    or WindowInsetsCompat.Type.ime()
            )
            root.updatePadding(bars.left, bars.top, bars.right, bars.bottom)
            WindowInsetsCompat.CONSUMED
        }
        // Registered before the pages so that their own back callbacks take precedence.
        addOnBackPressedCallback(leaveTabCallback)
        binding.viewPager.adapter = PagerAdapter()
        // Keep every page alive, so that each tab keeps its folder and scroll position.
        binding.viewPager.offscreenPageLimit = MAX_TABS
        // The page that is leaving fades and shrinks a little, the way tabs move on an iPhone.
        binding.viewPager.setPageTransformer { page, position ->
            val distance = Math.abs(position).coerceAtMost(1f)
            page.alpha = 1f - 0.25f * distance
            val scale = 1f - 0.04f * distance
            page.scaleX = scale
            page.scaleY = scale
        }
        val position = restoredPosition
        restoredPosition = 0
        if (position != 0) {
            binding.viewPager.setCurrentItem(position, false)
        }
        binding.viewPager.registerOnPageChangeCallback(
            object : ViewPager2.OnPageChangeCallback() {
                // The tab bar follows the pages, so that it moves as fast as they do, also while
                // the finger drags them.
                override fun onPageScrolled(
                    position: Int,
                    positionOffset: Float,
                    positionOffsetPixels: Int
                ) {
                    pagerPosition = position + positionOffset
                    refreshTitles()
                    updateHomeAlpha()
                }

                override fun onPageSelected(position: Int) {
                    tabs.getOrNull(position)?.let { noteShown(it.id) }
                    applyTabWidths()
                    updateState()
                    saveTabs()
                }
            }
        )
        mediator = TabLayoutMediator(binding.tabLayout, binding.viewPager) { tab, tabPosition ->
            val spec = tabs[tabPosition]
            if (spec.id == HOME_ID) {
                // The home button next to the tab bar takes its place, so it never scrolls away.
                tab.view.isVisible = false
                return@TabLayoutMediator
            }
            val itemBinding = TabItemBinding.inflate(layoutInflater, binding.tabLayout, false)
            itemBinding.closeButton.setOnClickListener { closeTabs(setOf(spec.id)) }
            tab.customView = itemBinding.root
            bindTabItem(itemBinding, spec, tabFraction(tabPosition))
            // Pins the tab, or lets it go again.
            tab.view.setOnLongClickListener {
                tab.view.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                val pinned = !spec.isPinned
                setPinned(setOf(spec.id), pinned)
                showToast(if (pinned) R.string.tabs_pinned_toast else R.string.tabs_unpinned_toast)
                true
            }
        }.also { it.attach() }
        binding.tabLayout.addOnTabSelectedListener(
            object : com.google.android.material.tabs.TabLayout.OnTabSelectedListener {
                override fun onTabSelected(tab: com.google.android.material.tabs.TabLayout.Tab) {
                    applyTabWidths()
                }

                override fun onTabUnselected(tab: com.google.android.material.tabs.TabLayout.Tab) {}

                // Tapping the tab that is shown goes back to the top of its list.
                override fun onTabReselected(tab: com.google.android.material.tabs.TabLayout.Tab) {
                    val id = tabs.getOrNull(tab.position)?.id ?: return
                    (childFragmentManager.findFragmentByTag("f$id") as? LazyTabFragment)
                        ?.fileListFragment?.scrollToTop()
                }
            }
        )
        binding.homeButton.setOnClickListener {
            binding.viewPager.setCurrentItem(0, true)
        }
        binding.manageButton.setOnClickListener { showTabManager() }
        if (position != 0) {
            // The tab bar can only scroll to the tab after it is laid out.
            binding.tabLayout.post { this.binding?.tabLayout?.getTabAt(position)?.select() }
        }
        visited.clear()
        visited.add(HOME_ID)
        tabs.getOrNull(position)?.let { noteShown(it.id) }
        updateState()
        watchTransfers()
    }

    /** Shows the running transfers above the pages, and their details when one takes a while. */
    private fun watchTransfers() {
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                binding!!.transferBar.setOnClickListener {
                    FileTransferDialogFragment.show(childFragmentManager)
                }
                while (true) {
                    val transfers = FileTransfers.snapshot()
                    updateTransferBar(transfers)
                    if (!childFragmentManager.isStateSaved
                        && FileTransfers.takeUnshown(TRANSFER_DIALOG_DELAY_MILLIS)) {
                        FileTransferDialogFragment.show(childFragmentManager)
                    }
                    delay(TRANSFER_UPDATE_INTERVAL_MILLIS)
                }
            }
        }
    }

    private fun confirmCancelTransfer(jobId: Int) {
        MaterialAlertDialogBuilder(requireContext())
            .setMessage(R.string.transfer_bar_cancel_title)
            .setPositiveButton(R.string.transfer_bar_cancel_confirm) { _, _ ->
                FileJobService.cancelJob(jobId)
            }
            .setNegativeButton(R.string.transfer_bar_cancel_keep, null)
            .show()
    }

    private fun updateTransferBar(transfers: List<FileTransfer>) {
        val binding = binding ?: return
        val transfer = transfers.firstOrNull()
        val finished = if (transfer == null) {
            FileTransfers.recentlyFinished(TRANSFER_FINISHED_MILLIS)
        } else {
            null
        }
        binding.transferBar.isVisible = transfer != null || finished != null
        binding.transferText.isVisible = transfer != null
        binding.transferProgress.isVisible = transfer != null
        binding.transferCancelButton.isVisible = transfer != null
        binding.transferBar.isClickable = transfer != null
        if (finished != null) {
            binding.transferNameText.text = if (finished.fileCount > 1) {
                getString(R.string.transfer_bar_finished_count_format, finished.fileCount)
            } else {
                getString(R.string.transfer_bar_finished_format, finished.fileName)
            }
        }
        if (transfer == null) {
            return
        }
        binding.transferNameText.text = if (transfer.fileCount > 1) {
            getString(
                R.string.transfer_file_format, transfer.fileIndex, transfer.fileCount,
                transfer.fileName
            )
        } else {
            transfer.fileName
        }
        binding.transferCancelButton.setOnClickListener { confirmCancelTransfer(transfer.jobId) }
        val context = binding.root.context
        val text = if (transfer.isDelete) {
            "${getString(R.string.transfer_percent_format, transfer.percent)} · " +
                transfer.title
        } else {
            getString(
                R.string.transfer_bar_format, transfer.percent, transfer.formatSpeed(context),
                transfer.formatRemaining(context)
            )
        }
        binding.transferText.text = if (transfers.size > 1) {
            getString(R.string.transfer_bar_more_format, text, transfers.size - 1)
        } else {
            text
        }
        binding.transferProgress.setProgressCompat(transfer.percent, true)
    }

    override fun onStop() {
        super.onStop()

        saveTabs()
    }

    override fun onDestroyView() {
        super.onDestroyView()

        if (live === this) {
            live = null
        }
        mediator?.detach()
        mediator = null
        binding?.viewPager?.adapter = null
        binding = null
        swipeBlockers.clear()
    }

    private fun saveTabs() {
        val binding = binding ?: return
        val context = requireContext()
        if (Settings.TABS_RESTORE.valueCompat) {
            TabStore.save(context, tabs, binding.viewPager.currentItem)
        } else {
            TabStore.clear(context)
        }
    }

    private fun showTabManager() {
        if (childFragmentManager.findFragmentByTag(TAG_MANAGER) == null
            && !childFragmentManager.isStateSaved) {
            TabManagerDialogFragment().show(childFragmentManager, TAG_MANAGER)
        }
    }

    /** How many tabs may be open, including the home tab. */
    private val maxTabs: Int
        get() = ((Settings.TABS_MAX.valueCompat.toIntOrNull() ?: 4).coerceIn(1, MAX_TABS - 1)) + 1

    override fun openTab(path: Path) {
        val binding = binding ?: return
        val uri = path.toUri().toString()
        // A folder that is open already is shown, not opened a second time.
        val existing = tabs.firstOrNull { it.id != HOME_ID && it.pathUri == uri }
        if (existing != null) {
            selectTab(existing.id)
            showToast(getString(R.string.tabs_already_open_format, existing.title))
            return
        }
        if (tabs.size >= maxTabs && tabs.none { it.id != HOME_ID && !it.isPinned }) {
            showToast(R.string.tabs_all_pinned)
            return
        }
        val title = path.fileName?.toString() ?: path.toUserFriendlyString()
        val originId = currentTabId
        var shown = binding.viewPager.currentItem
        val newId = nextId++
        if (tabs.size >= maxTabs && shown + 1 < tabs.size && !tabs[shown + 1].isPinned) {
            // Full, and there is a tab right after this one: the new folder takes its place.
            val position = shown + 1
            val old = tabs.removeAt(position)
            closedTabs = listOf(position to old)
            swipeBlockers -= old.id
            binding.viewPager.adapter!!.notifyItemRemoved(position)
            tabs.add(position, TabSpec(newId, uri, title))
            binding.viewPager.adapter!!.notifyItemInserted(position)
            binding.viewPager.setCurrentItem(position, false)
            updateState()
            saveTabs()
            offerUndo(R.string.tabs_replaced_format, newId, position, old, originId)
            return
        }
        // Full: the first tab that is not pinned makes room.
        var removed: TabSpec? = null
        var removedIndex = 1
        while (tabs.size >= maxTabs && tabs.size > 1) {
            val index = tabs.indexOfFirst { it.id != HOME_ID && !it.isPinned }
            if (index == -1) {
                break
            }
            val first = tabs.removeAt(index)
            if (removed == null) {
                removed = first
                removedIndex = index
            }
            swipeBlockers -= first.id
            closedTabs = listOf(index to first)
            binding.viewPager.adapter!!.notifyItemRemoved(index)
            // The shown tab moved one place to the front, or was the one that went.
            shown = when {
                shown > index -> shown - 1
                shown == index -> index - 1
                else -> shown
            }
        }
        // The new tab comes right after the one that is shown.
        val position = (shown + 1).coerceIn(1, tabs.size)
        tabs.add(position, TabSpec(newId, uri, title))
        binding.viewPager.adapter!!.notifyItemInserted(position)
        binding.viewPager.setCurrentItem(position, false)
        updateState()
        saveTabs()
        if (removed != null) {
            offerUndo(R.string.tabs_closed_format, newId, removedIndex, removed, originId)
        }
    }

    fun setPinned(tabIds: Set<Long>, isPinned: Boolean) {
        for (spec in tabs) {
            if (spec.id != HOME_ID && spec.id in tabIds) {
                spec.isPinned = isPinned
            }
        }
        refreshTitles()
        saveTabs()
    }

    override fun showFolderTab(path: Path) {
        val uri = path.toUri().toString()
        tabs.firstOrNull { it.id != HOME_ID && it.pathUri == uri }?.let { selectTab(it.id) }
    }

    override fun getOtherFolderTabs(tabId: Long): List<Pair<String, Path>> =
        tabs.filter { it.id != HOME_ID && it.id != tabId }
            .mapNotNull { spec -> spec.path?.let { displayTitle(spec) to it } }

    /** Says which tab went away to make room, and lets the person bring it back. */
    private fun offerUndo(
        @androidx.annotation.StringRes messageRes: Int,
        newId: Long,
        oldPosition: Int,
        old: TabSpec,
        originId: Long
    ) {
        val root = binding?.root ?: return
        Snackbar.make(root, getString(messageRes, old.title), Snackbar.LENGTH_LONG)
            .setAction(R.string.tabs_undo) {
                val binding = binding ?: return@setAction
                val index = tabs.indexOfFirst { it.id == newId }
                if (index != -1) {
                    tabs.removeAt(index)
                    swipeBlockers -= newId
                    binding.viewPager.adapter!!.notifyItemRemoved(index)
                }
                val position = oldPosition.coerceIn(1, tabs.size)
                tabs.add(position, TabSpec(nextId++, old.pathUri, old.title, old.isPinned))
                binding.viewPager.adapter!!.notifyItemInserted(position)
                closedTabs = emptyList()
                // Back to the tab that was shown before.
                showAfterChange(if (tabs.any { it.id == originId }) originId else HOME_ID)
            }
            .show()
    }

    fun selectTab(tabId: Long) {
        val position = tabs.indexOfFirst { it.id == tabId }
        if (position != -1) {
            binding?.viewPager?.setCurrentItem(position, false)
        }
    }

    /** The home tab is never closed. */
    fun closeTabs(tabIds: Set<Long>) {
        val binding = binding ?: return
        val closed = tabs.withIndex()
            .filter { it.value.id != HOME_ID && it.value.id in tabIds }
            .map { it.index to it.value }
        if (closed.isEmpty()) {
            return
        }
        val currentPosition = binding.viewPager.currentItem
        // The current tab if it stays, else the tab that was shown before it.
        val currentId = tabs[currentPosition].id
        val targetId = if (currentId !in tabIds || currentId == HOME_ID) {
            currentId
        } else {
            tabBefore(currentId, tabIds + currentId)
        }
        closedTabs = closed
        for ((position, tab) in closed.asReversed()) {
            tabs.removeAt(position)
            swipeBlockers -= tab.id
            binding.viewPager.adapter!!.notifyItemRemoved(position)
        }
        showAfterChange(targetId)
    }

    fun reopenClosedTabs() {
        val binding = binding ?: return
        val targetId = currentTabId
        for ((position, tab) in closedTabs) {
            if (tabs.size >= maxTabs) {
                showToast(getString(R.string.tabs_limit_format, maxTabs - 1))
                break
            }
            val insertPosition = position.coerceIn(1, tabs.size)
            tabs.add(insertPosition, TabSpec(nextId++, tab.pathUri, tab.title))
            binding.viewPager.adapter!!.notifyItemInserted(insertPosition)
        }
        closedTabs = emptyList()
        showAfterChange(targetId)
    }

    /** Puts the tabs in the order of [tabIds]. The home tab stays first. */
    fun reorderTabs(tabIds: List<Long>) {
        val binding = binding ?: return
        val targetId = currentTabId
        var position = 1
        for (tabId in tabIds) {
            if (tabId == HOME_ID) {
                continue
            }
            val oldPosition = tabs.indexOfFirst { it.id == tabId }
            if (oldPosition == -1) {
                continue
            }
            if (oldPosition != position) {
                tabs.add(position, tabs.removeAt(oldPosition))
                binding.viewPager.adapter!!.notifyItemMoved(oldPosition, position)
            }
            ++position
        }
        showAfterChange(targetId)
    }

    private fun showAfterChange(targetId: Long) {
        binding?.viewPager?.post {
            selectTab(targetId)
            updateState()
            saveTabs()
        }
    }

    override fun getTabPath(tabId: Long): Path? = tabs.find { it.id == tabId }?.path

    override fun onTabPathChanged(tabId: Long, path: Path) {
        val tab = tabs.find { it.id == tabId } ?: return
        val pathUri = path.toUri().toString()
        if (tab.pathUri != pathUri) {
            tab.pathUri = pathUri
            // The icon follows the folder, as when going into an archive.
            refreshTitles()
            saveTabs()
        }
    }

    override fun onTabTitleChanged(tabId: Long, title: String) {
        val position = tabs.indexOfFirst { it.id == tabId }
        if (position == -1 || tabs[position].title == title) {
            return
        }
        tabs[position].title = title
        refreshTitles()
        saveTabs()
    }

    override fun closeTab(tabId: Long) {
        val root = binding?.root ?: return
        if (tabs.find { it.id == tabId }?.isPinned == true) {
            showToast(R.string.tabs_pinned_cannot_close)
            return
        }
        closeTabs(setOf(tabId))
        // A tab closed by a button or a pinch can be got back at once.
        Snackbar.make(root, R.string.tabs_closed, Snackbar.LENGTH_LONG)
            .setAction(R.string.tabs_reopen) { reopenClosedTabs() }
            .show()
    }

    override fun closeAllTabs() {
        val ids = tabs.filter { it.id != HOME_ID && !it.isPinned }.map { it.id }.toSet()
        if (ids.isEmpty()) {
            showToast(R.string.tabs_pinned_cannot_close)
            return
        }
        val hasPinned = tabs.any { it.id != HOME_ID && it.isPinned }
        closeTabs(ids)
        showCenterMessage(
            getString(if (hasPinned) R.string.tabs_all_closed_but_pinned else R.string.tabs_all_closed)
        )
    }

    /** A short note in the middle of the screen, which goes away by itself. */
    private fun showCenterMessage(message: String) {
        val content = activity?.findViewById<ViewGroup>(android.R.id.content) ?: return
        val context = content.context
        val density = resources.displayMetrics.density
        val text = android.widget.TextView(context).apply {
            this.text = message
            setTextColor(android.graphics.Color.WHITE)
            textSize = 18f
            gravity = android.view.Gravity.CENTER
            val horizontal = (24 * density).toInt()
            val vertical = (16 * density).toInt()
            setPadding(horizontal, vertical, horizontal, vertical)
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(android.graphics.Color.argb(224, 40, 40, 40))
                cornerRadius = 16 * density
            }
            elevation = 12 * density
            alpha = 0f
        }
        content.addView(
            text,
            android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                android.view.Gravity.CENTER
            )
        )
        text.animate().alpha(1f).setDuration(150).withEndAction {
            text.animate().alpha(0f).setStartDelay(1400).setDuration(300)
                .withEndAction { content.removeView(text) }
        }
    }

    override fun setSwipeEnabled(tabId: Long, enabled: Boolean) {
        if (enabled) {
            swipeBlockers -= tabId
        } else {
            swipeBlockers += tabId
        }
        updateState()
    }

    /** The folder name as it is; a pinned tab shows the pin on its icon. */
    private fun displayTitle(spec: TabSpec): String = spec.title

    /** Where the pages are, in tabs: 2.5 is half way from the third tab to the fourth. */
    private var pagerPosition = 0f

    /** How much a tab is the shown one: 1 when it is, 0 when the pages are a tab or more away. */
    private fun tabFraction(position: Int): Float {
        val binding = binding ?: return 0f
        val pager = if (binding.viewPager.scrollState == ViewPager2.SCROLL_STATE_IDLE) {
            binding.viewPager.currentItem.toFloat()
        } else {
            pagerPosition
        }
        return (1f - kotlin.math.abs(pager - position)).coerceIn(0f, 1f)
    }

    /**
     * The tab that is shown has its name under the icon and a close button, and the others only a
     * dimmed icon, so that many tabs fit in the bar and the one in use stands out. The name and
     * the button grow and fade in with [fraction], as the pages arrive.
     */
    private fun bindTabItem(itemBinding: TabItemBinding, spec: TabSpec, fraction: Float) {
        val density = resources.displayMetrics.density
        val title = displayTitle(spec)
        val iconRes = tabIconRes(findTabKind(spec.pathUri))
        if (itemBinding.iconImage.tag != iconRes) {
            itemBinding.iconImage.setImageResource(iconRes)
            itemBinding.iconImage.tag = iconRes
        }
        itemBinding.iconImage.alpha = INACTIVE_ICON_ALPHA + (1f - INACTIVE_ICON_ALPHA) * fraction
        itemBinding.pinBadge.isVisible = spec.isPinned
        itemBinding.root.contentDescription = title

        val titleText = itemBinding.titleText
        if (titleText.text.toString() != title) {
            titleText.text = title
        }
        val maxWidth = (SHOWN_TITLE_WIDTH_DP * density).toInt()
        titleText.isVisible = fraction > 0.01f
        titleText.alpha = fraction
        val titleParams = titleText.layoutParams
        if (fraction >= 1f) {
            titleParams.width = ViewGroup.LayoutParams.WRAP_CONTENT
            titleText.maxWidth = maxWidth
            titleText.ellipsize = android.text.TextUtils.TruncateAt.END
        } else {
            val natural = titleText.paint.measureText(title).toInt().coerceAtMost(maxWidth)
            titleParams.width = (natural * fraction).toInt().coerceAtLeast(1)
            titleText.ellipsize = null
        }
        titleText.layoutParams = titleParams

        val closeButton = itemBinding.closeButton
        closeButton.isVisible = !spec.isPinned && fraction > 0.01f
        closeButton.alpha = fraction
        closeButton.isEnabled = fraction > 0.9f
        val closeParams = closeButton.layoutParams
        closeParams.width = (CLOSE_BUTTON_WIDTH_DP * density * fraction).toInt().coerceAtLeast(1)
        closeButton.layoutParams = closeParams
    }

    private fun updateHomeAlpha() {
        val binding = binding ?: return
        val fraction = tabFraction(0)
        binding.homeIcon.alpha = INACTIVE_ICON_ALPHA + (1f - INACTIVE_ICON_ALPHA) * fraction
        binding.homeLabel.alpha = fraction
        binding.homeLabel.visibility = if (fraction > 0.01f) View.VISIBLE else View.GONE
    }

    @DrawableRes
    private fun tabIconRes(kind: TabKind): Int =
        when (kind) {
            TabKind.HOME -> R.drawable.home_tab_icon_24dp
            TabKind.INTERNAL -> R.drawable.device_icon_white_24dp
            TabKind.SD_CARD -> R.drawable.sd_card_icon_white_24dp
            TabKind.REMOTE -> R.drawable.computer_icon_white_24dp
            TabKind.CLOUD -> R.drawable.tab_cloud_icon_24dp
            TabKind.ARCHIVE -> R.drawable.archive_icon_control_normal_24dp
            TabKind.FOLDER -> R.drawable.directory_icon_white_24dp
        }

    private fun applyTabWidths() {
        refreshTitles()
    }

    private fun refreshTitles() {
        val binding = binding ?: return
        for ((position, spec) in tabs.withIndex()) {
            if (spec.id == HOME_ID) {
                continue
            }
            binding.tabLayout.getTabAt(position)?.customView
                ?.let { TabItemBinding.bind(it) }
                ?.let { bindTabItem(it, spec, tabFraction(position)) }
        }
    }


    private fun updateState() {
        val binding = binding ?: return
        refreshTitles()
        binding.manageButton.text = (tabs.size - 1).toString()
        val position = binding.viewPager.currentItem
        if (position !in tabs.indices) {
            return
        }
        val tabId = tabs[position].id
        binding.homeButton.isSelected = tabId == HOME_ID
        updateHomeAlpha()
        leaveTabCallback.isEnabled = tabId != HOME_ID
        binding.viewPager.isUserInputEnabled = tabId !in swipeBlockers
    }

    fun onKeyShortcut(keyCode: Int, event: KeyEvent): Boolean {
        if (binding == null) {
            return false
        }
        val page = childFragmentManager.fragments
            .filterIsInstance<LazyTabFragment>()
            .firstOrNull { it.isResumed }
        return page?.fileListFragment?.onKeyShortcut(keyCode, event) ?: false
    }

    private inner class PagerAdapter : FragmentStateAdapter(this) {
        override fun getItemCount(): Int = tabs.size

        override fun getItemId(position: Int): Long = tabs[position].id

        override fun containsItem(itemId: Long): Boolean = tabs.any { it.id == itemId }

        override fun createFragment(position: Int): Fragment {
            val spec = tabs[position]
            if (spec.id == HOME_ID) {
                return HomeTabFragment()
            }
            return LazyTabFragment().apply {
                arguments = Bundle().apply { putLong(ARGUMENT_TAB_ID, spec.id) }
            }
        }
    }

    companion object {
        const val ARGUMENT_TAB_ID = "me.zhanghai.android.files.tabs.TAB_ID"

        const val HOME_ID = 0L

        /** A folder to show in a tab when the page is started. */
        const val ARGUMENT_OPEN_URI = "me.zhanghai.android.files.tabs.OPEN_URI"

        /** The page of tabs that is open, if any, so that other screens can add a tab to it. */
        var live: TabsFragment? = null
            private set
        /** What the pages keep alive at most, including the home tab. */
        private const val MAX_TABS = 21
        private const val SHOWN_TITLE_WIDTH_DP = 100
        private const val INACTIVE_ICON_ALPHA = 0.45f
        private const val CLOSE_BUTTON_WIDTH_DP = 32

        private const val STATE_TABS = "tabs"
        private const val STATE_NEXT_ID = "next_id"
        private const val TAG_MANAGER = "tab_manager"
        private const val TRANSFER_UPDATE_INTERVAL_MILLIS = 500L
        private const val TRANSFER_FINISHED_MILLIS = 3000L
        /** Quick transfers don't get a dialog. */
        private const val TRANSFER_DIALOG_DELAY_MILLIS = 1_000L
    }
}
