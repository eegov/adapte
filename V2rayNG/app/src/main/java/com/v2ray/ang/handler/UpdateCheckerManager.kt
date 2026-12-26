package com.v2ray.ang.handler

import android.os.Build
import com.google.gson.JsonElement
import com.google.gson.JsonParser
import com.v2ray.ang.AppConfig
import com.v2ray.ang.BuildConfig
import com.v2ray.ang.dto.CheckUpdateResult
import com.v2ray.ang.dto.CheckUpdateStatus
import com.v2ray.ang.dto.GitHubRelease
import com.v2ray.ang.extension.concatUrl
import com.v2ray.ang.util.HttpUtil
import com.v2ray.ang.util.LogUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import java.net.URI
import java.net.URISyntaxException

internal sealed interface UpdateHttpResult {
    data class Response(val code: Int, val body: String) : UpdateHttpResult
    data class Failure(val error: Exception) : UpdateHttpResult
}

internal class UpdateCheckException(
    val reason: Reason,
    val httpCode: Int? = null,
    cause: Throwable? = null
) : IllegalStateException("Update check failed: $reason${httpCode?.let { " (HTTP $it)" } ?: ""}", cause) {
    enum class Reason {
        NETWORK,
        HTTP_ERROR,
        REPOSITORY_NOT_FOUND,
        INVALID_RESPONSE,
        INCONSISTENT_RESPONSE
    }
}

object UpdateCheckerManager {
    suspend fun checkForUpdate(includePreRelease: Boolean = false): CheckUpdateResult = withContext(Dispatchers.IO) {
        resolveUpdate(
            includePreRelease = includePreRelease,
            apiUrl = AppConfig.APP_API_URL,
            currentVersion = BuildConfig.VERSION_NAME,
            abi = Build.SUPPORTED_ABIS[0],
            applicationId = BuildConfig.APPLICATION_ID,
            fetch = ::fetchDirectThenProxy
        )
    }

    internal fun resolveUpdate(
        includePreRelease: Boolean,
        apiUrl: String,
        currentVersion: String,
        abi: String,
        applicationId: String,
        fetch: (String) -> UpdateHttpResult
    ): CheckUpdateResult {
        if (includePreRelease) {
            val releases = requireReleaseList(fetch(apiUrl))
            val latestRelease = releases.firstOrNull()
                ?: return CheckUpdateResult(hasUpdate = false, status = CheckUpdateStatus.NO_RELEASES)
            return buildResult(latestRelease, currentVersion, abi, applicationId)
        }

        val latestUrl = apiUrl.concatUrl("latest")
        return when (val latestResult = fetch(latestUrl)) {
            is UpdateHttpResult.Response -> when {
                latestResult.code in 200..299 && latestResult.body.isNotBlank() -> {
                    buildResult(parseRelease(latestResult.body), currentVersion, abi, applicationId)
                }

                latestResult.code == 404 -> {
                    val releases = requireReleaseList(fetch(apiUrl))
                    when {
                        releases.isEmpty() -> CheckUpdateResult(hasUpdate = false, status = CheckUpdateStatus.NO_RELEASES)
                        releases.all { it.prerelease } -> CheckUpdateResult(hasUpdate = false, status = CheckUpdateStatus.NO_STABLE_RELEASES)
                        else -> throw UpdateCheckException(UpdateCheckException.Reason.INCONSISTENT_RESPONSE)
                    }
                }

                else -> throw toError(latestResult, notFoundMeansRepository = false)
            }

            is UpdateHttpResult.Failure -> throw toError(latestResult, notFoundMeansRepository = false)
        }
    }

    private fun requireReleaseList(result: UpdateHttpResult): List<GitHubRelease> {
        return when {
            result is UpdateHttpResult.Response && result.code in 200..299 && result.body.isNotBlank() -> {
                parseReleaseList(result.body)
            }

            else -> throw toError(result, notFoundMeansRepository = true)
        }
    }

    private fun toError(result: UpdateHttpResult, notFoundMeansRepository: Boolean): UpdateCheckException {
        return when (result) {
            is UpdateHttpResult.Failure -> UpdateCheckException(
                reason = UpdateCheckException.Reason.NETWORK,
                cause = result.error
            )

            is UpdateHttpResult.Response -> when {
                result.code == 404 && notFoundMeansRepository -> UpdateCheckException(
                    reason = UpdateCheckException.Reason.REPOSITORY_NOT_FOUND,
                    httpCode = result.code
                )

                result.code !in 200..299 -> UpdateCheckException(
                    reason = UpdateCheckException.Reason.HTTP_ERROR,
                    httpCode = result.code
                )

                else -> UpdateCheckException(
                    reason = UpdateCheckException.Reason.INVALID_RESPONSE,
                    httpCode = result.code
                )
            }
        }
    }

    private fun parseRelease(body: String): GitHubRelease {
        val element = parseJsonElement(body)
        return parseReleaseObject(element)
    }

    private fun parseReleaseList(body: String): List<GitHubRelease> {
        val element = parseJsonElement(body)
        if (!element.isJsonArray) {
            throw UpdateCheckException(UpdateCheckException.Reason.INVALID_RESPONSE)
        }
        return element.asJsonArray.map { parseReleaseObject(it) }
    }

    private fun parseJsonElement(body: String): JsonElement {
        return try {
            JsonParser.parseString(body)
        } catch (e: Exception) {
            throw UpdateCheckException(UpdateCheckException.Reason.INVALID_RESPONSE, cause = e)
        }
    }

    private fun parseReleaseObject(element: JsonElement): GitHubRelease {
        if (!element.isJsonObject) {
            throw UpdateCheckException(UpdateCheckException.Reason.INVALID_RESPONSE)
        }
        val obj = element.asJsonObject
        val tagName = obj.get("tag_name")
        if (tagName == null || !tagName.isJsonPrimitive || !tagName.asJsonPrimitive.isString || tagName.asString.isBlank()) {
            throw UpdateCheckException(UpdateCheckException.Reason.INVALID_RESPONSE)
        }

        val body = parseOptionalString(obj.get("body"))
        val publishedAt = parseOptionalString(obj.get("published_at"))
        val prerelease = parseOptionalBoolean(obj.get("prerelease"))
        val assets = parseAssets(obj.get("assets"))

        return GitHubRelease(
            tagName = tagName.asString,
            body = body,
            assets = assets,
            prerelease = prerelease,
            publishedAt = publishedAt
        )
    }

    private fun parseOptionalString(element: JsonElement?): String {
        if (element == null || element.isJsonNull) return ""
        if (!element.isJsonPrimitive || !element.asJsonPrimitive.isString) {
            throw UpdateCheckException(UpdateCheckException.Reason.INVALID_RESPONSE)
        }
        return element.asString
    }

    private fun parseOptionalBoolean(element: JsonElement?): Boolean {
        if (element == null || element.isJsonNull) return false
        if (!element.isJsonPrimitive || !element.asJsonPrimitive.isBoolean) {
            throw UpdateCheckException(UpdateCheckException.Reason.INVALID_RESPONSE)
        }
        return element.asBoolean
    }

    private fun parseAssets(element: JsonElement?): List<GitHubRelease.Asset> {
        if (element == null || element.isJsonNull) return emptyList()
        if (!element.isJsonArray) {
            throw UpdateCheckException(UpdateCheckException.Reason.INVALID_RESPONSE)
        }
        return element.asJsonArray.mapNotNull { item ->
            if (item == null || !item.isJsonObject) return@mapNotNull null
            val assetObj = item.asJsonObject
            val nameEl = assetObj.get("name")
            val urlEl = assetObj.get("browser_download_url")
            val name = if (nameEl != null && nameEl.isJsonPrimitive && nameEl.asJsonPrimitive.isString) {
                nameEl.asString
            } else {
                null
            }
            val url = if (urlEl != null && urlEl.isJsonPrimitive && urlEl.asJsonPrimitive.isString) {
                urlEl.asString
            } else {
                null
            }
            if (name.isNullOrBlank() || url.isNullOrBlank()) null else GitHubRelease.Asset(name, url)
        }
    }

    private fun buildResult(
        latestRelease: GitHubRelease,
        currentVersion: String,
        abi: String,
        applicationId: String
    ): CheckUpdateResult {
        val latestVersion = latestRelease.tagName.removePrefix("v")
        LogUtil.i(
            AppConfig.TAG,
            "Found new version: $latestVersion (current: $currentVersion)"
        )

        return if (compareVersions(latestVersion, currentVersion) > 0) {
            val downloadUrl = getDownloadUrl(latestRelease, abi, applicationId)
            if (downloadUrl != null) {
                CheckUpdateResult(
                    hasUpdate = true,
                    latestVersion = latestVersion,
                    releaseNotes = latestRelease.body,
                    downloadUrl = downloadUrl,
                    isPreRelease = latestRelease.prerelease,
                    status = CheckUpdateStatus.UPDATE_AVAILABLE
                )
            } else {
                LogUtil.w(
                    AppConfig.TAG,
                    "No compatible APK found for version=$latestVersion abi=$abi"
                )
                CheckUpdateResult(
                    hasUpdate = false,
                    latestVersion = latestVersion,
                    releaseNotes = latestRelease.body,
                    isPreRelease = latestRelease.prerelease,
                    status = CheckUpdateStatus.NO_COMPATIBLE_APK
                )
            }
        } else {
            CheckUpdateResult(hasUpdate = false, status = CheckUpdateStatus.UP_TO_DATE)
        }
    }

    private fun fetchDirectThenProxy(url: String): UpdateHttpResult {
        val direct = fetchOnce(url, 0, null, null)
        if (direct is UpdateHttpResult.Response && direct.code in 200..299 && direct.body.isNotBlank()) {
            return direct
        }
        val httpPort = SettingsManager.getHttpPort()
        if (httpPort !in 1..65535) {
            return direct
        }
        val proxied = fetchOnce(
            url = url,
            httpPort = httpPort,
            proxyUsername = SettingsManager.getSocksUsername(),
            proxyPassword = SettingsManager.getSocksPassword()
        )
        return if (proxied is UpdateHttpResult.Response) proxied else direct
    }

    internal fun fetchOnce(
        url: String,
        httpPort: Int,
        proxyUsername: String?,
        proxyPassword: String?
    ): UpdateHttpResult {
        val httpUrl = url.toHttpUrlOrNull()
            ?: return UpdateHttpResult.Failure(IllegalArgumentException("Invalid update URL"))
        return try {
            val client = HttpUtil.buildOkHttpClient(
                timeout = 5000,
                httpPort = httpPort,
                proxyUsername = proxyUsername,
                proxyPassword = proxyPassword,
                followRedirects = true
            )
            val requestBuilder = Request.Builder()
                .url(httpUrl)
                .get()
                .header("Connection", "close")
            client.newCall(requestBuilder.build()).execute().use { response ->
                UpdateHttpResult.Response(response.code, response.body.string())
            }
        } catch (e: Exception) {
            UpdateHttpResult.Failure(e)
        }
    }

    private fun compareVersions(version1: String, version2: String): Int {
        val v1 = version1.split(".")
        val v2 = version2.split(".")

        for (i in 0 until maxOf(v1.size, v2.size)) {
            val num1 = if (i < v1.size) v1[i].toInt() else 0
            val num2 = if (i < v2.size) v2[i].toInt() else 0
            if (num1 != num2) return num1 - num2
        }
        return 0
    }

    internal fun getDownloadUrl(release: GitHubRelease, abi: String, applicationId: String): String? {
        val fDroid = "fdroid"
        val isFdroid = applicationId.contains(fDroid, ignoreCase = true)

        val asset = release.assets.firstOrNull { asset ->
            asset.name.length > APK_SUFFIX.length &&
                asset.name.endsWith(APK_SUFFIX, ignoreCase = true) &&
                matchesAbi(asset.name, abi) &&
                (asset.name.contains(fDroid, ignoreCase = true) == isFdroid) &&
                isValidDownloadUrl(asset.browserDownloadUrl)
        }

        return asset?.browserDownloadUrl
    }

    private fun matchesAbi(assetName: String, abi: String): Boolean {
        if (abi.isBlank()) return false
        if (!assetName.contains(abi, ignoreCase = true)) return false
        if (abi.equals("x86", ignoreCase = true) && assetName.contains("x86_64", ignoreCase = true)) {
            return false
        }
        return true
    }

    internal fun isValidDownloadUrl(rawUrl: String): Boolean {
        if (rawUrl.isBlank() || rawUrl != rawUrl.trim()) return false
        val uri = try {
            URI(rawUrl)
        } catch (_: URISyntaxException) {
            return false
        }
        if (uri.rawUserInfo != null || uri.rawAuthority?.contains('@') == true) return false
        if (!uri.scheme.equals("https", ignoreCase = true)) return false
        if (!uri.host.equals(ALLOWED_DOWNLOAD_HOST, ignoreCase = true)) return false
        val rawPath = uri.rawPath ?: return false
        if (!rawPath.startsWith(ALLOWED_DOWNLOAD_PATH_PREFIX)) return false
        if (rawPath.split('/').drop(1).any { it == "." || it == ".." }) return false

        val parsed = rawUrl.toHttpUrlOrNull() ?: return false
        if (parsed.scheme != "https") return false
        if (parsed.host != ALLOWED_DOWNLOAD_HOST) return false
        if (parsed.port != 443) return false
        if (parsed.encodedUsername.isNotEmpty() || parsed.encodedPassword.isNotEmpty()) return false
        if (parsed.encodedQuery != null || parsed.encodedFragment != null) return false

        val encodedSegments = parsed.encodedPathSegments
        val decodedSegments = parsed.pathSegments
        if (encodedSegments.size < 6) return false
        if (encodedSegments.take(4) != ALLOWED_DOWNLOAD_PATH_SEGMENTS) return false
        if (decodedSegments.drop(4).any { it.isBlank() || it == "." || it == ".." || '/' in it || '\\' in it }) {
            return false
        }
        val fileName = decodedSegments.last()
        return fileName.length > APK_SUFFIX.length && fileName.endsWith(APK_SUFFIX, ignoreCase = true)
    }

    private const val APK_SUFFIX = ".apk"
    private const val ALLOWED_DOWNLOAD_HOST = "github.com"
    private const val ALLOWED_DOWNLOAD_PATH_PREFIX = "/eegov/adapte/releases/download/"
    private val ALLOWED_DOWNLOAD_PATH_SEGMENTS = listOf("eegov", "adapte", "releases", "download")
}
