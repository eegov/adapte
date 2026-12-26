package com.v2ray.ang.vm

import android.app.Application
import android.content.Context
import com.v2ray.ang.AppConfig
import com.v2ray.ang.BuildConfig
import com.v2ray.ang.core.CoreNativeManager
import com.v2ray.ang.util.Utils

class AboutViewModel(application: Application) : BaseViewModel(application) {

    val coreVersion: String by lazy { CoreNativeManager.getLibVersion() }

    val versionText: String by lazy { "v${BuildConfig.VERSION_NAME} ($coreVersion)" }

    /** The v2rayNG release this build is based on. */
    val upstreamVersionText: String = BuildConfig.V2RAYNG_VERSION

    val appIdText: String = BuildConfig.APPLICATION_ID

    fun openSourceCodeUrl(context: Context) {
        Utils.openUri(context, AppConfig.APP_URL)
    }

    fun openIssuesUrl(context: Context) {
        Utils.openUri(context, AppConfig.APP_ISSUES_URL)
    }

    fun openTelegramChannelUrl(context: Context) {
        Utils.openUri(context, AppConfig.TG_CHANNEL_URL)
    }

    fun openPrivacyPolicyUrl(context: Context) {
        Utils.openUri(context, AppConfig.APP_PRIVACY_POLICY)
    }
}
