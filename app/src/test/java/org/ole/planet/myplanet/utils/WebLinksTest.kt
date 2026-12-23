package org.ole.planet.myplanet.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WebLinksTest {

    @Test
    fun `addresses with a dotted host are valid with or without a scheme`() {
        assertTrue("https://example.org/page".isValidWebLink())
        assertTrue("HTTP://example.org".isValidWebLink())
        assertTrue("www.example.org".isValidWebLink())
        assertTrue("example.org/path?q=1".isValidWebLink())
    }

    @Test
    fun `words and hosts without a dot are not web links`() {
        assertFalse("notaurl".isValidWebLink())
        assertFalse("https://localhost".isValidWebLink())
        assertFalse("http://".isValidWebLink())
    }

    @Test
    fun `https and http links are kept as is`() {
        assertEquals("https://www.youtube.com/watch?v=abc", normalizeWebLink("https://www.youtube.com/watch?v=abc"))
        assertEquals("http://youtu.be/abc", normalizeWebLink("http://youtu.be/abc"))
    }

    @Test
    fun `scheme-less domain links get https`() {
        assertEquals("https://youtu.be/abc", normalizeWebLink("youtu.be/abc"))
        assertEquals("https://www.youtube.com/watch?v=abc", normalizeWebLink("www.youtube.com/watch?v=abc"))
    }

    @Test
    fun `non-web links return null`() {
        assertNull(normalizeWebLink("mailto:someone@example.org"))
        assertNull(normalizeWebLink("/resources/file.pdf"))
        assertNull(normalizeWebLink("#section"))
        assertNull(normalizeWebLink("javascript:alert(1)"))
    }
}
