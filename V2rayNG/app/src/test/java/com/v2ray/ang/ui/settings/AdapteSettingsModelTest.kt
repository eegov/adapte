package com.v2ray.ang.ui.settings

import android.app.Application
import com.v2ray.ang.AppConfig
import com.v2ray.ang.handler.LocalProxyCredentials
import com.v2ray.ang.handler.MmkvTestStorage
import com.v2ray.ang.handler.SettingsChangeManager
import com.v2ray.ang.ui.mobile.compose.ThemeManager
import com.v2ray.ang.ui.mobile.compose.groupRowShape
import com.v2ray.ang.ui.mobile.settings.AdapteSettingsState
import com.v2ray.ang.ui.mobile.settings.AppColorChoice
import com.v2ray.ang.ui.mobile.settings.MainDiagnosticsHost
import com.v2ray.ang.ui.mobile.settings.SettingsDependencies
import com.v2ray.ang.ui.mobile.settings.SettingsSearchEntry
import com.v2ray.ang.ui.mobile.settings.filterSettingsEntries
import com.v2ray.ang.ui.mobile.settings.formatOptionalValue
import com.v2ray.ang.ui.mobile.settings.formatPasswordDisplay
import com.v2ray.ang.ui.mobile.settings.formatRootAppsSummary
import com.v2ray.ang.ui.mobile.settings.formatRootAutoSummary
import com.v2ray.ang.ui.mobile.settings.formatRootSubscriptionsSummary
import com.v2ray.ang.vm.MainViewModel
import com.v2ray.ang.vm.SettingsViewModel
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock

class AdapteSettingsModelTest {

    private lateinit var settingsStrings: MutableMap<String, String>
    private lateinit var settingsBools: MutableMap<String, Boolean>

    @BeforeEach
    fun setUp() {
        MmkvTestStorage.ensureInitialized()
        settingsStrings = mutableMapOf()
        settingsBools = mutableMapOf()
        MmkvTestStorage.resetAndBind(
            settingsValues = settingsStrings,
            settingsBoolValues = settingsBools,
        )
        SettingsChangeManager.consumeRestartService()
        SettingsChangeManager.consumeSetupGroupTab()
        ThemeManager.refresh()
    }

    @Test
    fun delayTimeoutUsesTheNativeDefaultAndValidatesBeforeSaving() {
        val vm = SettingsViewModel(mock<Application>())
        val state = AdapteSettingsState(vm, dynamicColorSupported = true)
        assertEquals("12", state.realPingTimeout)
        assertTrue(state.updateRealPingTimeout("12"))
        assertFalse(SettingsChangeManager.consumeRestartService())
        for (value in listOf("1", "60")) {
            assertTrue(state.updateRealPingTimeout(value))
            assertTrue(SettingsChangeManager.consumeRestartService())
            assertEquals(value, settingsStrings[AppConfig.PREF_REAL_PING_TIMEOUT])
            assertEquals(value, AdapteSettingsState(vm, dynamicColorSupported = true).realPingTimeout)
        }
        for (value in listOf("-1", "61", "bad")) {
            assertFalse(state.updateRealPingTimeout(value))
            assertEquals("60", settingsStrings[AppConfig.PREF_REAL_PING_TIMEOUT])
        }
        assertFalse(SettingsChangeManager.consumeRestartService())
        assertTrue(state.updateRealPingTimeout(""))
        assertEquals("0", settingsStrings[AppConfig.PREF_REAL_PING_TIMEOUT])
        assertEquals("12", state.realPingTimeout)
        assertTrue(SettingsChangeManager.consumeRestartService())
    }

    @Test
    fun dynamicColorDefaultsToFalseSoFlagColorsWorkByDefault() {
        assertFalse(ThemeManager.DEFAULT_DYNAMIC_COLOR)
        assertFalse(ThemeManager.dynamicColorEnabled.value)
        assertEquals(AppColorChoice.Flag, AppColorChoice.fromDynamicColor(ThemeManager.dynamicColorEnabled.value))

        val viewModel = SettingsViewModel(mock<Application>())
        val state = AdapteSettingsState(viewModel, dynamicColorSupported = true)
        assertFalse(state.dynamicColor)
    }

    @Test
    fun switchingAppColorUpdatesThemeManagerWithoutRestartingVpn() {
        val viewModel = SettingsViewModel(mock<Application>())
        val state = AdapteSettingsState(viewModel, dynamicColorSupported = true)

        state.updateAppColor(AppColorChoice.Wallpaper)
        assertTrue(state.dynamicColor)
        assertTrue(ThemeManager.dynamicColorEnabled.value)
        assertEquals(true, settingsBools[AppConfig.PREF_DYNAMIC_COLOR])
        assertFalse(SettingsChangeManager.consumeRestartService())

        state.updateAppColor(AppColorChoice.Flag)
        assertFalse(state.dynamicColor)
        assertFalse(ThemeManager.dynamicColorEnabled.value)
        assertEquals(false, settingsBools[AppConfig.PREF_DYNAMIC_COLOR])
        assertFalse(SettingsChangeManager.consumeRestartService())
    }

    @Test
    fun wallpaperColorChoiceIsIgnoredBeforeAndroid12() {
        settingsBools[AppConfig.PREF_DYNAMIC_COLOR] = true
        val viewModel = SettingsViewModel(mock<Application>())
        val state = AdapteSettingsState(viewModel, dynamicColorSupported = false)

        assertFalse(state.dynamicColor)
        assertFalse(ThemeManager.dynamicColorEnabled.value)

        state.updateAppColor(AppColorChoice.Wallpaper)
        assertFalse(state.dynamicColor)
        assertFalse(ThemeManager.dynamicColorEnabled.value)
    }

    @Test
    fun coreAndVpnSettingsRequestServiceRestartOnChange() {
        val viewModel = SettingsViewModel(mock<Application>())
        val state = AdapteSettingsState(viewModel, dynamicColorSupported = true)

        state.updateVpnMtu("1400")
        assertEquals("1400", settingsStrings[AppConfig.PREF_VPN_MTU])
        assertTrue(SettingsChangeManager.consumeRestartService())

        state.updateUiModeNight("2")
        assertEquals("2", ThemeManager.themeMode.value)
        assertFalse(SettingsChangeManager.consumeRestartService())
    }

    @Test
    fun togglingSpeedInNotificationNotifiesDaemonWithoutRestartingVpn() {
        val viewModel = SettingsViewModel(mock<Application>())
        val notified = mutableListOf<Boolean>()
        val state = AdapteSettingsState(
            viewModel,
            dynamicColorSupported = true,
            onSpeedSettingChanged = { notified.add(it) },
        )

        state.updateSpeedEnabled(true)
        assertEquals(true, settingsBools[AppConfig.PREF_SPEED_ENABLED])
        assertFalse(SettingsChangeManager.consumeRestartService())
        assertEquals(listOf(true), notified)

        state.updateSpeedEnabled(false)
        assertEquals(false, settingsBools[AppConfig.PREF_SPEED_ENABLED])
        assertFalse(SettingsChangeManager.consumeRestartService())
        assertEquals(listOf(true, false), notified)
    }

    @Test
    fun credentialChangesMarkRestartOnlyAfterSavingAndDisableAndroidHttpProxy() = runBlocking {
        val state = AdapteSettingsState(SettingsViewModel(mock<Application>()), dynamicColorSupported = true)
        state.updateUseHevTun(false)
        assertTrue(state.deps.copy(root = true).localProxyForced)
        assertTrue(state.deps.copy(sharing = true).localProxyForced)
        assertFalse(state.deps.localProxyForced)
        SettingsChangeManager.consumeRestartService()
        val draft = LocalProxyCredentials.generate()
        assertFalse(SettingsChangeManager.consumeRestartService())
        assertTrue(state.updateCredentials(draft))
        assertTrue(SettingsChangeManager.consumeRestartService())
        assertFalse(state.deps.httpProxyAvailable)
        state.updateAppendHttpProxy(true)
        assertFalse(state.appendHttpProxy)
        assertTrue(state.updateCredentials(draft))
        assertFalse(SettingsChangeManager.consumeRestartService())
        assertTrue(state.updateCredentials(LocalProxyCredentials("", "")))
        assertTrue(state.deps.httpProxyAvailable)
    }

    @Test
    fun hevAndLocalProxySideEffectsMatchLegacySettings() {
        val viewModel = SettingsViewModel(mock<Application>())
        val state = AdapteSettingsState(viewModel, dynamicColorSupported = true)

        // With VPN + HEV on, local proxy cannot be disabled.
        assertTrue(state.deps.localProxyForced)
        state.updateEnableLocalProxy(false)
        assertTrue(state.enableLocalProxy)

        // Turning HEV off allows disabling local proxy, which also turns off appendHttpProxy.
        state.updateAppendHttpProxy(true)
        assertTrue(state.appendHttpProxy)
        state.updateUseHevTun(false)
        assertFalse(state.deps.localProxyForced)
        state.updateEnableLocalProxy(false)
        assertFalse(state.enableLocalProxy)
        assertFalse(state.appendHttpProxy)

        // Turning HEV back on re-enables local proxy.
        state.updateUseHevTun(true)
        assertTrue(state.enableLocalProxy)
    }

    @Test
    fun dependencyRulesMatchVpnAndProxyModes() {
        val vpnLocalDnsOff = SettingsDependencies(
            mode = AppConfig.VPN,
            localDns = false,
            useHevTun = true,
            enableLocalProxy = false,
            dynamicSocksPort = false,
            fragment = false,
        )
        assertTrue(vpnLocalDnsOff.isVpn)
        assertTrue(vpnLocalDnsOff.hevTunEnabled)
        assertTrue(vpnLocalDnsOff.localProxyForced)
        assertTrue(vpnLocalDnsOff.effectiveLocalProxy)
        assertTrue(vpnLocalDnsOff.localDnsEnabled)
        assertFalse(vpnLocalDnsOff.fakeDnsEnabled)
        assertTrue(vpnLocalDnsOff.vpnDnsEnabled)
        assertTrue(vpnLocalDnsOff.socksPortEnabled)
        assertFalse(vpnLocalDnsOff.fragmentChildrenEnabled)

        val vpnLocalDnsOn = vpnLocalDnsOff.copy(localDns = true, dynamicSocksPort = true, fragment = true)
        assertTrue(vpnLocalDnsOn.fakeDnsEnabled)
        assertFalse(vpnLocalDnsOn.vpnDnsEnabled)
        assertFalse(vpnLocalDnsOn.socksPortEnabled)
        assertTrue(vpnLocalDnsOn.fragmentChildrenEnabled)

        val proxyOnly = vpnLocalDnsOff.copy(mode = "Proxy only")
        assertFalse(proxyOnly.isVpn)
        assertFalse(proxyOnly.hevTunEnabled)
        assertFalse(proxyOnly.localProxyForced)
        assertFalse(proxyOnly.effectiveLocalProxy)
        assertFalse(proxyOnly.localDnsEnabled)
        assertFalse(proxyOnly.fakeDnsEnabled)
        assertFalse(proxyOnly.vpnDnsEnabled)
        assertFalse(proxyOnly.socksPortEnabled)
    }

    @Test
    fun searchFiltersAcrossTitleSubtitleSectionAndKeywords() {
        val entries = listOf(
            SettingsSearchEntry("dns", "Через VPN", sectionTitle = "DNS", keywords = "remote dns doh"),
            SettingsSearchEntry("mtu", "MTU", sectionTitle = "Туннель", keywords = "vpn mtu"),
            SettingsSearchEntry("color", "Цвет приложения", sectionTitle = "Внешний вид", keywords = "flag wallpaper"),
        )
        assertTrue(filterSettingsEntries(entries, "   ").isEmpty())
        assertEquals(listOf("dns"), filterSettingsEntries(entries, "dns").map { it.id })
        assertEquals(listOf("mtu"), filterSettingsEntries(entries, "туннель").map { it.id })
        assertEquals(listOf("color"), filterSettingsEntries(entries, "WALLPAPER").map { it.id })
    }

    @Test
    fun groupRowShapeUsesLargeOuterAndSmallInnerCorners() {
        val single = groupRowShape(0, 1)
        assertEquals(single.topStart, single.bottomStart)

        val first = groupRowShape(0, 3)
        val middle = groupRowShape(1, 3)
        val last = groupRowShape(2, 3)
        assertEquals(single.topStart, first.topStart)
        assertEquals(middle.topStart, first.bottomStart)
        assertEquals(middle.bottomStart, last.topStart)
        assertEquals(single.bottomStart, last.bottomStart)
    }

    @Test
    fun summaryFormattersProduceExpectedDisplayText() {
        assertEquals("Пока нет", formatRootSubscriptionsSummary(emptyList(), "Пока нет"))
        assertEquals("Лайм, Резерв", formatRootSubscriptionsSummary(listOf("Лайм", " ", "Резерв"), "Пока нет"))

        assertEquals(
            "Выключено",
            formatRootAutoSummary(emptyList(), false, { "Вкл: $it" }, { "Пауза: $it" }, ", потом ", "Выключено"),
        )
        assertEquals(
            "Вкл: Лайм, потом Резерв",
            formatRootAutoSummary(listOf("Лайм", "Резерв"), false, { "Вкл: $it" }, { "Пауза: $it" }, ", потом ", "Выключено"),
        )
        assertEquals(
            "Пауза: Лайм",
            formatRootAutoSummary(listOf("Лайм"), true, { "Вкл: $it" }, { "Пауза: $it" }, ", потом ", "Выключено"),
        )

        assertEquals("Все", formatRootAppsSummary(false, false, "Все", "Выбранные", "Кроме"))
        assertEquals("Выбранные", formatRootAppsSummary(true, false, "Все", "Выбранные", "Кроме"))
        assertEquals("Кроме", formatRootAppsSummary(true, true, "Все", "Выбранные", "Кроме"))

        assertEquals("Не задан", formatPasswordDisplay("", "Не задан"))
        assertEquals("••••••••", formatPasswordDisplay("secret", "Не задан"))
        assertEquals("Не задан", formatOptionalValue("   ", "Не задан"))
        assertEquals("1500", formatOptionalValue("1500", "Не задан"))
    }

    @Test
    fun observatoryValidationRejectsInvalidValuesAndPersistsValidOnes() {
        val viewModel = SettingsViewModel(mock<Application>())
        val state = AdapteSettingsState(viewModel, dynamicColorSupported = true)

        assertFalse(state.updateObservatoryLeastPingInterval("abc"))
        assertEquals(AppConfig.OBSERVATORY_LEAST_PING_INTERVAL, state.observatoryLeastPingInterval)
        assertFalse(SettingsChangeManager.consumeRestartService())

        assertTrue(state.updateObservatoryLeastPingInterval(" 45s "))
        assertEquals("45s", state.observatoryLeastPingInterval)
        assertEquals("45s", settingsStrings[AppConfig.PREF_OBSERVATORY_LEAST_PING_INTERVAL])
        assertTrue(SettingsChangeManager.consumeRestartService())

        assertFalse(state.updateObservatoryLeastLoadSampling("0"))
        assertFalse(state.updateObservatoryLeastLoadSampling("-2"))
        assertEquals(AppConfig.OBSERVATORY_LEAST_LOAD_SAMPLING, state.observatoryLeastLoadSampling)

        assertTrue(state.updateObservatoryLeastLoadSampling(" 4 "))
        assertEquals("4", state.observatoryLeastLoadSampling)
        assertEquals("4", settingsStrings[AppConfig.PREF_OBSERVATORY_LEAST_LOAD_SAMPLING])
        assertTrue(SettingsChangeManager.consumeRestartService())

        assertFalse(state.updateObservatoryLeastLoadTimeout("bad"))
        assertTrue(state.updateObservatoryLeastLoadTimeout("15s"))
        assertEquals("15s", state.observatoryLeastLoadTimeout)
    }

    @Test
    fun diagnosticsHostTracksAttachedViewModelAndIgnoresStaleDetach() {
        val first = mock<MainViewModel>()
        val second = mock<MainViewModel>()

        MainDiagnosticsHost.attach(first)
        assertSame(first, MainDiagnosticsHost.current())

        MainDiagnosticsHost.attach(second)
        assertSame(second, MainDiagnosticsHost.current())

        MainDiagnosticsHost.detach(first)
        assertSame(second, MainDiagnosticsHost.current())

        MainDiagnosticsHost.detach(second)
        assertNull(MainDiagnosticsHost.current())
    }
}
