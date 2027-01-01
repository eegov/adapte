package com.v2ray.ang.handler

import com.v2ray.ang.AppConfig
import java.util.UUID

internal class LocalProxyCredentials(val username: String, val password: String) {
    override fun toString() = "LocalProxyCredentials(redacted)"

    companion object {
        private const val USER = AppConfig.PREF_SOCKS_USERNAME
        private const val PASSWORD = AppConfig.PREF_SOCKS_PASSWORD
        private const val INITIALIZING = "adapte_initializing_proxy"

        private val existingSettings = listOf(
            AppConfig.PREF_MODE, AppConfig.PREF_SOCKS_PORT, USER, PASSWORD,
            AppConfig.PREF_ENABLE_LOCAL_PROXY, AppConfig.PREF_PROXY_SHARING,
            AppConfig.PREF_SOCKS_ENABLE_UDP, AppConfig.PREF_DYNAMIC_SOCKS_PORT,
            AppConfig.PREF_APPEND_HTTP_PROXY, AppConfig.PREF_ROOT_LAN_SHARING,
        )

        // All previous releases initialized the mode and port, even for an anonymous proxy.
        // An interrupted first launch must finish initialization before another process starts Xray.
        fun initialize() = MmkvManager.withSettingsLock {
            if (!MmkvManager.hasSetting(INITIALIZING)) {
                if (existingSettings.any(MmkvManager::hasSetting)) return@withSettingsLock
                check(MmkvManager.encodeSettings(INITIALIZING, "1")) { "Cannot initialize local proxy" }
            }
            check(save(generate())) { "Cannot save local proxy credentials" }
            MmkvManager.removeSetting(INITIALIZING)
        }

        fun current(): LocalProxyCredentials? = MmkvManager.withSettingsLock {
            val user = SettingsManager.getSocksUsername() ?: return@withSettingsLock null
            val pass = SettingsManager.getSocksPassword() ?: return@withSettingsLock null
            LocalProxyCredentials(user, pass)
        }

        fun generate() = LocalProxyCredentials(
            UUID.randomUUID().toString().take(8),
            UUID.randomUUID().toString().replace("-", ""),
        )

        fun update(next: LocalProxyCredentials): Boolean = MmkvManager.withSettingsLock {
            require(next.username.isBlank() == next.password.isBlank())
            save(next)
        }

        private fun save(next: LocalProxyCredentials): Boolean {
            val previousUser = MmkvManager.decodeSettingsString(USER)
            if (!MmkvManager.encodeSettings(USER, next.username)) return false
            var complete = false
            try {
                complete = MmkvManager.encodeSettings(PASSWORD, next.password)
                return complete
            } finally {
                if (!complete) {
                    if (previousUser == null) MmkvManager.removeSetting(USER)
                    else check(MmkvManager.encodeSettings(USER, previousUser)) { "Cannot restore proxy username" }
                }
            }
        }
    }
}
