package org.ole.planet.myplanet.ui.teams

import java.util.Calendar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MoveEndToStartIfEarlierTest {

    private fun day(year: Int, month: Int, dayOfMonth: Int, hour: Int = 9): Calendar =
        Calendar.getInstance().apply {
            clear()
            set(year, month, dayOfMonth, hour, 30)
        }

    @Test
    fun `end on an earlier day moves onto the start day and keeps its time`() {
        val start = day(2026, Calendar.DECEMBER, 24)
        val end = day(2026, Calendar.DECEMBER, 20, hour = 17)

        assertTrue(moveEndToStartIfEarlier(start, end))

        assertEquals(24, end.get(Calendar.DAY_OF_MONTH))
        assertEquals(Calendar.DECEMBER, end.get(Calendar.MONTH))
        assertEquals(17, end.get(Calendar.HOUR_OF_DAY))
    }

    @Test
    fun `end on the same or a later day is left alone`() {
        val start = day(2026, Calendar.DECEMBER, 24, hour = 18)
        val sameDay = day(2026, Calendar.DECEMBER, 24, hour = 8)
        val later = day(2027, Calendar.JANUARY, 2)

        assertFalse(moveEndToStartIfEarlier(start, sameDay))
        assertFalse(moveEndToStartIfEarlier(start, later))
        assertEquals(8, sameDay.get(Calendar.HOUR_OF_DAY))
        assertEquals(2027, later.get(Calendar.YEAR))
    }
}
