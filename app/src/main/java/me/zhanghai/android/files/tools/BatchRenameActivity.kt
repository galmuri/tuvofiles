package me.zhanghai.android.files.tools

import android.content.Intent
import android.os.Bundle
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.IOException
import java.text.Collator
import java8.nio.file.LinkOption
import java8.nio.file.Path
import java8.nio.file.StandardCopyOption
import java8.nio.file.attribute.BasicFileAttributes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.R
import me.zhanghai.android.files.filelist.getCollationKeyForFileName
import me.zhanghai.android.files.provider.common.exists
import me.zhanghai.android.files.provider.common.moveTo
import me.zhanghai.android.files.provider.common.newDirectoryStream
import me.zhanghai.android.files.provider.common.readAttributes
import me.zhanghai.android.files.remote.RemoteGuard
import me.zhanghai.android.files.remote.RemoteUnlock
import me.zhanghai.android.files.util.createIntent
import me.zhanghai.android.files.util.extraPathList
import me.zhanghai.android.files.util.showToast

/** Renames the selected files by one rule, showing the new names before anything is changed. */
class BatchRenameActivity : ToolsActivity() {
    private class Loaded(
        val paths: List<Path>,
        val items: List<RenameItem>,
        val folders: List<String>,
        val otherNames: Set<Pair<String, String>>
    )

    private lateinit var templateEdit: EditText
    private lateinit var findEdit: EditText
    private lateinit var replaceEdit: EditText
    private lateinit var startEdit: EditText
    private lateinit var ignoreCaseBox: CheckBox

    private var loaded: Loaded? = null

    private var previews = emptyList<RenamePreview>()

    private var isRenaming = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val paths = intent.extraPathList
        if (paths.isEmpty()) {
            finish()
            return
        }
        binding.header.orientation = LinearLayout.VERTICAL
        val templateRow = addHeaderRow()
        templateEdit = addEdit(templateRow, R.string.tools_rename_template, "{name}", 3f)
        startEdit = addEdit(templateRow, R.string.tools_rename_start, "1", 1f, true)
        val tokenRow = addHeaderRow()
        for ((label, token) in listOf(
            R.string.tools_rename_token_name to "{name}",
            R.string.tools_rename_token_number to "{n:3}",
            R.string.tools_rename_token_date to "{date}",
            R.string.tools_rename_token_time to "{time}"
        )) {
            addButton(tokenRow, getString(label), 1f) { insert(token) }
        }
        val findRow = addHeaderRow()
        findEdit = addEdit(findRow, R.string.tools_rename_find, weight = 1f)
        replaceEdit = addEdit(findRow, R.string.tools_rename_replace, weight = 1f)
        ignoreCaseBox = addCheckBox(binding.header, R.string.tools_ignore_case, true)
        for (edit in listOf(templateEdit, startEdit, findEdit, replaceEdit)) {
            edit.doAfterTextChanged { updatePreview() }
        }
        ignoreCaseBox.setOnCheckedChangeListener { _, _ -> updatePreview() }
        binding.bottomButton.setOnClickListener { confirm() }
        load(paths)
    }

    private fun insert(token: String) {
        val text = templateEdit.text
        val start = templateEdit.selectionStart
        val end = templateEdit.selectionEnd
        if (templateEdit.hasFocus() && start >= 0 && end >= 0) {
            text.replace(minOf(start, end), maxOf(start, end), token)
        } else {
            text.append(token)
        }
    }

    private fun load(paths: List<Path>) {
        setBusy(true)
        lifecycleScope.launch {
            try {
                loaded = withContext(Dispatchers.IO) {
                    val collator = Collator.getInstance()
                    val sorted = paths.sortedWith(
                        compareBy<Path> { it.parent.toString() }
                            .thenBy { collator.getCollationKeyForFileName(it.fileName.toString()) }
                    )
                    val items = sorted.map {
                        val attributes = it.readAttributes(
                            BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS
                        )
                        RenameItem(
                            it.fileName.toString(), attributes.isDirectory,
                            attributes.lastModifiedTime().toMillis()
                        )
                    }
                    val selected = sorted.toHashSet()
                    val otherNames = hashSetOf<Pair<String, String>>()
                    for (parent in sorted.map { it.parent }.distinct()) {
                        parent.newDirectoryStream().use { stream ->
                            for (child in stream) {
                                if (child !in selected) {
                                    otherNames += parent.toString() to child.fileName.toString()
                                }
                            }
                        }
                    }
                    Loaded(sorted, items, sorted.map { it.parent.toString() }, otherNames)
                }
                updatePreview()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e.printStackTrace()
                setInfo(e.toString())
            }
            setBusy(false)
        }
    }

    private fun updatePreview() {
        val loaded = loaded ?: return
        val rule = RenameRule(
            templateEdit.text.toString(), findEdit.text.toString(), replaceEdit.text.toString(),
            startEdit.text.toString().toIntOrNull() ?: 1, ignoreCaseBox.isChecked
        )
        previews = BatchRename.preview(rule, loaded.items, loaded.folders, loaded.otherNames)
        setRows(previews.map { preview ->
            val problem = when (preview.problem) {
                RenameProblem.NONE -> null
                RenameProblem.UNCHANGED -> R.string.tools_rename_unchanged
                RenameProblem.EMPTY -> R.string.tools_rename_empty
                RenameProblem.INVALID -> R.string.tools_rename_invalid
                RenameProblem.DUPLICATE -> R.string.tools_rename_duplicate
                RenameProblem.EXISTS -> R.string.tools_rename_exists
            }
            ToolRow(
                preview.newName,
                preview.oldName + (problem?.let { "  ·  " + getString(it) } ?: ""),
                isError = preview.problem.isBlocking
            )
        })
        val count = previews.count { it.problem == RenameProblem.NONE }
        setBottomButton(
            getString(R.string.tools_rename_button_format, count),
            !isRenaming && count > 0 && previews.none { it.problem.isBlocking }
        )
    }

    private val RenameProblem.isBlocking: Boolean
        get() = this != RenameProblem.NONE && this != RenameProblem.UNCHANGED

    private fun confirm() {
        val loaded = loaded ?: return
        val changes = previews.indices
            .filter { previews[it].problem == RenameProblem.NONE }
            .map { loaded.paths[it] to loaded.paths[it].resolveSibling(previews[it].newName) }
        MaterialAlertDialogBuilder(this)
            .setMessage(getString(R.string.tools_rename_confirm_format, changes.size))
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val keys = RemoteGuard.getLockedKeys(changes.map { it.first })
                RemoteUnlock.run(this, this, keys) { rename(changes) }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun rename(changes: List<Pair<Path, Path>>) {
        if (isRenaming) {
            return
        }
        isRenaming = true
        setBusy(true)
        binding.bottomButton.isEnabled = false
        lifecycleScope.launch {
            // Stopping halfway would leave temporary names behind.
            val error = withContext(Dispatchers.IO + NonCancellable) {
                try {
                    renameAll(changes)
                    null
                } catch (e: Exception) {
                    e.printStackTrace()
                    e.toString()
                }
            }
            setBusy(false)
            if (error == null) {
                showToast(getString(R.string.tools_rename_done_format, changes.size))
                finish()
            } else {
                MaterialAlertDialogBuilder(this@BatchRenameActivity)
                    .setMessage(getString(R.string.tools_rename_failed_format, error))
                    .setPositiveButton(android.R.string.ok, null)
                    .setOnDismissListener { finish() }
                    .show()
            }
        }
    }

    @Throws(IOException::class)
    private fun renameAll(changes: List<Pair<Path, Path>>) {
        fun key(path: Path): String = path.toString().lowercase()
        val oldKeys = changes.mapTo(hashSetOf()) { key(it.first) }
        // Names that are passed on from one file to another, or differ only in case, need a
        // temporary name in between.
        val needsTemporary = changes.any { key(it.second) in oldKeys }
        if (!needsTemporary) {
            for ((source, target) in changes) {
                renameOne(source, target)
            }
            return
        }
        val stamp = System.currentTimeMillis()
        val moved = mutableListOf<Triple<Path, Path, Path>>()
        var done = 0
        try {
            changes.forEachIndexed { index, (source, target) ->
                val temporary = source.resolveSibling(".rename-$stamp-$index")
                renameOne(source, temporary)
                moved += Triple(source, temporary, target)
            }
            for ((_, temporary, target) in moved) {
                renameOne(temporary, target)
                ++done
            }
        } catch (e: Exception) {
            // Give the files that haven't got their new names their old ones back.
            for ((source, temporary, _) in moved.drop(done)) {
                try {
                    renameOne(temporary, source)
                } catch (e2: Exception) {
                    e.addSuppressed(e2)
                }
            }
            throw e
        }
    }

    @Throws(IOException::class)
    private fun renameOne(source: Path, target: Path) {
        // A rename on the phone's storage replaces a file that is already there.
        if (target.exists(LinkOption.NOFOLLOW_LINKS)) {
            throw IOException("Already exists: ${target.fileName}")
        }
        source.moveTo(target, LinkOption.NOFOLLOW_LINKS, StandardCopyOption.ATOMIC_MOVE)
    }

    companion object {
        fun createIntent(paths: List<Path>): Intent =
            BatchRenameActivity::class.createIntent().apply { extraPathList = paths }
    }
}
