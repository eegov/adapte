package com.v2ray.ang.handler

import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class SubscriptionIdentityTest {
    private val active = ProfileItem(configType = EConfigType.VLESS, subscriptionId = "group",
        remarks = "node", server = "node.example", serverPort = "443", password = "old", addedTime = 1L)

    @Test
    fun `refresh preserves daemon guid and exact snapshot across reordering and duplicate names`() {
        MmkvTestStorage.resetAndBind()
        val sibling = active.copy(sni = "other.example")
        MmkvManager.encodeServerConfig("live", active)
        MmkvManager.encodeServerConfig("other", sibling)
        repeat(2) { index ->
            val incoming = linkedMapOf(
                "new-$index" to sibling.copy(addedTime = 2L),
                "import-$index" to active.copy(addedTime = 3L),
            )
            MmkvManager.saveServerProfiles(incoming, emptyMap(), "group", append = false)
            assertEquals("live", MmkvManager.getSelectServer())
            assertEquals(active, MmkvManager.decodeServerConfig("live"))
            assertEquals(listOf("live", "other"), MmkvManager.decodeServerList("group"))
            assertNull(MmkvManager.decodeServerConfig("import-$index"))
        }
    }

    @Test
    fun `changed credentials cannot borrow the identity of the running server`() {
        MmkvTestStorage.resetAndBind()
        MmkvManager.encodeServerConfig("live", active)
        MmkvManager.saveServerProfiles(mapOf("new" to active.copy(password = "new")), emptyMap(), "group", false)
        assertNull(MmkvManager.decodeServerConfig("live"))
        assertEquals(listOf("new"), MmkvManager.decodeServerList("group"))
        assertEquals("new", MmkvManager.getSelectServer())
    }

    @Test
    fun `identical duplicates retain the selected guid only once and raw changes reject reuse`() {
        val previous = mapOf("first" to active, "live" to active)
        val incoming = mapOf("x" to active, "y" to active, "z" to active)
        assertEquals(mapOf("x" to "live", "y" to "first"),
            ProfileReplacement.retainedIds(previous, incoming, "live", emptyMap()) { null })
        assertEquals(emptyMap<String, String>(),
            ProfileReplacement.retainedIds(previous, incoming, "live", mapOf("x" to "new")) { "old" })
    }
}
