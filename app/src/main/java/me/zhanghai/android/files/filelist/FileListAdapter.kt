/*
 * Copyright (c) 2018 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import androidx.core.view.children
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.widget.PopupMenu
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import coil.dispose
import coil.load
import java8.nio.file.Path
import me.zhanghai.android.fastscroll.PopupTextProvider
import me.zhanghai.android.files.R
import me.zhanghai.android.files.coil.AppIconPackageName
import me.zhanghai.android.files.compat.foregroundCompat
import me.zhanghai.android.files.compat.getDrawableCompat
import me.zhanghai.android.files.compat.isSingleLineCompat
import me.zhanghai.android.files.databinding.FileItemGridBinding
import me.zhanghai.android.files.databinding.FileItemGridCompactBinding
import me.zhanghai.android.files.databinding.FileItemListBinding
import me.zhanghai.android.files.file.FileItem
import me.zhanghai.android.files.file.asFileSize
import me.zhanghai.android.files.file.fileSize
import me.zhanghai.android.files.file.formatShort
import me.zhanghai.android.files.file.iconRes
import me.zhanghai.android.files.file.isApk
import me.zhanghai.android.files.provider.archive.isArchivePath
import me.zhanghai.android.files.recent.categoryOf
import me.zhanghai.android.files.provider.common.isEncrypted
import me.zhanghai.android.files.provider.linux.isLinuxPath
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.ui.AnimatedListAdapter
import me.zhanghai.android.files.ui.CheckableForegroundLinearLayout
import me.zhanghai.android.files.ui.CheckableItemBackground
import me.zhanghai.android.files.util.isMaterial3Theme
import me.zhanghai.android.files.util.layoutInflater
import me.zhanghai.android.files.util.valueCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

class FileListAdapter(
    private val listener: Listener
) : AnimatedListAdapter<FileItem, FileListAdapter.ViewHolder>(CALLBACK), PopupTextProvider {
    private var isSearching = false

    private lateinit var _viewType: FileViewType
    var viewType: FileViewType
        get() = _viewType
        set(value) {
            _viewType = value
            if (!isSearching) {
                super.replace(list, true)
            }
        }

    var spacing: FileListSpacing = Settings.FILE_LIST_SPACING.valueCompat
        set(value) {
            if (field == value) {
                return
            }
            field = value
            notifyDataSetChanged()
        }

    /** The text size of the list views in percent of the usual one. */
    var textPercent: Int = Settings.FILE_LIST_TEXT_SIZE.valueCompat.toIntOrNull() ?: 100
        set(value) {
            if (field == value) {
                return
            }
            field = value
            notifyDataSetChanged()
        }

    var isDirectorySizeShown: Boolean = Settings.FILE_LIST_DIRECTORY_SIZE.valueCompat
        set(value) {
            if (field == value) {
                return
            }
            field = value
            notifyDataSetChanged()
            if (this::_sortOptions.isInitialized && _sortOptions.by == FileSortOptions.By.SIZE) {
                resortList()
            }
        }

    /** Whether the extension is shown in a column of its own (list views only). */
    var isExtensionColumnShown: Boolean = Settings.FILE_LIST_EXTENSION_COLUMN.valueCompat
        set(value) {
            if (field == value) {
                return
            }
            field = value
            notifyDataSetChanged()
        }

    private lateinit var _sortOptions: FileSortOptions
    var sortOptions: FileSortOptions
        get() = _sortOptions
        set(value) {
            _sortOptions = value
            resortList()
        }

    private fun resortList() {
        if (!isSearching) {
            super.replace(sortFiles(list, true), true)
            rebuildFilePositionMap()
        }
    }

    private val sortHandler = Handler(Looper.getMainLooper())
    private var isSortScheduled = false
    private val sortRunnable = Runnable {
        isSortScheduled = false
        applyDirectorySizes()
    }

    private var attachedRecyclerView: RecyclerView? = null

    override fun onAttachedToRecyclerView(recyclerView: RecyclerView) {
        super.onAttachedToRecyclerView(recyclerView)

        attachedRecyclerView = recyclerView
    }

    override fun onDetachedFromRecyclerView(recyclerView: RecyclerView) {
        super.onDetachedFromRecyclerView(recyclerView)

        sortHandler.removeCallbacks(sortRunnable)
        isSortScheduled = false
        attachedRecyclerView = null
    }

    private val isSortedByDirectorySize: Boolean
        get() = isDirectorySizeShown && sortOptions.by == FileSortOptions.By.SIZE

    /** The directory to add up for this file, or null if its size is not calculated. */
    private val FileItem.calculableDirectory: String?
        get() {
            if (!attributes.isDirectory || !path.isLinuxPath) {
                return null
            }
            return path.toString().takeIf { it.startsWith("/storage/") }
        }

    /**
     * Sorts the files. When sorting by size, folders are placed by the total size of their
     * contents as far as it is known. With [requestSizes], missing sizes are calculated and the
     * list is sorted again as they arrive.
     */
    private fun sortFiles(files: List<FileItem>, requestSizes: Boolean): List<FileItem> {
        if (!isSortedByDirectorySize) {
            return files.sortedWith(sortOptions.createComparator())
        }
        // The sizes must not change while sorting.
        val directorySizes = mutableMapOf<Path, Long>()
        for (file in files) {
            val directory = file.calculableDirectory ?: continue
            val size = if (requestSizes) {
                DirectorySizes.get(directory) { scheduleSort() }
            } else {
                DirectorySizes.peek(directory)
            }
            // Folders that are not added up yet count as the smallest.
            directorySizes[file.path] = size ?: -1L
        }
        return files.sortedWith(
            sortOptions.createComparator { directorySizes[it.path] ?: it.attributes.size() }
        )
    }

    // Sizes arrive one by one, so don't move the files around for each of them.
    private fun scheduleSort() {
        if (isSortScheduled || attachedRecyclerView == null) {
            return
        }
        isSortScheduled = true
        sortHandler.postDelayed(sortRunnable, SORT_DELAY_MILLIS)
    }

    private fun applyDirectorySizes() {
        if (isSearching || !isSortedByDirectorySize) {
            return
        }
        // Only a new list may ask for calculations, or they could keep starting each other.
        val sortedList = sortFiles(list, false)
        if (sortedList.indices.all { sortedList[it] === list[it] }) {
            return
        }
        val recyclerView = attachedRecyclerView
        val isAtTop = recyclerView != null && !recyclerView.canScrollVertically(-1)
        super.replace(sortedList, false)
        rebuildFilePositionMap()
        if (isAtTop) {
            recyclerView!!.scrollToPosition(0)
        }
    }

    var pickOptions: PickOptions? = null
        set(value) {
            field = value
            notifyItemRangeChanged(0, itemCount, PAYLOAD_STATE_CHANGED)
        }

    private val selectedFiles = fileItemSetOf()

    private val filePositionMap = mutableMapOf<Path, Int>()

    /** The files that have been cut and not yet pasted, which are shown faded. */
    var cutPaths: Set<Path> = emptySet()
        set(value) {
            if (field == value) {
                return
            }
            val changedPaths = (field - value) + (value - field)
            field = value
            for (path in changedPaths) {
                filePositionMap[path]?.let { notifyItemChanged(it, PAYLOAD_STATE_CHANGED) }
            }
        }

    private lateinit var _nameEllipsize: TextUtils.TruncateAt
    var nameEllipsize: TextUtils.TruncateAt
        get() = _nameEllipsize
        set(value) {
            _nameEllipsize = value
            notifyItemRangeChanged(0, itemCount, PAYLOAD_STATE_CHANGED)
        }

    /** How many lines a name in the list may take; more than one shows long names in full. */
    var nameLines: Int = 4
        set(value) {
            if (field != value) {
                field = value
                notifyItemRangeChanged(0, itemCount, PAYLOAD_STATE_CHANGED)
            }
        }

    fun replaceSelectedFiles(files: FileItemSet) {
        val changedFiles = fileItemSetOf()
        val iterator = selectedFiles.iterator()
        while (iterator.hasNext()) {
            val file = iterator.next()
            if (file !in files) {
                iterator.remove()
                changedFiles.add(file)
            }
        }
        for (file in files) {
            if (file !in selectedFiles) {
                selectedFiles.add(file)
                changedFiles.add(file)
            }
        }
        for (file in changedFiles) {
            val position = filePositionMap[file.path]
            position?.let { notifyItemChanged(it, PAYLOAD_STATE_CHANGED) }
        }
    }

    private fun selectFile(file: FileItem) {
        if (!isFileSelectable(file)) {
            return
        }
        val selected = file in selectedFiles
        val pickOptions = pickOptions
        if (!selected && pickOptions != null && !pickOptions.allowMultiple) {
            listener.clearSelectedFiles()
        }
        listener.selectFile(file, !selected)
    }

    fun selectAllFiles() {
        // A selection that was started on a file is meant for the files, so the folders are left
        // out; one started on a folder (or no selection yet) takes everything.
        val filesOnly = pickOptions == null &&
            selectedFiles.firstOrNull()?.attributes?.isDirectory == false
        val files = fileItemSetOf()
        for (index in 0..<itemCount) {
            val file = getItem(index)
            if (filesOnly && file.attributes.isDirectory) {
                continue
            }
            if (isFileSelectable(file)) {
                files.add(file)
            }
        }
        listener.selectFiles(files, true)
    }

    private fun isFileSelectable(file: FileItem): Boolean {
        val pickOptions = pickOptions ?: return true
        return when (pickOptions.mode) {
            PickOptions.Mode.OPEN_FILE, PickOptions.Mode.CREATE_FILE ->
                !file.attributes.isDirectory &&
                    pickOptions.mimeTypes.any { it.match(file.mimeType) }
            PickOptions.Mode.OPEN_DIRECTORY -> file.attributes.isDirectory
        }
    }

    override fun clear() {
        super.clear()

        rebuildFilePositionMap()
    }

    @Deprecated("", ReplaceWith("replaceListAndSearching(list, searching)"))
    override fun replace(list: List<FileItem>, clear: Boolean) {
        throw UnsupportedOperationException()
    }

    fun replaceListAndIsSearching(list: List<FileItem>, isSearching: Boolean) {
        val clear = this.isSearching != isSearching
        this.isSearching = isSearching
        val sortedList = if (!isSearching) sortFiles(list, true) else list
        super.replace(sortedList, clear)
        rebuildFilePositionMap()
    }

    private fun rebuildFilePositionMap() {
        filePositionMap.clear()
        for (index in 0..<itemCount) {
            val file = getItem(index)
            filePositionMap[file.path] = index
        }
    }

    // A different spacing needs different view holders as well.
    override fun getItemViewType(position: Int): Int =
        viewType.ordinal * FileListSpacing.entries.size + spacing.ordinal

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val spacing = FileListSpacing.entries[viewType % FileListSpacing.entries.size]
        val viewType = FileViewType.entries[viewType / FileListSpacing.entries.size]
        val inflater = parent.context.layoutInflater
        val holder = when (viewType) {
            FileViewType.LIST, FileViewType.LIST_LARGE, FileViewType.LIST_SMALL ->
                ViewHolder(FileItemListBinding.inflate(inflater, parent, false))
            FileViewType.GRID ->
                ViewHolder(FileItemGridBinding.inflate(inflater, parent, false))
            FileViewType.GRID_MEDIUM, FileViewType.GRID_SMALL ->
                ViewHolder(FileItemGridCompactBinding.inflate(inflater, parent, false))
        }
        return holder.apply {
            applySize(this, viewType, spacing)
            if (viewType == FileViewType.LIST_LARGE) {
                // The most detailed list: what is below the name may take two lines.
                descriptionText?.maxLines = 2
            }
            rememberBaseTextSizes(this)
            itemLayout.apply {
                val context = context
                val isMaterial3Theme = context.isMaterial3Theme
                if (viewType.isGrid && isMaterial3Theme) {
                    foregroundCompat =
                        context.getDrawableCompat(R.drawable.file_item_grid_foreground_material3)
                }
                background = if (viewType.isGrid && isMaterial3Theme) {
                    CheckableItemBackground.create(4f, 12f, context)
                } else {
                    CheckableItemBackground.create(0f, 0f, context)
                }
            }
            thumbnailOutlineView?.apply {
                val context = context
                if (context.isMaterial3Theme) {
                    background = context.getDrawableCompat(
                        R.drawable.file_item_grid_thumbnail_outline_material3
                    )
                }
            }
            popupMenu = PopupMenu(menuButton.context, menuButton)
                .apply { inflate(R.menu.file_item) }
            menuButton.setOnClickListener { popupMenu.show() }
        }
    }

    private fun applySize(holder: ViewHolder, viewType: FileViewType, spacing: FileListSpacing) {
        val index = spacing.ordinal
        // The values in each array are for wide, medium and narrow spacing, in dp.
        when (viewType) {
            FileViewType.LIST, FileViewType.LIST_LARGE -> setListSize(
                holder, spacing, intArrayOf(52, 44, 38)[index], intArrayOf(48, 40, 36)[index],
                intArrayOf(40, 34, 30)[index], intArrayOf(24, 24, 22)[index], null
            )
            FileViewType.LIST_SMALL -> setListSize(
                holder, spacing, intArrayOf(40, 34, 28)[index], intArrayOf(40, 34, 28)[index],
                intArrayOf(32, 28, 24)[index], intArrayOf(22, 20, 18)[index], 15f
            )
            FileViewType.GRID -> if (spacing != FileListSpacing.WIDE) {
                setLargeGridSize(
                    holder, intArrayOf(16, 8, 4)[index], intArrayOf(56, 48, 40)[index],
                    intArrayOf(8, 4, 0)[index]
                )
            }
            FileViewType.GRID_MEDIUM, FileViewType.GRID_SMALL -> {
                val padding = holder.itemLayout.dp(intArrayOf(6, 3, 1)[index])
                holder.itemLayout.setPadding(padding, padding, padding, padding)
            }
        }
    }

    // For the list views only, as the grid items have fixed heights. The usual sizes are kept, and
    // the chosen percent is applied each time a row is bound, so a change shows at once.
    private fun rememberBaseTextSizes(holder: ViewHolder) {
        val descriptionText = holder.descriptionText ?: return
        holder.baseNameSizePx = holder.nameText.textSize
        holder.baseDescriptionSizePx = descriptionText.textSize
        holder.baseExtensionWidth = holder.extensionText?.layoutParams?.width ?: 0
    }

    private fun setListSize(
        holder: ViewHolder,
        spacing: FileListSpacing,
        itemHeight: Int,
        iconLayoutSize: Int,
        thumbnailSize: Int,
        iconSize: Int,
        nameTextSize: Float?
    ) {
        val itemLayout = holder.itemLayout
        itemLayout.minimumHeight = itemLayout.dp(itemHeight)
        holder.iconLayout.setSize(iconLayoutSize)
        holder.thumbnailImage.setSize(thumbnailSize)
        holder.iconImage.setSize(iconSize)
        if (nameTextSize != null) {
            holder.nameText.textSize = nameTextSize
        }
        if (spacing != FileListSpacing.WIDE) {
            itemLayout.setPadding(0, 0, 0, 0)
            val iconPadding = itemLayout.dp(2)
            holder.iconLayout.setPadding(iconPadding, iconPadding, iconPadding, iconPadding)
            holder.nameText.includeFontPadding = false
            holder.descriptionText?.includeFontPadding = false
        }
        setMenuButtonSize(holder, itemHeight.coerceAtMost(48))
    }

    private fun setLargeGridSize(holder: ViewHolder, margin: Int, rowHeight: Int, bottomMargin: Int) {
        val itemLayout = holder.itemLayout
        itemLayout.getChildAt(0).updateLayoutParams<ViewGroup.MarginLayoutParams> {
            val pixels = itemLayout.dp(margin)
            marginStart = pixels
            marginEnd = pixels
            topMargin = pixels
        }
        itemLayout.getChildAt(1).updateLayoutParams<ViewGroup.MarginLayoutParams> {
            height = itemLayout.dp(rowHeight)
            this.bottomMargin = itemLayout.dp(bottomMargin)
        }
        val buttonSize = rowHeight.coerceAtMost(48)
        holder.iconLayout.setSize(buttonSize)
        setMenuButtonSize(holder, buttonSize)
    }

    private fun setMenuButtonSize(holder: ViewHolder, size: Int) {
        holder.menuButton.setSize(size)
        // The icon is 24dp.
        val padding = holder.menuButton.dp(((size - 24) / 2).coerceAtLeast(2))
        holder.menuButton.setPadding(padding, padding, padding, padding)
    }

    private fun View.dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

    private fun View.setSize(size: Int) {
        val pixels = dp(size)
        updateLayoutParams {
            width = pixels
            height = pixels
        }
    }

    private fun bindDirectoryDescription(holder: ViewHolder, file: FileItem) {
        val descriptionText = holder.descriptionText ?: return
        val path = file.path
        val directory = path.toString()
        // The plain list counts what is in a folder too, where that is quick.
        if (viewType == FileViewType.LIST_LARGE || (viewType == FileViewType.LIST &&
                path.isLinuxPath && directory.startsWith("/storage/"))) {
            bindDetailedDirectoryDescription(holder, file)
            return
        }
        if (!isDirectorySizeShown || viewType == FileViewType.LIST_SMALL || !path.isLinuxPath ||
            !directory.startsWith("/storage/")) {
            descriptionText.text = null
            return
        }
        val context = descriptionText.context
        val time = file.attributes.lastModifiedTime().toInstant().formatShort(context)
        fun setText(size: String?) {
            descriptionText.text = if (size != null) {
                time + context.getString(R.string.file_item_description_separator) + size
            } else {
                time
            }
        }
        val size = DirectorySizes.get(directory) {
            // The view holder may show another file by now.
            if (holder.boundPath == path) {
                setText(it?.asFileSize()?.formatHumanReadable(context))
            }
        }
        setText(
            if (size == null && !DirectorySizes.isCalculated(directory)) {
                context.getString(R.string.file_item_directory_size_calculating)
            } else {
                size?.asFileSize()?.formatHumanReadable(context)
            }
        )
    }

    /**
     * The time (to the second in the most detailed list), how many things the folder holds, and
     * its size if that is on.
     */
    private fun bindDetailedDirectoryDescription(holder: ViewHolder, file: FileItem) {
        val descriptionText = holder.descriptionText ?: return
        val context = descriptionText.context
        val path = file.path
        val directory = path.toString()
        val separator = context.getString(R.string.file_item_description_separator)
        val time = if (viewType == FileViewType.LIST_LARGE) {
            formatDetailedTime(file.attributes.lastModifiedTime().toMillis())
        } else {
            file.attributes.lastModifiedTime().toInstant().formatShort(context)
        }
        // Only for what is on the phone itself, where counting is quick.
        val isLocal = path.isLinuxPath && directory.startsWith("/storage/")
        var count: String? = null
        var size: String? = null
        fun update() {
            descriptionText.text = listOfNotNull(time, count, size).joinToString(separator)
        }
        update()
        if (!isLocal) {
            return
        }
        FolderItemCounts.get(directory) { folders, files ->
            // The view holder may show another file by now.
            if (holder.boundPath == path) {
                count = context.getString(R.string.file_item_item_count_format, folders, files)
                update()
            }
        }
        if (isDirectorySizeShown) {
            val cached = DirectorySizes.get(directory) {
                if (holder.boundPath == path) {
                    size = it?.asFileSize()?.formatHumanReadable(context)
                    update()
                }
            }
            size = if (cached == null && !DirectorySizes.isCalculated(directory)) {
                context.getString(R.string.file_item_directory_size_calculating)
            } else {
                cached?.asFileSize()?.formatHumanReadable(context)
            }
            update()
        }
    }

    /**
     * Marks a cut file with a check badge and orange scissors before its name, and fades the rest.
     */
    private fun bindCutState(holder: ViewHolder, isCut: Boolean, isChecked: Boolean) {
        // A selected file already shows its own check badge in the same place.
        holder.cutBadgeImage.isVisible = isCut && !isChecked
        fade(holder.itemLayout, holder, if (isCut) CUT_ALPHA else 1f)
        holder.nameText.alpha = if (isCut) CUT_NAME_ALPHA else 1f
        holder.nameText.compoundDrawablePadding =
            (4 * holder.nameText.resources.displayMetrics.density).roundToInt()
        holder.nameText.setCompoundDrawablesRelativeWithIntrinsicBounds(
            if (isCut) R.drawable.cut_mark_16dp else 0, 0, 0, 0
        )
    }

    private fun fade(view: View, holder: ViewHolder, alpha: Float) {
        when {
            view === holder.cutBadgeImage || view === holder.menuButton -> {}
            view is ViewGroup -> view.children.forEach { fade(it, holder, alpha) }
            else -> view.alpha = alpha
        }
    }

    private fun formatDetailedTime(millis: Long): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(millis))

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        throw UnsupportedOperationException()
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int, payloads: List<Any>) {
        val file = getItem(position)
        val isDirectory = file.attributes.isDirectory
        val isEnabled = isFileSelectable(file) || isDirectory
        holder.itemLayout.isEnabled = isEnabled
        holder.menuButton.isEnabled = isEnabled
        val menu = holder.popupMenu.menu
        val path = file.path
        val hasPickOptions = pickOptions != null
        val isReadOnly = path.fileSystem.isReadOnly
        menu.findItem(R.id.action_cut).isVisible = !hasPickOptions && !isReadOnly
        menu.findItem(R.id.action_copy).isVisible = !hasPickOptions
        val checked = file in selectedFiles
        holder.itemLayout.isChecked = checked
        bindCutState(holder, path in cutPaths, checked)
        holder.nameText.apply {
            if (holder.descriptionText != null) {
                val scale = textPercent / 100f
                // The same size as the home and settings screens, whatever the number of lines.
                setTextSize(
                    android.util.TypedValue.COMPLEX_UNIT_PX, holder.baseNameSizePx * scale
                )
                holder.descriptionText.setTextSize(
                    android.util.TypedValue.COMPLEX_UNIT_PX, holder.baseDescriptionSizePx * scale
                )
                holder.extensionText?.let { extension ->
                    if (holder.baseExtensionWidth > 0) {
                        val width = (holder.baseExtensionWidth * scale).roundToInt()
                        if (extension.layoutParams.width != width) {
                            extension.updateLayoutParams { this.width = width }
                        }
                    }
                }
            }
            if (holder.descriptionText != null &&
                (nameLines > 1 || viewType == FileViewType.LIST_LARGE)) {
                // The list rows only; the ellipsis in the middle needs a single line.
                setSingleLine(false)
                // The most detailed list shows the whole name.
                maxLines = if (viewType == FileViewType.LIST_LARGE) FULL_NAME_LINES else nameLines
                ellipsize = TextUtils.TruncateAt.END
                isSelected = false
            } else if (holder.descriptionText != null) {
                setSingleLine(true)
            }
            if (isSingleLineCompat) {
                val nameEllipsize = nameEllipsize
                ellipsize = nameEllipsize
                isSelected = nameEllipsize == TextUtils.TruncateAt.MARQUEE
            }
        }
        if (payloads.isNotEmpty()) {
            return
        }
        bindViewHolderAnimation(holder)
        holder.itemLayout.apply {
            setOnClickListener {
                if (selectedFiles.isEmpty()) {
                    listener.openFile(file)
                } else {
                    selectFile(file)
                }
            }
            setOnLongClickListener {
                if (selectedFiles.isEmpty()) {
                    selectFile(file)
                } else {
                    listener.openFile(file)
                }
                true
            }
        }
        holder.iconLayout.setOnClickListener { selectFile(file) }
        val iconRes = file.mimeType.iconRes
        holder.iconImage.apply {
            isVisible = true
            setImageResource(iconRes)
        }
        holder.directoryThumbnailImage?.isVisible = isDirectory
        holder.thumbnailOutlineView?.isVisible = !isDirectory
        val supportsThumbnail = file.supportsThumbnail && !NoMedia.isThumbnailHidden(file)
        val shouldLoadThumbnailIcon = supportsThumbnail && holder.thumbnailIconImage != null &&
            file.mimeType.isApk
        val attributes = file.attributes
        holder.thumbnailIconImage?.apply {
            dispose()
            isVisible = !isDirectory
            setImageResource(iconRes)
            if (shouldLoadThumbnailIcon) {
                load(path to attributes)
            }
        }
        holder.thumbnailImage.apply {
            dispose()
            setImageDrawable(null)
            val shouldLoadThumbnail = supportsThumbnail && !shouldLoadThumbnailIcon
            isVisible = shouldLoadThumbnail
            if (shouldLoadThumbnail) {
                load(path to attributes) {
                    listener { _, _ ->
                        val iconImage = holder.thumbnailIconImage ?: holder.iconImage
                        iconImage.isVisible = false
                    }
                }
            }
        }
        holder.appIconBadgeImage.apply {
            dispose()
            setImageDrawable(null)
            val appDirectoryPackageName = file.appDirectoryPackageName
            val hasAppIconBadge = appDirectoryPackageName != null
            isVisible = hasAppIconBadge
            if (hasAppIconBadge) {
                load(AppIconPackageName(appDirectoryPackageName!!))
            }
        }
        holder.badgeImage.apply {
            val badgeIconRes = if (file.attributesNoFollowLinks.isSymbolicLink) {
                if (file.isSymbolicLinkBroken) {
                    R.drawable.error_badge_icon_18dp
                } else {
                    R.drawable.symbolic_link_badge_icon_18dp
                }
            } else if (file.attributesNoFollowLinks.isEncrypted()) {
                R.drawable.encrypted_badge_icon_18dp
            } else {
                null
            }
            val hasBadge = badgeIconRes != null
            isVisible = hasBadge
            if (hasBadge) {
                setImageResource(badgeIconRes!!)
            } else {
                setImageDrawable(null)
            }
        }
        var displayName = file.name
        val extensionText = holder.extensionText
        if (extensionText != null) {
            if (isExtensionColumnShown) {
                extensionText.isVisible = true
                val extension = if (isDirectory) "" else file.name.fileExtensionOrEmpty()
                if (extension.isNotEmpty()) {
                    displayName = file.name.dropLast(extension.length + 1)
                    extensionText.text = ".$extension"
                    val colorRes = extensionColorRes(categoryOf(file.name))
                    if (colorRes != null) {
                        extensionText.setTextColor(extensionText.context.getColor(colorRes))
                    } else {
                        holder.defaultExtensionColors?.let { extensionText.setTextColor(it) }
                    }
                } else {
                    extensionText.text = ""
                }
                extensionText.setTextSize(
                    android.util.TypedValue.COMPLEX_UNIT_PX, holder.nameText.textSize * 0.92f
                )
            } else {
                extensionText.isVisible = false
            }
        }
        holder.nameText.text = displayName
        // A file changed in the last hours has its name in the color of the text icon.
        val modifiedMillis = attributes.lastModifiedTime().toMillis()
        val ageMillis = System.currentTimeMillis() - modifiedMillis
        val isRecent = !isDirectory && ageMillis in -RECENT_SKEW_MILLIS..RECENT_MILLIS
        if (isRecent) {
            holder.nameText.setTextColor(
                holder.nameText.context.getColor(R.color.file_name_recent)
            )
        } else {
            holder.defaultNameColors?.let { holder.nameText.setTextColor(it) }
        }
        holder.boundPath = path
        if (isDirectory) {
            bindDirectoryDescription(holder, file)
        } else {
            // Small list items only have room for the name.
            holder.descriptionText?.text = if (viewType == FileViewType.LIST_SMALL) {
                null
            } else {
                val context = holder.descriptionText!!.context
                val lastModificationTime = if (viewType == FileViewType.LIST_LARGE) {
                    formatDetailedTime(attributes.lastModifiedTime().toMillis())
                } else {
                    attributes.lastModifiedTime().toInstant().formatShort(context)
                }
                val size = attributes.fileSize.formatHumanReadable(context)
                val descriptionSeparator = context.getString(R.string.file_item_description_separator)
                val parts = mutableListOf(lastModificationTime, size)
                if (me.zhanghai.android.files.viewer.ReadingProgress.canHave(file.name)) {
                    me.zhanghai.android.files.viewer.ReadingProgress
                        .percent(context, path, file.name)?.let {
                            parts.add(context.getString(R.string.file_item_reading_progress, it))
                        }
                }
                parts.joinToString(descriptionSeparator)
            }
        }
        val isArchivePath = path.isArchivePath
        menu.findItem(R.id.action_copy)
            .setTitle(if (isArchivePath) R.string.file_item_action_extract else R.string.copy)
        menu.findItem(R.id.action_delete).isVisible = !isReadOnly
        menu.findItem(R.id.action_rename).isVisible = !isReadOnly
        menu.findItem(R.id.action_extract).isVisible = file.isArchiveFile
        menu.findItem(R.id.action_archive).isVisible = !isArchivePath
        menu.findItem(R.id.action_open_in_new_tab).isVisible = file.isListable && !hasPickOptions
        menu.findItem(R.id.action_dev_tools).isVisible = !isDirectory && !hasPickOptions
        menu.findItem(R.id.action_search_content).isVisible = isDirectory && !hasPickOptions
        menu.findItem(R.id.action_apk_info).isVisible = file.name.endsWith(".apk", true)
        menu.findItem(R.id.action_secure_delete).isVisible =
            !isReadOnly && path.isLinuxPath && !hasPickOptions
        val splitApkItem = menu.findItem(R.id.action_install_split_apks)
        // Whether it is a backup of a split app is checked when the menu is opened.
        splitApkItem.isVisible = false
        menu.findItem(R.id.action_convert_epub).isVisible =
            !isDirectory && !hasPickOptions && !isReadOnly && file.name.endsWith(".txt", true)
        menu.findItem(R.id.action_add_bookmark).isVisible = isDirectory
        val canMarkNoMedia = isDirectory && !hasPickOptions && NoMedia.canMark(path)
        val galleryHiddenItem = menu.findItem(R.id.action_gallery_hidden)
        galleryHiddenItem.isVisible = canMarkNoMedia
        holder.menuButton.setOnClickListener {
            splitApkItem.isVisible = isDirectory && !hasPickOptions && path.isLinuxPath &&
                me.zhanghai.android.files.appmanager.SplitApkInstaller
                    .findApks(path.toFile()).isNotEmpty()
            // Checked only when the menu is opened, not for every folder shown.
            if (canMarkNoMedia) {
                galleryHiddenItem.setTitle(
                    if (NoMedia.isMarked(path.toFile())) R.string.gallery_show
                    else R.string.gallery_hide
                )
            }
            holder.popupMenu.show()
        }
        holder.popupMenu.setOnMenuItemClickListener {
            when (it.itemId) {
                R.id.action_open_in_new_tab -> {
                    listener.openInNewTab(file)
                    true
                }
                R.id.action_open_with -> {
                    listener.openFileWith(file)
                    true
                }
                R.id.action_convert_epub -> {
                    listener.convertToEpub(file)
                    true
                }
                R.id.action_search_content -> {
                    listener.searchContent(file)
                    true
                }
                R.id.action_apk_info -> {
                    listener.openApkInfo(file)
                    true
                }
                R.id.action_secure_delete -> {
                    listener.secureDeleteFile(file)
                    true
                }
                R.id.action_install_split_apks -> {
                    listener.installSplitApks(file)
                    true
                }
                R.id.action_open_firmware -> {
                    listener.openInFirmwareViewer(file)
                    true
                }
                R.id.action_open_hex -> {
                    listener.openInHexViewer(file)
                    true
                }
                R.id.action_open_log -> {
                    listener.openInLogViewer(file)
                    true
                }
                R.id.action_compare -> {
                    listener.compareFile(file)
                    true
                }
                R.id.action_cut -> {
                    listener.cutFile(file)
                    true
                }
                R.id.action_copy -> {
                    listener.copyFile(file)
                    true
                }
                R.id.action_delete -> {
                    listener.confirmDeleteFile(file)
                    true
                }
                R.id.action_rename -> {
                    listener.showRenameFileDialog(file)
                    true
                }
                R.id.action_extract -> {
                    listener.extractFile(file)
                    true
                }
                R.id.action_archive -> {
                    listener.showCreateArchiveDialog(file)
                    true
                }
                R.id.action_share -> {
                    listener.shareFile(file)
                    true
                }
                R.id.action_copy_path -> {
                    listener.copyPath(file)
                    true
                }
                R.id.action_add_bookmark -> {
                    listener.addBookmark(file)
                    true
                }
                R.id.action_gallery_hidden -> {
                    listener.toggleGalleryHidden(file)
                    true
                }
                R.id.action_create_shortcut -> {
                    listener.createShortcut(file)
                    true
                }
                R.id.action_properties -> {
                    listener.showPropertiesDialog(file)
                    true
                }
                else -> false
            }
        }
    }

    override fun getPopupText(view: View, position: Int): CharSequence {
        val file = getItem(position)
        return when (sortOptions.by) {
            FileSortOptions.By.NAME -> file.name.take(1).uppercase(Locale.getDefault())
            FileSortOptions.By.TYPE ->
                (if (file.attributes.isDirectory) "" else file.name.fileExtensionOrEmpty())
                    .uppercase(Locale.getDefault())
            FileSortOptions.By.SIZE -> {
                val directorySize = if (isDirectorySizeShown) {
                    file.calculableDirectory?.let { DirectorySizes.peek(it) }
                } else {
                    null
                }
                (directorySize?.asFileSize() ?: file.attributes.fileSize)
                    .formatHumanReadable(view.context)
            }
            FileSortOptions.By.LAST_MODIFIED ->
                file.attributes.lastModifiedTime().toInstant().formatShort(view.context)
        }
    }

    override val isAnimationEnabled: Boolean
        get() = Settings.FILE_LIST_ANIMATION.valueCompat

    companion object {
        private const val CUT_ALPHA = 0.4f
        private const val CUT_NAME_ALPHA = 0.65f
        private const val FULL_NAME_LINES = 10

        private val PAYLOAD_STATE_CHANGED = Any()

        private const val SORT_DELAY_MILLIS = 600L

        /** Files changed within this time have their names colored. */
        private const val RECENT_MILLIS = 2L * 60 * 60 * 1000

        /** A clock that is a little ahead is not taken for a file from the future. */
        private const val RECENT_SKEW_MILLIS = 5L * 60 * 1000

        private val CALLBACK = object : DiffUtil.ItemCallback<FileItem>() {
            override fun areItemsTheSame(oldItem: FileItem, newItem: FileItem): Boolean =
                oldItem.path == newItem.path

            override fun areContentsTheSame(oldItem: FileItem, newItem: FileItem): Boolean =
                oldItem == newItem
        }
    }

    class ViewHolder private constructor(
        root: View,
        val itemLayout: CheckableForegroundLinearLayout,
        val iconLayout: View,
        val iconImage: ImageView,
        val directoryThumbnailImage: ImageView?,
        val thumbnailOutlineView: View?,
        val thumbnailIconImage: ImageView?,
        val thumbnailImage: ImageView,
        val appIconBadgeImage: ImageView,
        val badgeImage: ImageView,
        val nameText: TextView,
        val descriptionText: TextView?,
        val menuButton: ImageButton,
        val extensionText: TextView?
    ) : RecyclerView.ViewHolder(root) {
        val cutBadgeImage: ImageView = root.findViewById(R.id.cutBadgeImage)

        /** The color the extension has when its category has no color of its own. */
        val defaultExtensionColors: android.content.res.ColorStateList? = extensionText?.textColors

        /** The color the name has when the file is not a recent one. */
        val defaultNameColors: android.content.res.ColorStateList? = nameText.textColors

        constructor(binding: FileItemListBinding) : this(
            binding.root,
            binding.itemLayout,
            binding.iconLayout,
            binding.iconImage,
            null,
            null,
            null,
            binding.thumbnailImage,
            binding.appIconBadgeImage,
            binding.badgeImage,
            binding.nameText,
            binding.descriptionText,
            binding.menuButton,
            binding.extensionText
        )

        constructor(binding: FileItemGridCompactBinding) : this(
            binding.root,
            binding.itemLayout,
            binding.iconLayout,
            binding.iconImage,
            binding.directoryThumbnailImage,
            binding.thumbnailOutlineView,
            binding.thumbnailIconImage,
            binding.thumbnailImage,
            binding.appIconBadgeImage,
            binding.badgeImage,
            binding.nameText,
            null,
            binding.menuButton,
            null
        )

        constructor(binding: FileItemGridBinding) : this(
            binding.root,
            binding.itemLayout,
            binding.iconLayout,
            binding.iconImage,
            binding.directoryThumbnailImage,
            binding.thumbnailOutlineView,
            binding.thumbnailIconImage,
            binding.thumbnailImage,
            binding.appIconBadgeImage,
            binding.badgeImage,
            binding.nameText,
            null,
            binding.menuButton,
            null
        )

        lateinit var popupMenu: PopupMenu

        var boundPath: Path? = null

        /** The size the name has with one line, as the view type and spacing set it. */
        var baseNameSizePx: Float = 0f
        var baseDescriptionSizePx: Float = 0f
        var baseExtensionWidth: Int = 0
    }

    interface Listener {
        fun clearSelectedFiles()
        fun selectFile(file: FileItem, selected: Boolean)
        fun selectFiles(files: FileItemSet, selected: Boolean)
        fun openFile(file: FileItem)
        fun openFileWith(file: FileItem)
        fun openInNewTab(file: FileItem)
        fun openInFirmwareViewer(file: FileItem)
        fun openApkInfo(file: FileItem)
        fun installSplitApks(file: FileItem)
        fun secureDeleteFile(file: FileItem)
        fun searchContent(file: FileItem)
        fun convertToEpub(file: FileItem)
        fun openInHexViewer(file: FileItem)
        fun openInLogViewer(file: FileItem)
        fun compareFile(file: FileItem)
        fun cutFile(file: FileItem)
        fun copyFile(file: FileItem)
        fun confirmDeleteFile(file: FileItem)
        fun showRenameFileDialog(file: FileItem)
        fun extractFile(file: FileItem)
        fun showCreateArchiveDialog(file: FileItem)
        fun shareFile(file: FileItem)
        fun copyPath(file: FileItem)
        fun addBookmark(file: FileItem)
        fun createShortcut(file: FileItem)
        fun toggleGalleryHidden(file: FileItem)
        fun showPropertiesDialog(file: FileItem)
    }
}
