package com.cyberzilla.islamicwidget

import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId

data class PrayerSilentConfig(
    val fajrBeforeMin: Int,
    val fajrAfterMin: Int,
    val dhuhrBeforeMin: Int,
    val dhuhrAfterMin: Int,
    val fridayBeforeMin: Int,
    val fridayAfterMin: Int,
    val asrBeforeMin: Int,
    val asrAfterMin: Int,
    val maghribBeforeMin: Int,
    val maghribAfterMin: Int,
    val ishaBeforeMin: Int,
    val ishaAfterMin: Int
)

data class DayPrayerTimes(
    val fajrMs: Long,
    val dhuhrMs: Long,
    val asrMs: Long,
    val maghribMs: Long,
    val ishaMs: Long
)

data class PrayerWindow(
    val prayerId: Int,
    val prayerTimeMs: Long,
    val muteTimeMs: Long,
    val unmuteTimeMs: Long,
    val key: String
)

sealed class UnmuteDecision {
    data object Proceed : UnmuteDecision()
    data class RetryAt(val triggerAtMs: Long, val reason: String) : UnmuteDecision()
}

/**
 * Pure JVM calculator for prayer auto-silent windows (no Android framework dependencies).
 */
object SilentWindowCalculator {
    const val MUTE_GRACE_MS = 60_000L
    const val UNMUTE_EARLY_TOLERANCE_MS = 5_000L
    private const val MUTE_END_MARGIN_MS = 2_000L
    private const val RETRY_BUFFER_MS = 1_000L

    fun buildWindows(
        days: List<DayPrayerTimes>,
        config: PrayerSilentConfig,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): List<PrayerWindow> {
        val result = ArrayList<PrayerWindow>(days.size * 5)
        for (day in days) {
            val prayers = arrayOf(
                1 to day.fajrMs,
                2 to day.dhuhrMs,
                3 to day.asrMs,
                4 to day.maghribMs,
                5 to day.ishaMs
            )
            for ((id, prayerMs) in prayers) {
                if (prayerMs <= 0L) continue
                val isFriday = Instant.ofEpochMilli(prayerMs).atZone(zoneId).dayOfWeek == DayOfWeek.FRIDAY
                val beforeMin = when (id) {
                    1 -> config.fajrBeforeMin
                    2 -> if (isFriday) config.fridayBeforeMin else config.dhuhrBeforeMin
                    3 -> config.asrBeforeMin
                    4 -> config.maghribBeforeMin
                    5 -> config.ishaBeforeMin
                    else -> 0
                }.coerceAtLeast(0)
                val afterMin = when (id) {
                    1 -> config.fajrAfterMin
                    2 -> if (isFriday) config.fridayAfterMin else config.dhuhrAfterMin
                    3 -> config.asrAfterMin
                    4 -> config.maghribAfterMin
                    5 -> config.ishaAfterMin
                    else -> 0
                }.coerceAtLeast(0)

                val muteTimeMs = prayerMs - beforeMin * 60_000L
                val unmuteTimeMs = prayerMs + afterMin * 60_000L
                if (muteTimeMs < unmuteTimeMs) {
                    result.add(
                        PrayerWindow(
                            prayerId = id,
                            prayerTimeMs = prayerMs,
                            muteTimeMs = muteTimeMs,
                            unmuteTimeMs = unmuteTimeMs,
                            key = "$id:$muteTimeMs:$unmuteTimeMs"
                        )
                    )
                }
            }
        }
        return result
    }

    fun findActiveWindow(
        nowMs: Long,
        windows: List<PrayerWindow>,
        muteGraceMs: Long = MUTE_GRACE_MS
    ): PrayerWindow? {
        return windows.firstOrNull { w ->
            nowMs >= (w.muteTimeMs - muteGraceMs) && nowMs < w.unmuteTimeMs
        }
    }

    fun isInsideAnyWindow(
        nowMs: Long,
        windows: List<PrayerWindow>,
        muteGraceMs: Long = MUTE_GRACE_MS
    ): Boolean = findActiveWindow(nowMs, windows, muteGraceMs) != null

    fun isMuteAllowed(
        nowMs: Long,
        windowStartMs: Long,
        windowEndMs: Long,
        muteGraceMs: Long = MUTE_GRACE_MS
    ): Boolean {
        if (windowStartMs >= windowEndMs) return false
        return nowMs >= (windowStartMs - muteGraceMs) && nowMs < (windowEndMs - MUTE_END_MARGIN_MS)
    }

    fun evaluateUnmute(
        nowMs: Long,
        windows: List<PrayerWindow>,
        targetEndMs: Long = 0L,
        earlyToleranceMs: Long = UNMUTE_EARLY_TOLERANCE_MS
    ): UnmuteDecision {
        if (targetEndMs > 0L && nowMs < targetEndMs - earlyToleranceMs) {
            return UnmuteDecision.RetryAt(targetEndMs + RETRY_BUFFER_MS, "early_fire")
        }
        val blocking = windows
            .filter { w ->
                nowMs >= (w.muteTimeMs - MUTE_GRACE_MS) &&
                    nowMs < w.unmuteTimeMs &&
                    w.unmuteTimeMs > (nowMs + earlyToleranceMs)
            }
            .maxByOrNull { it.unmuteTimeMs }

        return if (blocking != null) {
            UnmuteDecision.RetryAt(blocking.unmuteTimeMs + RETRY_BUFFER_MS, "inside_window_${blocking.prayerId}")
        } else {
            UnmuteDecision.Proceed
        }
    }
}
