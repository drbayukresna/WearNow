package com.wearos.ancsbridge.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppFilterManagerLogicTest {

    @Test
    fun `isWithinQuietHours handles overnight range correctly`() {
        val start = 23 * 60 // 23:00
        val end = 6 * 60    // 06:00

        assertTrue(AppFilterManager.isWithinQuietHours(23 * 60, start, end))
        assertTrue(AppFilterManager.isWithinQuietHours(2 * 60 + 30, start, end))
        assertTrue(AppFilterManager.isWithinQuietHours(5 * 60 + 59, start, end))

        assertFalse(AppFilterManager.isWithinQuietHours(6 * 60, start, end))
        assertFalse(AppFilterManager.isWithinQuietHours(12 * 60, start, end))
        assertFalse(AppFilterManager.isWithinQuietHours(22 * 60 + 59, start, end))
    }

    @Test
    fun `isWithinQuietHours handles same-day range and equal boundary`() {
        val start = 13 * 60 // 13:00
        val end = 15 * 60   // 15:00

        assertTrue(AppFilterManager.isWithinQuietHours(13 * 60, start, end))
        assertTrue(AppFilterManager.isWithinQuietHours(14 * 60 + 15, start, end))
        assertFalse(AppFilterManager.isWithinQuietHours(15 * 60, start, end))
        assertFalse(AppFilterManager.isWithinQuietHours(12 * 60 + 59, start, end))

        // Equal start & end means empty window
        assertFalse(AppFilterManager.isWithinQuietHours(13 * 60, 13 * 60, 13 * 60))
    }

    @Test
    fun `formatMinutesAsHhMm and parseHhMmToMinutes roundtrip cleanly`() {
        assertEquals("23:00", AppFilterManager.formatMinutesAsHhMm(23 * 60))
        assertEquals("06:05", AppFilterManager.formatMinutesAsHhMm(6 * 60 + 5))
        assertEquals("00:00", AppFilterManager.formatMinutesAsHhMm(24 * 60))

        assertEquals(23 * 60, AppFilterManager.parseHhMmToMinutes("23:00"))
        assertEquals(6 * 60 + 5, AppFilterManager.parseHhMmToMinutes("06:05"))
        assertNull(AppFilterManager.parseHhMmToMinutes("25:00"))
        assertNull(AppFilterManager.parseHhMmToMinutes("12:60"))
        assertNull(AppFilterManager.parseHhMmToMinutes("invalid"))
    }

    @Test
    fun `isEffectiveBatterySaverActive respects manual auto charging and threshold`() {
        // Manual override always wins
        assertTrue(
            AppFilterManager.isEffectiveBatterySaverActive(
                manualEnabled = true,
                autoEnabled = false,
                batteryPercent = 90,
                isCharging = true
            )
        )

        // Auto saver triggers at or below threshold when discharging
        assertTrue(
            AppFilterManager.isEffectiveBatterySaverActive(
                manualEnabled = false,
                autoEnabled = true,
                batteryPercent = 20,
                isCharging = false
            )
        )
        assertTrue(
            AppFilterManager.isEffectiveBatterySaverActive(
                manualEnabled = false,
                autoEnabled = true,
                batteryPercent = 15,
                isCharging = false
            )
        )

        // Above threshold stays normal
        assertFalse(
            AppFilterManager.isEffectiveBatterySaverActive(
                manualEnabled = false,
                autoEnabled = true,
                batteryPercent = 21,
                isCharging = false
            )
        )

        // While charging, low battery does not force auto-saver
        assertFalse(
            AppFilterManager.isEffectiveBatterySaverActive(
                manualEnabled = false,
                autoEnabled = true,
                batteryPercent = 10,
                isCharging = true
            )
        )

        // Null battery does not trigger false positive
        assertFalse(
            AppFilterManager.isEffectiveBatterySaverActive(
                manualEnabled = false,
                autoEnabled = true,
                batteryPercent = null,
                isCharging = false
            )
        )
    }
}
