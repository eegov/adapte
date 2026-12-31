package com.v2ray.ang.core

import com.google.gson.JsonParser
import com.v2ray.ang.AppConfig
import com.v2ray.ang.util.LogUtil

internal object SubscriptionListener {
    class Session(
        private val running: Boolean,
        private val active: Boolean,
        private val registered: Boolean,
        private val vpn: Boolean,
        private val vpnContent: String?,
        private val proxyPort: Int?,
    ) {
        fun route(): Int? = when {
            !running && !active -> if (idle()) 0 else null
            !running || !active -> null
            vpn -> vpnContent?.let(::port)
            vpnContent != null -> null
            else -> proxyPort?.takeIf { it in 1..65535 }
        }

        private fun idle() = !registered && !vpn && vpnContent == null && proxyPort == null
    }

    // Use the running listener, not a pending port edit or a port occupied by another application.
    fun port(content: String): Int? = try {
        val inbounds = JsonParser.parseString(content).asJsonObject.getAsJsonArray("inbounds")
        val listener = inbounds.map { it.asJsonObject }.singleOrNull {
            it.get("protocol")?.asString == "socks" && it.get("tag")?.asString == "socks" &&
                it.get("listen")?.asString in listOf(null, "0.0.0.0", "::", AppConfig.LOOPBACK)
        }
        listener?.get("port")?.asString?.toIntOrNull()?.takeIf { it in 1..65535 }
    } catch (e: RuntimeException) {
        LogUtil.w(AppConfig.TAG, "Subscription listener unavailable: ${e.javaClass.simpleName}")
        null
    }
}
