package com.cyberzilla.islamicwidget

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.database.ContentObserver

import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import androidx.media.VolumeProviderCompat
import android.util.Log
import android.view.KeyEvent
import androidx.core.app.NotificationCompat
import java.util.Locale

/**
 * Service untuk memutar audio adzan sebagai foreground service.
 *
 * ╔══════════════════════════════════════════════════════════════════════╗
 * ║  ⚠️ PERINGATAN KRITIS: BUG ADZAN TERPAUSE SAAT SCREEN OFF          ║
 * ╠══════════════════════════════════════════════════════════════════════╣
 * ║  Bug ini sudah terjadi BERULANG KALI dan sangat sulit di-debug.    ║
 * ║                                                                    ║
 * ║  GEJALA: Audio adzan berhenti ~60 detik setelah screen off,       ║
 * ║  lalu resume saat screen on (meski waktu sholat sudah lewat).     ║
 * ║                                                                    ║
 * ║  ROOT CAUSE: Auto-silent (DND) memblokir USAGE_ALARM audio        ║
 * ║  di HyperOS/MIUI jika NotificationPolicy TIDAK eksplisit          ║
 * ║  mengizinkan PRIORITY_CATEGORY_ALARMS.                            ║
 * ║                                                                    ║
 * ║  FIX YANG BENAR (di SilentModeReceiver.executeMute):              ║
 * ║  → Set NotificationPolicy dengan PRIORITY_CATEGORY_ALARMS         ║
 * ║    SEBELUM mengaktifkan INTERRUPTION_FILTER_PRIORITY.             ║
 * ║                                                                    ║
 * ║  JANGAN PERNAH:                                                    ║
 * ║  1. Menghapus alarm-safe policy di SilentModeReceiver             ║
 * ║  2. Menambah mediaPlayer?.pause() di AUDIOFOCUS_LOSS_TRANSIENT    ║
 * ║  3. Menambah watchdog/polling sebagai "fix" — itu over-engineering║
 * ║  4. Mengubah USAGE_ALARM ke USAGE_MEDIA                           ║
 * ║                                                                    ║
 * ║  Jika bug muncul lagi, PERIKSA SilentModeReceiver.executeMute()   ║
 * ║  terlebih dahulu — apakah NotificationPolicy masih mengizinkan     ║
 * ║  PRIORITY_CATEGORY_ALARMS?                                        ║
 * ╚══════════════════════════════════════════════════════════════════════╝
 */
class AdzanService : Service() {
    private var mediaPlayer: MediaPlayer? = null
    private var audioManager: AudioManager? = null
    private var serviceWakeLock: PowerManager.WakeLock? = null
    private var screenWakeLock: PowerManager.WakeLock? = null

    private enum class StopReason { NONE, NATURAL_COMPLETION, SAFETY_TIMEOUT, AUDIO_FOCUS_LOSS, USER_INTERRUPT }

    @Volatile
    private var isFadingOut = false
    @Volatile
    private var stopReason = StopReason.NONE
    @Volatile
    private var loggedUnexpectedPause = false
    private var initialAlarmVolume = -1

    private var mediaSession: MediaSessionCompat? = null

    private var fadeHandler: Handler? = null
    private var fadeRunnable: Runnable? = null
    private var safetyHandler: Handler? = null
    private var safetyRunnable: Runnable? = null
    private var playbackUpdateHandler: Handler? = null
    private var playbackUpdateRunnable: Runnable? = null

    private var audioFocusListener: AudioManager.OnAudioFocusChangeListener? = null
    private var audioFocusRequest: AudioFocusRequest? = null

    private var volumeReceiver: BroadcastReceiver? = null
    private var volumeObserver: ContentObserver? = null
    private var screenStateReceiver: BroadcastReceiver? = null

    private var prayerTimeInMillis = 0L
    private var prayerId = 0

    companion object {
        private const val TAG = "AdzanService"
        private const val MAX_SERVICE_DURATION_MS = 15 * 60 * 1000L
    }

    override fun onBind(intent: Intent?): android.os.IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null) {
            stopSelf()
            return START_NOT_STICKY
        }

        if (intent.action == "ACTION_FADE_OUT") {
            val source = intent.getStringExtra("INTERRUPT_SOURCE") ?: "Notification tap/swipe"
            if (source != "internal") {
                AdzanLogger.logAdzanInterrupted(this@AdzanService, prayerId, source)
            }
            fadeOutAndStop(StopReason.USER_INTERRUPT)
            return START_NOT_STICKY
        }

        isFadingOut = false
        stopReason = StopReason.NONE
        loggedUnexpectedPause = false
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager

        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        try {
            serviceWakeLock?.let { if (it.isHeld) it.release() }
            serviceWakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "IslamicWidget:AdzanServiceLock").apply {
                setReferenceCounted(false)
            }
            serviceWakeLock?.acquire(MAX_SERVICE_DURATION_MS)
        } catch (e: Exception) {
            Log.e(TAG, "Gagal acquire service wake lock", e)
            AdzanLogger.log(this, AdzanLogger.Event.SCREEN_WAKE, "Gagal acquire serviceWakeLock: ${e.message}")
        }

        // Keep screen on during adzan as OEM protection for HyperOS/MIUI.
        try {
            screenWakeLock?.let { if (it.isHeld) it.release() }
            @Suppress("DEPRECATION")
            screenWakeLock = pm.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
                "IslamicWidget:AdzanScreenOn"
            ).apply { setReferenceCounted(false) }
            screenWakeLock?.acquire(MAX_SERVICE_DURATION_MS)
            AdzanLogger.log(this, AdzanLogger.Event.SCREEN_WAKE,
                "Screen wake lock acquired untuk adzan (timeout=${MAX_SERVICE_DURATION_MS/1000}s)")
        } catch (e: Exception) {
            Log.e(TAG, "Gagal acquire screen wake lock", e)
            AdzanLogger.log(this, AdzanLogger.Event.SCREEN_WAKE, "Gagal acquire screenWakeLock: ${e.message}")
        }

        registerScreenStateReceiver()

        val settings = SettingsManager(this)

        val isSubuh = intent.getBooleanExtra("IS_SUBUH", false)
        prayerId = intent.getIntExtra("PRAYER_ID", 0)
        prayerTimeInMillis = intent.getLongExtra("PRAYER_TIME_MILLIS", 0L)

        val selectedLocale = Locale.forLanguageTag(settings.languageCode)
        val config = Configuration(resources.configuration)
        config.setLocale(selectedLocale)
        val localizedContext = createConfigurationContext(config)

        val isFriday = java.time.LocalDate.now().dayOfWeek == java.time.DayOfWeek.FRIDAY
        val prayerName = when (prayerId) {
            1 -> localizedContext.getString(R.string.fajr)
            2 -> if (isFriday) localizedContext.getString(R.string.friday) else localizedContext.getString(R.string.dhuhr)
            3 -> localizedContext.getString(R.string.asr)
            4 -> localizedContext.getString(R.string.maghrib)
            5 -> localizedContext.getString(R.string.isha)
            else -> localizedContext.getString(R.string.prayer)
        }

        createNotificationChannel(localizedContext)

        val tapStopIntent = Intent(this, AdzanService::class.java).apply {
            action = "ACTION_FADE_OUT"
            putExtra("INTERRUPT_SOURCE", "Notifikasi di-tap")
        }
        val stopPendingIntent = PendingIntent.getService(this, 0, tapStopIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

        val swipeStopIntent = Intent(this, AdzanService::class.java).apply {
            action = "ACTION_FADE_OUT"
            putExtra("INTERRUPT_SOURCE", "Notifikasi di-swipe")
        }
        val deletePendingIntent = PendingIntent.getService(this, 1, swipeStopIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

        mediaSession = MediaSessionCompat(this, "AdzanSessionHidden")
        mediaSession?.setFlags(
            MediaSessionCompat.FLAG_HANDLES_MEDIA_BUTTONS or
                    MediaSessionCompat.FLAG_HANDLES_TRANSPORT_CONTROLS
        )
        updatePlaybackState()

        mediaSession?.setCallback(object : MediaSessionCompat.Callback() {
            override fun onMediaButtonEvent(mediaButtonEvent: Intent?): Boolean {
                val keyEvent: KeyEvent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    mediaButtonEvent?.getParcelableExtra(Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    mediaButtonEvent?.getParcelableExtra(Intent.EXTRA_KEY_EVENT)
                }

                if (keyEvent?.action == KeyEvent.ACTION_DOWN) {
                    val code = keyEvent.keyCode
                    val isExplicitStopOrPause = code == KeyEvent.KEYCODE_MEDIA_STOP ||
                        code == KeyEvent.KEYCODE_MEDIA_PAUSE ||
                        code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE ||
                        code == KeyEvent.KEYCODE_HEADSETHOOK
                    if (isExplicitStopOrPause) {
                        AdzanLogger.logAdzanInterrupted(
                            this@AdzanService,
                            prayerId,
                            "Media button (keyCode=$code, isInteractive=${isScreenInteractive()})"
                        )
                        fadeOutAndStop(StopReason.USER_INTERRUPT)
                        return true
                    } else {
                        AdzanLogger.log(
                            this@AdzanService,
                            AdzanLogger.Event.AUDIO_FOCUS_CHANGE,
                            "Media button diabaikan (keyCode=$code, isInteractive=${isScreenInteractive()})"
                        )
                        return false
                    }
                }
                return super.onMediaButtonEvent(mediaButtonEvent)
            }
            override fun onStop() {
                val pkg = safeControllerPackage()
                AdzanLogger.logAdzanInterrupted(
                    this@AdzanService,
                    prayerId,
                    "MediaSession stop (controller=$pkg, isInteractive=${isScreenInteractive()})"
                )
                fadeOutAndStop(StopReason.USER_INTERRUPT)
            }
            override fun onPause() {
                val pkg = safeControllerPackage()
                AdzanLogger.logAdzanInterrupted(
                    this@AdzanService,
                    prayerId,
                    "MediaSession pause (controller=$pkg, isInteractive=${isScreenInteractive()})"
                )
                fadeOutAndStop(StopReason.USER_INTERRUPT)
            }
        })

        mediaSession?.isActive = true

        val notification = NotificationCompat.Builder(this, "ADZAN_CHANNEL_V2")
            .setContentTitle(localizedContext.getString(R.string.notif_title_adzan, prayerName))
            .setContentText(localizedContext.getString(R.string.notif_desc_adzan))
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentIntent(stopPendingIntent)
            .setDeleteIntent(deletePendingIntent)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(false)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(1122, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } else {
            startForeground(1122, notification)
        }

        requestAudioFocusCompat()

        settings.isAdzanPlaying = true
        sendBroadcast(Intent(this, SilentModeReceiver::class.java).apply {
            action = "ACTION_UPDATE_WIDGETS_BROADCAST"
        })

        AdzanLogger.logAdzanPlayStart(this, prayerId, isSubuh)
        playAdzan(isSubuh, settings)

        // Periodic PlaybackState update agar Android tahu sesi media masih aktif.
        playbackUpdateHandler = Handler(Looper.getMainLooper())
        playbackUpdateRunnable = object : Runnable {
            override fun run() {
                if (!isFadingOut) {
                    val playing = try { mediaPlayer?.isPlaying == true } catch (_: Exception) { false }
                    if (!playing && !loggedUnexpectedPause) {
                        loggedUnexpectedPause = true
                        AdzanLogger.log(
                            this@AdzanService,
                            AdzanLogger.Event.AUDIO_FOCUS_CHANGE,
                            "Peringatan: MediaPlayer isPlaying=false saat !isFadingOut (isInteractive=${isScreenInteractive()})"
                        )
                    } else if (playing) {
                        loggedUnexpectedPause = false
                    }
                    updatePlaybackState()
                    playbackUpdateHandler?.postDelayed(this, 10_000)
                }
            }
        }
        playbackUpdateHandler?.postDelayed(playbackUpdateRunnable!!, 10_000)

        safetyHandler = Handler(Looper.getMainLooper())
        safetyRunnable = Runnable {
            if (!isFadingOut) {
                AdzanLogger.logAdzanInterrupted(this@AdzanService, prayerId, "Safety timeout (${MAX_SERVICE_DURATION_MS/1000}s)")
                fadeOutAndStop(StopReason.SAFETY_TIMEOUT)
            }
        }
        safetyHandler?.postDelayed(safetyRunnable!!, MAX_SERVICE_DURATION_MS)

        return START_STICKY
    }

    private fun fadeOutAndStop(reason: StopReason) {
        if (stopReason == StopReason.NONE) {
            stopReason = reason
        }
        if (isFadingOut) return
        isFadingOut = true

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }

        if (mediaPlayer == null) {
            stopSelf()
            return
        }

        var volume = 1.0f
        val fadeSteps = 10
        val fadeInterval = 500L / fadeSteps

        fadeHandler = Handler(Looper.getMainLooper())
        fadeRunnable = object : Runnable {
            override fun run() {
                volume -= (1.0f / fadeSteps)
                if (volume <= 0f) {
                    try { mediaPlayer?.setVolume(0f, 0f) } catch (e: Exception) {}
                    stopSelf()
                } else {
                    try {
                        val internalVol = volume * (SettingsManager(this@AdzanService).adzanVolume / 100f)
                        mediaPlayer?.setVolume(internalVol, internalVol)
                        fadeHandler?.postDelayed(this, fadeInterval)
                    } catch (e: Exception) { stopSelf() }
                }
            }
        }
        fadeHandler?.post(fadeRunnable!!)
    }

    private fun requestAudioFocusCompat() {
        val am = audioManager ?: return

        audioFocusListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
            when (focusChange) {
                AudioManager.AUDIOFOCUS_GAIN -> {
                    AdzanLogger.log(
                        this@AdzanService,
                        AdzanLogger.Event.AUDIO_FOCUS_CHANGE,
                        "AUDIOFOCUS_GAIN (isInteractive=${isScreenInteractive()})"
                    )
                    if (!isAdzanStillRelevant()) {
                        Log.d(TAG, "AUDIOFOCUS_GAIN: waktu sudah lewat, stop.")
                        fadeOutAndStop(StopReason.AUDIO_FOCUS_LOSS)
                        return@OnAudioFocusChangeListener
                    }
                    try {
                        val internalVol = SettingsManager(this).adzanVolume / 100f
                        mediaPlayer?.setVolume(internalVol, internalVol)
                        if (mediaPlayer?.isPlaying == false && !isFadingOut) {
                            mediaPlayer?.start()
                            Log.d(TAG, "AUDIOFOCUS_GAIN: audio resumed.")
                        }
                    } catch (e: Exception) {}
                }
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                    // ⚠️ JANGAN UBAH KE mediaPlayer?.pause()!
                    // SENGAJA DIABAIKAN. Adzan menggunakan jalur ALARM dan
                    // tidak boleh tunduk pada transient loss (screen off, notifikasi, dll).
                    Log.d(TAG, "AUDIOFOCUS_LOSS_TRANSIENT diabaikan (proteksi adzan)")
                    AdzanLogger.log(
                        this@AdzanService,
                        AdzanLogger.Event.AUDIO_FOCUS_CHANGE,
                        "AUDIOFOCUS_LOSS_TRANSIENT diabaikan (isInteractive=${isScreenInteractive()})"
                    )
                }
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                    Log.d(TAG, "AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK diabaikan (proteksi adzan)")
                    AdzanLogger.log(
                        this@AdzanService,
                        AdzanLogger.Event.AUDIO_FOCUS_CHANGE,
                        "AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK diabaikan (isInteractive=${isScreenInteractive()})"
                    )
                }
                AudioManager.AUDIOFOCUS_LOSS -> {
                    AdzanLogger.log(
                        this@AdzanService,
                        AdzanLogger.Event.AUDIO_FOCUS_CHANGE,
                        "AUDIOFOCUS_LOSS permanen (isInteractive=${isScreenInteractive()})"
                    )
                    AdzanLogger.logAdzanInterrupted(this@AdzanService, prayerId, "Audio focus loss permanen (isInteractive=${isScreenInteractive()})")
                    fadeOutAndStop(StopReason.AUDIO_FOCUS_LOSS)
                }
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            audioFocusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                .setAcceptsDelayedFocusGain(true)
                .setWillPauseWhenDucked(false)
                .setOnAudioFocusChangeListener(audioFocusListener!!, Handler(Looper.getMainLooper()))
                .build()
            am.requestAudioFocus(audioFocusRequest!!)
        } else {
            @Suppress("DEPRECATION")
            am.requestAudioFocus(
                audioFocusListener,
                AudioManager.STREAM_ALARM,
                AudioManager.AUDIOFOCUS_GAIN
            )
        }
    }

    private fun isAdzanStillRelevant(): Boolean {
        if (prayerTimeInMillis == 0L) return true
        val settings = SettingsManager(this)
        val isFriday = java.time.Instant.ofEpochMilli(prayerTimeInMillis)
            .atZone(java.time.ZoneId.systemDefault()).dayOfWeek == java.time.DayOfWeek.FRIDAY
        val afterMinutes = when (prayerId) {
            1 -> settings.fajrAfter
            2 -> if (isFriday) settings.fridayAfter else settings.dhuhrAfter
            3 -> settings.asrAfter
            4 -> settings.maghribAfter
            5 -> settings.ishaAfter
            else -> 30
        }
        val effectiveAfterMin = maxOf(afterMinutes, 6)
        val expiryTime = prayerTimeInMillis + (effectiveAfterMin * 60 * 1000L)
        return System.currentTimeMillis() <= expiryTime
    }

    private fun abandonAudioFocusCompat() {
        val am = audioManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            audioFocusRequest?.let { am.abandonAudioFocusRequest(it) }
        } else {
            @Suppress("DEPRECATION")
            audioFocusListener?.let { am.abandonAudioFocus(it) }
        }
        audioFocusRequest = null
        audioFocusListener = null
    }

    private fun playAdzan(isSubuh: Boolean, settings: SettingsManager) {
        val customUriString = if (isSubuh) settings.customAdzanSubuhUri else settings.customAdzanRegularUri
        val targetInternalVolume = settings.adzanVolume / 100f

        mediaPlayer?.release()

        try {
            mediaPlayer = MediaPlayer().apply {
                setWakeMode(applicationContext, PowerManager.PARTIAL_WAKE_LOCK)

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ALARM)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()
                    )
                } else {
                    @Suppress("DEPRECATION")
                    setAudioStreamType(AudioManager.STREAM_ALARM)
                }

                if (!customUriString.isNullOrEmpty()) {
                    setDataSource(this@AdzanService, Uri.parse(customUriString))
                } else {
                    val rawResId = if (isSubuh) R.raw.adzan_subuh else R.raw.adzan_regular
                    val afd = resources.openRawResourceFd(rawResId)
                    setDataSource(afd.fileDescriptor, afd.startOffset, afd.length)
                    afd.close()
                }

                setVolume(targetInternalVolume, targetInternalVolume)
                prepare()

                setOnInfoListener { _, what, _ ->
                    if (what == MediaPlayer.MEDIA_INFO_AUDIO_NOT_PLAYING && !isFadingOut) {
                        Log.w(TAG, "MEDIA_INFO_AUDIO_NOT_PLAYING terdeteksi — force restart.")
                        AdzanLogger.log(
                            this@AdzanService,
                            AdzanLogger.Event.AUDIO_FOCUS_CHANGE,
                            "MEDIA_INFO_AUDIO_NOT_PLAYING terdeteksi (isInteractive=${isScreenInteractive()})"
                        )
                        Handler(Looper.getMainLooper()).postDelayed({
                            if (isFadingOut) return@postDelayed
                            if (!isAdzanStillRelevant()) {
                                fadeOutAndStop(StopReason.AUDIO_FOCUS_LOSS)
                                return@postDelayed
                            }
                            if (mediaPlayer?.isPlaying == false) {
                                try {
                                    mediaPlayer?.start()
                                    updatePlaybackState()
                                    Log.d(TAG, "Audio force-restarted via OnInfoListener.")
                                    AdzanLogger.log(
                                        this@AdzanService,
                                        AdzanLogger.Event.AUDIO_FOCUS_CHANGE,
                                        "Force-restart berhasil via OnInfoListener (isInteractive=${isScreenInteractive()})"
                                    )
                                } catch (e: Exception) {
                                    Log.e(TAG, "Force restart failed: ${e.message}")
                                    AdzanLogger.log(
                                        this@AdzanService,
                                        AdzanLogger.Event.ADZAN_ERROR,
                                        "Force-restart gagal via OnInfoListener: ${e.message}"
                                    )
                                }
                            }
                        }, 300)
                        true
                    } else false
                }

                setOnErrorListener { _, what, extra ->
                    Log.e(TAG, "MediaPlayer error what=$what extra=$extra")
                    AdzanLogger.log(
                        this@AdzanService,
                        AdzanLogger.Event.ADZAN_ERROR,
                        "MediaPlayer error what=$what extra=$extra isInteractive=${isScreenInteractive()}"
                    )
                    stopSelf()
                    true
                }

                setOnCompletionListener {
                    AdzanLogger.logAdzanCompleted(this@AdzanService, prayerId)
                    fadeOutAndStop(StopReason.NATURAL_COMPLETION)
                }

                start()
            }

            initialAlarmVolume = audioManager?.getStreamVolume(AudioManager.STREAM_ALARM) ?: -1
            registerHardwareVolumeListener()

        } catch (e: Exception) {
            Log.e(TAG, "Gagal memutar adzan", e)
            AdzanLogger.log(this, AdzanLogger.Event.ADZAN_ERROR, "Gagal memutar adzan: ${e.message}")
            stopSelf()
        }
    }

    private fun registerHardwareVolumeListener() {
        val volumeProvider = object : VolumeProviderCompat(VolumeProviderCompat.VOLUME_CONTROL_RELATIVE, 100, 50) {
            override fun onAdjustVolume(direction: Int) {
                Log.d(TAG, "Tombol Volume Hardware ditekan via Provider. Stop Adzan.")
                if (!isFadingOut) {
                    AdzanLogger.logAdzanInterrupted(
                        this@AdzanService,
                        prayerId,
                        "Volume hardware button (isInteractive=${isScreenInteractive()})"
                    )
                    fadeOutAndStop(StopReason.USER_INTERRUPT)
                }
            }
        }
        mediaSession?.setPlaybackToRemote(volumeProvider)

        volumeReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent?.action == "android.media.VOLUME_CHANGED_ACTION" && !isFadingOut) {
                    val streamType = intent.getIntExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", -1)
                    if (streamType == AudioManager.STREAM_ALARM) {
                        val currentVol = audioManager?.getStreamVolume(AudioManager.STREAM_ALARM) ?: -1
                        if (currentVol != initialAlarmVolume && currentVol != -1) {
                            Log.d(TAG, "Deteksi perubahan Stream aktual via Broadcast. Stop Adzan.")
                            AdzanLogger.logAdzanInterrupted(
                                this@AdzanService,
                                prayerId,
                                "Volume stream ALARM berubah (broadcast, isInteractive=${isScreenInteractive()})"
                            )
                            fadeOutAndStop(StopReason.USER_INTERRUPT)
                        }
                    }
                }
            }
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                registerReceiver(volumeReceiver, IntentFilter("android.media.VOLUME_CHANGED_ACTION"), Context.RECEIVER_NOT_EXPORTED)
            } else {
                registerReceiver(volumeReceiver, IntentFilter("android.media.VOLUME_CHANGED_ACTION"))
            }
        } catch (e: Exception) {}

        volumeObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                super.onChange(selfChange)
                if (isFadingOut) return

                val currentAlarmVol = audioManager?.getStreamVolume(AudioManager.STREAM_ALARM) ?: -1
                if (currentAlarmVol != initialAlarmVolume && currentAlarmVol != -1) {
                    Log.d(TAG, "Observer mendeteksi nilai absolut Volume bergeser. Stop Adzan.")
                    AdzanLogger.logAdzanInterrupted(
                        this@AdzanService,
                        prayerId,
                        "Volume observer mendeteksi perubahan (isInteractive=${isScreenInteractive()})"
                    )
                    fadeOutAndStop(StopReason.USER_INTERRUPT)
                }
            }
        }
        try {
            contentResolver.registerContentObserver(android.provider.Settings.System.CONTENT_URI, true, volumeObserver!!)
        } catch (e: Exception) {}
    }

    private fun registerScreenStateReceiver() {
        if (screenStateReceiver != null) return
        screenStateReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                val action = intent?.action ?: return
                val playing = try { mediaPlayer?.isPlaying == true } catch (_: Exception) { false }
                val posMs = try { mediaPlayer?.currentPosition ?: -1 } catch (_: Exception) { -1 }
                AdzanLogger.log(
                    this@AdzanService,
                    AdzanLogger.Event.SCREEN_WAKE,
                    "Event $action saat adzan (isPlaying=$playing posMs=$posMs isFadingOut=$isFadingOut)"
                )
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                registerReceiver(screenStateReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                registerReceiver(screenStateReceiver, filter)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Gagal register screenStateReceiver", e)
        }
    }

    private fun isScreenInteractive(): Boolean {
        return try {
            (getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive
        } catch (_: Exception) {
            false
        }
    }

    private fun safeControllerPackage(): String {
        return try {
            mediaSession?.currentControllerInfo?.packageName ?: "unknown"
        } catch (_: Exception) {
            "unknown"
        }
    }

    private fun createNotificationChannel(localizedContext: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                "ADZAN_CHANNEL_V2",
                localizedContext.getString(R.string.notif_channel_name),
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = localizedContext.getString(R.string.notif_channel_desc)
                setSound(null, null)
                setBypassDnd(true)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(channel)
        }
    }

    override fun onDestroy() {
        super.onDestroy()

        volumeReceiver?.let {
            try { unregisterReceiver(it) } catch (e: Exception) {}
            volumeReceiver = null
        }
        volumeObserver?.let {
            try { contentResolver.unregisterContentObserver(it) } catch (e: Exception) {}
            volumeObserver = null
        }
        screenStateReceiver?.let {
            try { unregisterReceiver(it) } catch (e: Exception) {}
            screenStateReceiver = null
        }


        safetyRunnable?.let { safetyHandler?.removeCallbacks(it) }
        safetyHandler = null
        safetyRunnable = null

        playbackUpdateRunnable?.let { playbackUpdateHandler?.removeCallbacks(it) }
        playbackUpdateHandler = null
        playbackUpdateRunnable = null

        fadeRunnable?.let { fadeHandler?.removeCallbacks(it) }
        fadeHandler = null
        fadeRunnable = null

        try { mediaPlayer?.stop() } catch (e: Exception) {}
        mediaPlayer?.release()
        mediaPlayer = null

        abandonAudioFocusCompat()

        mediaSession?.isActive = false
        mediaSession?.release()
        mediaSession = null

        val settings = SettingsManager(this)
        settings.isAdzanPlaying = false
        sendBroadcast(Intent(this, SilentModeReceiver::class.java).apply {
            action = "ACTION_UPDATE_WIDGETS_BROADCAST"
        })

        serviceWakeLock?.let { if (it.isHeld) it.release() }

        // Release screen wake lock — screen boleh mati setelah adzan selesai
        try {
            screenWakeLock?.let {
                if (it.isHeld) {
                    it.release()
                    AdzanLogger.log(this, AdzanLogger.Event.SCREEN_WAKE,
                        "Screen wake lock released (adzan selesai/dihentikan)")
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error releasing screen wake lock", e)
        }
        screenWakeLock = null

        val prefs = getSharedPreferences("IslamicWidgetPrefs", Context.MODE_PRIVATE)
        if (prefs.getBoolean("PENDING_UNMUTE", false)) {
            val now = System.currentTimeMillis()
            val windows = PrayerScheduler.buildThreeDayWindows(this, settings)
            if (SilentWindowCalculator.isInsideAnyWindow(now, windows)) {
                Log.d(TAG, "PENDING_UNMUTE diabaikan: masih dalam silent window. Scheduled UNMUTE alarm akan handle.")
                AdzanLogger.log(this, AdzanLogger.Event.UNMUTE_DEFERRED,
                    "PENDING_UNMUTE ditahan: masih dalam silent window, UNMUTE terjadwal akan handle")
                prefs.edit().putBoolean("PENDING_UNMUTE", false).commit()
            } else {
                Log.d(TAG, "Mengeksekusi PENDING_UNMUTE (stopReason=$stopReason) karena di luar silent window.")
                prefs.edit().putBoolean("PENDING_UNMUTE", false).commit()
                DndController.unmute(this, reason = "pending_unmute_$stopReason", force = false)
            }
        }
    }

    private fun updatePlaybackState() {
        val playing = try {
            mediaPlayer?.isPlaying == true
        } catch (_: Exception) {
            false
        }
        val position = try {
            mediaPlayer?.currentPosition?.toLong() ?: 0L
        } catch (_: Exception) {
            0L
        }
        val state = if (playing) PlaybackStateCompat.STATE_PLAYING else PlaybackStateCompat.STATE_PAUSED

        mediaSession?.setPlaybackState(
            PlaybackStateCompat.Builder()
                .setState(state, position, if (playing) 1f else 0f)
                .setActions(PlaybackStateCompat.ACTION_STOP or PlaybackStateCompat.ACTION_PAUSE)
                .build()
        )
    }
}
