package com.v2ray.ang.core

import android.content.Context
import android.content.res.AssetManager
import android.text.TextUtils
import android.util.Log
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.dto.ConfigResult
import com.v2ray.ang.dto.ProbeOutcome
import com.v2ray.ang.dto.V2rayConfig
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.dto.entities.RulesetItem
import com.v2ray.ang.dto.entities.SubscriptionItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.handler.AutoTierSettings
import com.v2ray.ang.handler.LocalProxyCredentials
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.MmkvTestStorage
import com.v2ray.ang.service.AutoTierEngine
import com.v2ray.ang.service.AutoTierPolicy
import com.v2ray.ang.service.FakeAutoTierEnv
import com.v2ray.ang.service.TierGroup
import com.v2ray.ang.service.TierJournal
import com.v2ray.ang.service.TierSample
import com.v2ray.ang.service.VirtualClock
import com.v2ray.ang.util.JsonUtil
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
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
        whenever(context.getString(R.string.adapte_chain_missing_server)).thenReturn("missing hop")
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
    fun startupBuildsTheAcknowledgedSnapshotEvenWhenStorageChanged() {
        val changed = server.copy(server = "192.0.2.2")
        MmkvManager.encodeServerConfig("main", changed)
        mockStatic(Log::class.java).use {
            mockStatic(TextUtils::class.java).use {
                val prepared = CoreConfigManager.getV2rayConfig(context, "main", server)
                assertTrue(prepared.status, prepared.errorMessage)
                assertTrue(prepared.content.contains("192.0.2.1"))
                assertFalse(prepared.content.contains("192.0.2.2"))
                assertTrue(CoreConfigManager.getV2rayConfig(context, "main").content.contains("192.0.2.2"))
            }
        }
    }

    @Test
    fun localAndSharedHevListenersKeepTheGeneratedAccount() {
        LocalProxyCredentials.initialize()
        val saved = requireNotNull(LocalProxyCredentials.current())
        MmkvManager.encodeSettings(AppConfig.PREF_ENABLE_LOCAL_PROXY, false)
        MmkvManager.encodeSettings(AppConfig.PREF_USE_HEV_TUNNEL, true)
        for (sharing in listOf(false, true)) {
            MmkvManager.encodeSettings(AppConfig.PREF_PROXY_SHARING, sharing)
            build(server) { result, speedtest ->
                assertTrue(result.status, result.errorMessage)
                if (speedtest) {
                    assertFalse(result.content.contains(saved.password))
                    return@build
                }
                val config = requireNotNull(JsonUtil.fromJson(result.content, V2rayConfig::class.java))
                val listener = config.inbounds.single { it.protocol == "socks" }
                assertEquals(!sharing, listener.listen == AppConfig.LOOPBACK)
                assertEquals(AppConfig.PORT_SOCKS.toInt(), SubscriptionListener.port(result.content))
                assertEquals("password", listener.settings?.auth)
                val account = requireNotNull(listener.settings?.accounts).single()
                assertTrue(saved.username == account.user && saved.password == account.pass)
            }
        }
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
            assertEquals(listOf("proxy-proxy-"), balancer.selector)
            assertTrue(config.outbounds.first().tag.startsWith(balancer.selector.single()))
            assertTrue(config.outbounds.none { it.tag == "proxy" })
            if (config.inbounds.isNotEmpty()) assertEquals(balancer.tag, config.routing.rules.last().balancerTag)
        }
    }

    @Test
    fun groupRetainsDirectFallbackAndRoutesDeletedTargetToBalancer() {
        MmkvManager.encodeServerConfig("member", server.copy(remarks = "member"))
        MmkvManager.encodeRoutingRulesets(mutableListOf(RulesetItem(outboundTag = "removed", port = "9000")))
        accept(group.copy(policyGroupType = "2", policyGroupTestOutbounds = true, policyGroupFallbackTag = "direct")) { config ->
            assertEquals("direct", config.routing.balancers?.single()?.fallbackTag)
            if (config.inbounds.isNotEmpty()) {
                val rules = config.routing.rules
                assertEquals(AppConfig.TAG_BALANCER, rules.single { it.port == "9000" }.balancerTag)
                assertEquals(AppConfig.TAG_BALANCER, rules.last().balancerTag)
                assertTrue(config.outbounds.none { it.tag == "proxy" })
            }
        }
    }

    private val broken = server.copy(configType = EConfigType.MASQUE, headers = """{"test":1}""")

    @ParameterizedTest
    @ValueSource(strings = ["AsIs", "IPIfNonMatch"])
    fun rulesKeepOrderAndUsePrimaryForFailedTargets(strategy: String) {
        MmkvManager.encodeSettings(AppConfig.PREF_ROUTING_DOMAIN_STRATEGY, strategy)
        MmkvManager.encodeServerConfig("member", server.copy(remarks = "member"))
        MmkvManager.encodeServerConfig("empty", group.copy(remarks = "empty", policyGroupFilter = "^absent$"))
        MmkvManager.encodeServerConfig("other", group.copy(remarks = "other", policyGroupFilter = "^member$"))
        MmkvManager.encodeServerConfig("bad", broken.copy(remarks = "bad"))
        MmkvManager.encodeServerConfig("partial", chain.copy(remarks = "partial"))
        MmkvManager.encodeServerConfig("exit", server.copy(remarks = "exit"))
        MmkvManager.encodeSubscription("sub", SubscriptionItem(prevProfile = "member"))
        MmkvManager.encodeServerConfig("linked", broken.copy(remarks = "linked", subscriptionId = "sub"))
        val targets = listOf("removed", "bad", "empty", "linked", "member", "direct", "block", "other", "partial")
        val ports = targets.indices.map { (9100 + it).toString() }
        MmkvManager.encodeRoutingRulesets(targets.mapIndexed { i, tag ->
            RulesetItem(outboundTag = tag, port = ports[i])
        }.toMutableList())
        for (primary in listOf(server, group.copy(policyGroupFilter = "^member$"))) {
            accept(primary) { config ->
                assertTrue(config.outbounds.none { it.tag == "linked" })
                assertTrue(config.outbounds.any { it.tag == "partial" && it.protocol == "socks" })
                if (config.inbounds.isEmpty()) return@accept
                assertEquals(strategy, config.routing.domainStrategy)
                val rules = config.routing.rules.filter { it.port in ports }
                assertEquals(ports, rules.map { it.port })
                val grouped = primary.configType == EConfigType.POLICYGROUP
                for (rule in rules.take(4)) {
                    assertEquals(if (grouped) null else "proxy", rule.outboundTag)
                    assertEquals(if (grouped) AppConfig.TAG_BALANCER else null, rule.balancerTag)
                }
                assertEquals(listOf("member", "direct", "block", null, "partial"), rules.drop(4).map { it.outboundTag })
                assertEquals("${AppConfig.TAG_BALANCER_PRE}-other", rules[7].balancerTag)
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = ["prev", "next", "both"])
    fun neighborsCannotReplaceSelectedServer(side: String) {
        val prev = "entry".takeUnless { side == "next" }
        val next = "exit".takeUnless { side == "prev" }
        MmkvManager.encodeSubscription("sub", SubscriptionItem(prevProfile = prev, nextProfile = next))
        MmkvManager.encodeServerConfig("first", server.copy(remarks = "entry"))
        MmkvManager.encodeServerConfig("last", server.copy(remarks = "exit"))
        assertFalse(AutoTierPolicy.isEligibleGroup(prev, next))
        reject(broken.copy(subscriptionId = "sub"))
    }

    @Test
    fun invalidAndMissingNeighborsRemainOptional() {
        MmkvManager.encodeSubscription("sub", SubscriptionItem(prevProfile = "bad", nextProfile = "gone"))
        MmkvManager.encodeServerConfig("bad", broken.copy(remarks = "bad"))
        accept(server.copy(subscriptionId = "sub")) { assertEquals("socks", it.outbounds.first().protocol) }
    }

    @ParameterizedTest
    @ValueSource(strings = ["entry", "middle", "exit", "broken", "complex", "blank", "invalid", "port"])
    fun incompleteChainFails(reason: String) {
        val names = listOf("entry", "middle", "exit")
        for (name in names.filterNot { it == reason }) {
            val hop = when (if (name == "middle") reason else "") {
                "broken" -> broken
                "complex" -> group.copy(server = server.server)
                "blank" -> server.copy(server = "")
                "invalid" -> server.copy(server = "bad address!")
                "port" -> server.copy(serverPort = "bad")
                else -> server
            }
            MmkvManager.encodeServerConfig(name, hop.copy(remarks = name))
        }
        val selected = chain.copy(proxyChainProfileList = names)
        assertFalse(AutoTierPolicy.isEligibleProfile(selected))
        reject(selected, "missing hop")
    }

    @Test
    fun trimmedChainNameFindsOriginalHop() {
        MmkvManager.encodeServerConfig("first", server.copy(remarks = "entry "))
        MmkvManager.encodeServerConfig("last", server.copy(remarks = "exit"))
        accept(chain) { config ->
            assertEquals(2, config.outbounds.count { it.protocol == "socks" })
            assertEquals(config.outbounds[1].tag, config.outbounds.first().streamSettings?.sockopt?.dialerProxy)
        }
    }

    @Test
    fun brokenFallbackWithNeighborUsesFirstMember() {
        MmkvManager.encodeServerConfig("member", server.copy(remarks = "member"))
        MmkvManager.encodeSubscription("sub", SubscriptionItem(nextProfile = "member"))
        MmkvManager.encodeServerConfig("bad", broken.copy(remarks = "bad", subscriptionId = "sub"))
        accept(group.copy(policyGroupFilter = "^member$", policyGroupType = "2",
            policyGroupTestOutbounds = true, policyGroupFallbackTag = "bad")) { config ->
            assertEquals("socks", config.outbounds.first().protocol)
            assertEquals(config.outbounds.first().tag, config.routing.balancers?.single()?.fallbackTag)
            assertTrue(config.outbounds.none { it.tag == "bad" })
        }
    }

    @Test
    fun failoverSkipsChainBeforeProbeAndContinuesAfterError() = runBlocking {
        val clock = VirtualClock()
        val groups = listOf(TierGroup("g", listOf("active", "chain", "bad", "good")))
        val env = FakeAutoTierEnv(clock, AutoTierSettings(groupIds = listOf("g")), groups, "active")
        env.profiles["chain"] = chain.copy(subscriptionId = "g")
        env.probeHandler = { _, guid, _ ->
            if (guid == "good") TierSample(50, ProbeOutcome.OK) else TierSample(-1, ProbeOutcome.ERROR)
        }
        val engine = AutoTierEngine(env, TierJournal(), clock::now, clock::now, clock::sleep)
        val job = launch { engine.run(this, env.signals) }
        try {
            clock.advanceUntil(20_000)
            assertFalse(env.probeLog.any { it.second == "chain" })
            assertTrue(env.probeLog.any { it.second == "bad" })
            assertEquals(listOf("good"), env.switches.map { it.third })
            env.selectManually("chain")
            assertEquals(null, env.snapshot())
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test
    fun fullCustomKeepsItsOwnOutbound() {
        MmkvManager.encodeServerRaw("main", """{"outbounds":[{"tag":"own","protocol":"blackhole"}]}""")
        build(ProfileItem(configType = EConfigType.CUSTOM)) { result, _ ->
            assertTrue(result.status, result.errorMessage)
            val config = requireNotNull(JsonUtil.fromJson(result.content, V2rayConfig::class.java))
            assertEquals("own", config.outbounds.single().tag)
            assertEquals("blackhole", config.outbounds.single().protocol)
        }
    }

    @Test
    fun validFallbackKeepsItsTag() {
        MmkvManager.encodeServerConfig("member", server.copy(remarks = "member"))
        MmkvManager.encodeServerConfig("backup", server.copy(remarks = "backup"))
        accept(group.copy(policyGroupFilter = "^member$", policyGroupType = "2",
            policyGroupTestOutbounds = true, policyGroupFallbackTag = "backup")) { config ->
            assertEquals("backup", config.routing.balancers?.single()?.fallbackTag)
            assertEquals("socks", config.outbounds.single { it.tag == "backup" }.protocol)
        }
    }

    @ParameterizedTest
    @ValueSource(strings = ["AsIs", "IPIfNonMatch"])
    fun groupSelectorsExcludeForeignFreedomOtherGroupsAndChainHops(strategy: String) {
        MmkvManager.encodeSettings(AppConfig.PREF_ROUTING_DOMAIN_STRATEGY, strategy)
        MmkvManager.encodeServerConfig("entry", server.copy(remarks = "entry"))
        MmkvManager.encodeServerConfig("exit", server.copy(remarks = "exit"))
        MmkvManager.encodeServerConfig("other", group.copy(remarks = "proxy-other", policyGroupFilter = "^exit$"))
        MmkvManager.encodeServerConfig("chain", chain.copy(remarks = "proxy-link"))
        val foreign = listOf("proxy-proxy-extra", "adapte-group-1-extra")
        foreign.forEach { tag ->
            MmkvManager.encodeServerConfig(tag, ProfileItem(configType = EConfigType.CUSTOM_OUTBOUND, remarks = tag))
            MmkvManager.encodeServerRaw(tag, """{"protocol":"freedom","settings":{}}""")
        }
        val targets = listOf("removed", "proxy-other", "proxy-link") + foreign
        MmkvManager.encodeRoutingRulesets(targets.mapIndexed { i, tag ->
            RulesetItem(outboundTag = tag, port = (9200 + i).toString())
        }.toMutableList())
        accept(group.copy(policyGroupFilter = "^entry$", policyGroupType = "2", policyGroupTestOutbounds = true)) { config ->
            val balancers = requireNotNull(config.routing.balancers)
            assertEquals(2, balancers.size)
            for (balancer in balancers) {
                val prefix = balancer.selector.single()
                val members = config.outbounds.filter { it.tag.startsWith(prefix) }
                val name = if (balancer.tag == AppConfig.TAG_BALANCER) "entry" else "exit"
                assertEquals(listOf("${prefix}1-$name"), members.map { it.tag })
                assertEquals("socks", members.single().protocol)
            }
            val main = balancers.single { it.tag == AppConfig.TAG_BALANCER }
            val observatory = requireNotNull(JsonUtil.fromJson(JsonUtil.toJson(config.observatory), V2rayConfig.ObservatoryObject::class.java))
            assertTrue(main.selector.single() in observatory.subjectSelector)
            assertTrue(config.outbounds.any { it.tag == "proxy-proxy-link-1" })
            foreign.forEach { tag -> assertEquals("freedom", config.outbounds.single { it.tag == tag }.protocol) }
            if (config.inbounds.isNotEmpty()) {
                assertEquals(main.tag, config.routing.rules.single { it.port == "9200" }.balancerTag)
            }
        }
    }

    @Test
    fun overlappingGroupNamesHaveDisjointSelectors() {
        MmkvManager.encodeServerConfig("member", server.copy(remarks = "member"))
        MmkvManager.encodeServerConfig("other", group.copy(remarks = "proxy-other"))
        MmkvManager.encodeRoutingRulesets(mutableListOf(RulesetItem(outboundTag = "proxy-other", port = "9201")))
        accept(group) { config ->
            val selectors = requireNotNull(config.routing.balancers).map { it.selector.single() }
            assertEquals(2, selectors.size)
            assertFalse(selectors[0].startsWith(selectors[1]))
            assertFalse(selectors[1].startsWith(selectors[0]))
        }
    }

    @Test
    fun groupNamedMainKeepsItsOwnBalancer() {
        MmkvManager.encodeServerConfig("entry", server.copy(remarks = "entry"))
        MmkvManager.encodeServerConfig("exit", server.copy(remarks = "exit"))
        MmkvManager.encodeServerConfig("other", group.copy(remarks = "main", policyGroupFilter = "^exit$"))
        MmkvManager.encodeRoutingRulesets(mutableListOf(RulesetItem(outboundTag = "main", port = "9204")))
        accept(group.copy(policyGroupFilter = "^entry$")) { config ->
            val other = requireNotNull(config.routing.balancers).single { it.tag != AppConfig.TAG_BALANCER }
            val members = config.outbounds.map { it.tag }.filter { it.startsWith(other.selector.single()) }
            assertEquals(listOf("${other.selector.single()}1-exit"), members)
            if (config.inbounds.isNotEmpty()) {
                assertEquals(other.tag, config.routing.rules.single { it.port == "9204" }.balancerTag)
                assertEquals(AppConfig.TAG_BALANCER, config.routing.rules.last().balancerTag)
            }
        }
    }

    @Test
    fun ambiguousTrimmedNameDoesNotPickAnArbitraryHop() {
        MmkvManager.encodeServerConfig("first", server.copy(remarks = "entry "))
        MmkvManager.encodeServerConfig("second", server.copy(remarks = " entry"))
        MmkvManager.encodeServerConfig("last", server.copy(remarks = "exit"))
        reject(chain, "missing hop")
    }

    @Test
    fun isolatedChainHopCannotJoinTheMainGroup() {
        MmkvManager.encodeServerConfig("entry", server.copy(remarks = "entry"))
        MmkvManager.encodeServerConfig("exit", server.copy(remarks = "exit"))
        MmkvManager.encodeServerConfig("chain", chain.copy(remarks = "proxy-link"))
        MmkvManager.encodeRoutingRulesets(mutableListOf(RulesetItem(outboundTag = "proxy-link", port = "9202")))
        accept(group.copy(policyGroupFilter = "^entry$")) { config ->
            val prefix = requireNotNull(config.routing.balancers).single().selector.single()
            assertTrue(config.outbounds.any { it.tag == "proxy-proxy-link-1" })
            assertEquals(listOf("${prefix}1-entry"), config.outbounds.map { it.tag }.filter { it.startsWith(prefix) })
        }
    }

    @Test
    fun missingFallbackCannotBindToGeneratedMemberOfAnotherGroup() {
        MmkvManager.encodeServerConfig("entry", server.copy(remarks = "entry"))
        MmkvManager.encodeServerConfig("exit", server.copy(remarks = "exit"))
        MmkvManager.encodeServerConfig("other", group.copy(remarks = "proxy-other", policyGroupFilter = "^exit$"))
        MmkvManager.encodeRoutingRulesets(mutableListOf(RulesetItem(outboundTag = "proxy-other", port = "9203")))
        val primary = group.copy(policyGroupFilter = "^entry$", policyGroupType = "2",
            policyGroupTestOutbounds = true, policyGroupFallbackTag = "adapte-group-1-1-exit")
        accept(primary) { config ->
            val main = requireNotNull(config.routing.balancers).single { it.tag == AppConfig.TAG_BALANCER }
            assertEquals("proxy-proxy-1-entry", main.fallbackTag)
            assertTrue(config.outbounds.none { it.tag == primary.policyGroupFallbackTag })
        }
    }
}
