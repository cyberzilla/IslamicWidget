package com.cyberzilla.islamicwidget

import android.app.AutomaticZenRule
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.SharedPreferences
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.service.notification.Condition
import android.service.notification.ZenPolicy
import android.util.Log
import androidx.annotation.RequiresApi

data class SavedPolicy(
    val categories: Int,
    val callSenders: Int,
    val messageSenders: Int,
    val suppressedVisualEffects: Int,
    val conversationSenders: Int
)

enum class DndMode { ZEN_RULE, LEGACY_POLICY, VIBRATE_FALLBACK }

enum class MuteOutcome { MUTED, ALREADY_MUTED_OR_DISMISSED, SKIPPED_NO_CHANGE, FAILED }

data class DndResult(val mode: DndMode, val outcome: MuteOutcome, val detail: String)

object DndConstants {
    const val FILTER_ALL = 1
    const val FILTER_PRIORITY = 2
    const val RINGER_SILENT = 0
    const val RINGER_VIBRATE = 1
    const val RINGER_NORMAL = 2
    const val API_ZEN_RULE_MIN = 29
    const val API_IMPLICIT_ZEN_RULE = 35
}

interface DndStateStore {
    var isMutedByAppDnd: Boolean
    var isMutedByAppRinger: Boolean
    var lastMuteTimestampMs: Long
    var lastMutedWindowKey: String?
    var zenRuleId: String?
    var isZenLegacyCleaned: Boolean
    var prevFilter: Int
    var prevPolicy: SavedPolicy?
    var prevRinger: Int
    var pendingUnmute: Boolean
    var isTestModeActive: Boolean
}

interface DndSystemAdapter {
    val sdkInt: Int
    fun hasDndAccess(): Boolean
    fun currentInterruptionFilter(): Int
    fun setInterruptionFilter(filter: Int)
    fun getPolicy(): SavedPolicy?
    fun setPolicy(policy: SavedPolicy)
    fun getRingerMode(): Int
    fun setRingerMode(mode: Int)
    fun ensureZenRule(existingId: String?, name: String): String?
    fun setZenRuleActive(ruleId: String, active: Boolean, summary: String): Boolean
    fun cleanupLegacyImplicitRules(keepRuleId: String?): List<String>
    fun isZenRuleEnabled(ruleId: String): Boolean
    fun log(eventName: String, detail: String)
}

/**
 * Pure state machine governing DND (AutomaticZenRule on API 29+, full Policy backup on API 26-28)
 * and Vibrate fallback when DND permission is missing.
 */
class DndStateMachine(
    private val store: DndStateStore,
    private val system: DndSystemAdapter
) {
    fun isAppMuted(): Boolean = store.isMutedByAppDnd || store.isMutedByAppRinger

    fun isWindowAlreadyHandled(windowKey: String): Boolean =
        windowKey.isNotEmpty() && store.lastMutedWindowKey == windowKey

    fun mute(windowKey: String, nowMs: Long, ruleName: String): DndResult {
        if (isWindowAlreadyHandled(windowKey)) {
            val mode = currentPreferredMode()
            val detail = "Skipped duplicate/dismissed window=$windowKey api=${system.sdkInt} mode=$mode"
            system.log("MUTE_SKIPPED", detail)
            return DndResult(mode, MuteOutcome.ALREADY_MUTED_OR_DISMISSED, detail)
        }

        return if (!system.hasDndAccess()) {
            muteWithVibrateFallback(windowKey, nowMs)
        } else if (system.sdkInt >= DndConstants.API_ZEN_RULE_MIN) {
            muteWithZenRule(windowKey, nowMs, ruleName)
        } else {
            muteWithLegacyPolicy(windowKey, nowMs)
        }
    }

    fun unmute(reason: String, force: Boolean = false): DndResult {
        val hasAccess = system.hasDndAccess()
        val mode = currentPreferredMode()

        if (!hasAccess) {
            val ringerResult = restoreRingerIfNeeded()
            store.isMutedByAppDnd = false
            store.pendingUnmute = false
            store.isTestModeActive = false
            store.lastMutedWindowKey = null
            val detail = "Unmute tanpa izin DND reason=$reason ringer=$ringerResult api=${system.sdkInt}"
            system.log("UNMUTE_EXECUTED", detail)
            return DndResult(DndMode.VIBRATE_FALLBACK, MuteOutcome.SKIPPED_NO_CHANGE, detail)
        }

        return if (system.sdkInt >= DndConstants.API_ZEN_RULE_MIN) {
            unmuteWithZenRule(reason, force)
        } else {
            unmuteWithLegacyPolicy(reason, force)
        }
    }

    fun handleBootOrReconcile(
        activeWindowKey: String?,
        autoSilentEnabled: Boolean,
        isTestMode: Boolean,
        isAdzanPlaying: Boolean,
        nowMs: Long,
        ruleName: String
    ): DndResult? {
        if (isTestMode) return null

        if (!autoSilentEnabled) {
            return if (isAppMuted()) {
                unmute(reason = "auto_silent_disabled", force = true)
            } else {
                null
            }
        }

        if (activeWindowKey != null) {
            return if (!isWindowAlreadyHandled(activeWindowKey)) {
                mute(activeWindowKey, nowMs, ruleName)
            } else {
                null
            }
        }

        return if (isAppMuted() && !isAdzanPlaying) {
            unmute(reason = "outside_silent_window", force = false)
        } else {
            null
        }
    }

    private fun currentPreferredMode(): DndMode {
        return if (!system.hasDndAccess()) {
            DndMode.VIBRATE_FALLBACK
        } else if (system.sdkInt >= DndConstants.API_ZEN_RULE_MIN) {
            DndMode.ZEN_RULE
        } else {
            DndMode.LEGACY_POLICY
        }
    }

    private fun runOneTimeLegacyCleanup(keepRuleId: String?) {
        if (system.sdkInt < DndConstants.API_IMPLICIT_ZEN_RULE || store.isZenLegacyCleaned) return
        try {
            val cleaned = system.cleanupLegacyImplicitRules(keepRuleId)
            store.isZenLegacyCleaned = true
            system.log(
                "UNMUTE_EXECUTED",
                "Migrasi API 35+: cleanup implicit rules selesai keepRuleId=$keepRuleId removed=$cleaned"
            )
        } catch (e: Exception) {
            system.log(
                "MUTE_SKIPPED",
                "Migrasi API 35+: gagal cleanup implicit rules keepRuleId=$keepRuleId err=${e.message}"
            )
        }
    }

    private fun muteWithZenRule(windowKey: String, nowMs: Long, ruleName: String): DndResult {
        val filterBefore = safeCurrentFilter()
        val ruleId = try {
            system.ensureZenRule(store.zenRuleId, ruleName)
        } catch (e: Exception) {
            val detail = "Gagal ensureZenRule api=${system.sdkInt} filterBefore=$filterBefore windowKey=$windowKey err=${e.message}"
            system.log("MUTE_SKIPPED", detail)
            return DndResult(DndMode.ZEN_RULE, MuteOutcome.FAILED, detail)
        }

        if (ruleId.isNullOrEmpty()) {
            val detail = "ensureZenRule mengembalikan null api=${system.sdkInt} filterBefore=$filterBefore windowKey=$windowKey"
            system.log("MUTE_SKIPPED", detail)
            return DndResult(DndMode.ZEN_RULE, MuteOutcome.FAILED, detail)
        }

        store.zenRuleId = ruleId
        runOneTimeLegacyCleanup(keepRuleId = ruleId)

        if (!system.isZenRuleEnabled(ruleId)) {
            val detail = "Zen rule disabled oleh user api=${system.sdkInt} mode=ZEN_RULE ruleId=$ruleId filterBefore=$filterBefore windowKey=$windowKey"
            system.log("MUTE_SKIPPED", detail)
            return DndResult(DndMode.ZEN_RULE, MuteOutcome.SKIPPED_NO_CHANGE, detail)
        }

        return try {
            val ok = system.setZenRuleActive(ruleId, true, ruleName)
            if (ok) {
                store.isMutedByAppDnd = true
                store.lastMuteTimestampMs = nowMs
                store.lastMutedWindowKey = windowKey
                val filterAfter = safeCurrentFilter()
                val detail = "api=${system.sdkInt} mode=ZEN_RULE ruleId=$ruleId filterBefore=$filterBefore filterAfter=$filterAfter windowKey=$windowKey"
                system.log("MUTE_EXECUTED", detail)
                DndResult(DndMode.ZEN_RULE, MuteOutcome.MUTED, detail)
            } else {
                val detail = "setZenRuleActive(true) gagal api=${system.sdkInt} ruleId=$ruleId filterBefore=$filterBefore windowKey=$windowKey"
                system.log("MUTE_SKIPPED", detail)
                DndResult(DndMode.ZEN_RULE, MuteOutcome.FAILED, detail)
            }
        } catch (e: Exception) {
            val detail = "Exception setZenRuleActive(true) api=${system.sdkInt} ruleId=$ruleId windowKey=$windowKey err=${e.message}"
            system.log("MUTE_SKIPPED", detail)
            DndResult(DndMode.ZEN_RULE, MuteOutcome.FAILED, detail)
        }
    }

    private fun unmuteWithZenRule(reason: String, force: Boolean): DndResult {
        val filterBefore = safeCurrentFilter()
        val existingRuleId = store.zenRuleId
        var hadError = false
        var errorMsg: String? = null

        runOneTimeLegacyCleanup(keepRuleId = existingRuleId)

        if (!existingRuleId.isNullOrEmpty()) {
            try {
                val ok = system.setZenRuleActive(existingRuleId, false, "Inactive ($reason)")
                if (!ok) {
                    hadError = true
                    errorMsg = "setZenRuleActive(false) returned false"
                }
            } catch (e: Exception) {
                hadError = true
                errorMsg = e.message
            }
        } else if (store.isMutedByAppDnd && system.sdkInt < DndConstants.API_IMPLICIT_ZEN_RULE) {
            // One-time upgrade path from v1.7.1 on API 29-34 before zenRuleId existed.
            try {
                store.prevPolicy?.let { system.setPolicy(it) }
                system.setInterruptionFilter(store.prevFilter)
            } catch (e: Exception) {
                hadError = true
                errorMsg = "legacy-upgrade-restore: ${e.message}"
            }
        }

        val ringerStatus = restoreRingerIfNeeded()
        if (!hadError || force) {
            store.isMutedByAppDnd = false
            store.pendingUnmute = false
            store.isTestModeActive = false
            store.lastMutedWindowKey = null
        }

        val filterAfter = safeCurrentFilter()
        val detail = if (hadError) {
            "Unmute ZEN_RULE error api=${system.sdkInt} mode=ZEN_RULE ruleId=$existingRuleId reason=$reason filterBefore=$filterBefore filterAfter=$filterAfter ringer=$ringerStatus err=$errorMsg"
        } else {
            "Unmute ZEN_RULE selesai api=${system.sdkInt} mode=ZEN_RULE ruleId=$existingRuleId reason=$reason filterBefore=$filterBefore filterAfter=$filterAfter ringer=$ringerStatus"
        }
        system.log("UNMUTE_EXECUTED", detail)
        return DndResult(
            DndMode.ZEN_RULE,
            if (hadError) MuteOutcome.FAILED else MuteOutcome.SKIPPED_NO_CHANGE,
            detail
        )
    }

    private fun muteWithLegacyPolicy(windowKey: String, nowMs: Long): DndResult {
        val filterBefore = safeCurrentFilter()
        val policyBefore = try { system.getPolicy() } catch (_: Exception) { null }
        val alarmSafePolicy = SavedPolicy(
            categories = DndPolicyFlags.alarmSafeCategories(system.sdkInt),
            callSenders = 0,
            messageSenders = 0,
            suppressedVisualEffects = 0,
            conversationSenders = 0
        )

        return try {
            system.setPolicy(alarmSafePolicy)
            if (filterBefore != DndConstants.FILTER_PRIORITY) {
                system.setInterruptionFilter(DndConstants.FILTER_PRIORITY)
            }
            // Persist flags ONLY after system calls succeed.
            store.prevFilter = filterBefore
            store.prevPolicy = policyBefore
            store.isMutedByAppDnd = true
            store.lastMuteTimestampMs = nowMs
            store.lastMutedWindowKey = windowKey
            val filterAfter = safeCurrentFilter()
            val alreadyPriorityNote = if (filterBefore == DndConstants.FILTER_PRIORITY) " (already PRIORITY, refreshed alarm-safe policy)" else ""
            val detail = "api=${system.sdkInt} mode=LEGACY_POLICY filterBefore=$filterBefore filterAfter=$filterAfter windowKey=$windowKey$alreadyPriorityNote"
            system.log("MUTE_EXECUTED", detail)
            DndResult(DndMode.LEGACY_POLICY, MuteOutcome.MUTED, detail)
        } catch (e: Exception) {
            val detail = "Gagal LEGACY_POLICY mute api=${system.sdkInt} filterBefore=$filterBefore windowKey=$windowKey err=${e.message}"
            system.log("MUTE_SKIPPED", detail)
            DndResult(DndMode.LEGACY_POLICY, MuteOutcome.FAILED, detail)
        }
    }

    private fun unmuteWithLegacyPolicy(reason: String, force: Boolean): DndResult {
        val wasMutedDnd = store.isMutedByAppDnd
        val prevFilter = store.prevFilter
        val prevPolicy = store.prevPolicy
        val filterBefore = safeCurrentFilter()
        var hadError = false
        var errorMsg: String? = null

        if (wasMutedDnd) {
            try {
                prevPolicy?.let { system.setPolicy(it) }
                system.setInterruptionFilter(prevFilter)
            } catch (e: Exception) {
                hadError = true
                errorMsg = e.message
            }
        }

        val ringerStatus = restoreRingerIfNeeded()
        if (!hadError || force) {
            store.isMutedByAppDnd = false
            store.pendingUnmute = false
            store.isTestModeActive = false
            store.lastMutedWindowKey = null
        }

        val filterAfter = safeCurrentFilter()
        val detail = if (hadError) {
            "Unmute LEGACY_POLICY gagal api=${system.sdkInt} mode=LEGACY_POLICY reason=$reason prevFilter=$prevFilter filterBefore=$filterBefore filterAfter=$filterAfter ringer=$ringerStatus err=$errorMsg"
        } else {
            "Unmute LEGACY_POLICY api=${system.sdkInt} mode=LEGACY_POLICY reason=$reason prevFilter=$prevFilter filterBefore=$filterBefore filterAfter=$filterAfter ringer=$ringerStatus"
        }
        system.log("UNMUTE_EXECUTED", detail)
        return DndResult(
            DndMode.LEGACY_POLICY,
            if (hadError) MuteOutcome.FAILED else MuteOutcome.SKIPPED_NO_CHANGE,
            detail
        )
    }

    private fun muteWithVibrateFallback(windowKey: String, nowMs: Long): DndResult {
        val currentRinger = try {
            system.getRingerMode()
        } catch (e: Exception) {
            store.lastMutedWindowKey = windowKey
            val detail = "Gagal baca ringerMode api=${system.sdkInt} mode=VIBRATE_FALLBACK windowKey=$windowKey err=${e.message}"
            system.log("MUTE_SKIPPED", detail)
            return DndResult(DndMode.VIBRATE_FALLBACK, MuteOutcome.FAILED, detail)
        }

        if (currentRinger == DndConstants.RINGER_VIBRATE) {
            store.lastMutedWindowKey = windowKey
            val detail = "Sudah RINGER_MODE_VIBRATE api=${system.sdkInt} mode=VIBRATE_FALLBACK windowKey=$windowKey"
            system.log("MUTE_SKIPPED", detail)
            return DndResult(DndMode.VIBRATE_FALLBACK, MuteOutcome.SKIPPED_NO_CHANGE, detail)
        }

        return try {
            system.setRingerMode(DndConstants.RINGER_VIBRATE)
            store.prevRinger = currentRinger
            store.isMutedByAppRinger = true
            store.lastMuteTimestampMs = nowMs
            store.lastMutedWindowKey = windowKey
            val detail = "api=${system.sdkInt} mode=VIBRATE_FALLBACK prevRinger=$currentRinger ringerAfter=${DndConstants.RINGER_VIBRATE} windowKey=$windowKey"
            system.log("MUTE_EXECUTED", detail)
            DndResult(DndMode.VIBRATE_FALLBACK, MuteOutcome.MUTED, detail)
        } catch (e: Exception) {
            store.lastMutedWindowKey = windowKey
            val detail = "Gagal fallback vibrate api=${system.sdkInt} mode=VIBRATE_FALLBACK prevRinger=$currentRinger windowKey=$windowKey err=${e.message}"
            system.log("MUTE_SKIPPED", detail)
            DndResult(DndMode.VIBRATE_FALLBACK, MuteOutcome.FAILED, detail)
        }
    }

    private fun restoreRingerIfNeeded(): String {
        if (!store.isMutedByAppRinger) return "unchanged"
        val prevRinger = store.prevRinger
        return try {
            system.setRingerMode(prevRinger)
            store.isMutedByAppRinger = false
            "restored($prevRinger)"
        } catch (e: Exception) {
            "error(${e.message})"
        }
    }

    private fun safeCurrentFilter(): Int = try {
        system.currentInterruptionFilter()
    } catch (_: Exception) {
        -1
    }
}

private object DndPolicyFlags {
    // Matches NotificationManager.Policy.PRIORITY_CATEGORY_ALARMS (32) and PRIORITY_CATEGORY_MEDIA (64)
    private const val CATEGORY_ALARMS = 1 shl 5
    private const val CATEGORY_MEDIA = 1 shl 6

    fun alarmSafeCategories(sdkInt: Int): Int {
        return if (sdkInt >= 28) CATEGORY_ALARMS or CATEGORY_MEDIA else CATEGORY_ALARMS
    }
}

private class SharedPreferencesDndStateStore(
    private val prefs: SharedPreferences
) : DndStateStore {
    override var isMutedByAppDnd: Boolean
        get() = prefs.getBoolean("IS_MUTED_BY_APP_DND", false)
        set(value) { prefs.edit().putBoolean("IS_MUTED_BY_APP_DND", value).commit() }

    override var isMutedByAppRinger: Boolean
        get() = prefs.getBoolean("IS_MUTED_BY_APP_RINGER", false)
        set(value) { prefs.edit().putBoolean("IS_MUTED_BY_APP_RINGER", value).commit() }

    override var lastMuteTimestampMs: Long
        get() = prefs.getLong("LAST_MUTE_TIMESTAMP", 0L)
        set(value) { prefs.edit().putLong("LAST_MUTE_TIMESTAMP", value).commit() }

    override var lastMutedWindowKey: String?
        get() = prefs.getString("LAST_MUTED_WINDOW_KEY", null)
        set(value) {
            val editor = prefs.edit()
            if (value == null) editor.remove("LAST_MUTED_WINDOW_KEY") else editor.putString("LAST_MUTED_WINDOW_KEY", value)
            editor.commit()
        }

    override var zenRuleId: String?
        get() = prefs.getString("ZEN_RULE_ID", null)
        set(value) {
            val editor = prefs.edit()
            if (value == null) editor.remove("ZEN_RULE_ID") else editor.putString("ZEN_RULE_ID", value)
            editor.commit()
        }

    override var isZenLegacyCleaned: Boolean
        get() = prefs.getBoolean("ZEN_LEGACY_CLEANED", false)
        set(value) { prefs.edit().putBoolean("ZEN_LEGACY_CLEANED", value).commit() }

    override var prevFilter: Int
        get() = prefs.getInt("PREF_PREV_FILTER", NotificationManager.INTERRUPTION_FILTER_ALL)
        set(value) { prefs.edit().putInt("PREF_PREV_FILTER", value).commit() }

    override var prevPolicy: SavedPolicy?
        get() {
            val categories = prefs.getInt("PREF_PREV_POLICY_CATEGORIES", -1)
            if (categories < 0) return null
            return SavedPolicy(
                categories = categories,
                callSenders = prefs.getInt("PREF_PREV_POLICY_CALL_SENDERS", 0),
                messageSenders = prefs.getInt("PREF_PREV_POLICY_MSG_SENDERS", 0),
                suppressedVisualEffects = prefs.getInt("PREF_PREV_POLICY_VISUAL_EFFECTS", 0),
                conversationSenders = prefs.getInt("PREF_PREV_POLICY_CONV_SENDERS", 0)
            )
        }
        set(value) {
            val editor = prefs.edit()
            if (value == null) {
                editor.remove("PREF_PREV_POLICY_CATEGORIES")
                    .remove("PREF_PREV_POLICY_CALL_SENDERS")
                    .remove("PREF_PREV_POLICY_MSG_SENDERS")
                    .remove("PREF_PREV_POLICY_VISUAL_EFFECTS")
                    .remove("PREF_PREV_POLICY_CONV_SENDERS")
            } else {
                editor.putInt("PREF_PREV_POLICY_CATEGORIES", value.categories)
                    .putInt("PREF_PREV_POLICY_CALL_SENDERS", value.callSenders)
                    .putInt("PREF_PREV_POLICY_MSG_SENDERS", value.messageSenders)
                    .putInt("PREF_PREV_POLICY_VISUAL_EFFECTS", value.suppressedVisualEffects)
                    .putInt("PREF_PREV_POLICY_CONV_SENDERS", value.conversationSenders)
            }
            editor.commit()
        }

    override var prevRinger: Int
        get() = prefs.getInt("PREF_PREV_RINGER", AudioManager.RINGER_MODE_NORMAL)
        set(value) { prefs.edit().putInt("PREF_PREV_RINGER", value).commit() }

    override var pendingUnmute: Boolean
        get() = prefs.getBoolean("PENDING_UNMUTE", false)
        set(value) { prefs.edit().putBoolean("PENDING_UNMUTE", value).commit() }

    override var isTestModeActive: Boolean
        get() = prefs.getBoolean("IS_TEST_MODE_ACTIVE", false)
        set(value) { prefs.edit().putBoolean("IS_TEST_MODE_ACTIVE", value).commit() }
}

private class AndroidDndSystemAdapter(
    private val context: Context
) : DndSystemAdapter {
    private val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    private val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val conditionUri: Uri = Uri.parse(DndController.ZEN_CONDITION_URI)

    override val sdkInt: Int = Build.VERSION.SDK_INT

    override fun hasDndAccess(): Boolean = nm.isNotificationPolicyAccessGranted

    override fun currentInterruptionFilter(): Int = nm.currentInterruptionFilter

    override fun setInterruptionFilter(filter: Int) {
        nm.setInterruptionFilter(filter)
    }

    override fun getPolicy(): SavedPolicy? {
        val p = nm.notificationPolicy ?: return null
        val conv = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            p.priorityConversationSenders
        } else {
            0
        }
        return SavedPolicy(
            categories = p.priorityCategories,
            callSenders = p.priorityCallSenders,
            messageSenders = p.priorityMessageSenders,
            suppressedVisualEffects = p.suppressedVisualEffects,
            conversationSenders = conv
        )
    }

    override fun setPolicy(policy: SavedPolicy) {
        val androidPolicy = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            NotificationManager.Policy(
                policy.categories,
                policy.callSenders,
                policy.messageSenders,
                policy.suppressedVisualEffects,
                policy.conversationSenders
            )
        } else {
            NotificationManager.Policy(
                policy.categories,
                policy.callSenders,
                policy.messageSenders,
                policy.suppressedVisualEffects
            )
        }
        nm.notificationPolicy = androidPolicy
    }

    override fun getRingerMode(): Int = am.ringerMode

    override fun setRingerMode(mode: Int) {
        am.ringerMode = mode
    }

    override fun ensureZenRule(existingId: String?, name: String): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null

        val zenPolicy = buildAlarmSafeZenPolicy()
        val existingRule = try {
            when {
                !existingId.isNullOrEmpty() -> nm.getAutomaticZenRule(existingId)?.let { existingId to it }
                else -> null
            } ?: nm.automaticZenRules.entries.firstOrNull { it.value.conditionId == conditionUri }
                ?.let { it.key to it.value }
        } catch (_: Exception) {
            null
        }

        if (existingRule != null) {
            val (id, current) = existingRule
            // Respect user's enabled toggle in Android Settings; only refresh policy/name.
            val updated = buildZenRule(name, zenPolicy, enabled = current.isEnabled)
            try {
                nm.updateAutomaticZenRule(id, updated)
            } catch (e: Exception) {
                Log.w("DndController", "updateAutomaticZenRule warning: ${e.message}")
            }
            return id
        }

        val rule = buildZenRule(name, zenPolicy, enabled = true)
        return nm.addAutomaticZenRule(rule)
    }

    override fun setZenRuleActive(ruleId: String, active: Boolean, summary: String): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
        val state = if (active) Condition.STATE_TRUE else Condition.STATE_FALSE
        val condition = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            Condition(conditionUri, summary, state, Condition.SOURCE_SCHEDULE)
        } else {
            Condition(conditionUri, summary, state)
        }
        nm.setAutomaticZenRuleState(ruleId, condition)
        return true
    }

    override fun cleanupLegacyImplicitRules(keepRuleId: String?): List<String> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) return emptyList()
        val removed = mutableListOf<String>()
        val rules = nm.automaticZenRules
        for ((id, rule) in rules) {
            if (id != keepRuleId && rule.conditionId != conditionUri) {
                try {
                    if (nm.removeAutomaticZenRule(id)) {
                        removed.add("$id(${rule.name})")
                    }
                } catch (e: Exception) {
                    log("MUTE_SKIPPED", "Gagal removeAutomaticZenRule id=$id name=${rule.name}: ${e.message}")
                }
            }
        }
        if (removed.isEmpty()) {
            try {
                nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
            } catch (_: Exception) {}
        }
        return removed
    }

    override fun isZenRuleEnabled(ruleId: String): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
        return try {
            nm.getAutomaticZenRule(ruleId)?.isEnabled == true
        } catch (_: Exception) {
            false
        }
    }

    override fun log(eventName: String, detail: String) {
        val event = when (eventName) {
            "MUTE_EXECUTED" -> AdzanLogger.Event.MUTE_EXECUTED
            "MUTE_SKIPPED" -> AdzanLogger.Event.MUTE_SKIPPED
            "UNMUTE_EXECUTED" -> AdzanLogger.Event.UNMUTE_EXECUTED
            "UNMUTE_DEFERRED" -> AdzanLogger.Event.UNMUTE_DEFERRED
            else -> AdzanLogger.Event.MUTE_SKIPPED
        }
        AdzanLogger.log(context, event, detail)
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun buildAlarmSafeZenPolicy(): ZenPolicy {
        // CRITICAL: allowAlarms(true) and allowMedia(true) prevent HyperOS/MIUI
        // from pausing USAGE_ALARM adzan playback during DND / screen off.
        val builder = ZenPolicy.Builder()
            .allowAlarms(true)
            .allowMedia(true)
            .allowCalls(ZenPolicy.PEOPLE_TYPE_NONE)
            .allowMessages(ZenPolicy.PEOPLE_TYPE_NONE)
            .allowReminders(false)
            .allowEvents(false)
            .allowRepeatCallers(false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            builder.allowConversations(ZenPolicy.CONVERSATION_SENDERS_NONE)
        }
        return builder.build()
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun buildZenRule(name: String, zenPolicy: ZenPolicy, enabled: Boolean): AutomaticZenRule {
        val configActivity = ComponentName(context, MainActivity::class.java)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val builder = AutomaticZenRule.Builder(name, conditionUri)
                .setConfigurationActivity(configActivity)
                .setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY)
                .setZenPolicy(zenPolicy)
                .setType(AutomaticZenRule.TYPE_SCHEDULE_TIME)
                .setEnabled(enabled)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
                builder.setTriggerDescription(name)
            }
            builder.build()
        } else {
            AutomaticZenRule(
                name,
                null,
                configActivity,
                conditionUri,
                zenPolicy,
                NotificationManager.INTERRUPTION_FILTER_PRIORITY,
                enabled
            )
        }
    }
}

object DndController {
    const val EXTRA_PRAYER_ID = "PRAYER_ID"
    const val EXTRA_WINDOW_START_MS = "WINDOW_START_MS"
    const val EXTRA_WINDOW_END_MS = "WINDOW_END_MS"
    const val EXTRA_IS_TEST = "IS_TEST"
    const val EXTRA_FORCE_UNMUTE = "FORCE_UNMUTE"
    const val ZEN_CONDITION_URI = "islamicwidget://auto-silent/active"

    private fun machine(context: Context): DndStateMachine {
        val appContext = context.applicationContext
        val prefs = appContext.getSharedPreferences("IslamicWidgetPrefs", Context.MODE_PRIVATE)
        return DndStateMachine(
            SharedPreferencesDndStateStore(prefs),
            AndroidDndSystemAdapter(appContext)
        )
    }

    private fun ruleName(context: Context): String {
        return try {
            context.getString(R.string.zen_rule_name)
        } catch (_: Exception) {
            "Prayer Time (Auto-Silent)"
        }
    }

    fun mute(context: Context, windowKey: String, nowMs: Long = System.currentTimeMillis()): DndResult {
        return machine(context).mute(windowKey, nowMs, ruleName(context))
    }

    fun unmute(context: Context, reason: String, force: Boolean = false): DndResult {
        return machine(context).unmute(reason, force)
    }

    fun isAppMuted(context: Context): Boolean = machine(context).isAppMuted()

    fun isWindowAlreadyHandled(context: Context, windowKey: String): Boolean {
        return machine(context).isWindowAlreadyHandled(windowKey)
    }

    fun reconcile(
        context: Context,
        activeWindowKey: String?,
        autoSilentEnabled: Boolean,
        isTestMode: Boolean,
        isAdzanPlaying: Boolean,
        nowMs: Long = System.currentTimeMillis()
    ): DndResult? {
        return machine(context).handleBootOrReconcile(
            activeWindowKey = activeWindowKey,
            autoSilentEnabled = autoSilentEnabled,
            isTestMode = isTestMode,
            isAdzanPlaying = isAdzanPlaying,
            nowMs = nowMs,
            ruleName = ruleName(context)
        )
    }

    fun clearWindowKeyIfTest(context: Context) {
        val prefs = context.applicationContext.getSharedPreferences("IslamicWidgetPrefs", Context.MODE_PRIVATE)
        val lastKey = prefs.getString("LAST_MUTED_WINDOW_KEY", null)
        if (lastKey?.startsWith("TEST:") == true) {
            prefs.edit().remove("LAST_MUTED_WINDOW_KEY").commit()
        }
    }
}
