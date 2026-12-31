package com.v2ray.ang.util

import com.v2ray.ang.dto.entities.SubscriptionCache
import com.v2ray.ang.dto.entities.SubscriptionItem
import com.v2ray.ang.dto.UrlContentRequest
import com.v2ray.ang.handler.AngConfigManager
import com.v2ray.ang.handler.LocalProxyCredentials
import com.v2ray.ang.handler.MmkvTestStorage
import com.v2ray.ang.handler.SubscriptionDownload
import com.v2ray.ang.service.runSubscriptionUpdateBatch
import com.v2ray.ang.vm.runManualSubscriptionUpdate
import kotlinx.coroutines.runBlocking
import okhttp3.Credentials
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.api.parallel.ResourceLock
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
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
class HttpUtilProxyAuthTest {

    private var previousLogPriority: Int = Int.MIN_VALUE

    @BeforeEach
    fun setUp() {
        val field = LogUtil::class.java.getDeclaredField("cachedMinPriority")
        field.isAccessible = true
        previousLogPriority = field.getInt(LogUtil)
        field.setInt(LogUtil, Int.MAX_VALUE)
    }

    @AfterEach
    fun tearDown() {
        val field = LogUtil::class.java.getDeclaredField("cachedMinPriority")
        field.isAccessible = true
        field.setInt(LogUtil, previousLogPriority)
    }

    @Test
    fun `subscription CONNECT uses the proxy once and a rotated password cannot trigger a system retry`() {
        MmkvTestStorage.resetAndBind()
        val original = LocalProxyCredentials("fixture", "saved")
        val auth = Credentials.basic(original.username, original.password)
        assertTrue(LocalProxyCredentials.update(original))
        withLocalTlsTrust { ssl ->
            HttpsTargetServer(ssl, "subscription").use { target ->
                val url = "https://127.0.0.1:${target.port}/sub"
                val sub = SubscriptionItem(url = url)
                LocalProxyFixture(auth).use { proxy ->
                    assertEquals("subscription", SubscriptionDownload.fetch(url, sub, proxy.port)?.content)
                    assertEquals(listOf(auth), proxy.connectAuthHeaders.toList())
                    assertTrue(target.receivedHeaders.single().none { it.first.equals("Proxy-Authorization", true) })
                    assertTrue(LocalProxyCredentials.update(LocalProxyCredentials("fixture", "rotated")))
                    assertRejectedUpdates(sub, proxy.port)
                    assertEquals(3, proxy.connectAuthHeaders.size)
                    assertEquals(1, target.receivedHeaders.size)
                }
                assertEquals("subscription", SubscriptionDownload.fetch(url, sub, 0)?.content)
                assertEquals(2, target.receivedHeaders.size)
                assertTrue(target.receivedHeaders.last().none { it.first.equals("Proxy-Authorization", true) })
            }
        }
    }

    private fun assertRejectedUpdates(sub: SubscriptionItem, port: Int) = runBlocking {
        val group = SubscriptionCache("test", sub)
        val result = runManualSubscriptionUpdate("test", { listOf(group) }, {
            AngConfigManager.fetchSubscription(it, sub.url, port)
        }) { _, _ -> error("Rejected manual update") }
        assertEquals(1, result.failureCount)
        val batch = AngConfigManager.BatchImport(0, 1, result)
        assertTrue(batch.saved)
        assertFalse(batch.successful)
        var notices = 0
        runSubscriptionUpdateBatch(
            subIds = listOf("test"), forcedUpdate = true, decodeSubscription = { sub },
            shouldUpdate = { true }, shouldAutoTest = { true }, shouldAutoRemoveInvalid = { true },
            shouldAutoSort = { true }, updateSubscription = { AngConfigManager.fetchSubscription(it, sub.url, port) },
            onFilteredEmpty = { _, _, _ -> error("No filter") }, testServers = { error("Unavailable") },
            removeInvalidServers = { error("Unavailable") }, sortServers = { error("Unavailable") },
            onUpdateFailed = { notices++ },
        )
        assertEquals(1, notices)
    }

    @Test
    fun `a 407 inside a TLS tunnel cannot obtain proxy credentials`() {
        MmkvTestStorage.resetAndBind()
        LocalProxyCredentials.initialize()
        val pair = requireNotNull(LocalProxyCredentials.current())
        withLocalTlsTrust { ssl ->
            HttpsTargetServer(ssl, "", "407 Proxy Authentication Required").use { target ->
                val sub = SubscriptionItem(url = "https://127.0.0.1:${target.port}/sub")
                LocalProxyFixture(Credentials.basic(pair.username, pair.password)).use { proxy ->
                    val result = AngConfigManager.fetchSubscription(SubscriptionCache("test", sub), sub.url, proxy.port)
                    assertEquals(1, result.failureCount)
                    assertEquals(1, proxy.connectAuthHeaders.size)
                    assertTrue(target.receivedHeaders.single().none { it.first.equals("Proxy-Authorization", true) })
                }
            }
        }
    }

    @Test
    fun redirectStopsWhenVpnStartsAfterDirectRequest() {
        HttpTargetServer("unexpected").use { destination ->
            val location = "http://127.0.0.1:${destination.port}/next"
            HttpTargetServer("", 302, listOf("Location" to location)).use { first ->
                val sub = SubscriptionItem(url = "http://127.0.0.1:${first.port}/start")
                assertThrows(IOException::class.java) {
                    SubscriptionDownload.fetch(sub.url, sub, 0, currentPort = { 10808 })
                }
                assertEquals(1, first.receivedHeaders.size)
                assertTrue(destination.receivedHeaders.isEmpty())
                assertEquals("unexpected", SubscriptionDownload.fetch(sub.url, sub, 0, currentPort = { 0 })?.content)
            }
        }
    }

    @Test
    fun getUrlContentAuthenticatesViaProxyWithoutLeakingHeaderToHttpsDestination() {
        val expectedAuth = Credentials.basic("proxy-user", "proxy-pass")
        withLocalTlsTrust { sslContext ->
            HttpsTargetServer(sslContext, "hello-over-connect").use { target ->
                LocalProxyFixture(expectedAuth).use { proxy ->
                    val content = HttpUtil.getUrlContent(
                        UrlContentRequest(
                            url = "https://127.0.0.1:${target.port}/data.txt",
                            timeout = 5000,
                            httpPort = proxy.port,
                            proxyUsername = "proxy-user",
                            proxyPassword = "proxy-pass"
                        )
                    )

                    assertEquals("hello-over-connect", content)
                    assertEquals(listOf(expectedAuth), proxy.connectAuthHeaders.toList())
                    assertEquals(1, target.receivedHeaders.size)
                    val targetHeaders = target.receivedHeaders.single()
                    assertTrue(
                        targetHeaders.none { (name, _) -> name.equals("Proxy-Authorization", ignoreCase = true) },
                        "Destination server must not receive Proxy-Authorization, got: $targetHeaders"
                    )
                }
            }
        }
    }

    @Test
    fun getUrlContentHandles407ChallengeAndStopsOnWrongCredentialsOverHttpProxy() {
        val expectedAuth = Credentials.basic("proxy-user", "proxy-pass")
        val wrongAuth = Credentials.basic("proxy-user", "wrong-pass")
        HttpTargetServer("hello-over-http-proxy").use { target ->
            LocalProxyFixture(expectedAuth).use { proxy ->
                val content = HttpUtil.getUrlContent(
                    UrlContentRequest(
                        url = "http://127.0.0.1:${target.port}/data.txt",
                        timeout = 5000,
                        httpPort = proxy.port,
                        proxyUsername = "proxy-user",
                        proxyPassword = "proxy-pass"
                    )
                )

                assertEquals("hello-over-http-proxy", content)
                assertEquals(listOf(null, expectedAuth), proxy.httpAuthHeaders.toList())
                assertEquals(1, target.receivedHeaders.size)
                assertTrue(
                    target.receivedHeaders.single().none { (name, _) ->
                        name.equals("Proxy-Authorization", ignoreCase = true)
                    }
                )
            }
        }

        HttpTargetServer("secret").use { target ->
            LocalProxyFixture(expectedAuth).use { proxy ->
                val content = HttpUtil.getUrlContent(
                    UrlContentRequest(
                        url = "http://127.0.0.1:${target.port}/data.txt",
                        timeout = 5000,
                        httpPort = proxy.port,
                        proxyUsername = "proxy-user",
                        proxyPassword = "wrong-pass"
                    )
                )

                assertNull(content)
                assertEquals(listOf(null, wrongAuth), proxy.httpAuthHeaders.toList())
                assertEquals(0, target.receivedHeaders.size)
            }
        }
    }

    @Test
    fun getUrlContentStopsWithoutInfiniteRetriesOnWrongProxyCredentialsForHttps() {
        val expectedAuth = Credentials.basic("proxy-user", "correct-pass")
        val wrongAuth = Credentials.basic("proxy-user", "wrong-pass")
        withLocalTlsTrust { sslContext ->
            HttpsTargetServer(sslContext, "secret").use { target ->
                LocalProxyFixture(expectedAuth).use { proxy ->
                    val content = HttpUtil.getUrlContent(
                        UrlContentRequest(
                            url = "https://127.0.0.1:${target.port}/data.txt",
                            timeout = 5000,
                            httpPort = proxy.port,
                            proxyUsername = "proxy-user",
                            proxyPassword = "wrong-pass"
                        )
                    )

                    assertNull(content)
                    assertEquals(listOf(wrongAuth), proxy.connectAuthHeaders.toList())
                    assertEquals(0, target.receivedHeaders.size)
                }
            }
        }
    }

    @Test
    fun downloadToFileAuthenticatesViaProxyWithoutLeakingHeaderToHttpsDestination(@TempDir tempDir: Path) {
        val expectedAuth = Credentials.basic("proxy-user", "proxy-pass")
        val targetFile = tempDir.resolve("downloaded.bin").toFile()
        withLocalTlsTrust { sslContext ->
            HttpsTargetServer(sslContext, "file-payload-bytes").use { target ->
                LocalProxyFixture(expectedAuth).use { proxy ->
                    val ok = HttpUtil.downloadToFile(
                        UrlContentRequest(
                            url = "https://127.0.0.1:${target.port}/asset.bin",
                            timeout = 5000,
                            httpPort = proxy.port,
                            proxyUsername = "proxy-user",
                            proxyPassword = "proxy-pass"
                        ),
                        targetFile
                    )

                    assertEquals(HttpUtil.DownloadResult.Success, ok)
                    assertEquals("file-payload-bytes", targetFile.readText(StandardCharsets.UTF_8))
                    assertEquals(listOf(expectedAuth), proxy.connectAuthHeaders.toList())
                    assertEquals(1, target.receivedHeaders.size)
                    val targetHeaders = target.receivedHeaders.single()
                    assertTrue(
                        targetHeaders.none { (name, _) -> name.equals("Proxy-Authorization", ignoreCase = true) },
                        "Destination server must not receive Proxy-Authorization, got: $targetHeaders"
                    )
                }
            }
        }
    }

    @Test
    fun downloadToFileHandles407ChallengeAndStopsOnWrongCredentials(@TempDir tempDir: Path) {
        val expectedAuth = Credentials.basic("proxy-user", "correct-pass")
        val wrongAuth = Credentials.basic("proxy-user", "wrong-pass")
        val okFile = tempDir.resolve("ok.bin").toFile()
        val failedHttpsFile = tempDir.resolve("failed-https.bin").toFile()
        val failedHttpFile = tempDir.resolve("failed-http.bin").toFile()

        HttpTargetServer("http-file-bytes").use { target ->
            LocalProxyFixture(expectedAuth).use { proxy ->
                val ok = HttpUtil.downloadToFile(
                    UrlContentRequest(
                        url = "http://127.0.0.1:${target.port}/asset.bin",
                        timeout = 5000,
                        httpPort = proxy.port,
                        proxyUsername = "proxy-user",
                        proxyPassword = "correct-pass"
                    ),
                    okFile
                )

                assertEquals(HttpUtil.DownloadResult.Success, ok)
                assertEquals("http-file-bytes", okFile.readText(StandardCharsets.UTF_8))
                assertEquals(listOf(null, expectedAuth), proxy.httpAuthHeaders.toList())
                assertEquals(1, target.receivedHeaders.size)
            }
        }

        withLocalTlsTrust { sslContext ->
            HttpsTargetServer(sslContext, "secret").use { target ->
                LocalProxyFixture(expectedAuth).use { proxy ->
                    val ok = HttpUtil.downloadToFile(
                        UrlContentRequest(
                            url = "https://127.0.0.1:${target.port}/asset.bin",
                            timeout = 5000,
                            httpPort = proxy.port,
                            proxyUsername = "proxy-user",
                            proxyPassword = "wrong-pass"
                        ),
                        failedHttpsFile
                    )

                    assertEquals(HttpUtil.DownloadResult.Failure, ok)
                    assertFalse(failedHttpsFile.exists())
                    assertEquals(listOf(wrongAuth), proxy.connectAuthHeaders.toList())
                    assertEquals(0, target.receivedHeaders.size)
                }
            }
        }

        HttpTargetServer("secret").use { target ->
            LocalProxyFixture(expectedAuth).use { proxy ->
                val ok = HttpUtil.downloadToFile(
                    UrlContentRequest(
                        url = "http://127.0.0.1:${target.port}/asset.bin",
                        timeout = 5000,
                        httpPort = proxy.port,
                        proxyUsername = "proxy-user",
                        proxyPassword = "wrong-pass"
                    ),
                    failedHttpFile
                )

                assertEquals(HttpUtil.DownloadResult.Failure, ok)
                assertFalse(failedHttpFile.exists())
                assertEquals(listOf(null, wrongAuth), proxy.httpAuthHeaders.toList())
                assertEquals(0, target.receivedHeaders.size)
            }
        }
    }

    @Test
    fun getUrlContentAndDownloadToFileStripProxyAuthorizationOnHttpToHttpsRedirect(@TempDir tempDir: Path) {
        val expectedAuth = Credentials.basic("proxy-user", "proxy-pass")
        val targetFile = tempDir.resolve("redirected.bin").toFile()
        withLocalTlsTrust { sslContext ->
            HttpsTargetServer(sslContext, "redirected-over-tls").use { httpsTarget ->
                val redirectUrl = "https://127.0.0.1:${httpsTarget.port}/final.txt"
                HttpTargetServer(
                    responseBody = "",
                    statusCode = 302,
                    extraHeaders = listOf("Location" to redirectUrl)
                ).use { httpRedirector ->
                    LocalProxyFixture(expectedAuth).use { proxy ->
                        val content = HttpUtil.getUrlContent(
                            UrlContentRequest(
                                url = "http://127.0.0.1:${httpRedirector.port}/start",
                                timeout = 5000,
                                httpPort = proxy.port,
                                proxyUsername = "proxy-user",
                                proxyPassword = "proxy-pass"
                            )
                        )
                        assertEquals("redirected-over-tls", content)

                        val downloaded = HttpUtil.downloadToFile(
                            UrlContentRequest(
                                url = "http://127.0.0.1:${httpRedirector.port}/start",
                                timeout = 5000,
                                httpPort = proxy.port,
                                proxyUsername = "proxy-user",
                                proxyPassword = "proxy-pass"
                            ),
                            targetFile
                        )
                        assertEquals(HttpUtil.DownloadResult.Success, downloaded)
                        assertEquals("redirected-over-tls", targetFile.readText(StandardCharsets.UTF_8))

                        assertEquals(listOf(null, expectedAuth, null, expectedAuth), proxy.httpAuthHeaders.toList())
                        assertEquals(listOf(expectedAuth, expectedAuth), proxy.connectAuthHeaders.toList())
                        assertEquals(2, httpsTarget.receivedHeaders.size)
                        for (headers in httpsTarget.receivedHeaders) {
                            assertTrue(
                                headers.none { (name, _) -> name.equals("Proxy-Authorization", ignoreCase = true) },
                                "HTTPS destination after HTTP redirect must not receive Proxy-Authorization, got: $headers"
                            )
                        }
                    }
                }
            }
        }
    }

    private class LocalTlsMaterial(
        val serverContext: SSLContext,
        val keystoreFile: File,
        val password: String
    )

    private class HttpTargetServer(
        private val responseBody: String,
        private val statusCode: Int = 200,
        private val extraHeaders: List<Pair<String, String>> = emptyList()
    ) : Closeable {
        private val serverSocket = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        private val activeSockets = ConcurrentHashMap.newKeySet<Socket>()
        private val handlers = CopyOnWriteArrayList<Thread>()
        val port: Int get() = serverSocket.localPort
        val receivedHeaders = CopyOnWriteArrayList<List<Pair<String, String>>>()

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
                        socket.use { client ->
                            try {
                                client.soTimeout = 5000
                                val headerBlock = readHttpHeaderBlock(client.getInputStream()) ?: return@use
                                val lines = headerBlock.split("\r\n")
                                val headers = lines.drop(1)
                                    .filter { it.isNotEmpty() }
                                    .mapNotNull { line ->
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
                                    append("Content-Type: text/plain; charset=utf-8\r\n")
                                    append("Content-Length: ").append(bodyBytes.size).append("\r\n")
                                    append("Connection: close\r\n\r\n")
                                }.toByteArray(StandardCharsets.ISO_8859_1)
                                client.getOutputStream().apply {
                                    write(response)
                                    write(bodyBytes)
                                    flush()
                                }
                            } catch (_: IOException) {
                                // Ignore disconnect during teardown.
                            }
                        }
                    } finally {
                        activeSockets.remove(socket)
                    }
                }.apply {
                    isDaemon = true
                    start()
                }
                handlers.add(handler)
            }
        }.apply {
            isDaemon = true
            start()
        }

        override fun close() {
            closeQuietly(serverSocket)
            activeSockets.forEach(::closeQuietly)
            worker.join(1000)
            handlers.forEach { it.join(500) }
        }
    }

    private class HttpsTargetServer(
        sslContext: SSLContext,
        private val responseBody: String,
        private val status: String = "200 OK",
    ) : Closeable {
        private val serverSocket = (sslContext.serverSocketFactory.createServerSocket(
            0,
            50,
            InetAddress.getLoopbackAddress()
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
                                val headers = lines.drop(1)
                                    .filter { it.isNotEmpty() }
                                    .mapNotNull { line ->
                                        val idx = line.indexOf(':')
                                        if (idx <= 0) null else line.substring(0, idx).trim() to line.substring(idx + 1).trim()
                                    }
                                receivedHeaders.add(headers)
                                val bodyBytes = responseBody.toByteArray(StandardCharsets.UTF_8)
                                val response = buildString {
                                    append("HTTP/1.1 $status\r\n")
                                    append("Content-Type: text/plain; charset=utf-8\r\n")
                                    append("Content-Length: ").append(bodyBytes.size).append("\r\n")
                                    append("Connection: close\r\n\r\n")
                                }.toByteArray(StandardCharsets.ISO_8859_1)
                                client.outputStream.apply {
                                    write(response)
                                    write(bodyBytes)
                                    flush()
                                }
                            } catch (_: IOException) {
                                // Ignore disconnect during teardown.
                            }
                        }
                    } finally {
                        activeSockets.remove(socket)
                    }
                }.apply {
                    isDaemon = true
                    start()
                }
                handlers.add(handler)
            }
        }.apply {
            isDaemon = true
            start()
        }

        override fun close() {
            closeQuietly(serverSocket)
            activeSockets.forEach(::closeQuietly)
            worker.join(1000)
            handlers.forEach { it.join(500) }
        }
    }

    private class LocalProxyFixture(
        private val expectedProxyAuth: String
    ) : Closeable {
        private val serverSocket = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        private val activeSockets = ConcurrentHashMap.newKeySet<Socket>()
        private val handlers = CopyOnWriteArrayList<Thread>()
        val port: Int get() = serverSocket.localPort
        val connectAuthHeaders = CopyOnWriteArrayList<String?>()
        val httpAuthHeaders = CopyOnWriteArrayList<String?>()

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
                }.apply {
                    isDaemon = true
                    start()
                }
                handlers.add(handler)
            }
        }.apply {
            isDaemon = true
            start()
        }

        private fun handleClient(client: Socket) {
            client.use { sock ->
                try {
                    sock.soTimeout = 5000
                    val input = sock.getInputStream()
                    val output = sock.getOutputStream()
                    val headerBlock = readHttpHeaderBlock(input) ?: return
                    val lines = headerBlock.split("\r\n")
                    val requestParts = lines.firstOrNull()?.split(" ").orEmpty()
                    if (requestParts.size < 2) return

                    val method = requestParts[0]
                    val rawTarget = requestParts[1]
                    val proxyAuth = lines.drop(1).firstNotNullOfOrNull { line ->
                        val idx = line.indexOf(':')
                        if (idx > 0 && line.substring(0, idx).trim().equals("Proxy-Authorization", ignoreCase = true)) {
                            line.substring(idx + 1).trim()
                        } else {
                            null
                        }
                    }

                    if (method == "CONNECT") {
                        connectAuthHeaders.add(proxyAuth)
                        if (proxyAuth != expectedProxyAuth) {
                            send407(output)
                            return
                        }
                        val colon = rawTarget.lastIndexOf(':')
                        val targetHost = rawTarget.substring(0, colon)
                        val targetPort = rawTarget.substring(colon + 1).toInt()
                        check(targetHost == "127.0.0.1") { "Refusing non-loopback CONNECT target: $targetHost" }

                        val upstream = Socket(InetAddress.getLoopbackAddress(), targetPort)
                        activeSockets.add(upstream)
                        try {
                            upstream.use { up ->
                                up.soTimeout = 5000
                                output.write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray(StandardCharsets.ISO_8859_1))
                                output.flush()
                                relayBidirectional(sock, input, output, up)
                            }
                        } finally {
                            activeSockets.remove(upstream)
                        }
                    } else {
                        httpAuthHeaders.add(proxyAuth)
                        if (proxyAuth != expectedProxyAuth) {
                            send407(output)
                            return
                        }
                        val uri = URI(rawTarget)
                        check(uri.host == "127.0.0.1") { "Refusing non-loopback HTTP proxy target: ${uri.host}" }
                        val pathAndQuery = (uri.rawPath ?: "/").ifEmpty { "/" } +
                            (uri.rawQuery?.let { "?$it" } ?: "")
                        val upstream = Socket(InetAddress.getLoopbackAddress(), uri.port)
                        activeSockets.add(upstream)
                        try {
                            upstream.use { up ->
                                up.soTimeout = 5000
                                val forwarded = buildString {
                                    append(method).append(' ').append(pathAndQuery).append(" HTTP/1.1\r\n")
                                    for (line in lines.drop(1)) {
                                        if (line.isEmpty()) continue
                                        val idx = line.indexOf(':')
                                        val name = if (idx > 0) line.substring(0, idx).trim() else ""
                                        if (name.equals("Proxy-Authorization", ignoreCase = true) ||
                                            name.equals("Proxy-Connection", ignoreCase = true)
                                        ) {
                                            continue
                                        }
                                        append(line).append("\r\n")
                                    }
                                    append("\r\n")
                                }.toByteArray(StandardCharsets.ISO_8859_1)
                                up.getOutputStream().apply {
                                    write(forwarded)
                                    flush()
                                }
                                up.getInputStream().copyTo(output)
                                output.flush()
                            }
                        } finally {
                            activeSockets.remove(upstream)
                        }
                    }
                } catch (_: IOException) {
                    // Ignore disconnect during teardown.
                }
            }
        }

        private fun send407(output: OutputStream) {
            val resp = "HTTP/1.1 407 Proxy Authentication Required\r\n" +
                "Proxy-Authenticate: Basic realm=\"ProxyTest\"\r\n" +
                "Content-Length: 0\r\n" +
                "Connection: close\r\n\r\n"
            output.write(resp.toByteArray(StandardCharsets.ISO_8859_1))
            output.flush()
        }

        private fun relayBidirectional(
            clientSocket: Socket,
            clientInput: InputStream,
            clientOutput: OutputStream,
            upstream: Socket
        ) {
            val done = CountDownLatch(2)
            val c2u = Thread {
                try {
                    clientInput.copyTo(upstream.getOutputStream())
                    upstream.shutdownOutput()
                } catch (_: IOException) {
                } finally {
                    done.countDown()
                }
            }.apply {
                isDaemon = true
                start()
            }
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
        @Volatile
        private var cachedTlsDir: Path? = null

        @Volatile
        private var cachedTls: LocalTlsMaterial? = null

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
                    val dir = Files.createTempDirectory("httputil-tls-test")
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

        private fun <T> withLocalTlsTrust(block: (SSLContext) -> T): T {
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
                "-keypass", password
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
