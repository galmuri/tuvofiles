package me.zhanghai.android.files.tabs

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.fragment.app.commit
import java8.nio.file.Path
import me.zhanghai.android.files.R
import me.zhanghai.android.files.filelist.FileListActivity
import me.zhanghai.android.files.filelist.FileListFragment
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.util.putArgs
import me.zhanghai.android.files.util.valueCompat

/**
 * The page of a folder tab. The file list is only created when the tab is shown for the first
 * time, so that restoring many tabs doesn't load all of their folders at once.
 */
class LazyTabFragment : Fragment(), TabHost {
    private val host: TabHost
        get() = parentFragment as TabHost

    private val tabId: Long
        get() = requireArguments().getLong(TabsFragment.ARGUMENT_TAB_ID)

    // Adding is asynchronous, so the child alone cannot tell whether it was already requested.
    private var isFileListRequested = false

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View =
        (inflater.inflate(R.layout.lazy_tab_fragment, container, false) as PinchCloseLayout).apply {
            isPinchEnabled = { fileListFragment?.canPinchCloseTab == true }
            onPinchClose = { if (isAdded) host.closeTab(tabId) }
        }

    override fun onResume() {
        super.onResume()

        if (isFileListRequested || fileListFragment != null) {
            return
        }
        isFileListRequested = true
        val path = host.getTabPath(tabId) ?: Settings.FILE_LIST_DEFAULT_DIRECTORY.valueCompat
        val fragment = FileListFragment()
            .putArgs(FileListFragment.Args(FileListActivity.createViewIntent(path)))
        fragment.requireArguments().putLong(TabsFragment.ARGUMENT_TAB_ID, tabId)
        childFragmentManager.commit { add(R.id.lazyTabContainer, fragment) }
    }

    val fileListFragment: FileListFragment?
        get() = childFragmentManager.findFragmentById(R.id.lazyTabContainer) as FileListFragment?

    override fun openTab(path: Path) = host.openTab(path)

    override fun getTabPath(tabId: Long): Path? = host.getTabPath(tabId)

    override fun onTabPathChanged(tabId: Long, path: Path) = host.onTabPathChanged(tabId, path)

    override fun onTabTitleChanged(tabId: Long, title: String) =
        host.onTabTitleChanged(tabId, title)

    override fun setSwipeEnabled(tabId: Long, enabled: Boolean) =
        host.setSwipeEnabled(tabId, enabled)

    override fun closeTab(tabId: Long) = host.closeTab(tabId)

    override fun closeAllTabs() = host.closeAllTabs()

    override fun getOtherFolderTabs(tabId: Long): List<Pair<String, Path>> =
        host.getOtherFolderTabs(tabId)

    override fun showFolderTab(path: Path) = host.showFolderTab(path)
}
