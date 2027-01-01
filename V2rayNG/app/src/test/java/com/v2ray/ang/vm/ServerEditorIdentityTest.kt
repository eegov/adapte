package com.v2ray.ang.vm

import android.util.Log
import com.v2ray.ang.AngApplication
import com.v2ray.ang.R
import com.v2ray.ang.dto.entities.SubscriptionCache
import com.v2ray.ang.dto.entities.SubscriptionItem
import com.v2ray.ang.handler.AngConfigManager
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.MmkvTestStorage
import com.v2ray.ang.ui.mobile.server.ServerUiState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.doNothing
import org.mockito.kotlin.mock
import org.mockito.kotlin.spy
import org.mockito.kotlin.whenever

class ServerEditorIdentityTest {
    private val group = SubscriptionCache("primary", SubscriptionItem(remarks = "Group"))
    private val body = "vless://00000000-0000-4000-8000-000000000001@node.example:443" +
        "?type=tcp&security=reality&sni=site.example&fp=chrome&pbk=test&sid=0123#node"

    private fun refresh(): String {
        mockStatic(Log::class.java).use {
            assertEquals(1, AngConfigManager.applySubscriptionUpdate(group, body).configCount)
        }
        return MmkvManager.decodeServerList(group.guid).single()
    }

    @BeforeEach
    fun setup() {
        MmkvTestStorage.resetAndBind()
        MmkvManager.encodeSubscription(group.guid, group.subscription)
    }

    private fun save(id: String, edit: ServerUiState.() -> Unit = {}) {
        val editor = spy(ServerViewModel(mock<AngApplication>()))
        doNothing().whenever(editor).toastSuccess(R.string.toast_success)
        val before = requireNotNull(MmkvManager.decodeServerConfig(id))
        val form = ServerUiState.from(before).apply(edit)
        var saved: String? = null
        assertTrue(editor.saveServer(id, false, group.guid, form, before) { guid, _ -> saved = guid })
        assertEquals(id, saved)
    }

    @Test
    fun `saving an untouched VLESS form preserves the imported snapshot and GUID through refresh`() {
        val id = refresh()
        val imported = requireNotNull(MmkvManager.decodeServerConfig(id))
        save(id)
        val saved = MmkvManager.decodeServerConfig(id)
        assertEquals(id, refresh())
        assertTrue(imported == saved)
        assertTrue(imported == MmkvManager.decodeServerConfig(id))
        assertEquals(id, MmkvManager.getSelectServer())
    }

    @Test
    fun `an actual Reality edit persists and cannot lend its GUID to the original subscription`() {
        val id = refresh()
        save(id) { shortId = "abcd" }
        assertEquals("abcd", MmkvManager.decodeServerConfig(id)?.shortId)
        assertNotEquals(id, refresh())
        assertNull(MmkvManager.decodeServerConfig(id))
    }

    @Test
    fun `saving an untouched form after replacement cannot report or restore the stale GUID`() {
        val id = refresh()
        save(id) { shortId = "abcd" }
        val opened = requireNotNull(MmkvManager.decodeServerConfig(id))
        val form = ServerUiState.from(opened)
        val replacement = refresh()
        assertNotEquals(id, replacement)

        val editor = spy(ServerViewModel(mock<AngApplication>()))
        doNothing().whenever(editor).toastError(R.string.toast_failure)
        assertFalse(editor.saveServer(id, false, group.guid, form, opened) { _, _ ->
            error("Stale profile reported as saved")
        })
        assertNull(MmkvManager.decodeServerConfig(id))
        assertEquals(listOf(replacement), MmkvManager.decodeServerList(group.guid))
    }
}
