package org.ole.planet.myplanet.utils

import android.content.Context
import io.mockk.every
import io.mockk.mockk
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.Period
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import java.util.TimeZone
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.ole.planet.myplanet.R

class TimeUtilsTest {

    private lateinit var defaultLocale: Locale
    private lateinit var defaultTimeZone: TimeZone
    private lateinit var originalErr: PrintStream

    @Before
    fun setUp() {
        defaultLocale = Locale.getDefault()
        defaultTimeZone = TimeZone.getDefault()

        Locale.setDefault(Locale.US)
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))

        // Suppress expected stack traces printed via e.printStackTrace() during tests
        originalErr = System.err
        System.setErr(PrintStream(ByteArrayOutputStream()))
    }

    @After
    fun tearDown() {
        Locale.setDefault(defaultLocale)
        TimeZone.setDefault(defaultTimeZone)
        System.setErr(originalErr)
    }

    @Test
    fun testGetRelativeTime() {
        // We cannot fully test getRelativeTime because it uses android.text.format.DateUtils
        // which returns null or throws an error in standard JUnit without Robolectric.
        // But we can test the fallback for future time.
        val context = mockk<Context>()
        every { context.getString(R.string.just_now) } returns "Justo ahora"
        val futureTime = System.currentTimeMillis() + 100000
        val relative = TimeUtils.getRelativeTime(context, futureTime)
        assertEquals("Justo ahora", relative)
    }

    @Test
    fun testGetFormattedDate() {
        // March 11, 2024, 00:00:00 UTC
        val timestamp = 1710115200000L
        val formatted = TimeUtils.getFormattedDate(timestamp)
        assertEquals("Mar 11, 2024", formatted)

        val formattedNull = TimeUtils.getFormattedDate(null)
        assertNotEquals("N/A", formattedNull) // should return current date, not N/A
    }

    @Test
    fun testGetFormattedDate_localMidnightInUtcPlusZoneShowsThatDay() {
        TimeZone.setDefault(TimeZone.getTimeZone("Africa/Nairobi"))
        val pickedMidnight = LocalDate.of(2024, 3, 11)
            .atStartOfDay(ZoneId.of("Africa/Nairobi")).toInstant().toEpochMilli()

        assertEquals("Mar 11, 2024", TimeUtils.getFormattedDate(pickedMidnight))
    }

    @Test
    fun testGetFormattedDate_dobStringKeepsItsCalendarDayInUtcMinusZone() {
        TimeZone.setDefault(TimeZone.getTimeZone("America/New_York"))

        assertEquals(
            "Jan 1, 1990",
            TimeUtils.getFormattedDate("1990-01-01T00:00:00.000Z", "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'")
        )
    }

    @Test
    fun testGetFormattedDate_epoch() {
        // 0 timestamp is Jan 01, 1970 UTC. To avoid Locale flakiness with TimeUtils object initialization,
        // we assert against the dynamically formatted expected value instead of hardcoding English locale.
        val expected = DateTimeFormatter
            .ofLocalizedDate(FormatStyle.MEDIUM).withLocale(Locale.getDefault())
            .withZone(ZoneId.of("UTC"))
            .format(Instant.ofEpochMilli(0L))
        val formatted = TimeUtils.getFormattedDate(0L)
        assertEquals(expected, formatted)
    }

    @Test
    fun testGetFormattedDate_preEpoch() {
        val timestamp = -1000000000000L
        val expected = DateTimeFormatter
            .ofLocalizedDate(FormatStyle.MEDIUM).withLocale(Locale.getDefault())
            .withZone(ZoneId.of("UTC"))
            .format(Instant.ofEpochMilli(timestamp))
        val formatted = TimeUtils.getFormattedDate(timestamp)
        assertEquals(expected, formatted)
    }

    @Test
    fun testGetFormattedDate_extremeValues() {
        // DateTimeFormatter successfully evaluates MAX/MIN Instant bounds natively without throwing.
        val expectedMax = DateTimeFormatter
            .ofLocalizedDate(FormatStyle.MEDIUM).withLocale(Locale.getDefault())
            .withZone(ZoneId.of("UTC"))
            .format(Instant.ofEpochMilli(Long.MAX_VALUE))

        val expectedMin = DateTimeFormatter
            .ofLocalizedDate(FormatStyle.MEDIUM).withLocale(Locale.getDefault())
            .withZone(ZoneId.of("UTC"))
            .format(Instant.ofEpochMilli(Long.MIN_VALUE))

        val maxFormatted = TimeUtils.getFormattedDate(Long.MAX_VALUE)
        val minFormatted = TimeUtils.getFormattedDate(Long.MIN_VALUE)

        assertEquals(expectedMax, maxFormatted)
        assertEquals(expectedMin, minFormatted)
    }

    @Test
    fun testGetFormattedDateWithTime() {
        val timestamp = 1710115200000L
        val formatted = TimeUtils.getFormattedDateWithTime(timestamp)
        // With UTC timezone default, it should be Mar 11, 2024, 12:00 AM; newer JDKs put a narrow
        // no-break space before AM
        assertEquals("Mar 11, 2024, 12:00 AM", formatted.replace('\u202F', ' '))
    }

    @Test
    fun testFormatDateTZ() {
        val timestamp = 1710115200000L
        val formatted = TimeUtils.formatDateTZ(timestamp)
        assertEquals("2024-03-11 00:00:00", formatted)
    }

    @Test
    fun testGetAge() {
        // Assume age from 2000-01-01 to today. It will be > 20
        val age = TimeUtils.getAge("2000-01-01")
        val expectedAge = Period.between(LocalDate.of(2000, 1, 1), LocalDate.now()).years
        assertEquals(expectedAge, age)

        // Test with time
        val age2 = TimeUtils.getAge("2000-01-01T10:00:00.000Z")
        assertEquals(expectedAge, age2)

        // Test blank
        assertEquals(0, TimeUtils.getAge(""))

        // Test invalid
        assertEquals(0, TimeUtils.getAge("invalid date"))
    }

    @Test
    fun testGetFormattedDateWithString() {
        val dateString = "2024-03-11T12:00:00.000Z"
        val pattern = "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'"
        val formatted = TimeUtils.getFormattedDate(dateString, pattern)
        assertEquals("Mar 11, 2024", formatted)

        // Date only
        val formatted2 = TimeUtils.getFormattedDate("2024-03-11", "yyyy-MM-dd")
        assertEquals("Mar 11, 2024", formatted2)

        assertEquals("N/A", TimeUtils.getFormattedDate("", "yyyy-MM-dd"))
        assertEquals("N/A", TimeUtils.getFormattedDate("2024-03-11", ""))
        assertEquals("N/A", TimeUtils.getFormattedDate(null, null))
        assertEquals("N/A", TimeUtils.getFormattedDate("invalid", "yyyy-MM-dd"))
    }

    @Test
    fun testFormatDate() {
        val timestamp = 1710115200000L
        val formatted = TimeUtils.formatDate(timestamp)
        assertEquals("Mar 11, 2024", formatted)
    }

    @Test
    fun testFormatDateWithPattern() {
        val timestamp = 1710115200000L
        val formatted = TimeUtils.formatDate(timestamp, "yyyy-MM-dd")
        assertEquals("2024-03-11", formatted)

        // null format uses empty string, which might format to empty or throw exception
        // The method catches Exception and returns ""
        val formattedNull = TimeUtils.formatDate(timestamp, null)
        assertEquals("", formattedNull)
    }

    @Test
    fun testParseDate() {
        // parseDate expects format "EEE dd, MMMM yyyy" -> "Mon 11, March 2024"
        val timestamp = TimeUtils.parseDate("Mon 11, March 2024")
        assertNotNull(timestamp)
        assertEquals(1710115200000L, timestamp)

        // Fallback format "dd, MMMM yyyy"
        val timestamp2 = TimeUtils.parseDate("11, March 2024")
        assertNotNull(timestamp2)
        assertEquals(1710115200000L, timestamp2)

        assertNull(TimeUtils.parseDate("invalid"))
    }

    @Test
    fun testParseInstantFromString() {
        val instant1 = TimeUtils.parseInstantFromString("2024-03-11T10:00:00Z")
        assertNotNull(instant1)
        assertEquals(Instant.parse("2024-03-11T10:00:00Z"), instant1)

        val instant2 = TimeUtils.parseInstantFromString("2024-03-11")
        assertNotNull(instant2)
        assertEquals(Instant.parse("2024-03-11T00:00:00.000Z"), instant2)

        assertNull(TimeUtils.parseInstantFromString("invalid"))
    }

    @Test
    fun testConvertToISO8601() {
        val iso = TimeUtils.convertToISO8601("2024-03-11")
        assertEquals("2024-03-11T00:00:00.000Z", iso)

        // Invalid returns same string
        assertEquals("invalid", TimeUtils.convertToISO8601("invalid"))
    }

    @Test
    fun testConvertToISO8601_ignoresLocalTimeZone() {
        val originalDefault = TimeZone.getDefault()
        try {
            // Set default timezone to something far from UTC
            TimeZone.setDefault(TimeZone.getTimeZone("Asia/Kolkata")) // UTC+5:30
            val dateString = "2023-05-15"
            val expected = "2023-05-15T00:00:00.000Z"
            val result = TimeUtils.convertToISO8601(dateString)
            assertEquals(expected, result)
        } finally {
            TimeZone.setDefault(originalDefault)
        }
    }

    @Test
    fun testConvertToISO8601_singleDigitMonthDay() {
        // "2023-5-5" -> 2023-05-05T00:00:00.000Z
        val dateString = "2023-5-5"
        val expected = "2023-05-05T00:00:00.000Z"
        val result = TimeUtils.convertToISO8601(dateString)
        assertEquals(expected, result)
    }

    @Test
    fun testConvertToISO8601_feb29NonLeapYear() {
        // 2023 is not a leap year. Feb 29 rolls over to March 1.
        val dateString = "2023-02-29"
        val expected = "2023-03-01T00:00:00.000Z"
        val result = TimeUtils.convertToISO8601(dateString)
        assertEquals(expected, result)
    }

    @Test
    fun testConvertToISO8601_negativeYearMonthDay() {
        // parts[1] becomes empty string, toInt() throws NumberFormatException, returns original
        val dateString = "2023--05-15"
        val result = TimeUtils.convertToISO8601(dateString)
        assertEquals(dateString, result)
    }

    @Test
    fun testConvertToISO8601_emptyString() {
        val emptyDate = ""
        val result = TimeUtils.convertToISO8601(emptyDate)
        assertEquals(emptyDate, result)
    }

    @Test
    fun testConvertToISO8601_notNumbers() {
        val invalidDate = "YYYY-MM-DD"
        val result = TimeUtils.convertToISO8601(invalidDate)
        assertEquals(invalidDate, result)
    }

    @Test
    fun testConvertToISO8601_shortDate() {
        val shortDate = "2023-05"
        val result = TimeUtils.convertToISO8601(shortDate)
        assertEquals(shortDate, result)
    }

    @Test
    fun testConvertToISO8601_longDate() {
        val longDate = "2023-05-15-10"
        val result = TimeUtils.convertToISO8601(longDate)
        assertEquals(longDate, result)
    }

    @Test
    fun testFormatDateToDDMMYYYY() {
        val formatted = TimeUtils.formatDateToDDMMYYYY("2024-03-11")
        assertEquals("11-03-2024", formatted)

        val formattedTime = TimeUtils.formatDateToDDMMYYYY("2024-03-11T12:00:00.000Z")
        assertEquals("11-03-2024", formattedTime)

        assertEquals("", TimeUtils.formatDateToDDMMYYYY(""))
        assertEquals("", TimeUtils.formatDateToDDMMYYYY(null))
        assertEquals("invalid", TimeUtils.formatDateToDDMMYYYY("invalid"))
    }

    @Test
    fun testConvertDDMMYYYYToISO() {
        val iso = TimeUtils.convertDDMMYYYYToISO("11-03-2024")
        assertEquals("2024-03-11T00:00:00.000Z", iso)

        assertEquals("", TimeUtils.convertDDMMYYYYToISO(""))
        assertEquals("", TimeUtils.convertDDMMYYYYToISO(null))
        assertEquals("invalid", TimeUtils.convertDDMMYYYYToISO("invalid"))
    }

    @Test
    fun testFormatDateForCsv() {
        val timestamp = 1710115200000L
        val expected = DateTimeFormatter
            .ofPattern("EEE MMM dd yyyy HH:mm:ss 'GMT'Z (z)", Locale.US)
            .withZone(ZoneId.systemDefault())
            .format(Instant.ofEpochMilli(timestamp))
        val formatted = TimeUtils.formatDateForCsv(timestamp)
        assertEquals(expected, formatted)
    }

    @Test
    fun `dates people read use the medium style of the language`() {
        val timestamp = Instant.parse("2026-11-25T15:45:00Z").toEpochMilli()

        assertEquals("Nov 25, 2026", TimeUtils.formatDate(timestamp))
        assertEquals("Nov 25, 2026", TimeUtils.getFormattedDate(timestamp))
        assertEquals("Nov 25, 2026", TimeUtils.getFormattedShortDate(timestamp))
        assertEquals("Nov 25, 2026, 3:45 PM", TimeUtils.getFormattedDateWithTime(timestamp).replace('\u202F', ' '))
    }

    @Test
    fun `birth dates show the month by name instead of an ambiguous day-month order`() {
        assertEquals("Jul 11, 2000", TimeUtils.formatBirthDate("2000-07-11"))
        assertEquals("Jul 11, 2000", TimeUtils.formatBirthDate("2000-07-11T00:00:00.000Z"))
        assertEquals("11-07-2000", TimeUtils.formatDateToDDMMYYYY("2000-07-11"))
    }

    @Test
    fun `parseDate reads both the current and the previous date text`() {
        val expected = LocalDate.of(2026, 11, 25).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()

        assertEquals(expected, TimeUtils.parseDate(TimeUtils.formatDate(expected)))
        assertEquals(expected, TimeUtils.parseDate("Wed 25, November 2026"))
    }

    private fun shortTime(hour: Int, minute: Int, locale: Locale = Locale.US): String =
        LocalTime.of(hour, minute).format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale))

    @Test
    fun formatTimeOfDay_usesLocaleShortTimeStyle() {
        assertEquals(shortTime(16, 42), TimeUtils.formatTimeOfDay("16:42"))
        Locale.setDefault(Locale.GERMANY)
        assertEquals("16:42", TimeUtils.formatTimeOfDay("16:42"))
    }

    @Test
    fun formatTimeOfDay_passesThroughBlankAndUnparsableValues() {
        assertEquals("", TimeUtils.formatTimeOfDay(null))
        assertEquals("", TimeUtils.formatTimeOfDay("  "))
        assertEquals("soon", TimeUtils.formatTimeOfDay("soon"))
    }

    @Test
    fun formatTimeRange_dropsMissingEnds() {
        assertEquals("${shortTime(9, 0)} - ${shortTime(16, 42)}", TimeUtils.formatTimeRange("09:00", "16:42"))
        assertEquals(shortTime(16, 42), TimeUtils.formatTimeRange("16:42", ""))
        assertEquals(shortTime(16, 42), TimeUtils.formatTimeRange(null, "16:42"))
        assertEquals("", TimeUtils.formatTimeRange(null, null))
    }
}
