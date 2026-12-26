package com.v2ray.ang.vm

import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.RunningProfile
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.dto.entities.SubscriptionItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.handler.AutoTierSettings
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.MmkvTestStorage
import com.v2ray.ang.service.AutoTierScope
import com.v2ray.ang.service.TierGroup
import com.v2ray.ang.ui.mobile.main.AutoTierMode
import com.v2ray.ang.ui.mobile.main.AutoTierMode.AUTO
import com.v2ray.ang.ui.mobile.main.AutoTierMode.INACTIVE_FOR_SERVER
import com.v2ray.ang.ui.mobile.main.AutoTierMode.INACTIVE_IN_MODE
import com.v2ray.ang.ui.mobile.main.AutoTierMode.OFF
import com.v2ray.ang.ui.mobile.main.AutoTierMode.PINNED
import com.v2ray.ang.util.JsonUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.whenever

class AutoTierModeModelTest {
    private val main = mutableMapOf<String, String>()
    private val subs = mutableMapOf<String, String>()
    private val profiles = mutableMapOf<String, String>()
    private val settings = mutableMapOf<String, String>()
    private val enabled = AutoTierSettings(groupIds = listOf("home", "backup"))

    @BeforeEach
    fun prepare() {
        MmkvTestStorage.resetAndBind(main, subs, profiles, settingsValues = settings)
        for ((id, servers) in mapOf("home" to listOf("a", "a2"), "backup" to listOf("b"), "other" to listOf("x"))) {
            subs[id] = JsonUtil.toJson(SubscriptionItem(remarks = id))
            setServers(id, servers)
            servers.forEach { setProfile(it, id) }
        }
        MmkvManager.encodeSubsList(mutableListOf("home", "backup", "other"))
        save(enabled)
        MmkvManager.setSelectServer("a")
    }

    private fun save(value: AutoTierSettings) {
        settings[AppConfig.PREF_AUTO_TIER_SETTINGS] = JsonUtil.toJson(value)
    }

    private fun setServers(id: String, servers: List<String>) {
        MmkvManager.encodeServerList(servers.toMutableList(), id)
    }

    private fun setProfile(
        guid: String, group: String, type: EConfigType = EConfigType.VLESS, server: String = "$guid.test"
    ) {
        profiles[guid] = JsonUtil.toJson(
            ProfileItem(configType = type, subscriptionId = group, addedTime = 1, server = server)
        )
    }

    private fun running(guid: String) =
        RunningProfile(guid, vpnFingerprint = AutoTierScope.fingerprint(MmkvManager.decodeServerConfig(guid)!!))

    private fun mode(running: RunningProfile? = null) = readAutoTierView(running).mode

    @Test
    fun firstLinkChangesTheCurrentModelWithoutRestart() = modelTest { model, seen ->
        settings.clear()
        model.refresh()
        settle()
        assertEquals(OFF, model.mode.value)
        MmkvManager.saveUserSubscription("home", SubscriptionItem(url = "https://example.invalid/sub"), false)
        model.refresh()
        settle()
        assertEquals(AUTO, model.mode.value)
        assertTrue(AUTO in seen)
    }

    @Test
    fun `a server in the selected groups is automatic both stopped and running`() {
        assertEquals(AUTO, mode())
        assertEquals(AUTO, mode(running("a")))
    }

    @Test
    fun `a server outside the selected groups is not covered`() {
        MmkvManager.setSelectServer("x")
        assertEquals(INACTIVE_FOR_SERVER, mode())
        assertEquals(INACTIVE_FOR_SERVER, mode(running("x")))
        MmkvManager.setSelectServer("missing")
        assertEquals(INACTIVE_FOR_SERVER, mode())
    }

    @Test
    fun `profile types that auto tiers skip are not covered`() {
        for (type in listOf(EConfigType.CUSTOM, EConfigType.POLICYGROUP, EConfigType.PROXYCHAIN)) {
            setProfile("a", "home", type)
            assertEquals(INACTIVE_FOR_SERVER, mode())
        }
        val dialer = ProfileItem(configType = EConfigType.VLESS, subscriptionId = "home", browserDialerMode = "OkHttp")
        profiles["a"] = JsonUtil.toJson(dialer)
        assertEquals(INACTIVE_FOR_SERVER, mode())
    }

    @Test
    fun `an entry or exit chain on the server's group removes it`() {
        subs["home"] = JsonUtil.toJson(SubscriptionItem(remarks = "home", prevProfile = "entry"))
        assertEquals(INACTIVE_FOR_SERVER, mode())
        subs["home"] = JsonUtil.toJson(SubscriptionItem(remarks = "home", nextProfile = "exit"))
        assertEquals(INACTIVE_FOR_SERVER, mode(running("a")))
        subs["home"] = JsonUtil.toJson(SubscriptionItem(remarks = "home"))
        subs["backup"] = JsonUtil.toJson(SubscriptionItem(remarks = "backup", nextProfile = "exit"))
        assertEquals(AUTO, mode())
    }

    @Test
    fun `a single server in the selected groups has nowhere to switch`() {
        setServers("home", listOf("a"))
        setServers("backup", emptyList())
        assertEquals(INACTIVE_FOR_SERVER, mode())
        setServers("backup", listOf("b"))
        assertEquals(AUTO, mode())
    }

    @Test
    fun `an active profile changed by its subscription needs a reconnect`() {
        val active = running("a")
        setProfile("a", "home", server = "new.test")
        assertEquals(INACTIVE_FOR_SERVER, mode(active))
        assertTrue(readAutoTierView(active).switching)
        assertEquals(AUTO, mode(running("a")))
        assertEquals(AUTO, mode())
    }

    @Test
    fun `a running mode without VPN wins over the server and over the stored mode`() {
        assertEquals(INACTIVE_IN_MODE, mode(RunningProfile("a")))
        assertEquals(INACTIVE_IN_MODE, mode(RunningProfile("x")))
        settings[AppConfig.PREF_MODE] = "Proxy only"
        assertEquals(INACTIVE_IN_MODE, mode())
        assertEquals(AUTO, mode(running("a")))
    }

    @Test
    fun `root mode is not covered`() {
        whenever(MmkvTestStorage.settings.decodeBool(eq(AppConfig.PREF_ROOT_MODE_ENABLE), any())).thenReturn(true)
        assertEquals(INACTIVE_IN_MODE, mode())
    }

    @Test
    fun `missing setup wins over the pause and the pause wins over inactivity`() {
        MmkvManager.setSelectServer("x")
        save(enabled.copy(paused = true))
        assertEquals(PINNED, mode())
        assertEquals(PINNED, mode(RunningProfile("a")))
        save(AutoTierSettings(paused = true))
        assertEquals(OFF, mode())
        save(AutoTierSettings(groupIds = listOf("deleted"), paused = true))
        assertEquals(OFF, mode(RunningProfile("a")))
    }

    @Test
    fun `the shared rule keeps the tier order and requires the running profile`() {
        val reversed = enabled.copy(groupIds = listOf("backup", "home"))
        assertEquals(
            listOf(TierGroup("backup", listOf("b")), TierGroup("home", listOf("a", "a2"))),
            AutoTierScope.groupsFor(reversed, "a") { true }
        )
        assertNull(AutoTierScope.groupsFor(reversed, "a") { false })
        assertNull(AutoTierScope.groupsFor(reversed, "b") { true })
    }

    /** Runs the model on one thread. Real time only passes in [delay], which the settle tests need. */
    private fun modelTest(
        store: (Boolean) -> Unit = { save(AutoTierSettings.load().copy(paused = it)) },
        body: suspend CoroutineScope.(AutoTierModeModel, MutableList<AutoTierMode?>) -> Unit
    ) = runBlocking {
        val owner = CoroutineScope(coroutineContext + Job())
        val model = AutoTierModeModel(owner, Dispatchers.Unconfined, store = store, onFailure = {})
        val seen = mutableListOf<AutoTierMode?>()
        owner.launch(Dispatchers.Unconfined) { model.mode.collect { seen.add(it) } }
        try {
            body(model, seen)
        } finally {
            owner.cancel()
        }
    }

    private suspend fun settle() = delay(50)

    @Test
    fun `manual selection while stopped updates at once`() = modelTest { model, seen ->
        model.refresh()
        settle()
        MmkvManager.setSelectServer("x")
        model.refresh()
        settle()
        assertEquals(listOf(null, AUTO, INACTIVE_FOR_SERVER), seen)
    }

    @Test
    fun `an automatic switch and a manual restart inside the groups never flash`() = modelTest { model, seen ->
        model.runningChanged(running("a"))
        settle()
        // The daemon stores the target first. A refresh in between must keep the old text.
        MmkvManager.setSelectServer("b")
        model.refresh()
        settle()
        model.runningChanged(running("b"))
        settle()
        MmkvManager.setSelectServer("a2")
        model.refresh()
        settle()
        model.runningChanged(null)
        settle()
        model.runningChanged(running("a2"))
        settle()
        assertEquals(listOf(null, AUTO), seen)
        // Leaving the groups shows the new state once.
        MmkvManager.setSelectServer("x")
        model.refresh()
        model.runningChanged(null)
        settle()
        model.runningChanged(running("x"))
        settle()
        assertEquals(listOf(null, AUTO, INACTIVE_FOR_SERVER), seen)
    }

    @Test
    fun `a lasting difference from the running profile is shown after the settle time`() = modelTest { model, seen ->
        model.runningChanged(running("a"))
        settle()
        setProfile("a", "home", server = "new.test")
        model.refresh()
        settle()
        assertEquals(AUTO, seen.last())
        delay(AutoTierModeModel.SETTLE_MS + 200)
        assertEquals(INACTIVE_FOR_SERVER, seen.last())
    }

    @Test
    fun `a stale profile is shown at once when the service answers after the first read`() = modelTest { model, seen ->
        val stale = running("a")
        setProfile("a", "home", server = "new.test")
        model.refresh()
        settle()
        assertEquals(AUTO, seen.last())
        model.runningChanged(stale)
        settle()
        assertEquals(INACTIVE_FOR_SERVER, seen.last())
    }

    @Test
    fun `closing the screen during a write is not reported as a failure`() = runBlocking {
        val owner = CoroutineScope(coroutineContext + Job())
        var failures = 0
        val model = AutoTierModeModel(
            owner, Dispatchers.Unconfined, store = { owner.cancel() }, onFailure = { failures++ }
        )
        model.setPaused(true)
        settle()
        assertEquals(0, failures)
    }

    @Test
    fun `group and mode changes update the text`() = modelTest { model, seen ->
        model.refresh()
        settle()
        save(enabled.copy(groupIds = listOf("backup")))
        model.refresh()
        settle()
        settings[AppConfig.PREF_MODE] = "Proxy only"
        model.refresh()
        settle()
        save(AutoTierSettings())
        model.refresh()
        settle()
        assertEquals(listOf(null, AUTO, INACTIVE_FOR_SERVER, INACTIVE_IN_MODE, OFF), seen)
    }

    @Test
    fun `releasing the pause goes straight to the real state`() = modelTest { model, seen ->
        MmkvManager.setSelectServer("x")
        save(enabled.copy(paused = true))
        model.refresh()
        settle()
        model.setPaused(false)
        settle()
        assertFalse(AutoTierSettings.load().paused)
        assertEquals(listOf(null, PINNED, INACTIVE_FOR_SERVER), seen)
    }

    @Test
    fun `quick taps keep the last choice and a failed write shows the stored state`() {
        modelTest { model, seen ->
            model.refresh()
            settle()
            model.setPaused(true)
            model.setPaused(false)
            settle()
            assertFalse(AutoTierSettings.load().paused)
            assertEquals(AUTO, seen.last())
        }
        modelTest(store = { error("disk") }) { model, seen ->
            model.refresh()
            settle()
            model.setPaused(true)
            settle()
            assertEquals(listOf(null, AUTO, PINNED, AUTO), seen)
        }
    }
}
