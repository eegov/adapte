package com.v2ray.ang.service

import android.os.Build
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.v2ray.ang.AppConfig
import com.v2ray.ang.BuildConfig
import com.v2ray.ang.core.CoreServiceManager.RunningVpn
import com.v2ray.ang.handler.LocalProxyCredentials
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.root.RootManager
import com.v2ray.ang.root.RootProxyManager

/** Effective inputs to Android's Builder and both long-lived SOCKS clients. */
internal data class VpnTunnel(
    val mtu: Int,
    val ipv4: String,
    val ipv6: String?,
    val bypassLan: Boolean,
    val dns: List<String>,
    val bypassApps: Boolean,
    val apps: Set<String>,
    val httpPort: Int?,
    val socks: Socks?,
    val hev: Hev?,
    val sharingDns: String?,
) {
    data class Socks(val port: Int, val credentials: Pair<String, String>?) {
        override fun toString() = "Socks(redacted)"
    }

    data class Hev(val tcpSeconds: Int, val udpSeconds: Int, val logLevel: String?) {
        companion object {
            fun parse(timeouts: String, logLevel: String?): Hev {
                val parts = timeouts.split(",").map { it.trim() }.filter { it.isNotEmpty() }
                return Hev(parts.getOrNull(0)?.toIntOrNull() ?: 300, parts.getOrNull(1)?.toIntOrNull() ?: 60, logLevel)
            }
        }
    }

    fun coreFd(fd: Int) = if (hev == null) fd else 0

    // Check the generated inbounds, since settings may have changed since the core was built.
    fun coreMismatch(content: String): String? = try {
        val inbounds = JsonParser.parseString(content).asJsonObject.getAsJsonArray("inbounds")
        coreMismatch(inbounds.map { it.asJsonObject })
    } catch (e: RuntimeException) {
        "invalid inbounds type=${e.javaClass.simpleName}"
    }

    private fun coreMismatch(inbounds: List<JsonObject>): String? {
        val usesTun = inbounds.any { it.get("protocol")?.asString == "tun" }
        if (usesTun != (hev == null)) return "TUN ownership changed"
        val port = socks?.port ?: httpPort ?: return null
        val listeners = inbounds.filter { it.get("protocol")?.asString == "socks" }
        if (listeners.isEmpty()) return "SOCKS listener disabled"
        val listener = listeners.firstOrNull { it.get("port")?.asString?.toIntOrNull() == port }
            ?: return "SOCKS port changed"
        val settings = listener.getAsJsonObject("settings")
        val authenticated = settings?.get("auth")?.asString == "password"
        if (socks == null) return if (authenticated) "HTTP proxy requires authentication" else null
        val credentials = socks.credentials
        val matches = if (credentials == null) !authenticated else authenticated &&
            settings.getAsJsonArray("accounts")?.any {
                it.asJsonObject.get("user")?.asString == credentials.first &&
                    it.asJsonObject.get("pass")?.asString == credentials.second
            } == true
        return if (matches) null else "SOCKS credentials changed"
    }

    fun forHandover(
        previous: RunningVpn,
        selected: String?,
        capture: (String) -> VpnTunnel?,
        prepare: (String) -> RunningVpn?,
    ): RunningVpn {
        if (selected == null || capture(selected) != this) return previous
        return prepare(selected)?.takeIf { coreMismatch(it.content) == null } ?: previous
    }

    companion object {
        // Android ProxyInfo cannot supply credentials. Never remove authentication to enable it.
        internal fun allowHttpProxy(requested: Boolean, listener: Boolean, authenticated: Boolean) =
            requested && listener && !authenticated

        fun capture(guid: String?): VpnTunnel {
            val addresses = SettingsManager.getCurrentVpnInterfaceAddressConfig()
            val ipv6 = MmkvManager.decodeSettingsBool(AppConfig.PREF_IPV6_ENABLED)
            val selected = if (MmkvManager.decodeSettingsBool(AppConfig.PREF_PER_APP_PROXY)) {
                MmkvManager.decodeSettingsStringSet(AppConfig.PREF_PER_APP_PROXY_SET).orEmpty()
            } else emptySet()
            val bypass = selected.isEmpty() || MmkvManager.decodeSettingsBool(AppConfig.PREF_BYPASS_APPS)
            val self = BuildConfig.APPLICATION_ID
            val hev = if (SettingsManager.isUsingHevTun()) {
                Hev.parse(
                    MmkvManager.decodeSettingsString(AppConfig.PREF_HEV_TUNNEL_RW_TIMEOUT) ?: AppConfig.HEVTUN_RW_TIMEOUT,
                    MmkvManager.decodeSettingsString(AppConfig.PREF_HEV_TUNNEL_LOGLEVEL, AppConfig.DEFAULT_HEV_TUNNEL_LOGLEVEL),
                )
            } else null
            val sharing = MmkvManager.decodeSettingsBool(AppConfig.PREF_ROOT_LAN_SHARING) && RootManager.cachedRoot()
            val credentials = LocalProxyCredentials.current()
            val socks = if (hev != null || sharing) {
                Socks(SettingsManager.getSocksPort(), credentials?.let { it.username to it.password })
            } else null
            val httpProxy = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && allowHttpProxy(
                MmkvManager.decodeSettingsBool(AppConfig.PREF_APPEND_HTTP_PROXY),
                SettingsManager.needsLocalProxy(hev = hev != null),
                credentials != null,
            )
            return VpnTunnel(
                mtu = SettingsManager.getVpnMtu(),
                ipv4 = addresses.ipv4Client,
                ipv6 = addresses.ipv6Client.takeIf { ipv6 },
                bypassLan = SettingsManager.routingRulesetsBypassLan(guid),
                dns = SettingsManager.getVpnDnsServers(ipv6),
                bypassApps = bypass,
                apps = if (bypass) selected + self else selected - self,
                httpPort = if (httpProxy) SettingsManager.getHttpPort() else null,
                socks = socks,
                hev = hev,
                sharingDns = if (sharing) RootProxyManager.clientSharingDns() else null,
            )
        }
    }
}
