package com.v2ray.ang.ui.mobile.settings

import com.v2ray.ang.AppConfig

/** Navigation destinations inside the new Adapté settings screen. */
enum class SettingsPageId {
    Root,
    Connection,
    Appearance,
    ServerCheck,
    Expert,
    Dns,
    LocalProxy,
    Fragment,
    Core,
    Tunnel,
    Observatory,
    RootMode,
}

/** App color source choice backed by [AppConfig.PREF_DYNAMIC_COLOR]. */
enum class AppColorChoice(val dynamicColorEnabled: Boolean) {
    Flag(false),
    Wallpaper(true);

    companion object {
        fun fromDynamicColor(enabled: Boolean): AppColorChoice =
            if (enabled) Wallpaper else Flag
    }
}

/** Pure dependency rules matching the legacy SettingsActivity behavior. */
data class SettingsDependencies(
    val mode: String,
    val localDns: Boolean,
    val useHevTun: Boolean,
    val enableLocalProxy: Boolean,
    val dynamicSocksPort: Boolean,
    val fragment: Boolean,
    val root: Boolean = false,
    val sharing: Boolean = false,
    val authenticated: Boolean = false,
) {
    val isVpn: Boolean get() = mode == AppConfig.VPN
    val hevTunEnabled: Boolean get() = isVpn && useHevTun
    val localProxyForced: Boolean get() = hevTunEnabled || root || sharing
    val effectiveLocalProxy: Boolean get() = enableLocalProxy || localProxyForced
    val httpProxyAvailable: Boolean get() = effectiveLocalProxy && !authenticated
    val localDnsEnabled: Boolean get() = isVpn
    val fakeDnsEnabled: Boolean get() = isVpn && localDns
    val vpnDnsEnabled: Boolean get() = isVpn && !localDns
    val socksPortEnabled: Boolean get() = effectiveLocalProxy && !dynamicSocksPort
    val fragmentChildrenEnabled: Boolean get() = fragment
}

/**
 * Every preference key from SettingsActivity covered by the new Adapté settings screens.
 * Verified against SettingsActivity.kt by SettingsKeyParityTest so upstream additions fail CI.
 */
val ADAPTE_SETTINGS_COVERED_KEYS: Set<String> = setOf(
    // Appearance
    AppConfig.PREF_UI_MODE_NIGHT,
    AppConfig.PREF_DYNAMIC_COLOR,
    AppConfig.PREF_DOUBLE_COLUMN_DISPLAY,
    AppConfig.PREF_GROUP_ALL_DISPLAY,
    AppConfig.PREF_LANGUAGE,
    AppConfig.PREF_SPEED_ENABLED,
    AppConfig.PREF_CONFIRM_REMOVE,
    // Connection
    AppConfig.PREF_IS_BOOTED,
    AppConfig.PREF_VPN_BYPASS_LAN,
    AppConfig.PREF_IPV6_ENABLED,
    AppConfig.PREF_PREFER_IPV6,
    AppConfig.PREF_MODE,
    // Server check
    AppConfig.PREF_AUTO_SORT_AFTER_TEST,
    AppConfig.PREF_AUTO_REMOVE_INVALID_AFTER_TEST,
    AppConfig.PREF_DELAY_TEST_URL,
    AppConfig.PREF_REAL_PING_TIMEOUT,
    AppConfig.PREF_REAL_PING_CONCURRENCY,
    AppConfig.PREF_IP_API_URL,
    // DNS
    AppConfig.PREF_REMOTE_DNS,
    AppConfig.PREF_DOMESTIC_DNS,
    AppConfig.PREF_VPN_DNS,
    AppConfig.PREF_DNS_HOSTS,
    AppConfig.PREF_LOCAL_DNS_ENABLED,
    AppConfig.PREF_FAKE_DNS_ENABLED,
    AppConfig.PREF_DNS_PARALLEL_QUERY,
    AppConfig.PREF_DNS_SERVE_STALE,
    AppConfig.PREF_DNS_VALIDATE_REGION,
    AppConfig.PREF_OUTBOUND_DOMAIN_RESOLVE_METHOD,
    // Local proxy
    AppConfig.PREF_ENABLE_LOCAL_PROXY,
    AppConfig.PREF_SOCKS_PORT,
    AppConfig.PREF_DYNAMIC_SOCKS_PORT,
    AppConfig.PREF_SOCKS_USERNAME,
    AppConfig.PREF_SOCKS_PASSWORD,
    AppConfig.PREF_SOCKS_ENABLE_UDP,
    AppConfig.PREF_PROXY_SHARING,
    AppConfig.PREF_APPEND_HTTP_PROXY,
    // Fragment
    AppConfig.PREF_FRAGMENT_ENABLED,
    AppConfig.PREF_FRAGMENT_PACKETS,
    AppConfig.PREF_FRAGMENT_LENGTH,
    AppConfig.PREF_FRAGMENT_INTERVAL,
    AppConfig.PREF_FRAGMENT_MAXSPLIT,
    // Core
    AppConfig.PREF_SNIFFING_ENABLED,
    AppConfig.PREF_ROUTE_ONLY_ENABLED,
    AppConfig.PREF_LOGLEVEL,
    AppConfig.PREF_HYSTERIA_PORT_HOPPING_INTERVAL,
    // Tunnel
    AppConfig.PREF_VPN_MTU,
    AppConfig.PREF_VPN_INTERFACE_ADDRESS_CONFIG_INDEX,
    AppConfig.PREF_USE_HEV_TUNNEL,
    AppConfig.PREF_HEV_TUNNEL_LOGLEVEL,
    AppConfig.PREF_HEV_TUNNEL_RW_TIMEOUT,
    // Observatory
    AppConfig.PREF_OBSERVATORY_LEAST_PING_INTERVAL,
    AppConfig.PREF_OBSERVATORY_LEAST_LOAD_INTERVAL,
    AppConfig.PREF_OBSERVATORY_LEAST_LOAD_METHOD,
    AppConfig.PREF_OBSERVATORY_LEAST_LOAD_SAMPLING,
    AppConfig.PREF_OBSERVATORY_LEAST_LOAD_TIMEOUT,
    // Root
    AppConfig.PREF_ROOT_MODE_ENABLE,
    AppConfig.PREF_ROOT_LAN_SHARING,
)

/** Searchable metadata for a row inside the settings tree. */
data class SettingsSearchEntry(
    val id: String,
    val title: String,
    val subtitle: String? = null,
    val sectionTitle: String = "",
    val keywords: String = "",
)

/** Filters entries by case-insensitive substring across title, subtitle, section title, and keywords. */
fun filterSettingsEntries(
    entries: List<SettingsSearchEntry>,
    query: String,
): List<SettingsSearchEntry> {
    val needle = query.trim().lowercase()
    if (needle.isEmpty()) return emptyList()
    return entries.filter { entry ->
        entry.title.lowercase().contains(needle) ||
            (entry.subtitle?.lowercase()?.contains(needle) == true) ||
            entry.sectionTitle.lowercase().contains(needle) ||
            entry.keywords.lowercase().contains(needle)
    }
}

fun formatRootSubscriptionsSummary(names: List<String>, emptyText: String): String {
    val visible = names.map { it.trim() }.filter { it.isNotEmpty() }
    return if (visible.isEmpty()) emptyText else visible.joinToString(", ")
}

fun formatRootAutoSummary(
    groupNames: List<String>,
    paused: Boolean,
    enabledFormat: (String) -> String,
    pausedFormat: (String) -> String,
    joinSeparator: String,
    offText: String,
): String {
    val visible = groupNames.map { it.trim() }.filter { it.isNotEmpty() }
    if (visible.isEmpty()) return offText
    val joined = visible.joinToString(joinSeparator)
    return if (paused) pausedFormat(joined) else enabledFormat(joined)
}

fun formatRootAppsSummary(
    perAppEnabled: Boolean,
    bypassApps: Boolean,
    allText: String,
    selectedOnlyText: String,
    exceptSelectedText: String,
): String = when {
    !perAppEnabled -> allText
    bypassApps -> exceptSelectedText
    else -> selectedOnlyText
}

fun formatPasswordDisplay(password: String, emptyLabel: String): String =
    if (password.isEmpty()) emptyLabel else "••••••••"

fun formatOptionalValue(value: String, emptyLabel: String): String =
    value.ifBlank { emptyLabel }
