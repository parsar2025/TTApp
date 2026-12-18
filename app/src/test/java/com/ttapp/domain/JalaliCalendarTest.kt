package com.ttapp.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class JalaliCalendarTest {

    @Test
    fun convertsKnownGregorianDatesToExactShamsiDates() {
        // Nowruz 1405
        assertEquals(JalaliDate(1405, 1, 1), JalaliCalendar.fromGregorian(LocalDate.of(2026, 3, 21)))
        // Non-leap year 1404 ends on Esfand 29
        assertEquals(JalaliDate(1404, 12, 29), JalaliCalendar.fromGregorian(LocalDate.of(2026, 3, 20)))
        // Leap year 1403 ends on Esfand 30 (2025-03-20)
        assertEquals(JalaliDate(1403, 12, 30), JalaliCalendar.fromGregorian(LocalDate.of(2025, 3, 20)))
        // Nowruz 1404
        assertEquals(JalaliDate(1404, 1, 1), JalaliCalendar.fromGregorian(LocalDate.of(2025, 3, 21)))
        // Gregorian leap day 2024-02-29 -> 1402/12/10
        assertEquals(JalaliDate(1402, 12, 10), JalaliCalendar.fromGregorian(LocalDate.of(2024, 2, 29)))
        // December 18, 2026 -> 1405/09/27
        assertEquals(JalaliDate(1405, 9, 27), JalaliCalendar.fromGregorian(LocalDate.of(2026, 12, 18)))
    }

    @Test
    fun formatsNumericIsoAndReadableStrings() {
        val j = JalaliDate.fromGregorian(LocalDate.of(2026, 3, 21))
        assertEquals("1405/01/01", j.formatNumeric())
        assertEquals("1405-01-01", j.formatIso())
        assertEquals("1 Farvardin 1405", j.formatReadable())
        assertEquals("1405/09/27", JalaliCalendar.formatNumeric(LocalDate.of(2026, 12, 18)))
    }

    @Test
    fun conversionIsStrictlyMonotonicWithValidMonthBoundsOverFiveYears() {
        var cur = LocalDate.of(2023, 1, 1)
        var prev = JalaliCalendar.fromGregorian(cur)
        for (i in 1..1826) {
            cur = cur.plusDays(1)
            val next = JalaliCalendar.fromGregorian(cur)
            assertTrue("Month out of range: $next", next.month in 1..12)
            val maxDay = when {
                next.month <= 6 -> 31
                next.month <= 11 -> 30
                else -> 30
            }
            assertTrue("Day out of range: $next for $cur", next.day in 1..maxDay)
            val prevKey = prev.year * 10000 + prev.month * 100 + prev.day
            val nextKey = next.year * 10000 + next.month * 100 + next.day
            assertTrue("Non-monotonic transition $prev -> $next at $cur", nextKey > prevKey)
            prev = next
        }
    }
}
