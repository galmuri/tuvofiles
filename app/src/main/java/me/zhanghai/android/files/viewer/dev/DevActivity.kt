package me.zhanghai.android.files.viewer.dev

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.text.InputType
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.SeekBar
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.theme.background.BackgroundImageHelper
import me.zhanghai.android.files.theme.background.BackgroundImageScreen
import me.zhanghai.android.files.databinding.DevViewerActivityBinding
import me.zhanghai.android.files.util.showToast

/** A long list of rows with a slider for moving through it. */
abstract class DevActivity : AppActivity(), BackgroundImageScreen {
    protected lateinit var binding: DevViewerActivityBinding

    protected lateinit var layoutManager: LinearLayoutManager

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        binding = DevViewerActivityBinding.inflate(layoutInflater)
        setContentView(binding.root)
        BackgroundImageHelper.applyToScreen(binding.root)
        setSupportActionBar(binding.toolbar)
        // The name of the file is not shown, so that someone nearby does not read it.
        supportActionBar!!.setDisplayShowTitleEnabled(false)
        supportActionBar!!.setDisplayHomeAsUpEnabled(true)
        layoutManager = LinearLayoutManager(this)
        binding.recyclerView.layoutManager = layoutManager
        binding.recyclerView.itemAnimator = null
        binding.recyclerView.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                updateSlider()
            }
        })
        binding.slider.max = SLIDER_MAX
        binding.slider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                val count = binding.recyclerView.adapter?.itemCount ?: 0
                if (fromUser && count > 0) {
                    scrollToRow(((count - 1).toLong() * progress / SLIDER_MAX).toInt())
                }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar) {
                binding.recyclerView.stopScroll()
            }

            override fun onStopTrackingTouch(seekBar: SeekBar) {}
        })
    }

    protected val firstRow: Int
        get() = layoutManager.findFirstVisibleItemPosition().coerceAtLeast(0)

    protected fun scrollToRow(row: Int) {
        layoutManager.scrollToPositionWithOffset(row, 0)
    }

    private fun updateSlider() {
        val count = binding.recyclerView.adapter?.itemCount ?: 0
        val last = layoutManager.findLastVisibleItemPosition()
        binding.slider.progress = when {
            count <= 1 -> 0
            last >= count - 1 && firstRow > 0 -> SLIDER_MAX
            else -> (firstRow.toLong() * SLIDER_MAX / (count - 1)).toInt()
        }
        onRowsScrolled()
    }

    protected open fun onRowsScrolled() {}

    protected fun setBusy(isBusy: Boolean) {
        binding.progress.visibility =
            if (isBusy) android.view.View.VISIBLE else android.view.View.GONE
    }

    protected fun copyToClipboard(text: String) {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText(null, text))
        showToast(R.string.dev_copied)
    }

    private companion object {
        const val SLIDER_MAX = 10000
    }
}

/** Runs something slow in the background, with a dialog for cancelling it. */
fun <T> AppActivity.runCancellable(
    messageRes: Int,
    block: (checkCancelled: () -> Unit) -> T,
    onResult: (T) -> Unit
) {
    var job: Job? = null
    val dialog = MaterialAlertDialogBuilder(this)
        .setMessage(messageRes)
        .setNegativeButton(android.R.string.cancel) { _, _ -> job?.cancel() }
        .setOnCancelListener { job?.cancel() }
        .show()
    dialog.setCanceledOnTouchOutside(false)
    job = lifecycleScope.launch {
        try {
            val result = withContext(Dispatchers.IO) { block { ensureActive() } }
            onResult(result)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            e.printStackTrace()
            showToast(e.toString())
        } finally {
            dialog.dismiss()
        }
    }
}

fun Context.createDialogEdit(hint: Int, text: String = "", isNumber: Boolean = false):
    Pair<EditText, FrameLayout> {
    val edit = EditText(this).apply {
        setHint(hint)
        setText(text)
        inputType = if (isNumber) {
            InputType.TYPE_CLASS_NUMBER
        } else {
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        textSize = 18f
        selectAll()
    }
    val margin = resources.getDimensionPixelSize(R.dimen.screen_edge_margin)
    val container = FrameLayout(this).apply {
        setPadding(margin, 0, margin, 0)
        addView(edit)
    }
    return edit to container
}
