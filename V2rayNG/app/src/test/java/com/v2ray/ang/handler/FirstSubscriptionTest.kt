package com.v2ray.ang.handler

import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.entities.SubscriptionItem
import com.v2ray.ang.util.JsonUtil
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.whenever

class FirstSubscriptionTest {
    private val values = mutableMapOf<String, String>()
    private val key = AppConfig.PREF_AUTO_TIER_SETTINGS
    private val item = SubscriptionItem(url = "https://example.invalid/sub")

    @BeforeEach
    fun reset() = MmkvTestStorage.resetAndBind(settingsValues = values)

    private fun add(id: String, sub: SubscriptionItem = item) =
        MmkvManager.saveUserSubscription(id, sub, television = false)

    @Test
    fun generatedIdIsSelectedBeforeReturnAndNextLinkDoesNotChangeIt() {
        MmkvManager.encodeSubscription(AppConfig.DEFAULT_SUBSCRIPTION_ID, SubscriptionItem())
        val first = add("")
        assertTrue(first.isNotBlank())
        val settings = AutoTierSettings.load()
        assertTrue(settings.enabled)
        assertEquals(listOf(first), settings.groupIds)
        add("next", item.copy(url = "https://example.invalid/next"))
        assertEquals(settings, AutoTierSettings.load())
    }

    @Test
    fun emptyGroupBecomesFirstSubscriptionWhenGivenALink() {
        add("manual", SubscriptionItem())
        assertFalse(values.containsKey(key))
        add("manual")
        assertEquals(listOf("manual"), AutoTierSettings.load().groupIds)
    }

    @Test
    fun updateRestoreAndEditsOfExistingLinksDoNotOptIn() {
        MmkvManager.encodeSubscription("existing", item)
        add("existing", item.copy(remarks = "edited"))
        add("next")
        assertFalse(values.containsKey(key))
    }

    @Test
    fun savedAndRestoredSettingsWinEvenWithoutExistingGroups() {
        for (settings in listOf(
            AutoTierSettings(), AutoTierSettings(groupIds = listOf("old")),
            AutoTierSettings(groupIds = listOf("old"), paused = true)
        )) {
            val stored = JsonUtil.toJson(settings)
            values[key] = stored
            reset()
            add("first")
            assertEquals(stored, values[key])
        }
    }

    @Test
    fun failedSettingsWriteRestoresIndexAndExistingGroup() {
        val empty = SubscriptionItem()
        MmkvManager.encodeSubscription("manual", empty)
        doReturn(false).whenever(MmkvTestStorage.settings).encode(eq(key), any<String>())
        assertThrows(IllegalStateException::class.java) { add("new") }
        assertEquals(listOf("manual"), MmkvManager.decodeSubsList())
        assertEquals(null, MmkvManager.decodeSubscription("new"))
        assertThrows(IllegalStateException::class.java) { add("manual") }
        assertEquals(empty, MmkvManager.decodeSubscription("manual"))
    }

    @Test
    fun legacyKeyPreventsSelection() {
        values[AppConfig.PREF_AUTO_TIER_GROUPS] = "legacy"
        add("first")
        assertFalse(values.containsKey(key))
    }

    @Test
    fun replacingDeletedAutomaticGroupSurvivesJsonRoundTrip() {
        add("wrong")
        MmkvManager.removeSubscription("wrong")
        add("replacement")
        assertEquals(listOf("replacement"), AutoTierSettings.load().groupIds)
    }

    @Test
    fun recreatedDefaultWithoutALinkDoesNotBlockReplacement() {
        val defaultId = AppConfig.DEFAULT_SUBSCRIPTION_ID
        add(defaultId)
        MmkvManager.removeSubscription(defaultId)
        MmkvManager.encodeSubscription(defaultId, SubscriptionItem())
        add("replacement")
        assertEquals(listOf("replacement"), AutoTierSettings.load().groupIds)
    }

    @Test
    fun explicitSaveOrPauseStopsReplacementEvenAfterResume() {
        for (pause in listOf(true, false)) {
            values.clear()
            reset()
            add("first")
            if (pause) {
                AutoTierSettings.setPaused(true)
                AutoTierSettings.setPaused(false)
            } else {
                AutoTierSettings.saveDraft(AutoTierSettings.load())
            }
            MmkvManager.removeSubscription("first")
            add("replacement")
            assertEquals(listOf("first"), AutoTierSettings.load().groupIds)
        }
    }

    @Test
    fun televisionAndChainsStillSaveWithoutOptingIn() {
        for (sub in listOf(item, item.copy(prevProfile = "in"), item.copy(nextProfile = "out"))) {
            reset()
            MmkvManager.saveUserSubscription("first", sub, television = sub == item)
            assertEquals(sub, MmkvManager.decodeSubscription("first"))
            add("next")
            assertFalse(values.containsKey(key))
        }
    }
}
