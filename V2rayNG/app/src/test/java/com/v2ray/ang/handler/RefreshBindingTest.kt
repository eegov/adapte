package com.v2ray.ang.handler

import com.v2ray.ang.AppConfig
import com.v2ray.ang.core.CoreOutboundBuilder
import com.v2ray.ang.core.CoreServiceManager.RunningVpn
import com.v2ray.ang.dto.RunningProfile
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.dto.entities.SubscriptionItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.service.AutoTierScope
import com.v2ray.ang.ui.mobile.main.AutoTierMode
import com.v2ray.ang.vm.readAutoTierView
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.whenever

class RefreshBindingTest {
    private val active = ProfileItem(
        configType = EConfigType.VLESS, subscriptionId = "main", server = "edge.example",
        serverPort = "443", password = "key1", remarks = "same", network = "tcp", security = "reality", sni = "edge.example",
    )
    private val rotated = active.copy(password = "key2")
    private val other = active.copy(server = "other.example", password = "unrelated")
    private val fingerprint = AutoTierScope.fingerprint(active)

    @BeforeEach
    fun setup() {
        MmkvTestStorage.resetAndBind()
        MmkvManager.encodeSubscription("main", SubscriptionItem(remarks = "main"))
        MmkvManager.encodeServerConfig("live", active)
    }

    private fun replace(vararg profiles: Pair<String, ProfileItem>): RefreshBinding {
        MmkvManager.saveServerProfiles(linkedMapOf(*profiles), emptyMap(), "main", false)
        return requireNotNull(MmkvManager.refreshFor("live", fingerprint))
    }

    private fun commit(binding: RefreshBinding, id: String, candidate: ProfileItem) =
        MmkvManager.replaceSelectionIfCurrent("live", active, id, candidate, binding)

    @Test
    fun `a single successor cannot claim one endpoint and another nodes credential`() {
        for ((id, item) in listOf("live" to active, "b" to other)) {
            setup()
            MmkvManager.encodeServerConfig("b", other)
            MmkvManager.setSelectServer(id)
            val candidate = other.copy(password = active.password)
            MmkvManager.saveServerProfiles(mapOf("c" to candidate), emptyMap(), "main", false)
            val binding = requireNotNull(MmkvManager.refreshFor(id, AutoTierScope.fingerprint(item)))
            assertNull(binding.target)
        }
    }

    @Test
    fun `real Hysteria and Masque planning never mutates the source of a rotation`() {
        for (type in listOf(EConfigType.HYSTERIA2, EConfigType.MASQUE)) {
            setup()
            val old = active.copy(configType = type, network = null, alpn = null, security = null, secretKey = "old")
            val original = old.copy()
            val next = old.copy(password = "next", secretKey = "next")
            val incoming = next.copy()
            MmkvManager.encodeServerConfig("live", old)
            requireNotNull(CoreOutboundBuilder.plan(old))
            assertEquals(original, old)
            MmkvManager.saveServerProfiles(mapOf("new" to next), emptyMap(), "main", false)
            assertEquals(incoming, next)
            val binding = requireNotNull(MmkvManager.refreshFor("live", AutoTierScope.fingerprint(original)))
            assertEquals("new", binding.target)
            assertTrue(MmkvManager.replaceSelectionIfCurrent("live", original, "new", incoming, binding))
        }
    }

    @Test
    fun `disabled IPv6 retains the session but imports fresh addresses and DNS for later use`() {
        for (type in listOf(EConfigType.WIREGUARD, EConfigType.MASQUE)) {
            setup()
            val old = active.copy(configType = type, secretKey = "example", localAddress = "192.0.2.1,2001:db8::1",
                remoteDNS = "192.0.2.2,2001:db8::2")
            val next = old.copy(localAddress = "192.0.2.1,2001:db8::3", remoteDNS = "192.0.2.2,2001:db8::4")
            MmkvManager.encodeServerConfig("live", old)
            MmkvManager.encodeSettings(AppConfig.PREF_IPV6_ENABLED, false)
            assertTrue(SubscriptionRefresh.equivalent(old, next))
            MmkvManager.saveServerProfiles(mapOf("new" to next), emptyMap(), "main", false)
            val saved = requireNotNull(MmkvManager.decodeServerConfig("live"))
            assertEquals(next, saved)
            val binding = requireNotNull(MmkvManager.refreshFor("live", AutoTierScope.fingerprint(old)))
            assertTrue(MmkvManager.replaceSelectionIfCurrent("live", old, "live", saved, binding))
            MmkvManager.encodeSettings(AppConfig.PREF_IPV6_ENABLED, true)
            assertFalse(SubscriptionRefresh.equivalent(old, saved))
            assertTrue(SubscriptionRefresh.equivalent(next, saved))
        }
    }

    @Test
    fun `cold start with the prior snapshot cannot clear a same GUID update`() {
        val fresh = active.copy(localAddress = "192.0.2.1")
        val binding = replace("import" to fresh)
        assertEquals("live", binding.target)
        assertFalse(MmkvManager.acknowledgeStart("live", active))
        assertEquals(binding, MmkvManager.refreshFor("live", fingerprint))
        assertTrue(commit(binding, "live", fresh))
        assertNull(MmkvManager.refreshFor("live", fingerprint))
    }

    @Test
    fun `starting fresh after a refresh clears the old origin before the next rotation`() {
        val fresh = active.copy(localAddress = "192.0.2.1")
        replace("import" to fresh)
        assertTrue(MmkvManager.acknowledgeStart("live", fresh))
        assertNull(MmkvManager.refreshFor("live", fingerprint))
        MmkvManager.saveServerProfiles(mapOf("new" to rotated), emptyMap(), "main", false)
        val binding = requireNotNull(MmkvManager.refreshFor("live", AutoTierScope.fingerprint(fresh)))
        assertNull(MmkvManager.refreshFor("live", fingerprint))
        assertEquals("new", binding.target)
        assertTrue(MmkvManager.replaceSelectionIfCurrent("live", fresh, "new", rotated, binding))
    }

    @Test
    fun `second response before startup confirmation follows the launched intermediate snapshot`() {
        val fresh = active.copy(localAddress = "192.0.2.1")
        replace("import" to fresh)
        val stale = replace("new" to rotated)
        val started = AutoTierScope.fingerprint(fresh)
        assertNull(MmkvManager.refreshFor("live", started))
        assertFalse(MmkvManager.acknowledgeStart("live", fresh))
        val binding = requireNotNull(MmkvManager.refreshFor("live", started))
        assertNull(MmkvManager.refreshFor("live", fingerprint))
        assertEquals("new", binding.target)
        assertFalse(commit(stale, "new", rotated))
        assertTrue(MmkvManager.replaceSelectionIfCurrent("live", fresh, "new", rotated, binding))
    }

    @Test
    fun `identical replay while starting keeps only the displaced snapshot and latest revision`() {
        val fresh = active.copy(localAddress = "192.0.2.1")
        replace("import" to fresh)
        val before = replace("new" to rotated)
        val replay = replace("again" to rotated)
        assertNull(replay.intermediate?.intermediate)
        assertNotEquals(before.revision, replay.revision)
        assertFalse(MmkvManager.acknowledgeStart("live", fresh))
        val started = requireNotNull(MmkvManager.refreshFor("live", AutoTierScope.fingerprint(fresh)))
        assertEquals("new", started.target)
        assertNull(started.intermediate)
        assertTrue(MmkvManager.replaceSelectionIfCurrent("live", fresh, "new", rotated, started))
        assertFalse(MmkvManager.acknowledgeStart("live", fresh))
        assertNull(MmkvManager.refreshFor("live", AutoTierScope.fingerprint(fresh)))
    }

    @Test
    fun `startup follows the selected row even if it was not the prior successor`() {
        val first = replace("fallback" to other, "successor" to rotated)
        assertEquals("fallback", first.selection)
        assertEquals("successor", first.target)
        val changed = other.copy(password = "another")
        val stale = replace("next" to changed, "same" to rotated)
        assertEquals("successor", stale.target)
        assertFalse(MmkvManager.acknowledgeStart("fallback", other))
        val binding = requireNotNull(MmkvManager.refreshFor("fallback", AutoTierScope.fingerprint(other)))
        assertEquals("next", binding.target)
        assertFalse(MmkvManager.acknowledgeStart("live", active))
        assertFalse(commit(stale, "successor", rotated))
        assertTrue(MmkvManager.replaceSelectionIfCurrent("fallback", other, "next", changed, binding))
    }

    @Test
    fun `stale retry wrong snapshot and later manual choice cannot promote a displaced start`() {
        val fresh = active.copy(localAddress = "192.0.2.1")
        replace("import" to fresh)
        val current = replace("new" to rotated, "spare" to other)
        assertFalse(MmkvManager.acknowledgeStart("live", fresh, retry = true))
        assertFalse(MmkvManager.acknowledgeStart("live", other))
        assertEquals(current, MmkvManager.refreshFor("live", fingerprint))
        MmkvManager.setSelectServer("spare")
        assertFalse(MmkvManager.acknowledgeStart("live", fresh))
        assertNull(MmkvManager.refreshFor("live", AutoTierScope.fingerprint(fresh)))
        assertEquals("spare", MmkvManager.getSelectServer())
    }

    @Test
    fun `both unique renames discard measurements regardless of selection and order`() {
        MmkvManager.encodeServerConfig("b", other)
        MmkvManager.encodeServerTestDelayMillis("live", 45L, "HTTP", "OK", null)
        MmkvManager.encodeServerTestDelayMillis("b", 81L, "HTTP", "OK", null)
        val binding = replace("newB" to other.copy(remarks = "two"), "newA" to active.copy(remarks = "one"))
        assertEquals("newA", binding.target)
        assertNull(MmkvManager.decodeServerAffiliationInfo("newA"))
        assertNull(MmkvManager.decodeServerAffiliationInfo("newB"))
    }

    @Test
    fun `rejection belongs to the current publication and cannot be committed as an alternative`() {
        val stale = replace("first" to rotated)
        val current = replace("new" to rotated, "spare" to other)
        assertFalse(MmkvManager.rejectRefresh(stale))
        assertTrue(MmkvManager.rejectRefresh(current))
        val retry = requireNotNull(MmkvManager.refreshFor("live", fingerprint))
        assertNull(retry.target)
        assertFalse(commit(retry, "first", rotated))
        assertTrue(commit(retry, "spare", other))
    }

    @Test
    fun `a failed rotation stays excluded on identical import but another key can recover while pinned`() {
        val running = RunningProfile("live", vpnFingerprint = fingerprint)
        val settings = AutoTierSettings(groupIds = listOf("main"))
        AutoTierSettings.saveDraft(settings)
        val first = replace("first" to rotated, "spare" to other)
        assertTrue(MmkvManager.rejectRefresh(first))
        val retry = replace("repeat" to rotated, "same" to other)
        assertEquals("first", retry.rejected)
        assertEquals(listOf("spare"), AutoTierScope.groupsForReplacement(settings, "main", "live", retry.rejected)
            ?.single()?.profiles)
        assertEquals(AutoTierMode.AUTO, readAutoTierView(running).mode)
        AutoTierSettings.setPaused(true)
        assertEquals(AutoTierMode.PINNED, readAutoTierView(running).mode)
        val newer = replace("third" to rotated.copy(password = "next"), "same" to other)
        assertEquals("third", newer.target)
        assertNull(newer.rejected)
        assertFalse(MmkvManager.acknowledgeStart("third", rotated))
        assertEquals(newer, MmkvManager.refreshFor("live", fingerprint))
        assertTrue(MmkvManager.acknowledgeStart("third", rotated.copy(password = "next")))
        assertNull(MmkvManager.refreshFor("live", fingerprint))
    }

    @Test
    fun `failed publication restores data overwritten under an existing GUID`() {
        MmkvManager.encodeServerTestDelayMillis("live", -1L, "HTTP", "TIMEOUT", "saved")
        val saved = MmkvManager.decodeServerAffiliationInfo("live")
        val equivalent = active.copy(localAddress = "192.0.2.1")
        assertTrue(SubscriptionRefresh.equivalent(active, equivalent))
        whenever(MmkvTestStorage.main.encode("SUB_SERVERS_main", "[\"live\"]")).thenReturn(false)
        assertThrows(ProfileStorageException::class.java) {
            MmkvManager.saveServerProfiles(mapOf("new" to equivalent), emptyMap(), "main", false)
        }
        assertEquals(active, MmkvManager.decodeServerConfig("live"))
        assertEquals(saved, MmkvManager.decodeServerAffiliationInfo("live"))
        assertNull(MmkvManager.refreshFor("live", fingerprint))
    }

    @Test
    fun `failed selection publication restores the test fence and previous result`() {
        val revision = MmkvManager.testRevision()
        MmkvManager.encodeServerTestDelayMillis("live", 45L, "HTTP", "OK", "before")
        org.mockito.Mockito.doReturn(false).`when`(MmkvTestStorage.main).encode("SELECTED_SERVER", "changed")
        assertThrows(ProfileStorageException::class.java) {
            MmkvManager.saveServerProfiles(mapOf("changed" to rotated), emptyMap(), "main", false)
        }
        assertEquals("before", MmkvManager.decodeServerAffiliationInfo("live")?.runId)
        assertTrue(MmkvManager.encodeServerTestDelayMillis("live", 55L, "HTTP", "OK", "after", revision))
    }

    @Test
    fun `upstream name fallback is independent of the confirmed rotation`() {
        val binding = replace("first" to other, "second" to rotated)
        assertEquals("first", MmkvManager.getSelectServer())
        assertEquals("second", binding.target)
        assertNull(MmkvManager.refreshFor("live", AutoTierScope.fingerprint(rotated)))
        assertFalse(commit(binding, "first", other))
        assertTrue(commit(binding, "second", rotated))
        assertFalse(commit(binding, "second", rotated))
        assertEquals("second", MmkvManager.getSelectServer())
    }

    @Test
    fun `a newer publication or explicit reselection invalidates an in-flight candidate`() {
        val first = replace("new" to rotated)
        val second = replace("again" to rotated)
        assertNotEquals(first.revision, second.revision)
        assertEquals("new", second.target)
        assertFalse(commit(first, "new", rotated))
        MmkvManager.setSelectServer("new")
        assertFalse(commit(second, "new", rotated))
    }

    @Test
    fun `address change requires a unique credential and no competing match`() {
        val moved = active.copy(server = "moved.example")
        assertEquals("moved", replace("moved" to moved).target)
        setup()
        MmkvManager.encodeServerConfig("shared", active.copy(remarks = "another", server = "shared.example"))
        assertNull(replace("moved" to moved).target)
        setup()
        assertNull(replace("one" to rotated, "two" to rotated.copy(password = "key3")).target)
        setup()
        assertNull(replace("one" to other).target)
    }

    @Test
    fun `rename preserves the session probe but clears latency and imports fresh metadata`() {
        val renamed = active.copy(remarks = "renamed")
        val run = RunningVpn("live", active, """{"inbounds":[],"outbounds":[{"tag":"proxy"}],"routing":{"rules":[]}}""")
            .start(listOf("main"), null, { throw it }) {}
        MmkvManager.encodeServerTestDelayMillis("live", 45L, "HTTP", "OK", null)
        val binding = replace("new" to renamed)
        assertTrue(SubscriptionRefresh.equivalent(run.config, renamed))
        val next = run.rebind("new", renamed, null)
        assertSame(run.activeProbe, next.activeProbe)
        assertSame(run.content, next.content)
        assertTrue(commit(binding, "new", renamed))
        assertNull(MmkvManager.decodeServerAffiliationInfo("new"))
        assertEquals(renamed, MmkvManager.decodeServerConfig("new"))
    }

    @Test
    fun `displaced view follows enabled groups and pin without borrowing a selection`() {
        val running = RunningProfile("live", vpnFingerprint = fingerprint, displayName = active.remarks)
        AutoTierSettings.saveDraft(AutoTierSettings(groupIds = listOf("main")))
        val binding = replace("fallback" to other)
        assertNull(binding.target)
        assertEquals(AutoTierMode.AUTO, readAutoTierView(running).mode)
        AutoTierSettings.setPaused(true)
        assertEquals(AutoTierMode.PINNED, readAutoTierView(running).mode)
        AutoTierSettings.saveDraft(AutoTierSettings(groupIds = emptyList()))
        assertEquals(AutoTierMode.OFF, readAutoTierView(running).mode)
        MmkvManager.acknowledgeStart("fallback", other)
        assertNull(MmkvManager.refreshFor("live", fingerprint))
    }

    @Test
    fun `failed selection write rolls back index binding and fresh payload`() {
        whenever(MmkvTestStorage.main.encode("SELECTED_SERVER", "new")).thenReturn(false)
        MmkvManager.setSelectServer("live")
        assertThrows(ProfileStorageException::class.java) { replace("new" to rotated) }
        assertEquals("live", MmkvManager.getSelectServer())
        assertEquals(listOf("live"), MmkvManager.decodeServerList("main"))
        assertEquals(active, MmkvManager.decodeServerConfig("live"))
        assertNull(MmkvManager.decodeServerConfig("new"))
        assertNull(MmkvManager.refreshFor("live", fingerprint))
    }

    @Test
    fun `stale probe cannot commit across edit or deletion of target`() {
        val binding = replace("fallback" to other)
        MmkvManager.encodeServerConfig("fallback", rotated)
        assertFalse(commit(binding, "fallback", other))
        MmkvManager.encodeServerList(mutableListOf(), "main")
        assertFalse(commit(binding, "fallback", rotated))
    }
}
