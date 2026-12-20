package com.cyberzilla.islamicwidget

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.util.Log

class SettingsManager(private val context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("IslamicWidgetPrefs", Context.MODE_PRIVATE)

    var languageCode: String
        get() = prefs.getString("languageCode", "en") ?: "en"
        set(value) = prefs.edit().putString("languageCode", value).apply()

    var appTheme: String
        get() = prefs.getString("appTheme", "SYSTEM") ?: "SYSTEM"
        set(value) = prefs.edit().putString("appTheme", value).apply()

    var calculationMethod: String
        get() = prefs.getString("calculationMethod", "MUSLIM_WORLD_LEAGUE") ?: "MUSLIM_WORLD_LEAGUE"
        set(value) = prefs.edit().putString("calculationMethod", value).apply()

    var previewScale: Int
        get() = prefs.getInt("previewScale", 85)
        set(value) = prefs.edit().putInt("previewScale", value).apply()

    var latitude: String?
        get() = prefs.getString("latitude", null)
        set(value) = prefs.edit().putString("latitude", value).apply()

    var longitude: String?
        get() = prefs.getString("longitude", null)
        set(value) = prefs.edit().putString("longitude", value).apply()

    var locationName: String
        get() = prefs.getString("locationName", context.getString(R.string.default_location)) ?: context.getString(R.string.default_location)
        set(value) = prefs.edit().putString("locationName", value).apply()

    var showClock: Boolean
        get() = prefs.getBoolean("showClock", true)
        set(value) = prefs.edit().putBoolean("showClock", value).apply()

    var showDate: Boolean
        get() = prefs.getBoolean("showDate", true)
        set(value) = prefs.edit().putBoolean("showDate", value).apply()

    var showPrayer: Boolean
        get() = prefs.getBoolean("showPrayer", true)
        set(value) = prefs.edit().putBoolean("showPrayer", value).apply()

    var showAdditional: Boolean
        get() = prefs.getBoolean("showAdditional", true)
        set(value) = prefs.edit().putBoolean("showAdditional", value).apply()

    var fontSizeClock: Int
        get() = prefs.getInt("fontSizeClock", 35)
        set(value) = prefs.edit().putInt("fontSizeClock", value).apply()

    var fontSizeDate: Int
        get() = prefs.getInt("fontSizeDate", 19)
        set(value) = prefs.edit().putInt("fontSizeDate", value).apply()

    var fontSizePrayer: Int
        get() = prefs.getInt("fontSizePrayer", 16)
        set(value) = prefs.edit().putInt("fontSizePrayer", value).apply()

    var fontSizeAdditional: Int
        get() = prefs.getInt("fontSizeAdditional", 15)
        set(value) = prefs.edit().putInt("fontSizeAdditional", value).apply()

    var widgetBgRadius: Int
        get() = prefs.getInt("widgetBgRadius", 16)
        set(value) = prefs.edit().putInt("widgetBgRadius", value).apply()

    var hijriOffset: Int
        get() = prefs.getInt("hijriOffset", 0)
        set(value) = prefs.edit().putInt("hijriOffset", value).apply()

    var isAutoHijriOffset: Boolean
        get() = prefs.getBoolean("isAutoHijriOffset", true)
        set(value) = prefs.edit().putBoolean("isAutoHijriOffset", value).apply()

    var hilalCriteria: String
        get() = prefs.getString("hilalCriteria", "NEO_MABIMS") ?: "NEO_MABIMS"
        set(value) = prefs.edit().putString("hilalCriteria", value).apply()

    var widgetTextColor: String
        get() = prefs.getString("widgetTextColor", "#FFFFFF") ?: "#FFFFFF"
        set(value) = prefs.edit().putString("widgetTextColor", value).apply()

    var widgetBgColor: String
        get() = prefs.getString("widgetBgColor", "#00000000") ?: "#00000000"
        set(value) = prefs.edit().putString("widgetBgColor", value).apply()

    var isDayStartAtMaghrib: Boolean
        get() = prefs.getBoolean("isDayStartAtMaghrib", true)
        set(value) = prefs.edit().putBoolean("isDayStartAtMaghrib", value).apply()

    var dateFormat: String
        get() = prefs.getString("dateFormat", "en-US{EEEE, dd MMMM yyyy}") ?: "en-US{EEEE, dd MMMM yyyy}"
        set(value) = prefs.edit().putString("dateFormat", value).apply()

    var hijriFormat: String
        get() = prefs.getString("hijriFormat", "en-US{dd MMMM yyyy} H") ?: "en-US{dd MMMM yyyy} H"
        set(value) = prefs.edit().putString("hijriFormat", value).apply()

    var isAutoSilentEnabled: Boolean
        get() = prefs.getBoolean("isAutoSilentEnabled", false)
        set(value) = prefs.edit().putBoolean("isAutoSilentEnabled", value).apply()

    var fajrBefore: Int get() = prefs.getInt("fajrBefore", 0); set(value) = prefs.edit().putInt("fajrBefore", value).apply()
    var fajrAfter: Int get() = prefs.getInt("fajrAfter", 45); set(value) = prefs.edit().putInt("fajrAfter", value).apply()
    var dhuhrBefore: Int get() = prefs.getInt("dhuhrBefore", 0); set(value) = prefs.edit().putInt("dhuhrBefore", value).apply()
    var dhuhrAfter: Int get() = prefs.getInt("dhuhrAfter", 35); set(value) = prefs.edit().putInt("dhuhrAfter", value).apply()
    var fridayBefore: Int get() = prefs.getInt("fridayBefore", 10); set(value) = prefs.edit().putInt("fridayBefore", value).apply()
    var fridayAfter: Int get() = prefs.getInt("fridayAfter", 61); set(value) = prefs.edit().putInt("fridayAfter", value).apply()
    var asrBefore: Int get() = prefs.getInt("asrBefore", 5); set(value) = prefs.edit().putInt("asrBefore", value).apply()
    var asrAfter: Int get() = prefs.getInt("asrAfter", 35); set(value) = prefs.edit().putInt("asrAfter", value).apply()
    var maghribBefore: Int get() = prefs.getInt("maghribBefore", 5); set(value) = prefs.edit().putInt("maghribBefore", value).apply()
    var maghribAfter: Int get() = prefs.getInt("maghribAfter", 35); set(value) = prefs.edit().putInt("maghribAfter", value).apply()
    var ishaBefore: Int get() = prefs.getInt("ishaBefore", 0); set(value) = prefs.edit().putInt("ishaBefore", value).apply()
    var ishaAfter: Int get() = prefs.getInt("ishaAfter", 55); set(value) = prefs.edit().putInt("ishaAfter", value).apply()

    var isAdzanAudioEnabled: Boolean
        get() = prefs.getBoolean("isAdzanAudioEnabled", false)
        set(value) = prefs.edit().putBoolean("isAdzanAudioEnabled", value).apply()

    // Per-prayer adzan enable/disable (default: semua aktif)
    var isAdzanFajrEnabled: Boolean
        get() = prefs.getBoolean("isAdzanFajrEnabled", true)
        set(value) = prefs.edit().putBoolean("isAdzanFajrEnabled", value).apply()
    var isAdzanDhuhrEnabled: Boolean
        get() = prefs.getBoolean("isAdzanDhuhrEnabled", true)
        set(value) = prefs.edit().putBoolean("isAdzanDhuhrEnabled", value).apply()
    var isAdzanAsrEnabled: Boolean
        get() = prefs.getBoolean("isAdzanAsrEnabled", true)
        set(value) = prefs.edit().putBoolean("isAdzanAsrEnabled", value).apply()
    var isAdzanMaghribEnabled: Boolean
        get() = prefs.getBoolean("isAdzanMaghribEnabled", true)
        set(value) = prefs.edit().putBoolean("isAdzanMaghribEnabled", value).apply()
    var isAdzanIshaEnabled: Boolean
        get() = prefs.getBoolean("isAdzanIshaEnabled", true)
        set(value) = prefs.edit().putBoolean("isAdzanIshaEnabled", value).apply()

    /** Cek apakah adzan aktif untuk prayer ID tertentu (1=Fajr, 2=Dhuhr, ..., 5=Isha) */
    fun isAdzanEnabledForPrayer(prayerId: Int): Boolean {
        if (!isAdzanAudioEnabled) return false
        return when (prayerId) {
            1 -> isAdzanFajrEnabled
            2 -> isAdzanDhuhrEnabled
            3 -> isAdzanAsrEnabled
            4 -> isAdzanMaghribEnabled
            5 -> isAdzanIshaEnabled
            else -> false
        }
    }

    var adzanVolume: Int
        get() = prefs.getInt("adzanVolume", 80)
        set(value) = prefs.edit().putInt("adzanVolume", value).apply()

    var customAdzanRegularUri: String?
        get() = prefs.getString("customAdzanRegularUri", null)
        set(value) = prefs.edit().putString("customAdzanRegularUri", value).apply()

    var customAdzanSubuhUri: String?
        get() = prefs.getString("customAdzanSubuhUri", null)
        set(value) = prefs.edit().putString("customAdzanSubuhUri", value).apply()

    var isAdzanPlaying: Boolean
        get() {
            val playing = prefs.getBoolean("isAdzanPlaying", false)
            if (playing) {
                val startTime = prefs.getLong("adzanPlayStartTime", 0L)
                if (startTime > 0 && System.currentTimeMillis() - startTime > 6 * 60 * 1000L) {
                    prefs.edit().putBoolean("isAdzanPlaying", false).putLong("adzanPlayStartTime", 0L).commit()
                    return false
                }
            }
            return playing
        }
        set(value) {
            prefs.edit().putBoolean("isAdzanPlaying", value)
                .putLong("adzanPlayStartTime", if (value) System.currentTimeMillis() else 0L)
                .commit()
        }

    var adzanOriginalVolumeBackup: Int
        get() = prefs.getInt("adzanOriginalVolumeBackup", -1)
        set(value) = prefs.edit().putInt("adzanOriginalVolumeBackup", value).apply()

    var quoteUpdateInterval: Int
        get() = prefs.getInt("quoteUpdateInterval", 3)
        set(value) = prefs.edit().putInt("quoteUpdateInterval", value).apply()

    var quoteFontSize: Int
        get() = prefs.getInt("quoteFontSize", 18)
        set(value) = prefs.edit().putInt("quoteFontSize", value).apply()

    var quoteDisplayedChild: Int
        get() = prefs.getInt("quoteDisplayedChild", 0)
        set(value) = prefs.edit().putInt("quoteDisplayedChild", value).apply()

    var quoteBgAlpha: Int
        get() = prefs.getInt("quoteBgAlpha", 24)
        set(value) = prefs.edit().putInt("quoteBgAlpha", value).apply()

    var latestVersionName: String
        get() = prefs.getString("latestVersionName", "1.0") ?: "1.0"
        set(value) = prefs.edit().putString("latestVersionName", value).apply()

    var apkDownloadUrl: String
        get() = prefs.getString("apkDownloadUrl", "") ?: ""
        set(value) = prefs.edit().putString("apkDownloadUrl", value).apply()


    fun restoreDefaults() {
        // Ensure any active DND rule/filter or fallback vibrate is released before clearing flags.
        DndController.unmute(context, reason = "restore_defaults", force = true)

        val currentLat = latitude
        val currentLon = longitude
        val currentLocName = locationName
        val currentZenRuleId = prefs.getString("ZEN_RULE_ID", null)
        val currentZenLegacyCleaned = prefs.getBoolean("ZEN_LEGACY_CLEANED", false)

        prefs.edit().clear().commit()

        val editor = prefs.edit()
            .putBoolean("IS_MUTED_BY_APP_DND", false)
            .putBoolean("IS_MUTED_BY_APP_RINGER", false)
            .putBoolean("PENDING_UNMUTE", false)
            .putBoolean("IS_TEST_MODE_ACTIVE", false)
            .putBoolean("isAdzanPlaying", false)
            .putBoolean("ZEN_LEGACY_CLEANED", currentZenLegacyCleaned)
            .remove("LAST_SCHEDULE_FINGERPRINT")
            .remove("LAST_MUTED_WINDOW_KEY")
        if (currentZenRuleId != null) {
            editor.putString("ZEN_RULE_ID", currentZenRuleId)
        }
        editor.commit()

        latitude = currentLat
        longitude = currentLon
        locationName = currentLocName

        cancelAllSilentAlarms()
    }

    /**
     * Membatalkan SEMUA alarm MUTE/UNMUTE/ADZAN/WAKE_UP/UNMUTE_RETRY yang ter-schedule di AlarmManager.
     */
    fun cancelAllSilentAlarms() {
        try {
            val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager

            for (id in 1..5) {
                val rcMute = 10000 + id
                val rcUnmute = 20000 + id
                val rcAdzan = 30000 + id
                val rcWakeUp = 40000 + id

                val muteIntent = Intent(context, SilentModeReceiver::class.java).apply { action = "ACTION_MUTE" }
                val unmuteIntent = Intent(context, SilentModeReceiver::class.java).apply { action = "ACTION_UNMUTE" }
                val adzanIntent = Intent(context, SilentModeReceiver::class.java).apply { action = "ACTION_PLAY_ADZAN" }
                val wakeUpIntent = Intent(context, SilentModeReceiver::class.java).apply { action = "ACTION_WAKE_UP" }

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
            }

            // Cancel retry unmute alarm
            val retryUnmuteIntent = Intent(context, SilentModeReceiver::class.java).apply { action = "ACTION_UNMUTE" }
            PendingIntent.getBroadcast(context, PrayerScheduler.RC_UNMUTE_RETRY, retryUnmuteIntent, PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE)?.let {
                alarmManager.cancel(it); it.cancel()
            }

            // Cancel juga alarm dari developer test mode (request codes 9901..9904)
            for (rc in 9901..9904) {
                val action = when (rc) {
                    9901 -> "ACTION_PLAY_ADZAN"
                    9902 -> "ACTION_MUTE"
                    9903 -> "ACTION_UNMUTE"
                    9904 -> "ACTION_WAKE_UP"
                    else -> continue
                }
                val intent = Intent(context, SilentModeReceiver::class.java).apply { this.action = action }
                PendingIntent.getBroadcast(context, rc, intent, PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE)?.let {
                    alarmManager.cancel(it); it.cancel()
                }
            }

            Log.d("SettingsManager", "Semua stale alarm berhasil di-cancel")
        } catch (e: Exception) {
            Log.e("SettingsManager", "Gagal cancel stale alarms", e)
            AdzanLogger.log(context, AdzanLogger.Event.ADZAN_ERROR, "Gagal cancelAllSilentAlarms: ${e.message}")
        }
    }

    fun saveAllSettings(
        previewScale: Int, calculationMethod: String,
        showClock: Boolean, showDate: Boolean, showPrayer: Boolean, showAdditional: Boolean,
        fontSizeClock: Int, fontSizeDate: Int, fontSizePrayer: Int, fontSizeAdditional: Int,
        widgetBgRadius: Int, hijriOffset: Int,
        isAutoHijriOffset: Boolean, hilalCriteria: String,
        widgetTextColor: String, widgetBgColor: String, isDayStartAtMaghrib: Boolean,
        dateFormat: String, hijriFormat: String,
        isAutoSilentEnabled: Boolean,
        fajrBefore: Int, fajrAfter: Int, dhuhrBefore: Int, dhuhrAfter: Int,
        fridayBefore: Int, fridayAfter: Int, asrBefore: Int, asrAfter: Int,
        maghribBefore: Int, maghribAfter: Int, ishaBefore: Int, ishaAfter: Int,
        isAdzanAudioEnabled: Boolean, adzanVolume: Int,
        isAdzanFajrEnabled: Boolean = true, isAdzanDhuhrEnabled: Boolean = true,
        isAdzanAsrEnabled: Boolean = true, isAdzanMaghribEnabled: Boolean = true,
        isAdzanIshaEnabled: Boolean = true,
        customAdzanRegularUri: String?, customAdzanSubuhUri: String?,
        quoteUpdateInterval: Int, quoteFontSize: Int, quoteBgAlpha: Int
    ) {
        prefs.edit()
            .putInt("previewScale", previewScale)
            .putString("calculationMethod", calculationMethod)
            .putBoolean("showClock", showClock)
            .putBoolean("showDate", showDate)
            .putBoolean("showPrayer", showPrayer)
            .putBoolean("showAdditional", showAdditional)
            .putInt("fontSizeClock", fontSizeClock)
            .putInt("fontSizeDate", fontSizeDate)
            .putInt("fontSizePrayer", fontSizePrayer)
            .putInt("fontSizeAdditional", fontSizeAdditional)
            .putInt("widgetBgRadius", widgetBgRadius)
            .putInt("hijriOffset", hijriOffset)
            .putBoolean("isAutoHijriOffset", isAutoHijriOffset)
            .putString("hilalCriteria", hilalCriteria)
            .putString("widgetTextColor", widgetTextColor)
            .putString("widgetBgColor", widgetBgColor)
            .putBoolean("isDayStartAtMaghrib", isDayStartAtMaghrib)
            .putString("dateFormat", dateFormat)
            .putString("hijriFormat", hijriFormat)
            .putBoolean("isAutoSilentEnabled", isAutoSilentEnabled)
            .putInt("fajrBefore", fajrBefore)
            .putInt("fajrAfter", fajrAfter)
            .putInt("dhuhrBefore", dhuhrBefore)
            .putInt("dhuhrAfter", dhuhrAfter)
            .putInt("fridayBefore", fridayBefore)
            .putInt("fridayAfter", fridayAfter)
            .putInt("asrBefore", asrBefore)
            .putInt("asrAfter", asrAfter)
            .putInt("maghribBefore", maghribBefore)
            .putInt("maghribAfter", maghribAfter)
            .putInt("ishaBefore", ishaBefore)
            .putInt("ishaAfter", ishaAfter)
            .putBoolean("isAdzanAudioEnabled", isAdzanAudioEnabled)
            .putBoolean("isAdzanFajrEnabled", isAdzanFajrEnabled)
            .putBoolean("isAdzanDhuhrEnabled", isAdzanDhuhrEnabled)
            .putBoolean("isAdzanAsrEnabled", isAdzanAsrEnabled)
            .putBoolean("isAdzanMaghribEnabled", isAdzanMaghribEnabled)
            .putBoolean("isAdzanIshaEnabled", isAdzanIshaEnabled)
            .putInt("adzanVolume", adzanVolume)
            .putString("customAdzanRegularUri", customAdzanRegularUri)
            .putString("customAdzanSubuhUri", customAdzanSubuhUri)
            .putInt("quoteUpdateInterval", quoteUpdateInterval)
            .putInt("quoteFontSize", quoteFontSize)
            .putInt("quoteBgAlpha", quoteBgAlpha)
            .remove("LAST_SCHEDULE_FINGERPRINT")
            .apply()
    }
}
