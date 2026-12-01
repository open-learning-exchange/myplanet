package org.ole.planet.myplanet.repository

import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.ole.planet.myplanet.repository.ConfigurationsRepositoryImpl.Companion.preferPrimary

class ConfigurationsPreferPrimaryTest {

    private val grace = 2.seconds
    private fun ok(result: String) = result.startsWith("ok")

    @Test
    fun `a working alternative does not wait out a primary that is down`() = runTest {
        val primary = async { delay(15_000); "fail:primary" } // stands in for the 15s timeout
        val alternative = async { delay(500); "ok:alternative" }

        val result = preferPrimary(primary, listOf(alternative), grace, ::ok)

        assertEquals("ok:alternative", result)
        assertEquals(2_500, currentTime) // answered at 0.5s, plus the primary's grace
        primary.cancel()
    }

    @Test
    fun `a primary that answers within the grace still wins`() = runTest {
        val primary = async { delay(1_500); "ok:primary" }
        val alternative = async { delay(500); "ok:alternative" }

        assertEquals("ok:primary", preferPrimary(primary, listOf(alternative), grace, ::ok))
        assertEquals(1_500, currentTime)
    }

    @Test
    fun `a primary that fails first falls through to the alternative`() = runTest {
        val primary = async { delay(200); "fail:primary" }
        val alternative = async { delay(1_000); "ok:alternative" }

        assertEquals("ok:alternative", preferPrimary(primary, listOf(alternative), grace, ::ok))
        assertEquals(1_000, currentTime)
    }

    @Test
    fun `when everything fails the primary's failure is reported`() = runTest {
        val primary = async { delay(3_000); "fail:primary" }
        val alternative = async { delay(100); "fail:alternative" }

        assertEquals("fail:primary", preferPrimary(primary, listOf(alternative), grace, ::ok))
    }

    @Test
    fun `with no alternative it is just the primary`() = runTest {
        val primary = CompletableDeferred("ok:primary")

        assertEquals("ok:primary", preferPrimary(primary, emptyList(), grace, ::ok))
    }
}
