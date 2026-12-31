package com.v2ray.ang.handler

import com.v2ray.ang.AngApplication
import com.v2ray.ang.dto.UrlContentRequest
import com.v2ray.ang.dto.entities.SubscriptionItem
import com.v2ray.ang.helper.MessageHelper
import com.v2ray.ang.util.HttpUtil
import okhttp3.Headers
import java.io.IOException

internal class SubscriptionDownload private constructor(val content: String, val headers: Headers?) {
    companion object {
        // A proxy failure never authorizes a second request outside Adapté, including a failed CONNECT.
        fun fetch(
            url: String,
            subscription: SubscriptionItem,
            port: Int?,
            currentPort: () -> Int? = { MessageHelper.subscriptionPort(AngApplication.application) },
            request: (UrlContentRequest, (Headers) -> Unit) -> String = { input, headers ->
                HttpUtil.getUrlContentWithUserAgent(input, beforeRedirect = {
                    if (currentPort() != port) throw IOException("Subscription route changed")
                }, onResponseHeaders = headers)
            },
        ): SubscriptionDownload? {
            if (port == null || port !in 0..65535) return null
            val credentials = ActiveLocalProxy.fromPort(port)?.credentials
            val input = UrlContentRequest(
                url = url,
                userAgent = subscription.userAgent,
                requestHeaders = subscription.requestHeaders,
                httpPort = port,
                proxyUsername = credentials?.username,
                proxyPassword = credentials?.password,
            )
            var headers: Headers? = null
            val body = request(input) { headers = it }
            return SubscriptionDownload(body, headers)
        }
    }
}
