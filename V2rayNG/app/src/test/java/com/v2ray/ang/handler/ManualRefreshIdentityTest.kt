package com.v2ray.ang.handler

import android.util.Log
import com.v2ray.ang.core.CoreOutboundBuilder
import com.v2ray.ang.dto.SubscriptionUpdateResult
import com.v2ray.ang.dto.entities.ServersCache
import com.v2ray.ang.dto.entities.SubscriptionItem
import com.v2ray.ang.fmt.VlessFmt
import com.v2ray.ang.service.runSubscriptionUpdateBatch
import com.v2ray.ang.ui.mobile.main.ServerSortMode
import com.v2ray.ang.ui.mobile.main.component.buildServerRowUiModel
import com.v2ray.ang.ui.mobile.main.sortServerRows
import com.v2ray.ang.util.Base64Util
import com.v2ray.ang.util.JsonUtil
import com.v2ray.ang.util.Utils
import com.v2ray.ang.vm.runManualSubscriptionUpdate
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.doAnswer

class ManualRefreshIdentityTest {
    private val extra = """{"noGRPCHeader":true,"xmux":{"maxConcurrency":"2-4"}}"""
    private val vless = "vless://00000000-0000-4000-8000-000000000001@node.example:443" +
        "?security=reality&sni=site.example&fp=chrome&pbk=test&sid=0123&spx=%2F"

    private fun groupA(json: String) = (1..3).map {
        "$vless&type=xhttp&path=%2Fa$it&mode=auto&extra=${Utils.encodeURIComponent(json)}#node$it"
    } + listOf("$vless&type=tcp#node1", "$vless&type=grpc&serviceName=test#node1")

    @BeforeEach
    fun setup() {
        MmkvTestStorage.resetAndBind()
        for (group in listOf("A", "B")) MmkvManager.encodeSubscription(group, SubscriptionItem(remarks = group, url = "https://local.invalid/$group"))
    }

    private fun update(group: String, lines: List<String>): List<String> {
        val body = Base64Util.encode(lines.joinToString("\n"))
        mockStatic(Log::class.java).use {
            val result = runManualSubscriptionUpdate(group, MmkvManager::decodeSubscriptions, {
                assertEquals(group, it.guid)
                AngConfigManager.applySubscriptionUpdate(it, body)
            }) { _, _ -> }
            assertEquals(lines.size, result.configCount)
        }
        return MmkvManager.decodeServerList(group)
    }

    private fun profile(id: String) = requireNotNull(MmkvManager.decodeServerConfig(id))

    private fun byLatency(ids: List<String>) = sortServerRows(ids.map {
        val delay = MmkvManager.decodeServerAffiliationInfo(it)?.testDelayMillis ?: 0L
        buildServerRowUiModel(ServersCache(it, profile(it), delay), "")
    }, ServerSortMode.LATENCY, reversed = false).map { it.guid }

    @Test
    fun `manual refresh retains all transports through reordered replies and latency sorting`() {
        val a = groupA(extra)
        val b = (1..169).map { "hysteria2://test@b$it.example:443?sni=site.example#node$it" }
        val ids = update("A", a)
        ids.forEachIndexed { index, id -> MmkvManager.encodeServerTestDelayMillis(id, 50L - index, "HTTP", "OK", null) }
        MmkvManager.setSelectServer(ids.first())
        assertEquals(ids.reversed(), byLatency(ids))
        assertEquals(ids.sortedBy { profile(it).remarks }, byLatency(update("A", a)))
        assertTrue(ids.all { MmkvManager.decodeServerAffiliationInfo(it) == null })
        assertEquals(ids.reversed(), update("A", a.reversed()))
        assertEquals(ids.first(), MmkvManager.getSelectServer())
        val backup = update("B", b)
        MmkvManager.setSelectServer(backup[80])
        assertEquals(backup, update("B", b))
        assertEquals(backup[80], MmkvManager.getSelectServer())
        assertEquals(ids, update("A", a))
        assertEquals(backup[80], MmkvManager.getSelectServer())
    }

    @Test
    fun `formatting XHTTP extra alone preserves the session and clears latency`() {
        val ids = update("A", groupA(extra))
        val active = ids.first()
        val snapshot = profile(active)
        MmkvManager.setSelectServer(active)
        MmkvManager.encodeServerTestDelayMillis(active, 62L, "HTTP", "OK", null)
        val formatted = groupA("""{"xmux": {"maxConcurrency":"2-4"}, "noGRPCHeader":true}""")
        val parsed = requireNotNull(VlessFmt.parse(formatted.first()))
        assertNotEquals(snapshot.xhttpExtra, parsed.xhttpExtra)
        assertEquals(JsonUtil.parseString(JsonUtil.toJson(requireNotNull(CoreOutboundBuilder.convert(snapshot)))),
            JsonUtil.parseString(JsonUtil.toJson(requireNotNull(CoreOutboundBuilder.convert(parsed)))))
        assertEquals(ids, update("A", formatted))
        assertEquals(active, MmkvManager.getSelectServer())
        assertEquals(parsed.xhttpExtra, profile(active).xhttpExtra)
        assertTrue(SubscriptionRefresh.equivalent(snapshot, profile(active)))
        assertNull(MmkvManager.decodeServerAffiliationInfo(active))
        MmkvManager.setSelectServer(ids[1])
        assertEquals(ids, update("A", formatted))
        assertEquals(ids[1], MmkvManager.getSelectServer())
    }

    @Test
    fun `background refresh keeps four equivalent VLESS and one Hysteria plus the VLESS control`() = runBlocking {
        val a = groupA(extra).take(4).map { it.replace("&spx=%2F", "") } + "hysteria2://test@hy.example:443?sni=site.example#five"
        val b = (1..169).map { "$vless&type=tcp#control$it" }
        val ids = update("A", a)
        val control = update("B", b)
        MmkvManager.encodeServerTestDelayMillis(control.first(), -1L, "TCP", "ERROR", "old")
        MmkvManager.setSelectServer(ids.first())
        ids.forEach { MmkvManager.encodeServerTestDelayMillis(it, 60L, "HTTP", "OK", null) }
        val replies = mapOf("A" to a.map { line ->
            line.replace("sid=0123", "sid=0123&spx=")
        }, "B" to b)
        val completed = mutableListOf<String>()
        mockStatic(Log::class.java).use {
            runSubscriptionUpdateBatch(
                listOf("A", "B"), true, MmkvManager::decodeSubscription, { true }, { false }, { false }, { false },
                updateSubscription = { group ->
                    val body = Base64Util.encode(replies.getValue(group.guid).joinToString("\n"))
                    AngConfigManager.applySubscriptionUpdate(group, body)
                },
                onFilteredEmpty = { _, _, _ -> error("filtered") },
                onUpdateSucceeded = { group, _ -> completed.add(group.guid) },
                testServers = { error("test") }, removeInvalidServers = { error("remove") }, sortServers = { error("sort") },
            )
        }
        assertEquals(listOf("A", "B"), completed)
        assertEquals(ids, MmkvManager.decodeServerList("A"))
        assertTrue(ids.all { MmkvManager.decodeServerAffiliationInfo(it) == null })
        assertNull(MmkvManager.decodeServerAffiliationInfo(control.first()))
        assertEquals(control, MmkvManager.decodeServerList("B"))
        assertEquals(ids.first(), MmkvManager.getSelectServer())
    }

    @Test
    fun `identical linked update and sid rotation fence late tests without touching the control group`() {
        val lines = groupA(extra).take(4) + "hysteria2://test@hy.example:443?sni=site.example#five"
        val control = update("B", listOf("$vless&type=tcp#control")).single()
        val sub = requireNotNull(MmkvManager.decodeSubscription("A"))
        sub.nextProfile = control
        MmkvManager.encodeSubscription("A", sub)
        val ids = update("A", lines)
        val before = MmkvManager.testRevision()
        for (id in ids + control) {
            MmkvManager.encodeServerTestDelayMillis(id, -1L, "HTTP", "TIMEOUT", "old", before)
        }
        val saved = MmkvManager.decodeServerAffiliationInfo(control)
        assertEquals(ids, update("A", lines))
        assertFalse(MmkvManager.acceptsTest("A", before))
        assertTrue(MmkvManager.acceptsTest("B", before))
        assertEquals(listOf(control), MmkvManager.currentTestGuids(ids + control, before))
        assertNull(MmkvManager.remainingTestGuids("A", emptySet(), before))
        assertEquals(setOf(control), MmkvManager.remainingTestGuids("", (ids + control).toSet(), before))
        assertEquals(setOf(control), MmkvManager.remainingTestGuids("B", setOf(control), before))
        assertEquals(saved, MmkvManager.decodeServerAffiliationInfo(control))
        assertTrue(ids.all { MmkvManager.decodeServerAffiliationInfo(it) == null })
        assertFalse(MmkvManager.encodeServerTestDelayMillis(ids.last(), 99, "TCP", "OK", "old", before))
        assertTrue(MmkvManager.encodeServerTestDelayMillis(control, 24, "TCP", "OK", "old", before))
        val next = MmkvManager.testRevision()
        ids.forEach { MmkvManager.encodeServerTestDelayMillis(it, 30, "HTTP", "OK", null, next) }
        MmkvManager.clearAllTestDelayResults(ids, before)
        assertTrue(ids.all { MmkvManager.decodeServerAffiliationInfo(it)?.testDelayMillis == 30L })
        val rotated = update("A", lines.map { it.replace("sid=0123", "sid=abcd") })
        assertEquals(ids.last(), rotated.last())
        assertNotEquals(ids.first(), rotated.first())
        assertTrue(rotated.all { MmkvManager.decodeServerAffiliationInfo(it) == null })
        assertFalse(MmkvManager.encodeServerTestDelayMillis(ids.first(), 50, "HTTP", "OK", null, next))
        assertFalse(MmkvManager.encodeServerTestDelayMillis(ids.last(), 50, "HTTP", "OK", null, next))
        assertEquals(24L, MmkvManager.decodeServerAffiliationInfo(control)?.testDelayMillis)
    }

    @Test
    fun `background download failure keeps the control and a post-update test survives late replies`() = runBlocking {
        val lines = groupA(extra).take(4) + "hysteria2://test@hy.example:443?sni=site.example#five"
        val ids = update("A", lines)
        val control = update("B", listOf("$vless&type=tcp#control")).single()
        val previous = MmkvManager.testRevision()
        (ids + control).forEach { MmkvManager.encodeServerTestDelayMillis(it, 88, "TCP", "OK", "old", previous) }
        val body = Base64Util.encode(lines.joinToString("\n"))
        mockStatic(Log::class.java).use {
            runSubscriptionUpdateBatch(
                listOf("B", "A"), true, MmkvManager::decodeSubscription, { true }, { true }, { false }, { false },
                updateSubscription = { group ->
                    if (group.guid == "B") SubscriptionUpdateResult(failureCount = 1)
                    else AngConfigManager.applySubscriptionUpdate(group, body)
                },
                onFilteredEmpty = { _, _, _ -> error("filtered") },
                testServers = { group ->
                    assertEquals("A", group.guid)
                    val revision = MmkvManager.testRevision()
                    ids.forEach { id ->
                        assertNull(MmkvManager.decodeServerAffiliationInfo(id))
                        assertTrue(MmkvManager.encodeServerTestDelayMillis(id, 37, "HTTP", "OK", null, revision))
                        assertFalse(MmkvManager.encodeServerTestDelayMillis(id, -1, "HTTP", "TIMEOUT", null, previous))
                    }
                },
                removeInvalidServers = { error("remove") }, sortServers = { error("sort") },
            )
        }
        assertTrue(ids.all { MmkvManager.decodeServerAffiliationInfo(it)?.testDelayMillis == 37L })
        assertEquals("old", MmkvManager.decodeServerAffiliationInfo(control)?.runId)
    }

    @Test
    fun `a refresh during background testing protects the new order and failed result from old cleanup`() = runBlocking {
        val lines = groupA(extra).take(3)
        val ids = update("A", lines)
        runSubscriptionUpdateBatch(
            listOf("A"), false, MmkvManager::decodeSubscription, { false }, { true }, { true }, { true },
            updateSubscription = { error("unexpected download") },
            onFilteredEmpty = { _, _, _ -> error("filtered") },
            testServers = {
                assertFalse(Thread.holdsLock(MmkvTestStorage.main))
                assertEquals(ids, update("A", lines))
                ids.zip(listOf(-1L, 70L, 30L)).forEach { (id, delay) ->
                    MmkvManager.encodeServerTestDelayMillis(id, delay, "HTTP", "OK", "new")
                }
            },
            removeInvalidServers = { AngConfigManager.removeInvalidServer(it.guid, it.revision) },
            sortServers = { AngConfigManager.sortByTestResultsForSub(it.guid, it.revision) },
        )
        assertEquals(ids, MmkvManager.decodeServerList("A"))
        assertEquals("new", MmkvManager.decodeServerAffiliationInfo(ids.first())?.runId)
        assertTrue(MmkvManager.decodeServerConfig(ids.first()) != null)
    }

    @Test
    fun `a failed optional sort preserves the index and lets the batch finish`() = runBlocking {
        val ids = update("A", groupA(extra).take(2))
        var attempted = false
        var finished = false
        doAnswer {
            attempted = true
            false
        }.`when`(MmkvTestStorage.main).encode("SUB_SERVERS_A", JsonUtil.toJson(ids.reversed()))

        mockStatic(Log::class.java).use {
            runSubscriptionUpdateBatch(
                listOf("A"), false, MmkvManager::decodeSubscription, { false }, { true }, { false }, { true },
                updateSubscription = { error("unexpected download") },
                onFilteredEmpty = { _, _, _ -> error("filtered") },
                testServers = { test ->
                    ids.zip(listOf(70L, 30L)).forEach { (id, delay) ->
                        MmkvManager.encodeServerTestDelayMillis(id, delay, "HTTP", "OK", "run", test.revision)
                    }
                },
                removeInvalidServers = { error("unexpected removal") },
                sortServers = { AngConfigManager.sortByTestResultsForSub(it.guid, it.revision) },
                onFinished = { finished = true },
            )
        }
        assertTrue(attempted)
        assertTrue(finished)
        assertEquals(ids, MmkvManager.decodeServerList("A"))
    }

    @Test
    fun `both cleanup decisions read results under the refresh lock`() {
        val ids = update("A", groupA(extra).take(3))
        val last = ids.last()
        val checks = mutableListOf<Boolean>()
        doAnswer {
            checks += Thread.holdsLock(MmkvTestStorage.main)
            null
        }.`when`(MmkvTestStorage.affiliations).decodeString(last)
        AngConfigManager.removeInvalidServer("A", MmkvManager.testRevision())
        AngConfigManager.sortByTestResultsForSub("A")
        assertEquals(listOf(true, true), checks)
    }

    @Test
    fun `failed response and append leave the run and its saved status intact`() {
        val id = update("A", listOf(groupA(extra).first())).single()
        val before = MmkvManager.testRevision()
        MmkvManager.encodeServerTestDelayMillis(id, -1, "HTTP", "ERROR", "saved", before)
        val saved = MmkvManager.decodeServerAffiliationInfo(id)
        val group = MmkvManager.decodeSubscriptions().single { it.guid == "A" }
        mockStatic(Log::class.java).use {
            for (reply in listOf("", "not a subscription")) {
                assertEquals(1, AngConfigManager.applySubscriptionUpdate(group, reply).failureCount)
            }
            AngConfigManager.parseConfigViaSub(groupA(extra)[1], "A", group.subscription, append = true)
        }
        assertEquals(2, MmkvManager.decodeServerList("A").size)
        assertEquals(before, MmkvManager.testRevision())
        assertEquals(saved, MmkvManager.decodeServerAffiliationInfo(id))
    }

    @Test
    fun `real XHTTP and Reality changes cannot inherit a running GUID`() {
        val lines = groupA(extra)
        val changes = listOf(
            groupA(extra.replace("2-4", "3-5")).first(),
            groupA(extra.replace("2-4", "2-4 ")).first(),
            lines.first().replace("sid=0123", "sid=abcd"),
            lines.first().replace("a1&", "a9&"),
            lines.first().replace("mode=auto", "mode=packet-up"),
            lines.first().replace("type=xhttp", "type=grpc"),
        )
        for (changed in changes) {
            val ids = update("A", lines)
            MmkvManager.setSelectServer(ids.first())
            val refreshed = update("A", listOf(changed) + lines.drop(1))
            assertNotEquals(ids.first(), refreshed.first())
            assertEquals(ids.drop(1), refreshed.drop(1))
            assertNull(MmkvManager.decodeServerConfig(ids.first()))
        }
    }

    @Test
    fun `invalid or non-object extra stays distinct and cannot abort refresh`() {
        var ids = update("A", groupA(extra))
        for (text in listOf("invalid", "{", "[]", "null", "")) {
            val next = update("A", groupA(text))
            assertNotEquals(ids.first(), next.first())
            assertEquals(next, update("A", groupA(text)))
            ids = next
        }
    }
}
