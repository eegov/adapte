package com.v2ray.ang.handler

import com.sun.net.httpserver.HttpServer
import com.sun.net.httpserver.HttpsConfigurator
import com.sun.net.httpserver.HttpsServer
import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.entities.WebDavApproval
import com.v2ray.ang.dto.entities.WebDavConfig
import com.v2ray.ang.handler.WebDavManager.Access
import com.v2ray.ang.util.JsonUtil
import com.v2ray.ang.util.LogUtil
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.security.KeyStore
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

class WebDavTest {
    @ParameterizedTest
    @ValueSource(strings = [
        "10.0.0.0", "10.255.255.255", "172.16.0.0", "172.31.255.255", "192.168.0.0", "192.168.255.255",
        "127.0.0.1", "169.254.1.1", "[::1]", "[fc00::1]", "[fdff::]", "[fe80::1]", "[febf::1]",
        "box.LOCAL", "box.lan", "disk.home.arpa"
    ])
    fun homeRequiresExactApproval(host: String) {
        val url = "HtTp://$host:8080/dav"
        val config = WebDavConfig(url)
        assertEquals(Access.CONFIRM_HTTP, WebDavManager.access(config))
        val approved = config.copy(approvedHttpUrl = url)
        assertEquals(Access.ALLOWED, WebDavManager.access(approved))
        assertEquals(JsonUtil.toJson(config), JsonUtil.toJson(approved))
        assertEquals(Access.CONFIRM_HTTP, WebDavManager.access(approved.copy(baseUrl = "$url/other")))
    }

    @Test
    fun approvalIsLocalAndRevocable(@TempDir dir: File) {
        val approval = WebDavApproval(dir)
        val url = "http://box.local"
        assertFalse(approval.matches(url))
        approval.approve(url)
        assertTrue(WebDavApproval(dir).matches(url))
        assertFalse(approval.matches("$url/other"))
        approval.clear()
        assertFalse(approval.matches(url))
    }

    @ParameterizedTest
    @ValueSource(strings = [
        "9.255.255.255", "11.0.0.0", "172.15.255.255", "172.32.0.0", "192.167.255.255", "192.169.0.0",
        "169.255.0.1", "[2001:db8::1]", "[fe7f::1]", "[fec0::1]", "[::]", "localhost",
        "192.168.1.1.example.com", "box.local.example", "notlocal", "lan", "home.arpa"
    ])
    fun publicHttpCannotBeApproved(host: String) {
        val url = "http://$host"
        assertEquals(Access.HTTPS_REQUIRED, WebDavManager.access(WebDavConfig(url, approvedHttpUrl = url)))
    }

    @ParameterizedTest
    @ValueSource(strings = ["", "bad", "http://", "ftp://box.lan", "http://box.lan:70000", "http://user@box.local", "http://box.local@external.example", "https://user:pass@example.org/dav"])
    fun invalid(url: String) {
        assertEquals(Access.INVALID, WebDavManager.access(WebDavConfig(url)))
    }

    @ParameterizedTest
    @ValueSource(strings = ["https://example.org/100%", "https://example.org/a|b", "https://example.org/[x]", "https://example.org/{user}"])
    fun httpsKeepsPathsThatOkHttpAccepts(url: String) {
        assertEquals(Access.ALLOWED, WebDavManager.access(WebDavConfig(url)))
    }

    @Test
    fun legacySettings() {
        val config = requireNotNull(JsonUtil.fromJson("""{"baseUrl":"http://box.lan","timeoutSeconds":30}""", WebDavConfig::class.java))
        assertEquals(Access.CONFIRM_HTTP, WebDavManager.access(config))
        assertEquals(Access.ALLOWED, WebDavManager.access(config.copy(baseUrl = "HTTPS://example.org:8443/dav")))
        assertEquals(Access.ALLOWED, WebDavManager.access(config.copy(baseUrl = "https://example.org/My Backups")))
    }

    @Test
    fun deniedHttpAndDowngradeNeverReachCleartextServer(@TempDir dir: File) {
        val loopback = InetAddress.getByName("127.0.0.1")
        val requests = AtomicInteger()
        val redirects = AtomicInteger()
        val http = HttpServer.create(InetSocketAddress(loopback, 0), 0)
        val https = HttpsServer.create(InetSocketAddress(loopback, 0), 0)
        val settings = mutableMapOf(AppConfig.PREF_LOGLEVEL to "none")
        MmkvTestStorage.resetAndBind(settingsValues = settings)
        LogUtil.refreshLogLevel()
        try {
            val url = "http://127.0.0.1:${http.address.port}"
            http.createContext("/") { exchange ->
                requests.incrementAndGet()
                exchange.sendResponseHeaders(200, -1)
                exchange.close()
            }
            http.start()
            val builder = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).dns { listOf(loopback) }
            val file = File(dir, "test.zip").apply { writeText("test") }
            runBlocking {
                for (address in listOf(url, "http://external.example:${http.address.port}")) {
                    val denied = WebDavManager.create(WebDavConfig(address), builder)
                    denied?.uploadFile(file, "test.zip")
                    denied?.downloadFile("test.zip", file)
                    assertNull(denied)
                }
                assertEquals(0, requests.get())
                val approved = WebDavConfig(url, approvedHttpUrl = url)
                assertTrue(requireNotNull(WebDavManager.create(approved, builder)).downloadFile("test.zip", file))
            }
            assertEquals(1, requests.get())
            val ssl = configureTls(dir, builder)
            https.httpsConfigurator = HttpsConfigurator(ssl)
            https.createContext("/") { exchange ->
                redirects.incrementAndGet()
                exchange.responseHeaders.add("Location", "$url/redirect")
                exchange.sendResponseHeaders(302, -1)
                exchange.close()
            }
            https.start()
            val config = WebDavConfig("https://127.0.0.1:${https.address.port}")
            val manager = requireNotNull(WebDavManager.create(config, builder))
            assertFalse(runBlocking { manager.downloadFile("test.zip", file) })
            assertEquals(1, redirects.get())
            assertEquals(1, requests.get())
        } finally {
            http.stop(0)
            https.stop(0)
            settings.clear()
            LogUtil.refreshLogLevel()
        }
    }

    private fun configureTls(dir: File, builder: OkHttpClient.Builder): SSLContext {
        val path = File(dir, "local.p12")
        val keytool = File(System.getProperty("java.home"), "bin/keytool")
        val process = ProcessBuilder(
            keytool.path, "-genkeypair", "-alias", "local", "-storetype", "PKCS12", "-keystore", path.path,
            "-storepass", "test-only", "-keyalg", "EC", "-dname", "CN=localhost", "-ext", "SAN=ip:127.0.0.1"
        ).redirectErrorStream(true).start()
        assertEquals(0, process.waitFor())
        val password = "test-only".toCharArray()
        val store = KeyStore.getInstance("PKCS12")
        path.inputStream().use { store.load(it, password) }
        val keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(store, password) }
        val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(store) }
        val ssl = SSLContext.getInstance("TLS").apply { init(keys.keyManagers, trust.trustManagers, null) }
        builder.sslSocketFactory(ssl.socketFactory, trust.trustManagers.single() as X509TrustManager)
        return ssl
    }
}
