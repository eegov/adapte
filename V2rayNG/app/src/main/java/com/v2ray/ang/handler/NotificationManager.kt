package com.v2ray.ang.handler

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import android.os.SystemClock
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.core.CoreServiceManager
import com.v2ray.ang.dto.TrafficStatsSnapshot
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.extension.delay
import com.v2ray.ang.helper.NotificationHelper
import com.v2ray.ang.service.CoreVpnService
import com.v2ray.ang.ui.mobile.main.MainActivity
import com.v2ray.ang.util.CountryFlag
import com.v2ray.ang.util.LogUtil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

object NotificationManager {
    private const val NOTIFICATION_ID = 1
    private const val NOTIFICATION_PENDING_INTENT_CONTENT = 0
    private const val NOTIFICATION_PENDING_INTENT_STOP_V2RAY = 1
    private const val NOTIFICATION_PENDING_INTENT_SERVERS = 2
    private const val SWITCHED_VISIBLE_MS = 60_000L
    private val DEFAULT_COLOR = Color.rgb(67, 79, 164)

    /** The round flag of one country with the notification color taken from it. */
    private class FlagArt(val code: String, val bitmap: Bitmap, val color: Int?)

    private var mBuilder: NotificationCompat.Builder? = null
    private var switchedJob: Job? = null
    private var flagJob: Job? = null
    private var flagArt: FlagArt? = null
    private var currentGuid: String? = null
    private var nonVpnNotificationScope: CoroutineScope? = null
    private var status = NotificationStatus()
    private var mNotificationManager: NotificationManager? = null
    private var speedAllowed: Boolean = false
    private var speedGeneration: Long = 0L

    private fun notificationScope(service: Service): CoroutineScope =
        (service as? CoreVpnService)?.vpnScope ?: nonVpnNotificationScope
            ?: CoroutineScope(SupervisorJob() + Dispatchers.IO).also { nonVpnNotificationScope = it }

    /**
     * Confirms the connected title and switch-expiry timer once the core is running
     * or after the screen wakes up.
     */
    @Synchronized
    fun onCoreRunning() {
        val service = getService() ?: return
        if (mBuilder == null) return
        val now = SystemClock.elapsedRealtime()
        var next = status.clearExpiredSwitch(now)
        if (next.switchedFrom == null && status.switchedFrom != null) {
            switchedJob?.cancel()
            switchedJob = null
        } else if (next.switchedFrom != null) {
            // Re-arm after deep sleep: delay() uses monotonic uptime while switchedUntil uses elapsedRealtime.
            scheduleSwitchedExpiry(service)
        }
        if (!next.connected && CoreServiceManager.isSessionActive()) next = next.copy(connected = true)
        if (next != status) publish(next)
    }

    /** Updates the notification with a split Proxy/Direct snapshot from [com.v2ray.ang.core.TrafficStatsCollector]. */
    @Synchronized
    fun onTrafficSnapshot(snapshot: TrafficStatsSnapshot, generation: Long) {
        val service = getService() ?: return
        if (mBuilder == null || !snapshot.hasSample || !speedAllowed || generation != speedGeneration) return
        val now = SystemClock.elapsedRealtime()
        val expired = status.switchedFrom != null && now >= status.switchedUntil
        if (snapshot.isIdle && status.idle && status.speed != null && !expired) return
        val formatted = NotificationSpeed.from(snapshot, texts(service))
        val base = if (expired) {
            switchedJob?.cancel()
            switchedJob = null
            status.copy(switchedFrom = null, switchedUntil = 0L)
        } else {
            status
        }
        val next = base.copy(
            connected = base.connected || CoreServiceManager.isSessionActive(),
            speed = formatted,
            idle = snapshot.isIdle,
        )
        if (next.isSpeedHidden(now)) {
            status = next
            return
        }
        publish(next)
    }

    @Synchronized
    fun setAutoTierSearching(searching: Boolean) {
        getService() as? CoreVpnService ?: return
        if (mBuilder == null || searching == status.searching) return
        publish(status.copy(searching = searching))
    }

    /**
     * Shows the notification.
     * @param currentConfig The current profile configuration.
     * @param replaced The server an automatic switch just left, shown for a minute as "Switched from".
     */
    @Synchronized
    fun showNotification(
        currentConfig: ProfileItem?,
        replaced: ProfileItem? = null,
        guid: String? = null,
        exitCountry: String? = null,
        manualSwitch: Boolean = false,
        blocked: Boolean = false,
    ) {
        val service = getService() ?: return

        val now = SystemClock.elapsedRealtime()
        currentGuid = guid
        val replacedName = replaced?.let(::remarksOf)
        val keepExistingSwitch = !manualSwitch && replaced == null && status.switchedFrom != null && now < status.switchedUntil
        status = status.onProfileChange().copy(
            profile = currentConfig?.let(::remarksOf),
            blocked = blocked,
            connected = (manualSwitch || replaced != null) && CoreServiceManager.isRunning(),
            switchedFrom = if (replaced != null) replacedName else if (keepExistingSwitch) status.switchedFrom else null,
            switchedUntil = if (replaced != null) {
                if (replacedName != null) now + SWITCHED_VISIBLE_MS else 0L
            } else if (keepExistingSwitch) {
                status.switchedUntil
            } else {
                0L
            },
            exitCountry = exitCountry,
        )

        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT

        val startMainIntent = Intent(service, MainActivity::class.java)
        val contentPendingIntent = PendingIntent.getActivity(service, NOTIFICATION_PENDING_INTENT_CONTENT, startMainIntent, flags)
        val showServersIntent = Intent(service, MainActivity::class.java).putExtra(AppConfig.EXTRA_SHOW_SERVERS, true)
        val serversPendingIntent = PendingIntent.getActivity(service, NOTIFICATION_PENDING_INTENT_SERVERS, showServersIntent, flags)

        val stopV2RayIntent = Intent(AppConfig.BROADCAST_ACTION_SERVICE)
        stopV2RayIntent.`package` = AppConfig.ANG_PACKAGE
        stopV2RayIntent.putExtra("key", AppConfig.MSG_STATE_STOP)
        val stopV2RayPendingIntent = PendingIntent.getBroadcast(service, NOTIFICATION_PENDING_INTENT_STOP_V2RAY, stopV2RayIntent, flags)

        val channelId =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                createNotificationChannel()
            } else {
                // If earlier version channel ID is not used
                // https://developer.android.com/reference/android/support/v4/app/NotificationCompat.Builder.html#NotificationCompat.Builder(android.content.Context)
                ""
            }

        val publicVersion = NotificationCompat.Builder(service, channelId)
            .setSmallIcon(R.drawable.ic_stat_adapte)
            .setContentTitle(service.getString(R.string.app_name))
            .setShowWhen(false)
            .build()
        val builder = NotificationCompat.Builder(service, channelId)
            .setSmallIcon(R.drawable.ic_stat_adapte)
            .setColor(DEFAULT_COLOR)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(contentPendingIntent)
            .addAction(
                R.drawable.ic_delete_24dp,
                service.getString(R.string.notification_action_disconnect),
                stopV2RayPendingIntent
            )
            .addAction(
                R.drawable.ic_subscriptions_24dp,
                service.getString(R.string.notification_action_servers),
                serversPendingIntent
            )
        mBuilder = builder

        applyClock(builder)
        applyFlag(service, builder)
        applyStatus(status)
        scheduleSwitchedExpiry(service)
        service.startForeground(NOTIFICATION_ID, builder.build())
    }

    /**
     * Fulfills or refreshes the foreground-service contract before a start command can
     * return early. A duplicate startForegroundService call still requires the service
     * to enter foreground state promptly, even when the core is already running.
     */
    @Synchronized
    fun ensureForeground() {
        val service = getService() ?: return
        val notification = mBuilder?.build()
        if (notification == null) showNotification(null) else service.startForeground(NOTIFICATION_ID, notification)
    }

    /**
     * Cancels the notification.
     */
    @Synchronized
    fun cancelNotification() {
        mBuilder = null
        switchedJob?.cancel()
        switchedJob = null
        flagJob?.cancel()
        flagJob = null
        flagArt = null
        currentGuid = null
        nonVpnNotificationScope?.cancel()
        nonVpnNotificationScope = null
        speedAllowed = false
        speedGeneration++
        status = NotificationStatus()
        mNotificationManager = null
        getService()?.stopForeground(Service.STOP_FOREGROUND_REMOVE)
    }

    /** Updates the notification flag when the exit country finishes resolving for the active server. */
    @Synchronized
    fun updateExitCountry(guid: String, countryCode: String) {
        val service = getService() ?: return
        val builder = mBuilder ?: return
        if (currentGuid != guid) return
        val normalized = ExitCountryStore.normalizeCountryCode(countryCode) ?: return
        val next = status.copy(exitCountry = normalized)
        if (next.flagCode == status.flagCode) {
            status = next
            return
        }
        status = next
        applyFlag(service, builder)
        if (flagJob == null) publish(status)
    }

    /**
     * Enables or suppresses speed display in the notification.
     * Disabling increments [speedGeneration] so any in-flight snapshot from a worker is dropped.
     */
    @Synchronized
    fun setSpeedAllowed(allowed: Boolean): Long {
        if (!allowed) {
            speedAllowed = false
            speedGeneration++
            if (mBuilder != null && (status.speed != null || status.idle)) {
                publish(status.withoutSpeed())
            }
        } else {
            speedAllowed = true
        }
        return speedGeneration
    }

    /**
     * Creates a notification channel for Android O and above.
     * @return The channel ID.
     */
    @RequiresApi(Build.VERSION_CODES.O)
    private fun createNotificationChannel(): String {
        val channelId = AppConfig.RAY_NG_CHANNEL_ID
        val service = getService() ?: return channelId
        NotificationHelper.ensureNotificationChannel(
            context = service,
            channelId = channelId,
            channelNameRes = R.string.notification_channel_service,
            // Foreground-service notifications must remain visible; LOW is silent but valid.
            importance = NotificationManager.IMPORTANCE_LOW,
        ) {
            lightColor = Color.DKGRAY
            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
        }
        return channelId
    }

    private fun remarksOf(item: ProfileItem): String? =
        item.remarks.lineSequence().firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }

    /** The system draws the time next to the app name. It counts from the VPN start, not from the last switch. */
    private fun applyClock(builder: NotificationCompat.Builder) {
        val wall = NotificationClock.startWallTime(
            CoreServiceManager.startedAt, SystemClock.elapsedRealtime(), System.currentTimeMillis()
        )
        if (wall == null) {
            builder.setShowWhen(false).setUsesChronometer(false)
        } else {
            builder.setWhen(wall).setShowWhen(true).setUsesChronometer(true)
        }
    }

    private fun applyArt(builder: NotificationCompat.Builder, art: FlagArt?) {
        builder.setLargeIcon(art?.bitmap).setColor(art?.color ?: DEFAULT_COLOR)
    }

    /**
     * Sets the flag picture and the color taken from it. Drawing happens in the service scope, never
     * on the calling thread, and only when the flag changes: speed updates reuse the same builder.
     */
    private fun applyFlag(service: Service, builder: NotificationCompat.Builder) {
        val code = status.flagCode
        val cached = flagArt?.takeIf { it.code == code }
        if (code == null || cached != null) {
            flagJob?.cancel()
            flagJob = null
            applyArt(builder, cached)
            return
        }
        applyArt(builder, null)
        flagJob?.cancel()
        val sizePx = service.resources.getDimensionPixelSize(android.R.dimen.notification_large_icon_width)
        flagJob = notificationScope(service).launch {
            val art = try {
                val bitmap = CountryFlag.bitmap(code, sizePx) ?: return@launch
                FlagArt(code, bitmap, notificationAccent(CountryFlag.colors(code)))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                LogUtil.w(AppConfig.TAG, "Service notification: flag render failed code=$code", e)
                return@launch
            }
            synchronized(this@NotificationManager) {
                if (mBuilder !== builder || status.flagCode != code) return@launch
                flagArt = art
                applyArt(builder, art)
                publish(status)
            }
        }
    }

    private fun scheduleSwitchedExpiry(service: Service) {
        switchedJob?.cancel()
        switchedJob = null
        if (status.switchedFrom == null) return
        val until = status.switchedUntil
        val wait = (until - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
        switchedJob = notificationScope(service).launch {
            delay(wait)
            synchronized(this@NotificationManager) {
                if (mBuilder != null && status.switchedUntil == until) {
                    publish(status.copy(switchedFrom = null, switchedUntil = 0L))
                }
            }
        }
    }

    private fun texts(service: Service) = NotificationTexts(
        appName = service.getString(R.string.app_name),
        starting = service.getString(R.string.diag_starting),
        blocked = service.getString(R.string.player_vpn_blocked),
        connected = service.getString(R.string.notification_connected),
        searching = service.getString(R.string.notification_searching),
        unresponsive = { service.getString(R.string.notification_unresponsive, it) },
        switched = { service.getString(R.string.notification_switched, it) },
        speedCollapsed = { proxyDown, directDown ->
            service.getString(R.string.notification_speed_collapsed, proxyDown, directDown)
        },
        speedExpanded = { proxyDown, proxyUp, directDown, directUp ->
            service.getString(R.string.notification_speed_expanded, proxyDown, proxyUp, directDown, directUp)
        },
    )

    private fun applyStatus(next: NotificationStatus) {
        val service = getService() ?: return
        val builder = mBuilder ?: return
        val lines = next.lines(SystemClock.elapsedRealtime(), texts(service))
        builder.setContentTitle(lines.title).setContentText(lines.text)
        if (lines.expandedText != null) {
            builder.setStyle(NotificationCompat.BigTextStyle().bigText(lines.expandedText))
        } else {
            builder.setStyle(null)
        }
    }

    private fun publish(next: NotificationStatus) {
        val builder = mBuilder ?: return
        status = next
        applyStatus(next)
        try {
            getNotificationManager()?.notify(NOTIFICATION_ID, builder.build())
        } catch (e: RuntimeException) {
            LogUtil.w(AppConfig.TAG, "Service notification: failed to publish status", e)
        }
    }

    /**
     * Gets the notification manager.
     * @return The notification manager.
     */
    private fun getNotificationManager(): NotificationManager? {
        if (mNotificationManager == null) {
            val service = getService() ?: return null
            mNotificationManager = service.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        }
        return mNotificationManager
    }

    /**
     * Gets the service instance.
     * @return The service instance.
     */
    private fun getService(): Service? {
        return CoreServiceManager.serviceControl?.get()?.getService()
    }
}
