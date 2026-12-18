package org.ole.planet.myplanet.utils

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebLinkUtilsTest {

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
}
