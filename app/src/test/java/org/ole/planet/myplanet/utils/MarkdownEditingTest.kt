package org.ole.planet.myplanet.utils

import org.junit.Assert.assertEquals
import org.junit.Test

class MarkdownEditingTest {

    @Test
    fun wrap_withSelection_wrapsAndPlacesCursorAfter() {
        val edit = MarkdownEditing.wrap("say hello now", 4, 9, "**")
        assertEquals(MarkdownEditing.Edit(4, 9, "**hello**", 13), edit)
    }

    @Test
    fun wrap_withoutSelection_placesCursorBetweenMarkers() {
        val edit = MarkdownEditing.wrap("abc", 3, 3, "*")
        assertEquals(MarkdownEditing.Edit(3, 3, "**", 4), edit)
    }

    @Test
    fun heading_addsLevelOneOnPlainLine() {
        val edit = MarkdownEditing.heading("first\nsecond", 8)
        assertEquals(MarkdownEditing.Edit(6, 6, "# ", 8), edit)
    }

    @Test
    fun heading_cyclesExistingLevel() {
        assertEquals(MarkdownEditing.Edit(0, 3, "### ", 4), MarkdownEditing.heading("## Title", 5))
        assertEquals(MarkdownEditing.Edit(0, 7, "# ", 2), MarkdownEditing.heading("###### Title", 0))
    }

    @Test
    fun lists_blankSelectionInsertsMarker() {
        assertEquals("- ", MarkdownEditing.bullet("", "text"))
        assertEquals("1. ", MarkdownEditing.numbered("  ", "text"))
        assertEquals("> ", MarkdownEditing.quote("", "text"))
    }

    @Test
    fun lists_prefixEachLineKeepingIndentAndFillingEmptyLines() {
        assertEquals("- a\n  - b", MarkdownEditing.bullet("a\n  b", "text"))
        assertEquals("1. a\n2. text\n3. c", MarkdownEditing.numbered("a\n\nc", "text"))
        assertEquals("> a\n> b", MarkdownEditing.quote("a\nb", "text"))
    }

    @Test
    fun formatLines_cursorMidLineFormatsWholeLine() {
        val text = "buy milk"
        val edit = MarkdownEditing.formatLines(text, 4, 4, "text", MarkdownEditing::bullet)
        assertEquals(MarkdownEditing.Edit(0, 8, "- buy milk", 10), edit)
    }

    @Test
    fun formatLines_selectionStartingMidLineExpandsToLineBounds() {
        val text = "top\nbuy milk\neggs and ham\nbottom"
        val start = text.indexOf("milk")
        val end = text.indexOf("and")
        val edit = MarkdownEditing.formatLines(text, start, end, "text", MarkdownEditing::bullet)
        assertEquals(MarkdownEditing.Edit(4, 25, "- buy milk\n- eggs and ham", 29), edit)
    }

    @Test
    fun formatLines_selectionEndingAfterNewlineLeavesNextLineAlone() {
        val text = "a\nb\nc"
        val edit = MarkdownEditing.formatLines(text, 0, 4, "text", MarkdownEditing::numbered)
        assertEquals(MarkdownEditing.Edit(0, 3, "1. a\n2. b", 9), edit)
    }

    @Test
    fun formatLines_cursorOnEmptyLineInsertsMarker() {
        val text = "a\n\nc"
        val edit = MarkdownEditing.formatLines(text, 2, 2, "text", MarkdownEditing::quote)
        assertEquals(MarkdownEditing.Edit(2, 2, "> ", 4), edit)
    }

    @Test
    fun link_buildsMarkdownLink() {
        assertEquals("[OLE](https://ole.org)", MarkdownEditing.link("OLE", "https://ole.org"))
    }
}
