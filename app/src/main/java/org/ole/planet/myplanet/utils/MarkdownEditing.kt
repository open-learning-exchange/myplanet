package org.ole.planet.myplanet.utils

object MarkdownEditing {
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
