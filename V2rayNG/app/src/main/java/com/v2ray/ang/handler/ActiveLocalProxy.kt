package com.v2ray.ang.handler

import com.v2ray.ang.AngApplication
import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.UrlContentRequest
import com.v2ray.ang.helper.MessageHelper
import com.v2ray.ang.util.LogUtil
import kotlinx.coroutines.CancellationException

internal class ActiveLocalProxy private constructor(val port: Int, val credentials: LocalProxyCredentials?) {
    fun request(url: String, timeout: Int) = UrlContentRequest(
        url = url,
        timeout = timeout,
        httpPort = port,
        proxyUsername = credentials?.username,
        proxyPassword = credentials?.password,
    )

    companion object {
        fun current(): ActiveLocalProxy? = try {
            fromPort(MessageHelper.subscriptionPort(AngApplication.application))
        } catch (e: CancellationException) {
            throw e
        } catch (e: RuntimeException) {
            LogUtil.w(AppConfig.TAG, "Local proxy lookup failed: ${e.javaClass.simpleName}")
            null
        }

        fun fromPort(port: Int?): ActiveLocalProxy? {
            if (port == null || port !in 1..65535) return null
            return ActiveLocalProxy(port, LocalProxyCredentials.current())
        }
    }
}
