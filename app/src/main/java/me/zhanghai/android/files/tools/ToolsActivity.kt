package me.zhanghai.android.files.tools

import android.os.Bundle
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.databinding.RecentFileRowBinding
import me.zhanghai.android.files.databinding.ToolsActivityBinding
import me.zhanghai.android.files.theme.background.BackgroundImageHelper
import me.zhanghai.android.files.theme.background.BackgroundImageScreen
import me.zhanghai.android.files.util.layoutInflater

class ToolRow(
    val title: String,
    val detail: String,
    val folder: String = "",
    val isError: Boolean = false,
    val onLongClick: (() -> Unit)? = null,
    val onClick: (() -> Unit)? = null
)

/** Inputs at the top, a list below them and one button at the bottom. */
abstract class ToolsActivity : AppActivity(), BackgroundImageScreen {
    protected lateinit var binding: ToolsActivityBinding

    private val adapter = Adapter()

    // The same as the height of bottomButton in the layout.
    private val bottomButtonHeightDp = 52

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        binding = ToolsActivityBinding.inflate(layoutInflater)
        setContentView(binding.root)
        BackgroundImageHelper.applyToScreen(binding.root)
        setSupportActionBar(binding.toolbar)
        supportActionBar!!.setDisplayHomeAsUpEnabled(true)
        binding.recyclerView.layoutManager = LinearLayoutManager(this)
        binding.recyclerView.itemAnimator = null
        binding.recyclerView.adapter = adapter
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    protected fun setRows(rows: List<ToolRow>, emptyText: CharSequence? = null) {
        adapter.rows = rows
        adapter.notifyDataSetChanged()
        binding.emptyText.text = emptyText
        binding.emptyText.isVisible = rows.isEmpty() && !emptyText.isNullOrEmpty()
    }

    protected fun setInfo(text: CharSequence?) {
        binding.infoText.text = text
        binding.infoText.isVisible = !text.isNullOrEmpty()
    }

    protected fun setBusy(isBusy: Boolean) {
        binding.progress.isVisible = isBusy
    }

    protected fun setBottomButton(text: CharSequence?, isEnabled: Boolean = true) {
        binding.bottomButton.isVisible = text != null
        binding.bottomButton.text = text
        binding.bottomButton.isEnabled = isEnabled
        // Room for the button, which lies over the bottom of the list's parent.
        binding.content.updateLayoutParams<ViewGroup.MarginLayoutParams> {
            bottomMargin = if (text != null) dp(bottomButtonHeightDp) else 0
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    protected fun addEdit(
        parent: LinearLayout,
        hintRes: Int,
        text: String = "",
        weight: Float = 0f,
        isNumber: Boolean = false
    ): EditText {
        val edit = EditText(this)
        edit.setHint(hintRes)
        edit.inputType = if (isNumber) {
            InputType.TYPE_CLASS_NUMBER
        } else {
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        edit.setText(text)
        addToHeader(parent, edit, weight)
        return edit
    }

    protected fun addButton(
        parent: LinearLayout,
        text: CharSequence,
        weight: Float = 0f,
        onClick: () -> Unit
    ): Button {
        val button = Button(this)
        button.text = text
        button.isAllCaps = false
        button.setOnClickListener { onClick() }
        addToHeader(parent, button, weight)
        return button
    }

    protected fun addCheckBox(parent: LinearLayout, textRes: Int, isChecked: Boolean): CheckBox {
        val checkBox = CheckBox(this)
        checkBox.setText(textRes)
        checkBox.isChecked = isChecked
        addToHeader(parent, checkBox, 0f)
        return checkBox
    }

    protected fun addHeaderRow(): LinearLayout {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        binding.header.addView(
            row, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        return row
    }

    private fun addToHeader(parent: LinearLayout, view: View, weight: Float) {
        val width = when {
            weight > 0 -> 0
            parent.orientation == LinearLayout.VERTICAL -> ViewGroup.LayoutParams.MATCH_PARENT
            else -> ViewGroup.LayoutParams.WRAP_CONTENT
        }
        parent.addView(
            view,
            LinearLayout.LayoutParams(width, ViewGroup.LayoutParams.WRAP_CONTENT, weight)
        )
    }

    /** Asks for a line of text in a dialog. */
    protected fun askText(titleRes: Int, text: String, onResult: (String) -> Unit) {
        val edit = EditText(this)
        edit.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        edit.setText(text)
        val view = FrameLayout(this)
        view.setPadding(dp(20), dp(8), dp(20), 0)
        view.addView(edit)
        MaterialAlertDialogBuilder(this)
            .setTitle(titleRes)
            .setView(view)
            .setPositiveButton(android.R.string.ok) { _, _ -> onResult(edit.text.toString()) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private class Holder(val binding: RecentFileRowBinding) :
        RecyclerView.ViewHolder(binding.root) {
        val detailColors = binding.detailText.textColors
    }

    private class Adapter : RecyclerView.Adapter<Holder>() {
        var rows = emptyList<ToolRow>()

        override fun getItemCount(): Int = rows.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
            Holder(RecentFileRowBinding.inflate(parent.context.layoutInflater, parent, false))

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val row = rows[position]
            holder.binding.nameText.text = row.title
            holder.binding.detailText.text = row.detail
            if (row.isError) {
                holder.binding.detailText.setTextColor(ERROR_COLOR)
            } else {
                holder.binding.detailText.setTextColor(holder.detailColors)
            }
            holder.binding.folderText.text = row.folder
            holder.binding.folderText.isVisible = row.folder.isNotEmpty()
            holder.itemView.setOnClickListener { row.onClick?.invoke() }
            holder.itemView.setOnLongClickListener {
                val onLongClick = row.onLongClick ?: return@setOnLongClickListener false
                onLongClick()
                true
            }
        }
    }

    private companion object {
        const val ERROR_COLOR = 0xFFE53935.toInt()
    }
}
