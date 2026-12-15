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

object MarkdownToolbar {
    fun attach(toolbar: LayoutMarkdownToolbarBinding, editText: EditText) {
        toolbar.btnBold.setOnClickListener { apply(editText) { text, s, e -> MarkdownFormatter.wrap(text, s, e, "**") } }
        toolbar.btnItalic.setOnClickListener { apply(editText) { text, s, e -> MarkdownFormatter.wrap(text, s, e, "*") } }
        toolbar.btnHeading.setOnClickListener { apply(editText) { text, s, _ -> MarkdownFormatter.heading(text, s) } }
        toolbar.btnBullet.setOnClickListener { applyToLines(editText, MarkdownFormatter::bullet) }
        toolbar.btnNumbered.setOnClickListener { applyToLines(editText, MarkdownFormatter::numbered) }
        toolbar.btnQuote.setOnClickListener { applyToLines(editText, MarkdownFormatter::quote) }
        toolbar.btnLink.setOnClickListener { showLinkDialog(editText) }
    }

    private fun apply(editText: EditText, edit: (CharSequence, Int, Int) -> MarkdownFormatter.Edit) {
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
        apply(editText) { text, s, e -> MarkdownFormatter.formatLines(text, s, e, placeholder, format) }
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
                    val link = MarkdownFormatter.link(title, url)
                    MarkdownFormatter.Edit(safeStart, safeEnd, link, safeStart + link.length)
                }
                dialog.dismiss()
            }
        }
        dialog.show()
    }
}

object MarkdownFormatter {
    const val MAX_HEADING_LEVEL = 6

    data class Edit(val start: Int, val end: Int, val replacement: String, val cursor: Int)

    fun wrap(text: CharSequence, start: Int, end: Int, marker: String): Edit {
        val selected = text.subSequence(start, end)
        val replacement = "$marker$selected$marker"
        val cursor = if (start != end) start + replacement.length else start + marker.length
        return Edit(start, end, replacement, cursor)
    }

    fun heading(text: CharSequence, cursor: Int): Edit {
        val lineStart = text.lastIndexOf('\n', cursor - 1).let { if (it < 0) 0 else it + 1 }
        var prefixEnd = lineStart
        var hashes = 0
        while (prefixEnd < text.length && text[prefixEnd] == '#') {
            hashes++
            prefixEnd++
        }
        while (prefixEnd < text.length && text[prefixEnd] == ' ') prefixEnd++
        val level = if (hashes == 0) 1 else (hashes % MAX_HEADING_LEVEL) + 1
        val replacement = "#".repeat(level) + " "
        return Edit(lineStart, prefixEnd, replacement, lineStart + replacement.length)
    }

    fun formatLines(
        text: CharSequence,
        start: Int,
        end: Int,
        placeholder: String,
        format: (String, String) -> String
    ): Edit {
        val lineStart = text.lastIndexOf('\n', start - 1).let { if (it < 0) 0 else it + 1 }
        val lastLineEnd = if (end > start && text[end - 1] == '\n') end - 1 else end
        val lineEnd = text.indexOf('\n', lastLineEnd).let { if (it < 0) text.length else it }
            .coerceAtLeast(lineStart)
        val formatted = format(text.subSequence(lineStart, lineEnd).toString(), placeholder)
        return Edit(lineStart, lineEnd, formatted, lineStart + formatted.length)
    }

    fun bullet(selection: String, placeholder: String): String =
        prefixLines(selection, placeholder, "- ") { "- " }

    fun numbered(selection: String, placeholder: String): String =
        prefixLines(selection, placeholder, "1. ") { index -> "${index + 1}. " }

    fun quote(selection: String, placeholder: String): String =
        prefixLines(selection, placeholder, "> ") { "> " }

    fun link(title: String, url: String): String = "[$title]($url)"

    private fun prefixLines(selection: String, placeholder: String, empty: String, prefix: (Int) -> String): String {
        if (selection.isBlank()) return empty
        return selection.lines().mapIndexed { index, line ->
            val trimmed = line.trimStart()
            val indent = line.substring(0, line.length - trimmed.length)
            "$indent${prefix(index)}${trimmed.ifEmpty { placeholder }}"
        }.joinToString("\n")
    }
}
