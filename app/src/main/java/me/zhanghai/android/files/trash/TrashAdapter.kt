package me.zhanghai.android.files.trash

import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import me.zhanghai.android.files.R
import me.zhanghai.android.files.databinding.TrashItemBinding
import me.zhanghai.android.files.file.asFileSize
import me.zhanghai.android.files.file.formatShort
import me.zhanghai.android.files.theme.background.BackgroundImageHelper
import me.zhanghai.android.files.util.layoutInflater
import java.io.File
import java.time.Instant

class TrashAdapter(private val onClick: (TrashItem) -> Unit) :
    RecyclerView.Adapter<TrashAdapter.ViewHolder>() {
    private var items: List<TrashItem> = emptyList()
    private var selectedKeys: Set<String> = emptySet()

    fun replace(items: List<TrashItem>, selectedKeys: Set<String>) {
        this.items = items
        this.selectedKeys = selectedKeys
        notifyDataSetChanged()
    }

    override fun getItemCount(): Int = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder =
        ViewHolder(
            TrashItemBinding.inflate(parent.context.layoutInflater, parent, false)
                .also { BackgroundImageHelper.applyToRow(it.root) }
        )

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val item = items[position]
        val entry = item.entry
        val binding = holder.binding
        val context = binding.root.context
        binding.checkBox.isChecked = entry.directory.path in selectedKeys
        binding.iconImage.setImageResource(
            if (item.isDirectory) R.drawable.directory_icon_white_24dp
            else R.drawable.file_icon_white_24dp
        )
        binding.nameText.text = entry.file.name
        binding.pathText.text = File(entry.originalPath).parent
        binding.infoText.text = context.getString(
            R.string.trash_item_info_format,
            Instant.ofEpochMilli(entry.deletedTime).formatShort(context),
            item.size.asFileSize().formatHumanReadable(context)
        )
        binding.root.setOnClickListener { onClick(item) }
    }

    class ViewHolder(val binding: TrashItemBinding) : RecyclerView.ViewHolder(binding.root)
}

class TrashItem(val entry: Trash.Entry, val isDirectory: Boolean, val size: Long)
