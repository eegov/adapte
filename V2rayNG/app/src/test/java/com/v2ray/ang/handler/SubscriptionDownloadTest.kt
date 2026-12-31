package com.v2ray.ang.handler

import com.v2ray.ang.dto.entities.SubscriptionItem
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.io.IOException

class SubscriptionDownloadTest {
    private val sub = SubscriptionItem(url = "https://example.test/sub")

    @Test
    fun credentialsRequireAnActiveListener() {
        MmkvTestStorage.resetAndBind()
        LocalProxyCredentials.initialize()
        for (port in listOf(null, 0, -1, 65536)) assertNull(ActiveLocalProxy.fromPort(port))
        val request = requireNotNull(ActiveLocalProxy.fromPort(1234)).request(sub.url, 5000)
        assertEquals(1234, request.httpPort)
        check(!request.proxyUsername.isNullOrEmpty() && !request.proxyPassword.isNullOrEmpty())
    }

    @Test
    fun `unknown daemon status and invalid ports send no request`() {
        for (port in listOf(null, -1, 65536)) {
            assertNull(SubscriptionDownload.fetch(sub.url, sub, port) { _, _ -> error("Unexpected request") })
        }
    }

    @Test
    fun `neither empty replies nor network errors permit a direct retry`() {
        MmkvTestStorage.resetAndBind()
        val routes = mutableListOf<Int>()
        val empty = SubscriptionDownload.fetch(sub.url, sub, 10808) { request, _ ->
            routes += request.httpPort
            ""
        }
        assertEquals("", empty?.content)
        assertEquals(listOf(10808), routes)
        routes.clear()
        assertThrows(IOException::class.java) {
            SubscriptionDownload.fetch(sub.url, sub, 10808) { request, _ ->
                routes += request.httpPort
                throw IOException()
            }
        }
        assertEquals(listOf(10808), routes)
    }

    @Test
    fun `only the stopped route uses system networking without the local proxy account`() {
        MmkvTestStorage.resetAndBind()
        LocalProxyCredentials.initialize()
        val download = SubscriptionDownload.fetch(sub.url, sub, 0) { request, _ ->
            assertNull(request.proxyUsername)
            assertNull(request.proxyPassword)
            assertEquals(0, request.httpPort)
            "ok"
        }
        assertEquals("ok", download?.content)
    }
}
