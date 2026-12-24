package com.v2ray.ang.core

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.v2ray.ang.AppConfig
import com.v2ray.ang.util.HttpUtil
import com.v2ray.ang.util.JsonUtil
import java.util.UUID
import java.util.concurrent.CancellationException
import kotlin.random.Random
import okhttp3.OkHttpClient

/** Credentials belong to one running core. Only the JSON passed to startLoop contains the listener. */
internal class ActiveProbe private constructor(private val port: Int) {
    private val username = UUID.randomUUID().toString()
    private val password = UUID.randomUUID().toString()

    fun client(timeoutSeconds: Int): OkHttpClient {
        val client = HttpUtil.buildOkHttpClient(timeoutSeconds * 1000, port, username, password, false)
        return client.newBuilder().proxyAuthenticator { route, response ->
            // A 407 from the HTTPS origin must never receive the loopback credentials.
            if (response.request.method == "CONNECT") client.proxyAuthenticator.authenticate(route, response) else null
        }.build()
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
    }
}
