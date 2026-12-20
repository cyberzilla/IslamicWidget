package com.cyberzilla.islamicwidget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

class SilentWindowCalculatorTest {

    private val zone: ZoneId = ZoneId.of("Asia/Makassar")

    private fun at(year: Int, month: Int, day: Int, hour: Int, minute: Int, second: Int = 0): Long {
        return ZonedDateTime.of(year, month, day, hour, minute, second, 0, zone).toInstant().toEpochMilli()
    }

    private fun baseConfig(
        fajrBefore: Int = 0,
        fajrAfter: Int = 45,
        dhuhrBefore: Int = 0,
        dhuhrAfter: Int = 35,
        fridayBefore: Int = 10,
        fridayAfter: Int = 61,
        asrBefore: Int = 5,
        asrAfter: Int = 35,
        maghribBefore: Int = 5,
        maghribAfter: Int = 35,
        ishaBefore: Int = 0,
        ishaAfter: Int = 55
    ) = PrayerSilentConfig(
        fajrBeforeMin = fajrBefore,
        fajrAfterMin = fajrAfter,
        dhuhrBeforeMin = dhuhrBefore,
        dhuhrAfterMin = dhuhrAfter,
        fridayBeforeMin = fridayBefore,
        fridayAfterMin = fridayAfter,
        asrBeforeMin = asrBefore,
        asrAfterMin = asrAfter,
        maghribBeforeMin = maghribBefore,
        maghribAfterMin = maghribAfter,
        ishaBeforeMin = ishaBefore,
        ishaAfterMin = ishaAfter
    )

    private fun dayTimes(date: LocalDate): DayPrayerTimes {
        val y = date.year
        val m = date.monthValue
        val d = date.dayOfMonth
        return DayPrayerTimes(
            fajrMs = at(y, m, d, 4, 24),
            dhuhrMs = at(y, m, d, 12, 1),
            asrMs = at(y, m, d, 15, 29),
            maghribMs = at(y, m, d, 18, 14),
            ishaMs = at(y, m, d, 19, 30)
        )
    }

    @Test
    fun normalFajrWindow_respectsGracePeriodAndEndBoundary() {
        val date = LocalDate.of(2026, 12, 20)
        val windows = SilentWindowCalculator.buildWindows(listOf(dayTimes(date)), baseConfig(), zone)

        assertNull(SilentWindowCalculator.findActiveWindow(at(2026, 12, 20, 4, 22, 59), windows))
        val activeInGrace = SilentWindowCalculator.findActiveWindow(at(2026, 12, 20, 4, 23, 1), windows)
        assertNotNull(activeInGrace)
        assertEquals(1, activeInGrace?.prayerId)

        val activeBeforeEnd = SilentWindowCalculator.findActiveWindow(at(2026, 12, 20, 5, 8, 59), windows)
        assertNotNull(activeBeforeEnd)
        assertEquals(1, activeBeforeEnd?.prayerId)

        assertNull(SilentWindowCalculator.findActiveWindow(at(2026, 12, 20, 5, 9, 0), windows))
    }

    @Test
    fun crossMidnightIshaAfter_staysActivePastMidnight() {
        val yesterday = LocalDate.of(2026, 12, 19)
        val today = LocalDate.of(2026, 12, 20)
        val yDayTimes = dayTimes(yesterday).copy(ishaMs = at(2026, 12, 19, 23, 50))
        val windows = SilentWindowCalculator.buildWindows(
            listOf(yDayTimes, dayTimes(today)),
            baseConfig(ishaBefore = 0, ishaAfter = 60),
            zone
        )

        val now = at(2026, 12, 20, 0, 5)
        val active = SilentWindowCalculator.findActiveWindow(now, windows)
        assertNotNull(active)
        assertEquals(5, active?.prayerId)

        val expectedEnd = at(2026, 12, 20, 0, 50)
        val decision = SilentWindowCalculator.evaluateUnmute(now, windows, targetEndMs = 0L)
        assertEquals(UnmuteDecision.RetryAt(expectedEnd + 1_000L, "inside_window_5"), decision)
    }

    @Test
    fun crossMidnightFajrBefore_activatesLateNight() {
        val today = LocalDate.of(2026, 12, 19)
        val tomorrow = LocalDate.of(2026, 12, 20)
        val tomorrowTimes = dayTimes(tomorrow).copy(fajrMs = at(2026, 12, 20, 0, 30))
        val windows = SilentWindowCalculator.buildWindows(
            listOf(dayTimes(today), tomorrowTimes),
            baseConfig(fajrBefore = 60, fajrAfter = 30),
            zone
        )

        val active = SilentWindowCalculator.findActiveWindow(at(2026, 12, 19, 23, 40), windows)
        assertNotNull(active)
        assertEquals(1, active?.prayerId)
        assertEquals(at(2026, 12, 19, 23, 30), active?.muteTimeMs)
    }

    @Test
    fun fridayDetection_usesPrayerDateNotCurrentDate() {
        // 2026-12-17 is Thursday, 2026-12-18 is Friday
        val thursday = LocalDate.of(2026, 12, 17)
        val friday = LocalDate.of(2026, 12, 18)
        val windows = SilentWindowCalculator.buildWindows(
            listOf(dayTimes(thursday), dayTimes(friday)),
            baseConfig(dhuhrBefore = 0, dhuhrAfter = 35, fridayBefore = 10, fridayAfter = 61),
            zone
        )

        val dhuhrWindows = windows.filter { it.prayerId == 2 }
        assertEquals(2, dhuhrWindows.size)
        // Thursday Dhuhr
        assertEquals(at(2026, 12, 17, 12, 1), dhuhrWindows[0].muteTimeMs)
        assertEquals(at(2026, 12, 17, 12, 36), dhuhrWindows[0].unmuteTimeMs)
        // Friday Dhuhr
        assertEquals(at(2026, 12, 18, 11, 51), dhuhrWindows[1].muteTimeMs)
        assertEquals(at(2026, 12, 18, 13, 2), dhuhrWindows[1].unmuteTimeMs)
    }

    @Test
    fun zeroDurationWindow_isExcludedAndMuteDisallowed() {
        val date = LocalDate.of(2026, 12, 20)
        val windows = SilentWindowCalculator.buildWindows(
            listOf(dayTimes(date)),
            baseConfig(fajrBefore = 0, fajrAfter = 0),
            zone
        )

        assertTrue(windows.none { it.prayerId == 1 })
        val fajrMs = at(2026, 12, 20, 4, 24)
        assertFalse(SilentWindowCalculator.isMuteAllowed(fajrMs, fajrMs, fajrMs))
    }

    @Test
    fun overlappingMaghribAndIsha_defersUnmuteUntilIshaEnds() {
        val date = LocalDate.of(2026, 12, 20)
        val dt = dayTimes(date).copy(
            maghribMs = at(2026, 12, 20, 18, 0),
            ishaMs = at(2026, 12, 20, 19, 0)
        )
        val windows = SilentWindowCalculator.buildWindows(
            listOf(dt),
            baseConfig(maghribBefore = 5, maghribAfter = 45, ishaBefore = 30, ishaAfter = 30),
            zone
        )

        val maghribEnd = at(2026, 12, 20, 18, 45)
        val ishaEnd = at(2026, 12, 20, 19, 30)
        val decision = SilentWindowCalculator.evaluateUnmute(maghribEnd, windows, targetEndMs = maghribEnd)
        assertEquals(UnmuteDecision.RetryAt(ishaEnd + 1_000L, "inside_window_5"), decision)
    }

    @Test
    fun earlyFireUnmute_retriesWhenOutsideToleranceAndProceedsWithinTolerance() {
        val endMs = at(2026, 12, 20, 5, 9, 0)
        val windows = emptyList<PrayerWindow>()

        val early10s = SilentWindowCalculator.evaluateUnmute(endMs - 10_000L, windows, targetEndMs = endMs)
        assertEquals(UnmuteDecision.RetryAt(endMs + 1_000L, "early_fire"), early10s)

        val early3s = SilentWindowCalculator.evaluateUnmute(endMs - 3_000L, windows, targetEndMs = endMs)
        assertEquals(UnmuteDecision.Proceed, early3s)
    }

    @Test
    fun lateFireMute_isRejectedPastWindowEnd() {
        val start = at(2026, 12, 20, 4, 24, 0)
        val end = at(2026, 12, 20, 5, 9, 0)

        assertTrue(SilentWindowCalculator.isMuteAllowed(start - 59_000L, start, end))
        assertTrue(SilentWindowCalculator.isMuteAllowed(end - 2_001L, start, end))
        assertFalse(SilentWindowCalculator.isMuteAllowed(end - 2_000L, start, end))
        assertFalse(SilentWindowCalculator.isMuteAllowed(end + 10_000L, start, end))
        assertFalse(SilentWindowCalculator.isMuteAllowed(start - 61_000L, start, end))
    }

    @Test
    fun evaluateUnmute_ignoresWindowEndingWithinEarlyTolerance() {
        val date = LocalDate.of(2026, 12, 20)
        val windows = SilentWindowCalculator.buildWindows(listOf(dayTimes(date)), baseConfig(), zone)
        val fajrEnd = at(2026, 12, 20, 5, 9, 0)

        assertEquals(UnmuteDecision.Proceed, SilentWindowCalculator.evaluateUnmute(fajrEnd - 3_000L, windows, targetEndMs = fajrEnd))
    }
}
