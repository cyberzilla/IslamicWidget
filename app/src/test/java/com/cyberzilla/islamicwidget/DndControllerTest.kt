package com.cyberzilla.islamicwidget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DndControllerTest {

    private class FakeStateStore : DndStateStore {
        override var isMutedByAppDnd: Boolean = false
        override var isMutedByAppRinger: Boolean = false
        override var lastMuteTimestampMs: Long = 0L
        override var lastMutedWindowKey: String? = null
        override var zenRuleId: String? = null
        override var isZenLegacyCleaned: Boolean = false
        override var prevFilter: Int = DndConstants.FILTER_ALL
        override var prevPolicy: SavedPolicy? = null
        override var prevRinger: Int = DndConstants.RINGER_NORMAL
        override var pendingUnmute: Boolean = false
        override var isTestModeActive: Boolean = false
    }

    private class FakeSystemAdapter(
        override var sdkInt: Int = 36,
        var dndAccess: Boolean = true,
        var filter: Int = DndConstants.FILTER_ALL,
        var currentPolicy: SavedPolicy? = SavedPolicy(
            categories = 0x1F,
            callSenders = 2,
            messageSenders = 1,
            suppressedVisualEffects = 0x04,
            conversationSenders = 2
        ),
        var ringer: Int = DndConstants.RINGER_NORMAL,
        var ruleEnabled: Boolean = true,
        var throwOnSetPolicy: Exception? = null,
        var throwOnSetFilter: Exception? = null,
        var throwOnSetRinger: Exception? = null,
        var legacyRulesToClean: List<String> = emptyList()
    ) : DndSystemAdapter {
        var setFilterCalls = 0
        var setPolicyCalls = 0
        var ensureRuleCalls = 0
        val zenRuleStates = mutableListOf<Pair<String, Boolean>>()
        val cleanupCalls = mutableListOf<String?>()
        val logs = mutableListOf<Pair<String, String>>()

        override fun hasDndAccess(): Boolean = dndAccess
        override fun currentInterruptionFilter(): Int = filter
        override fun setInterruptionFilter(filter: Int) {
            throwOnSetFilter?.let { throw it }
            setFilterCalls++
            this.filter = filter
        }
        override fun getPolicy(): SavedPolicy? = currentPolicy
        override fun setPolicy(policy: SavedPolicy) {
            throwOnSetPolicy?.let { throw it }
            setPolicyCalls++
            this.currentPolicy = policy
        }
        override fun getRingerMode(): Int = ringer
        override fun setRingerMode(mode: Int) {
            throwOnSetRinger?.let { throw it }
            ringer = mode
        }
        override fun ensureZenRule(existingId: String?, name: String): String? {
            ensureRuleCalls++
            return existingId ?: "rule-1"
        }
        override fun setZenRuleActive(ruleId: String, active: Boolean, summary: String): Boolean {
            zenRuleStates.add(ruleId to active)
            return true
        }
        override fun cleanupLegacyImplicitRules(keepRuleId: String?): List<String> {
            cleanupCalls.add(keepRuleId)
            return legacyRulesToClean
        }
        override fun isZenRuleEnabled(ruleId: String): Boolean = ruleEnabled
        override fun log(eventName: String, detail: String) {
            logs.add(eventName to detail)
        }
    }

    @Test
    fun api36_existingUserDnd_usesZenRuleWithoutTouchingGlobalFilterOrPolicy() {
        val store = FakeStateStore()
        val sys = FakeSystemAdapter(sdkInt = 36, filter = DndConstants.FILTER_PRIORITY)
        val sm = DndStateMachine(store, sys)

        val muteRes = sm.mute("1:100:200", nowMs = 100L, ruleName = "Prayer Time")
        assertEquals(DndMode.ZEN_RULE, muteRes.mode)
        assertEquals(MuteOutcome.MUTED, muteRes.outcome)
        assertEquals(0, sys.setFilterCalls)
        assertEquals(0, sys.setPolicyCalls)
        assertEquals(listOf("rule-1" to true), sys.zenRuleStates)
        assertTrue(store.isMutedByAppDnd)
        assertEquals("1:100:200", store.lastMutedWindowKey)

        val unmuteRes = sm.unmute("alarm")
        assertEquals(DndMode.ZEN_RULE, unmuteRes.mode)
        assertEquals(0, sys.setFilterCalls)
        assertEquals(0, sys.setPolicyCalls)
        assertEquals(listOf("rule-1" to true, "rule-1" to false), sys.zenRuleStates)
        assertFalse(store.isMutedByAppDnd)
        assertNull(store.lastMutedWindowKey)
    }

    @Test
    fun api35Plus_cleansLegacyImplicitRulesOnlyOnce() {
        val store = FakeStateStore()
        val sys = FakeSystemAdapter(sdkInt = 35, legacyRulesToClean = listOf("implicit-old"))
        val sm = DndStateMachine(store, sys)

        sm.mute("1:100:200", nowMs = 100L, ruleName = "Prayer Time")
        assertEquals(listOf("rule-1"), sys.cleanupCalls)
        assertTrue(store.isZenLegacyCleaned)

        sm.unmute("alarm")
        sm.mute("2:300:400", nowMs = 300L, ruleName = "Prayer Time")
        assertEquals(1, sys.cleanupCalls.size)
    }

    @Test
    fun manualDismissMidWindow_doesNotReMuteSameWindow_butMutesNextWindow() {
        val store = FakeStateStore()
        val sys = FakeSystemAdapter(sdkInt = 36)
        val sm = DndStateMachine(store, sys)

        val first = sm.mute("1:100:200", nowMs = 100L, ruleName = "Prayer Time")
        assertEquals(MuteOutcome.MUTED, first.outcome)

        // Simulate user turning off DND manually during the same window
        store.isMutedByAppDnd = false
        val reconcileSame = sm.handleBootOrReconcile(
            activeWindowKey = "1:100:200",
            autoSilentEnabled = true,
            isTestMode = false,
            isAdzanPlaying = false,
            nowMs = 150L,
            ruleName = "Prayer Time"
        )
        assertNull(reconcileSame)
        assertEquals(1, sys.zenRuleStates.size)

        // Next window activates normally
        val reconcileNext = sm.handleBootOrReconcile(
            activeWindowKey = "2:300:400",
            autoSilentEnabled = true,
            isTestMode = false,
            isAdzanPlaying = false,
            nowMs = 300L,
            ruleName = "Prayer Time"
        )
        assertEquals(MuteOutcome.MUTED, reconcileNext?.outcome)
        assertEquals(2, sys.zenRuleStates.size)
        assertEquals("rule-1" to true, sys.zenRuleStates.last())
    }

    @Test
    fun rebootOutsideWindow_unmutesPersistedAppDnd() {
        val store = FakeStateStore().apply {
            isMutedByAppDnd = true
            zenRuleId = "rule-1"
            isZenLegacyCleaned = true
            lastMutedWindowKey = "1:100:200"
        }
        val sys = FakeSystemAdapter(sdkInt = 36)
        val sm = DndStateMachine(store, sys)

        val res = sm.handleBootOrReconcile(
            activeWindowKey = null,
            autoSilentEnabled = true,
            isTestMode = false,
            isAdzanPlaying = false,
            nowMs = 500L,
            ruleName = "Prayer Time"
        )
        assertEquals(DndMode.ZEN_RULE, res?.mode)
        assertEquals(listOf("rule-1" to false), sys.zenRuleStates)
        assertFalse(store.isMutedByAppDnd)
    }

    @Test
    fun api28_savesAndRestoresFullPolicy_andLogsActualPrevFilter() {
        val original = SavedPolicy(
            categories = 0x15,
            callSenders = 2,
            messageSenders = 1,
            suppressedVisualEffects = 0x1F,
            conversationSenders = 0
        )
        val store = FakeStateStore()
        val sys = FakeSystemAdapter(
            sdkInt = 28,
            filter = DndConstants.FILTER_PRIORITY,
            currentPolicy = original
        )
        val sm = DndStateMachine(store, sys)

        val muteRes = sm.mute("1:100:200", nowMs = 100L, ruleName = "Prayer Time")
        assertEquals(DndMode.LEGACY_POLICY, muteRes.mode)
        assertEquals(MuteOutcome.MUTED, muteRes.outcome)
        assertEquals(DndConstants.FILTER_PRIORITY, store.prevFilter)
        assertEquals(original, store.prevPolicy)
        assertTrue(store.isMutedByAppDnd)

        val unmuteRes = sm.unmute("alarm")
        assertEquals(original, sys.currentPolicy)
        assertEquals(DndConstants.FILTER_PRIORITY, sys.filter)
        assertFalse(unmuteRes.detail.contains("-> Normal"))
        assertTrue(unmuteRes.detail.contains("prevFilter=2"))
        assertTrue(sys.logs.any { it.second.contains("prevFilter=2") && !it.second.contains("-> Normal") })
    }

    @Test
    fun api28_exceptionDuringSetPolicy_keepsMutedFlagFalseAndLogsFailure() {
        val store = FakeStateStore()
        val sys = FakeSystemAdapter(
            sdkInt = 28,
            filter = DndConstants.FILTER_ALL,
            throwOnSetPolicy = SecurityException("blocked by OEM")
        )
        val sm = DndStateMachine(store, sys)

        val muteRes = sm.mute("1:100:200", nowMs = 100L, ruleName = "Prayer Time")
        assertEquals(MuteOutcome.FAILED, muteRes.outcome)
        assertFalse(store.isMutedByAppDnd)
        assertNull(store.lastMutedWindowKey)
        assertTrue(sys.logs.any { it.second.contains("blocked by OEM") })
    }

    @Test
    fun vibrateFallback_normalMode_mutesAndRestores() {
        val store = FakeStateStore()
        val sys = FakeSystemAdapter(sdkInt = 36, dndAccess = false, ringer = DndConstants.RINGER_NORMAL)
        val sm = DndStateMachine(store, sys)

        val res = sm.mute("1:100:200", nowMs = 100L, ruleName = "Prayer Time")
        assertEquals(DndMode.VIBRATE_FALLBACK, res.mode)
        assertEquals(MuteOutcome.MUTED, res.outcome)
        assertEquals(DndConstants.RINGER_VIBRATE, sys.ringer)
        assertTrue(store.isMutedByAppRinger)
        assertEquals(100L, store.lastMuteTimestampMs)
        assertEquals("1:100:200", store.lastMutedWindowKey)

        sm.unmute("alarm")
        assertEquals(DndConstants.RINGER_NORMAL, sys.ringer)
        assertFalse(store.isMutedByAppRinger)
    }

    @Test
    fun vibrateFallback_alreadyVibrate_skipsWithoutFlagButMarksWindow() {
        val store = FakeStateStore()
        val sys = FakeSystemAdapter(sdkInt = 36, dndAccess = false, ringer = DndConstants.RINGER_VIBRATE)
        val sm = DndStateMachine(store, sys)

        val res = sm.mute("1:100:200", nowMs = 100L, ruleName = "Prayer Time")
        assertEquals(MuteOutcome.SKIPPED_NO_CHANGE, res.outcome)
        assertFalse(store.isMutedByAppRinger)
        assertEquals("1:100:200", store.lastMutedWindowKey)
    }

    @Test
    fun vibrateFallback_silentModeSecurityException_returnsFailedAndMarksWindow() {
        val store = FakeStateStore()
        val sys = FakeSystemAdapter(
            sdkInt = 36,
            dndAccess = false,
            ringer = DndConstants.RINGER_SILENT,
            throwOnSetRinger = SecurityException("Not allowed to change Do Not Disturb state")
        )
        val sm = DndStateMachine(store, sys)

        val res = sm.mute("1:100:200", nowMs = 100L, ruleName = "Prayer Time")
        assertEquals(MuteOutcome.FAILED, res.outcome)
        assertFalse(store.isMutedByAppRinger)
        assertEquals("1:100:200", store.lastMutedWindowKey)
        assertTrue(sys.logs.any { it.second.contains("Not allowed") })
    }

    @Test
    fun autoSilentDisabledWhileMuted_forcesUnmute() {
        val store = FakeStateStore().apply {
            isMutedByAppDnd = true
            zenRuleId = "rule-1"
            isZenLegacyCleaned = true
        }
        val sys = FakeSystemAdapter(sdkInt = 36)
        val sm = DndStateMachine(store, sys)

        val res = sm.handleBootOrReconcile(
            activeWindowKey = "1:100:200",
            autoSilentEnabled = false,
            isTestMode = false,
            isAdzanPlaying = true,
            nowMs = 120L,
            ruleName = "Prayer Time"
        )
        assertEquals(DndMode.ZEN_RULE, res?.mode)
        assertEquals(listOf("rule-1" to false), sys.zenRuleStates)
        assertFalse(store.isMutedByAppDnd)
    }

    @Test
    fun disabledZenRule_skipsGracefullyWithoutCrash() {
        val store = FakeStateStore().apply {
            zenRuleId = "rule-1"
            isZenLegacyCleaned = true
        }
        val sys = FakeSystemAdapter(sdkInt = 36, ruleEnabled = false)
        val sm = DndStateMachine(store, sys)

        val res = sm.mute("1:100:200", nowMs = 100L, ruleName = "Prayer Time")
        assertEquals(DndMode.ZEN_RULE, res.mode)
        assertEquals(MuteOutcome.SKIPPED_NO_CHANGE, res.outcome)
        assertFalse(store.isMutedByAppDnd)
        assertTrue(sys.zenRuleStates.isEmpty())
        assertTrue(sys.logs.any { it.second.contains("disabled") })
    }
}
