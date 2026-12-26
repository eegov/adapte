package com.v2ray.ang.handler

import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.entities.WebDavConfig
import com.v2ray.ang.util.LogUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import java.io.File
import java.io.FileOutputStream
import java.net.URI
import java.net.URL
import java.util.concurrent.TimeUnit

internal class WebDavManager private constructor(
    private val cfg: WebDavConfig,
    private val client: OkHttpClient,
) {
    enum class Access { INVALID, HTTPS_REQUIRED, CONFIRM_HTTP, ALLOWED }

    companion object {
        fun access(config: WebDavConfig): Access {
            val raw = config.baseUrl
            val url = raw.toHttpUrlOrNull() ?: return Access.INVALID
            if (url.username.isNotEmpty() || url.password.isNotEmpty()) return Access.INVALID
            if (url.isHttps) return Access.ALLOWED
            // java.net.URI is stricter than OkHttp, so only cleartext addresses have to satisfy both parsers.
            val uri = try {
                URI(raw.replace(" ", "%20"))
            } catch (_: java.net.URISyntaxException) {
                return Access.INVALID
            }
            if (uri.rawAuthority.isNullOrEmpty() || uri.rawUserInfo != null || uri.rawAuthority.endsWith(':')) {
                return Access.INVALID
            }
            if (!isHomeHost(url.host)) return Access.HTTPS_REQUIRED
            return if (config.approvedHttpUrl == raw) Access.ALLOWED else Access.CONFIRM_HTTP
        }

        private fun isHomeHost(host: String): Boolean {
            if (':' in host) {
                val prefix = host.substringBefore(':').toIntOrNull(16)
                return host == "::1" || prefix != null && (prefix in 0xfc00..0xfdff || prefix in 0xfe80..0xfebf)
            }
            val name = host.removeSuffix(".")
            if (listOf(".local", ".lan", ".home.arpa").any { name.length > it.length && name.endsWith(it) }) {
                return name.split('.').all { it.isNotEmpty() }
            }
            val parts = host.split('.')
            if (parts.size != 4) return false
            val octets = parts.map {
                val number = it.toIntOrNull() ?: return false
                if (number !in 0..255 || it != number.toString()) return false
                number
            }
            return when (octets[0]) {
                10, 127 -> true
                172 -> octets[1] in 16..31
                192 -> octets[1] == 168
                169 -> octets[1] == 254
                else -> false
            }
        }

        fun create(config: WebDavConfig, builder: OkHttpClient.Builder = OkHttpClient.Builder()): WebDavManager? {
            if (access(config) != Access.ALLOWED) return null
            val client = builder
                .followSslRedirects(false)
                .followRedirects(config.baseUrl.startsWith("https://", ignoreCase = true))
                .connectTimeout(config.timeoutSeconds, TimeUnit.SECONDS)
                .readTimeout(config.timeoutSeconds, TimeUnit.SECONDS)
                .writeTimeout(config.timeoutSeconds, TimeUnit.SECONDS)
                .callTimeout(config.timeoutSeconds, TimeUnit.SECONDS)
                .build()
            return WebDavManager(config, client)
        }
    }

    /**
     * Upload a local file to a remote file name under the configured remoteBasePath.
     * The provided `remoteFileName` should be a file name (e.g. "backup_ng.zip").
     * The method will attempt to create parent directories via MKCOL before PUT.
     *
     * @param localFile File to upload.
     * @param remoteFileName Remote file name relative to configured remoteBasePath.
     * @return true if upload succeeded (HTTP 2xx), false otherwise.
     */
    suspend fun uploadFile(localFile: File, remoteFileName: String): Boolean = withContext(Dispatchers.IO) {
        val remote = buildRemoteUrl(remoteFileName)
        try {

            // Ensure parent directories exist
            val dirPath = remote.substringBeforeLast('/')
            if (dirPath != remote) {
                ensureRemoteDirs(dirPath)
            }

            // Determine content type based on file extension
            val mediaType = when (localFile.extension.lowercase()) {
                "zip" -> "application/zip"
                "json" -> "application/json"
                "txt" -> "text/plain"
                else -> "application/octet-stream"
            }.toMediaTypeOrNull()

            val body = localFile.asRequestBody(mediaType)
            val req = applyAuth(Request.Builder().url(remote).put(body)).build()
            client.newCall(req).execute().use { resp ->
                val success = resp.isSuccessful
                if (success) {
                    LogUtil.i(AppConfig.TAG, "WebDAV upload success")
                } else {
                    LogUtil.e(AppConfig.TAG, "WebDAV upload failed (HTTP ${resp.code})")
                }
                return@withContext success
            }
        } catch (_: Exception) {
            LogUtil.e(AppConfig.TAG, "WebDAV upload exception")
            return@withContext false
        }
    }

    /**
     * Download a remote file (relative to configured remoteBasePath) into a local file.
     *
     * @param remoteFileName Remote file name relative to configured remoteBasePath.
     * @param destFile Local destination file to write to.
     * @return true if download and write succeeded, false otherwise.
     */
    suspend fun downloadFile(remoteFileName: String, destFile: File): Boolean = withContext(Dispatchers.IO) {
        val remote = buildRemoteUrl(remoteFileName)
        try {
            val req = applyAuth(Request.Builder().url(remote).get()).build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    LogUtil.e(AppConfig.TAG, "WebDAV download failed (HTTP ${resp.code})")
                    return@withContext false
                }

                resp.body.byteStream().use { input ->
                    destFile.parentFile?.mkdirs()
                    FileOutputStream(destFile).use { fos ->
                        input.copyTo(fos)
                    }
                }

                LogUtil.i(AppConfig.TAG, "WebDAV download success")
                return@withContext true
            }
        } catch (_: Exception) {
            LogUtil.e(AppConfig.TAG, "WebDAV download exception")
            return@withContext false
        }
    }

    /**
     * Build a full remote URL by combining the configured base URL, the configured
     * remote base path and a file name provided by the caller.
     *
     * Example: baseUrl="https://example.com/remote.php/dav", remoteBasePath="backups",
     * remoteFileName="backup_ng.zip" => "https://example.com/remote.php/dav/backups/backup_ng.zip"
     *
     * @param remoteFileName A file name relative to the configured remoteBasePath (no leading slash required).
     * @return Full URL string used for HTTP operations.
     */
    private fun buildRemoteUrl(remoteFileName: String): String {
        val base = cfg.baseUrl.trimEnd('/')
        // Use configured remoteBasePath when not empty; otherwise fallback to AppConfig.WEBDAV_BACKUP_DIR
        val basePathConfigured = cfg.remoteBasePath?.trim('/')?.takeIf { it.isNotEmpty() }
        val basePath = basePathConfigured ?: AppConfig.WEBDAV_BACKUP_DIR
        val rel = remoteFileName.trimStart('/')
        return if (basePath.isEmpty()) "$base/$rel" else "$base/$basePath/$rel"
    }

    /**
     * Apply HTTP Basic authentication headers to the given request builder when
     * username is configured in `cfg`.
     *
     * @param builder OkHttp Request.Builder to modify.
     * @return The same builder instance with Authorization header applied if credentials exist.
     */
    private fun applyAuth(builder: Request.Builder): Request.Builder {
        val username = cfg.username
        val password = cfg.password
        if (!username.isNullOrEmpty()) {
            builder.header("Authorization", Credentials.basic(username, password ?: ""))
        }
        return builder
    }

    /**
     * Ensure that each directory segment in the given directory URL exists on the
     * WebDAV server. This issues MKCOL requests for each segment in a best-effort
     * manner and ignores errors for segments that already exist.
     *
     * @param dirUrl Absolute URL to the directory that should exist (e.g. https://.../backups)
     */
    private fun ensureRemoteDirs(dirUrl: String) {
        try {
            val url = URL(dirUrl)
            val segments = url.path.split("/").filter { it.isNotEmpty() }
            var accum = ""
            for (seg in segments) {
                accum += "/$seg"
                val mkUrl = URL(url.protocol, url.host, if (url.port == -1) -1 else url.port, accum).toString()
                try {
                    val req = applyAuth(Request.Builder().url(mkUrl).method("MKCOL", null)).build()
                    client.newCall(req).execute().use { resp ->
                        // 201 Created or 405 Method Not Allowed (already exists) are acceptable
                        if (resp.code != 201 && resp.code != 405 && resp.code != 409) {
                            LogUtil.w(AppConfig.TAG, "WebDAV MKCOL returned ${resp.code}")
                        }
                    }
                } catch (_: Exception) {
                    // best-effort, continue
                }
            }
        } catch (_: Exception) {
            LogUtil.e(AppConfig.TAG, "WebDAV ensureRemoteDirs error")
        }
    }
}
