package me.zhanghai.android.files.appmanager

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.Settings as AndroidSettings
import android.text.format.DateUtils
import android.text.format.Formatter
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.appcompat.widget.SearchView
import androidx.core.content.pm.PackageInfoCompat
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.theme.background.BackgroundImageHelper
import me.zhanghai.android.files.theme.background.BackgroundImageScreen
import me.zhanghai.android.files.databinding.AppManagerActivityBinding
import me.zhanghai.android.files.databinding.AppRowBinding
import me.zhanghai.android.files.util.showToast
import me.zhanghai.android.files.util.startActivitySafe
import me.zhanghai.android.files.viewer.apk.ApkInfoActivity
import me.zhanghai.android.files.viewer.dev.runCancellable

/** Lists the installed apps, and backs up their APKs. */
class AppManagerActivity : AppActivity(), BackgroundImageScreen {
    private lateinit var binding: AppManagerActivityBinding

    private class AppItem(
        val label: String,
        val packageName: String,
        val versionName: String,
        val versionCode: Long,
        val apkPaths: List<String>,
        val size: Long,
        val installed: Long,
        val updated: Long,
        val isSystem: Boolean,
        val canLaunch: Boolean,
        val info: ApplicationInfo
    )

    private enum class Filter { USER, SYSTEM, ALL }

    private enum class Sort { NAME, SIZE, INSTALLED, UPDATED }

    private var apps = emptyList<AppItem>()

    private var shown = emptyList<AppItem>()

    private var filter = Filter.USER

    private var sort = Sort.NAME

    private var query = ""

    private var needsReload = false

    private val adapter = Adapter()

    private val backupFolder: File
        get() = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            getString(R.string.apps_backup_folder)
        )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        binding = AppManagerActivityBinding.inflate(layoutInflater)
        setContentView(binding.root)
        BackgroundImageHelper.applyToScreen(binding.root)
        setSupportActionBar(binding.toolbar)
        supportActionBar!!.setDisplayHomeAsUpEnabled(true)
        setTitle(R.string.apps_title)
        binding.recyclerView.layoutManager = LinearLayoutManager(this)
        binding.recyclerView.adapter = adapter
        binding.recyclerView.setItemViewCacheSize(20)
        val names = listOf(
            Filter.USER to R.string.apps_user, Filter.SYSTEM to R.string.apps_system,
            Filter.ALL to R.string.apps_all
        )
        for ((value, name) in names) {
            binding.categoryGroup.addView(Chip(this).apply {
                id = View.generateViewId()
                setText(name)
                textSize = 14f
                isCheckable = true
                isChecked = value == filter
                setOnClickListener {
                    filter = value
                    update()
                }
            })
        }
        load()
    }

    override fun onResume() {
        super.onResume()

        // An app may have been removed in the meantime.
        if (needsReload) {
            needsReload = false
            load()
        }
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    // Menu.

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        super.onCreateOptionsMenu(menu)

        menuInflater.inflate(R.menu.app_manager, menu)
        val searchView = menu.findItem(R.id.action_search).actionView as SearchView
        searchView.queryHint = getString(R.string.pdf_viewer_search)
        searchView.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
            override fun onQueryTextSubmit(text: String): Boolean = true

            override fun onQueryTextChange(text: String): Boolean {
                query = text.trim()
                update()
                return true
            }
        })
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean =
        when (item.itemId) {
            R.id.action_sort -> {
                chooseSort()
                true
            }
            R.id.action_backup_all -> {
                confirmBackupAll()
                true
            }
            else -> super.onOptionsItemSelected(item)
        }

    private fun chooseSort() {
        val names = arrayOf(
            R.string.apps_sort_name, R.string.apps_sort_size, R.string.apps_sort_installed,
            R.string.apps_sort_updated
        ).map { getString(it) }.toTypedArray()
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.apps_sort)
            .setSingleChoiceItems(names, sort.ordinal) { dialog, index ->
                dialog.dismiss()
                sort = Sort.entries[index]
                update()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    // Loading.

    private fun load() {
        binding.progress.isVisible = true
        lifecycleScope.launch {
            try {
                apps = withContext(Dispatchers.IO) { readApps() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e.printStackTrace()
                showToast(e.toString())
            }
            binding.progress.isVisible = false
            update()
        }
    }

    private fun readApps(): List<AppItem> {
        val manager = packageManager
        return manager.getInstalledPackages(0).mapNotNull { info ->
            val application = info.applicationInfo ?: return@mapNotNull null
            val paths = listOfNotNull(application.sourceDir) +
                (application.splitSourceDirs?.toList() ?: emptyList())
            AppItem(
                application.loadLabel(manager).toString(),
                info.packageName,
                info.versionName ?: "",
                PackageInfoCompat.getLongVersionCode(info),
                paths,
                paths.sumOf { File(it).length() },
                info.firstInstallTime,
                info.lastUpdateTime,
                application.flags and ApplicationInfo.FLAG_SYSTEM != 0 &&
                    application.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP == 0,
                manager.getLaunchIntentForPackage(info.packageName) != null,
                application
            )
        }
    }

    private fun update() {
        val text = query.lowercase()
        val filtered = apps.filter {
            when (filter) {
                Filter.USER -> !it.isSystem
                Filter.SYSTEM -> it.isSystem
                Filter.ALL -> true
            } && (text.isEmpty() || text in it.label.lowercase() ||
                text in it.packageName.lowercase())
        }
        shown = when (sort) {
            Sort.NAME -> filtered.sortedWith(
                compareBy(String.CASE_INSENSITIVE_ORDER) { it.label }
            )
            Sort.SIZE -> filtered.sortedByDescending { it.size }
            Sort.INSTALLED -> filtered.sortedByDescending { it.installed }
            Sort.UPDATED -> filtered.sortedByDescending { it.updated }
        }
        adapter.notifyDataSetChanged()
        binding.emptyText.setText(R.string.apps_empty)
        binding.emptyText.isVisible = shown.isEmpty() && !binding.progress.isVisible
        binding.infoText.text = getString(
            R.string.apps_info_format, shown.size,
            Formatter.formatFileSize(this, shown.sumOf { it.size })
        )
    }

    // Actions.

    private fun showActions(app: AppItem) {
        val actions = mutableListOf<Pair<Int, () -> Unit>>()
        if (app.canLaunch) {
            actions.add(R.string.apps_launch to {
                packageManager.getLaunchIntentForPackage(app.packageName)
                    ?.let { startActivitySafe(it) } ?: showToast(R.string.apps_no_launch)
            })
        }
        actions.add(R.string.apps_info to {
            startActivitySafe(
                Intent(
                    AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:${app.packageName}")
                )
            )
        })
        actions.add(R.string.apps_details to {
            startActivitySafe(ApkInfoActivity.createPackageIntent(app.packageName))
        })
        actions.add(R.string.apps_backup to { backup(app) })
        if (!app.isSystem) {
            actions.add(R.string.apps_uninstall to {
                needsReload = true
                startActivitySafe(
                    Intent(Intent.ACTION_DELETE, Uri.parse("package:${app.packageName}"))
                )
            })
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(app.label)
            .setItems(actions.map { getString(it.first) }.toTypedArray()) { _, index ->
                actions[index].second()
            }
            .show()
    }

    private fun baseName(app: AppItem): String =
        safeFileName("${app.label}_${app.versionName.ifEmpty { app.versionCode.toString() }}")

    private fun backup(app: AppItem) {
        val folder = backupFolder
        runCancellable(R.string.apps_backing_up, { checkCancelled ->
            backupApk(app.apkPaths, folder, baseName(app), checkCancelled)
        }) {
            showToast(getString(R.string.apps_backed_up_format, it.name), Toast.LENGTH_LONG)
        }
    }

    private fun confirmBackupAll() {
        val list = shown
        if (list.isEmpty()) {
            return
        }
        MaterialAlertDialogBuilder(this)
            .setMessage(
                getString(
                    R.string.apps_confirm_all_format, list.size,
                    Formatter.formatFileSize(this, list.sumOf { it.size }),
                    getString(R.string.apps_backup_folder)
                )
            )
            .setPositiveButton(android.R.string.ok) { _, _ -> backupAll(list) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun backupAll(list: List<AppItem>) {
        val folder = backupFolder
        runCancellable(R.string.apps_backing_up, { checkCancelled ->
            var failed = 0
            var done = 0
            for (app in list) {
                checkCancelled()
                try {
                    backupApk(app.apkPaths, folder, baseName(app), checkCancelled)
                    ++done
                } catch (e: java.io.IOException) {
                    e.printStackTrace()
                    ++failed
                }
            }
            done to failed
        }) { (done, failed) ->
            val text = getString(R.string.apps_backed_up_all_format, done, folder.path)
            showToast(
                if (failed > 0) text + "\n" + getString(R.string.apps_failed_format, failed) else text,
                Toast.LENGTH_LONG
            )
        }
    }

    // The list.

    private inner class Adapter : RecyclerView.Adapter<Holder>() {
        override fun getItemCount(): Int = shown.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
            Holder(AppRowBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val app = shown[position]
            val binding = holder.binding
            binding.icon.setImageDrawable(
                try {
                    packageManager.getApplicationIcon(app.info)
                } catch (e: Exception) {
                    null
                }
            )
            binding.nameText.text = app.label
            binding.detailText.text = getString(
                R.string.apps_detail_format, app.versionName.ifEmpty { app.versionCode.toString() },
                Formatter.formatFileSize(this@AppManagerActivity, app.size),
                DateUtils.formatDateTime(
                    this@AppManagerActivity, app.updated,
                    DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH or
                        DateUtils.FORMAT_SHOW_YEAR
                )
            )
            binding.packageText.text = app.packageName
            binding.root.setOnClickListener { showActions(app) }
        }
    }

    private class Holder(val binding: AppRowBinding) : RecyclerView.ViewHolder(binding.root)
}
