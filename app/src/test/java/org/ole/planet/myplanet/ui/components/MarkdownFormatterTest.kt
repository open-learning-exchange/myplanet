package org.ole.planet.myplanet.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

class MarkdownFormatterTest {

    @Test
    fun wrap_withSelection_wrapsAndPlacesCursorAfter() {
        val edit = MarkdownFormatter.wrap("say hello now", 4, 9, "**")
        assertEquals(MarkdownFormatter.Edit(4, 9, "**hello**", 13), edit)
    }

    @Test
    fun wrap_withoutSelection_placesCursorBetweenMarkers() {
        val edit = MarkdownFormatter.wrap("abc", 3, 3, "*")
        assertEquals(MarkdownFormatter.Edit(3, 3, "**", 4), edit)
    }

    @Test
    fun heading_addsLevelOneOnPlainLine() {
        val edit = MarkdownFormatter.heading("first\nsecond", 8)
        assertEquals(MarkdownFormatter.Edit(6, 6, "# ", 8), edit)
    }

    @Test
    fun heading_cyclesExistingLevel() {
        assertEquals(MarkdownFormatter.Edit(0, 3, "### ", 4), MarkdownFormatter.heading("## Title", 5))
        assertEquals(MarkdownFormatter.Edit(0, 7, "# ", 2), MarkdownFormatter.heading("###### Title", 0))
    }

    @Test
    fun lists_blankSelectionInsertsMarker() {
        assertEquals("- ", MarkdownFormatter.bullet("", "text"))
        assertEquals("1. ", MarkdownFormatter.numbered("  ", "text"))
        assertEquals("> ", MarkdownFormatter.quote("", "text"))
    }

    @Test
    fun lists_prefixEachLineKeepingIndentAndFillingEmptyLines() {
        assertEquals("- a\n  - b", MarkdownFormatter.bullet("a\n  b", "text"))
        assertEquals("1. a\n2. text\n3. c", MarkdownFormatter.numbered("a\n\nc", "text"))
        assertEquals("> a\n> b", MarkdownFormatter.quote("a\nb", "text"))
    }

    @Test
    fun formatLines_cursorMidLineFormatsWholeLine() {
        val text = "buy milk"
        val edit = MarkdownFormatter.formatLines(text, 4, 4, "text", MarkdownFormatter::bullet)
        assertEquals(MarkdownFormatter.Edit(0, 8, "- buy milk", 10), edit)
    }

    @Test
    fun formatLines_selectionStartingMidLineExpandsToLineBounds() {
        val text = "top\nbuy milk\neggs and ham\nbottom"
        val start = text.indexOf("milk")
        val end = text.indexOf("and")
        val edit = MarkdownFormatter.formatLines(text, start, end, "text", MarkdownFormatter::bullet)
        assertEquals(MarkdownFormatter.Edit(4, 25, "- buy milk\n- eggs and ham", 29), edit)
    }

    @Test
    fun formatLines_selectionEndingAfterNewlineLeavesNextLineAlone() {
        val text = "a\nb\nc"
        val edit = MarkdownFormatter.formatLines(text, 0, 4, "text", MarkdownFormatter::numbered)
        assertEquals(MarkdownFormatter.Edit(0, 3, "1. a\n2. b", 9), edit)
    }

    @Test
    fun formatLines_cursorOnEmptyLineInsertsMarker() {
        val text = "a\n\nc"
        val edit = MarkdownFormatter.formatLines(text, 2, 2, "text", MarkdownFormatter::quote)
        assertEquals(MarkdownFormatter.Edit(2, 2, "> ", 4), edit)
    }

    @Test
    fun link_buildsMarkdownLink() {
        assertEquals("[OLE](https://ole.org)", MarkdownFormatter.link("OLE", "https://ole.org"))
    }
}
