package com.v2ray.ang.core

import com.google.gson.JsonParser
import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.V2rayConfig
import com.v2ray.ang.handler.MmkvTestStorage
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class CoreConfigStatsTest {

    @BeforeEach
    fun setUp() {
        MmkvTestStorage.ensureInitialized()
        MmkvTestStorage.resetAndBind(
            settingsBoolValues = mutableMapOf(AppConfig.PREF_SPEED_ENABLED to false),
        )
    }

    @Test
    fun `ensureStatsEnabled populates stats and outbound policy even when notification speed is off`() {
        val config = V2rayConfig(
            stats = null,
            log = V2rayConfig.LogBean(),
            policy = V2rayConfig.PolicyBean(
                levels = mapOf("8" to V2rayConfig.PolicyBean.LevelBean(handshake = 4)),
                system = mapOf("statsInboundUplink" to true),
            ),
            inbounds = arrayListOf(),
            outbounds = arrayListOf(),
            routing = V2rayConfig.RoutingBean(domainStrategy = "AsIs", rules = arrayListOf()),
        )

        CoreConfigManager.ensureStatsEnabled(config)

        assertNotNull(config.stats)
        val system = config.policy?.system as? Map<*, *>
        assertNotNull(system)
        assertEquals(true, system?.get("statsOutboundUplink"))
        assertEquals(true, system?.get("statsOutboundDownlink"))
        assertEquals(true, system?.get("statsInboundUplink"))
        assertEquals(4, config.policy?.levels?.get("8")?.handshake)
    }

    @Test
    fun `ensureCustomConfigStats injects stats and preserves existing policy levels`() {
        val json = JsonParser.parseString(
            """
            {
              "policy": {
                "levels": { "0": { "handshake": 4 } },
                "system": { "statsInboundDownlink": true }
              },
              "outbounds": []
            }
            """.trimIndent()
        ).asJsonObject

        CoreConfigManager.ensureCustomConfigStats(json)

        assertTrue(json.get("stats").isJsonObject)
        val policy = json.getAsJsonObject("policy")
        assertEquals(4, policy.getAsJsonObject("levels").getAsJsonObject("0").get("handshake").asInt)
        val system = policy.getAsJsonObject("system")
        assertTrue(system.get("statsOutboundUplink").asBoolean)
        assertTrue(system.get("statsOutboundDownlink").asBoolean)
        assertTrue(system.get("statsInboundDownlink").asBoolean)
    }

    @Test
    fun `ensureCustomConfigStats handles bare custom config without policy or stats`() {
        val json = JsonParser.parseString("""{"outbounds":[]}""").asJsonObject

        CoreConfigManager.ensureCustomConfigStats(json)

        assertTrue(json.get("stats").isJsonObject)
        val system = json.getAsJsonObject("policy").getAsJsonObject("system")
        assertTrue(system.get("statsOutboundUplink").asBoolean)
        assertTrue(system.get("statsOutboundDownlink").asBoolean)
    }

    @Test
    fun `postProcessForSpeedtest strips stats and policy from probe configs`() {
        val config = V2rayConfig(
            stats = emptyMap<String, Any>(),
            log = V2rayConfig.LogBean(),
            policy = V2rayConfig.PolicyBean(
                levels = mapOf("8" to V2rayConfig.PolicyBean.LevelBean()),
                system = mapOf("statsOutboundUplink" to true, "statsOutboundDownlink" to true),
            ),
            inbounds = arrayListOf(),
            outbounds = arrayListOf(),
            routing = V2rayConfig.RoutingBean(domainStrategy = "AsIs", rules = arrayListOf()),
        )

        CoreConfigManager.postProcessForSpeedtest(config)

        org.junit.jupiter.api.Assertions.assertNull(config.stats)
        org.junit.jupiter.api.Assertions.assertNull(config.policy)
    }
}
