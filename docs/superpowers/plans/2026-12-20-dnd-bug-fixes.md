# DND / Auto-Silent Bug Fixes Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Memperbaiki seluruh akar masalah DND nyangkut (khususnya kasus DND Subuh yang tetap aktif hingga jam 10 pagi di `adzan_log_20261025_112731.txt`) sekaligus memperkuat ketahanan pemutaran adzan saat sleep / layar mati (anti-interrupt di luar swipe notifikasi dan tombol volume), dengan tetap menjaga proteksi anti-pause (`USAGE_ALARM` + `allowAlarms`/`allowMedia`) di HyperOS/MIUI serta kompatibilitas penuh `minSdk = 26` sampai `targetSdk = 36` (Android 15/16).

**Architecture:** Pisahkan logika jendela waktu sholat murni (`SilentWindowCalculator`, tanpa dependensi Android) dan kendali state DND/ringer (`DndController` + `DndSystemAdapter` yang menggunakan `AutomaticZenRule` eksplisit di API 29+ dan backup/restore `NotificationManager.Policy` penuh di API 26–28). Satukan seluruh caller (`PrayerScheduler`, `SilentModeReceiver`, `AdzanService`, `BootReceiver`, `MainActivity`, `DeveloperModeHelper`) ke dua komponen tersebut agar tidak ada duplikasi kalkulasi jendela, tidak ada race broadcast ganda, dan semua kegagalan tercatat lengkap di `AdzanLogger`.

**Tech Stack:** Kotlin, Android SDK (`minSdk = 26`, `compileSdk = 36`, `targetSdk = 36`), Gradle Kotlin DSL, `NotificationManager` (`AutomaticZenRule` / `ZenPolicy` / `Condition`), `AlarmManager`, `SharedPreferences`, JUnit 4 (`libs.junit` 4.13.2 yang sudah tersedia di `gradle/libs.versions.toml`).

**Spec / Evidence:**
- Analisis codebase & log `adzan_log_20261025_112731.txt` (17–20 Des 2026):
  1. **14/14** `ACTION_MUTE` mencetak `MUTE_EXECUTED: ACTION_MUTE diterima` **tanpa** mencetak `Perangkat di-mute via DND Priority (alarm-safe policy)` — bukti kuat bahwa `currentInterruptionFilter` sudah `2` (`INTERRUPTION_FILTER_PRIORITY`) sebelum mute (sehingga `PREF_PREV_FILTER` menyimpan `2` dan tiap unmute memanggil `setInterruptionFilter(2)` sambil menulis log palsu `"DND -> Normal"`), atau `notificationPolicy = alarmSafePolicy` melempar exception yang ditelan `Log.e`.
  2. Gap **7 jam 45 menit** (`2026-12-19 21:25:59` → `2026-12-20 05:11:02`) diikuti `BOOT_COMPLETED` pukul `05:11:04` (~2 menit setelah jadwal `UNMUTE` Subuh `05:08:54`), sedangkan `BootReceiver` menghapus `IS_MUTED_BY_APP_DND = false` meski `zen_mode` / `AutomaticZenRule` persisten lintas reboot.
  3. Temuan tambahan DND: dead code `PENDING_UNMUTE` di `AdzanService.onDestroy()`, setting tanpa widget tidak di-reschedule di `MainActivity.performActualSave()`, toggle Auto-Silent OFF & Reset tidak unmute, `ACTION_UNMUTE` early-fire di-drop tanpa retry, `ACTION_MUTE` tidak cek batas window & race `before=0, after=0`, override manual user dilawan oleh "DND DESYNC", double broadcast `ACTION_MUTE`, tidak menangani lintas tengah malam (`yesterday`/`today`/`tomorrow`), serta bug fallback Vibrate.
  4. Temuan celah sleep / layar mati & anti-interrupt adzan (`AdzanService.kt`, `SilentModeReceiver.kt`, `SettingsManager.kt`): kategori notifikasi `CATEGORY_EVENT` (bukan `CATEGORY_ALARM`), `serviceWakeLock` hanya 6 menit vs timeout 15 menit, `PreAdzanCpuWake` tidak diambil jika `pm.isInteractive == true` di `T-5s`, `onMediaButtonEvent` menghentikan adzan pada **semua** `KeyEvent.ACTION_DOWN`, `volumeReceiver` ikut memantau `STREAM_RING`, tidak ada `MediaPlayer.setOnErrorListener`, `isAdzanStillRelevant()` memotong adzan saat `afterMinutes` pendek (0–3m), `updatePlaybackState()` selalu melapor `STATE_PLAYING`, blind spot logging (`ACTION_SCREEN_OFF`/`ON`, `AUDIOFOCUS_*`, `MEDIA_INFO_AUDIO_NOT_PLAYING`, gagal `screenWakeLock`), serta `isAdzanEnabledForPrayer(99)` selalu `false` untuk dev test.

## Global Constraints

- `minSdk = 26`, `targetSdk = 36`, `compileSdk = 36` (jangan menurunkan `targetSdk`).
- **Jangan pernah** menghapus izin alarm/media pada DND (`PRIORITY_CATEGORY_ALARMS` + `PRIORITY_CATEGORY_MEDIA` di API 26–28; `ZenPolicy.Builder().allowAlarms(true).allowMedia(true)` di API 29+) — wajib untuk mencegah adzan terpause di HyperOS/MIUI.
- **Jangan** ubah `USAGE_ALARM`, `AUDIOFOCUS_LOSS_TRANSIENT` (tetap diabaikan), `screenWakeLock`, `setPlaybackToRemote(volumeProvider)` (dipertahankan untuk stop via tombol volume hardware), atau logika `HIGHLIGHT DEBUG` di luar cakupan bug DND & ketahanan adzan.
- Tidak menambah dependency Gradle eksternal baru; cukup aktifkan `testImplementation(libs.junit)` yang sudah ada di `gradle/libs.versions.toml`.
- Semua operasi `AutomaticZenRule` / `NotificationManager` wajib dibungkus `try/catch` dan error/status aktualnya wajib ditulis ke `AdzanLogger` (tidak boleh lagi hardcode `"DND -> Normal"`).
- `IS_MUTED_BY_APP_DND` tidak boleh diset `true` sebelum panggilan sistem mute berhasil, dan penulisan/pembacaan flag kritis memakai `commit()` (sinkron).
- Migrasi dari build v1.7.1 wajib membersihkan *implicit* `AutomaticZenRule` lama di API 35+ satu kali agar DND yang sudah terlanjur aktif oleh build lama tidak ikut nyangkut.
- Pertahankan dukungan 3 bahasa (`values`, `values-en`, `values-ar`) jika menambah string UI (minimal string nama rule DND).

## Review Focus

1. **DND / Mode Tidur sudah ON sebelum Subuh (`prevFilter == 2`):** `AutomaticZenRule` milik app hanya berkontribusi saat jendela sholat aktif dan melepas kontribusinya (`Condition.STATE_FALSE`) saat unmute tanpa mengunci DND tetap ON atau mematikan Mode Tidur milik user.
2. **Reboot saat di dalam / tepat setelah jendela Subuh (contoh 20 Des `05:11:04`):** `BootReceiver` tidak menghapus `IS_MUTED_BY_APP_DND`; rekonsiliasi langsung mengecek jendela kemarin/hari ini/besok lalu unmute segera jika jendela sudah berakhir.
3. **Adzan masih bermain melewati `unmuteTime`, lalu berhenti (natural *atau* di-swipe user):** `PENDING_UNMUTE` tetap mengeksekusi unmute di `AdzanService.onDestroy()` begitu jendela sholat sudah berakhir — tidak ada lagi dead code karena `isFadingOut`.
4. **HP tanpa widget / toggle Auto-Silent OFF / tombol Reset saat sedang DND:** Perubahan setting tetap memicu `PrayerScheduler.ensureScheduled()`, toggle OFF dan Reset langsung unmute paksa sebelum membatalkan alarm.
5. **User sengaja mematikan DND manual di tengah waktu sholat, `ACTION_UNMUTE` early-fire, atau `before=0 & after=0`:** App tidak melawan override manual di jendela yang sama, `ACTION_UNMUTE` yang datang >5 detik lebih awal dijadwalkan ulang otomatis, dan jendela berdurasi 0 detik tidak menjadwalkan MUTE/UNMUTE sama sekali.
6. **Sleep / layar mati saat adzan berlangsung (tombol Power ditekan, screen timeout, `after=0..3m`, atau `STREAM_RING` berubah):** Adzan tidak terputus oleh perubahan `STREAM_RING`, `KeyEvent` non-stop/pause, maupun `isAdzanStillRelevant()` yang terlalu pendek; error `MediaPlayer` tercatat sebagai `ADZAN_ERROR` (bukan `ADZAN_COMPLETED`); dan seluruh kejadian layar/fokus audio masuk ke `AdzanLogger`.

---

## Peta File

| File | Aksi | Tanggung Jawab |
| :--- | :--- | :--- |
| `app/build.gradle.kts` | Modify | Tambah `testImplementation(libs.junit)` untuk unit test lokal. |
| `app/src/main/java/com/cyberzilla/islamicwidget/SilentWindowCalculator.kt` | Create | Logika murni (JVM-only) untuk membangun jendela sholat kemarin/hari ini/besok, cek aktif, cek mute masih valid, cek unmute due, dan cek Friday per tanggal sholat. |
| `app/src/main/java/com/cyberzilla/islamicwidget/DndController.kt` | Create | State machine & adapter DND/Vibrate terpusat: API 29+ `AutomaticZenRule` + `ZenPolicy`, API 26–28 full `NotificationManager.Policy` backup/restore, fallback Vibrate aman, cleanup rule implisit API 35+, logging diagnostik detail. |
| `app/src/main/AndroidManifest.xml` | Modify | Tambah intent-filter `android.app.action.AUTOMATIC_ZEN_RULE` dan metadata `ruleInstanceLimit=1` pada `MainActivity`. |
| `app/src/main/res/values/strings.xml`, `values-en/strings.xml`, `values-ar/strings.xml` | Modify | Tambah string nama rule DND (`zen_rule_name`) untuk ditampilkan di Settings Android. |
| `app/src/main/java/com/cyberzilla/islamicwidget/SilentModeReceiver.kt` | Modify | Delegasikan MUTE/UNMUTE ke `DndController`, validasi batas jendela di `ACTION_MUTE`, dukung `EXTRA_FORCE_UNMUTE`, `EXTRA_IS_TEST`, retry alarm pada early-fire `ACTION_UNMUTE`, izinkan `ACTION_PLAY_ADZAN` untuk test (`EXTRA_IS_TEST && prayerId == 99`), selalu ambil `PreAdzanCpuWake` di `ACTION_WAKE_UP`, hapus duplikasi `isInsideAnySilentWindow`. |
| `app/src/main/java/com/cyberzilla/islamicwidget/PrayerScheduler.kt` | Modify | Gunakan `SilentWindowCalculator` (3 hari), panggil `DndController` sinkron (hilangkan double broadcast), tambahkan extras pada `MUTE`/`UNMUTE`, skip jendela `mute >= unmute`, unmute paksa saat `!isAutoSilentEnabled`, log `SecurityException` ke `AdzanLogger`, perbaiki fingerprint. |
| `app/src/main/java/com/cyberzilla/islamicwidget/AdzanService.kt` | Modify | Ganti logika dead code `isFadingOut` di `onDestroy()` dengan `StopReason` eksplisit dan gunakan `SilentWindowCalculator` untuk `PENDING_UNMUTE`; perkuat ketahanan sleep/layar mati (`CATEGORY_ALARM`, `serviceWakeLock` 15m, `setReferenceCounted(false)`, filter `keyCode` `MediaSession`, hapus `STREAM_RING`, tambah `setOnErrorListener`, batas minimum `isAdzanStillRelevant()`, `updatePlaybackState()` akurat, serta logging `ACTION_SCREEN_OFF`/`ON` + `AUDIOFOCUS_*` + `MEDIA_INFO_AUDIO_NOT_PLAYING`). |
| `app/src/main/java/com/cyberzilla/islamicwidget/BootReceiver.kt` | Modify | Hentikan penghapusan membabi buta `IS_MUTED_BY_APP_DND`/`IS_MUTED_BY_APP_RINGER` saat boot; serahkan rekonsiliasi state ke `PrayerScheduler.ensureScheduled()`. |
| `app/src/main/java/com/cyberzilla/islamicwidget/MainActivity.kt` | Modify | Panggil `PrayerScheduler.ensureScheduled()` di `performActualSave()` meski tanpa widget; panggil `DndController.unmute(force = true)` sebelum Reset; delegasikan `cancelAllScheduledAlarms()` ke helper terpusat; tangani intent `ACTION_AUTOMATIC_ZEN_RULE`. |
| `app/src/main/java/com/cyberzilla/islamicwidget/SettingsManager.kt` | Modify | Perluas `cancelAllSilentAlarms()` untuk juga membatalkan `RC_WAKEUP` (`40000+id`, `9904`), `RC_UNMUTE_RETRY` (`20099`), dan helper pembatalan daily alarm (`50000..50002`); hapus stale prefs DND di `restoreDefaults()` hanya setelah unmute dipanggil. |
| `app/src/main/java/com/cyberzilla/islamicwidget/DeveloperModeHelper.kt` | Modify | Sertakan `EXTRA_IS_TEST`, `EXTRA_WINDOW_START_MS`, `EXTRA_WINDOW_END_MS` pada alarm test MUTE/UNMUTE (dan `EXTRA_IS_TEST = true` pada `adzanIntent`), dan panggil `DndController.unmute(force = true)` saat `cancelDeveloperTest()`. |
| `app/src/test/java/com/cyberzilla/islamicwidget/SilentWindowCalculatorTest.kt` | Create | Unit test JUnit 4 untuk semua kasus jendela sholat & lintas tengah malam. |
| `app/src/test/java/com/cyberzilla/islamicwidget/DndControllerTest.kt` | Create | Unit test JUnit 4 untuk state machine `DndController` memakai fake `DndSystemAdapter` & fake store. |

---

### Task 1: Aktifkan JUnit 4 & Buat `SilentWindowCalculator` (Pure JVM)

**Files:**
- Modify: `app/build.gradle.kts:47-60`
- Create: `app/src/main/java/com/cyberzilla/islamicwidget/SilentWindowCalculator.kt`
- Test: `app/src/test/java/com/cyberzilla/islamicwidget/SilentWindowCalculatorTest.kt`

**Interfaces:**
- Produces:
  - `data class PrayerSilentConfig(val fajrBeforeMin: Int, val fajrAfterMin: Int, val dhuhrBeforeMin: Int, val dhuhrAfterMin: Int, val fridayBeforeMin: Int, val fridayAfterMin: Int, val asrBeforeMin: Int, val asrAfterMin: Int, val maghribBeforeMin: Int, val maghribAfterMin: Int, val ishaBeforeMin: Int, val ishaAfterMin: Int)`
  - `data class DayPrayerTimes(val fajrMs: Long, val dhuhrMs: Long, val asrMs: Long, val maghribMs: Long, val ishaMs: Long)`
  - `data class PrayerWindow(val prayerId: Int, val prayerTimeMs: Long, val muteTimeMs: Long, val unmuteTimeMs: Long, val key: String)` (`key = "$prayerId:$muteTimeMs:$unmuteTimeMs"`)
  - `object SilentWindowCalculator`:
    - `const val MUTE_GRACE_MS = 60_000L`
    - `const val UNMUTE_EARLY_TOLERANCE_MS = 5_000L`
    - `fun buildWindows(days: List<DayPrayerTimes>, config: PrayerSilentConfig, zoneId: ZoneId = ZoneId.systemDefault()): List<PrayerWindow>` (hanya menyertakan window dengan `muteTimeMs < unmuteTimeMs`, cek `DayOfWeek.FRIDAY` dari `Instant.ofEpochMilli(prayerTimeMs).atZone(zoneId).dayOfWeek`)
    - `fun findActiveWindow(nowMs: Long, windows: List<PrayerWindow>, muteGraceMs: Long = MUTE_GRACE_MS): PrayerWindow?` (`nowMs >= muteTimeMs - muteGraceMs && nowMs < unmuteTimeMs`)
    - `fun isInsideAnyWindow(nowMs: Long, windows: List<PrayerWindow>, muteGraceMs: Long = MUTE_GRACE_MS): Boolean`
    - `fun isMuteAllowed(nowMs: Long, windowStartMs: Long, windowEndMs: Long, muteGraceMs: Long = MUTE_GRACE_MS): Boolean` (`windowStartMs < windowEndMs && nowMs >= windowStartMs - muteGraceMs && nowMs < windowEndMs - 2_000L`)
    - `fun evaluateUnmute(nowMs: Long, windows: List<PrayerWindow>, targetEndMs: Long = 0L, earlyToleranceMs: Long = UNMUTE_EARLY_TOLERANCE_MS): UnmuteDecision`
  - `sealed class UnmuteDecision`:
    - `data object Proceed : UnmuteDecision()`
    - `data class RetryAt(val triggerAtMs: Long, val reason: String) : UnmuteDecision()`

- [ ] **Step 1: Tambahkan dependency unit test di `app/build.gradle.kts`**
  Tambahkan `testImplementation(libs.junit)` di blok `dependencies { ... }`. (Tidak perlu mengubah `libs.versions.toml` karena `junit = "4.13.2"` sudah terdefinisi.)

- [ ] **Step 2: Tulis unit test yang gagal di `SilentWindowCalculatorTest.kt`**
  Kasus wajib yang diuji:
  - Jendela normal Subuh (`04:24`, `before=0`, `after=45`): `now` sebelum `04:23` → `null`, `04:23:01` (dalam grace 60s) → aktif, `05:08:59` → aktif, `05:09:00` → `null`.
  - Lintas tengah malam `Isha 23:50 + 60m`: saat `00:05` hari berikutnya (masuk lewat `days = listOf(yesterday, today, tomorrow)`), `findActiveWindow` tetap mengembalikan window `Isha` kemarin dan `evaluateUnmute` mengembalikan `RetryAt(unmuteTimeMs + 1_000L, ...)`.
  - Lintas tengah malam `Fajr 00:30` dengan `before=60m`: saat `23:40` hari sebelumnya, `findActiveWindow` mengembalikan window `Fajr` besok.
  - Deteksi hari Jumat berdasarkan tanggal `prayerTimeMs` (bukan jam sekarang): Kamis malam `21:00` saat menyusun jendela Dzuhur Jumat memakai `fridayBefore/fridayAfter`, sedangkan Dzuhur Kamis tetap memakai `dhuhrBefore/dhuhrAfter`.
  - `before=0, after=0`: window **tidak** dimasukkan ke hasil `buildWindows`, dan `isMuteAllowed` mengembalikan `false`.
  - Overlap Maghrib (`after=35m`) & Isya (`before=30m`): `evaluateUnmute` saat `now` di dalam jendela Isya mengembalikan `RetryAt(isyaWindow.unmuteTimeMs + 1_000L, ...)`.
  - Early-fire `ACTION_UNMUTE`: datang 10 detik sebelum `targetEndMs` → `RetryAt(targetEndMs + 1_000L, ...)`; datang 3 detik sebelum `targetEndMs` (dalam toleransi 5s) → `Proceed`.
  - Late-fire `ACTION_MUTE`: `now` sudah melewati `windowEndMs` → `isMuteAllowed` mengembalikan `false`.

- [ ] **Step 3: Jalankan test untuk memastikan gagal**
  Run: `.\gradlew.bat testDebugUnitTest --tests "com.cyberzilla.islamicwidget.SilentWindowCalculatorTest"`
  Expected: FAIL (class `SilentWindowCalculator` belum ada).

- [ ] **Step 4: Implementasikan `SilentWindowCalculator.kt`**
  Implementasi pure Kotlin menggunakan `java.time.Instant`, `java.time.DayOfWeek`, `java.time.ZoneId`. Pastikan saat `evaluateUnmute` mengecek window aktif lain, window yang sudah selesai dalam `earlyToleranceMs` (`w.unmuteTimeMs <= nowMs + earlyToleranceMs`) dianggap sudah berakhir agar tidak memicu retry tak berguna.

- [ ] **Step 5: Jalankan test & pastikan lulus**
  Run: `.\gradlew.bat testDebugUnitTest --tests "com.cyberzilla.islamicwidget.SilentWindowCalculatorTest"`
  Expected: PASS semua test.

---

### Task 2: Buat `DndController` + Manifest & Strings (`AutomaticZenRule` API 29+ & Full Policy API 26–28)

**Files:**
- Modify: `app/src/main/AndroidManifest.xml:29-38`
- Modify: `app/src/main/res/values/strings.xml`, `app/src/main/res/values-en/strings.xml`, `app/src/main/res/values-ar/strings.xml`
- Create: `app/src/main/java/com/cyberzilla/islamicwidget/DndController.kt`
- Test: `app/src/test/java/com/cyberzilla/islamicwidget/DndControllerTest.kt`

**Interfaces:**
- Consumes: `AdzanLogger` (via callback `logger` di adapter), `SharedPreferences("IslamicWidgetPrefs")`.
- Produces:
  - `data class SavedPolicy(val categories: Int, val callSenders: Int, val messageSenders: Int, val suppressedVisualEffects: Int, val conversationSenders: Int)`
  - `enum class DndMode { ZEN_RULE, LEGACY_POLICY, VIBRATE_FALLBACK }`
  - `enum class MuteOutcome { MUTED, ALREADY_MUTED_OR_DISMISSED, SKIPPED_NO_CHANGE, FAILED }`
  - `data class DndResult(val mode: DndMode, val outcome: MuteOutcome, val detail: String)`
  - `interface DndStateStore` (getter/setter sinkron untuk keys: `IS_MUTED_BY_APP_DND`, `IS_MUTED_BY_APP_RINGER`, `LAST_MUTE_TIMESTAMP`, `LAST_MUTED_WINDOW_KEY`, `ZEN_RULE_ID`, `ZEN_LEGACY_CLEANED`, `PREF_PREV_FILTER`, `PREF_PREV_POLICY_*`, `PREF_PREV_RINGER`, `PENDING_UNMUTE`, `IS_TEST_MODE_ACTIVE`)
  - `interface DndSystemAdapter` (wrapper tipis di atas `NotificationManager` & `AudioManager` + `sdkInt`: `hasDndAccess()`, `currentInterruptionFilter()`, `setInterruptionFilter(filter)`, `getPolicy()`, `setPolicy(policy)`, `getRingerMode()`, `setRingerMode(mode)`, `ensureZenRule(existingId, name)`, `setZenRuleActive(ruleId, active, summary)`, `cleanupLegacyImplicitRules(keepRuleId): List<String>`, `isZenRuleEnabled(ruleId): Boolean`, `log(event, detail)`)
  - `class DndStateMachine(private val store: DndStateStore, private val system: DndSystemAdapter)`:
    - `fun mute(windowKey: String, nowMs: Long, ruleName: String): DndResult`
    - `fun unmute(reason: String, force: Boolean = false): DndResult`
    - `fun isAppMuted(): Boolean`
    - `fun isWindowAlreadyHandled(windowKey: String): Boolean` (`store.lastMutedWindowKey == windowKey`)
    - `fun handleBootOrReconcile(activeWindowKey: String?, autoSilentEnabled: Boolean, isTestMode: Boolean, nowMs: Long, ruleName: String)`
  - `object DndController`: wrapper convenience berbasis `Context` yang memakai `SharedPreferencesDndStateStore` + `AndroidDndSystemAdapter` + `AdzanLogger`.
  - `const val EXTRA_PRAYER_ID = "PRAYER_ID"`
  - `const val EXTRA_WINDOW_START_MS = "WINDOW_START_MS"`
  - `const val EXTRA_WINDOW_END_MS = "WINDOW_END_MS"`
  - `const val EXTRA_IS_TEST = "IS_TEST"`
  - `const val EXTRA_FORCE_UNMUTE = "FORCE_UNMUTE"`
  - `const val ZEN_CONDITION_URI = "islamicwidget://auto-silent/active"`

- [ ] **Step 1: Tambahkan metadata `AUTOMATIC_ZEN_RULE` di `AndroidManifest.xml` dan string `zen_rule_name`**
  - Di `MainActivity` (`AndroidManifest.xml:29-38`), tambahkan:
    ```xml
    <meta-data
        android:name="android.service.zen.automatic.ruleType"
        android:value="@string/zen_rule_name" />
    <meta-data
        android:name="android.service.zen.automatic.ruleInstanceLimit"
        android:value="1" />
    <intent-filter>
        <action android:name="android.app.action.AUTOMATIC_ZEN_RULE" />
        <category android:name="android.intent.category.DEFAULT" />
    </intent-filter>
    ```
  - Tambahkan `<string name="zen_rule_name">...</string>`:
    - `values/strings.xml`: `"Waktu Sholat (Auto-Silent)"`
    - `values-en/strings.xml`: `"Prayer Time (Auto-Silent)"`
    - `values-ar/strings.xml`: `"وقت الصلاة (صامت تلقائي)"`
  - Pastikan tidak menyentuh `MainActivityAlias1..30` agar launcher icon dinamis tetap berjalan normal.

- [ ] **Step 2: Tulis unit test yang gagal di `DndControllerTest.kt`**
  Gunakan fake `DndStateStore` dan fake `DndSystemAdapter` (in-memory). Kasus wajib:
  - **API 35+ (`ZEN_RULE`):** Saat `currentInterruptionFilter == 2` (user sudah menyalakan Mode Tidur/DND), `mute()` membuat/memakai `ruleId` dan memanggil `setZenRuleActive(ruleId, true)` **tanpa** menyentuh `setInterruptionFilter()` atau `setPolicy()` global; `unmute()` memanggil `setZenRuleActive(ruleId, false)` dan mereset `IS_MUTED_BY_APP_DND = false` + `LAST_MUTED_WINDOW_KEY = null` (jika `clearDismissed = true`).
  - **API 35+ migrasi sekali:** Saat `ZEN_LEGACY_CLEANED == false`, `ensureZenRule` + `cleanupLegacyImplicitRules(keepRuleId)` dipanggil dan `ZEN_LEGACY_CLEANED` diset `true` setelah selesai; tidak diulang di panggilan berikutnya.
  - **API 35+ user dismiss manual:** Setelah `mute(windowKey = "1:100:200")`, jika user mematikan DND secara manual lalu `handleBootOrReconcile(activeWindowKey = "1:100:200", ...)` dipanggil lagi, `mute()` **tidak** dipanggil ulang karena `lastMutedWindowKey == "1:100:200"`. Saat masuk window berikutnya `"2:300:400"`, `mute()` kembali berjalan.
  - **API 29+ reboot di luar window:** `isMutedByAppDnd = true` (dipertahankan oleh `BootReceiver`), `activeWindowKey = null` → `handleBootOrReconcile()` langsung memanggil `unmute()` (`setZenRuleActive(ruleId, false)`).
  - **API 26–28 (`LEGACY_POLICY`):** `mute()` menyimpan **seluruh** field `SavedPolicy` (categories, callSenders, messageSenders, suppressedVisualEffects, conversationSenders) dan hanya menyetel `IS_MUTED_BY_APP_DND = true` **setelah** `setPolicy` + `setInterruptionFilter` tidak melempar exception. `unmute()` mengembalikan seluruh field `SavedPolicy` (bukan `(cat, 0, 0)`), dan jika `prevFilter == 2`, log **tidak** boleh menulis `"DND -> Normal"` melainkan nilai aktual `prevFilter=2`.
  - **API 26–28 exception saat `setPolicy`/`setInterruptionFilter`:** `mute()` mengembalikan `FAILED`, `IS_MUTED_BY_APP_DND` tetap `false`, dan error dicatat ke log adapter.
  - **Fallback Vibrate (tanpa izin DND):**
    - Jika `ringerMode == RINGER_MODE_NORMAL` → set `VIBRATE`, simpan `PREF_PREV_RINGER`, set `IS_MUTED_BY_APP_RINGER = true`, set `LAST_MUTE_TIMESTAMP` & `LAST_MUTED_WINDOW_KEY`.
    - Jika `ringerMode == RINGER_MODE_VIBRATE` → tidak mengubah ringer, `IS_MUTED_BY_APP_RINGER` tetap `false`, tetapi tetap mencatat `LAST_MUTED_WINDOW_KEY` agar tidak looping reschedule.
    - Jika `ringerMode == RINGER_MODE_SILENT` dan `setRingerMode` melempar `SecurityException` → `FAILED`, log error, tetap catat `LAST_MUTED_WINDOW_KEY`.
  - **`autoSilentEnabled == false` saat `isAppMuted() == true`:** `handleBootOrReconcile()` langsung memanggil `unmute(force = true)`.
  - **`isZenRuleEnabled(ruleId) == false` (user menonaktifkan rule di Settings Android):** `mute()` mencatat `SKIPPED_NO_CHANGE` di log tanpa crash dan tanpa memaksa menimpa status enabled user.

- [ ] **Step 3: Jalankan test untuk memastikan gagal**
  Run: `.\gradlew.bat testDebugUnitTest --tests "com.cyberzilla.islamicwidget.DndControllerTest"`
  Expected: FAIL (class belum ada).

- [ ] **Step 4: Implementasikan `DndController.kt`**
  Detail implementasi Android API di `AndroidDndSystemAdapter`:
  - **API 29+ (`Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q`):**
    - `ZenPolicy`:
      ```kotlin
      ZenPolicy.Builder()
          .allowAlarms(true)
          .allowMedia(true)
          .allowCalls(ZenPolicy.PEOPLE_TYPE_NONE)
          .allowMessages(ZenPolicy.PEOPLE_TYPE_NONE)
          .allowReminders(false)
          .allowEvents(false)
          .allowRepeatCallers(false)
          .allowConversations(ZenPolicy.CONVERSATION_SENDERS_NONE) // jika SDK >= R (30)
          .build()
      ```
      *(Verifikasi: `allowAlarms(Boolean)` & `allowMedia(Boolean)` sesuai API Android resmi; `allowConversations` diguard `SDK_INT >= Build.VERSION_CODES.R`.)*
    - Membangun `AutomaticZenRule`:
      - `SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE` (34): pakai `AutomaticZenRule.Builder(name, conditionUri).setConfigurationActivity(ComponentName(context, MainActivity::class.java)).setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY).setZenPolicy(zenPolicy).setEnabled(true)` (+ `.setType(AutomaticZenRule.TYPE_SCHEDULE_TIME)` pada API 34+, + `.setTriggerDescription(...)` jika API 35+).
      - `SDK_INT in Q..TIRAMISU` (29–33): pakai constructor 7-arg `AutomaticZenRule(name, null, ComponentName(context, MainActivity::class.java), conditionUri, zenPolicy, NotificationManager.INTERRUPTION_FILTER_PRIORITY, true)`.
    - Simpan `ruleId` hasil `nm.addAutomaticZenRule(rule)` ke `ZEN_RULE_ID`. Jika `ZEN_RULE_ID` sudah tersimpan dan masih ada di `nm.getAutomaticZenRule(id)`, panggil `nm.updateAutomaticZenRule(id, rule)` **hanya** jika policy/name perlu disegarkan — dan **hormati** `existingRule.isEnabled` (jangan nyalakan kembali jika user mematikan rule di Settings).
    - Toggle state dengan `nm.setAutomaticZenRuleState(ruleId, condition)`:
      - `SDK_INT >= 35` (`VANILLA_ICE_CREAM`): gunakan constructor 4-arg `Condition(uri, summary, state, Condition.SOURCE_SCHEDULE)`.
      - `SDK_INT in 29..34`: gunakan constructor 3-arg `Condition(uri, summary, state)`.
    - `cleanupLegacyImplicitRules(keepRuleId)`: pada `SDK_INT >= 35`, iterasi `nm.automaticZenRules.entries`; untuk setiap entry dengan `key != keepRuleId` dan `value.conditionId != conditionUri`, coba `nm.removeAutomaticZenRule(key)` dalam `try/catch` dan catat id/nama yang dihapus ke log. Jika sebelumnya `IS_MUTED_BY_APP_DND` atau ada rule lama yang tak bisa dihapus, fallback `try { nm.setInterruptionFilter(INTERRUPTION_FILTER_ALL) } catch (_: Exception) {}` sekali saja saat migrasi.
  - **API 26–28 (`< Q`):**
    - Backup `NotificationManager.Policy` lengkap (`priorityCategories`, `priorityCallSenders`, `priorityMessageSenders`, `suppressedVisualEffects`; `priorityConversationSenders` tidak ada di API < 30).
    - Terapkan `alarmSafePolicy` (`PRIORITY_CATEGORY_ALARMS or PRIORITY_CATEGORY_MEDIA` untuk API >= 28, `PRIORITY_CATEGORY_ALARMS` untuk API 26–27) lalu `setInterruptionFilter(INTERRUPTION_FILTER_PRIORITY)`.
    - Set `IS_MUTED_BY_APP_DND = true` dan `LAST_MUTE_TIMESTAMP` **hanya** jika panggilan di atas berhasil tanpa exception.
    - Saat `unmute()`, restore `Policy(cat, callSenders, messageSenders, suppressedVisualEffects)` dan `setInterruptionFilter(prevFilter)`, lalu log `prevFilter` dan `afterFilter` aktual (bukan string statis `"DND -> Normal"`).
  - **Logging wajib** di semua jalur: `api=... mode=... prevFilter=... currentFilter=... ruleId=... windowKey=... detail=...`.

- [ ] **Step 5: Jalankan test & pastikan lulus**
  Run: `.\gradlew.bat testDebugUnitTest --tests "com.cyberzilla.islamicwidget.DndControllerTest"`
  Expected: PASS semua test.

---

### Task 3: Perbarui `PrayerScheduler` & `SilentModeReceiver`

**Files:**
- Modify: `app/src/main/java/com/cyberzilla/islamicwidget/PrayerScheduler.kt`
- Modify: `app/src/main/java/com/cyberzilla/islamicwidget/SilentModeReceiver.kt`

**Interfaces:**
- Consumes: `SilentWindowCalculator`, `DndController`, `AdzanLogger`, `SettingsManager`.
- Produces:
  - `PrayerScheduler.buildThreeDayWindows(context: Context, settings: SettingsManager): List<PrayerWindow>` (helper dipakai bersama oleh `PrayerScheduler`, `SilentModeReceiver`, dan `AdzanService` agar nol duplikasi).
  - `PrayerScheduler.scheduleUnmuteRetry(context: Context, triggerAtMs: Long, prayerId: Int, windowEndMs: Long)` (RequestCode `RC_UNMUTE_RETRY = 20099`).
  - `PrayerScheduler.cancelDailyAlarms(context: Context)` (membatalkan `RC_DAILY_MIDNIGHT=50000`, `RC_DAILY_MAGHRIB=50001`, `RC_DAILY_FAJR=50002`).

- [ ] **Step 1: Refactor `PrayerScheduler.kt`**
  - Tambah helper `buildThreeDayWindows(context, settings)` yang menghitung `yesterdayPT`, `todayPT`, `tomorrowPT` (masing-masing dibungkus `try/catch`) lalu memanggil `SilentWindowCalculator.buildWindows(...)`.
  - Perluas `fingerprint` agar mencakup: `today`, `roundedLat`, `roundedLon`, `calculationMethod`, `todayPT` epoch×5, `isAutoSilentEnabled`, serta seluruh `before`/`after` (12 int).
  - Dalam `scheduleAllPrayers()`:
    - Ganti pengecekan manual `for ((todayTime, tomorrowTime, id) in prayerPairs)` dengan `SilentWindowCalculator` (tetap menjadwalkan adzan/wakeup seperti biasa, dan untuk MUTE/UNMUTE lewati jika `muteTimeMillis >= unmuteTimeMillis`).
    - Gunakan `val now = System.currentTimeMillis()` tunggal (hapus `Date().time` di `L430`).
    - Sertakan extras `EXTRA_PRAYER_ID`, `EXTRA_WINDOW_START_MS`, `EXTRA_WINDOW_END_MS` pada PendingIntent `ACTION_MUTE` dan `ACTION_UNMUTE`.
    - Log `SecurityException` & `Exception` di `scheduleDailyUpdate()` dan `scheduleSilentMode()` ke `AdzanLogger.log(...)` (selain `Log.e`).
    - **Rekonsiliasi sinkron (hapus double broadcast!):**
      - Hapus blok `sendBroadcast(ACTION_MUTE)` dan `sendBroadcast(ACTION_UNMUTE)` serta penghapusan `IS_MUTED_BY_APP_DND` di `scheduleSilentMode()` (`L444-L453`) dan `scheduleAllPrayers()` (`L247-L274`) maupun `checkAndEnforceSilentWindow()` (`L319-L353`).
      - Panggil langsung `DndController.reconcile(...)`:
        - Jika `!settings.isAutoSilentEnabled && !isTestMode && DndController.isAppMuted(context)` → `DndController.unmute(context, reason = "auto_silent_disabled", force = true)`.
        - Jika `activeWindow != null && settings.isAutoSilentEnabled && !isTestMode`: jika `!DndController.isWindowAlreadyHandled(context, activeWindow.key)` → `DndController.mute(context, activeWindow.key, now)`. *(Jika sudah ditangani di window ini, jangan re-assert DND agar tidak melawan override manual user!)*
        - Jika `activeWindow == null && DndController.isAppMuted(context) && !isTestMode && !settings.isAdzanPlaying` (menghormati `muteCooldownMs` hanya untuk window yang baru saja mulai, bukan setelah jendela berakhir!) → `DndController.unmute(context, reason = "outside_silent_window", force = false)`.
      - Karena eksekusi bersifat sinkron, `checkAndEnforceSilentWindow()` tidak lagi memicu reschedule ganda dengan flag stale.
    - Tambah `scheduleUnmuteRetry(context, triggerAtMs, prayerId, windowEndMs)` memakai `AlarmManager.setAlarmClock(...)` (fallback `setExactAndAllowWhileIdle` bila `SecurityException`) dan log ke `AdzanLogger`.
    - Tambah `cancelDailyAlarms(context)`.

- [ ] **Step 2: Refactor `SilentModeReceiver.kt`**
  - Hapus method duplikat `isInsideAnySilentWindow()`, `executeMute()`, dan `executeUnmute()` yang lama; delegasikan ke `DndController` & `PrayerScheduler.buildThreeDayWindows()`.
  - `ACTION_PLAY_ADZAN`:
    - Izinkan jika `settings.isAdzanEnabledForPrayer(prayerIdForLog)` **atau** `(intent.getBooleanExtra(DndController.EXTRA_IS_TEST, false) && prayerIdForLog == 99)` agar Developer Mode test benar-benar bisa memutar adzan tanpa merusak guard sholat `1..5`.
  - `ACTION_WAKE_UP`:
    - **Selalu** ambil `PreAdzanCpuWake` (`PARTIAL_WAKE_LOCK`, `30_000L`, `setReferenceCounted(false)`) di luar blok `if (!pm.isInteractive)` agar bila layar dikunci pada jeda `T-5s..T=0s`, CPU tetap hidup sampai `AdzanService` start. `PreAdzanScreenWake` tetap hanya diambil jika `!pm.isInteractive`.
  - `ACTION_MUTE`:
    - Cek `isTest = intent.getBooleanExtra(DndController.EXTRA_IS_TEST, false)`.
    - Cek `if (!settings.isAutoSilentEnabled && !isTest)` → log `MUTE_SKIPPED`, return.
    - Ambil `windowStartMs` & `windowEndMs` dari extras. Jika keduanya > 0, validasi `SilentWindowCalculator.isMuteAllowed(now, windowStartMs, windowEndMs)`: bila `false` (telat melewati akhir window atau `before=0, after=0`), log `MUTE_SKIPPED` dengan `now/start/end`, return.
    - Bangun `windowKey = if (isTest) "TEST:$windowStartMs:$windowEndMs" else "$prayerId:$windowStartMs:$windowEndMs"`.
    - Log `MUTE_EXECUTED: ACTION_MUTE diterima (windowKey=...)`, lalu panggil `DndController.mute(context, windowKey, now)`.
  - `ACTION_UNMUTE`:
    - Ambil `force = intent.getBooleanExtra(DndController.EXTRA_FORCE_UNMUTE, false)`, `isTest = intent.getBooleanExtra(DndController.EXTRA_IS_TEST, false)`, `prayerId`, `windowEndMs`.
    - Jika `settings.isAdzanPlaying && !force`: set `PENDING_UNMUTE = true` dengan `commit()`, log `UNMUTE_DEFERRED`, return.
    - Jika `!force && !isTest`:
      - Hitung `windows = PrayerScheduler.buildThreeDayWindows(context, settings)`.
      - Evaluasi `SilentWindowCalculator.evaluateUnmute(now, windows, windowEndMs)`.
      - Jika `UnmuteDecision.RetryAt(triggerAtMs, reason)` → panggil `PrayerScheduler.scheduleUnmuteRetry(context, triggerAtMs, prayerId, triggerAtMs - 1_000L)`, log `UNMUTE_DEFERRED` beserta waktu retry, return!
    - Panggil `DndController.unmute(context, reason = if (force) "forced" else if (isTest) "test_end" else "alarm", force = force)`. *(Penting: pada API 29+, `DndController.unmute()` tetap memastikan `Condition.STATE_FALSE` terkirim walau flag prefs sempat out-of-sync, tidak langsung return tanpa cek!)*

- [ ] **Step 3: Verifikasi kompilasi + unit test**
  Run: `.\gradlew.bat testDebugUnitTest compileDebugKotlin`
  Expected: BUILD SUCCESSFUL, 0 error.

---

### Task 4: Perbaiki `AdzanService`, `BootReceiver`, `MainActivity`, `SettingsManager`, dan `DeveloperModeHelper`

**Files:**
- Modify: `app/src/main/java/com/cyberzilla/islamicwidget/AdzanService.kt:69-112,255-346,461-529,606-697`
- Modify: `app/src/main/java/com/cyberzilla/islamicwidget/BootReceiver.kt:16-38`
- Modify: `app/src/main/java/com/cyberzilla/islamicwidget/MainActivity.kt:168-215,1240-1264,1298-1376`
- Modify: `app/src/main/java/com/cyberzilla/islamicwidget/SettingsManager.kt:219-292`
- Modify: `app/src/main/java/com/cyberzilla/islamicwidget/DeveloperModeHelper.kt:130-252`

- [ ] **Step 1: Perbaiki dead code `PENDING_UNMUTE` di `AdzanService.kt`**
  - Tambah enum privat `StopReason { NONE, NATURAL_COMPLETION, SAFETY_TIMEOUT, AUDIO_FOCUS_LOSS, USER_INTERRUPT }` dan field `@Volatile private var stopReason = StopReason.NONE`.
  - Di `fadeOutAndStop(reason: StopReason)`, simpan `if (stopReason == StopReason.NONE) stopReason = reason`.
    - `setOnCompletionListener` → `fadeOutAndStop(StopReason.NATURAL_COMPLETION)`
    - `safetyRunnable` → `fadeOutAndStop(StopReason.SAFETY_TIMEOUT)`
    - `AUDIOFOCUS_LOSS` / `!isAdzanStillRelevant()` → `fadeOutAndStop(StopReason.AUDIO_FOCUS_LOSS)`
    - `ACTION_FADE_OUT`, `onMediaButtonEvent`, `onStop`, `onPause`, `volumeProvider`, `volumeReceiver`, `volumeObserver` → `fadeOutAndStop(StopReason.USER_INTERRUPT)`
  - Hapus method duplikat `isStillInsideSilentWindow()`; di `onDestroy()` saat `PENDING_UNMUTE == true`:
    - Panggil `PrayerScheduler.buildThreeDayWindows(this, SettingsManager(this))` dan `SilentWindowCalculator.isInsideAnyWindow(now, windows)`.
    - Jika masih di dalam window → clear `PENDING_UNMUTE` (`commit()`), log bahwa alarm `UNMUTE` terjadwal akan menangani.
    - Jika **sudah di luar window** → **selalu** jalankan `DndController.unmute(this, reason = "pending_unmute_$stopReason", force = false)` (baik `NATURAL_COMPLETION`, `SAFETY_TIMEOUT`, `AUDIO_FOCUS_LOSS`, maupun `USER_INTERRUPT`), karena jendela sholat memang sudah berakhir!

- [ ] **Step 2: Perbaiki `BootReceiver.kt`**
  - Hapus `.putBoolean("IS_MUTED_BY_APP_DND", false)` dan `.putBoolean("IS_MUTED_BY_APP_RINGER", false)` dari `prefs.edit()` (`L29-L30`).
  - Tetap bersihkan state volatil (`isAdzanPlaying = false`, `adzanPlayStartTime = 0L`, `PENDING_UNMUTE = false`, `IS_TEST_MODE_ACTIVE = false`, remove `LAST_SCHEDULE_FINGERPRINT`) dengan `commit()`.
  - Panggil `PrayerScheduler.ensureScheduled(context)` yang akan menjalankan `DndController.reconcile(...)` lintas 3 hari (jika boot terjadi setelah jendela Subuh seperti `05:11:04` di log, DND langsung di-unmute!).

- [ ] **Step 3: Perbaiki `SettingsManager.kt`**
  - Perluas `cancelAllSilentAlarms()` untuk juga membatalkan:
    - `RC_WAKEUP = 40000 + id` (`ACTION_WAKE_UP`)
    - `RC_UNMUTE_RETRY = 20099` (`ACTION_UNMUTE`)
    - `RC_TEST_WAKEUP = 9904` (`ACTION_WAKE_UP`)
  - Tambah log `AdzanLogger` jika terjadi exception (bukan hanya `Log.e`).
  - Di `restoreDefaults()`, pastikan `DndController.unmute(context, reason = "restore_defaults", force = true)` sudah dipanggil *sebelum* `prefs.edit().clear()` (aman juga dipanggil idempoten bila caller sudah memanggil).

- [ ] **Step 4: Perbaiki `MainActivity.kt`**
  - Di `performActualSave()` (`L1240-L1264`): panggil `PrayerScheduler.scheduleAllPrayers(this, forceReschedule = true)` dan `PrayerScheduler.scheduleDailyUpdate(this)` **tanpa syarat `ids.isNotEmpty()`** (broadcast widget tetap di dalam `if (ids.isNotEmpty())`).
  - Di `btn_restore` (`L1304-L1312`): panggil `DndController.unmute(this, reason = "reset_button", force = true)` terlebih dahulu, lalu `cancelAllScheduledAlarms()`, lalu `settingsManager.restoreDefaults()`, lalu `loadSettingsToUI()`, lalu `saveSettingsQuietly()`.
  - Di `cancelAllScheduledAlarms()` (`L1341-L1376`): delegasikan ke `settingsManager.cancelAllSilentAlarms()`, `PrayerScheduler.cancelDailyAlarms(this)`, serta cancel quote alarm `1001`.
  - Di `onCreate()` / `onNewIntent()`: aman terhadap `intent?.action == NotificationManager.ACTION_AUTOMATIC_ZEN_RULE` (tidak perlu Activity baru; tampilkan settings utama dan boleh scroll ke kartu DND bila diinginkan).
  - Pastikan `switch_auto_silent` saat dimatikan tetap memicu `saveSettingsQuietly()` → `performActualSave()` → `PrayerScheduler.scheduleAllPrayers(..., forceReschedule = true)` → `DndController.unmute(force = true)`.

- [ ] **Step 5: Perbaiki `DeveloperModeHelper.kt`**
  - Pada `scheduleDeveloperTest()`: sertakan `EXTRA_IS_TEST = true` pada `adzanIntent`, serta `EXTRA_IS_TEST = true`, `EXTRA_WINDOW_START_MS = muteMillis`, `EXTRA_WINDOW_END_MS = unmuteMillis` pada `muteIntent` & `unmuteIntent` (dan `EXTRA_PRAYER_ID = 99`). Jika `beforeMins == 0`, jangan jadwalkan `ACTION_MUTE`.
  - Pada `cancelDeveloperTest()`: panggil `DndController.unmute(activity, reason = "dev_test_cancelled", force = true)` bila `DndController.isAppMuted(activity)`, dan hapus `LAST_MUTED_WINDOW_KEY` milik test.

- [ ] **Step 6: Jalankan seluruh unit test & build debug**
  Run: `.\gradlew.bat testDebugUnitTest compileDebugKotlin`
  Expected: BUILD SUCCESSFUL, seluruh unit test lulus tanpa error.

---

### Task 5: Perkuat Ketahanan Adzan saat Sleep / Layar Mati & Anti-Interrupt (`AdzanService.kt`)

**Files:**
- Modify: `app/src/main/java/com/cyberzilla/islamicwidget/AdzanService.kt:63-265,306-389,402-605,699-710`

**Interfaces:**
- Consumes: `AdzanLogger` (termasuk `AdzanLogger.Event.AUDIO_FOCUS_CHANGE` yang sudah ada), `PowerManager`, `MediaSessionCompat`, `AudioManager`.
- Produces: Tidak ada API publik baru; menjaga fitur stop via swipe notifikasi dan tombol volume hardware tetap bekerja, sambil menghilangkan pemicu stop palsu & blind spot diagnostik saat layar mati / sleep.

- [ ] **Step 1: Perkuat WakeLock & kategori notifikasi**
  - Sebelum membuat `serviceWakeLock` baru di `onStartCommand()`, release instance lama jika masih `isHeld` agar tidak bocor saat `onStartCommand()` dipanggil ulang.
  - Set `serviceWakeLock?.setReferenceCounted(false)` dan perpanjang durasi dari `6 * 60 * 1000L` ke `MAX_SERVICE_DURATION_MS` (`15 * 60 * 1000L`).
  - Set `screenWakeLock?.setReferenceCounted(false)`; pada blok `catch` kegagalan acquire `serviceWakeLock` atau `screenWakeLock`, catat juga ke `AdzanLogger.log(this, AdzanLogger.Event.SCREEN_WAKE, "Gagal acquire ...")` (bukan `Log.e` saja).
  - Pada builder notifikasi (`L221`), ubah `.setCategory(NotificationCompat.CATEGORY_EVENT)` menjadi `.setCategory(NotificationCompat.CATEGORY_ALARM)` (tetap `setBypassDnd(true)` di channel).

- [ ] **Step 2: Perketat filter `MediaSessionCompat.Callback`, `volumeReceiver`, dan `MediaPlayer`**
  - Pada `onMediaButtonEvent()` (`L186-L200`): hanya hentikan adzan untuk `keyCode` yang memang aksi stop/pause eksplisit (`KeyEvent.KEYCODE_MEDIA_STOP`, `KeyEvent.KEYCODE_MEDIA_PAUSE`, `KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE`, `KeyEvent.KEYCODE_HEADSETHOOK`). Abaikan `keyCode` lain (mis. `KEYCODE_MEDIA_PLAY` atau event tombol Bluetooth tak relevan) sambil dicatat ke `AdzanLogger`.
  - Pada `onStop()` & `onPause()` (`L201-L208`): catat juga `isInteractive=${pm.isInteractive}` dan info paket controller (`mediaSession?.currentControllerInfo?.packageName`) di `AdzanLogger.logAdzanInterrupted(...)` agar bila sleep/Bluetooth memicu `onPause`/`onStop`, sumber pastinya langsung terlihat di log. *(Catatan: `setPlaybackToRemote(volumeProvider)` tetap dipertahankan agar stop via tombol volume hardware tetap bekerja, dan tambahkan `isInteractive` pada pesan log `Volume hardware button`.)*
  - Pada `volumeReceiver` (`L495`): hapus `|| streamType == AudioManager.STREAM_RING` sehingga hanya `AudioManager.STREAM_ALARM` yang dapat menghentikan adzan.
  - Pada `playAdzan()` (`L409-L467`): tambahkan `setOnErrorListener { _, what, extra -> ...; true }` yang mencatat `AdzanLogger.log(this@AdzanService, AdzanLogger.Event.ADZAN_ERROR, "MediaPlayer error what=$what extra=$extra isInteractive=${pm.isInteractive}")`, lalu memanggil `stopSelf()` (mengembalikan `true` agar **tidak** jatuh ke `OnCompletionListener` dan salah tercatat sebagai `ADZAN_COMPLETED`).
  - Pada `isAdzanStillRelevant()` (`L372-L388`):
    - Gunakan tanggal dari `prayerTimeInMillis` (bukan `LocalDate.now()`) untuk menentukan `isFriday`.
    - Terapkan batas minimum `val effectiveAfterMin = maxOf(afterMinutes, 6)` sehingga saat `after = 0..3` menit dan terjadi `AUDIOFOCUS_GAIN` / `MEDIA_INFO_AUDIO_NOT_PLAYING`, adzan tidak langsung dipotong sebelum selesai.

- [ ] **Step 3: Tambahkan diagnostic logging sleep / audio focus & perbaiki `updatePlaybackState()`**
  - Daftarkan `screenStateReceiver` dinamis (`Intent.ACTION_SCREEN_OFF`, `Intent.ACTION_SCREEN_ON`) di `onStartCommand()` (guard agar tidak register dua kali; unregister di `onDestroy()`) untuk mencatat status layar beserta `mediaPlayer?.isPlaying` dan `currentPosition` ke `AdzanLogger.Event.SCREEN_WAKE`.
  - Di `audioFocusListener` (`L309-L347`), catat `AUDIOFOCUS_GAIN`, `AUDIOFOCUS_LOSS_TRANSIENT`, `AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK` (tetap diabaikan!), dan `AUDIOFOCUS_LOSS` ke `AdzanLogger.Event.AUDIO_FOCUS_CHANGE` beserta `isInteractive`.
  - Di `MEDIA_INFO_AUDIO_NOT_PLAYING` (`L437-L459`), catat ke `AdzanLogger.Event.AUDIO_FOCUS_CHANGE` saat terdeteksi dan hasil force-restart (berhasil/gagal).
  - Di `updatePlaybackState()` (`L699-L710`): baca `val playing = try { mediaPlayer?.isPlaying == true } catch (_: Exception) { false }` lalu kirim `PlaybackStateCompat.STATE_PLAYING` jika `playing`, selain itu `STATE_PAUSED` (dan di `playbackUpdateRunnable`, catat 1 log peringatan ke `AdzanLogger` bila `!playing && !isFadingOut`).

- [ ] **Step 4: Jalankan seluruh unit test & build debug**
  Run: `.\gradlew.bat testDebugUnitTest assembleDebug`
  Expected: BUILD SUCCESSFUL, seluruh unit test lulus, APK debug ter-compile bersih tanpa error.

---

### Task 6: Verifikasi Akhir & Checklist Uji di Perangkat Nyata

**Files:** (tidak ada perubahan kode — verifikasi saja)

- [ ] **Step 1: Audit diff menyeluruh**
  Run: `git status --short; git diff --stat`
  Pastikan tidak ada perubahan tak disengaja di file astronomi/UI lain dan pastikan `allowAlarms` + `allowMedia` tetap ada di `DndController.kt`, serta `AUDIOFOCUS_LOSS_TRANSIENT` tetap diabaikan dan `setPlaybackToRemote(volumeProvider)` tetap utuh di `AdzanService.kt`.

- [ ] **Step 2: Checklist uji perangkat nyata (khususnya Android 15/16 / HyperOS/MIUI)**
  1. **Skenario Subuh dengan DND malam sudah aktif sebelum Subuh:** Nyalakan DND manual / Mode Tidur sebelum jadwal test → biarkan `ACTION_MUTE` lalu `ACTION_UNMUTE` jalan → pastikan di Settings Android muncul rule *"Waktu Sholat (Auto-Silent)"* yang beralih aktif → nonaktif; cek log `MUTE_EXECUTED` dan `UNMUTE_EXECUTED` menampilkan `mode=ZEN_RULE`, `ruleId`, `currentFilter`, tanpa exception.
  2. **Skenario normal Subuh (DND OFF sebelum Subuh):** Jadwalkan test via Developer Mode (`before=1`, `after=1`, lalu `before=0`, `after=1`) dengan layar mati → adzan tidak terpause sampai selesai, DND aktif lalu otomatis mati setelah `after=1` menit.
  3. **Skenario tekan tombol Power / layar mati saat adzan bermain:** Mulai test adzan → langsung tekan tombol Power agar layar mati & biarkan 4–5 menit → pastikan adzan tetap berbunyi penuh; cek log `SCREEN_OFF`/`SCREEN_ON`, `MEDIA_INFO_AUDIO_NOT_PLAYING`, dan `AUDIO_FOCUS_CHANGE` (pastikan tidak ada stop palsu dari `onPause`/`onStop`/`STREAM_RING`/`isAdzanStillRelevant`).
  4. **Skenario reboot setelah jendela selesai:** Saat DND sedang aktif oleh app di tengah jendela test, reboot HP atau tunggu melewati `windowEnd`, nyalakan kembali → cek `BootReceiver` + `PrayerScheduler` langsung mematikan rule DND app.
  5. **Skenario `after` lebih pendek dari adzan + swipe notifikasi:** `before=0`, `after=1`, tunggu adzan bunyi → swipe notifikasi di menit ke-2 (setelah `windowEnd`) → pastikan DND langsung mati (tidak nyangkut).
  6. **Skenario tanpa widget:** Hapus semua widget dari home screen → ubah toggle Auto-Silent & slider `before`/`after` → pastikan alarm tetap ter-update dan toggle OFF / Reset langsung mematikan DND.
  7. **Skenario migrasi dari v1.7.1:** Install di atas build v1.7.1 → cek log menampilkan cleanup implicit rule lama (jika ada) hanya 1 kali.
  8. **Skenario tanpa izin DND:** Cabut izin DND → cek fallback Vibrate tidak looping saat HP sudah mode Vibrate dan tidak crash saat mode Silent.

- [ ] **Step 3: Review log hasil uji**
  Buka `Documents/IslamicWidget/adzan_log_*.txt` setelah 1 siklus penuh (termasuk Subuh). Pastikan tidak ada `FAILED`, tidak ada `UNMUTE_DEFERRED` tanpa retry, status `filterBefore`/`filterAfter` sesuai kenyataan, dan jika masih ada gangguan saat sleep, penyebab eksaknya (`SCREEN_OFF`, `AUDIO_FOCUS_CHANGE`, `onPause`/`onStop` controller, atau `ADZAN_ERROR`) sudah terlihat jelas di log.
