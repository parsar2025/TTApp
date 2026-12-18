package com.ttapp.domain

import com.ttapp.ui.TTThemeId
import org.junit.Assert.assertEquals
import org.junit.Test

class TimeMathEdgeCaseTest {

    @Test
    fun formatClampsNegativeValuesAndHandlesLargeHours() {
        assertEquals("00:00:00", TimeMath.format(-10_000L))
        assertEquals("00:00:00", TimeMath.format(0L))
        assertEquals("00:00:59", TimeMath.format(59_999L))
        assertEquals("00:01:00", TimeMath.format(60_000L))
        assertEquals("00:59:59", TimeMath.format(3_599_000L))
        assertEquals("01:00:00", TimeMath.format(3_600_000L))
        assertEquals("100:00:00", TimeMath.format(100L * 3_600_000L))
    }

    @Test
    fun unknownBootIdFallsBackToWallClock() {
        val anchor = TimeAnchor(wallMs = 1_000_000L, elapsedMs = 50_000L, bootId = -1)
        val now = ClockSample(wallMs = 1_005_000L, elapsedMs = 999_999L, bootId = -1)
        assertEquals(5_000L, TimeMath.elapsedMs(anchor, now))
    }

    @Test
    fun backwardsMonotonicElapsedFallsBackToWallClockAndClampsNegativeWall() {
        val anchor = TimeAnchor(wallMs = 1_000_000L, elapsedMs = 200_000L, bootId = 3)
        // Elapsed reset (e.g. silent reboot) falls back to wall delta
        val nowForwardWall = ClockSample(wallMs = 1_010_000L, elapsedMs = 150_000L, bootId = 3)
        assertEquals(10_000L, TimeMath.elapsedMs(anchor, nowForwardWall))
        // Both elapsed and wall backwards clamps to zero
        val nowBackwardWall = ClockSample(wallMs = 990_000L, elapsedMs = 150_000L, bootId = 3)
        assertEquals(0L, TimeMath.elapsedMs(anchor, nowBackwardWall))
    }

    @Test
    fun safeDurationHandlesEqualAndInvertedTimestamps() {
        assertEquals(0L, TimeMath.safeDuration(5000L, 5000L))
        assertEquals(0L, TimeMath.safeDuration(9000L, 5000L))
        assertEquals(4000L, TimeMath.safeDuration(5000L, 9000L))
    }

    @Test
    fun themeIdParsingHandlesCaseNullAndUnknownValues() {
        assertEquals(TTThemeId.CYAN, TTThemeId.fromId(null))
        assertEquals(TTThemeId.CYAN, TTThemeId.fromId(""))
        assertEquals(TTThemeId.CYAN, TTThemeId.fromId("unknown_theme"))
        assertEquals(TTThemeId.OCEAN, TTThemeId.fromId("ocean"))
        assertEquals(TTThemeId.AMBER, TTThemeId.fromId("AMBER"))
        assertEquals(TTThemeId.VIOLET, TTThemeId.fromId("Violet"))
    }
}
