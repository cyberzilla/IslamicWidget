package com.cyberzilla.islamicwidget

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import com.cyberzilla.islamicwidget.utils.PrayerTimes as IAstroPrayerTimes
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Date
import java.util.Locale

/**
 * Scheduler mandiri untuk jadwal sholat, adzan, auto-silent, dan daily update.
 * Didesain agar bisa berjalan TANPA widget terpasang di home screen.
 */
object PrayerScheduler {

    private const val TAG = "PrayerScheduler"

    private const val RC_DAILY_MIDNIGHT = 50000
    private const val RC_DAILY_MAGHRIB = 50001
    private const val RC_DAILY_FAJR = 50002
    const val RC_UNMUTE_RETRY = 20099

    // ========================================================================
    // PUBLIC API
    // ========================================================================

    fun ensureScheduled(context: Context) {
        scheduleAllPrayers(context, forceReschedule = false)
        scheduleDailyUpdate(context)
        updateIconIfNeeded(context)
    }

    fun clearScheduleCache(context: Context) {
        context.getSharedPreferences("IslamicWidgetPrefs", Context.MODE_PRIVATE)
            .edit()
            .remove("LAST_SCHEDULE_FINGERPRINT")
            .apply()
    }

    fun buildSilentConfig(settings: SettingsManager): PrayerSilentConfig {
        return PrayerSilentConfig(
            fajrBeforeMin = settings.fajrBefore,
            fajrAfterMin = settings.fajrAfter,
            dhuhrBeforeMin = settings.dhuhrBefore,
            dhuhrAfterMin = settings.dhuhrAfter,
            fridayBeforeMin = settings.fridayBefore,
            fridayAfterMin = settings.fridayAfter,
            asrBeforeMin = settings.asrBefore,
            asrAfterMin = settings.asrAfter,
            maghribBeforeMin = settings.maghribBefore,
            maghribAfterMin = settings.maghribAfter,
            ishaBeforeMin = settings.ishaBefore,
            ishaAfterMin = settings.ishaAfter
        )
    }

    fun buildThreeDayWindows(context: Context, settings: SettingsManager): List<PrayerWindow> {
        val lat = settings.latitude?.toDoubleOrNull() ?: return emptyList()
        val lon = settings.longitude?.toDoubleOrNull() ?: return emptyList()
        val today = LocalDate.now()
        val days = listOf(today.minusDays(1), today, today.plusDays(1)).mapNotNull { date ->
            try {
                val pt = IslamicAppUtils.calculatePrayerTimes(lat, lon, settings.calculationMethod, date)
                pt.toDayPrayerTimes()
            } catch (e: Exception) {
                Log.e(TAG, "Error calculating prayer times for $date", e)
                null
            }
        }
        return SilentWindowCalculator.buildWindows(days, buildSilentConfig(settings), ZoneId.systemDefault())
    }

    fun updateIconIfNeeded(context: Context) {
        try {
            val prefs = context.getSharedPreferences("IslamicWidgetPrefs", Context.MODE_PRIVATE)
            val lastUpdatedIconDay = prefs.getInt("lastIconHijriDay", -1)
            val hijriDisplay = IslamicAppUtils.getCanonicalHijriDate(context)
            if (hijriDisplay.day != lastUpdatedIconDay) {
                IconHelper.updateLauncherIcon(context, hijriDisplay.day)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error updating icon", e)
        }
    }

    @SuppressLint("ScheduleExactAlarm")
    fun scheduleDailyUpdate(context: Context) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val settings = SettingsManager(context)
        val now = System.currentTimeMillis()

        val midnightIntent = Intent(context, DailyUpdateReceiver::class.java).apply {
            action = DailyUpdateReceiver.ACTION_DAILY_UPDATE
        }
        val midnightPI = PendingIntent.getBroadcast(
            context, RC_DAILY_MIDNIGHT, midnightIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val cal = java.util.Calendar.getInstance()
        cal.add(java.util.Calendar.DAY_OF_YEAR, 1)
        cal.set(java.util.Calendar.HOUR_OF_DAY, 0)
        cal.set(java.util.Calendar.MINUTE, 0)
        cal.set(java.util.Calendar.SECOND, 1)

        try {
            alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, cal.timeInMillis, midnightPI)
        } catch (e: SecurityException) {
            Log.e(TAG, "Gagal jadwalkan midnight alarm", e)
            AdzanLogger.log(context, AdzanLogger.Event.ADZAN_ERROR, "SecurityException midnight daily alarm: ${e.message}")
        }

        val latStr = settings.latitude
        val lonStr = settings.longitude
        if (latStr != null && lonStr != null) {
            try {
                val lat = latStr.toDouble()
                val lon = lonStr.toDouble()
                val today = LocalDate.now()
                val pt = IslamicAppUtils.calculatePrayerTimes(lat, lon, settings.calculationMethod, today)

                if (settings.isDayStartAtMaghrib || settings.isAutoHijriOffset) {
                    val maghribTrigger = pt.maghrib.time + 5 * 60 * 1000L
                    if (now < maghribTrigger) {
                        val maghribIntent = Intent(context, DailyUpdateReceiver::class.java).apply {
                            action = DailyUpdateReceiver.ACTION_DAILY_UPDATE
                        }
                        val maghribPI = PendingIntent.getBroadcast(
                            context, RC_DAILY_MAGHRIB, maghribIntent,
                            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                        )
                        try {
                            alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, maghribTrigger, maghribPI)
                        } catch (e: SecurityException) {
                            Log.e(TAG, "Gagal jadwalkan maghrib daily alarm", e)
                            AdzanLogger.log(context, AdzanLogger.Event.ADZAN_ERROR, "SecurityException maghrib daily alarm: ${e.message}")
                        }
                    }
                }

                val fajrTrigger = pt.fajr.time + 5 * 60 * 1000L
                if (now < fajrTrigger) {
                    val fajrIntent = Intent(context, DailyUpdateReceiver::class.java).apply {
                        action = DailyUpdateReceiver.ACTION_DAILY_UPDATE
                    }
                    val fajrPI = PendingIntent.getBroadcast(
                        context, RC_DAILY_FAJR, fajrIntent,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                    )
                    try {
                        alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, fajrTrigger, fajrPI)
                    } catch (e: SecurityException) {
                        Log.e(TAG, "Gagal jadwalkan fajr daily alarm", e)
                        AdzanLogger.log(context, AdzanLogger.Event.ADZAN_ERROR, "SecurityException fajr daily alarm: ${e.message}")
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error scheduling maghrib/fajr daily alarm", e)
                AdzanLogger.log(context, AdzanLogger.Event.ADZAN_ERROR, "Error maghrib/fajr daily alarm: ${e.message}")
            }
        }
    }

    fun cancelDailyAlarms(context: Context) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val dailyIntent = Intent(context, DailyUpdateReceiver::class.java).apply {
            action = DailyUpdateReceiver.ACTION_DAILY_UPDATE
        }
        for (rc in listOf(RC_DAILY_MIDNIGHT, RC_DAILY_MAGHRIB, RC_DAILY_FAJR)) {
            try {
                PendingIntent.getBroadcast(
                    context, rc, dailyIntent,
                    PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
                )?.let {
                    alarmManager.cancel(it)
                    it.cancel()
                }
            } catch (e: Exception) {
                Log.e(TAG, "Gagal cancel daily alarm rc=$rc", e)
            }
        }
    }

    @SuppressLint("ScheduleExactAlarm")
    fun scheduleUnmuteRetry(context: Context, triggerAtMs: Long, prayerId: Int, windowEndMs: Long) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val retryIntent = Intent(context, SilentModeReceiver::class.java).apply {
            action = "ACTION_UNMUTE"
            putExtra(DndController.EXTRA_PRAYER_ID, prayerId)
            putExtra(DndController.EXTRA_WINDOW_END_MS, windowEndMs)
            putExtra(DndController.EXTRA_IS_TEST, false)
        }
        val pi = PendingIntent.getBroadcast(
            context, RC_UNMUTE_RETRY, retryIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                alarmManager.setAlarmClock(AlarmManager.AlarmClockInfo(triggerAtMs, pi), pi)
            } else {
                alarmManager.setExact(AlarmManager.RTC_WAKEUP, triggerAtMs, pi)
            }
            AdzanLogger.logScheduled(context, prayerId, triggerAtMs, "UNMUTE_RETRY")
        } catch (e: SecurityException) {
            try {
                alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pi)
                AdzanLogger.logScheduled(context, prayerId, triggerAtMs, "UNMUTE_RETRY_EXACT")
            } catch (e2: Exception) {
                Log.e(TAG, "Gagal menjadwalkan UNMUTE_RETRY", e2)
                AdzanLogger.log(context, AdzanLogger.Event.ADZAN_ERROR, "Gagal jadwalkan UNMUTE_RETRY: ${e2.message}")
            }
        }
    }

    fun cancelUnmuteRetry(context: Context) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val retryIntent = Intent(context, SilentModeReceiver::class.java).apply { action = "ACTION_UNMUTE" }
        try {
            PendingIntent.getBroadcast(
                context, RC_UNMUTE_RETRY, retryIntent,
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
            )?.let {
                alarmManager.cancel(it)
                it.cancel()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Gagal cancel UNMUTE_RETRY", e)
        }
    }

    // ========================================================================
    // PRAYER SCHEDULING
    // ========================================================================

    fun scheduleAllPrayers(context: Context, forceReschedule: Boolean = false) {
        val settings = SettingsManager(context)
        val latString = settings.latitude
        val lonString = settings.longitude
        if (latString == null || lonString == null) return

        try {
            val lat = latString.toDouble()
            val lon = lonString.toDouble()
            val today = LocalDate.now()
            val yesterday = today.minusDays(1)
            val tomorrow = today.plusDays(1)

            val yesterdayPT = try {
                IslamicAppUtils.calculatePrayerTimes(lat, lon, settings.calculationMethod, yesterday)
            } catch (_: Exception) { null }
            val todayPT = IslamicAppUtils.calculatePrayerTimes(lat, lon, settings.calculationMethod, today)
            val tomorrowPT = IslamicAppUtils.calculatePrayerTimes(lat, lon, settings.calculationMethod, tomorrow)
            val now = System.currentTimeMillis()
            val silentConfig = buildSilentConfig(settings)

            val threeDayDays = listOfNotNull(
                yesterdayPT?.toDayPrayerTimes(),
                todayPT.toDayPrayerTimes(),
                tomorrowPT.toDayPrayerTimes()
            )
            val threeDayWindows = SilentWindowCalculator.buildWindows(threeDayDays, silentConfig, ZoneId.systemDefault())

            val roundedLat = String.format(Locale.US, "%.3f", lat)
            val roundedLon = String.format(Locale.US, "%.3f", lon)
            val fingerprint = buildString {
                append("$today|$roundedLat|$roundedLon|${settings.calculationMethod}|")
                append("${todayPT.fajr.time / 1000}|${todayPT.dhuhr.time / 1000}|")
                append("${todayPT.asr.time / 1000}|${todayPT.maghrib.time / 1000}|${todayPT.isha.time / 1000}|")
                append("silent=${settings.isAutoSilentEnabled}|")
                append("${settings.fajrBefore},${settings.fajrAfter}|")
                append("${settings.dhuhrBefore},${settings.dhuhrAfter}|")
                append("${settings.fridayBefore},${settings.fridayAfter}|")
                append("${settings.asrBefore},${settings.asrAfter}|")
                append("${settings.maghribBefore},${settings.maghribAfter}|")
                append("${settings.ishaBefore},${settings.ishaAfter}")
            }

            val prefs = context.getSharedPreferences("IslamicWidgetPrefs", Context.MODE_PRIVATE)
            val lastFingerprint = prefs.getString("LAST_SCHEDULE_FINGERPRINT", null)
            val lastScheduleTime = prefs.getLong("LAST_SCHEDULE_TIME", 0L)
            val timeSinceLastSchedule = now - lastScheduleTime

            if (!forceReschedule && fingerprint == lastFingerprint) {
                if (!enforceSilentWindowWithWindows(context, threeDayWindows, settings, now)) {
                    return
                }
                Log.d(TAG, "Missed alarm terdeteksi via enforce, force reschedule")
            }

            if (!forceReschedule && timeSinceLastSchedule < 60_000L && lastFingerprint != null) {
                if (!enforceSilentWindowWithWindows(context, threeDayWindows, settings, now)) {
                    return
                }
                Log.d(TAG, "Missed alarm terdeteksi (rate-limited), force reschedule")
            }

            val prayerPairs = listOf(
                Triple(todayPT.fajr, tomorrowPT.fajr, 1),
                Triple(todayPT.dhuhr, tomorrowPT.dhuhr, 2),
                Triple(todayPT.asr, tomorrowPT.asr, 3),
                Triple(todayPT.maghrib, tomorrowPT.maghrib, 4),
                Triple(todayPT.isha, tomorrowPT.isha, 5),
            )

            val diagFmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
            val prayerNames = arrayOf("Subuh", "Dzuhur", "Ashar", "Maghrib", "Isya")
            val diagSb = StringBuilder("scheduleAllPrayers [$today] loc=($lat,$lon) method=${settings.calculationMethod} silent=${settings.isAutoSilentEnabled}\n")
            for ((i, pair) in prayerPairs.withIndex()) {
                diagSb.append("  ${prayerNames[i]}: ${diagFmt.format(pair.first)} (epoch=${pair.first.time})\n")
            }
            AdzanLogger.log(context, AdzanLogger.Event.ALARM_SCHEDULED, diagSb.toString().trim())

            val adzanGracePeriod = 120_000L
            for ((todayTime, tomorrowTime, id) in prayerPairs) {
                cancelExistingAlarms(context, id)

                val adzanTarget = if (now <= todayTime.time + adzanGracePeriod) todayTime else tomorrowTime
                scheduleAdzanAndWakeUp(context, adzanTarget, id, settings, now)

                if (settings.isAutoSilentEnabled) {
                    val silentWindow = threeDayWindows
                        .filter { it.prayerId == id && now < it.unmuteTimeMs }
                        .minByOrNull { it.unmuteTimeMs }
                    if (silentWindow != null) {
                        scheduleSilentWindowAlarms(context, silentWindow, now)
                    }
                }
            }

            if (forceReschedule || !settings.isAutoSilentEnabled) {
                cancelUnmuteRetry(context)
            }

            prefs.edit()
                .putString("LAST_SCHEDULE_FINGERPRINT", fingerprint)
                .putLong("LAST_SCHEDULE_TIME", now)
                .apply()

            val isTestMode = prefs.getBoolean("IS_TEST_MODE_ACTIVE", false)
            val activeWindow = SilentWindowCalculator.findActiveWindow(now, threeDayWindows)
            DndController.reconcile(
                context = context,
                activeWindowKey = activeWindow?.key,
                autoSilentEnabled = settings.isAutoSilentEnabled,
                isTestMode = isTestMode,
                isAdzanPlaying = settings.isAdzanPlaying,
                nowMs = now
            )
        } catch (e: Exception) {
            Log.e(TAG, "Error menjadwalkan sholat", e)
            AdzanLogger.log(context, AdzanLogger.Event.ADZAN_ERROR, "Error scheduleAllPrayers: ${e.message}")
        }
    }

    /**
     * Lightweight check: mengevaluasi silent window 3 hari dan menyinkronkan state DND secara sinkron.
     *
     * @return true jika missed mute terdeteksi dan baru saja diaktifkan → pemanggil dapat reschedule penuh.
     */
    fun checkAndEnforceSilentWindow(
        context: Context,
        prayerTimes: IAstroPrayerTimes,
        settings: SettingsManager,
        now: Long
    ): Boolean {
        val windows = buildThreeDayWindows(context, settings).ifEmpty {
            SilentWindowCalculator.buildWindows(listOf(prayerTimes.toDayPrayerTimes()), buildSilentConfig(settings), ZoneId.systemDefault())
        }
        return enforceSilentWindowWithWindows(context, windows, settings, now)
    }

    private fun enforceSilentWindowWithWindows(
        context: Context,
        windows: List<PrayerWindow>,
        settings: SettingsManager,
        now: Long
    ): Boolean {
        val prefs = context.getSharedPreferences("IslamicWidgetPrefs", Context.MODE_PRIVATE)
        val isTestMode = prefs.getBoolean("IS_TEST_MODE_ACTIVE", false)
        val activeWindow = SilentWindowCalculator.findActiveWindow(now, windows)

        val result = DndController.reconcile(
            context = context,
            activeWindowKey = activeWindow?.key,
            autoSilentEnabled = settings.isAutoSilentEnabled,
            isTestMode = isTestMode,
            isAdzanPlaying = settings.isAdzanPlaying,
            nowMs = now
        )
        return activeWindow != null && settings.isAutoSilentEnabled && !isTestMode && result?.outcome == MuteOutcome.MUTED
    }

    // ========================================================================
    // PRIVATE HELPERS
    // ========================================================================

    private fun IAstroPrayerTimes.toDayPrayerTimes(): DayPrayerTimes {
        return DayPrayerTimes(
            fajrMs = fajr.time,
            dhuhrMs = dhuhr.time,
            asrMs = asr.time,
            maghribMs = maghrib.time,
            ishaMs = isha.time
        )
    }

    fun getBeforeMillis(settings: SettingsManager, requestCodeId: Int, prayerTime: Date): Long {
        val isFriday = Instant.ofEpochMilli(prayerTime.time).atZone(ZoneId.systemDefault()).dayOfWeek == java.time.DayOfWeek.FRIDAY
        return when (requestCodeId) {
            1 -> settings.fajrBefore
            2 -> if (isFriday) settings.fridayBefore else settings.dhuhrBefore
            3 -> settings.asrBefore
            4 -> settings.maghribBefore
            5 -> settings.ishaBefore
            else -> 0
        } * 60 * 1000L
    }

    private fun cancelExistingAlarms(context: Context, requestCodeId: Int) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager

        val rcMute = 10000 + requestCodeId
        val rcUnmute = 20000 + requestCodeId
        val rcAdzan = 30000 + requestCodeId
        val rcWakeUp = 40000 + requestCodeId

        val muteIntent = Intent(context, SilentModeReceiver::class.java).apply { action = "ACTION_MUTE" }
        val unmuteIntent = Intent(context, SilentModeReceiver::class.java).apply { action = "ACTION_UNMUTE" }
        val adzanIntent = Intent(context, SilentModeReceiver::class.java).apply { action = "ACTION_PLAY_ADZAN" }
        val wakeUpIntent = Intent(context, SilentModeReceiver::class.java).apply { action = "ACTION_WAKE_UP" }

        try {
            PendingIntent.getBroadcast(context, rcMute, muteIntent, PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE)?.let {
                alarmManager.cancel(it); it.cancel()
            }
            PendingIntent.getBroadcast(context, rcUnmute, unmuteIntent, PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE)?.let {
                alarmManager.cancel(it); it.cancel()
            }
            PendingIntent.getBroadcast(context, rcAdzan, adzanIntent, PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE)?.let {
                alarmManager.cancel(it); it.cancel()
            }
            PendingIntent.getBroadcast(context, rcWakeUp, wakeUpIntent, PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE)?.let {
                alarmManager.cancel(it); it.cancel()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error membatalkan alarm", e)
            AdzanLogger.log(context, AdzanLogger.Event.ADZAN_ERROR, "Error cancelExistingAlarms id=$requestCodeId: ${e.message}")
        }
    }

    @SuppressLint("ScheduleExactAlarm")
    fun scheduleSilentMode(context: Context, prayerTime: Date, requestCodeId: Int, settings: SettingsManager) {
        val now = System.currentTimeMillis()
        scheduleAdzanAndWakeUp(context, prayerTime, requestCodeId, settings, now)
        if (!settings.isAutoSilentEnabled) return

        val dayTimes = DayPrayerTimes(
            fajrMs = if (requestCodeId == 1) prayerTime.time else 0L,
            dhuhrMs = if (requestCodeId == 2) prayerTime.time else 0L,
            asrMs = if (requestCodeId == 3) prayerTime.time else 0L,
            maghribMs = if (requestCodeId == 4) prayerTime.time else 0L,
            ishaMs = if (requestCodeId == 5) prayerTime.time else 0L
        )
        val window = SilentWindowCalculator.buildWindows(listOf(dayTimes), buildSilentConfig(settings), ZoneId.systemDefault())
            .firstOrNull { it.prayerId == requestCodeId } ?: return
        if (now > window.unmuteTimeMs) return
        scheduleSilentWindowAlarms(context, window, now)
    }

    @SuppressLint("ScheduleExactAlarm")
    private fun scheduleAdzanAndWakeUp(
        context: Context,
        prayerTime: Date,
        requestCodeId: Int,
        settings: SettingsManager,
        now: Long
    ) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val isFriday = Instant.ofEpochMilli(prayerTime.time).atZone(ZoneId.systemDefault()).dayOfWeek == java.time.DayOfWeek.FRIDAY
        val isJumat = isFriday && requestCodeId == 2

        val rcAdzan = 30000 + requestCodeId
        val rcWakeUp = 40000 + requestCodeId
        val adzanGracePeriod = 120_000L

        if (settings.isAdzanEnabledForPrayer(requestCodeId) && now <= prayerTime.time + adzanGracePeriod && !isJumat && !settings.isAdzanPlaying) {
            val adzanIntent = Intent(context, SilentModeReceiver::class.java).apply {
                action = "ACTION_PLAY_ADZAN"
                putExtra("IS_SUBUH", requestCodeId == 1)
                putExtra("PRAYER_ID", requestCodeId)
                putExtra("PRAYER_TIME_MILLIS", prayerTime.time)
            }
            val adzanPendingIntent = PendingIntent.getBroadcast(
                context, rcAdzan, adzanIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                    alarmManager.setAlarmClock(AlarmManager.AlarmClockInfo(prayerTime.time, adzanPendingIntent), adzanPendingIntent)
                } else {
                    alarmManager.setExact(AlarmManager.RTC_WAKEUP, prayerTime.time, adzanPendingIntent)
                }
                AdzanLogger.logScheduled(context, requestCodeId, prayerTime.time, "ADZAN")
            } catch (e: SecurityException) {
                Log.e(TAG, "Gagal menjadwalkan alarm adzan", e)
                AdzanLogger.log(context, AdzanLogger.Event.ADZAN_ERROR, "SecurityException saat menjadwalkan adzan ID=$requestCodeId: ${e.message}")
            }

            val wakeUpTimeMillis = prayerTime.time - 5_000L
            if (now < wakeUpTimeMillis) {
                try {
                    val wakeUpIntent = Intent(context, SilentModeReceiver::class.java).apply {
                        action = "ACTION_WAKE_UP"
                        putExtra("PRAYER_ID", requestCodeId)
                    }
                    val wakeUpPendingIntent = PendingIntent.getBroadcast(
                        context, rcWakeUp, wakeUpIntent,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                    )
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                        alarmManager.setAlarmClock(AlarmManager.AlarmClockInfo(wakeUpTimeMillis, wakeUpPendingIntent), wakeUpPendingIntent)
                    } else {
                        alarmManager.setExact(AlarmManager.RTC_WAKEUP, wakeUpTimeMillis, wakeUpPendingIntent)
                    }
                    AdzanLogger.logScheduled(context, requestCodeId, wakeUpTimeMillis, "WAKE_UP")
                } catch (e: SecurityException) {
                    Log.e(TAG, "Gagal menjadwalkan wake-up alarm", e)
                    AdzanLogger.log(context, AdzanLogger.Event.ADZAN_ERROR, "SecurityException wake-up ID=$requestCodeId: ${e.message}")
                }
            }
        }
    }

    @SuppressLint("ScheduleExactAlarm")
    private fun scheduleSilentWindowAlarms(context: Context, window: PrayerWindow, now: Long) {
        if (window.muteTimeMs >= window.unmuteTimeMs || now >= window.unmuteTimeMs) return
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val rcMute = 10000 + window.prayerId
        val rcUnmute = 20000 + window.prayerId

        val muteIntent = Intent(context, SilentModeReceiver::class.java).apply {
            action = "ACTION_MUTE"
            putExtra(DndController.EXTRA_PRAYER_ID, window.prayerId)
            putExtra(DndController.EXTRA_WINDOW_START_MS, window.muteTimeMs)
            putExtra(DndController.EXTRA_WINDOW_END_MS, window.unmuteTimeMs)
            putExtra(DndController.EXTRA_IS_TEST, false)
        }
        val mutePendingIntent = PendingIntent.getBroadcast(
            context, rcMute, muteIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val unmuteIntent = Intent(context, SilentModeReceiver::class.java).apply {
            action = "ACTION_UNMUTE"
            putExtra(DndController.EXTRA_PRAYER_ID, window.prayerId)
            putExtra(DndController.EXTRA_WINDOW_START_MS, window.muteTimeMs)
            putExtra(DndController.EXTRA_WINDOW_END_MS, window.unmuteTimeMs)
            putExtra(DndController.EXTRA_IS_TEST, false)
        }
        val unmutePendingIntent = PendingIntent.getBroadcast(
            context, rcUnmute, unmuteIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        try {
            if (now <= window.muteTimeMs) {
                alarmManager.setAlarmClock(AlarmManager.AlarmClockInfo(window.muteTimeMs, mutePendingIntent), mutePendingIntent)
                AdzanLogger.logScheduled(context, window.prayerId, window.muteTimeMs, "MUTE")
            } else {
                alarmManager.cancel(mutePendingIntent)
                mutePendingIntent.cancel()
            }

            if (now < window.unmuteTimeMs) {
                alarmManager.setAlarmClock(AlarmManager.AlarmClockInfo(window.unmuteTimeMs, unmutePendingIntent), unmutePendingIntent)
                AdzanLogger.logScheduled(context, window.prayerId, window.unmuteTimeMs, "UNMUTE")
            } else {
                alarmManager.cancel(unmutePendingIntent)
                unmutePendingIntent.cancel()
            }
        } catch (e: SecurityException) {
            Log.e(TAG, "SecurityException menjadwalkan silent mode", e)
            AdzanLogger.log(context, AdzanLogger.Event.ADZAN_ERROR, "SecurityException silent mode ID=${window.prayerId}: ${e.message}")
        }
    }
}
