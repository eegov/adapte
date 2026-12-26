package com.v2ray.ang.core

import com.google.gson.JsonParser
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import okhttp3.Credentials
import okhttp3.OkHttpClient
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.ResourceLock
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyStore
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManagerFactory

@ResourceLock("javax.net.ssl.trustStore")
class ExitCountryLookupTest {

    @Test
    fun `fetch routes exclusively via ActiveProbe HTTPS CONNECT without leaking auth or secrets to logs`() = runBlocking {
        val base = File("src/main/assets/v2ray_config.json").readText()
        var startedInboundPort = 0
        var startedUser = ""
        var startedPass = ""

        val logs = CopyOnWriteArrayList<String>()
        val secretIp = "198.51.100.77"
        val secretBody = """{"ip":"$secretIp","country_code":"DE","country":"Germany","isp":"SecretISP"}"""

        withLocalTlsTrust { sslContext ->
            HttpsOriginServer(sslContext, secretBody).use { origin ->
                ConnectProxyFixture { user, pass ->
                    user == startedUser && pass == startedPass
                }.use { proxy ->
                    // Construct an ActiveProbe pointing to our local CONNECT proxy via startLoop capture.
                    lateinit var probe: ActiveProbe
                    val raw = JsonParser.parseString(base).asJsonObject
                    val probeObj = ActiveProbe.start(raw.toString(), null, { throw it }) { launched ->
                        val inbound = JsonParser.parseString(launched).asJsonObject
                            .getAsJsonArray("inbounds").last().asJsonObject
                        startedInboundPort = inbound.get("port").asInt
                        val account = inbound.getAsJsonObject("settings")
                            .getAsJsonArray("accounts").single().asJsonObject
                        startedUser = account.get("user").asString
                        startedPass = account.get("pass").asString
                    }
                    probe = requireNotNull(probeObj)
                    assertTrue(startedInboundPort in 1..65535)

                    // Verify ActiveProbe's own client against a live proxy on the exact same protocol path.
                    val testClient = probe.client(5, followRedirects = true).newBuilder()
                        .proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", proxy.port)))
                        .build()

                    val code = ExitCountryLookup.fetchWithClient(
                        client = testClient,
                        rawUrl = "https://127.0.0.1:${origin.port}/geoip",
                        profileGuid = "guid-no-flag",
                        logWarn = { logs.add(it) },
                    )

                    assertEquals("DE", code)
                    assertEquals(1, proxy.connectCount)
                    assertEquals(1, origin.receivedHeaders.size)
                    assertTrue(
                        origin.receivedHeaders.single().none { (name, _) ->
                            name.equals("Proxy-Authorization", ignoreCase = true)
                        }
                    )
                    assertTrue(logs.isEmpty())
                }
            }
        }
    }

    @Test
    fun `lookup never falls back to direct when proxy is missing closed or rejects auth or URL is plain HTTP`() = runBlocking {
        val logs = CopyOnWriteArrayList<String>()
        val secretIp = "198.51.100.77"
        val secretName = "SecretServerName"
        val body = """{"ip":"$secretIp","country_code":"NL"}"""

        withLocalTlsTrust { sslContext ->
            HttpsOriginServer(sslContext, body).use { origin ->
                val url = "https://127.0.0.1:${origin.port}/geoip?host=$secretName"

                // 1. Direct client (no proxy) is rejected without touching origin.
                assertNull(
                    ExitCountryLookup.fetchWithClient(
                        client = OkHttpClient(),
                        rawUrl = url,
                        profileGuid = "guid-1",
                        logWarn = { logs.add(it) },
                    )
                )
                assertEquals(0, origin.receivedHeaders.size)

                // 2. Closed proxy port fails and never falls back to direct.
                val closedPort = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }
                val closedProxyClient = OkHttpClient.Builder()
                    .proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", closedPort)))
                    .build()
                assertNull(
                    ExitCountryLookup.fetchWithClient(
                        client = closedProxyClient,
                        rawUrl = url,
                        profileGuid = "guid-2",
                        logWarn = { logs.add(it) },
                    )
                )
                assertEquals(0, origin.receivedHeaders.size)

                // 3. Proxy returning 407 fails and never falls back to direct.
                ConnectProxyFixture { _, _ -> false }.use { rejectingProxy ->
                    val rejectingClient = OkHttpClient.Builder()
                        .proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", rejectingProxy.port)))
                        .build()
                    assertNull(
                        ExitCountryLookup.fetchWithClient(
                            client = rejectingClient,
                            rawUrl = url,
                            profileGuid = "guid-3",
                            logWarn = { logs.add(it) },
                        )
                    )
                    assertEquals(0, origin.receivedHeaders.size)
                }

                // 4. Plain HTTP URL is refused even with a working proxy.
                ConnectProxyFixture { _, _ -> true }.use { openProxy ->
                    val proxyClient = OkHttpClient.Builder()
                        .proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", openProxy.port)))
                        .build()
                    assertNull(
                        ExitCountryLookup.fetchWithClient(
                            client = proxyClient,
                            rawUrl = "http://127.0.0.1:${origin.port}/geoip",
                            profileGuid = "guid-4",
                            logWarn = { logs.add(it) },
                        )
                    )
                    assertEquals(0, openProxy.connectCount)
                    assertEquals(0, origin.receivedHeaders.size)
                }
            }
        }

        // Verify none of the emitted logs contain the IP, server name, or URL.
        assertTrue(logs.isNotEmpty())
        logs.forEach { line ->
            assertFalse(line.contains(secretIp), "Log leaked IP: $line")
            assertFalse(line.contains(secretName), "Log leaked server name: $line")
            assertFalse(line.contains("/geoip"), "Log leaked URL: $line")
        }
    }

    @Test
    fun `late response after server switch is discarded and never committed to the new server`() = runBlocking {
        var currentGuid = "server-a"
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val committed = mutableListOf<Pair<String, String>>()

        val job = async {
            val startedGuid = "server-a"
            ExitCountryLookup.runForSession(
                fetchCode = {
                    started.complete(Unit)
                    gate.await()
                    "DE"
                },
                isStillCurrent = { currentGuid == startedGuid },
                commit = { code -> committed.add(startedGuid to code) },
            )
        }

        // Wait until the lookup is in flight, then switch server before the reply arrives.
        started.await()
        currentGuid = "server-b"
        gate.complete(Unit)

        assertNull(job.await())
        assertTrue(committed.isEmpty())

        // A fresh lookup for server-b commits cleanly when server-b stays active.
        val result = ExitCountryLookup.runForSession(
            fetchCode = { "nl" },
            isStillCurrent = { currentGuid == "server-b" },
            commit = { code -> committed.add("server-b" to code) },
        )
        assertEquals("NL", result)
        assertEquals(listOf("server-b" to "NL"), committed)
    }

    @Test
    fun `ActiveProbe refuses direct freedom or blackhole proxy outbounds and starts for needProbe`() {
        val profile = ProfileItem(configType = EConfigType.VLESS, subscriptionId = "g", server = "edge.example")
        val base = JsonParser.parseString(File("src/main/assets/v2ray_config.json").readText()).asJsonObject

        // needProbe = true starts ActiveProbe even with auto tiers disabled.
        val runWithExitProbe = CoreServiceManager.RunningVpn("a", profile, base.toString())
            .start(groups = emptyList(), previous = null, onConflict = { throw it }, needProbe = true) {}
        assertTrue(runWithExitProbe.activeProbe != null)

        // If outbound "proxy" is actually freedom (direct), ActiveProbe refuses to attach.
        val directProxy = base.deepCopy()
        directProxy.getAsJsonArray("outbounds")[0].asJsonObject.addProperty("protocol", "freedom")
        val runDirect = CoreServiceManager.RunningVpn("a", profile, directProxy.toString())
            .start(groups = emptyList(), previous = null, onConflict = { throw it }, needProbe = true) {}
        assertNull(runDirect.activeProbe)

        // Malformed custom JSON passes through untouched with no probe.
        val runCustom = CoreServiceManager.RunningVpn("a", profile.copy(configType = EConfigType.CUSTOM), """{"outbounds":[]}""")
            .start(groups = emptyList(), previous = null, onConflict = { throw it }, needProbe = true) {}
        assertNull(runCustom.activeProbe)

        // Duplicate "proxy" tag where one entry is freedom must be rejected.
        val duplicateProxy = base.deepCopy()
        duplicateProxy.getAsJsonArray("outbounds").add(
            JsonParser.parseString("""{"tag":"proxy","protocol":"freedom"}""")
        )
        val runDuplicate = CoreServiceManager.RunningVpn("a", profile, duplicateProxy.toString())
            .start(groups = emptyList(), previous = null, onConflict = { throw it }, needProbe = true) {}
        assertNull(runDuplicate.activeProbe)

        // String port range is parsed safely and never throws NumberFormatException.
        val rangeConfig = base.deepCopy()
        rangeConfig.getAsJsonArray("inbounds")[0].asJsonObject.addProperty("port", "49152-60000")
        var launchedPort = 0
        val runRange = CoreServiceManager.RunningVpn("a", profile, rangeConfig.toString())
            .start(groups = emptyList(), previous = null, onConflict = { throw it }, needProbe = true) { launched ->
                launchedPort = JsonParser.parseString(launched).asJsonObject
                    .getAsJsonArray("inbounds").last().asJsonObject.get("port").asInt
            }
        assertTrue(runRange.activeProbe != null)
        assertTrue(launchedPort in 60001..65535)

        // Unparseable custom port string (e.g. env variable) safely skips probe without failing start.
        val envPortConfig = base.deepCopy()
        envPortConfig.getAsJsonArray("inbounds")[0].asJsonObject.addProperty("port", "env:PORT")
        val startedWithEnv = mutableListOf<String>()
        val runEnv = CoreServiceManager.RunningVpn("a", profile, envPortConfig.toString())
            .start(groups = emptyList(), previous = null, onConflict = { throw it }, needProbe = true) {
                startedWithEnv.add(it)
            }
        assertNull(runEnv.activeProbe)
        assertEquals(listOf(envPortConfig.toString()), startedWithEnv)
    }

    @Test
    fun `exit-country probe uses protocol allowlist and rejects direct block and capitalized Protocol`() {
        val profile = ProfileItem(configType = EConfigType.VLESS, subscriptionId = "g", server = "edge.example")
        val base = JsonParser.parseString(File("src/main/assets/v2ray_config.json").readText()).asJsonObject

        for (badProtocol in listOf("direct", "block", "freedom", "blackhole", "dns", "loopback", "unknown")) {
            val cfg = base.deepCopy()
            cfg.getAsJsonArray("outbounds")[0].asJsonObject.addProperty("protocol", badProtocol)
            val run = CoreServiceManager.RunningVpn("a", profile, cfg.toString())
                .start(groups = emptyList(), previous = null, onConflict = { throw it }, needProbe = true) {}
            assertNull(run.activeProbe, "Protocol '$badProtocol' must not get an exit-country probe")
        }

        // Xray matches JSON keys case-insensitively: "Protocol": "freedom" must be rejected.
        val upperProtocol = base.deepCopy()
        val outbound = upperProtocol.getAsJsonArray("outbounds")[0].asJsonObject
        outbound.remove("protocol")
        outbound.addProperty("Protocol", "freedom")
        val runUpper = CoreServiceManager.RunningVpn("a", profile, upperProtocol.toString())
            .start(groups = emptyList(), previous = null, onConflict = { throw it }, needProbe = true) {}
        assertNull(runUpper.activeProbe)
    }

    @Test
    fun `exit-country probe refuses proxy outbound with non-AsIs targetStrategy regardless of key case`() {
        val profile = ProfileItem(configType = EConfigType.VLESS, subscriptionId = "g", server = "edge.example")
        val base = JsonParser.parseString(File("src/main/assets/v2ray_config.json").readText()).asJsonObject

        for ((key, value) in listOf(
            "targetStrategy" to "UseIP",
            "targetStrategy" to "ForceIPv4",
            "TargetStrategy" to "UseIP",
            "TARGETSTRATEGY" to "ForceIPv6",
        )) {
            val cfg = base.deepCopy()
            cfg.getAsJsonArray("outbounds")[0].asJsonObject.addProperty(key, value)
            val run = CoreServiceManager.RunningVpn("a", profile, cfg.toString())
                .start(groups = emptyList(), previous = null, onConflict = { throw it }, needProbe = true) {}
            assertNull(run.activeProbe, "$key=$value must not get an exit-country probe")
        }

        val asIs = base.deepCopy()
        asIs.getAsJsonArray("outbounds")[0].asJsonObject.addProperty("targetStrategy", "AsIs")
        val runAsIs = CoreServiceManager.RunningVpn("a", profile, asIs.toString())
            .start(groups = emptyList(), previous = null, onConflict = { throw it }, needProbe = true) {}
        assertTrue(runAsIs.activeProbe != null)

        // Legacy WireGuard settings.domainStrategy other than AsIs must also be rejected.
        val wgSettingsStrategy = base.deepCopy()
        wgSettingsStrategy.getAsJsonArray("outbounds")[0].asJsonObject.apply {
            addProperty("protocol", "wireguard")
            add("settings", JsonParser.parseString("""{"DomainStrategy":"ForceIPv4"}"""))
        }
        val runWg = CoreServiceManager.RunningVpn("a", profile, wgSettingsStrategy.toString())
            .start(groups = emptyList(), previous = null, onConflict = { throw it }, needProbe = true) {}
        assertNull(runWg.activeProbe)

        // Duplicate case-insensitive keys ("protocol" + "Protocol") must be rejected as ambiguous.
        val dupKeys = """{"inbounds":[{"port":10808}],"outbounds":[{"tag":"proxy","protocol":"vless","Protocol":"freedom"}],"routing":{"rules":[]}}"""
        assertFalse(ActiveProbe.isSafeForExitCountry(dupKeys))
    }

    @Test
    fun `optional probe preserves original Xray start error and falls back cleanly if only probe breaks`() {
        val profile = ProfileItem(configType = EConfigType.VLESS, subscriptionId = "g", server = "edge.example")
        val base = File("src/main/assets/v2ray_config.json").readText()
        val xrayError = "failed to build config: invalid REALITY publicKey"

        val fallbackErrors = mutableListOf<String>()
        val thrown = org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException::class.java) {
            CoreServiceManager.RunningVpn("a", profile, base, exitCountryKey = "key-orig")
                .start(
                    groups = emptyList(),
                    previous = null,
                    onConflict = { throw it },
                    needProbe = true,
                    onFallback = { fallbackErrors.add(it) },
                ) {
                    throw IllegalStateException(xrayError)
                }
        }
        assertEquals(xrayError, thrown.message)
        assertTrue(fallbackErrors.isEmpty())

        // If only the modified config with the optional probe fails, clean config still starts,
        // reports the exception class to onFallback, and keeps the exitCountryKey attached to RunningVpn.
        var cleanStarted = false
        val recovered = CoreServiceManager.RunningVpn("a", profile, base, exitCountryKey = "key-orig")
            .start(
                groups = emptyList(),
                previous = null,
                onConflict = { throw it },
                needProbe = true,
                onFallback = { fallbackErrors.add(it) },
            ) { content ->
                if (content == base) cleanStarted = true else throw IllegalArgumentException("probe-only startup issue")
            }
        assertNull(recovered.activeProbe)
        assertTrue(cleanStarted)
        assertEquals(listOf("IllegalArgumentException"), fallbackErrors)
        assertEquals("key-orig", recovered.exitCountryKey)

        // Normal probe start also carries exitCountryKey forward for safe rollbacks.
        val started = CoreServiceManager.RunningVpn("a", profile, base, exitCountryKey = "key-v1")
            .start(groups = emptyList(), previous = null, onConflict = { throw it }, needProbe = true) {}
        assertTrue(started.activeProbe != null)
        assertEquals("key-v1", started.exitCountryKey)
    }

    @Test
    fun `optional exit-country probe falls back to clean start after repeated bind conflicts`() {
        val profile = ProfileItem(configType = EConfigType.VLESS, subscriptionId = "g", server = "edge.example")
        val base = File("src/main/assets/v2ray_config.json").readText()
        var attempts = 0
        var cleanStarted = false
        val warnings = mutableListOf<Exception>()

        val run = CoreServiceManager.RunningVpn("a", profile, base)
            .start(groups = emptyList(), previous = null, onConflict = { warnings.add(it) }, needProbe = true) { content ->
                attempts++
                if (content == base) {
                    cleanStarted = true
                } else {
                    val port = JsonParser.parseString(content).asJsonObject
                        .getAsJsonArray("inbounds").last().asJsonObject.get("port").asInt
                    error("failed to listen TCP on $port")
                }
            }

        assertNull(run.activeProbe)
        assertTrue(cleanStarted)
        assertEquals(4, attempts)
        assertEquals(3, warnings.size)
    }

    @Test
    fun `lookup follows HTTPS to HTTPS redirects through proxy and blocks HTTPS to HTTP downgrade`() = runBlocking {
        val logs = CopyOnWriteArrayList<String>()
        withLocalTlsTrust { sslContext ->
            HttpsOriginServer(sslContext, """{"country_code":"FI"}""").use { finalOrigin ->
                HttpsOriginServer(
                    sslContext = sslContext,
                    responseBody = "",
                    statusCode = 302,
                    extraHeaders = listOf("Location" to "https://127.0.0.1:${finalOrigin.port}/geoip"),
                ).use { httpsRedirector ->
                    HttpsOriginServer(
                        sslContext = sslContext,
                        responseBody = "",
                        statusCode = 302,
                        extraHeaders = listOf("Location" to "http://127.0.0.1:${finalOrigin.port}/geoip"),
                    ).use { downgradeRedirector ->
                        ConnectProxyFixture { _, _ -> true }.use { proxy ->
                            val probe = requireNotNull(
                                ActiveProbe.start(
                                    File("src/main/assets/v2ray_config.json").readText(),
                                    null,
                                    { throw it },
                                ) {}
                            )
                            val client = probe.client(5, followRedirects = true).newBuilder()
                                .proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", proxy.port)))
                                .build()

                            val okCode = ExitCountryLookup.fetchWithClient(
                                client = client,
                                rawUrl = "https://127.0.0.1:${httpsRedirector.port}/start",
                                profileGuid = "guid-redir-https",
                                logWarn = { logs.add(it) },
                            )
                            assertEquals("FI", okCode)
                            assertEquals(2, proxy.connectCount)

                            val downgradedCode = ExitCountryLookup.fetchWithClient(
                                client = client,
                                rawUrl = "https://127.0.0.1:${downgradeRedirector.port}/start",
                                profileGuid = "guid-redir-http",
                                logWarn = { logs.add(it) },
                            )
                            assertNull(downgradedCode)
                            // Only one request hit finalOrigin (the HTTPS->HTTPS one); downgrade was blocked.
                            assertEquals(1, finalOrigin.receivedHeaders.size)
                        }
                    }
                }
            }
        }
    }

    private class LocalTlsMaterial(
        val serverContext: SSLContext,
        val keystoreFile: File,
        val password: String,
    )

    private class HttpsOriginServer(
        sslContext: SSLContext,
        private val responseBody: String,
        private val statusCode: Int = 200,
        private val extraHeaders: List<Pair<String, String>> = emptyList(),
    ) : Closeable {
        private val serverSocket = (sslContext.serverSocketFactory.createServerSocket(
            0, 50, InetAddress.getLoopbackAddress()
        ) as SSLServerSocket)
        private val activeSockets = ConcurrentHashMap.newKeySet<Socket>()
        private val handlers = CopyOnWriteArrayList<Thread>()
        val port: Int get() = serverSocket.localPort
        val receivedHeaders = CopyOnWriteArrayList<List<Pair<String, String>>>()

        private val worker = Thread {
            while (!serverSocket.isClosed) {
                val socket = try {
                    serverSocket.accept() as SSLSocket
                } catch (_: IOException) {
                    break
                }
                activeSockets.add(socket)
                val handler = Thread {
                    try {
                        socket.use { client ->
                            try {
                                client.soTimeout = 5000
                                client.startHandshake()
                                val headerBlock = readHttpHeaderBlock(client.inputStream) ?: return@use
                                val lines = headerBlock.split("\r\n")
                                val headers = lines.drop(1).filter { it.isNotEmpty() }.mapNotNull { line ->
                                    val idx = line.indexOf(':')
                                    if (idx <= 0) null else line.substring(0, idx).trim() to line.substring(idx + 1).trim()
                                }
                                receivedHeaders.add(headers)
                                val bodyBytes = responseBody.toByteArray(StandardCharsets.UTF_8)
                                val reason = if (statusCode == 302) "Found" else "OK"
                                val response = buildString {
                                    append("HTTP/1.1 ").append(statusCode).append(' ').append(reason).append("\r\n")
                                    for ((name, value) in extraHeaders) {
                                        append(name).append(": ").append(value).append("\r\n")
                                    }
                                    append("Content-Type: application/json; charset=utf-8\r\n")
                                    append("Content-Length: ").append(bodyBytes.size).append("\r\n")
                                    append("Connection: close\r\n\r\n")
                                }.toByteArray(StandardCharsets.ISO_8859_1)
                                client.outputStream.apply {
                                    write(response)
                                    write(bodyBytes)
                                    flush()
                                }
                            } catch (_: IOException) {
                            }
                        }
                    } finally {
                        activeSockets.remove(socket)
                    }
                }.apply { isDaemon = true; start() }
                handlers.add(handler)
            }
        }.apply { isDaemon = true; start() }

        override fun close() {
            closeQuietly(serverSocket)
            activeSockets.forEach(::closeQuietly)
            worker.join(1000)
            handlers.forEach { it.join(500) }
        }
    }

    private class ConnectProxyFixture(
        private val verifyAuth: (String, String) -> Boolean,
    ) : Closeable {
        private val serverSocket = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        private val activeSockets = ConcurrentHashMap.newKeySet<Socket>()
        private val handlers = CopyOnWriteArrayList<Thread>()
        val port: Int get() = serverSocket.localPort
        @Volatile var connectCount: Int = 0
            private set

        private val worker = Thread {
            while (!serverSocket.isClosed) {
                val socket = try {
                    serverSocket.accept()
                } catch (_: IOException) {
                    break
                }
                activeSockets.add(socket)
                val handler = Thread {
                    try {
                        handleClient(socket)
                    } finally {
                        activeSockets.remove(socket)
                    }
                }.apply { isDaemon = true; start() }
                handlers.add(handler)
            }
        }.apply { isDaemon = true; start() }

        private fun handleClient(client: Socket) {
            client.use { sock ->
                try {
                    sock.soTimeout = 5000
                    val input = sock.getInputStream()
                    val output = sock.getOutputStream()
                    val headerBlock = readHttpHeaderBlock(input) ?: return
                    val lines = headerBlock.split("\r\n")
                    val parts = lines.firstOrNull()?.split(" ").orEmpty()
                    if (parts.size < 2 || parts[0] != "CONNECT") {
                        sendStatus(output, "405 Method Not Allowed")
                        return
                    }
                    val authHeader = lines.drop(1).firstNotNullOfOrNull { line ->
                        val idx = line.indexOf(':')
                        if (idx > 0 && line.substring(0, idx).trim().equals("Proxy-Authorization", ignoreCase = true)) {
                            line.substring(idx + 1).trim()
                        } else null
                    }
                    val authorized = authHeader != null && authHeader.startsWith("Basic ") && run {
                        val decoded = String(java.util.Base64.getDecoder().decode(authHeader.removePrefix("Basic ").trim()))
                        val colon = decoded.indexOf(':')
                        colon > 0 && verifyAuth(decoded.substring(0, colon), decoded.substring(colon + 1))
                    }
                    if (!authorized) {
                        send407(output)
                        return
                    }
                    connectCount++
                    val target = parts[1]
                    val colon = target.lastIndexOf(':')
                    val targetHost = target.substring(0, colon)
                    val targetPort = target.substring(colon + 1).toInt()
                    check(targetHost == "127.0.0.1") { "Refusing non-loopback CONNECT target" }
                    val upstream = Socket(InetAddress.getLoopbackAddress(), targetPort)
                    activeSockets.add(upstream)
                    try {
                        upstream.use { up ->
                            up.soTimeout = 5000
                            output.write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray(StandardCharsets.ISO_8859_1))
                            output.flush()
                            relay(sock, input, output, up)
                        }
                    } finally {
                        activeSockets.remove(upstream)
                    }
                } catch (_: IOException) {
                }
            }
        }

        private fun send407(output: OutputStream) {
            val resp = "HTTP/1.1 407 Proxy Authentication Required\r\n" +
                "Proxy-Authenticate: Basic realm=\"ExitCountryTest\"\r\n" +
                "Content-Length: 0\r\n" +
                "Connection: close\r\n\r\n"
            output.write(resp.toByteArray(StandardCharsets.ISO_8859_1))
            output.flush()
        }

        private fun sendStatus(output: OutputStream, status: String) {
            val resp = "HTTP/1.1 $status\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
            output.write(resp.toByteArray(StandardCharsets.ISO_8859_1))
            output.flush()
        }

        private fun relay(clientSocket: Socket, clientInput: InputStream, clientOutput: OutputStream, upstream: Socket) {
            val done = CountDownLatch(2)
            val c2u = Thread {
                try {
                    clientInput.copyTo(upstream.getOutputStream())
                    upstream.shutdownOutput()
                } catch (_: IOException) {
                } finally {
                    done.countDown()
                }
            }.apply { isDaemon = true; start() }
            handlers.add(c2u)
            try {
                upstream.getInputStream().copyTo(clientOutput)
                clientSocket.shutdownOutput()
            } catch (_: IOException) {
            } finally {
                done.countDown()
            }
            done.await(5, TimeUnit.SECONDS)
            c2u.join(500)
        }

        override fun close() {
            closeQuietly(serverSocket)
            activeSockets.forEach(::closeQuietly)
            worker.join(1000)
            handlers.forEach { it.join(500) }
        }
    }

    companion object {
        @Volatile private var cachedTlsDir: Path? = null
        @Volatile private var cachedTls: LocalTlsMaterial? = null

        @JvmStatic
        @AfterAll
        fun cleanUpLocalTls() {
            cachedTlsDir?.toFile()?.deleteRecursively()
            cachedTls = null
            cachedTlsDir = null
        }

        private fun getOrCreateLocalTls(): LocalTlsMaterial {
            cachedTls?.let { return it }
            return synchronized(this) {
                cachedTls ?: run {
                    val dir = Files.createTempDirectory("exit-country-tls-test")
                    try {
                        createLocalTlsMaterial(dir).also {
                            cachedTlsDir = dir
                            cachedTls = it
                        }
                    } catch (e: Throwable) {
                        dir.toFile().deleteRecursively()
                        throw e
                    }
                }
            }
        }

        private suspend fun <T> withLocalTlsTrust(block: suspend (SSLContext) -> T): T {
            val tls = getOrCreateLocalTls()
            val prevStore = System.getProperty("javax.net.ssl.trustStore")
            val prevPass = System.getProperty("javax.net.ssl.trustStorePassword")
            val prevType = System.getProperty("javax.net.ssl.trustStoreType")
            System.setProperty("javax.net.ssl.trustStore", tls.keystoreFile.absolutePath)
            System.setProperty("javax.net.ssl.trustStorePassword", tls.password)
            System.setProperty("javax.net.ssl.trustStoreType", "PKCS12")
            return try {
                block(tls.serverContext)
            } finally {
                restoreProperty("javax.net.ssl.trustStore", prevStore)
                restoreProperty("javax.net.ssl.trustStorePassword", prevPass)
                restoreProperty("javax.net.ssl.trustStoreType", prevType)
            }
        }

        private fun restoreProperty(key: String, value: String?) {
            if (value == null) System.clearProperty(key) else System.setProperty(key, value)
        }

        private fun createLocalTlsMaterial(tempDir: Path): LocalTlsMaterial {
            val keystoreFile = tempDir.resolve("localhost.p12").toFile()
            val password = "changeit"
            val javaHome = System.getProperty("java.home")
            val exeName = if (System.getProperty("os.name").orEmpty().lowercase().contains("win")) "keytool.exe" else "keytool"
            val keytoolBin = File(File(javaHome, "bin"), exeName).takeIf { it.isFile }?.absolutePath ?: "keytool"
            val process = ProcessBuilder(
                keytoolBin,
                "-genkeypair",
                "-alias", "localhost",
                "-keyalg", "RSA",
                "-keysize", "2048",
                "-validity", "1",
                "-dname", "CN=127.0.0.1",
                "-ext", "SAN=ip:127.0.0.1",
                "-storetype", "PKCS12",
                "-keystore", keystoreFile.absolutePath,
                "-storepass", password,
                "-keypass", password,
            ).redirectErrorStream(true).start()
            val output = process.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
            val exit = process.waitFor()
            check(exit == 0) { "keytool failed with exit=$exit: $output" }

            val keyStore = KeyStore.getInstance("PKCS12").apply {
                keystoreFile.inputStream().use { load(it, password.toCharArray()) }
            }
            val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
                init(keyStore, password.toCharArray())
            }
            val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply {
                init(keyStore)
            }
            val sslContext = SSLContext.getInstance("TLS").apply {
                init(kmf.keyManagers, tmf.trustManagers, null)
            }
            return LocalTlsMaterial(sslContext, keystoreFile, password)
        }

        private fun closeQuietly(closeable: Closeable) {
            try {
                closeable.close()
            } catch (_: IOException) {
            }
        }

        private fun readHttpHeaderBlock(input: InputStream): String? {
            val out = ByteArrayOutputStream()
            var state = 0
            while (true) {
                val b = input.read()
                if (b == -1) return if (out.size() == 0) null else out.toString(StandardCharsets.ISO_8859_1.name())
                out.write(b)
                state = when {
                    state == 0 && b == '\r'.code -> 1
                    state == 1 && b == '\n'.code -> 2
                    state == 2 && b == '\r'.code -> 3
                    state == 3 && b == '\n'.code -> return out.toString(StandardCharsets.ISO_8859_1.name())
                    b == '\r'.code -> 1
                    else -> 0
                }
            }
        }
    }
}
