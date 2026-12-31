package com.v2ray.ang.ui.mobile.routing

import android.content.Context
import android.content.res.Resources
import androidx.core.content.ContextCompat
import com.v2ray.ang.AngApplication
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.dto.entities.RulesetItem
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.MmkvTestStorage
import com.v2ray.ang.handler.SettingsChangeManager
import com.v2ray.ang.ui.mobile.compose.applyPendingVpnRestart
import com.v2ray.ang.ui.mobile.resolveRoutingDomains
import com.v2ray.ang.vm.PerAppProxyViewModel
import com.v2ray.ang.vm.RoutingEditViewModel
import com.v2ray.ang.vm.RoutingSettingsViewModel
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

class RoutingRestartAndUiTest {

    private val settingsValues = mutableMapOf<String, String>()
    private val settingsBoolValues = mutableMapOf<String, Boolean>()
    private val settingsSetValues = mutableMapOf<String, MutableSet<String>>()

    private lateinit var application: AngApplication
    private lateinit var localizedContext: Context

    @BeforeEach
    fun setUp() {
        settingsValues.clear()
        settingsBoolValues.clear()
        settingsSetValues.clear()
        SettingsChangeManager.consumeRestartService()
        SettingsChangeManager.consumeSetupGroupTab()

        MmkvTestStorage.resetAndBind(
            settingsValues = settingsValues,
            settingsBoolValues = settingsBoolValues,
        )
        whenever(MmkvTestStorage.settings.decodeStringSet(any())).thenAnswer {
            settingsSetValues[it.getArgument<String>(0)]?.toMutableSet()
        }
        whenever(MmkvTestStorage.settings.decodeStringSet(any(), anyOrNull())).thenAnswer {
            settingsSetValues[it.getArgument<String>(0)]?.toMutableSet()
                ?: it.getArgument<MutableSet<String>?>(1)
        }
        whenever(MmkvTestStorage.settings.encode(any<String>(), any<MutableSet<String>>())).thenAnswer {
            settingsSetValues[it.getArgument(0)] = it.getArgument<MutableSet<String>>(1).toMutableSet()
            true
        }

        val resources = mock<Resources>()
        whenever(resources.getStringArray(R.array.routing_domain_strategy))
            .thenReturn(arrayOf("AsIs", "IPIfNonMatch", "IPOnDemand"))
        localizedContext = mock<Context>()
        whenever(localizedContext.resources).thenReturn(resources)
        application = mock<AngApplication>()
        whenever(application.resources).thenReturn(resources)
        whenever(application.applicationContext).thenReturn(application)
    }

    private fun withLocalizedContext(block: () -> Unit) {
        mockStatic(ContextCompat::class.java).use { compat ->
            compat.`when`<Context> { ContextCompat.getContextForLanguage(any()) }.thenReturn(localizedContext)
            block()
        }
    }

    @Test
    fun routingSettingsMutationsMarkRestartAndPendingChanges() = withLocalizedContext {
        val ruleA = RulesetItem(id = "r1", remarks = "Rule A", domain = listOf("geosite:ru"), outboundTag = AppConfig.TAG_DIRECT, enabled = true)
        val ruleB = RulesetItem(id = "r2", remarks = "Rule B", port = "443", network = "udp", outboundTag = AppConfig.TAG_BLOCKED, enabled = true)
        MmkvManager.encodeRoutingRulesets(mutableListOf(ruleA, ruleB))

        val vm = RoutingSettingsViewModel(application)
        vm.reload()
        assertFalse(vm.hasPendingChanges.value)
        assertFalse(SettingsChangeManager.consumeRestartService())

        // Unchanged strategy does not trigger restart.
        vm.setDomainStrategy("AsIs")
        assertFalse(vm.hasPendingChanges.value)
        assertFalse(SettingsChangeManager.consumeRestartService())

        // Changed strategy marks restart and pending banner.
        vm.setDomainStrategy("IPIfNonMatch")
        assertTrue(vm.hasPendingChanges.value)
        assertTrue(SettingsChangeManager.consumeRestartService())
        assertTrue(vm.clearPendingChangesIfUnchanged(vm.currentChangeGeneration()))
        assertFalse(vm.hasPendingChanges.value)

        // Toggling a rule marks restart.
        vm.update(0, ruleA.copy(enabled = false))
        assertTrue(vm.hasPendingChanges.value)
        assertTrue(SettingsChangeManager.consumeRestartService())
        val genBeforeNext = vm.currentChangeGeneration()

        // Updating with identical item does not mark restart.
        vm.update(0, ruleA.copy(enabled = false))
        assertFalse(SettingsChangeManager.consumeRestartService())

        // Reordering by ID marks restart and advances generation, rejecting stale clear.
        vm.moveById("r1", "r2")
        assertTrue(vm.hasPendingChanges.value)
        assertTrue(SettingsChangeManager.consumeRestartService())
        assertEquals(listOf("r2", "r1"), vm.rulesetsFlow.value.map { it.id })
        assertFalse(vm.clearPendingChangesIfUnchanged(genBeforeNext))
        assertTrue(vm.hasPendingChanges.value)
        assertTrue(vm.clearPendingChangesIfUnchanged(vm.currentChangeGeneration()))
        assertFalse(vm.hasPendingChanges.value)
    }

    @Test
    fun routingEditSaveAndDeleteMarkRestartAndRejectBlankRemarks() {
        val editVm = RoutingEditViewModel(application)
        val newRule = RulesetItem(remarks = "RU Direct", domain = listOf("geosite:category-ru"), outboundTag = AppConfig.TAG_DIRECT)

        assertFalse(editVm.saveRulesetSync(-1, RulesetItem(remarks = "")))
        assertFalse(editVm.saveRulesetSync(-1, RulesetItem(remarks = "   ")))
        assertFalse(SettingsChangeManager.consumeRestartService())

        assertTrue(editVm.saveRulesetSync(-1, newRule))
        assertTrue(SettingsChangeManager.consumeRestartService())
        assertEquals(1, MmkvManager.decodeRoutingRulesets()?.size)

        assertTrue(editVm.deleteRulesetSync(0))
        assertTrue(SettingsChangeManager.consumeRestartService())
        assertTrue(MmkvManager.decodeRoutingRulesets().isNullOrEmpty())
    }

    @Test
    fun perAppProxyChangesTrackPendingBannerAndGenerationGuard() {
        val vm = PerAppProxyViewModel(application)
        assertFalse(vm.hasPendingChanges.value)

        // Enabling per-app proxy or switching bypass mode with no apps selected changes nothing effectively.
        vm.setPerAppProxyEnabled(true)
        assertFalse(vm.hasPendingChanges.value)
        assertFalse(SettingsChangeManager.consumeRestartService())

        vm.setBypassAppsEnabled(true)
        assertFalse(vm.hasPendingChanges.value)
        assertFalse(SettingsChangeManager.consumeRestartService())

        // Selecting an app creates a real effective change and raises the pending banner + restart flag.
        vm.toggle("com.example.bank")
        assertTrue(vm.hasPendingChanges.value)
        assertTrue(SettingsChangeManager.consumeRestartService())
        assertTrue("com.example.bank" in vm.blacklist.value)
        val genBeforeApply = vm.currentChangeGeneration()
        assertTrue(vm.clearPendingChangesIfUnchanged(genBeforeApply))
        assertFalse(vm.hasPendingChanges.value)

        // Toggling another app marks dirty; undoing it back to applied state clears banner and restart marker.
        vm.toggle("com.example.maps")
        assertTrue(vm.hasPendingChanges.value)
        val genBeforeUndo = vm.currentChangeGeneration()
        vm.toggle("com.example.maps")
        assertFalse(vm.hasPendingChanges.value)
        assertFalse(SettingsChangeManager.consumeRestartService())
        assertFalse(vm.clearPendingChangesIfUnchanged(genBeforeUndo))

        // Disabling per-app proxy while an app is applied is a real effective change.
        vm.setPerAppProxyEnabled(false)
        assertTrue(vm.hasPendingChanges.value)
        assertTrue(SettingsChangeManager.consumeRestartService())
    }

    @Test
    fun emptyRootAllowListDiffersFromCapturingAllApps() {
        settingsBoolValues[AppConfig.PREF_ROOT_MODE_ENABLE] = true
        settingsBoolValues[AppConfig.PREF_PER_APP_PROXY] = true
        val vm = PerAppProxyViewModel(application)
        vm.setPerAppProxyEnabled(false)
        assertTrue(vm.hasPendingChanges.value)
        assertTrue(SettingsChangeManager.consumeRestartService())
        vm.setPerAppProxyEnabled(true)
        assertFalse(vm.hasPendingChanges.value)
        vm.setBypassAppsEnabled(true)
        assertTrue(SettingsChangeManager.consumeRestartService())
    }

    @Test
    fun undoKeepsOtherRestartRequests() {
        val vm = PerAppProxyViewModel(application)
        vm.setPerAppProxyEnabled(true)
        vm.toggle("com.example.maps")
        SettingsChangeManager.makeRestartService()
        vm.toggle("com.example.maps")
        assertFalse(vm.hasPendingChanges.value)
        assertTrue(SettingsChangeManager.consumeRestartService())
        assertFalse(SettingsChangeManager.consumeRestartService())
    }

    @Test
    fun undoAfterExternalStartStillRestartsTheTunnel() {
        val vm = PerAppProxyViewModel(application)
        vm.setPerAppProxyEnabled(true)
        vm.setBypassAppsEnabled(true)
        vm.toggle("com.example.maps")
        vm.observeSession(1234L)
        vm.toggle("com.example.maps")
        assertTrue(vm.hasPendingChanges.value)
        assertTrue(SettingsChangeManager.consumeRestartService())
    }

    @Test
    fun undoDuringApplyKeepsRestartPendingAfterLateAcknowledgement() {
        val vm = PerAppProxyViewModel(application)
        vm.setPerAppProxyEnabled(true)
        vm.toggle("com.example.maps")
        val generation = vm.beginApply()
        lateinit var reply: (Boolean) -> Unit
        applyPendingVpnRestart(
            context = application,
            clearIfUnchanged = { vm.clearPendingChangesIfUnchanged(generation) },
            sendRestart = { _, callback -> reply = callback },
        )
        vm.toggle("com.example.maps")
        assertTrue(vm.hasPendingChanges.value)
        reply(true)
        assertTrue(vm.hasPendingChanges.value)
        assertTrue(SettingsChangeManager.consumeRestartService())
        assertTrue(vm.clearPendingChangesIfUnchanged(vm.beginApply()))
        assertFalse(vm.hasPendingChanges.value)
    }

    @Test
    fun applyPendingVpnRestartConsumesFlagOnlyWhenHandledAndUnchanged() {
        val vm = PerAppProxyViewModel(application)
        vm.setPerAppProxyEnabled(true)
        vm.toggle("com.example.bank")
        val gen1 = vm.currentChangeGeneration()

        // Unhandled broadcast (e.g. daemon temporarily unregistered during Proxy-only restart) keeps flag and banner.
        applyPendingVpnRestart(
            context = application,
            clearIfUnchanged = { vm.clearPendingChangesIfUnchanged(gen1) },
            sendRestart = { _, onResult -> onResult(false) },
        )
        assertTrue(vm.hasPendingChanges.value)
        assertTrue(SettingsChangeManager.consumeRestartService())

        // Newer edit arriving while broadcast is in flight keeps flag and banner intact.
        vm.toggle("com.example.maps")
        val gen2 = vm.currentChangeGeneration()
        var pendingCallback: ((Boolean) -> Unit)? = null
        applyPendingVpnRestart(
            context = application,
            clearIfUnchanged = { vm.clearPendingChangesIfUnchanged(gen2) },
            sendRestart = { _, onResult -> pendingCallback = onResult },
        )
        vm.toggle("com.example.taxi")
        pendingCallback?.invoke(true)
        assertTrue(vm.hasPendingChanges.value)
        assertTrue(SettingsChangeManager.consumeRestartService())

        // Handled broadcast with matching generation clears both banner and restart marker.
        SettingsChangeManager.makeRestartService()
        val gen3 = vm.currentChangeGeneration()
        applyPendingVpnRestart(
            context = application,
            clearIfUnchanged = { vm.clearPendingChangesIfUnchanged(gen3) },
            sendRestart = { _, onResult -> onResult(true) },
        )
        assertFalse(vm.hasPendingChanges.value)
        assertFalse(SettingsChangeManager.consumeRestartService())
    }

    @Test
    fun resolveRoutingDomainsPreservesCommaRegexWhenUnchangedAndSplitsEdits() {
        val original = listOf("regexp:^a{1,3}\\.example\\.com$", "geosite:ru")
        val displayed = original.joinToString(",")

        assertEquals(original, resolveRoutingDomains(displayed, original))
        assertEquals(
            listOf("geosite:ru", "example.com"),
            resolveRoutingDomains(" geosite:ru , , example.com ", original),
        )
        assertNull(resolveRoutingDomains("   ,  ", original))
    }

    @Test
    fun routingOutboundLabelAndConditionSummaryFormatCleanly() {
        assertEquals(R.string.routing_outbound_proxy, routingOutboundLabelRes(AppConfig.TAG_PROXY))
        assertEquals(R.string.routing_outbound_direct, routingOutboundLabelRes(AppConfig.TAG_DIRECT))
        assertEquals(R.string.routing_outbound_block, routingOutboundLabelRes(AppConfig.TAG_BLOCKED))
        assertNull(routingOutboundLabelRes("Helsinki 01"))

        val quic = RulesetItem(remarks = "QUIC", port = "443", network = "udp", outboundTag = AppConfig.TAG_BLOCKED)
        assertEquals("443, UDP", formatRuleConditionSummary(quic))

        val ru = RulesetItem(
            remarks = "Russia",
            domain = listOf("geosite:category-ru"),
            ip = listOf("geoip:ru"),
            network = "tcp,udp",
            outboundTag = AppConfig.TAG_DIRECT,
        )
        assertEquals("geosite:category-ru, geoip:ru", formatRuleConditionSummary(ru))

        val empty = RulesetItem(remarks = "Empty", network = "tcp,udp")
        assertNull(formatRuleConditionSummary(empty))
    }
}
