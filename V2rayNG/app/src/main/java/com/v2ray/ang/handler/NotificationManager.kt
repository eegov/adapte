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
import android.os.PowerManager
import android.os.SystemClock
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.core.CoreServiceManager
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.extension.delay
import com.v2ray.ang.extension.toSpeedString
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
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

object NotificationManager {
    private const val NOTIFICATION_ID = 1
    private const val NOTIFICATION_PENDING_INTENT_CONTENT = 0
    private const val NOTIFICATION_PENDING_INTENT_STOP_V2RAY = 1
    private const val NOTIFICATION_PENDING_INTENT_SERVERS = 2
    private const val QUERY_INTERVAL_MS = 3000L
    private const val SWITCHED_VISIBLE_MS = 60_000L
    private val DEFAULT_COLOR = Color.rgb(67, 79, 164)

    /** The round flag of one country with the notification color taken from it. */
    private class FlagArt(val code: String, val bitmap: Bitmap, val color: Int?)

    private var lastQueryTime = 0L
    private var mBuilder: NotificationCompat.Builder? = null
    private var speedNotificationJob: Job? = null
    private var switchedJob: Job? = null
    private var flagJob: Job? = null
    private var flagArt: FlagArt? = null
    private var currentGuid: String? = null
    private var nonVpnNotificationScope: CoroutineScope? = null
    private var status = NotificationStatus()
    private var mNotificationManager: NotificationManager? = null

    private fun notificationScope(service: Service): CoroutineScope =
        (service as? CoreVpnService)?.vpnScope ?: nonVpnNotificationScope
            ?: CoroutineScope(SupervisorJob() + Dispatchers.IO).also { nonVpnNotificationScope = it }

    @Synchronized
    fun startSpeedNotification() {
        val service = getService() ?: return
        if (mBuilder == null) return
        // showNotification can precede startLoop. Confirm the daemon before showing a connected title,
        // even when speed sampling is disabled or a previous loop is still active.
        val now = SystemClock.elapsedRealtime()
        var next = status.clearExpiredSwitch(now)
        if (next.switchedFrom == null && status.switchedFrom != null) {
            switchedJob?.cancel()
            switchedJob = null
        } else if (next.switchedFrom != null) {
            // Re-arm after deep sleep: delay() uses monotonic uptime while switchedUntil uses elapsedRealtime.
            scheduleSwitchedExpiry(service)
        }
        if (!next.connected && CoreServiceManager.isRunning()) next = next.copy(connected = true)
        if (next != status) publish(next)
        if (speedNotificationJob?.isActive == true) return
        if (service.getSystemService(PowerManager::class.java)?.isInteractive == false) return
        if (MmkvManager.decodeSettingsBool(AppConfig.PREF_SPEED_ENABLED) != true) return
        if (!CoreServiceManager.isRunning()) return

        speedNotificationJob = notificationScope(service).launch {
            while (isActive) {
                delay(QUERY_INTERVAL_MS)
                try {
                    updateSpeedNotificationOnce(coroutineContext[Job] ?: return@launch)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    LogUtil.w(AppConfig.TAG, "Speed notification: failed to update traffic counters", e)
                }
            }
        }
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
    ) {
        val service = getService() ?: return

        // Reset last query time to avoid querying stats too soon after showing the notification
        val now = SystemClock.elapsedRealtime()
        lastQueryTime = now
        currentGuid = guid
        val replacedName = replaced?.let(::remarksOf)
        val keepExistingSwitch = !manualSwitch && replaced == null && status.switchedFrom != null && now < status.switchedUntil
        status = status.onProfileChange().copy(
            profile = currentConfig?.let(::remarksOf),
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
        speedNotificationJob?.cancel()
        speedNotificationJob = null
        switchedJob?.cancel()
        switchedJob = null
        flagJob?.cancel()
        flagJob = null
        flagArt = null
        currentGuid = null
        nonVpnNotificationScope?.cancel()
        nonVpnNotificationScope = null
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
     * Stops the speed notification.
     */
    @Synchronized
    fun stopSpeedNotification() {
        speedNotificationJob?.let {
            it.cancel()
            speedNotificationJob = null
            publish(status.withoutSpeed())
        }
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
        connected = service.getString(R.string.notification_connected),
        searching = service.getString(R.string.notification_searching),
        unresponsive = { service.getString(R.string.notification_unresponsive, it) },
        switched = { service.getString(R.string.notification_switched, it) },
    )

    private fun applyStatus(next: NotificationStatus) {
        val service = getService() ?: return
        val lines = next.lines(SystemClock.elapsedRealtime(), texts(service))
        mBuilder?.setContentTitle(lines.title)?.setContentText(lines.text)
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

    private fun updateSpeedNotificationOnce(job: Job) {
        val queryTime = SystemClock.elapsedRealtime()
        val (builder, sinceLastQueryIn) = synchronized(this) {
            if (job !== speedNotificationJob || !job.isActive) return
            val elapsed = queryTime - lastQueryTime
            if (elapsed < QUERY_INTERVAL_MS) return
            (mBuilder ?: return) to elapsed
        }
        val sinceLastQueryInSeconds = sinceLastQueryIn / 1000.0

        var proxyUplink = 0L
        var proxyDownlink = 0L

        // The call also resets every counter, so direct traffic is read and dropped.
        CoreServiceManager.queryAllOutboundTrafficStats().forEach { stat ->
            // Accumulate stats for all proxy outbounds (including custom subscription tags)
            if (stat.tag != AppConfig.TAG_DIRECT && stat.tag != AppConfig.TAG_BLOCKED) {
                when (stat.direction) {
                    AppConfig.UPLINK -> proxyUplink += stat.value
                    AppConfig.DOWNLINK -> proxyDownlink += stat.value
                }
            }
        }

        val zeroSpeed = proxyUplink + proxyDownlink == 0L
        synchronized(this) {
            if (builder !== mBuilder || job !== speedNotificationJob || !job.isActive) return
            lastQueryTime = queryTime
            val expired = status.switchedFrom != null && queryTime >= status.switchedUntil
            if (zeroSpeed && status.idle && !expired) return
            val speed = "↓ ${(proxyDownlink / sinceLastQueryInSeconds).toLong().toSpeedString()}" +
                "   ↑ ${(proxyUplink / sinceLastQueryInSeconds).toLong().toSpeedString()}"
            val base = if (expired) {
                switchedJob?.cancel()
                switchedJob = null
                status.copy(switchedFrom = null, switchedUntil = 0L)
            } else {
                status
            }
            val next = base.copy(speed = speed, idle = zeroSpeed)
            if (next.isSpeedHidden(queryTime)) {
                status = next
                return
            }
            publish(next)
        }
    }

    /**
     * Gets the service instance.
     * @return The service instance.
     */
    private fun getService(): Service? {
        return CoreServiceManager.serviceControl?.get()?.getService()
    }
}
