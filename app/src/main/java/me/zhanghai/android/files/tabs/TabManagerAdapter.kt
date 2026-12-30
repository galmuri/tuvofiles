package me.zhanghai.android.files.tabs

import android.annotation.SuppressLint
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.ViewGroup
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import me.zhanghai.android.files.R
import me.zhanghai.android.files.databinding.TabManagerItemBinding
import me.zhanghai.android.files.filelist.toUserFriendlyString
import me.zhanghai.android.files.util.getColorByAttr
import me.zhanghai.android.files.util.layoutInflater

class TabManagerAdapter(
    private val onClick: (TabSpec) -> Unit,
    private val onToggle: (TabSpec) -> Unit,
    private val onClose: (TabSpec) -> Unit,
    private val onStartDrag: (RecyclerView.ViewHolder) -> Unit
) : RecyclerView.Adapter<TabManagerAdapter.ViewHolder>() {
    private val tabs = mutableListOf<TabSpec>()
    private var selectedIds: Set<Long> = emptySet()
    private var currentId = TabsFragment.HOME_ID

    val tabIds: List<Long>
        get() = tabs.map { it.id }

    fun replace(tabs: List<TabSpec>, selectedIds: Set<Long>, currentId: Long) {
        this.tabs.clear()
        this.tabs.addAll(tabs)
        this.selectedIds = selectedIds
        this.currentId = currentId
        notifyDataSetChanged()
    }

    fun move(fromPosition: Int, toPosition: Int) {
        tabs.add(toPosition, tabs.removeAt(fromPosition))
        notifyItemMoved(fromPosition, toPosition)
    }

    override fun getItemCount(): Int = tabs.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder =
        ViewHolder(TabManagerItemBinding.inflate(parent.context.layoutInflater, parent, false))

    @SuppressLint("ClickableViewAccessibility")
    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val tab = tabs[position]
        val binding = holder.binding
        val context = binding.root.context
        val isHome = tab.id == TabsFragment.HOME_ID
        val isCurrent = tab.id == currentId
        binding.checkBox.isInvisible = isHome
        binding.checkBox.isChecked = tab.id in selectedIds
        binding.checkBox.setOnClickListener { onToggle(tab) }
        binding.titleText.text = if (tab.isPinned) "\uD83D\uDCCC ${tab.title}" else tab.title
        binding.titleText.setTypeface(null, if (isCurrent) Typeface.BOLD else Typeface.NORMAL)
        binding.titleText.setTextColor(
            if (isCurrent) {
                context.getColor(R.color.bookmark_accent)
            } else {
                context.getColorByAttr(android.R.attr.textColorPrimary)
            }
        )
        val pathText = tab.path?.toUserFriendlyString()
        binding.pathText.isVisible = pathText != null
        binding.pathText.text = pathText
        binding.closeButton.isInvisible = isHome
        binding.closeButton.setOnClickListener { onClose(tab) }
        binding.dragHandle.isInvisible = isHome
        binding.dragHandle.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                onStartDrag(holder)
            }
            false
        }
        binding.root.setOnClickListener { onClick(tab) }
    }

    class ViewHolder(val binding: TabManagerItemBinding) : RecyclerView.ViewHolder(binding.root)
}
