package com.v2ray.ang.core

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.v2ray.ang.AppConfig
import com.v2ray.ang.util.HttpUtil
import com.v2ray.ang.util.JsonUtil
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CancellationException
import kotlin.random.Random
import okhttp3.OkHttpClient

/** Credentials belong to one running core. Only the JSON passed to startLoop contains the listener. */
internal class ActiveProbe private constructor(private val port: Int) {
    private val username = UUID.randomUUID().toString()
    private val password = UUID.randomUUID().toString()

    fun client(timeoutSeconds: Int, followRedirects: Boolean = false): OkHttpClient {
        val client = HttpUtil.buildOkHttpClient(timeoutSeconds * 1000, port, username, password, false)
        return client.newBuilder()
            .followRedirects(followRedirects)
            .followSslRedirects(false)
            .proxyAuthenticator { route, response ->
                // A 407 from the HTTPS origin must never receive the loopback credentials.
                if (response.request.method == "CONNECT") client.proxyAuthenticator.authenticate(route, response) else null
            }
            .build()
    }

    private fun inbound() = JsonObject().apply {
        addProperty("tag", TAG)
        addProperty("listen", AppConfig.LOOPBACK)
        addProperty("port", port)
        addProperty("protocol", "http")
        val account = JsonObject().apply {
            addProperty("user", username)
            addProperty("pass", password)
        }
        add("settings", JsonObject().apply { add("accounts", JsonArray().apply { add(account) }) })
    }

    companion object {
        private const val TAG = "auto-tier-probe"
        private const val MAX_BIND_ATTEMPTS = 3

        // Explicit allowlist of genuine proxy outbounds so direct/block/freedom/dns/loopback and unknown
        // protocols can never be used for exit-country lookups.
        private val ALLOWED_EXIT_PROTOCOLS = setOf(
            "vless",
            "vmess",
            "trojan",
            "shadowsocks",
            "socks",
            "http",
            "wireguard",
            "hysteria",
            "hysteria2",
            "masque",
            "tuic",
        )

        /**
         * Starts the core with the auto-tier probe listener attached. Behavior for auto-tiers is kept
         * strictly unchanged: bind conflicts retry up to [MAX_BIND_ATTEMPTS] times and failures are
         * redacted so ephemeral probe credentials cannot leak.
         */
        fun start(
            content: String,
            previous: ActiveProbe?,
            onConflict: (Exception) -> Unit,
            startLoop: (String) -> Unit
        ): ActiveProbe? {
            val runtime = JsonParser.parseString(content).asJsonObject
            if (runtime.getAsJsonArray("outbounds").none { it.asJsonObject.get("tag")?.asString == AppConfig.TAG_PROXY }) {
                startLoop(content)
                return null
            }
            val inbounds = runtime.getAsJsonArray("inbounds")
            val excluded = inbounds.mapNotNullTo(mutableSetOf()) { it.asJsonObject.get("port")?.asInt }
            previous?.let { excluded.add(it.port) }
            val rules = runtime.getAsJsonObject("routing").getAsJsonArray("rules")
            rules.asList().add(0, JsonObject().apply {
                addProperty("type", "field")
                add("inboundTag", JsonArray().apply { add(TAG) })
                addProperty("outboundTag", AppConfig.TAG_PROXY)
            })

            // Let Xray reserve the port atomically. A separate free-port check races the actual bind.
            var attempts = 0
            while (true) {
                var port: Int
                do {
                    port = Random.nextInt(49152, 65536)
                } while (!excluded.add(port))
                val probe = ActiveProbe(port)
                inbounds.add(probe.inbound())
                attempts++
                try {
                    startLoop(JsonUtil.toJson(runtime))
                    return probe
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    val conflict = e.message?.contains("failed to listen TCP on $port") == true
                    val operation = if (conflict) "probe bind" else "start"
                    val failure = IllegalStateException("VPN core $operation failed (${e.javaClass.simpleName})")
                    if (!conflict || attempts >= MAX_BIND_ATTEMPTS) throw failure
                    onConflict(failure)
                    inbounds.remove(inbounds.size() - 1)
                }
            }
        }

        /**
         * Returns true only when [content] unambiguously routes `inboundTag = auto-tier-probe` to a
         * single allowed proxy outbound whose target DNS is not resolved outside the tunnel.
         *
         * Xray decodes JSON keys case-insensitively, so every inspected key is matched without regard
         * to case and duplicate case-insensitive keys are rejected.
         */
        internal fun isSafeForExitCountry(content: String): Boolean = parseSafeExitRuntime(content) != null

        /**
         * Starts the core with an optional exit-country probe when [content] passes [isSafeForExitCountry].
         * If the config is unsafe, port selection fails, bind conflicts exhaust retries, or startup fails
         * with the probe attached, falls back to launching the unmodified [content] so optional probing
         * never blocks startup and never hides the original Xray error message.
         */
        fun startOptional(
            content: String,
            previous: ActiveProbe?,
            onConflict: (Exception) -> Unit,
            onFallback: (String) -> Unit = {},
            mode: String = "VPN",
            startLoop: (String) -> Unit
        ): ActiveProbe? {
            val parsed = parseSafeExitRuntime(content)
            if (parsed == null) {
                startLoop(content)
                return null
            }
            val (runtime, inbounds, rules, excludedRanges) = parsed
            val excluded = mutableSetOf<Int>()
            previous?.let { excluded.add(it.port) }
            rules.asList().add(0, JsonObject().apply {
                addProperty("type", "field")
                add("inboundTag", JsonArray().apply { add(TAG) })
                addProperty("outboundTag", AppConfig.TAG_PROXY)
            })

            var attempts = 0
            while (true) {
                val port = pickFreePort(excluded, excludedRanges)
                if (port == null) {
                    startLoop(content)
                    return null
                }
                val probe = ActiveProbe(port)
                inbounds.add(probe.inbound())
                attempts++
                try {
                    startLoop(JsonUtil.toJson(runtime))
                    return probe
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    val conflict = e.message?.contains("failed to listen TCP on $port") == true
                    if (conflict) {
                        val failure = IllegalStateException("$mode core probe bind failed (${e.javaClass.simpleName})")
                        onConflict(failure)
                        if (attempts < MAX_BIND_ATTEMPTS) {
                            inbounds.remove(inbounds.size() - 1)
                            continue
                        }
                    }
                    // Fall back to the clean config without the optional probe: either it succeeds
                    // cleanly or it surfaces the exact original Xray error without probe secrets.
                    startLoop(content)
                    if (!conflict) onFallback(e.javaClass.simpleName)
                    return null
                }
            }
        }

        private data class SafeExitRuntime(
            val runtime: JsonObject,
            val inbounds: JsonArray,
            val rules: JsonArray,
            val excludedRanges: List<IntRange>,
        )

        private fun parseSafeExitRuntime(content: String): SafeExitRuntime? {
            val runtime = runCatching { JsonParser.parseString(content) }
                .getOrNull()?.takeIf { it.isJsonObject }?.asJsonObject ?: return null

            val outboundsEntry = runtime.singleEntryIgnoreCase("outbounds") ?: return null
            val outbounds = outboundsEntry.value.takeIf { it.isJsonArray }?.asJsonArray ?: return null

            // Mutating inbounds or routing.rules is only safe when the canonical lowercase keys are used unambiguously.
            val inboundsEntry = runtime.singleEntryIgnoreCase("inbounds") ?: return null
            if (inboundsEntry.key != "inbounds") return null
            val inbounds = inboundsEntry.value.takeIf { it.isJsonArray }?.asJsonArray ?: return null

            val routingEntry = runtime.singleEntryIgnoreCase("routing") ?: return null
            if (routingEntry.key != "routing") return null
            val routing = routingEntry.value.takeIf { it.isJsonObject }?.asJsonObject ?: return null

            val rulesEntry = routing.singleEntryIgnoreCase("rules") ?: return null
            if (rulesEntry.key != "rules") return null
            val rules = rulesEntry.value.takeIf { it.isJsonArray }?.asJsonArray ?: return null

            if (!hasSafeProxyOutbound(outbounds)) return null
            if (hasProbeTagCollision(inbounds)) return null
            val excludedRanges = parseExcludedPorts(inbounds) ?: return null

            return SafeExitRuntime(runtime, inbounds, rules, excludedRanges)
        }

        private fun hasSafeProxyOutbound(outbounds: JsonArray): Boolean {
            var proxyOutbound: JsonObject? = null
            for (elem in outbounds) {
                val obj = elem.takeIf { it.isJsonObject }?.asJsonObject ?: return false
                val tagEntries = obj.entriesIgnoreCase("tag")
                if (tagEntries.size > 1) return false
                val tagValue = tagEntries.singleOrNull()?.value
                if (tagValue != null && !tagValue.isJsonNull) {
                    if (!tagValue.isJsonPrimitive || !tagValue.asJsonPrimitive.isString) return false
                    if (tagValue.asString == AppConfig.TAG_PROXY) {
                        if (proxyOutbound != null) return false
                        proxyOutbound = obj
                    }
                }
            }
            val proxy = proxyOutbound ?: return false

            val protocolEntry = proxy.singleEntryIgnoreCase("protocol") ?: return false
            val protocolValue = protocolEntry.value
            if (!protocolValue.isJsonPrimitive || !protocolValue.asJsonPrimitive.isString) return false
            val protocol = protocolValue.asString.trim().lowercase(Locale.ROOT)
            if (protocol !in ALLOWED_EXIT_PROTOCOLS) return false

            if (!hasSafeStrategy(proxy, "targetStrategy")) return false
            val settingsEntries = proxy.entriesIgnoreCase("settings")
            if (settingsEntries.size > 1) return false
            val settingsObj = settingsEntries.singleOrNull()?.value?.takeIf { it.isJsonObject }?.asJsonObject
            if (settingsObj != null && !hasSafeStrategy(settingsObj, "domainStrategy")) return false

            return true
        }

        /** Rejects any strategy other than absent, null, empty, or "AsIs" (key matched case-insensitively). */
        private fun hasSafeStrategy(obj: JsonObject, keyName: String): Boolean {
            val entries = obj.entriesIgnoreCase(keyName)
            if (entries.isEmpty()) return true
            if (entries.size > 1) return false
            val value = entries.single().value
            if (value.isJsonNull) return true
            if (!value.isJsonPrimitive || !value.asJsonPrimitive.isString) return false
            val strategy = value.asString.trim()
            return strategy.isEmpty() || strategy.equals("AsIs", ignoreCase = true)
        }

        private fun hasProbeTagCollision(inbounds: JsonArray): Boolean {
            for (elem in inbounds) {
                val obj = elem.takeIf { it.isJsonObject }?.asJsonObject ?: return true
                val tagEntries = obj.entriesIgnoreCase("tag")
                if (tagEntries.size > 1) return true
                val value = tagEntries.singleOrNull()?.value ?: continue
                if (value.isJsonPrimitive && value.asJsonPrimitive.isString && value.asString == TAG) return true
            }
            return false
        }

        private fun parseExcludedPorts(inbounds: JsonArray): List<IntRange>? {
            val ranges = mutableListOf<IntRange>()
            for (elem in inbounds) {
                val obj = elem.takeIf { it.isJsonObject }?.asJsonObject ?: return null
                val portEntries = obj.entriesIgnoreCase("port")
                if (portEntries.isEmpty()) continue
                if (portEntries.size > 1) return null
                val portElem = portEntries.single().value
                if (portElem.isJsonNull) continue
                if (!portElem.isJsonPrimitive) return null
                val prim = portElem.asJsonPrimitive
                if (prim.isNumber) {
                    val value = runCatching { prim.asInt }.getOrNull() ?: return null
                    ranges.add(value..value)
                } else if (prim.isString) {
                    val text = prim.asString.trim()
                    if (text.isEmpty()) return null
                    val single = text.toIntOrNull()
                    if (single != null) {
                        ranges.add(single..single)
                    } else {
                        val parts = text.split('-', limit = 2)
                        val start = parts.getOrNull(0)?.trim()?.toIntOrNull()
                        val end = parts.getOrNull(1)?.trim()?.toIntOrNull()
                        if (start == null || end == null || start > end) return null
                        ranges.add(start..end)
                    }
                } else {
                    return null
                }
            }
            return ranges
        }

        private fun pickFreePort(excluded: MutableSet<Int>, excludedRanges: List<IntRange>): Int? {
            repeat(64) {
                val candidate = Random.nextInt(49152, 65536)
                if (excludedRanges.none { candidate in it } && excluded.add(candidate)) {
                    return candidate
                }
            }
            return null
        }

        private fun JsonObject.entriesIgnoreCase(name: String): List<Map.Entry<String, JsonElement>> =
            entrySet().filter { it.key.equals(name, ignoreCase = true) }

        private fun JsonObject.singleEntryIgnoreCase(name: String): Map.Entry<String, JsonElement>? =
            entriesIgnoreCase(name).takeIf { it.size == 1 }?.single()
    }
}
