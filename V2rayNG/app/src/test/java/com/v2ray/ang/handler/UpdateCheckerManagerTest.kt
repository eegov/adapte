package com.v2ray.ang.handler

import com.v2ray.ang.AppConfig
import com.v2ray.ang.BuildConfig
import com.v2ray.ang.dto.CheckUpdateStatus
import com.v2ray.ang.dto.GitHubRelease
import com.v2ray.ang.dto.UrlContentRequest
import com.v2ray.ang.util.HttpUtil
import com.v2ray.ang.util.LogUtil
import okhttp3.Credentials
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.ResourceLock
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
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
class UpdateCheckerManagerTest {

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
    fun stableCheckReturnsNoReleasesWhenLatestIs404AndListIsEmpty() {
        FixtureServer(
            mapOf(
                LATEST_PATH to (404 to """{"message":"Not Found"}"""),
                RELEASES_PATH to (200 to "[]")
            )
        ).use { server ->
            val result = resolve(includePreRelease = false, apiUrl = server.apiUrl)

            assertFalse(result.hasUpdate)
            assertEquals(CheckUpdateStatus.NO_RELEASES, result.status)
            assertNull(result.downloadUrl)
            assertEquals(listOf(LATEST_PATH, RELEASES_PATH), server.requestedPaths.toList())
        }
    }

    @Test
    fun preReleaseCheckReturnsNoReleasesWhenListIsEmpty() {
        FixtureServer(
            mapOf(RELEASES_PATH to (200 to "[]"))
        ).use { server ->
            val result = resolve(includePreRelease = true, apiUrl = server.apiUrl)

            assertFalse(result.hasUpdate)
            assertEquals(CheckUpdateStatus.NO_RELEASES, result.status)
            assertNull(result.downloadUrl)
            assertEquals(listOf(RELEASES_PATH), server.requestedPaths.toList())
        }
    }

    @Test
    fun stableCheckReturnsNoStableReleasesWhenListHasOnlyPreReleases() {
        val preReleaseOnlyJson = """[{"tag_name":"v9.0.0","body":"Preview","prerelease":true,"assets":[]}]"""
        FixtureServer(
            mapOf(
                LATEST_PATH to (404 to """{"message":"Not Found"}"""),
                RELEASES_PATH to (200 to preReleaseOnlyJson)
            )
        ).use { server ->
            val result = resolve(includePreRelease = false, apiUrl = server.apiUrl)

            assertFalse(result.hasUpdate)
            assertEquals(CheckUpdateStatus.NO_STABLE_RELEASES, result.status)
            assertNull(result.downloadUrl)
            assertEquals(listOf(LATEST_PATH, RELEASES_PATH), server.requestedPaths.toList())
        }
    }

    @Test
    fun stableCheckReturnsRepositoryNotFoundWhenBothEndpointsReturn404() {
        FixtureServer(
            mapOf(
                LATEST_PATH to (404 to """{"message":"Not Found"}"""),
                RELEASES_PATH to (404 to """{"message":"Not Found"}""")
            )
        ).use { server ->
            val error = assertThrows(UpdateCheckException::class.java) {
                resolve(includePreRelease = false, apiUrl = server.apiUrl)
            }

            assertEquals(UpdateCheckException.Reason.REPOSITORY_NOT_FOUND, error.reason)
            assertEquals(404, error.httpCode)
            assertEquals(listOf(LATEST_PATH, RELEASES_PATH), server.requestedPaths.toList())
        }
    }

    @Test
    fun rateLimit403FailsWithHttpErrorWithoutFallbackRequest() {
        FixtureServer(
            mapOf(
                LATEST_PATH to (403 to """{"message":"API rate limit exceeded"}"""),
                RELEASES_PATH to (403 to """{"message":"API rate limit exceeded"}""")
            )
        ).use { server ->
            val stableError = assertThrows(UpdateCheckException::class.java) {
                resolve(includePreRelease = false, apiUrl = server.apiUrl)
            }
            assertEquals(UpdateCheckException.Reason.HTTP_ERROR, stableError.reason)
            assertEquals(403, stableError.httpCode)
            assertEquals(listOf(LATEST_PATH), server.requestedPaths.toList())

            val preReleaseError = assertThrows(UpdateCheckException::class.java) {
                resolve(includePreRelease = true, apiUrl = server.apiUrl)
            }
            assertEquals(UpdateCheckException.Reason.HTTP_ERROR, preReleaseError.reason)
            assertEquals(403, preReleaseError.httpCode)
            assertEquals(listOf(LATEST_PATH, RELEASES_PATH), server.requestedPaths.toList())
        }
    }

    @Test
    fun networkErrorFailsWithNetworkReasonInBothModes() {
        val closedPort = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }
        val unreachableApiUrl = "http://127.0.0.1:$closedPort$RELEASES_PATH"

        val stableError = assertThrows(UpdateCheckException::class.java) {
            resolve(includePreRelease = false, apiUrl = unreachableApiUrl)
        }
        assertEquals(UpdateCheckException.Reason.NETWORK, stableError.reason)

        val preReleaseError = assertThrows(UpdateCheckException::class.java) {
            resolve(includePreRelease = true, apiUrl = unreachableApiUrl)
        }
        assertEquals(UpdateCheckException.Reason.NETWORK, preReleaseError.reason)
    }

    @Test
    fun invalidJsonResponsesFailInsteadOfReportingUpToDate() {
        val invalidFixtures = listOf(
            Triple(false, mapOf(LATEST_PATH to (200 to "not json")), "malformed latest json"),
            Triple(false, mapOf(LATEST_PATH to (200 to """{"message":"x"}""")), "missing tag_name"),
            Triple(
                false,
                mapOf(
                    LATEST_PATH to (404 to """{"message":"Not Found"}"""),
                    RELEASES_PATH to (200 to "garbage")
                ),
                "malformed releases list"
            ),
            Triple(true, mapOf(RELEASES_PATH to (200 to "{}")), "object instead of array")
        )

        for ((includePreRelease, routes, label) in invalidFixtures) {
            FixtureServer(routes).use { server ->
                val error = assertThrows(UpdateCheckException::class.java, {
                    resolve(includePreRelease = includePreRelease, apiUrl = server.apiUrl)
                }, label)
                assertEquals(UpdateCheckException.Reason.INVALID_RESPONSE, error.reason, label)
            }
        }
    }

    @Test
    fun stableCheckFailsAsInconsistentWhenLatestIs404ButListContainsStableRelease() {
        val listWithStable = """[{"tag_name":"v2.5.0","body":"Stable","prerelease":false,"assets":[]}]"""
        FixtureServer(
            mapOf(
                LATEST_PATH to (404 to """{"message":"Not Found"}"""),
                RELEASES_PATH to (200 to listWithStable)
            )
        ).use { server ->
            val error = assertThrows(UpdateCheckException::class.java) {
                resolve(includePreRelease = false, apiUrl = server.apiUrl)
            }

            assertEquals(UpdateCheckException.Reason.INCONSISTENT_RESPONSE, error.reason)
        }
    }

    @Test
    fun validForkReleaseSelectsMatchingFlavorAbiAndPreRelease() {
        val stableJson = releaseJson(
            tagName = "v2.5.0",
            body = "Release notes 2.5.0",
            prerelease = false
        )
        val preReleaseListJson = "[" +
            releaseJson(tagName = "v2.6.0", body = "Preview notes 2.6.0", prerelease = true) +
            "," +
            stableJson +
            "]"

        FixtureServer(
            mapOf(
                LATEST_PATH to (200 to stableJson),
                RELEASES_PATH to (200 to preReleaseListJson)
            )
        ).use { server ->
            val playstoreResult = resolve(
                includePreRelease = false,
                apiUrl = server.apiUrl,
                applicationId = "io.github.eegov.adapte"
            )
            assertTrue(playstoreResult.hasUpdate)
            assertEquals(CheckUpdateStatus.UPDATE_AVAILABLE, playstoreResult.status)
            assertEquals("2.5.0", playstoreResult.latestVersion)
            assertEquals("Release notes 2.5.0", playstoreResult.releaseNotes)
            assertFalse(playstoreResult.isPreRelease)
            assertEquals(
                "https://github.com/eegov/adapte/releases/download/v2.5.0/v2rayNG_2.5.0_arm64-v8a.apk",
                playstoreResult.downloadUrl
            )
            assertTrue(playstoreResult.downloadUrl?.contains("/eegov/adapte/") == true)
            assertFalse(playstoreResult.downloadUrl?.contains("2dust") == true)

            val fdroidResult = resolve(
                includePreRelease = false,
                apiUrl = server.apiUrl,
                applicationId = "io.github.eegov.adapte.fdroid"
            )
            assertTrue(fdroidResult.hasUpdate)
            assertEquals(
                "https://github.com/eegov/adapte/releases/download/v2.5.0/v2rayNG_2.5.0-fdroid_arm64-v8a.apk",
                fdroidResult.downloadUrl
            )

            val preReleaseResult = resolve(
                includePreRelease = true,
                apiUrl = server.apiUrl,
                applicationId = "io.github.eegov.adapte"
            )
            assertTrue(preReleaseResult.hasUpdate)
            assertEquals(CheckUpdateStatus.UPDATE_AVAILABLE, preReleaseResult.status)
            assertEquals("2.6.0", preReleaseResult.latestVersion)
            assertEquals("Preview notes 2.6.0", preReleaseResult.releaseNotes)
            assertTrue(preReleaseResult.isPreRelease)
            assertEquals(
                "https://github.com/eegov/adapte/releases/download/v2.6.0/v2rayNG_2.6.0_arm64-v8a.apk",
                preReleaseResult.downloadUrl
            )
        }
    }

    @Test
    fun firstAdapteReleaseMatchesEachArmAbiAndOnlyUpdatesOlderVersions() {
        val base = "https://github.com/eegov/adapte/releases/download/v1.0.0"
        val abis = listOf("arm64-v8a", "armeabi-v7a")
        val assets = abis.joinToString { abi ->
            val file = "Adapte_1.0.0_$abi.apk"
            """{"name":"$file","browser_download_url":"$base/$file"}"""
        }
        val release = """{"tag_name":"v1.0.0","body":"First release","prerelease":false,"assets":[$assets]}"""
        FixtureServer(mapOf(LATEST_PATH to (200 to release))).use { server ->
            for (abi in abis) {
                val update = resolve(false, server.apiUrl, "0.9.9", abi)
                assertEquals(CheckUpdateStatus.UPDATE_AVAILABLE, update.status)
                assertEquals("$base/Adapte_1.0.0_$abi.apk", update.downloadUrl)
                val current = resolve(false, server.apiUrl, "1.0.0", abi)
                assertEquals(CheckUpdateStatus.UP_TO_DATE, current.status)
            }
        }
    }

    @Test
    fun adapteVersionsAreComparedNumberByNumber() {
        val order = listOf("1.0.0", "1.0.1", "1.0.10", "1.1.0", "1.10.0", "2.0.0")
        for ((i, installed) in order.withIndex()) for ((j, published) in order.withIndex()) {
            FixtureServer(mapOf(LATEST_PATH to (200 to releaseJson("v$published", "Notes", false)))).use { server ->
                val expected = if (j > i) CheckUpdateStatus.UPDATE_AVAILABLE else CheckUpdateStatus.UP_TO_DATE
                assertEquals(expected, resolve(false, server.apiUrl, installed).status, "$installed -> $published")
            }
        }
    }

    @Test
    fun buildVersionIsAReleaseTagTheUpdateCheckCanRead() {
        assertTrue(Regex("""\d+\.\d+\.\d+""").matches(BuildConfig.VERSION_NAME), BuildConfig.VERSION_NAME)
    }

    @Test
    fun subscriptionUsesUpstreamVersionUnlessOverridden() {
        // Compared with the build, not a literal, so an upstream version bump does not break the test.
        val upstreamVersion = BuildConfig.V2RAYNG_VERSION
        assertTrue(Regex("""\d+\.\d+\.\d+""").matches(upstreamVersion), upstreamVersion)
        for (agent in listOf(null, "CustomAgent")) {
            HttpTargetServer("ok").use { target ->
                HttpUtil.getUrlContentWithUserAgent(
                    UrlContentRequest("http://127.0.0.1:${target.port}/", userAgent = agent)
                )
                val header = target.receivedHeaders.single().single { it.first.equals("User-Agent", true) }
                assertEquals(agent ?: "v2rayNG/$upstreamVersion", header.second)
            }
        }
    }

    @Test
    fun sameOrOlderForkVersionReportsUpToDate() {
        FixtureServer(
            mapOf(LATEST_PATH to (200 to releaseJson("v2.4.7", "Current", false)))
        ).use { server ->
            val currentResult = resolve(includePreRelease = false, apiUrl = server.apiUrl)
            assertFalse(currentResult.hasUpdate)
            assertEquals(CheckUpdateStatus.UP_TO_DATE, currentResult.status)
        }

        FixtureServer(
            mapOf(LATEST_PATH to (200 to releaseJson("v2.4.6", "Older", false)))
        ).use { server ->
            val olderResult = resolve(includePreRelease = false, apiUrl = server.apiUrl)
            assertFalse(olderResult.hasUpdate)
            assertEquals(CheckUpdateStatus.UP_TO_DATE, olderResult.status)
        }
    }

    @Test
    fun configuredApiUrlPointsToAdapteFork() {
        assertEquals("https://api.github.com/repos/eegov/adapte/releases", AppConfig.APP_API_URL)
    }

    @Test
    fun getDownloadUrlValidatesAssetNameAbiAndParsedUrl() {
        val validUrl = "https://github.com/eegov/adapte/releases/download/v2.5.0/v2rayNG_2.5.0_arm64-v8a.apk"
        val validAsset = GitHubRelease.Asset("v2rayNG_2.5.0_arm64-v8a.apk", validUrl)
        val sigAsset = GitHubRelease.Asset(
            "v2rayNG_2.5.0_arm64-v8a.apk.sig",
            "https://github.com/eegov/adapte/releases/download/v2.5.0/v2rayNG_2.5.0_arm64-v8a.apk.sig"
        )

        // Valid APK link is accepted.
        assertEquals(
            validUrl,
            UpdateCheckerManager.getDownloadUrl(releaseWithAssets(validAsset), "arm64-v8a", "io.github.eegov.adapte")
        )

        // .apk.sig alone is rejected; when listed before valid .apk it is skipped.
        assertNull(
            UpdateCheckerManager.getDownloadUrl(releaseWithAssets(sigAsset), "arm64-v8a", "io.github.eegov.adapte")
        )
        assertEquals(
            validUrl,
            UpdateCheckerManager.getDownloadUrl(releaseWithAssets(sigAsset, validAsset), "arm64-v8a", "io.github.eegov.adapte")
        )

        // Unmatched ABI (including x86 vs x86_64) is rejected; exact x86 APK is accepted.
        val x8664Asset = GitHubRelease.Asset(
            "v2rayNG_2.5.0_x86_64.apk",
            "https://github.com/eegov/adapte/releases/download/v2.5.0/v2rayNG_2.5.0_x86_64.apk"
        )
        val x86Asset = GitHubRelease.Asset(
            "v2rayNG_2.5.0_x86.apk",
            "https://github.com/eegov/adapte/releases/download/v2.5.0/v2rayNG_2.5.0_x86.apk"
        )
        assertNull(
            UpdateCheckerManager.getDownloadUrl(releaseWithAssets(validAsset, x8664Asset), "armeabi-v7a", "io.github.eegov.adapte")
        )
        assertNull(
            UpdateCheckerManager.getDownloadUrl(releaseWithAssets(x8664Asset), "x86", "io.github.eegov.adapte")
        )
        assertEquals(
            x86Asset.browserDownloadUrl,
            UpdateCheckerManager.getDownloadUrl(releaseWithAssets(x8664Asset, x86Asset), "x86", "io.github.eegov.adapte")
        )

        val rejectedUrls = listOf(
            "foreign repo" to "https://github.com/2dust/v2rayNG/releases/download/v2.5.0/v2rayNG_2.5.0_arm64-v8a.apk",
            "lookalike host" to "https://github.com.example.org/eegov/adapte/releases/download/v2.5.0/v2rayNG_2.5.0_arm64-v8a.apk",
            "userinfo user:pass" to "https://user:pass@github.com/eegov/adapte/releases/download/v2.5.0/v2rayNG_2.5.0_arm64-v8a.apk",
            "userinfo user only" to "https://user@github.com/eegov/adapte/releases/download/v2.5.0/v2rayNG_2.5.0_arm64-v8a.apk",
            "empty userinfo @" to "https://@github.com/eegov/adapte/releases/download/v2.5.0/v2rayNG_2.5.0_arm64-v8a.apk",
            "plain http" to "http://github.com/eegov/adapte/releases/download/v2.5.0/v2rayNG_2.5.0_arm64-v8a.apk",
            "path traversal" to "https://github.com/eegov/adapte/releases/download/v2.5.0/../../../2dust/v2rayNG/releases/download/v2.5.0/v2rayNG_2.5.0_arm64-v8a.apk",
            "encoded traversal" to "https://github.com/eegov/adapte/releases/download/v2.5.0/%2e%2e/%2e%2e/other/v2rayNG_2.5.0_arm64-v8a.apk",
            "substring in wrong host path" to "https://evil.example/https://github.com/eegov/adapte/releases/download/v2.5.0/v2rayNG_2.5.0_arm64-v8a.apk",
            "non-default port" to "https://github.com:8443/eegov/adapte/releases/download/v2.5.0/v2rayNG_2.5.0_arm64-v8a.apk",
            "url ends with .apk.sig" to "https://github.com/eegov/adapte/releases/download/v2.5.0/v2rayNG_2.5.0_arm64-v8a.apk.sig",
            "query string" to "https://github.com/eegov/adapte/releases/download/v2.5.0/v2rayNG_2.5.0_arm64-v8a.apk?redirect=https://evil.example"
        )

        for ((label, url) in rejectedUrls) {
            val asset = GitHubRelease.Asset("v2rayNG_2.5.0_arm64-v8a.apk", url)
            assertNull(
                UpdateCheckerManager.getDownloadUrl(releaseWithAssets(asset), "arm64-v8a", "io.github.eegov.adapte"),
                "Expected URL to be rejected: $label"
            )
        }
    }

    @Test
    fun resolveUpdateReturnsNoCompatibleApkStatusWhenNoValidAssetMatches() {
        val noMatchingApkJson = """
            {
              "tag_name": "v2.5.0",
              "body": "Notes",
              "prerelease": false,
              "assets": [
                {
                  "name": "v2rayNG_2.5.0_arm64-v8a.apk.sig",
                  "browser_download_url": "https://github.com/eegov/adapte/releases/download/v2.5.0/v2rayNG_2.5.0_arm64-v8a.apk.sig"
                },
                {
                  "name": "v2rayNG_2.5.0_x86_64.apk",
                  "browser_download_url": "https://github.com/eegov/adapte/releases/download/v2.5.0/v2rayNG_2.5.0_x86_64.apk"
                }
              ]
            }
        """.trimIndent()

        FixtureServer(mapOf(LATEST_PATH to (200 to noMatchingApkJson))).use { server ->
            val result = resolve(includePreRelease = false, apiUrl = server.apiUrl, abi = "arm64-v8a")

            assertFalse(result.hasUpdate)
            assertEquals(CheckUpdateStatus.NO_COMPATIBLE_APK, result.status)
            assertEquals("2.5.0", result.latestVersion)
            assertNull(result.downloadUrl)
        }
    }

    @Test
    fun resolveUpdateHandlesNullFieldsAndMalformedAssetsWithoutNpe() {
        val missingAssetsJson = """{"tag_name":"v2.5.0","body":null,"prerelease":false}"""
        val nullAssetsJson = """{"tag_name":"v2.5.0","body":null,"assets":null}"""
        val partialAssetsJson = """
            {
              "tag_name": "v2.5.0",
              "body": null,
              "prerelease": false,
              "assets": [
                null,
                {"name": null, "browser_download_url": "https://github.com/eegov/adapte/releases/download/v2.5.0/v2rayNG_2.5.0_arm64-v8a.apk"},
                {"name": "v2rayNG_2.5.0_arm64-v8a.apk", "browser_download_url": null},
                {
                  "name": "v2rayNG_2.5.0_arm64-v8a.apk",
                  "browser_download_url": "https://github.com/eegov/adapte/releases/download/v2.5.0/v2rayNG_2.5.0_arm64-v8a.apk"
                }
              ]
            }
        """.trimIndent()
        val nonArrayAssetsJson = """{"tag_name":"v2.5.0","assets":"invalid"}"""

        FixtureServer(mapOf(LATEST_PATH to (200 to missingAssetsJson))).use { server ->
            val result = resolve(includePreRelease = false, apiUrl = server.apiUrl)
            assertFalse(result.hasUpdate)
            assertEquals(CheckUpdateStatus.NO_COMPATIBLE_APK, result.status)
            assertEquals("", result.releaseNotes)
        }

        FixtureServer(mapOf(LATEST_PATH to (200 to nullAssetsJson))).use { server ->
            val result = resolve(includePreRelease = false, apiUrl = server.apiUrl)
            assertFalse(result.hasUpdate)
            assertEquals(CheckUpdateStatus.NO_COMPATIBLE_APK, result.status)
        }

        FixtureServer(mapOf(LATEST_PATH to (200 to partialAssetsJson))).use { server ->
            val result = resolve(includePreRelease = false, apiUrl = server.apiUrl)
            assertTrue(result.hasUpdate)
            assertEquals(CheckUpdateStatus.UPDATE_AVAILABLE, result.status)
            assertEquals("", result.releaseNotes)
            assertEquals(
                "https://github.com/eegov/adapte/releases/download/v2.5.0/v2rayNG_2.5.0_arm64-v8a.apk",
                result.downloadUrl
            )
        }

        FixtureServer(mapOf(LATEST_PATH to (200 to nonArrayAssetsJson))).use { server ->
            val error = assertThrows(UpdateCheckException::class.java) {
                resolve(includePreRelease = false, apiUrl = server.apiUrl)
            }
            assertEquals(UpdateCheckException.Reason.INVALID_RESPONSE, error.reason)
        }
    }

    @Test
    fun fetchOnceWrapsInvalidProxyPortInFailure() {
        val result = UpdateCheckerManager.fetchOnce(
            url = "https://127.0.0.1:443$LATEST_PATH",
            httpPort = 70000,
            proxyUsername = null,
            proxyPassword = null
        )
        val failure = assertInstanceOf(UpdateHttpResult.Failure::class.java, result)
        assertInstanceOf(IllegalArgumentException::class.java, failure.error)
    }

    @Test
    fun fetchOnceDoesNotLeakProxyAuthorizationAcrossHttpToHttpsRedirect() {
        val expectedAuth = Credentials.basic("proxy-user", "proxy-pass")
        val payload = """{"tag_name":"v2.5.0","body":"redirected","prerelease":false,"assets":[]}"""
        withLocalTlsTrust { tlsContext ->
            HttpsTargetServer(tlsContext, payload).use { httpsTarget ->
                val redirectUrl = "https://127.0.0.1:${httpsTarget.port}$LATEST_PATH"
                HttpTargetServer(
                    responseBody = "",
                    statusCode = 302,
                    extraHeaders = listOf("Location" to redirectUrl)
                ).use { httpRedirector ->
                    LocalProxyFixture(expectedAuth).use { proxy ->
                        val result = UpdateCheckerManager.fetchOnce(
                            url = "http://127.0.0.1:${httpRedirector.port}$LATEST_PATH",
                            httpPort = proxy.port,
                            proxyUsername = "proxy-user",
                            proxyPassword = "proxy-pass"
                        )

                        val response = assertInstanceOf(UpdateHttpResult.Response::class.java, result)
                        assertEquals(200, response.code)
                        assertEquals(payload, response.body)
                        assertEquals(listOf(null, expectedAuth), proxy.httpAuthHeaders.toList())
                        assertEquals(listOf(expectedAuth), proxy.connectAuthHeaders.toList())
                        assertEquals(1, httpsTarget.receivedHeaders.size)
                        val targetHeaders = httpsTarget.receivedHeaders.single()
                        assertTrue(
                            targetHeaders.none { (name, _) -> name.equals("Proxy-Authorization", ignoreCase = true) },
                            "HTTPS target after HTTP redirect must not receive Proxy-Authorization, got: $targetHeaders"
                        )
                    }
                }
            }
        }
    }

    @Test
    fun fetchOnceAuthenticatesOnlyWithProxyOnHttpsConnectAndNeverLeaksHeaderToTarget() {
        val expectedAuth = Credentials.basic("proxy-user", "proxy-pass")
        val payload = """{"tag_name":"v2.5.0","body":"ok","prerelease":false,"assets":[]}"""
        withLocalTlsTrust { tlsContext ->
            HttpsTargetServer(tlsContext, payload).use { target ->
                LocalProxyFixture(expectedAuth).use { proxy ->
                    val result = UpdateCheckerManager.fetchOnce(
                        url = "https://127.0.0.1:${target.port}$LATEST_PATH",
                        httpPort = proxy.port,
                        proxyUsername = "proxy-user",
                        proxyPassword = "proxy-pass"
                    )

                    val response = assertInstanceOf(UpdateHttpResult.Response::class.java, result)
                    assertEquals(200, response.code)
                    assertEquals(payload, response.body)
                    // OkHttp invokes proxyAuthenticator preemptively for CONNECT (OkHttp-Preemptive),
                    // sending Proxy-Authorization only on CONNECT and never inside the TLS tunnel.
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
    fun fetchOnceHandles407ChallengeThenValidCredentialsOverHttpProxy() {
        val expectedAuth = Credentials.basic("proxy-user", "proxy-pass")
        val payload = """{"tag_name":"v2.5.0","body":"ok","prerelease":false,"assets":[]}"""
        HttpTargetServer(payload).use { target ->
            LocalProxyFixture(expectedAuth).use { proxy ->
                val result = UpdateCheckerManager.fetchOnce(
                    url = "http://127.0.0.1:${target.port}$LATEST_PATH",
                    httpPort = proxy.port,
                    proxyUsername = "proxy-user",
                    proxyPassword = "proxy-pass"
                )

                val response = assertInstanceOf(UpdateHttpResult.Response::class.java, result)
                assertEquals(200, response.code)
                assertEquals(payload, response.body)
                assertEquals(listOf(null, expectedAuth), proxy.httpAuthHeaders.toList())
                assertEquals(1, target.receivedHeaders.size)
                assertTrue(
                    target.receivedHeaders.single().none { (name, _) ->
                        name.equals("Proxy-Authorization", ignoreCase = true)
                    }
                )
            }
        }
    }

    @Test
    fun fetchOnceStopsWithoutInfiniteRetriesWhenProxyRejectsCredentials() {
        val expectedAuth = Credentials.basic("proxy-user", "correct-pass")
        val wrongAuth = Credentials.basic("proxy-user", "wrong-pass")
        withLocalTlsTrust { tlsContext ->
            HttpsTargetServer(tlsContext, "should-not-reach").use { target ->
                LocalProxyFixture(expectedAuth).use { proxy ->
                    val result = UpdateCheckerManager.fetchOnce(
                        url = "https://127.0.0.1:${target.port}$LATEST_PATH",
                        httpPort = proxy.port,
                        proxyUsername = "proxy-user",
                        proxyPassword = "wrong-pass"
                    )

                    val failure = assertInstanceOf(UpdateHttpResult.Failure::class.java, result)
                    assertInstanceOf(IOException::class.java, failure.error)
                    assertEquals(listOf(wrongAuth), proxy.connectAuthHeaders.toList())
                    assertEquals(0, target.receivedHeaders.size)
                }
            }
        }

        HttpTargetServer("should-not-reach").use { target ->
            LocalProxyFixture(expectedAuth).use { proxy ->
                val result = UpdateCheckerManager.fetchOnce(
                    url = "http://127.0.0.1:${target.port}$LATEST_PATH",
                    httpPort = proxy.port,
                    proxyUsername = "proxy-user",
                    proxyPassword = "wrong-pass"
                )

                val response = assertInstanceOf(UpdateHttpResult.Response::class.java, result)
                assertEquals(407, response.code)
                assertEquals(listOf(null, wrongAuth), proxy.httpAuthHeaders.toList())
                assertEquals(0, target.receivedHeaders.size)
            }
        }
    }

    private fun releaseWithAssets(vararg assets: GitHubRelease.Asset): GitHubRelease {
        return GitHubRelease(
            tagName = "v2.5.0",
            body = "Release notes",
            assets = assets.toList(),
            prerelease = false
        )
    }

    private fun resolve(
        includePreRelease: Boolean,
        apiUrl: String,
        currentVersion: String = "2.4.7",
        abi: String = "arm64-v8a",
        applicationId: String = "io.github.eegov.adapte"
    ) = UpdateCheckerManager.resolveUpdate(
        includePreRelease = includePreRelease,
        apiUrl = apiUrl,
        currentVersion = currentVersion,
        abi = abi,
        applicationId = applicationId,
        fetch = ::fetchWithUrlConnection
    )

    private fun fetchWithUrlConnection(url: String): UpdateHttpResult {
        var connection: HttpURLConnection? = null
        return try {
            val conn = (URI(url).toURL().openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 2000
                readTimeout = 2000
                useCaches = false
            }
            connection = conn
            val code = conn.responseCode
            val stream = if (code >= 400) conn.errorStream else conn.inputStream
            val body = stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() } ?: ""
            UpdateHttpResult.Response(code, body)
        } catch (e: IOException) {
            UpdateHttpResult.Failure(e)
        } finally {
            connection?.disconnect()
        }
    }

    private fun releaseJson(tagName: String, body: String, prerelease: Boolean): String {
        val version = tagName.removePrefix("v")
        return """
            {
              "tag_name": "$tagName",
              "body": "$body",
              "prerelease": $prerelease,
              "published_at": "2026-12-20T00:00:00Z",
              "assets": [
                {
                  "name": "v2rayNG_${version}_arm64-v8a.apk",
                  "browser_download_url": "https://github.com/eegov/adapte/releases/download/$tagName/v2rayNG_${version}_arm64-v8a.apk"
                },
                {
                  "name": "v2rayNG_${version}-fdroid_arm64-v8a.apk",
                  "browser_download_url": "https://github.com/eegov/adapte/releases/download/$tagName/v2rayNG_${version}-fdroid_arm64-v8a.apk"
                },
                {
                  "name": "v2rayNG_${version}_x86_64.apk",
                  "browser_download_url": "https://github.com/eegov/adapte/releases/download/$tagName/v2rayNG_${version}_x86_64.apk"
                }
              ]
            }
        """.trimIndent()
    }

    private class FixtureServer(
        private val responses: Map<String, Pair<Int, String>>
    ) : Closeable {
        private val serverSocket = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        val requestedPaths = CopyOnWriteArrayList<String>()
        val apiUrl: String = "http://127.0.0.1:${serverSocket.localPort}$RELEASES_PATH"

        private val worker = Thread {
            while (!serverSocket.isClosed) {
                val socket = try {
                    serverSocket.accept()
                } catch (_: IOException) {
                    break
                }
                socket.use { client ->
                    try {
                        val reader = BufferedReader(InputStreamReader(client.getInputStream(), StandardCharsets.ISO_8859_1))
                        val requestLine = reader.readLine() ?: return@use
                        var headerLine = reader.readLine()
                        while (!headerLine.isNullOrEmpty()) {
                            headerLine = reader.readLine()
                        }

                        val path = requestLine.split(" ").getOrNull(1).orEmpty()
                        requestedPaths.add(path)
                        val (code, body) = responses[path] ?: (404 to """{"message":"Not Found"}""")
                        val bodyBytes = body.toByteArray(StandardCharsets.UTF_8)
                        val reason = when (code) {
                            200 -> "OK"
                            403 -> "Forbidden"
                            404 -> "Not Found"
                            else -> "Status"
                        }
                        val header = buildString {
                            append("HTTP/1.1 ").append(code).append(' ').append(reason).append("\r\n")
                            append("Content-Type: application/json; charset=utf-8\r\n")
                            append("Content-Length: ").append(bodyBytes.size).append("\r\n")
                            append("Connection: close\r\n\r\n")
                        }.toByteArray(StandardCharsets.ISO_8859_1)

                        client.getOutputStream().apply {
                            write(header)
                            write(bodyBytes)
                            flush()
                        }
                    } catch (_: IOException) {
                        // Ignore client disconnect during test teardown.
                    }
                }
            }
        }.apply {
            isDaemon = true
            start()
        }

        override fun close() {
            serverSocket.close()
            worker.join(1000)
        }
    }

    private class LocalTlsMaterial(
        val serverContext: SSLContext,
        val keystoreFile: File,
        val password: String
    )

    private class HttpsTargetServer(
        sslContext: SSLContext,
        private val responseBody: String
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
                                    append("HTTP/1.1 200 OK\r\n")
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
                                    append("Content-Type: application/json; charset=utf-8\r\n")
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

        private fun send407(output: java.io.OutputStream) {
            val resp = "HTTP/1.1 407 Proxy Authentication Required\r\n" +
                "Proxy-Authenticate: Basic realm=\"AdapteTest\"\r\n" +
                "Content-Length: 0\r\n" +
                "Connection: close\r\n\r\n"
            output.write(resp.toByteArray(StandardCharsets.ISO_8859_1))
            output.flush()
        }

        private fun relayBidirectional(
            clientSocket: Socket,
            clientInput: InputStream,
            clientOutput: java.io.OutputStream,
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
        private const val RELEASES_PATH = "/repos/eegov/adapte/releases"
        private const val LATEST_PATH = "/repos/eegov/adapte/releases/latest"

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
                    val dir = Files.createTempDirectory("adapte-tls-test")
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
