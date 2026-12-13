package com.v2ray.ang.handler

import com.v2ray.ang.util.JsonUtil
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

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

    @Test
    fun previousGroupSelectionKeepsOriginalDefaults() {
        val settings = decode(null) { groups }
        assertEquals(groups, settings.groupIds)
        assertEquals(listOf("30", "5", "5", "90", "300", "16"), settings.draft())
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
