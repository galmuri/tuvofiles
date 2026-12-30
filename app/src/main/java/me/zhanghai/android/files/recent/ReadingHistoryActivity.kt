package me.zhanghai.android.files.recent

import android.os.Bundle
import android.text.format.DateUtils
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import android.graphics.Canvas
import me.zhanghai.android.files.tabs.SwipeDeleteBackground
import java.net.URI
import java8.nio.file.Path
import java8.nio.file.Paths
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.databinding.RecentFileRowBinding
import me.zhanghai.android.files.databinding.RecentFilesActivityBinding
import me.zhanghai.android.files.remote.RemoteGuard
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.theme.background.BackgroundImageHelper
import me.zhanghai.android.files.theme.background.BackgroundImageScreen
import me.zhanghai.android.files.util.showToast
import me.zhanghai.android.files.util.startActivitySafe
import me.zhanghai.android.files.util.valueCompat
import me.zhanghai.android.files.viewer.ReadingEntry
import me.zhanghai.android.files.viewer.ReadingHistory

/** The documents that were read lately, newest first; a tap continues reading where it stopped. */
class ReadingHistoryActivity : AppActivity(), BackgroundImageScreen {
    private enum class Filter { READING, DONE, ALL }

    private lateinit var binding: RecentFilesActivityBinding

    private val adapter = Adapter()

    private var shown = emptyList<Pair<ReadingEntry, Path>>()

    private var filter = Filter.ALL

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        binding = RecentFilesActivityBinding.inflate(layoutInflater)
        setContentView(binding.root)
        BackgroundImageHelper.applyToScreen(binding.root)
        setSupportActionBar(binding.toolbar)
        supportActionBar!!.setDisplayHomeAsUpEnabled(true)
        setTitle(R.string.reading_history_title)
        binding.recyclerView.layoutManager = LinearLayoutManager(this)
        binding.recyclerView.adapter = adapter
        filter = getSharedPreferences("reading_history_ui", MODE_PRIVATE).getString("filter", null)
            ?.let { name -> Filter.values().firstOrNull { it.name == name } } ?: Filter.ALL
        setUpFilters()
        setUpSwipe()
    }

    /** Swiping a row to the right removes it from the list, with a way to take that back. */
    private fun setUpSwipe() {
        ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(0, ItemTouchHelper.RIGHT) {
            override fun onMove(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                target: RecyclerView.ViewHolder
            ): Boolean = false

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {
                val entry = shown.getOrNull(viewHolder.bindingAdapterPosition)?.first
                if (entry == null) {
                    update()
                    return
                }
                val wasPinned = ReadingHistory.isPinned(this@ReadingHistoryActivity, entry.uri)
                ReadingHistory.remove(this@ReadingHistoryActivity, entry.uri)
                update()
                Snackbar.make(binding.root, R.string.reading_history_removed, 6000)
                    .setAction(R.string.undo_action) {
                        ReadingHistory.restore(this@ReadingHistoryActivity, entry)
                        if (wasPinned) {
                            ReadingHistory.setPinned(this@ReadingHistoryActivity, entry.uri, true)
                        }
                        update()
                    }
                    .show()
            }

            override fun onChildDraw(
                c: Canvas,
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                dX: Float,
                dY: Float,
                actionState: Int,
                isCurrentlyActive: Boolean
            ) {
                if (dX > 0f) {
                    SwipeDeleteBackground.draw(c, recyclerView, viewHolder.itemView, dX)
                }
                super.onChildDraw(c, recyclerView, viewHolder, dX, dY, actionState, isCurrentlyActive)
            }
        }).attachToRecyclerView(binding.recyclerView)
    }

    private fun setUpFilters() {
        val names = listOf(
            Filter.ALL to R.string.reading_history_filter_all,
            Filter.READING to R.string.reading_history_filter_reading,
            Filter.DONE to R.string.reading_history_filter_done
        )
        for ((value, name) in names) {
            binding.categoryGroup.addView(
                Chip(this).apply {
                    id = View.generateViewId()
                    setText(name)
                    textSize = 14f
                    isCheckable = true
                    isChecked = value == filter
                    setOnClickListener {
                        filter = value
                        getSharedPreferences("reading_history_ui", MODE_PRIVATE).edit()
                            .putString("filter", value.name).apply()
                        update()
                    }
                }
            )
        }
    }

    override fun onResume() {
        super.onResume()

        update()
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        super.onCreateOptionsMenu(menu)

        menu.add(0, MENU_HOME, 0, R.string.reading_history_home).isCheckable = true
        menu.add(0, MENU_REMOTE, 0, R.string.reading_history_remote).isCheckable = true
        menu.add(0, MENU_SERVERS, 1, R.string.reading_history_servers)
        menu.add(0, MENU_EXPIRE, 2, R.string.reading_history_expire)
        menu.add(0, MENU_CLEAR, 3, R.string.reading_history_clear)
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        menu.findItem(MENU_HOME).isChecked = ReadingHistory.isHomeShortcutEnabled(this)
        menu.findItem(MENU_REMOTE).isChecked = ReadingHistory.isRemoteEnabled(this)
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            MENU_REMOTE -> {
                if (ReadingHistory.isRemoteEnabled(this)) {
                    MaterialAlertDialogBuilder(this)
                        .setMessage(R.string.reading_history_remote_off_message)
                        .setPositiveButton(android.R.string.ok) { _, _ ->
                            ReadingHistory.setRemoteEnabled(this, false)
                            invalidateOptionsMenu()
                            update()
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                } else {
                    ReadingHistory.setRemoteEnabled(this, true)
                    invalidateOptionsMenu()
                }
                return true
            }
            MENU_HOME -> {
                ReadingHistory.setHomeShortcutEnabled(this, !ReadingHistory.isHomeShortcutEnabled(this))
                invalidateOptionsMenu()
                return true
            }
            MENU_SERVERS -> {
                chooseServers()
                return true
            }
            MENU_EXPIRE -> {
                chooseExpire()
                return true
            }
            MENU_CLEAR -> {
                MaterialAlertDialogBuilder(this)
                    .setMessage(R.string.reading_history_clear_message)
                    .setPositiveButton(android.R.string.ok) { _, _ ->
                        ReadingHistory.clear(this)
                        update()
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
                return true
            }
        }
        return super.onOptionsItemSelected(item)
    }

    private fun chooseExpire() {
        val days = listOf(30, 90, 0)
        val names = listOf(
            getString(R.string.reading_history_expire_30), getString(R.string.reading_history_expire_90),
            getString(R.string.reading_history_expire_never)
        )
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.reading_history_expire)
            .setSingleChoiceItems(
                names.toTypedArray(), days.indexOf(ReadingHistory.getExpireDays(this)).coerceAtLeast(0)
            ) { dialog, index ->
                dialog.dismiss()
                ReadingHistory.setExpireDays(this, days[index])
                update()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** Which of the servers are recorded; the ones that are unchecked lose what was recorded. */
    private fun chooseServers() {
        val keys = Settings.STORAGES.valueCompat
            .mapNotNull { it.path }
            .mapNotNull {
                try {
                    RemoteGuard.getServerKey(it)
                } catch (e: Exception) {
                    null
                }
            }
            .distinct()
        if (keys.isEmpty()) {
            showToast(R.string.reading_history_no_servers)
            return
        }
        val checked = BooleanArray(keys.size) { ReadingHistory.isServerEnabled(this, keys[it]) }
        val before = checked.copyOf()
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.reading_history_servers_title)
            .setMultiChoiceItems(
                keys.map { RemoteGuard.getServerName(this, it) }.toTypedArray(), checked
            ) { _, index, isChecked -> checked[index] = isChecked }
            .setPositiveButton(android.R.string.ok) { _, _ ->
                for (index in keys.indices) {
                    if (checked[index] != before[index]) {
                        ReadingHistory.setServerEnabled(this, keys[index], checked[index])
                    }
                }
                update()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun update() {
        ReadingHistory.expire(this)
        var hidden = 0
        val list = mutableListOf<Pair<ReadingEntry, Path>>()
        for (entry in ReadingHistory.load(this)) {
            val path = try {
                Paths.get(URI.create(entry.uri))
            } catch (e: Exception) {
                continue
            }
            // What is on a remote server stays out of sight while its read lock is closed.
            val key = try {
                RemoteGuard.getServerKey(path)
            } catch (e: Exception) {
                null
            }
            if (key != null && RemoteGuard.isReadLocked(key)) {
                hidden++
                continue
            }
            val matches = when (filter) {
                Filter.READING -> !entry.isDone
                Filter.DONE -> entry.isDone
                Filter.ALL -> true
            }
            if (matches) {
                list.add(entry to path)
            }
        }
        shown = list
        adapter.notifyDataSetChanged()
        binding.infoText.text =
            if (hidden > 0) getString(R.string.reading_history_locked_format, hidden) else ""
        binding.infoText.isVisible = hidden > 0
        binding.emptyText.setText(R.string.reading_history_empty)
        binding.emptyText.isVisible = list.isEmpty()
        binding.progress.isVisible = false
    }

    private fun showActions(entry: ReadingEntry) {
        val markText = if (entry.isDone) {
            R.string.reading_history_mark_reading
        } else {
            R.string.reading_history_mark_done
        }
        val isPinned = ReadingHistory.isPinned(this, entry.uri)
        val pinText =
            if (isPinned) R.string.reading_history_unpin else R.string.reading_history_pin
        MaterialAlertDialogBuilder(this)
            .setTitle(entry.name)
            .setItems(
                arrayOf(
                    getString(markText), getString(R.string.reading_history_remove),
                    getString(pinText)
                )
            ) { _, which ->
                if (which == 2) {
                    if (!ReadingHistory.setPinned(this, entry.uri, !isPinned)) {
                        showToast(R.string.reading_history_pin_full)
                    }
                } else if (which == 0) {
                    ReadingHistory.setDone(this, entry.uri, if (entry.isDone) -1 else 1)
                } else {
                    ReadingHistory.remove(this, entry.uri)
                    showToast(R.string.reading_history_removed)
                }
                update()
            }
            .show()
    }

    private inner class Adapter : RecyclerView.Adapter<Holder>() {
        override fun getItemCount(): Int = shown.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
            Holder(RecentFileRowBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val (entry, path) = shown[position]
            val row = holder.binding
            row.checkBox.isVisible = false
            row.nameText.text =
                if (ReadingHistory.isPinned(this@ReadingHistoryActivity, entry.uri)) {
                    "\uD83D\uDCCC " + entry.name
                } else {
                    entry.name
                }
            val parts = mutableListOf(entry.name.substringAfterLast('.', "").uppercase())
            entry.getDetail(this@ReadingHistoryActivity).takeIf { it.isNotEmpty() }?.let {
                parts.add(it)
            }
            parts.add(
                DateUtils.getRelativeTimeSpanString(
                    entry.time, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS
                ).toString()
            )
            row.detailText.text = parts.joinToString(" · ")
            row.folderText.text = path.parent?.toString() ?: ""
            holder.itemView.setOnClickListener {
                startActivitySafe(createReadingIntent(this@ReadingHistoryActivity, path))
            }
            holder.itemView.setOnLongClickListener {
                showActions(entry)
                true
            }
        }
    }

    private class Holder(val binding: RecentFileRowBinding) : RecyclerView.ViewHolder(binding.root)

    companion object {
        private const val MENU_CLEAR = 1
        private const val MENU_REMOTE = 2
        private const val MENU_SERVERS = 3
        private const val MENU_EXPIRE = 4
        private const val MENU_HOME = 5
    }
}
