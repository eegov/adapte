package com.v2ray.ang.handler

import android.util.Log
import com.v2ray.ang.AppConfig
import com.v2ray.ang.util.JsonUtil
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mockStatic

class AutoTierSettingsTest {
    private fun decode(json: String?, legacy: () -> Collection<String>) =
        AutoTierSettings.decode(json, { groups }) { legacy().toSet() }

    @Test
    fun onlyExplicitlyOrderedSettingsOverrideSubscriptionOrder() {
        val reversed = groups.reversed()
        assertEquals(groups, decode(null) { reversed }.groupIds)
        assertEquals(groups, decode("""{"groupIds":["mobile","home"]}""") { emptySet() }.groupIds)
        val edited = AutoTierSettings(groupIds = reversed)
        assertEquals(reversed, decode(JsonUtil.toJson(edited)) { emptySet() }.groupIds)
        assertNull(AutoTierSettings.fromDraft(groups + groups, edited.draft()))
    }

    private val groups = listOf("home", "mobile")

    private fun bindStorage(settings: AutoTierSettings?) = mutableMapOf<String, String>().also { values ->
        if (settings != null) values[AppConfig.PREF_AUTO_TIER_SETTINGS] = JsonUtil.toJson(settings)
        MmkvTestStorage.resetAndBind(settingsValues = values)
    }

    @Test
    fun missingOrNullPauseInOlderJsonMeansAuto() {
        for (json in listOf(
            """{"groupIds":["home","mobile"],"ordered":true}""",
            """{"groupIds":["home","mobile"],"ordered":true,"paused":null}"""
        )) {
            val settings = decode(json) { emptySet() }
            assertFalse(settings.paused)
            assertTrue(settings.enabled)
        }
        val pinned = AutoTierSettings(groupIds = groups, paused = true)
        assertEquals(pinned, decode(JsonUtil.toJson(pinned)) { emptySet() })
        assertFalse(pinned.enabled)
    }

    @Test
    fun savingTheAutoTierScreenKeepsThePause() {
        bindStorage(AutoTierSettings(groupIds = groups, paused = true))
        val draft = AutoTierSettings(intervalSeconds = 45).draft()
        val edited = requireNotNull(AutoTierSettings.fromDraft(groups.reversed(), draft))
        val saved = AutoTierSettings.saveDraft(edited)
        assertEquals(edited.copy(paused = true), saved)
        assertEquals(saved, AutoTierSettings.load())
    }

    @Test
    fun pauseChangesNothingElseAndReturnsToAuto() {
        val original = AutoTierSettings(14, 2, 8, 45, 600, 32, groups.reversed())
        bindStorage(original)
        assertEquals(original.copy(paused = true), AutoTierSettings.setPaused(true))
        assertEquals(original.copy(paused = true), AutoTierSettings.load())
        AutoTierSettings.setPaused(false)
        assertEquals(original, AutoTierSettings.load())
    }

    @Test
    fun pauseDoesNotOverwriteEmptyOrUnreadableSettings() {
        for (stored in listOf(null, """{"timeoutSeconds":5}""")) {
            val values = bindStorage(null)
            if (stored != null) values[AppConfig.PREF_AUTO_TIER_SETTINGS] = stored
            mockStatic(Log::class.java).use { assertFalse(AutoTierSettings.setPaused(true).paused) }
            assertEquals(stored, values[AppConfig.PREF_AUTO_TIER_SETTINGS])
        }
    }

    @Test
    fun previousGroupSelectionWithoutTimersUsesNewDefaults() {
        val settings = decode(null) { groups }
        assertEquals(groups, settings.groupIds)
        assertEquals(listOf("15", "5", "5", "45", "300", "16"), settings.draft())
    }

    @Test
    fun savedTimersSurviveUpgradeEvenWhenTheyMatchPreviousDefaults() {
        val saved = """{"groupIds":["home","mobile"],"intervalSeconds":30,"recoverySeconds":90}"""
        assertEquals(listOf("30", "5", "5", "90", "300", "16"), decode(saved) { groups }.draft())
    }

    @Test
    fun draftAndStoredValuesRoundTripWithDistinctFields() {
        val edited = AutoTierSettings(14, 2, 8, 45, 600, 32, groups)
        assertEquals(edited, AutoTierSettings.fromDraft(groups, edited.draft()))
        assertEquals(edited, decode(JsonUtil.toJson(edited)) { error("Unexpected legacy read") })
    }

    @Test
    fun clearedGroupsOverrideLegacySelectionWithoutResettingThreshold() {
        val disabled = AutoTierSettings(minKibPerSecond = 10)
        assertEquals(disabled, decode(JsonUtil.toJson(disabled)) { groups })
        assertEquals(listOf("home"), AutoTierSettings.fromDraft(listOf("home"), disabled.draft())?.groupIds)
    }

    @Test
    fun eachFieldAcceptsItsBoundsAndRejectsInvalidInput() {
        for (field in AutoTierSettings.Field.entries) {
            val draft = AutoTierSettings().draft()
            for (bound in listOf(field.range.first, field.range.last)) {
                draft[field.ordinal] = bound.toString()
                val parsed = requireNotNull(AutoTierSettings.fromDraft(groups, draft))
                assertEquals(bound, field.read(parsed))
            }
            for (invalid in listOf("", "1.5", "abc", "99999999999", "0", (field.range.last + 1).toString())) {
                draft[field.ordinal] = invalid
                assertNull(AutoTierSettings.fromDraft(groups, draft))
            }
        }
    }

    @Test
    fun invalidSavedTimeoutCannotStartAProbeLoop() {
        val stored = JsonUtil.toJson(AutoTierSettings(timeoutSeconds = -1, groupIds = groups))
        assertThrows(IllegalArgumentException::class.java) { decode(stored) { groups } }
    }

    @Test
    fun partialJsonPreservesGroupsAndAppliesFieldDefaults() {
        val partial = """{"groupIds":["home","mobile"],"timeoutSeconds":8}"""
        val decoded = decode(partial) { emptySet() }
        assertEquals(AutoTierSettings(timeoutSeconds = 8, groupIds = groups), decoded)
    }

    @Test
    fun nullOrMissingGroupsInJsonAreRejected() {
        assertThrows(IllegalArgumentException::class.java) {
            decode("""{"timeoutSeconds":5}""") { groups }
        }
        assertThrows(IllegalArgumentException::class.java) {
            decode("""{"groupIds":null,"timeoutSeconds":5}""") { groups }
        }
        assertThrows(IllegalArgumentException::class.java) {
            decode("""{"groupIds":["home",null],"timeoutSeconds":5}""") { groups }
        }
    }
}
