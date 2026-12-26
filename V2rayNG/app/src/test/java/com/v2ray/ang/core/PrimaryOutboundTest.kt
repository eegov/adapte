package com.v2ray.ang.core

import android.content.Context
import android.content.res.AssetManager
import android.text.TextUtils
import android.util.Log
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.dto.ConfigResult
import com.v2ray.ang.dto.V2rayConfig
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.dto.entities.RulesetItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.MmkvTestStorage
import com.v2ray.ang.util.JsonUtil
import org.junit.jupiter.api.Assertions.assertAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.NullSource
import org.junit.jupiter.params.provider.ValueSource
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import java.io.File

class PrimaryOutboundTest {
    private val context = mock<Context>()
    private val server = ProfileItem(configType = EConfigType.SOCKS, server = "192.0.2.1", serverPort = "443")
    private val chain = ProfileItem(configType = EConfigType.PROXYCHAIN, proxyChainProfileList = listOf("entry", "exit"))
    private val group = ProfileItem(configType = EConfigType.POLICYGROUP)

    @BeforeEach
    fun setup() {
        MmkvTestStorage.resetAndBind(settingsValues = mutableMapOf(AppConfig.PREF_OUTBOUND_DOMAIN_RESOLVE_METHOD to "0"))
        val assets = mock<AssetManager>()
        whenever(context.assets).thenReturn(assets)
        whenever(assets.open(any())).thenAnswer { File("src/main/assets", it.getArgument<String>(0)).inputStream() }
        whenever(context.getString(R.string.adapte_chain_no_servers)).thenReturn("empty chain")
        whenever(context.getString(R.string.adapte_server_invalid)).thenReturn("invalid settings")
    }

    private fun build(profile: ProfileItem, check: (ConfigResult, Boolean) -> Unit) {
        MmkvManager.encodeServerConfig("main", profile)
        mockStatic(Log::class.java).use {
            mockStatic(TextUtils::class.java).use {
                assertAll(
                    { check(CoreConfigManager.getV2rayConfig(context, "main"), false) },
                    { check(CoreConfigManager.getV2rayConfig4Speedtest(context, "main"), true) },
                )
            }
        }
    }

    private fun reject(profile: ProfileItem, message: String = "invalid settings") = build(profile) { result, _ ->
        assertFalse(result.status)
        assertEquals("", result.content)
        assertEquals("main", result.guid)
        assertEquals(message, result.errorMessage)
    }

    private fun accept(profile: ProfileItem, check: (V2rayConfig) -> Unit) = build(profile) { result, speedtest ->
        assertTrue(result.status, result.errorMessage)
        val config = requireNotNull(JsonUtil.fromJson(result.content, V2rayConfig::class.java))
        assertEquals(speedtest, config.inbounds.isEmpty())
        assertEquals(speedtest, config.routing.rules.isEmpty())
        check(config)
    }

    @Test
    fun ordinaryServerKeepsExplicitRoutesAndFallsBackForMissingAndBrokenTargets() {
        MmkvManager.encodeServerConfig("broken", ProfileItem(configType = EConfigType.CUSTOM_OUTBOUND, remarks = "broken"))
        val targets = listOf("direct", "block", "removed", "broken")
        MmkvManager.encodeRoutingRulesets(targets.mapIndexed { i, tag ->
            RulesetItem(outboundTag = tag, port = (9000 + i).toString())
        }.toMutableList())
        accept(server) { config ->
            assertEquals("proxy", config.outbounds.first().tag)
            assertEquals("socks", config.outbounds.first().protocol)
            if (config.inbounds.isNotEmpty()) {
                val rules = config.routing.rules.associateBy { it.port }
                assertEquals(listOf("direct", "block", "proxy", "proxy"), (9000..9003).map { rules[it.toString()]?.outboundTag })
            }
        }
    }

    @Test
    fun chainKeepsBothHops() {
        MmkvManager.encodeServerConfig("first", server.copy(remarks = "entry"))
        MmkvManager.encodeServerConfig("last", server.copy(remarks = "exit", server = "192.0.2.2"))
        accept(chain) { config ->
            val first = config.outbounds.first()
            assertEquals("proxy", first.tag)
            assertEquals(config.outbounds[1].tag, first.streamSettings?.sockopt?.dialerProxy)
            assertEquals("socks", config.outbounds[1].protocol)
        }
    }

    @Test
    fun missingChainMembersCannotBeReplacedByARoutingTarget() {
        MmkvManager.encodeServerConfig("extra", server.copy(remarks = "extra"))
        MmkvManager.encodeRoutingRulesets(mutableListOf(RulesetItem(outboundTag = "extra", port = "9000")))
        reject(chain, "empty chain")
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = [
        "", "{", "{}", """{"protocol":""}""", """{"protocol":123}""",
        """{"protocol":"socks","settings":{"port":"invalid"}}""",
        """{"protocol":"socks","settings":{"port":443.5}}"""
    ])
    fun missingOrCorruptCustomOutbound(raw: String?) {
        if (raw != null) MmkvManager.encodeServerRaw("main", raw)
        reject(ProfileItem(configType = EConfigType.CUSTOM_OUTBOUND))
    }

    @ParameterizedTest
    @ValueSource(strings = ["socks", "freedom"])
    fun validCustomOutboundKeepsItsProtocol(protocol: String) {
        val settings = if (protocol == "socks") """{"address":"192.0.2.2","port":443}""" else "{}"
        MmkvManager.encodeServerRaw("main", """{"protocol":"$protocol","settings":$settings}""")
        accept(ProfileItem(configType = EConfigType.CUSTOM_OUTBOUND)) { config ->
            assertEquals("proxy", config.outbounds.first().tag)
            assertEquals(protocol, config.outbounds.first().protocol)
        }
    }

    @Test
    fun masqueWithStringHeaders() {
        accept(server.copy(configType = EConfigType.MASQUE, headers = """{"test":"1"}""")) { config ->
            assertEquals("masque", config.outbounds.first().protocol)
        }
    }

    @Test
    fun masqueWithNumericHeader() = reject(server.copy(configType = EConfigType.MASQUE, headers = """{"test":1}"""))

    @Test
    fun conversionErrorDoesNotExposeInput() = reject(server.copy(serverPort = "invalid-port"))

    @Test
    fun groupWithoutMembers() = reject(group)

    @Test
    fun groupWithMembersUsesBalancerWithoutProxyTag() {
        MmkvManager.encodeServerConfig("member", server.copy(remarks = "member"))
        accept(group) { config ->
            val balancer = requireNotNull(config.routing.balancers).single()
            assertEquals(AppConfig.TAG_BALANCER, balancer.tag)
            assertTrue(config.outbounds.first().tag.startsWith(balancer.selector.single()))
            assertTrue(config.outbounds.none { it.tag == "proxy" })
            if (config.inbounds.isNotEmpty()) assertEquals(balancer.tag, config.routing.rules.last().balancerTag)
        }
    }

    @Test
    fun groupRetainsDirectFallbackAndExistingRuleForDeletedTarget() {
        MmkvManager.encodeServerConfig("member", server.copy(remarks = "member"))
        MmkvManager.encodeRoutingRulesets(mutableListOf(RulesetItem(outboundTag = "removed", port = "9000")))
        accept(group.copy(policyGroupType = "2", policyGroupTestOutbounds = true, policyGroupFallbackTag = "direct")) { config ->
            assertEquals("direct", config.routing.balancers?.single()?.fallbackTag)
            if (config.inbounds.isNotEmpty()) {
                val rules = config.routing.rules
                assertEquals("proxy", rules.single { it.port == "9000" }.outboundTag)
                assertEquals(AppConfig.TAG_BALANCER, rules.last().balancerTag)
                assertTrue(config.outbounds.none { it.tag == "proxy" })
            }
        }
    }
}
