package com.v2ray.ang.core

import com.v2ray.ang.AppConfig
import com.v2ray.ang.handler.ExitCountryStore
import com.v2ray.ang.util.LogUtil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.Proxy
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Fetches the exit country exclusively through an [ActiveProbe] listener routed to `TAG_PROXY`.
 *
 * Requests never fall back to direct sockets, refuse non-HTTPS URLs so proxy credentials cannot
 * leak to an origin, cap response reads, and omit IPs, URLs, and server names from logs.
 */
internal object ExitCountryLookup {
    private const val TIMEOUT_SECONDS = 8
    private const val MAX_BODY_BYTES = 64 * 1024

    suspend fun fetch(
        probe: ActiveProbe,
        rawUrl: String?,
        profileGuid: String,
        logWarn: (String) -> Unit = { LogUtil.w(AppConfig.TAG, it) },
    ): String? {
        val client = probe.client(TIMEOUT_SECONDS, followRedirects = true)
        return try {
            fetchWithClient(client, rawUrl, profileGuid, logWarn)
        } finally {
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdown()
        }
    }

    internal suspend fun fetchWithClient(
        client: OkHttpClient,
        rawUrl: String?,
        profileGuid: String,
        logWarn: (String) -> Unit = { LogUtil.w(AppConfig.TAG, it) },
    ): String? {
        val proxy = client.proxy
        if (proxy == null || proxy == Proxy.NO_PROXY || proxy.type() != Proxy.Type.HTTP) {
            logWarn("Exit country: rejected client without HTTP proxy profile=$profileGuid")
            return null
        }
        val url = rawUrl?.trim()?.toHttpUrlOrNull()
        if (url == null || !url.isHttps) {
            logWarn("Exit country: skipped non-HTTPS lookup URL profile=$profileGuid")
            return null
        }
        val request = Request.Builder()
            .url(url)
            .get()
            .header("Connection", "close")
            .build()
        val call = client.newCall(request)
        call.timeout().timeout(TIMEOUT_SECONDS.toLong(), TimeUnit.SECONDS)
        return try {
            call.awaitExecute().use { response ->
                if (!response.isSuccessful) {
                    logWarn("Exit country: lookup HTTP status=${response.code} profile=$profileGuid")
                    return null
                }
                val body = readBoundedUtf8(response.body.byteStream(), MAX_BODY_BYTES)
                ExitCountryStore.parseCountryCode(body)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Never log the exception message or stack trace: network exceptions often embed IPs or hostnames.
            logWarn("Exit country: lookup failed profile=$profileGuid type=${e.javaClass.simpleName}")
            null
        } finally {
            call.cancel()
        }
    }

    /**
     * Runs a lookup and commits the result only if [isStillCurrent] holds after the network call.
     * Prevents a late response from being stored or displayed for a different server after a switch.
     */
    internal suspend fun runForSession(
        fetchCode: suspend () -> String?,
        isStillCurrent: () -> Boolean,
        commit: (String) -> Unit,
    ): String? {
        if (!isStillCurrent()) return null
        val code = ExitCountryStore.normalizeCountryCode(fetchCode()) ?: return null
        if (!isStillCurrent()) return null
        commit(code)
        return code
    }

    private fun readBoundedUtf8(input: InputStream, maxBytes: Int): String {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(4096)
        var total = 0
        while (total < maxBytes) {
            val read = input.read(buf, 0, minOf(buf.size, maxBytes - total))
            if (read <= 0) break
            out.write(buf, 0, read)
            total += read
        }
        return String(out.toByteArray(), StandardCharsets.UTF_8)
    }

    private suspend fun Call.awaitExecute(): Response = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                if (cont.isActive) {
                    cont.resume(response)
                } else {
                    response.close()
                }
            }
        })
    }
}
