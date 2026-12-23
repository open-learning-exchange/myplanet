package org.ole.planet.myplanet.utils

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CurrencyFormatTest {
    @Test
    fun `matching separators are rejected`() {
        assertTrue(CurrencyFormat("GTQ", "Q").hasDistinctSeparators)
        assertTrue(CurrencyFormat("GTQ", "Q", "", ".").hasDistinctSeparators)
        assertFalse(CurrencyFormat("GTQ", "Q", ",", ",").hasDistinctSeparators)
    }

    @Test
    fun `symbolFor uses the local symbol and falls back to the code`() {
        assertEquals("Q", CurrencyFormat.symbolFor("GTQ"))
        assertEquals("$", CurrencyFormat.symbolFor("USD"))
        assertEquals("XXX", CurrencyFormat.symbolFor("XXX"))
    }

    @Test
    fun `availableCurrencies labels each code with its name`() {
        assertEquals("USD - US Dollar", CurrencyFormat.availableCurrencies(Locale.US)["USD"])
    }
}
