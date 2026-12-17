package org.ole.planet.myplanet.ui.components

import android.text.InputType
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import kotlin.math.max
import kotlin.math.min
import org.ole.planet.myplanet.R
import org.ole.planet.myplanet.databinding.LayoutMarkdownToolbarBinding
import org.ole.planet.myplanet.utils.MarkdownEditing

object MarkdownToolbar {
    fun attach(toolbar: LayoutMarkdownToolbarBinding, editText: EditText) {
        toolbar.btnBold.setOnClickListener { apply(editText) { text, s, e -> MarkdownEditing.wrap(text, s, e, "**") } }
        toolbar.btnItalic.setOnClickListener { apply(editText) { text, s, e -> MarkdownEditing.wrap(text, s, e, "*") } }
        toolbar.btnHeading.setOnClickListener { apply(editText) { text, s, _ -> MarkdownEditing.heading(text, s) } }
        toolbar.btnBullet.setOnClickListener { applyToLines(editText, MarkdownEditing::bullet) }
        toolbar.btnNumbered.setOnClickListener { applyToLines(editText, MarkdownEditing::numbered) }
        toolbar.btnQuote.setOnClickListener { applyToLines(editText, MarkdownEditing::quote) }
        toolbar.btnLink.setOnClickListener { showLinkDialog(editText) }
    }

    private fun apply(editText: EditText, edit: (CharSequence, Int, Int) -> MarkdownEditing.Edit) {
        val editable = editText.text ?: return
        val start = max(0, min(editText.selectionStart, editText.selectionEnd))
        val end = max(0, max(editText.selectionStart, editText.selectionEnd))
        val result = edit(editable, start, end)
        editable.replace(result.start, result.end, result.replacement)
        editText.setSelection(result.cursor.coerceIn(0, editable.length))
        editText.requestFocus()
    }

    private fun applyToLines(editText: EditText, format: (String, String) -> String) {
        val placeholder = editText.context.getString(R.string.markdown_placeholder)
        apply(editText) { text, s, e -> MarkdownEditing.formatLines(text, s, e, placeholder, format) }
    }

    private fun showLinkDialog(editText: EditText) {
        val context = editText.context
        val start = max(0, min(editText.selectionStart, editText.selectionEnd))
        val end = max(0, max(editText.selectionStart, editText.selectionEnd))
        val selected = editText.text?.subSequence(start, end)?.toString()?.takeIf { it.isNotBlank() }.orEmpty()
        val padding = (12 * context.resources.displayMetrics.density).toInt()

        val titleInput = TextInputEditText(context).apply {
            setText(selected)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        }
        val urlInput = TextInputEditText(context).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        }
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, padding, padding, padding)
            addView(TextInputLayout(context).apply {
                hint = context.getString(R.string.markdown_link_title)
                addView(titleInput)
            })
            addView(TextInputLayout(context).apply {
                hint = context.getString(R.string.markdown_link_url)
                addView(urlInput)
            })
        }

        val dialog = AlertDialog.Builder(context)
            .setTitle(R.string.markdown_insert_link)
            .setView(container)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.markdown_link_insert, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val title = titleInput.text?.toString()?.trim().orEmpty()
                val url = urlInput.text?.toString()?.trim().orEmpty()
                if (title.isBlank() || url.isBlank()) {
                    Toast.makeText(context, R.string.markdown_link_required, Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                apply(editText) { text, _, _ ->
                    val safeStart = start.coerceIn(0, text.length)
                    val safeEnd = end.coerceIn(safeStart, text.length)
                    val link = MarkdownEditing.link(title, url)
                    MarkdownEditing.Edit(safeStart, safeEnd, link, safeStart + link.length)
                }
                dialog.dismiss()
            }
        }
        dialog.show()
    }
}
