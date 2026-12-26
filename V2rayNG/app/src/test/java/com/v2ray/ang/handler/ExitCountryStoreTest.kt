package com.v2ray.ang.handler

import android.text.TextUtils
import android.util.Log
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.util.JsonUtil
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mockStatic

class ExitCountryStoreTest {
    private val de = "\uD83C\uDDE9\uD83C\uDDEA"
    private val mainValues = mutableMapOf<String, String>()
    private val subValues = mutableMapOf<String, String>()
    private val profileValues = mutableMapOf<String, String>()
    private val rawValues = mutableMapOf<String, String>()
    private val affValues = mutableMapOf<String, String>()
    private val exitCountryValues = mutableMapOf<String, String>()

    @BeforeEach
    fun prepareStorage() {
        MmkvTestStorage.resetAndBind(
            mainValues = mainValues,
            subValues = subValues,
            profileValues = profileValues,
            rawValues = rawValues,
            affValues = affValues,
            exitCountryValues = exitCountryValues,
        )
    }

    private fun vless(
        remarks: String = "Без флага",
        server: String = "198.51.100.10",
        port: String = "443",
        password: String = "00000000-0000-4000-8000-000000000001",
        sni: String = "example.com",
        subscriptionId: String = "sub-1",
        addedTime: Long = 1_000L,
    ) = ProfileItem.create(EConfigType.VLESS).apply {
        this.remarks = remarks
        this.server = server
        this.serverPort = port
        this.password = password
        this.sni = sni
        this.subscriptionId = subscriptionId
        this.addedTime = addedTime
    }

    @Test
    fun `flag in server name always takes precedence and skips lookup`() {
        val named = vless(remarks = "$de Франкфурт")
        assertEquals("DE", ExitCountryStore.resolveFlagCode(named.remarks, "NL"))
        assertEquals("DE", ExitCountryStore.resolveFlagCode(named.remarks, null))
        assertFalse(ExitCountryStore.shouldLookup(named, cached = null, nowMs = 10_000L))

        val key = requireNotNull(ExitCountryStore.serverKey(named))
        ExitCountryStore.save(key, "NL", nowMs = 10_000L)
        profileValues["g1"] = JsonUtil.toJson(named)
        assertNull(ExitCountryStore.loadCountry("g1", named))
        assertFalse(ExitCountryStore.needsLookup("g1", named, nowMs = 10_000L))
    }

    @Test
    fun `server without flag stays flagless until detected and uses detected country afterwards`() {
        val plain = vless(remarks = "Без флага")
        assertNull(ExitCountryStore.resolveFlagCode(plain.remarks, null))
        assertEquals("FI", ExitCountryStore.resolveFlagCode(plain.remarks, "fi"))
        assertTrue(ExitCountryStore.shouldLookup(plain, cached = null, nowMs = 10_000L))
    }

    @Test
    fun `parseCountryCode handles common geolocation payloads and rejects placeholders`() {
        assertEquals("DE", ExitCountryStore.parseCountryCode("""{"ip":"198.51.100.1","country_code":"DE","country":"Germany"}"""))
        assertEquals("DE", ExitCountryStore.parseCountryCode("""{"country":"Germany","countryCode":"DE","query":"198.51.100.1"}"""))
        assertEquals("NL", ExitCountryStore.parseCountryCode("""{"country":"nl","clientIp":"198.51.100.2"}"""))
        assertEquals("FI", ExitCountryStore.parseCountryCode("""{"location":{"country_code":" fi "}}"""))
        assertEquals("SE", ExitCountryStore.parseCountryCode("""{"country_iso":"SE","country":"Sweden"}"""))

        assertNull(ExitCountryStore.parseCountryCode("""{"country_code":"XX"}"""))
        assertNull(ExitCountryStore.parseCountryCode("""{"country_code":"T1"}"""))
        assertNull(ExitCountryStore.parseCountryCode("""{"country_code":"ZZ"}"""))
        assertNull(ExitCountryStore.parseCountryCode("""{"country":"Germany"}"""))
        assertNull(ExitCountryStore.parseCountryCode("""{"country_code":"12"}"""))
        assertNull(ExitCountryStore.parseCountryCode("not-json"))
        assertNull(ExitCountryStore.parseCountryCode(""))
    }

    @Test
    fun `serverKey stays identical across metadata changes and changes on endpoint or chain edits`() {
        val base = vless(remarks = "Server A", addedTime = 1_000L, subscriptionId = "sub-1")
        val afterUpdate = vless(remarks = "Renamed A", addedTime = 9_999L, subscriptionId = "sub-2")
        val baseKey = requireNotNull(ExitCountryStore.serverKey(base))
        assertEquals(baseKey, ExitCountryStore.serverKey(afterUpdate))
        assertFalse(baseKey.contains(base.server!!))
        assertFalse(baseKey.contains(base.password!!))

        assertNotEquals(baseKey, ExitCountryStore.serverKey(base.copy(server = "198.51.100.11")))
        assertNotEquals(baseKey, ExitCountryStore.serverKey(base.copy(serverPort = "8443")))
        assertNotEquals(baseKey, ExitCountryStore.serverKey(base.copy(password = "00000000-0000-4000-8000-000000000099")))
        assertNotEquals(baseKey, ExitCountryStore.serverKey(base.copy(sni = "other.example")))
        assertNotEquals(baseKey, ExitCountryStore.serverKey(base, nextProfile = "ExitHop"))

        val chainA = ProfileItem.create(EConfigType.PROXYCHAIN).apply {
            remarks = "Chain"
            proxyChainProfileList = listOf("Entry", "Exit1")
        }
        val chainB = chainA.copy(proxyChainProfileList = listOf("Entry", "Exit2"))
        assertNotEquals(ExitCountryStore.serverKey(chainA), ExitCountryStore.serverKey(chainB))

        val custom = ProfileItem.create(EConfigType.CUSTOM).apply { remarks = "Custom" }
        assertNull(ExitCountryStore.serverKey(custom, rawConfig = null))
        assertNotEquals(
            ExitCountryStore.serverKey(custom, rawConfig = """{"outbounds":[{"tag":"proxy","protocol":"vless"}]}"""),
            ExitCountryStore.serverKey(custom, rawConfig = """{"outbounds":[{"tag":"proxy","protocol":"vmess"}]}"""),
        )

        val balancer = ProfileItem.create(EConfigType.POLICYGROUP).apply { remarks = "Auto" }
        assertNull(ExitCountryStore.serverKey(balancer))
        assertFalse(ExitCountryStore.shouldLookup(balancer, cached = null, nowMs = 10_000L))
    }

    @Test
    fun `subscription update preserves exit country for unchanged server and drops it when endpoint changes`() {
        val linkV1 = "vless://00000000-0000-4000-8000-000000000001@203.0.113.11:443?encryption=none&security=tls&sni=example.com&type=tcp#%D0%91%D0%B5%D0%B7%20%D1%84%D0%BB%D0%B0%D0%B3%D0%B0"
        val linkV2Moved = "vless://00000000-0000-4000-8000-000000000001@203.0.113.99:443?encryption=none&security=tls&sni=example.com&type=tcp#%D0%91%D0%B5%D0%B7%20%D1%84%D0%BB%D0%B0%D0%B3%D0%B0"

        mockStatic(Log::class.java).use {
            mockStatic(TextUtils::class.java).use {
                assertEquals(1 to 0, AngConfigManager.importBatchConfig(linkV1, "sub-1", append = false))
                val guid1 = MmkvManager.decodeServerList("sub-1").single()
                val profile1 = requireNotNull(MmkvManager.decodeServerConfig(guid1))
                val key1 = requireNotNull(ExitCountryStore.serverKeyFor(guid1, profile1))
                ExitCountryStore.save(key1, "NL", nowMs = 50_000L)

                // Re-importing the same server gives it a new GUID, yet preserves the detected country.
                assertEquals(1 to 0, AngConfigManager.importBatchConfig(linkV1, "sub-1", append = false))
                val guid2 = MmkvManager.decodeServerList("sub-1").single()
                assertNotEquals(guid1, guid2)
                val profile2 = requireNotNull(MmkvManager.decodeServerConfig(guid2))
                assertEquals("NL", ExitCountryStore.loadCountry(guid2, profile2))
                assertFalse(ExitCountryStore.needsLookup(guid2, profile2, nowMs = 51_000L))

                // If the subscription updates the endpoint address, the old country is not applied.
                assertEquals(1 to 0, AngConfigManager.importBatchConfig(linkV2Moved, "sub-1", append = false))
                val guid3 = MmkvManager.decodeServerList("sub-1").single()
                val profile3 = requireNotNull(MmkvManager.decodeServerConfig(guid3))
                assertNull(ExitCountryStore.loadCountry(guid3, profile3))
                assertTrue(ExitCountryStore.needsLookup(guid3, profile3, nowMs = 52_000L))
            }
        }
    }

    @Test
    fun `cached country stays visible when stale while triggering a fresh lookup after TTL or clock rollback`() {
        val plain = vless()
        val key = requireNotNull(ExitCountryStore.serverKey(plain))
        val t0 = 1_000_000L
        ExitCountryStore.save(key, "DE", nowMs = t0)
        profileValues["g1"] = JsonUtil.toJson(plain)

        assertFalse(ExitCountryStore.needsLookup("g1", plain, nowMs = t0 + ExitCountryStore.TTL_MS - 1))
        assertTrue(ExitCountryStore.needsLookup("g1", plain, nowMs = t0 + ExitCountryStore.TTL_MS))
        assertTrue(ExitCountryStore.needsLookup("g1", plain, nowMs = t0 - 1))
        // Previous flag remains available while the background refresh runs.
        assertEquals("DE", ExitCountryStore.loadCountry("g1", plain))
    }

    @Test
    fun `pruneOverflow removes oldest entries and removeAllServer clears stored countries`() {
        ExitCountryStore.save("k1", "DE", nowMs = 100L)
        ExitCountryStore.save("k2", "NL", nowMs = 200L)
        ExitCountryStore.save("k3", "FI", nowMs = 300L)
        ExitCountryStore.pruneOverflow(keepKey = "k3", maxEntries = 2)

        assertNull(ExitCountryStore.loadByKey("k1"))
        assertNotNull(ExitCountryStore.loadByKey("k2"))
        assertNotNull(ExitCountryStore.loadByKey("k3"))

        MmkvManager.removeAllServer()
        assertTrue(exitCountryValues.isEmpty())
    }

    @Test
    fun `changing nextProfile or PROXYCHAIN hop address under the same remarks invalidates cached country`() {
        // 1. Subscription nextProfile changes its server address while keeping remarks = "ExitHop".
        val exitV1 = vless(remarks = "ExitHop", server = "203.0.113.10", subscriptionId = "sub-exit")
        val node = vless(remarks = "Без флага", server = "203.0.113.1", subscriptionId = "sub-main")
        mainValues["SUB_IDS"] = """["sub-main","sub-exit"]"""
        mainValues["SUB_SERVERS_sub-main"] = """["node-1"]"""
        mainValues["SUB_SERVERS_sub-exit"] = """["exit-1"]"""
        subValues["sub-main"] = JsonUtil.toJson(com.v2ray.ang.dto.entities.SubscriptionItem(remarks = "Main", nextProfile = "ExitHop"))
        subValues["sub-exit"] = JsonUtil.toJson(com.v2ray.ang.dto.entities.SubscriptionItem(remarks = "Exit"))
        profileValues["node-1"] = JsonUtil.toJson(node)
        profileValues["exit-1"] = JsonUtil.toJson(exitV1)

        val keyV1 = requireNotNull(ExitCountryStore.serverKeyFor("node-1", node))
        ExitCountryStore.save(keyV1, "DE", nowMs = 10_000L)
        assertEquals("DE", ExitCountryStore.loadCountry("node-1", node))
        assertFalse(ExitCountryStore.needsLookup("node-1", node, nowMs = 11_000L))

        // Mutate ExitHop's address without renaming it.
        profileValues["exit-1"] = JsonUtil.toJson(exitV1.copy(server = "203.0.113.20"))
        assertNull(ExitCountryStore.loadCountry("node-1", node))
        assertTrue(ExitCountryStore.needsLookup("node-1", node, nowMs = 12_000L))

        // 2. Explicit PROXYCHAIN hop changes its address while keeping remarks = "ExitHop".
        val entry = vless(remarks = "EntryHop", server = "203.0.113.5", subscriptionId = "sub-exit")
        val chain = ProfileItem.create(EConfigType.PROXYCHAIN).apply {
            remarks = "Цепочка"
            subscriptionId = "sub-exit"
            proxyChainProfileList = listOf("EntryHop", "ExitHop")
        }
        mainValues["SUB_SERVERS_sub-exit"] = """["exit-1","entry-1","chain-1"]"""
        profileValues["entry-1"] = JsonUtil.toJson(entry)
        profileValues["chain-1"] = JsonUtil.toJson(chain)

        val chainKeyV1 = requireNotNull(ExitCountryStore.serverKeyFor("chain-1", chain))
        ExitCountryStore.save(chainKeyV1, "FI", nowMs = 20_000L)
        assertEquals("FI", ExitCountryStore.loadCountry("chain-1", chain))

        profileValues["exit-1"] = JsonUtil.toJson(exitV1.copy(server = "203.0.113.30"))
        assertNull(ExitCountryStore.loadCountry("chain-1", chain))
        assertTrue(ExitCountryStore.needsLookup("chain-1", chain, nowMs = 21_000L))
    }

    @Test
    fun `batch resolver caches null nextProfile so subscription is decoded once per group`() {
        var subReads = 0
        var remarkReads = 0
        val resolver = ExitCountryBatchResolver(
            decodeSub = { subReads++; null },
            resolveEntryByRemarks = { remarkReads++; null },
        )
        repeat(50) {
            assertNull(resolver.nextProfile("sub-without-chain"))
        }
        assertEquals(1, subReads)
        assertEquals(0, remarkReads)

        repeat(10) {
            assertNull(resolver.resolveByRemarks("MissingHop"))
        }
        assertEquals(1, remarkReads)
    }

    @Test
    fun `live exit country tracker preserves newer broadcast over stale read and clears edited server`() {
        val tracker = com.v2ray.ang.vm.LiveExitCountryTracker()

        // 1. Fresh broadcast ("NL") arriving during a read that loaded stale ("DE") wins.
        val rev1 = tracker.snapshotRevision()
        tracker.record("g1", "NL")
        assertEquals("NL", tracker.mergeSingle("g1", loaded = "DE", sinceRevision = rev1))

        // 2. Concurrent group load sees updates recorded after its snapshot revision.
        val rev2 = tracker.snapshotRevision()
        tracker.record("g2", "FI")
        assertEquals(mapOf("g2" to "FI"), tracker.updatesSince(rev2))

        // 3. No broadcast during handover after server edit: loaded null is preserved (old flag does not stick).
        val rev3 = tracker.snapshotRevision()
        assertNull(tracker.mergeSingle("g1", loaded = null, sinceRevision = rev3))
    }

    companion object {
        @BeforeAll
        @JvmStatic
        fun initializeHandles() {
            MmkvTestStorage.ensureInitialized()
        }
    }
}
