package com.v2ray.ang.ui.tv.settings

import com.v2ray.ang.R
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

class TvHttpProxyStateTest {
    @Test
    fun authenticationHidesTheStoredChoiceUntilItIsAvailableAgain() {
        for (local in listOf(false, true)) {
            for (requested in listOf(false, true)) {
                val blocked = TvHttpProxyState(local, requested, authenticated = true)
                assertFalse(blocked.enabled)
                assertFalse(blocked.checked)
                assertEquals(R.string.adapte_proxy_http_unavailable, blocked.summary)

                val restored = TvHttpProxyState(local, requested, authenticated = false)
                assertEquals(local, restored.enabled)
                assertEquals(requested, restored.checked)
                assertEquals(R.string.summary_pref_append_http_proxy, restored.summary)
            }
        }
    }
}
