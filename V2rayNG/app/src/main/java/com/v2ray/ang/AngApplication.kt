package com.v2ray.ang

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import androidx.work.Configuration
import androidx.work.WorkManager
import com.v2ray.ang.AppConfig.ANG_PACKAGE
import com.v2ray.ang.handler.AppLocaleManager
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.ui.mobile.compose.ThemeManager
import com.v2ray.ang.ui.mobile.main.MainActivity

/**
 * Tracks process-level foreground transitions across activities without adding a lifecycle-process
 * dependency. Only a cold start or return from background onto the main screen arms a one-shot
 * reveal; configuration changes and navigation from internal activities do not.
 */
internal class ForegroundReturnTracker {
    private var started = 0
    private var changingConfig = false
    private var inBackground = true
    private var pendingMainReveal = false

    fun onActivityStarted(isMain: Boolean): Boolean {
        val fromBackground = started == 0 && !changingConfig && inBackground
        val resumedRotation = started == 0 && changingConfig
        started++
        changingConfig = false
        inBackground = false
        pendingMainReveal = if (fromBackground) isMain else (resumedRotation && pendingMainReveal && isMain)
        return pendingMainReveal
    }

    fun consumeMainReveal(): Boolean {
        if (!pendingMainReveal) return false
        pendingMainReveal = false
        return true
    }

    fun onActivityStopped(isChangingConfigurations: Boolean) {
        if (started > 0) started--
        if (started == 0) {
            if (isChangingConfigurations) {
                changingConfig = true
            } else {
                pendingMainReveal = false
                inBackground = true
            }
        }
    }
}

class AngApplication : Application() {
    companion object {
        lateinit var application: AngApplication
    }

    private val foregroundTracker = ForegroundReturnTracker()

    fun consumeMainReveal(): Boolean = foregroundTracker.consumeMainReveal()

    /**
     * Attaches the base context to the application.
     * @param base The base context.
     */
    override fun attachBaseContext(base: Context?) {
        // AppCompat reads the system locale from this context on Android 12 and earlier.
        super.attachBaseContext(base)
        application = this
    }

    private val workManagerConfiguration: Configuration = Configuration.Builder()
        .setDefaultProcessName("${ANG_PACKAGE}:bg")
        .build()

    /**
     * Initializes the application.
     */
    override fun onCreate() {
        super.onCreate()

        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) {
                foregroundTracker.onActivityStarted(activity.javaClass == MainActivity::class.java)
            }
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) {
                foregroundTracker.onActivityStopped(activity.isChangingConfigurations)
            }
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })

        MmkvManager.initialize(this)

        AppLocaleManager.initialize(this)

        // Initialize WorkManager with the custom configuration
        WorkManager.initialize(this, workManagerConfiguration)

        // Ensure critical preference defaults are present in MMKV early
        SettingsManager.initApp(this)

        // Initialize theme state from MMKV
        ThemeManager.refresh()
    }
}
