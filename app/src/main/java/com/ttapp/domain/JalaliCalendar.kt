package com.ttapp.domain

import java.time.LocalDate
import java.util.Locale

data class JalaliDate(val year: Int, val month: Int, val day: Int) {
    fun formatNumeric(): String =
        String.format(Locale.US, "%04d/%02d/%02d", year, month, day)

    fun formatIso(): String =
        String.format(Locale.US, "%04d-%02d-%02d", year, month, day)

    fun formatReadable(): String {
        val monthName = PERSIAN_MONTHS_EN.getOrElse(month - 1) { month.toString() }
        return "$day $monthName $year"
    }

    companion object {
        fun fromGregorian(date: LocalDate): JalaliDate = JalaliCalendar.fromGregorian(date)

        private val PERSIAN_MONTHS_EN = listOf(
            "Farvardin", "Ordibehesht", "Khordad", "Tir", "Mordad", "Shahrivar",
            "Mehr", "Aban", "Azar", "Dey", "Bahman", "Esfand"
        )
    }
}

/** Zero-dependency Gregorian to Shamsi (Jalali) calendar converter. */
object JalaliCalendar {
    private val G_DAYS_BEFORE_MONTH = intArrayOf(0, 31, 59, 90, 120, 151, 181, 212, 243, 273, 304, 334)

    fun fromGregorian(date: LocalDate): JalaliDate {
        val gy = date.year
        val gm = date.monthValue
        val gd = date.dayOfMonth
        val gy2 = if (gm > 2) gy + 1 else gy
        var days = 355666 + (365 * gy) + ((gy2 + 3) / 4) - ((gy2 + 99) / 100) +
            ((gy2 + 399) / 400) + gd + G_DAYS_BEFORE_MONTH[gm - 1]
        var jy = -1595 + (33 * (days / 12053))
        days %= 12053
        jy += 4 * (days / 1461)
        days %= 1461
        if (days > 365) {
            jy += (days - 1) / 365
            days = (days - 1) % 365
        }
        val jm: Int
        val jd: Int
        if (days < 186) {
            jm = 1 + (days / 31)
            jd = 1 + (days % 31)
        } else {
            jm = 7 + ((days - 186) / 30)
            jd = 1 + ((days - 186) % 30)
        }
        return JalaliDate(jy, jm, jd)
    }

    fun formatNumeric(date: LocalDate): String = fromGregorian(date).formatNumeric()
}
