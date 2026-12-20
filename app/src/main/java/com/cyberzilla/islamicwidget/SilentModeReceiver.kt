package com.cyberzilla.islamicwidget

import android.appwidget.AppWidgetManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import android.util.Log

class SilentModeReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "SilentModeReceiver"
    }

    override fun onReceive(context: Context, intent: Intent) {
        val prefs = context.getSharedPreferences("IslamicWidgetPrefs", Context.MODE_PRIVATE)

        when (intent.action) {
            "ACTION_PLAY_ADZAN" -> {
                val settings = SettingsManager(context)
                val prayerIdForLog = intent.getIntExtra("PRAYER_ID", 0)
                val isTest = intent.getBooleanExtra(DndController.EXTRA_IS_TEST, false)

                if (!settings.isAdzanEnabledForPrayer(prayerIdForLog) && !(isTest && prayerIdForLog == 99)) {
                    AdzanLogger.log(context, AdzanLogger.Event.ADZAN_SKIPPED,
                        "Adzan untuk prayer ID=$prayerIdForLog diabaikan: adzan tidak aktif untuk sholat ini")
                    return
                }

                if (settings.isAdzanPlaying) {
                    AdzanLogger.log(context, AdzanLogger.Event.ADZAN_SKIPPED,
                        "Adzan untuk prayer ID=$prayerIdForLog diabaikan karena adzan lain masih bermain")
                    return
                }

                prefs.edit().putBoolean("PENDING_UNMUTE", false).commit()
                AdzanLogger.logAdzanFired(context, prayerIdForLog)

                val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
                val bridgeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "IslamicWidget:BridgeLock").apply {
                    setReferenceCounted(false)
                }
                bridgeLock.acquire(15 * 1000L)

                val serviceIntent = Intent(context, AdzanService::class.java).apply {
                    putExtra("IS_SUBUH", intent.getBooleanExtra("IS_SUBUH", false))
                    putExtra("PRAYER_ID", prayerIdForLog)
                    putExtra("PRAYER_TIME_MILLIS", intent.getLongExtra("PRAYER_TIME_MILLIS", 0L))
                }
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        context.startForegroundService(serviceIntent)
                    } else {
                        context.startService(serviceIntent)
                    }
                } catch (e: Exception) {
                    if (bridgeLock.isHeld) bridgeLock.release()
                    Log.e(TAG, context.getString(R.string.log_error_play_adzan, e.message))
                    AdzanLogger.log(context, AdzanLogger.Event.ADZAN_ERROR, "Gagal start AdzanService: ${e.message}")
                }
            }

            "ACTION_WAKE_UP" -> {
                val prayerIdForLog = intent.getIntExtra("PRAYER_ID", 0)
                val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager

                AdzanLogger.log(context, AdzanLogger.Event.DEVICE_WAKEUP,
                    "Pre-adzan wake-up untuk ${AdzanLogger.getPrayerName(prayerIdForLog)}, isInteractive=${pm.isInteractive}")

                // Always keep CPU awake across the T-5s..T=0s window, even if the screen was on
                // and the user locks it before ACTION_PLAY_ADZAN fires.
                try {
                    val cpuLock = pm.newWakeLock(
                        PowerManager.PARTIAL_WAKE_LOCK,
                        "IslamicWidget:PreAdzanCpuWake"
                    ).apply { setReferenceCounted(false) }
                    cpuLock.acquire(30_000L)
                } catch (e: Exception) {
                    Log.e(TAG, "Gagal acquire PreAdzanCpuWake", e)
                    AdzanLogger.log(context, AdzanLogger.Event.SCREEN_WAKE, "Gagal acquire PreAdzanCpuWake: ${e.message}")
                }

                if (!pm.isInteractive) {
                    try {
                        @Suppress("DEPRECATION")
                        val screenLock = pm.newWakeLock(
                            PowerManager.SCREEN_BRIGHT_WAKE_LOCK or
                                PowerManager.ACQUIRE_CAUSES_WAKEUP,
                            "IslamicWidget:PreAdzanScreenWake"
                        ).apply { setReferenceCounted(false) }
                        screenLock.acquire(10_000L)
                    } catch (e: Exception) {
                        Log.e(TAG, "Gagal acquire PreAdzanScreenWake", e)
                        AdzanLogger.log(context, AdzanLogger.Event.SCREEN_WAKE, "Gagal acquire PreAdzanScreenWake: ${e.message}")
                    }
                }
            }

            "ACTION_STOP_ADZAN_BROADCAST" -> {
                val settings = SettingsManager(context)
                settings.isAdzanPlaying = false
                forceUpdateAllWidgets(context)

                val fadeOutIntent = Intent(context, AdzanService::class.java).apply {
                    action = "ACTION_FADE_OUT"
                    putExtra("INTERRUPT_SOURCE", "internal")
                }
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        context.startForegroundService(fadeOutIntent)
                    } else {
                        context.startService(fadeOutIntent)
                    }
                } catch (e: Exception) {
                    context.stopService(Intent(context, AdzanService::class.java))
                }
            }

            "ACTION_UPDATE_WIDGETS_BROADCAST" -> {
                forceUpdateAllWidgets(context)
            }

            "ACTION_MUTE" -> {
                val settings = SettingsManager(context)
                val isTest = intent.getBooleanExtra(DndController.EXTRA_IS_TEST, false)
                val prayerId = intent.getIntExtra(DndController.EXTRA_PRAYER_ID, 0)
                val windowStartMs = intent.getLongExtra(DndController.EXTRA_WINDOW_START_MS, 0L)
                val windowEndMs = intent.getLongExtra(DndController.EXTRA_WINDOW_END_MS, 0L)
                val now = System.currentTimeMillis()

                if (!settings.isAutoSilentEnabled && !isTest) {
                    Log.d(TAG, "ACTION_MUTE diabaikan: isAutoSilentEnabled=false (stale alarm)")
                    AdzanLogger.log(context, AdzanLogger.Event.MUTE_SKIPPED,
                        "ACTION_MUTE diabaikan karena Auto Silent dimatikan (prayerId=$prayerId)")
                    return
                }

                val windowKey: String
                if (windowStartMs > 0L && windowEndMs > 0L) {
                    if (!SilentWindowCalculator.isMuteAllowed(now, windowStartMs, windowEndMs)) {
                        AdzanLogger.log(context, AdzanLogger.Event.MUTE_SKIPPED,
                            "ACTION_MUTE di luar batas window prayerId=$prayerId isTest=$isTest now=$now start=$windowStartMs end=$windowEndMs")
                        return
                    }
                    windowKey = if (isTest) "TEST:$windowStartMs:$windowEndMs" else "$prayerId:$windowStartMs:$windowEndMs"
                } else if (isTest) {
                    windowKey = "TEST:manual:$now"
                } else {
                    val activeWindow = SilentWindowCalculator.findActiveWindow(now, PrayerScheduler.buildThreeDayWindows(context, settings))
                    if (activeWindow == null) {
                        AdzanLogger.log(context, AdzanLogger.Event.MUTE_SKIPPED,
                            "ACTION_MUTE legacy tanpa extras di luar silent window now=$now")
                        return
                    }
                    windowKey = activeWindow.key
                }

                Log.d(TAG, "ACTION_MUTE: Mengeksekusi Silent Mode ($windowKey)")
                AdzanLogger.log(context, AdzanLogger.Event.MUTE_EXECUTED,
                    "ACTION_MUTE diterima (windowKey=$windowKey isTest=$isTest)")
                DndController.mute(context, windowKey, now)
            }

            "ACTION_UNMUTE" -> {
                val settings = SettingsManager(context)
                val force = intent.getBooleanExtra(DndController.EXTRA_FORCE_UNMUTE, false)
                val isTest = intent.getBooleanExtra(DndController.EXTRA_IS_TEST, false)
                val prayerId = intent.getIntExtra(DndController.EXTRA_PRAYER_ID, 0)
                val windowEndMs = intent.getLongExtra(DndController.EXTRA_WINDOW_END_MS, 0L)
                val now = System.currentTimeMillis()

                Log.d(TAG, "ACTION_UNMUTE diterima (prayerId=$prayerId force=$force isTest=$isTest)")

                if (settings.isAdzanPlaying && !force) {
                    Log.w(TAG, "Adzan masih bermain! Menahan unmute sampai Adzan selesai.")
                    AdzanLogger.log(context, AdzanLogger.Event.UNMUTE_DEFERRED,
                        "Unmute ditahan karena adzan masih bermain (prayerId=$prayerId)")
                    prefs.edit().putBoolean("PENDING_UNMUTE", true).commit()
                    return
                }

                if (!force && !isTest) {
                    val windows = PrayerScheduler.buildThreeDayWindows(context, settings)
                    when (val decision = SilentWindowCalculator.evaluateUnmute(now, windows, windowEndMs)) {
                        is UnmuteDecision.RetryAt -> {
                            PrayerScheduler.scheduleUnmuteRetry(context, decision.triggerAtMs, prayerId, decision.triggerAtMs - 1_000L)
                            AdzanLogger.log(context, AdzanLogger.Event.UNMUTE_DEFERRED,
                                "Unmute ditunda (${decision.reason}), retry dijadwalkan pada ${decision.triggerAtMs}")
                            return
                        }
                        UnmuteDecision.Proceed -> Unit
                    }
                }

                val reason = when {
                    force -> "forced"
                    isTest -> "test_end"
                    else -> "alarm"
                }
                DndController.unmute(context, reason = reason, force = force)
            }
        }
    }

    private fun forceUpdateAllWidgets(context: Context) {
        val appWidgetManager = AppWidgetManager.getInstance(context)

        val islamicWidget = ComponentName(context, IslamicWidgetProvider::class.java)
        val islamicIds = appWidgetManager.getAppWidgetIds(islamicWidget)
        if (islamicIds.isNotEmpty()) {
            val updateIslamic = Intent(context, IslamicWidgetProvider::class.java).apply {
                action = AppWidgetManager.ACTION_APPWIDGET_UPDATE
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, islamicIds)
            }
            context.sendBroadcast(updateIslamic)
        }

        val quotesWidget = ComponentName(context, QuoteWidgetProvider::class.java)
        val quotesIds = appWidgetManager.getAppWidgetIds(quotesWidget)
        if (quotesIds.isNotEmpty()) {
            val updateQuotes = Intent(context, QuoteWidgetProvider::class.java).apply {
                action = AppWidgetManager.ACTION_APPWIDGET_UPDATE
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, quotesIds)
            }
            context.sendBroadcast(updateQuotes)
        }
    }
}
