package org.ole.planet.myplanet.ui.teams

import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EndsBeforeStartTest {
    private val zone = ZoneId.of("UTC")

    private fun millis(date: String): Long =
        LocalDate.parse(date).atStartOfDay(zone).toInstant().toEpochMilli()

    @Test
    fun `end date before start date is rejected`() {
        assertTrue(endsBeforeStart(millis("2026-12-23"), millis("2026-12-20"), "10:00", "11:00", zone))
    }

    @Test
    fun `end date after start date passes regardless of times`() {
        assertFalse(endsBeforeStart(millis("2026-12-20"), millis("2026-12-23"), "18:00", "09:00", zone))
    }

    @Test
    fun `same day with end time before start time is rejected`() {
        assertTrue(endsBeforeStart(millis("2026-12-20"), millis("2026-12-20"), "14:30", "09:15", zone))
    }

    @Test
    fun `same day with end time after start time passes`() {
        assertFalse(endsBeforeStart(millis("2026-12-20"), millis("2026-12-20"), "09:15", "14:30", zone))
    }

    @Test
    fun `same day with equal times passes`() {
        assertFalse(endsBeforeStart(millis("2026-12-20"), millis("2026-12-20"), "09:00", "09:00", zone))
    }

    @Test
    fun `same day with a blank time on either side passes`() {
        assertFalse(endsBeforeStart(millis("2026-12-20"), millis("2026-12-20"), "10:00", "", zone))
        assertFalse(endsBeforeStart(millis("2026-12-20"), millis("2026-12-20"), "", "10:00", zone))
        assertFalse(endsBeforeStart(millis("2026-12-20"), millis("2026-12-20"), "", "", zone))
    }

    @Test
    fun `same calendar day compares by day not by millis`() {
        val morning = millis("2026-12-20") + 8 * 3_600_000L
        val midnight = millis("2026-12-20")
        assertFalse(endsBeforeStart(morning, midnight, "", "", zone))
    }
}
