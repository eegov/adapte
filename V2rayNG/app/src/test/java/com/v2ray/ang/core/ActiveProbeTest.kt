package com.v2ray.ang.core

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.v2ray.ang.AppConfig
import com.v2ray.ang.core.CoreServiceManager.RunningVpn
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import java.io.File
import java.net.InetSocketAddress
import java.net.Proxy
import okhttp3.Credentials
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ActiveProbeTest {
    private val profile = ProfileItem(configType = EConfigType.VLESS, subscriptionId = "g", server = "edge.example")
    private val groups = listOf("g")

    private fun asset(name: String) = JsonParser.parseString(File("src/main/assets", name).readText())

    private fun start(base: RunningVpn): Pair<RunningVpn, JsonObject> {
        lateinit var launched: JsonObject
        val run = base.start(groups, base.activeProbe, { throw it }) {
            launched = JsonParser.parseString(it).asJsonObject
        }
        return run to launched
    }

    private fun JsonObject.listener() = getAsJsonArray("inbounds").last().asJsonObject

    private fun JsonObject.account() = getAsJsonObject("settings").getAsJsonArray("accounts").single().asJsonObject

    @Test
    fun `probe precedes black preset and DNS without changing user routes for tun or HEV`() {
        for (hev in listOf(false, true)) {
            val base = asset(if (hev) "v2ray_config.json" else "v2ray_config_with_tun.json").asJsonObject
            if (!hev) base.getAsJsonArray("inbounds").remove(0)
            val routing = base.getAsJsonObject("routing")
            val rules = asset("custom_routing_black").asJsonArray
            assertEquals("direct", rules.last().asJsonObject.get("outboundTag").asString)
            val userTag = if (hev) "socks" else "tun"
            rules.asList().add(0, JsonParser.parseString("""{"inboundTag":["$userTag"],"port":"53","outboundTag":"dns-out"}"""))
            routing.add("rules", rules)
            val (run, runtime) = start(RunningVpn("a", profile, base.toString()))

            val inbound = runtime.listener()
            assertEquals("http", inbound.get("protocol").asString)
            assertEquals(AppConfig.LOOPBACK, inbound.get("listen").asString)
            assertTrue(inbound.get("port").asInt in 1..65535)
            assertTrue(inbound.account().get("user").asString.isNotBlank())
            assertTrue(inbound.account().get("pass").asString.isNotBlank())
            val rule = runtime.getAsJsonObject("routing").getAsJsonArray("rules").remove(0).asJsonObject
            assertEquals(setOf("type", "inboundTag", "outboundTag"), rule.keySet())
            assertEquals(inbound.get("tag"), rule.getAsJsonArray("inboundTag").single())
            assertEquals("proxy", rule.get("outboundTag").asString)
            assertTrue(runtime.getAsJsonArray("inbounds").remove(inbound))
            assertTrue(base == runtime)
            assertClientMatches(requireNotNull(run.activeProbe), inbound)
        }
    }

    private fun assertClientMatches(probe: ActiveProbe, inbound: JsonObject) {
        val client = probe.client(5)
        val proxy = requireNotNull(client.proxy)
        assertEquals(Proxy.Type.HTTP, proxy.type())
        val address = proxy.address() as InetSocketAddress
        assertEquals(AppConfig.LOOPBACK, address.address.hostAddress)
        assertTrue(inbound.get("port").asInt == address.port)
        assertFalse(client.followRedirects)
        val account = inbound.account()
        val expected = Credentials.basic(account.get("user").asString, account.get("pass").asString)
        fun authenticate(request: Request): Request? = client.proxyAuthenticator.authenticate(
            null, Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(407).message("Proxy auth").build()
        )
        val get = Request.Builder().url("https://check.example/").build()
        val connect = get.newBuilder().method("CONNECT", null).build()
        val authenticated = requireNotNull(authenticate(connect))
        assertTrue(authenticated.header("Proxy-Authorization") == expected)
        assertNull(authenticate(authenticated))
        assertNull(authenticate(get))
    }

    @Test
    fun `a secondary balancer keeps its own rules and cannot capture the probe`() {
        val base = asset("v2ray_config.json").asJsonObject
        val routing = base.getAsJsonObject("routing")
        routing.add("balancers", JsonParser.parseString("""[{"tag":"pool","selector":["proxy-"]}]"""))
        routing.add("rules", JsonParser.parseString("""[{"network":"tcp,udp","balancerTag":"pool"}]"""))
        val (_, runtime) = start(RunningVpn("a", profile, base.toString()))
        val actual = runtime.getAsJsonObject("routing")
        val first = actual.getAsJsonArray("rules").remove(0).asJsonObject
        assertEquals("proxy", first.get("outboundTag").asString)
        assertFalse(first.has("balancerTag"))
        assertEquals(routing, actual)
    }

    @Test
    fun `disabled tiers unselected groups and unsupported profiles pass through untouched`() {
        fun unchanged(item: ProfileItem, selected: List<String>, content: String) {
            val started = mutableListOf<String>()
            val run = RunningVpn("a", item, content).start(selected, null, { throw it }) { started.add(it) }
            assertNull(run.activeProbe)
            assertTrue(started.single() == content)
        }
        val base = asset("v2ray_config.json").toString()
        unchanged(profile, emptyList(), base)
        unchanged(profile, listOf("other"), base)
        unchanged(profile.copy(configType = EConfigType.CUSTOM), groups, """{"custom":true}""")
        unchanged(profile.copy(configType = EConfigType.PROXYCHAIN), groups, base)
        unchanged(profile.copy(configType = EConfigType.POLICYGROUP), groups, base)
        val pool = asset("v2ray_config.json").asJsonObject
        pool.getAsJsonArray("outbounds")[0].asJsonObject.addProperty("tag", "proxy-pool-1")
        unchanged(profile, groups, pool.toString())
    }

    @Test
    fun `restarting the same profile or rolling back creates a fresh session from the clean config`() {
        val base = asset("v2ray_config.json").toString()
        val (first, original) = start(RunningVpn("a", profile, base))
        val (restored, next) = start(first)
        assertNotSame(first, restored)
        assertNotSame(first.activeProbe, restored.activeProbe)
        assertEquals(original.getAsJsonArray("inbounds").size(), next.getAsJsonArray("inbounds").size())
        assertEquals(original.get("routing"), next.get("routing"))
        assertTrue(original.listener().get("port") != next.listener().get("port"))
        for (key in listOf("user", "pass")) {
            assertTrue(original.listener().account().get(key) != next.listener().account().get(key))
        }
        assertClientMatches(requireNotNull(restored.activeProbe), next.listener())
        val disabled = restored.start(emptyList(), restored.activeProbe, { throw it }) { assertTrue(it == base) }
        assertNull(disabled.activeProbe)
    }

    @Test
    fun `bind conflict retries only the private listener and redacts native failures`() {
        val base = asset("v2ray_config.json").toString()
        val attempted = mutableListOf<JsonObject>()
        val warnings = mutableListOf<Exception>()
        val failure = assertThrows(IllegalStateException::class.java) {
            RunningVpn("a", profile, base).start(groups, null, { warnings.add(it) }) { content ->
                val json = JsonParser.parseString(content).asJsonObject
                assertEquals(1, json.getAsJsonObject("routing").getAsJsonArray("rules").size())
                val inbound = json.listener()
                attempted.add(inbound)
                if (attempted.size == 1) error("failed to listen TCP on ${inbound.get("port").asInt}")
                error("other failure ${inbound.account().get("pass").asString}")
            }
        }
        assertEquals(2, attempted.size)
        assertTrue(attempted.first().get("port") != attempted.last().get("port"))
        assertTrue(attempted.first().account() != attempted.last().account())
        val warning = warnings.single()
        assertNull(warning.cause)
        assertNull(failure.cause)
        assertFalse(warning.toString().contains(attempted.first().get("port").asString))
        assertFalse(failure.toString().contains(attempted.last().account().get("pass").asString))
    }

    @Test
    fun `persistent bind conflicts stop after three distinct private ports`() {
        val vpn = RunningVpn("a", profile, asset("v2ray_config.json").toString())
        val ports = mutableSetOf<Int>()
        var retries = 0
        val failure = assertThrows(IllegalStateException::class.java) {
            vpn.start(groups, null, { retries++ }) { content ->
                val port = JsonParser.parseString(content).asJsonObject.listener().get("port").asInt
                assertTrue(ports.add(port))
                error("failed to listen TCP on $port")
            }
        }
        assertEquals(2, retries)
        assertEquals(3, ports.size)
        assertTrue(ports.none { failure.toString().contains(it.toString()) })
    }
}
