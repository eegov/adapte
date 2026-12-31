package com.v2ray.ang.ui.mobile.settings

import android.os.Build
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.v2ray.ang.AppConfig
import com.v2ray.ang.core.CoreNativeManager
import com.v2ray.ang.handler.AppLocaleManager
import com.v2ray.ang.handler.DelayTimeout
import com.v2ray.ang.handler.AutoTierSettings
import com.v2ray.ang.handler.LocalProxyCredentials
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.SettingsChangeManager
import com.v2ray.ang.root.RootManager
import com.v2ray.ang.ui.mobile.compose.ThemeManager
import com.v2ray.ang.vm.SettingsViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Dynamic summaries shown on the root settings screen and core info note. */
data class RootSummaries(
    val subscriptionNames: List<String> = emptyList(),
    val autoTierGroupNames: List<String> = emptyList(),
    val autoTierPaused: Boolean = false,
    val perAppProxyEnabled: Boolean = false,
    val bypassAppsEnabled: Boolean = false,
    val coreVersion: String = "",
)

/**
 * Holds all persisted settings for the new Adapté settings UI.
 * Writes synchronously to MMKV and notifies [SettingsChangeManager] so immediate Back presses never drop edits.
 */
@Stable
class AdapteSettingsState(
    private val viewModel: SettingsViewModel,
    val dynamicColorSupported: Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S,
    private val onSpeedSettingChanged: (Boolean) -> Unit = viewModel::notifySpeedSettingChanged,
) {
    // Appearance
    var uiModeNight by mutableStateOf(readString(AppConfig.PREF_UI_MODE_NIGHT, "0"))
        private set
    var dynamicColor by mutableStateOf(readBool(AppConfig.PREF_DYNAMIC_COLOR, ThemeManager.DEFAULT_DYNAMIC_COLOR))
        private set
    var doubleColumnDisplay by mutableStateOf(readBool(AppConfig.PREF_DOUBLE_COLUMN_DISPLAY, false))
        private set
    var groupAllDisplay by mutableStateOf(readBool(AppConfig.PREF_GROUP_ALL_DISPLAY, false))
        private set
    var language by mutableStateOf(readString(AppConfig.PREF_LANGUAGE, "auto"))
        private set
    var speedEnabled by mutableStateOf(readBool(AppConfig.PREF_SPEED_ENABLED, false))
        private set
    var confirmRemove by mutableStateOf(readBool(AppConfig.PREF_CONFIRM_REMOVE, false))
        private set

    // Connection
    var isBooted by mutableStateOf(readBool(AppConfig.PREF_IS_BOOTED, false))
        private set
    var vpnBypassLan by mutableStateOf(readString(AppConfig.PREF_VPN_BYPASS_LAN, AppConfig.DEFAULT_VPN_BYPASS_LAN))
        private set
    var ipv6Enabled by mutableStateOf(readBool(AppConfig.PREF_IPV6_ENABLED, false))
        private set
    var preferIpv6 by mutableStateOf(readBool(AppConfig.PREF_PREFER_IPV6, false))
        private set
    var mode by mutableStateOf(readString(AppConfig.PREF_MODE, AppConfig.VPN))
        private set

    // Server check
    var autoSortAfterTest by mutableStateOf(readBool(AppConfig.PREF_AUTO_SORT_AFTER_TEST, false))
        private set
    var autoRemoveInvalidAfterTest by mutableStateOf(readBool(AppConfig.PREF_AUTO_REMOVE_INVALID_AFTER_TEST, false))
        private set
    var delayTestUrl by mutableStateOf(readString(AppConfig.PREF_DELAY_TEST_URL, ""))
        private set
    var realPingTimeout by mutableStateOf(readPingTimeout())
        private set
    var realPingConcurrency by mutableStateOf(readString(AppConfig.PREF_REAL_PING_CONCURRENCY, "16"))
        private set
    var ipApiUrl by mutableStateOf(readString(AppConfig.PREF_IP_API_URL, ""))
        private set

    // DNS
    var remoteDns by mutableStateOf(readString(AppConfig.PREF_REMOTE_DNS, ""))
        private set
    var domesticDns by mutableStateOf(readString(AppConfig.PREF_DOMESTIC_DNS, ""))
        private set
    var vpnDns by mutableStateOf(readString(AppConfig.PREF_VPN_DNS, ""))
        private set
    var dnsHosts by mutableStateOf(readString(AppConfig.PREF_DNS_HOSTS, ""))
        private set
    var localDns by mutableStateOf(readBool(AppConfig.PREF_LOCAL_DNS_ENABLED, false))
        private set
    var fakeDns by mutableStateOf(readBool(AppConfig.PREF_FAKE_DNS_ENABLED, false))
        private set
    var dnsParallelQuery by mutableStateOf(readBool(AppConfig.PREF_DNS_PARALLEL_QUERY, false))
        private set
    var dnsServeStale by mutableStateOf(readBool(AppConfig.PREF_DNS_SERVE_STALE, false))
        private set
    var validateRegion by mutableStateOf(readBool(AppConfig.PREF_DNS_VALIDATE_REGION, true))
        private set
    var outboundResolveMethod by mutableStateOf(
        readString(AppConfig.PREF_OUTBOUND_DOMAIN_RESOLVE_METHOD, AppConfig.DEFAULT_OUTBOUND_DOMAIN_RESOLVE_METHOD)
    )
        private set

    // Local proxy
    var enableLocalProxy by mutableStateOf(readBool(AppConfig.PREF_ENABLE_LOCAL_PROXY, true))
        private set
    var socksPort by mutableStateOf(readString(AppConfig.PREF_SOCKS_PORT, ""))
        private set
    var dynamicSocksPort by mutableStateOf(readBool(AppConfig.PREF_DYNAMIC_SOCKS_PORT, false))
        private set
    var socksUsername by mutableStateOf(readString(AppConfig.PREF_SOCKS_USERNAME, ""))
        private set
    var socksPassword by mutableStateOf(readString(AppConfig.PREF_SOCKS_PASSWORD, ""))
        private set
    var socksEnableUdp by mutableStateOf(readBool(AppConfig.PREF_SOCKS_ENABLE_UDP, AppConfig.DEFAULT_SOCKS_ENABLE_UDP))
        private set
    var proxySharing by mutableStateOf(readBool(AppConfig.PREF_PROXY_SHARING, false))
        private set
    var appendHttpProxy by mutableStateOf(readBool(AppConfig.PREF_APPEND_HTTP_PROXY, false))
        private set

    // Fragment
    var fragment by mutableStateOf(readBool(AppConfig.PREF_FRAGMENT_ENABLED, false))
        private set
    var fragmentPackets by mutableStateOf(readString(AppConfig.PREF_FRAGMENT_PACKETS, "tlshello"))
        private set
    var fragmentLength by mutableStateOf(readString(AppConfig.PREF_FRAGMENT_LENGTH, "50-100"))
        private set
    var fragmentInterval by mutableStateOf(readString(AppConfig.PREF_FRAGMENT_INTERVAL, "10-20"))
        private set
    var fragmentMaxSplit by mutableStateOf(readString(AppConfig.PREF_FRAGMENT_MAXSPLIT, "10"))
        private set

    // Core
    var sniffingEnabled by mutableStateOf(readBool(AppConfig.PREF_SNIFFING_ENABLED, true))
        private set
    var routeOnlyEnabled by mutableStateOf(readBool(AppConfig.PREF_ROUTE_ONLY_ENABLED, false))
        private set
    var coreLogLevel by mutableStateOf(readString(AppConfig.PREF_LOGLEVEL, "warning"))
        private set
    var hysteriaPortHoppingInterval by mutableStateOf(readString(AppConfig.PREF_HYSTERIA_PORT_HOPPING_INTERVAL, "30"))
        private set

    // Tunnel
    var vpnMtu by mutableStateOf(readString(AppConfig.PREF_VPN_MTU, ""))
        private set
    var vpnInterfaceAddress by mutableStateOf(readString(AppConfig.PREF_VPN_INTERFACE_ADDRESS_CONFIG_INDEX, "0"))
        private set
    var useHevTun by mutableStateOf(readBool(AppConfig.PREF_USE_HEV_TUNNEL, true))
        private set
    var hevTunLogLevel by mutableStateOf(readString(AppConfig.PREF_HEV_TUNNEL_LOGLEVEL, AppConfig.DEFAULT_HEV_TUNNEL_LOGLEVEL))
        private set
    var hevTunRwTimeout by mutableStateOf(readString(AppConfig.PREF_HEV_TUNNEL_RW_TIMEOUT, ""))
        private set

    // Observatory
    var observatoryLeastPingInterval by mutableStateOf(
        readString(AppConfig.PREF_OBSERVATORY_LEAST_PING_INTERVAL, AppConfig.OBSERVATORY_LEAST_PING_INTERVAL)
    )
        private set
    var observatoryLeastLoadInterval by mutableStateOf(
        readString(AppConfig.PREF_OBSERVATORY_LEAST_LOAD_INTERVAL, AppConfig.OBSERVATORY_LEAST_LOAD_INTERVAL)
    )
        private set
    var observatoryLeastLoadMethod by mutableStateOf(
        readString(AppConfig.PREF_OBSERVATORY_LEAST_LOAD_METHOD, AppConfig.OBSERVATORY_LEAST_LOAD_METHOD)
    )
        private set
    var observatoryLeastLoadSampling by mutableStateOf(
        readString(AppConfig.PREF_OBSERVATORY_LEAST_LOAD_SAMPLING, AppConfig.OBSERVATORY_LEAST_LOAD_SAMPLING)
    )
        private set
    var observatoryLeastLoadTimeout by mutableStateOf(
        readString(AppConfig.PREF_OBSERVATORY_LEAST_LOAD_TIMEOUT, AppConfig.OBSERVATORY_LEAST_LOAD_TIMEOUT)
    )
        private set

    // Root
    var enableRootMode by mutableStateOf(readBool(AppConfig.PREF_ROOT_MODE_ENABLE, false))
        private set
    var lanSharing by mutableStateOf(readBool(AppConfig.PREF_ROOT_LAN_SHARING, false))
        private set

    var summaries by mutableStateOf(RootSummaries())
        private set

    val deps: SettingsDependencies
        get() = SettingsDependencies(
            mode = mode,
            localDns = localDns,
            useHevTun = useHevTun,
            enableLocalProxy = enableLocalProxy,
            dynamicSocksPort = dynamicSocksPort,
            fragment = fragment,
            root = enableRootMode,
            sharing = lanSharing,
            authenticated = socksUsername.isNotBlank() && socksPassword.isNotBlank(),
        )

    init {
        if (!dynamicColorSupported && dynamicColor) {
            dynamicColor = false
            ThemeManager.setDynamicColorEnabled(false)
        }
    }

    /** Reloads root summaries and persisted settings off the main thread without loading native Go libs. */
    suspend fun refreshFromStorage() {
        val currentCoreVersion = summaries.coreVersion
        val loaded = withContext(Dispatchers.IO) {
            val subs = MmkvManager.decodeSubscriptions()
            val subsById = subs.associateBy { it.guid }
            val subNames = subs.mapNotNull { it.subscription.remarks.trim().takeIf { r -> r.isNotEmpty() } }
            val autoTier = AutoTierSettings.load()
            val autoNames = autoTier.groupIds.mapNotNull { id ->
                subsById[id]?.subscription?.remarks?.trim()?.takeIf { it.isNotEmpty() }
            }
            val perApp = MmkvManager.decodeSettingsBool(AppConfig.PREF_PER_APP_PROXY, false)
            val bypass = MmkvManager.decodeSettingsBool(AppConfig.PREF_BYPASS_APPS, false)
            RootSummaries(
                subscriptionNames = subNames,
                autoTierGroupNames = autoNames,
                autoTierPaused = autoTier.paused,
                perAppProxyEnabled = perApp,
                bypassAppsEnabled = bypass,
                coreVersion = currentCoreVersion,
            )
        }
        summaries = loaded
        syncAllValuesFromMmkv()
        // A restored backup writes the theme past ThemeManager.
        ThemeManager.refresh()
    }

    /** Loads the Xray core version on demand (only when the Core settings page is opened). */
    suspend fun loadCoreVersion() {
        if (summaries.coreVersion.isNotEmpty()) return
        val version = withContext(Dispatchers.IO) { CoreNativeManager.getLibVersion() }
        summaries = summaries.copy(coreVersion = version)
    }

    private fun syncAllValuesFromMmkv() {
        uiModeNight = readString(AppConfig.PREF_UI_MODE_NIGHT, "0")
        dynamicColor = if (dynamicColorSupported) {
            readBool(AppConfig.PREF_DYNAMIC_COLOR, ThemeManager.DEFAULT_DYNAMIC_COLOR)
        } else {
            false
        }
        doubleColumnDisplay = readBool(AppConfig.PREF_DOUBLE_COLUMN_DISPLAY, false)
        groupAllDisplay = readBool(AppConfig.PREF_GROUP_ALL_DISPLAY, false)
        language = readString(AppConfig.PREF_LANGUAGE, "auto")
        speedEnabled = readBool(AppConfig.PREF_SPEED_ENABLED, false)
        confirmRemove = readBool(AppConfig.PREF_CONFIRM_REMOVE, false)

        isBooted = readBool(AppConfig.PREF_IS_BOOTED, false)
        vpnBypassLan = readString(AppConfig.PREF_VPN_BYPASS_LAN, AppConfig.DEFAULT_VPN_BYPASS_LAN)
        ipv6Enabled = readBool(AppConfig.PREF_IPV6_ENABLED, false)
        preferIpv6 = readBool(AppConfig.PREF_PREFER_IPV6, false)
        mode = readString(AppConfig.PREF_MODE, AppConfig.VPN)

        autoSortAfterTest = readBool(AppConfig.PREF_AUTO_SORT_AFTER_TEST, false)
        autoRemoveInvalidAfterTest = readBool(AppConfig.PREF_AUTO_REMOVE_INVALID_AFTER_TEST, false)
        delayTestUrl = readString(AppConfig.PREF_DELAY_TEST_URL, "")
        realPingTimeout = readPingTimeout()
        realPingConcurrency = readString(AppConfig.PREF_REAL_PING_CONCURRENCY, "16")
        ipApiUrl = readString(AppConfig.PREF_IP_API_URL, "")

        remoteDns = readString(AppConfig.PREF_REMOTE_DNS, "")
        domesticDns = readString(AppConfig.PREF_DOMESTIC_DNS, "")
        vpnDns = readString(AppConfig.PREF_VPN_DNS, "")
        dnsHosts = readString(AppConfig.PREF_DNS_HOSTS, "")
        localDns = readBool(AppConfig.PREF_LOCAL_DNS_ENABLED, false)
        fakeDns = readBool(AppConfig.PREF_FAKE_DNS_ENABLED, false)
        dnsParallelQuery = readBool(AppConfig.PREF_DNS_PARALLEL_QUERY, false)
        dnsServeStale = readBool(AppConfig.PREF_DNS_SERVE_STALE, false)
        validateRegion = readBool(AppConfig.PREF_DNS_VALIDATE_REGION, true)
        outboundResolveMethod = readString(
            AppConfig.PREF_OUTBOUND_DOMAIN_RESOLVE_METHOD,
            AppConfig.DEFAULT_OUTBOUND_DOMAIN_RESOLVE_METHOD,
        )

        enableLocalProxy = readBool(AppConfig.PREF_ENABLE_LOCAL_PROXY, true)
        socksPort = readString(AppConfig.PREF_SOCKS_PORT, "")
        dynamicSocksPort = readBool(AppConfig.PREF_DYNAMIC_SOCKS_PORT, false)
        socksUsername = readString(AppConfig.PREF_SOCKS_USERNAME, "")
        socksPassword = readString(AppConfig.PREF_SOCKS_PASSWORD, "")
        socksEnableUdp = readBool(AppConfig.PREF_SOCKS_ENABLE_UDP, AppConfig.DEFAULT_SOCKS_ENABLE_UDP)
        proxySharing = readBool(AppConfig.PREF_PROXY_SHARING, false)
        appendHttpProxy = readBool(AppConfig.PREF_APPEND_HTTP_PROXY, false)

        fragment = readBool(AppConfig.PREF_FRAGMENT_ENABLED, false)
        fragmentPackets = readString(AppConfig.PREF_FRAGMENT_PACKETS, "tlshello")
        fragmentLength = readString(AppConfig.PREF_FRAGMENT_LENGTH, "50-100")
        fragmentInterval = readString(AppConfig.PREF_FRAGMENT_INTERVAL, "10-20")
        fragmentMaxSplit = readString(AppConfig.PREF_FRAGMENT_MAXSPLIT, "10")

        sniffingEnabled = readBool(AppConfig.PREF_SNIFFING_ENABLED, true)
        routeOnlyEnabled = readBool(AppConfig.PREF_ROUTE_ONLY_ENABLED, false)
        coreLogLevel = readString(AppConfig.PREF_LOGLEVEL, "warning")
        hysteriaPortHoppingInterval = readString(AppConfig.PREF_HYSTERIA_PORT_HOPPING_INTERVAL, "30")

        vpnMtu = readString(AppConfig.PREF_VPN_MTU, "")
        vpnInterfaceAddress = readString(AppConfig.PREF_VPN_INTERFACE_ADDRESS_CONFIG_INDEX, "0")
        useHevTun = readBool(AppConfig.PREF_USE_HEV_TUNNEL, true)
        hevTunLogLevel = readString(AppConfig.PREF_HEV_TUNNEL_LOGLEVEL, AppConfig.DEFAULT_HEV_TUNNEL_LOGLEVEL)
        hevTunRwTimeout = readString(AppConfig.PREF_HEV_TUNNEL_RW_TIMEOUT, "")

        observatoryLeastPingInterval = readString(
            AppConfig.PREF_OBSERVATORY_LEAST_PING_INTERVAL,
            AppConfig.OBSERVATORY_LEAST_PING_INTERVAL,
        )
        observatoryLeastLoadInterval = readString(
            AppConfig.PREF_OBSERVATORY_LEAST_LOAD_INTERVAL,
            AppConfig.OBSERVATORY_LEAST_LOAD_INTERVAL,
        )
        observatoryLeastLoadMethod = readString(
            AppConfig.PREF_OBSERVATORY_LEAST_LOAD_METHOD,
            AppConfig.OBSERVATORY_LEAST_LOAD_METHOD,
        )
        observatoryLeastLoadSampling = readString(
            AppConfig.PREF_OBSERVATORY_LEAST_LOAD_SAMPLING,
            AppConfig.OBSERVATORY_LEAST_LOAD_SAMPLING,
        )
        observatoryLeastLoadTimeout = readString(
            AppConfig.PREF_OBSERVATORY_LEAST_LOAD_TIMEOUT,
            AppConfig.OBSERVATORY_LEAST_LOAD_TIMEOUT,
        )

        enableRootMode = readBool(AppConfig.PREF_ROOT_MODE_ENABLE, false)
        lanSharing = readBool(AppConfig.PREF_ROOT_LAN_SHARING, false)
    }

    // --- Mutators ---

    fun updateUiModeNight(value: String) {
        if (uiModeNight == value) return
        uiModeNight = value
        ThemeManager.setThemeMode(value)
        SettingsChangeManager.notifySettingChanged(AppConfig.PREF_UI_MODE_NIGHT)
    }

    fun updateAppColor(choice: AppColorChoice) {
        val enabled = choice.dynamicColorEnabled
        if (enabled && !dynamicColorSupported) return
        if (dynamicColor == enabled) return
        dynamicColor = enabled
        ThemeManager.setDynamicColorEnabled(enabled)
        SettingsChangeManager.notifySettingChanged(AppConfig.PREF_DYNAMIC_COLOR)
    }

    fun updateDoubleColumnDisplay(value: Boolean) {
        if (doubleColumnDisplay == value) return
        doubleColumnDisplay = value
        persistBool(AppConfig.PREF_DOUBLE_COLUMN_DISPLAY, value)
    }

    fun updateGroupAllDisplay(value: Boolean) {
        if (groupAllDisplay == value) return
        groupAllDisplay = value
        persistBool(AppConfig.PREF_GROUP_ALL_DISPLAY, value)
    }

    fun updateLanguage(code: String) {
        // No early return: after a restored backup the stored code can differ from the applied language.
        language = code
        AppLocaleManager.setApplicationLanguage(code)
    }

    fun updateSpeedEnabled(value: Boolean) {
        if (speedEnabled == value) return
        speedEnabled = value
        persistBool(AppConfig.PREF_SPEED_ENABLED, value)
        onSpeedSettingChanged(value)
    }

    fun updateConfirmRemove(value: Boolean) {
        if (confirmRemove == value) return
        confirmRemove = value
        persistBool(AppConfig.PREF_CONFIRM_REMOVE, value)
    }

    fun updateIsBooted(value: Boolean) {
        if (isBooted == value) return
        isBooted = value
        persistBool(AppConfig.PREF_IS_BOOTED, value)
    }

    fun updateVpnBypassLan(value: String) {
        if (vpnBypassLan == value) return
        vpnBypassLan = value
        persistString(AppConfig.PREF_VPN_BYPASS_LAN, value)
    }

    fun updateIpv6Enabled(value: Boolean) {
        if (ipv6Enabled == value) return
        ipv6Enabled = value
        persistBool(AppConfig.PREF_IPV6_ENABLED, value)
    }

    fun updatePreferIpv6(value: Boolean) {
        if (preferIpv6 == value) return
        preferIpv6 = value
        persistBool(AppConfig.PREF_PREFER_IPV6, value)
    }

    fun updateMode(value: String) {
        if (mode == value) return
        mode = value
        persistString(AppConfig.PREF_MODE, value)
    }

    fun updateAutoSortAfterTest(value: Boolean) {
        if (autoSortAfterTest == value) return
        autoSortAfterTest = value
        persistBool(AppConfig.PREF_AUTO_SORT_AFTER_TEST, value)
    }

    fun updateAutoRemoveInvalidAfterTest(value: Boolean) {
        if (autoRemoveInvalidAfterTest == value) return
        autoRemoveInvalidAfterTest = value
        persistBool(AppConfig.PREF_AUTO_REMOVE_INVALID_AFTER_TEST, value)
    }

    fun updateDelayTestUrl(value: String) {
        if (delayTestUrl == value) return
        delayTestUrl = value
        persistString(AppConfig.PREF_DELAY_TEST_URL, value)
    }

    private fun readPingTimeout(): String =
        DelayTimeout.seconds(readString(AppConfig.PREF_REAL_PING_TIMEOUT, "0").toLongOrNull() ?: 0L).toString()

    fun updateRealPingTimeout(value: String): Boolean {
        val seconds = value.trim().ifEmpty { "0" }.toIntOrNull() ?: return false
        if (seconds !in 0..60) return false
        val effective = DelayTimeout.seconds(seconds.toLong()).toString()
        if (realPingTimeout == effective) return true
        persistString(AppConfig.PREF_REAL_PING_TIMEOUT, seconds.toString())
        realPingTimeout = effective
        return true
    }

    fun updateRealPingConcurrency(value: String) {
        if (realPingConcurrency == value) return
        realPingConcurrency = value
        persistString(AppConfig.PREF_REAL_PING_CONCURRENCY, value)
    }

    fun updateIpApiUrl(value: String) {
        if (ipApiUrl == value) return
        ipApiUrl = value
        persistString(AppConfig.PREF_IP_API_URL, value)
    }

    fun updateRemoteDns(value: String) {
        if (remoteDns == value) return
        remoteDns = value
        persistString(AppConfig.PREF_REMOTE_DNS, value)
    }

    fun updateDomesticDns(value: String) {
        if (domesticDns == value) return
        domesticDns = value
        persistString(AppConfig.PREF_DOMESTIC_DNS, value)
    }

    fun updateVpnDns(value: String) {
        if (vpnDns == value) return
        vpnDns = value
        persistString(AppConfig.PREF_VPN_DNS, value)
    }

    fun updateDnsHosts(value: String) {
        if (dnsHosts == value) return
        dnsHosts = value
        persistString(AppConfig.PREF_DNS_HOSTS, value)
    }

    fun updateLocalDns(value: Boolean) {
        if (localDns == value) return
        localDns = value
        persistBool(AppConfig.PREF_LOCAL_DNS_ENABLED, value)
    }

    fun updateFakeDns(value: Boolean) {
        if (fakeDns == value) return
        fakeDns = value
        persistBool(AppConfig.PREF_FAKE_DNS_ENABLED, value)
    }

    fun updateDnsParallelQuery(value: Boolean) {
        if (dnsParallelQuery == value) return
        dnsParallelQuery = value
        persistBool(AppConfig.PREF_DNS_PARALLEL_QUERY, value)
    }

    fun updateDnsServeStale(value: Boolean) {
        if (dnsServeStale == value) return
        dnsServeStale = value
        persistBool(AppConfig.PREF_DNS_SERVE_STALE, value)
    }

    fun updateValidateRegion(value: Boolean) {
        if (validateRegion == value) return
        validateRegion = value
        persistBool(AppConfig.PREF_DNS_VALIDATE_REGION, value)
    }

    fun updateOutboundResolveMethod(value: String) {
        if (outboundResolveMethod == value) return
        outboundResolveMethod = value
        persistString(AppConfig.PREF_OUTBOUND_DOMAIN_RESOLVE_METHOD, value)
    }

    fun updateEnableLocalProxy(value: Boolean) {
        if (deps.localProxyForced) return
        if (enableLocalProxy == value) return
        enableLocalProxy = value
        persistBool(AppConfig.PREF_ENABLE_LOCAL_PROXY, value)
        if (!value && appendHttpProxy) {
            appendHttpProxy = false
            persistBool(AppConfig.PREF_APPEND_HTTP_PROXY, false)
        }
    }

    fun updateSocksPort(value: String) {
        if (socksPort == value) return
        socksPort = value
        persistString(AppConfig.PREF_SOCKS_PORT, value)
    }

    fun updateDynamicSocksPort(value: Boolean) {
        if (dynamicSocksPort == value) return
        dynamicSocksPort = value
        persistBool(AppConfig.PREF_DYNAMIC_SOCKS_PORT, value)
    }

    internal suspend fun updateCredentials(next: LocalProxyCredentials): Boolean {
        if (socksUsername == next.username && socksPassword == next.password) return true
        val saved = withContext(Dispatchers.IO) {
            LocalProxyCredentials.update(next).also {
                if (it) SettingsChangeManager.notifySettingChanged(AppConfig.PREF_SOCKS_PASSWORD)
            }
        }
        if (saved) {
            socksUsername = next.username
            socksPassword = next.password
        }
        return saved
    }

    fun updateSocksEnableUdp(value: Boolean) {
        if (socksEnableUdp == value) return
        socksEnableUdp = value
        persistBool(AppConfig.PREF_SOCKS_ENABLE_UDP, value)
    }

    fun updateProxySharing(value: Boolean) {
        if (proxySharing == value) return
        proxySharing = value
        persistBool(AppConfig.PREF_PROXY_SHARING, value)
    }

    fun updateAppendHttpProxy(value: Boolean) {
        if (appendHttpProxy == value || value && !deps.httpProxyAvailable) return
        appendHttpProxy = value
        persistBool(AppConfig.PREF_APPEND_HTTP_PROXY, value)
    }

    fun updateFragment(value: Boolean) {
        if (fragment == value) return
        fragment = value
        persistBool(AppConfig.PREF_FRAGMENT_ENABLED, value)
    }

    fun updateFragmentPackets(value: String) {
        if (fragmentPackets == value) return
        fragmentPackets = value
        persistString(AppConfig.PREF_FRAGMENT_PACKETS, value)
    }

    fun updateFragmentLength(value: String) {
        if (fragmentLength == value) return
        fragmentLength = value
        persistString(AppConfig.PREF_FRAGMENT_LENGTH, value)
    }

    fun updateFragmentInterval(value: String) {
        if (fragmentInterval == value) return
        fragmentInterval = value
        persistString(AppConfig.PREF_FRAGMENT_INTERVAL, value)
    }

    fun updateFragmentMaxSplit(value: String) {
        if (fragmentMaxSplit == value) return
        fragmentMaxSplit = value
        persistString(AppConfig.PREF_FRAGMENT_MAXSPLIT, value)
    }

    fun updateSniffingEnabled(value: Boolean) {
        if (sniffingEnabled == value) return
        sniffingEnabled = value
        persistBool(AppConfig.PREF_SNIFFING_ENABLED, value)
    }

    fun updateRouteOnlyEnabled(value: Boolean) {
        if (routeOnlyEnabled == value) return
        routeOnlyEnabled = value
        persistBool(AppConfig.PREF_ROUTE_ONLY_ENABLED, value)
    }

    fun updateCoreLogLevel(value: String) {
        if (coreLogLevel == value) return
        coreLogLevel = value
        persistString(AppConfig.PREF_LOGLEVEL, value)
    }

    fun updateHysteriaPortHoppingInterval(value: String) {
        if (hysteriaPortHoppingInterval == value) return
        hysteriaPortHoppingInterval = value
        persistString(AppConfig.PREF_HYSTERIA_PORT_HOPPING_INTERVAL, value)
    }

    fun updateVpnMtu(value: String) {
        if (vpnMtu == value) return
        vpnMtu = value
        persistString(AppConfig.PREF_VPN_MTU, value)
    }

    fun updateVpnInterfaceAddress(value: String) {
        if (vpnInterfaceAddress == value) return
        vpnInterfaceAddress = value
        persistString(AppConfig.PREF_VPN_INTERFACE_ADDRESS_CONFIG_INDEX, value)
    }

    fun updateUseHevTun(value: Boolean) {
        if (useHevTun == value) return
        useHevTun = value
        persistBool(AppConfig.PREF_USE_HEV_TUNNEL, value)
        if (value && !enableLocalProxy) {
            enableLocalProxy = true
            persistBool(AppConfig.PREF_ENABLE_LOCAL_PROXY, true)
        }
    }

    fun updateHevTunLogLevel(value: String) {
        if (hevTunLogLevel == value) return
        hevTunLogLevel = value
        persistString(AppConfig.PREF_HEV_TUNNEL_LOGLEVEL, value)
    }

    fun updateHevTunRwTimeout(value: String) {
        if (hevTunRwTimeout == value) return
        hevTunRwTimeout = value
        persistString(AppConfig.PREF_HEV_TUNNEL_RW_TIMEOUT, value)
    }

    fun updateObservatoryLeastPingInterval(raw: String): Boolean {
        val valid = parseObservatoryDuration(raw) ?: return false
        if (observatoryLeastPingInterval != valid) {
            observatoryLeastPingInterval = valid
            persistString(AppConfig.PREF_OBSERVATORY_LEAST_PING_INTERVAL, valid)
        }
        return true
    }

    fun updateObservatoryLeastLoadInterval(raw: String): Boolean {
        val valid = parseObservatoryDuration(raw) ?: return false
        if (observatoryLeastLoadInterval != valid) {
            observatoryLeastLoadInterval = valid
            persistString(AppConfig.PREF_OBSERVATORY_LEAST_LOAD_INTERVAL, valid)
        }
        return true
    }

    fun updateObservatoryLeastLoadMethod(value: String) {
        if (observatoryLeastLoadMethod == value) return
        observatoryLeastLoadMethod = value
        persistString(AppConfig.PREF_OBSERVATORY_LEAST_LOAD_METHOD, value)
    }

    fun updateObservatoryLeastLoadSampling(raw: String): Boolean {
        val valid = parseObservatorySampling(raw) ?: return false
        if (observatoryLeastLoadSampling != valid) {
            observatoryLeastLoadSampling = valid
            persistString(AppConfig.PREF_OBSERVATORY_LEAST_LOAD_SAMPLING, valid)
        }
        return true
    }

    fun updateObservatoryLeastLoadTimeout(raw: String): Boolean {
        val valid = parseObservatoryDuration(raw) ?: return false
        if (observatoryLeastLoadTimeout != valid) {
            observatoryLeastLoadTimeout = valid
            persistString(AppConfig.PREF_OBSERVATORY_LEAST_LOAD_TIMEOUT, valid)
        }
        return true
    }

    private fun parseObservatoryDuration(raw: String): String? {
        val trimmed = raw.trim()
        return trimmed.takeIf { AppConfig.OBSERVATORY_DURATION_PATTERN.matches(it) }
    }

    private fun parseObservatorySampling(raw: String): String? =
        raw.trim().toIntOrNull()?.takeIf { it > 0 }?.toString()

    fun updateEnableRootMode(newValue: Boolean) {
        if (newValue && !RootManager.cachedRoot()) {
            viewModel.checkAndRequestRoot {
                if (!enableRootMode) {
                    enableRootMode = true
                    persistBool(AppConfig.PREF_ROOT_MODE_ENABLE, true)
                }
            }
        } else if (enableRootMode != newValue) {
            enableRootMode = newValue
            persistBool(AppConfig.PREF_ROOT_MODE_ENABLE, newValue)
        }
    }

    fun updateLanSharing(newValue: Boolean) {
        if (newValue && !RootManager.cachedRoot()) {
            viewModel.checkAndRequestRoot {
                if (!lanSharing) {
                    lanSharing = true
                    persistBool(AppConfig.PREF_ROOT_LAN_SHARING, true)
                }
            }
        } else if (lanSharing != newValue) {
            lanSharing = newValue
            persistBool(AppConfig.PREF_ROOT_LAN_SHARING, newValue)
        }
    }

    private fun readString(key: String, default: String): String =
        MmkvManager.decodeSettingsString(key, default) ?: default

    private fun readBool(key: String, default: Boolean): Boolean =
        MmkvManager.decodeSettingsBool(key, default)

    private fun persistString(key: String, value: String) {
        MmkvManager.encodeSettings(key, value)
        SettingsChangeManager.notifySettingChanged(key)
    }

    private fun persistBool(key: String, value: Boolean) {
        MmkvManager.encodeSettings(key, value)
        SettingsChangeManager.notifySettingChanged(key)
    }
}
