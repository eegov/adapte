package com.v2ray.ang.handler

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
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
import com.v2ray.ang.util.LogUtil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

internal data class NotificationStatus(
    val search: String? = null,
    val speed: String? = null,
    val idle: Boolean = false,
    val profile: String? = null,
    val connected: Boolean = false,
) {
    val text: String?
        get() = when {
            search == null -> speed
            speed == null -> search
            else -> "$search\n$speed"
        }

    fun title(starting: String, running: String): String = search ?: if (connected) running else starting

    val expanded: String get() = listOfNotNull(profile, speed).joinToString("\n")

    fun onProfileChange() = if (idle) this else withoutSpeed()

    fun withoutSpeed() = copy(speed = null, idle = false)
}

object NotificationManager {
    private const val NOTIFICATION_ID = 1
    private const val NOTIFICATION_PENDING_INTENT_CONTENT = 0
    private const val NOTIFICATION_PENDING_INTENT_STOP_V2RAY = 1
    private const val NOTIFICATION_PENDING_INTENT_RESTART_V2RAY = 2
    private const val QUERY_INTERVAL_MS = 3000L

    private var lastQueryTime = 0L
    private var mBuilder: NotificationCompat.Builder? = null
    private var speedNotificationJob: Job? = null
    private var nonVpnNotificationScope: CoroutineScope? = null
    private var status = NotificationStatus()
    private var mNotificationManager: NotificationManager? = null

    @Synchronized
    fun startSpeedNotification() {
        val service = getService() ?: return
        if (mBuilder == null) return
        // showNotification can precede startLoop. Confirm the daemon before showing a connected title,
        // even when speed sampling is disabled or a previous loop is still active.
        if (!status.connected && CoreServiceManager.isRunning()) publish(status.copy(connected = true))
        if (speedNotificationJob?.isActive == true) return
        if (service.getSystemService(PowerManager::class.java)?.isInteractive == false) return
        if (MmkvManager.decodeSettingsBool(AppConfig.PREF_SPEED_ENABLED) != true) return
        if (!CoreServiceManager.isRunning()) return

        val scope = (service as? CoreVpnService)?.vpnScope ?: nonVpnNotificationScope
            ?: CoroutineScope(Dispatchers.IO).also { nonVpnNotificationScope = it }
        speedNotificationJob = scope.launch {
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
        val service = getService() as? CoreVpnService ?: return
        if (mBuilder == null || searching == (status.search != null)) return
        val search = if (searching) service.getString(R.string.auto_tier_searching) else null
        publish(status.copy(search = search))
    }

    /**
     * Shows the notification.
     * @param currentConfig The current profile configuration.
     */
    @Synchronized
    fun showNotification(currentConfig: ProfileItem?) {
        val service = getService() ?: return

        // Reset last query time to avoid querying stats too soon after showing the notification
        lastQueryTime = SystemClock.elapsedRealtime()
        status = status.onProfileChange().copy(
            profile = currentConfig?.remarks?.lineSequence()?.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() },
            connected = false
        )

        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT

        val startMainIntent = Intent(service, MainActivity::class.java)
        val contentPendingIntent = PendingIntent.getActivity(service, NOTIFICATION_PENDING_INTENT_CONTENT, startMainIntent, flags)

        val stopV2RayIntent = Intent(AppConfig.BROADCAST_ACTION_SERVICE)
        stopV2RayIntent.`package` = AppConfig.ANG_PACKAGE
        stopV2RayIntent.putExtra("key", AppConfig.MSG_STATE_STOP)
        val stopV2RayPendingIntent = PendingIntent.getBroadcast(service, NOTIFICATION_PENDING_INTENT_STOP_V2RAY, stopV2RayIntent, flags)

        val restartV2RayIntent = Intent(AppConfig.BROADCAST_ACTION_SERVICE)
        restartV2RayIntent.`package` = AppConfig.ANG_PACKAGE
        restartV2RayIntent.putExtra("key", AppConfig.MSG_STATE_RESTART)
        val restartV2RayPendingIntent = PendingIntent.getBroadcast(service, NOTIFICATION_PENDING_INTENT_RESTART_V2RAY, restartV2RayIntent, flags)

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
        mBuilder = NotificationCompat.Builder(service, channelId)
            .setSmallIcon(R.drawable.ic_stat_adapte)
            .setColor(Color.rgb(67, 79, 164))
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .setShowWhen(false)
            .setOnlyAlertOnce(true)
            .setContentIntent(contentPendingIntent)
            .addAction(
                R.drawable.ic_delete_24dp,
                service.getString(R.string.notification_action_stop_v2ray),
                stopV2RayPendingIntent
            )
            .addAction(
                R.drawable.ic_restore_24dp,
                service.getString(R.string.title_service_restart),
                restartV2RayPendingIntent
            )

        applyStatus(status)
        service.startForeground(NOTIFICATION_ID, mBuilder?.build())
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
        nonVpnNotificationScope?.cancel()
        nonVpnNotificationScope = null
        status = NotificationStatus()
        mNotificationManager = null
        getService()?.stopForeground(Service.STOP_FOREGROUND_REMOVE)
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

    private fun applyStatus(next: NotificationStatus) {
        val service = getService() ?: return
        val title = next.title(service.getString(R.string.diag_starting), service.getString(R.string.connection_connected_tv))
        mBuilder?.setContentTitle(title)
            ?.setContentText(next.profile ?: next.speed)
            ?.setStyle(NotificationCompat.BigTextStyle().bigText(next.expanded))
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

    private fun appendSpeedString(text: StringBuilder, name: String, up: Double, down: Double) {
        text.append(name).append("   ↓ ").append(down.toLong().toSpeedString())
            .append("   ↑ ").append(up.toLong().toSpeedString()).append('\n')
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
        var directUplink = 0L
        var directDownlink = 0L

        CoreServiceManager.queryAllOutboundTrafficStats().forEach { stat ->
            when {
                stat.tag == AppConfig.TAG_DIRECT -> {
                    when (stat.direction) {
                        AppConfig.UPLINK -> directUplink += stat.value
                        AppConfig.DOWNLINK -> directDownlink += stat.value
                    }
                }

                // Accumulate stats for all proxy outbounds (including custom subscription tags)
                stat.tag != AppConfig.TAG_BLOCKED -> {
                    when (stat.direction) {
                        AppConfig.UPLINK -> proxyUplink += stat.value
                        AppConfig.DOWNLINK -> proxyDownlink += stat.value
                    }
                }
            }
        }

        val proxyTotal = proxyUplink + proxyDownlink
        val directTotal = directUplink + directDownlink
        val zeroSpeed = proxyTotal + directTotal == 0L
        synchronized(this) {
            if (builder !== mBuilder || job !== speedNotificationJob || !job.isActive) return
            lastQueryTime = queryTime
            if (zeroSpeed && status.idle) return
            val service = getService() ?: return
            val text = StringBuilder()
            appendSpeedString(
                text, service.getString(R.string.traffic_proxy),
                proxyUplink / sinceLastQueryInSeconds,
                proxyDownlink / sinceLastQueryInSeconds
            )

            appendSpeedString(
                text, service.getString(R.string.traffic_direct),
                directUplink / sinceLastQueryInSeconds,
                directDownlink / sinceLastQueryInSeconds
            )
            publish(status.copy(speed = text.toString().trimEnd(), idle = zeroSpeed))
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
