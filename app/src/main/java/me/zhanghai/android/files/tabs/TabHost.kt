package me.zhanghai.android.files.tabs

import java8.nio.file.Path

/** Implemented by the fragment that contains the tab pages. */
interface TabHost {
    fun openTab(path: Path)

    /** The folder that a tab was showing, to be used when its page is created again. */
    fun getTabPath(tabId: Long): Path?

    fun onTabPathChanged(tabId: Long, path: Path)

    fun onTabTitleChanged(tabId: Long, title: String)

    fun setSwipeEnabled(tabId: Long, enabled: Boolean)

    fun closeTab(tabId: Long)

    /** Closes every folder tab that is not pinned and says so in the middle of the screen. */
    fun closeAllTabs()

    /** The folders shown by the folder tabs other than [tabId], with the names of those tabs. */
    fun getOtherFolderTabs(tabId: Long): List<Pair<String, Path>>

    /** Shows the folder tab that shows [path], if there is one. */
    fun showFolderTab(path: Path)
}
