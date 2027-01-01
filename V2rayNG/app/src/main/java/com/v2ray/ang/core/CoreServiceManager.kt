package com.v2ray.ang.core

import android.app.Activity
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.system.OsConstants
import androidx.core.content.ContextCompat
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.contracts.IDialerService
import com.v2ray.ang.contracts.ServiceControl
import com.v2ray.ang.dto.ConnectionTestResult
import com.v2ray.ang.dto.DelayRequest
import com.v2ray.ang.dto.ExitCountryUpdate
import com.v2ray.ang.extension.serializable
import com.v2ray.ang.dto.RunningProfile
import com.v2ray.ang.dto.OutboundTrafficStat
import com.v2ray.ang.dto.TierCursor
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.BrowserDialerMode
import com.v2ray.ang.extension.delay
import com.v2ray.ang.extension.isNotNullEmpty
import com.v2ray.ang.handler.AutoTierSettings
import com.v2ray.ang.handler.ExitCountryStore
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.NotificationManager
import com.v2ray.ang.handler.RefreshBinding
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.handler.SpeedtestManager
import com.v2ray.ang.handler.SubscriptionRefresh
import com.v2ray.ang.helper.MessageHelper
import com.v2ray.ang.service.AutoTierPolicy
import com.v2ray.ang.service.AutoTierScope
import com.v2ray.ang.service.CoreVpnService
import com.v2ray.ang.service.DialerNativeService
import com.v2ray.ang.service.DialerWebviewService
import com.v2ray.ang.service.NetworkMonitor
import com.v2ray.ang.service.VpnTunnel
import com.v2ray.ang.util.LogUtil
import com.v2ray.ang.util.Utils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import libv2ray.CoreCallbackHandler
import libv2ray.CoreController
import libv2ray.ProcessFinder
import java.lang.ref.SoftReference
import java.net.InetSocketAddress
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

object CoreServiceManager {

    private val coreController: CoreController = CoreNativeManager.newCoreController(CoreCallback())
    private var serviceReceivers: ServiceReceivers? = null
    private var currentConfig: ProfileItem? = null
    private var nonVpnSubscriptionPort: Int? = null
    internal class RunningVpn private constructor(
        val guid: String,
        val config: ProfileItem,
        val content: String,
        val exitCountryKey: String?,
        val activeProbe: ActiveProbe?
    ) {
        constructor(
            guid: String,
            config: ProfileItem,
            content: String,
            exitCountryKey: String? = null,
        ) : this(guid, config, content, exitCountryKey, null)

        val fingerprint by lazy { AutoTierScope.fingerprint(config) }

        fun rebind(target: String, item: ProfileItem, exitKey: String?) =
            RunningVpn(target, item, content, exitKey, activeProbe)

        fun canRestore(selectedGuid: String?, selected: ProfileItem?): Boolean =
            guid == selectedGuid && config == selected && BrowserDialerMode.from(config.browserDialerMode) == null

        fun start(
            groups: List<String>,
            previous: ActiveProbe?,
            onConflict: (Exception) -> Unit,
            needProbe: Boolean = false,
            onFallback: (String) -> Unit = {},
            startLoop: (String) -> Unit
        ): RunningVpn {
            val group = config.subscriptionId.ifBlank { AppConfig.DEFAULT_SUBSCRIPTION_ID }
            val forAutoTiers = group in groups && AutoTierPolicy.isEligibleProfile(config)
            val probe = when {
                forAutoTiers -> ActiveProbe.start(content, previous, onConflict, startLoop)
                needProbe -> ActiveProbe.startOptional(
                    content = content,
                    previous = previous,
                    onConflict = onConflict,
                    onFallback = onFallback,
                    mode = "VPN",
                    startLoop = startLoop,
                )
                else -> {
                    startLoop(content)
                    null
                }
            }
            return RunningVpn(guid, config, content, exitCountryKey, probe)
        }
    }

    private const val START_LOCK_TIMEOUT_MS = 3000L

    private val publicationLock = ServicePublication { if (isRunning()) runningProfile(it) else null }
    private val reloadLock = ReentrantLock()
    private val shutdownScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile
    private var generation = Any()
    @Volatile
    private var stopRequested = false
    @Volatile
    private var sessionActive = false
    internal val vpnBlocked get() = publicationLock.blocked

    private val sessionClock = SessionClock()

    /**
     * `SystemClock.elapsedRealtime()` of when the current session was switched on, zero while stopped.
     * Kept across auto-switches, network handovers, and restarts triggered by switching servers.
     */
    internal val startedAt: Long
        get() = sessionClock.startedAt

    internal fun onStartFailed() {
        sessionClock.onStartFailed()
        TrafficStatsCollector.onStartFailed()
    }
    @Volatile
    internal var runningVpn: RunningVpn? = null
        private set

    private val _handoverVersion = MutableStateFlow(0L)
    internal val handoverVersion: StateFlow<Long> = _handoverVersion.asStateFlow()

    private var processFinder: XrayProcessFinder? = null
    private var browserDialer: IDialerService? = null
    @Volatile
    private var networkMonitor: NetworkMonitor? = null
    private val connectionTestScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val exitCountryScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile
    private var exitCountrySession: Any? = null
    @Volatile
    private var currentProbe: ActiveProbe? = null

    @Volatile
    private var isReloading = false
    @Volatile
    private var isHandoverReloading = false
    internal val isCoreReloading: Boolean
        get() = isHandoverReloading || (getService() as? CoreVpnService)?.manualSwitch?.active == true

    /** Tun descriptor the core was started with, null in the proxy only and root run modes. */
    @Volatile
    private var currentVpnInterface: ParcelFileDescriptor? = null

    var serviceControl: SoftReference<ServiceControl>? = null
        set(value) {
            field = value
            val service = value?.get()?.getService()
            CoreNativeManager.initCoreEnv(service)
            if (service != null && processFinder == null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                processFinder = XrayProcessFinder(service)
                coreController.registerProcessFinder(processFinder)
            }
        }

    /**
     * Checks if the V2Ray service is running.
     * @return True if the service is running, false otherwise.
     */
    fun isRunning() = coreController.isRunning

    internal fun isActiveForControls() = publicationLock.isActiveForControls(
        reloadingTunnel = isReloading && currentVpnInterface != null && !stopRequested,
        coreRunning = ::isRunning,
    )

    /** Fast JVM-only check safe on main thread (does not acquire Go core mutex). */
    internal fun isSessionActive(): Boolean = !stopRequested && sessionActive

    /** Native check only for background worker threads; never call from main-thread receivers. */
    internal fun isSessionLive(): Boolean = !stopRequested && sessionActive && isRunning()

    /** Zero explicitly allows the system route. A missing result must stop the update. */
    internal fun subscriptionPort(): Int? {
        if (!reloadLock.tryLock()) return null
        try {
            val running = isRunning()
            val snapshot = synchronized(publicationLock) {
                if (stopRequested || vpnBlocked || isCoreReloading || sessionClock.isTransitioning()) return null
                SubscriptionListener.Session(
                    running = running,
                    active = sessionActive,
                    registered = serviceReceivers != null,
                    vpn = currentVpnInterface != null || (getService() as? CoreVpnService)?.vpnPendingOrOpen == true,
                    vpnContent = runningVpn?.content,
                    proxyPort = nonVpnSubscriptionPort,
                )
            }
            return snapshot.route()
        } finally {
            reloadLock.unlock()
        }
    }

    /**
     * Gets the name of the currently running server.
     * @return The name of the running server.
     */
    fun getRunningServerName() = currentConfig?.remarks.orEmpty()

    private fun isActiveSession(expectedGen: Any, owner: NetworkMonitor?): Boolean = synchronized(publicationLock) {
        !stopRequested && if (owner != null) networkMonitor === owner else generation === expectedGen
    }

    private fun runModeLabel(service: Service, tunFd: ParcelFileDescriptor?): String = when {
        tunFd != null -> "VPN"
        service.javaClass.simpleName.contains("Root") -> "Root"
        else -> "Proxy"
    }

    /**
     * Refer to the official documentation for [registerReceiver](https://developer.android.com/reference/androidx/core/content/ContextCompat#registerReceiver(android.content.Context,android.content.BroadcastReceiver,android.content.IntentFilter,int):
     * `registerReceiver(Context, BroadcastReceiver, IntentFilter, int)`.
     * Starts the V2Ray core service.
     */
    fun startCoreLoop(vpnInterface: ParcelFileDescriptor?): Boolean =
        sessionClock.runStartAttempt { acquireAndStart(vpnInterface) }

    private fun acquireAndStart(vpnInterface: ParcelFileDescriptor?): Boolean {
        // Bounded lock wait avoids blocking the service command thread into ANR while letting an in-flight stop/handover finish.
        val locked = try {
            reloadLock.tryLock(START_LOCK_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            return false
        }
        if (!locked) {
            LogUtil.w(AppConfig.TAG, "StartCore-Manager: Timed out waiting for core lock")
            return false
        }
        return try {
            startLocked(vpnInterface)
        } finally {
            reloadLock.unlock()
        }
    }

    private fun startLocked(vpnInterface: ParcelFileDescriptor?): Boolean {
        if (synchronized(publicationLock) { stopRequested } && isRunning()) {
            try {
                coreController.stopLoop()
            } catch (e: Exception) {
                LogUtil.w(AppConfig.TAG, "StartCore-Manager: Failed to stop stale core before start", e)
            }
        }
        if (isRunning()) {
            LogUtil.w(AppConfig.TAG, "StartCore-Manager: Core already running")
            return false
        }

        val service = getService()
        if (service == null) {
            LogUtil.e(AppConfig.TAG, "StartCore-Manager: Service is null")
            return false
        }

        val startGen = Any()
        val previousReceivers = synchronized(publicationLock) {
            generation = startGen
            stopRequested = false
            sessionClock.onStart(SystemClock.elapsedRealtime())
            serviceReceivers.also { serviceReceivers = null }
        }
        previousReceivers?.unregister()

        try {
            val started = doStartCoreLoop(service, vpnInterface, startGen)
            if (!started) {
                val failed = synchronized(publicationLock) {
                    val active = generation === startGen && !stopRequested
                    if (active) {
                        sessionActive = false
                        sessionClock.onStartFailed()
                    }
                    active
                }
                if (failed) TrafficStatsCollector.onStartFailed()
            }
            return started
        } catch (e: Exception) {
            val shouldReport = synchronized(publicationLock) {
                val active = generation === startGen && !stopRequested
                if (active) {
                    sessionActive = false
                    sessionClock.onStartFailed()
                }
                active
            }
            if (shouldReport) {
                TrafficStatsCollector.onStartFailed()
                val message = e.message?.takeUnless { it.isBlank() } ?: e.javaClass.simpleName
                LogUtil.e(AppConfig.TAG, "StartCore-Manager: $message", e)
                MessageHelper.sendMsg2UI(service, AppConfig.MSG_STATE_START_FAILURE, message)
                NotificationManager.cancelNotification()
            }
            return false
        }
    }

    @Throws(Exception::class)
    private fun doStartCoreLoop(service: Service, vpnInterface: ParcelFileDescriptor?, startGen: Any): Boolean {
        if (!isActiveSession(startGen, null)) return false
        val receivers = ServiceReceivers(service, runModeLabel(service, vpnInterface), publicationLock)
        var started = false
        try {
            receivers.register {
                synchronized(publicationLock) {
                    serviceControl?.get()?.takeIf { serviceReceivers === receivers && it.getService() === service }
                }
            }
            synchronized(publicationLock) {
                if (!isActiveSession(startGen, null)) return false
                serviceReceivers = receivers
                currentVpnInterface = vpnInterface
            }
            if (!launchCore(service, vpnInterface, startGen) || !isActiveSession(startGen, null)) return false
            startNetworkMonitor(service, startGen)
            started = isActiveSession(startGen, null)
            return started
        } finally {
            if (!started) {
                synchronized(publicationLock) {
                    if (serviceReceivers === receivers) {
                        serviceReceivers = null
                        currentVpnInterface = null
                    }
                }
                receivers.unregister()
            }
        }
    }

    private fun startVpnCore(vpn: RunningVpn, fd: Int, needProbe: Boolean, live: () -> Boolean): RunningVpn {
        return vpn.start(
            AutoTierSettings.load().groupIds,
            runningVpn?.activeProbe ?: currentProbe,
            onConflict = { failure ->
                LogUtil.w(AppConfig.TAG, "VPN auto tiers: retrying probe bind profile=${vpn.guid}", failure)
            },
            needProbe = needProbe,
            onFallback = { errorClass ->
                LogUtil.w(AppConfig.TAG, "VPN exit country: started without probe profile=${vpn.guid} type=$errorClass")
            },
        ) { content ->
            check(live()) { "VPN start superseded" }
            coreController.startLoop(content, fd)
        }
    }

    private fun prepareCore(service: Service, guid: String, config: ProfileItem): RunningVpn {
        val result = CoreConfigManager.getV2rayConfig(service, guid, config)
        if (!result.status) error(result.errorMessage.ifBlank { "Failed to get V2Ray config" })
        return RunningVpn(guid, config, result.content, ExitCountryStore.serverKeyFor(guid, config))
    }

    @Throws(Exception::class)
    private fun launchCore(
        service: Service,
        vpnInterface: ParcelFileDescriptor?,
        expectedGen: Any,
        owner: NetworkMonitor? = null,
        prepared: RunningVpn? = null,
        manual: Boolean = false,
        retryTicket: Any? = null,
        onVpnStarted: ((RunningVpn) -> Unit)? = null,
    ): Boolean {
        val vpn = prepared ?: run {
            val selected = MmkvManager.getSelectServer() ?: error("No server selected")
            val profile = MmkvManager.decodeServerConfig(selected) ?: error("Failed to decode server config")
            prepareCore(service, selected, profile)
        }
        val guid = vpn.guid
        val config = vpn.config
        val exitCountryKey = vpn.exitCountryKey
        val tunFd = if (vpnInterface != null && service is CoreVpnService) {
            checkNotNull(service.tunnel).coreFd(vpnInterface.fd)
        } else 0
        val dialerMode = BrowserDialerMode.from(config.browserDialerMode)
        val dialerAddr = if (dialerMode != null) {
            "127.0.0.1:${Utils.findRandomFreePort()}"
        } else {
            ""
        }
        val cachedCountry = ExitCountryStore.loadCountryByKey(config.remarks, exitCountryKey)
        val needExitProbe = ExitCountryStore.needsLookupByKey(config.remarks, exitCountryKey) &&
            ActiveProbe.isSafeForExitCountry(vpn.content)
        exitCountryScope.coroutineContext.cancelChildren()

        if (!manual) synchronized(publicationLock) {
            if (!isActiveSession(expectedGen, owner)) return false
            currentConfig = config
            NotificationManager.showNotification(currentConfig, guid = guid, exitCountry = cachedCountry)
        }
        if (manual || dialerAddr.isNotNullEmpty()) {
            synchronized(publicationLock) {
                if (!isActiveSession(expectedGen, owner)) return false
                CoreNativeManager.reconcileBrowserDialer(dialerAddr)
            }
        }
        if (!isActiveSession(expectedGen, owner)) return false
        var startedProbe: ActiveProbe? = null
        val startedVpn = if (vpnInterface != null) {
            startVpnCore(vpn, tunFd, needExitProbe) {
                isActiveSession(expectedGen, owner)
            }.also { startedProbe = it.activeProbe }
        } else if (needExitProbe) {
            val mode = runModeLabel(service, null)
            startedProbe = ActiveProbe.startOptional(
                content = vpn.content,
                previous = currentProbe,
                onConflict = { failure ->
                    LogUtil.w(AppConfig.TAG, "$mode exit country: retrying probe bind profile=$guid", failure)
                },
                onFallback = { errorClass ->
                    LogUtil.w(AppConfig.TAG, "$mode exit country: started without probe profile=$guid type=$errorClass")
                },
                mode = mode,
            ) { content ->
                check(isActiveSession(expectedGen, owner)) { "Core start superseded" }
                coreController.startLoop(content, tunFd)
            }
            null
        } else {
            coreController.startLoop(vpn.content, tunFd)
            null
        }

        if (!isRunning()) {
            error("Core failed to start")
        }
        if (startedVpn != null) onVpnStarted?.invoke(startedVpn)
        if (!isActiveSession(expectedGen, owner)) {
            try {
                coreController.stopLoop()
            } catch (e: Exception) {
                LogUtil.w(AppConfig.TAG, "StartCore-Manager: Failed to stop aborted core", e)
            }
            return false
        }

        val staleDialer = synchronized(publicationLock) {
            browserDialer.also { browserDialer = null }
        }
        staleDialer?.stop()

        val startedDialer = when (dialerMode) {
            BrowserDialerMode.OKHTTP -> DialerNativeService().also { it.start(service, dialerAddr) }
            BrowserDialerMode.WEBVIEW -> DialerWebviewService().also { it.start(service, dialerAddr) }
            else -> null
        }

        val lookupSession = Any()
        var sessionStart = 0L
        val nonVpnPort = if (vpnInterface == null) SubscriptionListener.port(vpn.content) else null
        val published = synchronized(publicationLock) {
            val active = isActiveSession(expectedGen, owner)
            val canPublish = retryTicket == null || (active && service is CoreVpnService &&
                currentVpnInterface === vpnInterface && service.manualSwitch.current(retryTicket) &&
                MmkvManager.acknowledgeStart(guid, config, retry = true))
            if (!active || !canPublish) {
                false
            } else {
                browserDialer = startedDialer
                if (startedVpn != null && currentVpnInterface === vpnInterface) {
                    if (retryTicket == null) MmkvManager.acknowledgeStart(guid, config)
                    runningVpn = startedVpn
                }
                currentProbe = startedProbe
                nonVpnSubscriptionPort = nonVpnPort
                exitCountrySession = lookupSession
                publicationLock.publish(guid)
                sessionActive = true
                sessionStart = startedAt
                if (manual) {
                    currentConfig = config
                    NotificationManager.setSpeedAllowed(false)
                    NotificationManager.showNotification(config, guid = guid, exitCountry = cachedCountry, manualSwitch = true)
                } else {
                    val event = if (owner == null) AppConfig.MSG_STATE_START_SUCCESS else AppConfig.MSG_STATE_RUNNING
                    if (service !is CoreVpnService || !service.manualSwitch.active) {
                        MessageHelper.sendMsg2UI(service, event, runningProfile(guid))
                    }
                }
                true
            }
        }
        if (!published) {
            startedDialer?.stop()
            try {
                coreController.stopLoop()
            } catch (e: Exception) {
                LogUtil.w(AppConfig.TAG, "StartCore-Manager: Failed to stop aborted core", e)
            }
            return false
        }
        if (isActiveSession(expectedGen, owner)) {
            TrafficStatsCollector.onCoreStarted(service, sessionStart)
        }
        if (needExitProbe && exitCountryKey != null) {
            startedProbe?.let { probe ->
                scheduleExitCountryLookup(service, guid, config, exitCountryKey, probe, lookupSession)
            }
        }
        LogUtil.i(AppConfig.TAG, "StartCore-Manager: Core started successfully")
        return true
    }

    /**
     * Stops the V2Ray core service.
     * Unregisters broadcast receivers, stops notifications, and shuts down plugins.
     * @return True if the core was stopped successfully, false otherwise.
     */
    fun stopCoreLoop(onStopped: () -> Unit = {}): Boolean {
        connectionTestScope.coroutineContext.cancelChildren()
        exitCountryScope.coroutineContext.cancelChildren()
        val service = getService()
        val stopping = Any()
        val monitor: NetworkMonitor?
        val dialer: IDialerService?
        val receivers: ServiceReceivers?
        synchronized(publicationLock) {
            generation = stopping
            stopRequested = true
            sessionActive = false
            receivers = serviceReceivers.also { serviceReceivers = null }
            currentVpnInterface = null
            publicationLock.publish(null)
            nonVpnSubscriptionPort = null
            runningVpn = null
            currentProbe = null
            exitCountrySession = null
            sessionClock.onCoreStopped()
            monitor = networkMonitor
            dialer = browserDialer.also { browserDialer = null }
        }
        TrafficStatsCollector.onCoreStopped()
        receivers?.unregister()
        monitor?.unregister()
        synchronized(publicationLock) {
            if (networkMonitor === monitor) networkMonitor = null
        }

        shutdownScope.launch {
            try {
                reloadLock.withLock {
                    if (generation === stopping) {
                        if (isRunning()) {
                            if (sessionClock.hasRestartCarry(SystemClock.elapsedRealtime())) {
                                flushTrafficBeforeCarriedRestart()
                            }
                            coreController.stopLoop()
                        }
                        TrafficStatsCollector.onCoreStopped()
                        synchronized(publicationLock) {
                            if (generation === stopping) stopRequested = false
                        }
                    }
                }
            } catch (e: Exception) {
                LogUtil.e(AppConfig.TAG, "StartCore-Manager: Failed to stop V2Ray loop", e)
            } finally {
                onStopped()
                sessionClock.onTeardownComplete()
            }
        }
        if (service == null) {
            dialer?.stop()
            return false
        }

        // Close existing browser dialer
        CoreNativeManager.reconcileBrowserDialer("")
        dialer?.stop()

        MessageHelper.sendMsg2UI(service, AppConfig.MSG_STATE_STOP_SUCCESS, "")
        NotificationManager.cancelNotification()

        return true
    }

    /**
     * Subscribes to upstream network changes for whichever run mode is active.
     * All three services share this manager, so the tunnel recovers from a handover in proxy only
     * and root mode as well, not just behind the VPN interface.
     */
    private fun startNetworkMonitor(service: Service, startGen: Any) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return

        val connectivity = service.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        lateinit var monitor: NetworkMonitor
        monitor = NetworkMonitor(
            connectivity = connectivity,
            onUnderlyingNetworksChanged = { networks -> serviceControl?.get()?.setUnderlyingNetworks(networks) },
            onHandover = { reloadCore(monitor) },
        )
        val installed = synchronized(publicationLock) {
            if (generation !== startGen || stopRequested || networkMonitor != null) {
                false
            } else {
                networkMonitor = monitor
                true
            }
        }
        if (!installed) return
        monitor.register()
        val stillOwner = synchronized(publicationLock) {
            generation === startGen && !stopRequested && networkMonitor === monitor
        }
        if (!stillOwner) {
            monitor.unregister()
            synchronized(publicationLock) {
                if (networkMonitor === monitor) networkMonitor = null
            }
        }
    }

    internal fun reportRestoredProfile(service: CoreVpnService, source: String) {
        synchronized(publicationLock) {
            if (!stopRequested && runningVpn?.guid == source && !service.manualSwitch.active && getService() === service) {
                MessageHelper.sendMsg2UI(service, AppConfig.MSG_STATE_RUNNING, runningProfile(source))
            }
        }
    }

    private fun runningProfile(guid: String, autoSwitch: Boolean = false): RunningProfile {
        val vpn = runningVpn?.takeIf { it.guid == guid }
        val profile = vpn?.config ?: currentConfig
        return RunningProfile(
            guid, autoSwitch, vpn?.fingerprint, startedAt,
            displayName = profile?.remarks,
            subscriptionId = profile?.subscriptionId,
        )
    }

    private fun restartService(control: ServiceControl, ticket: Any): Job {
        val context = control.getService().applicationContext
        val cancel = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, intent: Intent) {
                if (intent.getIntExtra("key", 0) == AppConfig.MSG_STATE_STOP) {
                    sessionClock.cancelRestart(ticket)
                }
            }
        }
        ContextCompat.registerReceiver(
            context, cancel, IntentFilter(AppConfig.BROADCAST_ACTION_SERVICE), ContextCompat.RECEIVER_NOT_EXPORTED
        )
        try {
            control.stopService()
        } catch (e: Exception) {
            sessionClock.cancelRestart(ticket)
            context.unregisterReceiver(cancel)
            throw e
        }
        return shutdownScope.launch {
            try {
                delay(500L)
                if (sessionClock.shouldRestart(ticket)) {
                    val started = LauncherManager.startService(context, showStartToast = false) {
                        sessionClock.dispatchRestart(ticket, it)
                    }
                    if (!started) sessionClock.dispatchRestart(ticket) { sessionClock.onStartFailed() }
                }
            } finally {
                context.unregisterReceiver(cancel)
            }
        }
    }

    /** No new core can enter while reloadLock is held. Never close or replace the VPN descriptor here. */
    private fun holdVpn(service: Service, live: () -> Boolean, retry: RunningVpn? = null) {
        check(reloadLock.isHeldByCurrentThread)
        val tun = currentVpnInterface ?: return
        fun owns() = live() && currentVpnInterface === tun && getService() === service
        val held = publicationLock.hold(service, ::owns, ::isRunning, {
            try {
                coreController.stopLoop()
            } catch (e: Exception) {
                LogUtil.w(AppConfig.TAG, "VPN rollback: failed to stop core", e)
            }
        }) {
            sessionActive = false
            runningVpn = null
            currentProbe = null
            exitCountrySession = null
            currentConfig = null
            try {
                NotificationManager.showNotification(null, blocked = true)
            } catch (e: Exception) {
                LogUtil.w(AppConfig.TAG, "VPN rollback: failed to update notification", e)
            }
        }
        if (held) return
        synchronized(publicationLock) {
            if (!owns()) return
            LogUtil.e(AppConfig.TAG, "VPN rollback: core still running, cannot confirm traffic blocking")
            // An aborted retry can leave its core alive. Do not replay the previous blocked state.
            if (retry != null && vpnBlocked && isRunning()) {
                currentConfig = retry.config
                runningVpn = retry
                sessionActive = true
                publicationLock.publish(retry.guid)
                val profile = runningProfile(retry.guid).copy(switchErrorRes = R.string.toast_services_failure)
                MessageHelper.sendMsg2UI(service, AppConfig.MSG_STATE_RUNNING, profile)
                NotificationManager.showNotification(retry.config, guid = retry.guid, manualSwitch = true)
            }
        }
    }

    private fun retryBlocked(service: CoreVpnService, expectedGen: Any, ticket: Any) {
        val descriptor = currentVpnInterface ?: return
        val switches = service.manualSwitch
        fun live() = switches.current(ticket) && isActiveSession(expectedGen, null) &&
            currentVpnInterface === descriptor && getService() === service
        var started: RunningVpn? = null
        isReloading = true
        try {
            val guid = checkNotNull(MmkvManager.getSelectServer())
            val config = LauncherManager.validateProfile(service, guid)
            val prepared = prepareCore(service, guid, config)
            switches.retryBlocked(ticket, service.tunnel, VpnTunnel.capture(guid), prepared, ::live) {
                if (isRunning()) coreController.stopLoop()
                check(live() && !isRunning() && MmkvManager.isSelected(guid, config))
                launchCore(service, descriptor, expectedGen, prepared = it, manual = true, retryTicket = ticket) { vpn ->
                    started = vpn
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            LogUtil.w(AppConfig.TAG, "VPN retry failed type=${error.javaClass.simpleName}")
        } finally {
            isReloading = false
            val current = runningVpn
            if (current == null) holdVpn(service, ::live, started)
            else synchronized(publicationLock) {
                if (live()) MessageHelper.sendMsg2UI(service, AppConfig.MSG_STATE_RUNNING, runningProfile(current.guid))
            }
        }
    }

    internal fun requestManualSwitch(service: CoreVpnService) {
        val expectedGen = generation
        val switches = service.manualSwitch
        val ticket = synchronized(publicationLock) { switches.request() }
        service.vpnScope.launch {
            reloadLock.withLock {
                try {
                    switchManually(service, expectedGen, ticket)
                } finally {
                    if (switches.finish(ticket)) service.onAutoTierPauseChanged()
                }
            }
        }
    }

    private fun switchManually(service: CoreVpnService, expectedGen: Any, ticket: Any) {
        val switches = service.manualSwitch
        fun live() = switches.active && generation === expectedGen && !stopRequested && getService() === service
        if (!live() || !switches.current(ticket)) return
        if (vpnBlocked) {
            retryBlocked(service, expectedGen, ticket)
            return
        }
        val (previous, oldTunnel) = ManualSwitch.reusableSession(isRunning(), runningVpn, service.tunnel) ?: run {
            val restart = synchronized(publicationLock) {
                if (!live() || !switches.current(ticket)) return
                sessionClock.onRestartRequested(SystemClock.elapsedRealtime())
            }
            LogUtil.w(AppConfig.TAG, "VPN manual switch: incomplete session, restarting service")
            restartService(service, restart)
            return
        }
        val target = MmkvManager.getSelectServer()

        fun restart(profile: RunningVpn, tunnel: VpnTunnel) {
            check(live())
            val rebuild = service.tunnel != tunnel
            if (rebuild) service.stopSharingForRestart()
            connectionTestScope.coroutineContext.cancelChildren()
            exitCountryScope.coroutineContext.cancelChildren()
            pauseTrafficForReload()
            if (isRunning()) coreController.stopLoop()
            check(live())
            val descriptor = service.replaceTunnel(tunnel)
            synchronized(publicationLock) {
                check(live())
                currentVpnInterface = descriptor
            }
            check(launchCore(service, descriptor, expectedGen, prepared = profile, manual = true))
            if (rebuild && live()) service.resumeSharing()
        }

        isReloading = true
        try {
            val result = switches.execute(
                ticket = ticket,
                live = ::live,
                prepare = {
                    val guid = checkNotNull(target)
                    val config = LauncherManager.validateProfile(service, guid)
                    val tunnel = VpnTunnel.capture(guid)
                    prepareCore(service, guid, config) to tunnel
                },
                stillSelected = { MmkvManager.getSelectServer() == target },
                replace = { (profile, tunnel) -> restart(profile, tunnel) },
                restore = { restart(previous, oldTunnel) },
                failure = { phase, e ->
                    val guid = if (phase == "rollback") previous.guid else target
                    LogUtil.w(AppConfig.TAG, "VPN manual switch: $phase failed profile=$guid type=${e.javaClass.simpleName}")
                },
            )
            val held = currentVpnInterface != null && service.tunnel != null
            synchronized(publicationLock) {
                when (switches.completion(ticket, live(), result, held)) {
                    ManualSwitch.Completion.IGNORE -> return
                    ManualSwitch.Completion.BLOCKED -> return@synchronized
                    ManualSwitch.Completion.STOP -> {
                        MessageHelper.sendMsg2UI(service, AppConfig.MSG_STATE_START_FAILURE, "")
                        return@synchronized
                    }
                    ManualSwitch.Completion.RUNNING -> Unit
                }
                val error = when (result) {
                    ManualSwitch.Result.INVALID -> R.string.toast_config_file_invalid
                    ManualSwitch.Result.RESTORED -> R.string.toast_services_failure
                    else -> null
                }
                if (error != null && target != null && target != previous.guid) {
                    MmkvManager.restoreSelectionIfCurrent(target, previous.guid)
                }
                val current = runningVpn ?: return
                val message = if (result == ManualSwitch.Result.CANCELLED) {
                    null
                } else {
                    error ?: LauncherManager.certificateWarning(current.config)
                }
                val profile = runningProfile(current.guid).copy(switchErrorRes = message)
                MessageHelper.sendMsg2UI(service, AppConfig.MSG_STATE_RUNNING, profile)
            }
            if (result == ManualSwitch.Result.FAILED) {
                if (held) holdVpn(service, ::live)
                else if (live() && switches.current(ticket)) service.stopService()
            }
        } finally {
            isReloading = false
        }
    }

    internal fun switchVpnProfile(
        expected: RunningVpn,
        target: String,
        tested: ProfileItem,
        onRestored: () -> Unit,
        valid: () -> Boolean,
        refresh: RefreshBinding? = null,
    ): Boolean {
        val service = getService() as? CoreVpnService ?: return false
        val tun = currentVpnInterface ?: return false
        if (MmkvManager.decodeServerConfig(target) != tested || !valid()) return false
        val targetExitKey = ExitCountryStore.serverKeyFor(target, tested)
        val automatic = refresh?.target == null
        fun commit() = service.manualSwitch.commitAutoSwitch {
            valid() && MmkvManager.replaceSelectionIfCurrent(expected.guid, expected.config, target, tested, refresh)
        }
        fun owns(profile: RunningVpn) = !stopRequested && currentVpnInterface === tun && runningVpn === profile
        if (!automatic && SubscriptionRefresh.equivalent(expected.config, tested)) {
            return reloadLock.withLock {
                if (!owns(expected) || !isRunning()) return false
                val cached = ExitCountryStore.loadCountryByKey(tested.remarks, targetExitKey)
                synchronized(publicationLock) {
                    if (!owns(expected) || !commit()) return false
                    runningVpn = expected.rebind(target, tested, targetExitKey)
                    currentConfig = tested
                    publicationLock.publish(target)
                    NotificationManager.showNotification(tested, guid = target, exitCountry = cached, manualSwitch = true)
                    MessageHelper.sendMsg2UI(service, AppConfig.MSG_STATE_RUNNING, runningProfile(target))
                }
                true
            }
        }
        val result = CoreConfigManager.getV2rayConfig(service, target, tested)
        if (!result.status) return false

        reloadLock.withLock {
            fun live() = owns(expected)
            if (service.manualSwitch.active || !live() || !isRunning() || !valid()) return false
            val tunnel = service.tunnel ?: return false
            tunnel.coreMismatch(result.content)?.let { reason ->
                LogUtil.w(AppConfig.TAG, "VPN auto tiers: switch refused profile=$target reason=$reason")
                return false
            }
            val fd = tunnel.coreFd(tun.fd)
            val cachedCountry = ExitCountryStore.loadCountryByKey(tested.remarks, targetExitKey)
            val needExitProbe = ExitCountryStore.needsLookupByKey(tested.remarks, targetExitKey) &&
                ActiveProbe.isSafeForExitCountry(result.content)
            isReloading = true
            connectionTestScope.coroutineContext.cancelChildren()
            exitCountryScope.coroutineContext.cancelChildren()
            try {
                pauseTrafficForReload()
                coreController.stopLoop()
                if (!live()) return false
                val next = startVpnCore(RunningVpn(target, tested, result.content, targetExitKey), fd, needExitProbe, ::live)
                check(isRunning()) { "Candidate core did not start" }
                check(valid()) { "Probe became stale" }
                val lookupSession = Any()
                var sessionStart = 0L
                synchronized(publicationLock) {
                    val committed = live() && commit()
                    check(committed) { "Selection changed during switch" }
                    currentConfig = next.config
                    runningVpn = next
                    currentProbe = next.activeProbe
                    exitCountrySession = lookupSession
                    sessionActive = true
                    sessionStart = startedAt
                    NotificationManager.showNotification(
                        next.config,
                        replaced = expected.config.takeIf { automatic },
                        manualSwitch = !automatic,
                        guid = target,
                        exitCountry = cachedCountry,
                    )
                    publicationLock.publish(target)
                    MessageHelper.sendMsg2UI(service, AppConfig.MSG_STATE_RUNNING, runningProfile(target, autoSwitch = automatic))
                }
                if (owns(next)) {
                    TrafficStatsCollector.onCoreStarted(service, sessionStart)
                }
                if (needExitProbe && targetExitKey != null && next.activeProbe != null) {
                    scheduleExitCountryLookup(service, target, tested, targetExitKey, next.activeProbe, lookupSession)
                }
                LogUtil.i(AppConfig.TAG, "VPN auto tiers: switched ${expected.guid} to $target")
                return true
            } catch (e: Exception) {
                LogUtil.w(AppConfig.TAG, "VPN auto tiers: switch failed profile=$target", e)
                if (!live()) return false
                try {
                    if (isRunning()) coreController.stopLoop()
                    if (!live()) return false
                    val rollbackExitKey = expected.exitCountryKey
                    val needRollbackProbe = ExitCountryStore.needsLookupByKey(expected.config.remarks, rollbackExitKey) &&
                        ActiveProbe.isSafeForExitCountry(expected.content)
                    val restored = startVpnCore(expected, fd, needRollbackProbe, ::live)
                    check(isRunning()) { "Original core did not restart" }
                    val rollbackSession = Any()
                    var rollbackSessionStart = 0L
                    synchronized(publicationLock) {
                        if (!live()) return false
                        MmkvManager.acknowledgeStart(restored.guid, restored.config)
                        runningVpn = restored
                        currentProbe = restored.activeProbe
                        exitCountrySession = rollbackSession
                        publicationLock.publish(expected.guid)
                        sessionActive = true
                        rollbackSessionStart = startedAt
                        onRestored()
                        if (!service.manualSwitch.active) {
                            MessageHelper.sendMsg2UI(service, AppConfig.MSG_STATE_RUNNING, runningProfile(expected.guid))
                        }
                    }
                    if (owns(restored)) {
                        TrafficStatsCollector.onCoreStarted(service, rollbackSessionStart)
                    }
                    if (needRollbackProbe && rollbackExitKey != null && restored.activeProbe != null) {
                        scheduleExitCountryLookup(
                            service, expected.guid, expected.config, rollbackExitKey, restored.activeProbe, rollbackSession
                        )
                    }
                } catch (rollback: Exception) {
                    LogUtil.e(AppConfig.TAG, "VPN auto tiers: rollback failed profile=${expected.guid}", rollback)
                    holdVpn(service, ::live)
                }
                return false
            } finally {
                isReloading = false
            }
        }
    }

    /**
     * Restarts the core in place after the upstream network changed: the service, the notification
     * and the VPN interface all stay up, so nothing of this is visible.
     *
     * The config is rebuilt on purpose, outbound server domains are resolved while building it and
     * an address resolved on a network that is gone can be unusable on the new one.
     *
     * @return True if the core is running again.
     */
    private fun reloadCore(owner: NetworkMonitor): Boolean = reloadLock.withLock {
        if (stopRequested || networkMonitor !== owner) return false
        if (isReloading || vpnBlocked) return false
        val service = getService() ?: return false
        if (!isRunning()) return false
        val tunFd = currentVpnInterface
        val previous = runningVpn
        fun deferHandover() = service is CoreVpnService &&
            service.manualSwitch.deferHandoverIfActive { reloadCore(owner) }
        if (deferHandover()) return false
        val expectedGen = generation
        fun live() = !stopRequested && networkMonitor === owner && currentVpnInterface === tunFd && getService() === service
        var reloaded = false

        try {
            isReloading = true
            isHandoverReloading = true
            val prepared = if (previous != null && service is CoreVpnService) {
                try {
                    service.tunnel?.forHandover(
                        previous,
                        MmkvManager.getSelectServer()?.takeIf { it == previous.guid },
                        capture = { if (SettingsManager.isVpnMode()) VpnTunnel.capture(it) else null },
                        prepare = { guid -> MmkvManager.decodeServerConfig(guid)?.let { prepareCore(service, guid, it) } },
                    ) ?: previous
                } catch (e: Exception) {
                    LogUtil.w(AppConfig.TAG, "VPN handover: using saved config profile=${previous.guid} type=${e.javaClass.simpleName}")
                    previous
                }
            } else null
            if (!live() || deferHandover()) return false
            connectionTestScope.coroutineContext.cancelChildren()
            exitCountryScope.coroutineContext.cancelChildren()
            LogUtil.i(AppConfig.TAG, "StartCore-Manager: Core reload start...")

            pauseTrafficForReload()
            coreController.stopLoop()
            if (!live()) return false
            if (!launchCore(service, tunFd, expectedGen, owner, prepared) || !live()) return false

            LogUtil.i(AppConfig.TAG, "StartCore-Manager: Core reload finished")
            reloaded = true
            true
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "${runModeLabel(service, tunFd)} handover: reload failed profile=${previous?.guid}", e)
            if (!live()) return false
            if (tunFd != null && previous != null) {
                try {
                    fun canRestore() = (service is CoreVpnService && service.manualSwitch.active) ||
                        previous.canRestore(MmkvManager.getSelectServer(), MmkvManager.decodeServerConfig(previous.guid)) ||
                        MmkvManager.refreshFor(previous.guid, previous.fingerprint) != null
                    if (isRunning() && runningVpn === previous) return true
                    if (!isRunning() && canRestore()) {
                        val fd = (service as? CoreVpnService)?.tunnel?.coreFd(tunFd.fd) ?: return false
                        if (!live()) return false
                        val rollbackExitKey = previous.exitCountryKey
                        val rollbackCountry = ExitCountryStore.loadCountryByKey(previous.config.remarks, rollbackExitKey)
                        val needRollbackProbe = ExitCountryStore.needsLookupByKey(previous.config.remarks, rollbackExitKey) &&
                            ActiveProbe.isSafeForExitCountry(previous.content)
                        val restored = startVpnCore(previous, fd, needRollbackProbe, ::live)
                        check(isRunning() && canRestore()) { "VPN handover rollback invalid" }
                        val rollbackSession = Any()
                        var rollbackSessionStart = 0L
                        synchronized(publicationLock) {
                            if (!live()) return false
                            MmkvManager.acknowledgeStart(restored.guid, restored.config)
                            currentConfig = previous.config
                            runningVpn = restored
                            currentProbe = restored.activeProbe
                            exitCountrySession = rollbackSession
                            publicationLock.publish(previous.guid)
                            sessionActive = true
                            rollbackSessionStart = startedAt
                            if (!service.manualSwitch.active) {
                                MessageHelper.sendMsg2UI(service, AppConfig.MSG_STATE_RUNNING, runningProfile(previous.guid))
                            }
                            NotificationManager.showNotification(
                                previous.config,
                                guid = previous.guid,
                                exitCountry = rollbackCountry,
                            )
                        }
                        if (live()) {
                            TrafficStatsCollector.onCoreStarted(service, rollbackSessionStart)
                        }
                        if (needRollbackProbe && rollbackExitKey != null && restored.activeProbe != null) {
                            scheduleExitCountryLookup(
                                service, previous.guid, previous.config, rollbackExitKey, restored.activeProbe, rollbackSession
                            )
                        }
                        reloaded = true
                        return true
                    }
                } catch (rollback: Exception) {
                    LogUtil.e(AppConfig.TAG, "VPN handover: rollback failed profile=${previous.guid}", rollback)
                }
            }
            if (tunFd != null) {
                holdVpn(service, ::live)
                return false
            }
            synchronized(publicationLock) {
                if (!live()) return false
                currentProbe = null
                exitCountrySession = null
                service.stopSelf()
                val message = e.message?.takeUnless { it.isBlank() } ?: e.javaClass.simpleName
                MessageHelper.sendMsg2UI(service, AppConfig.MSG_STATE_START_FAILURE, message)
            }
            false
        } finally {
            isHandoverReloading = false
            isReloading = false
            if (reloaded) _handoverVersion.update { it + 1 }
        }
    }

    /**
     * Queries and resets all outbound traffic counters in one core call.
     * Go side format: tag,direction,value;tag,direction,value;
     */
    fun queryAllOutboundTrafficStats(): List<OutboundTrafficStat> =
        queryAllOutboundTrafficStatsOrNull().orEmpty()

    /**
     * Returns null instead of an empty list when the core is stopped or a reload holds [reloadLock],
     * so callers can skip the tick without treating lock contention as zero traffic.
     */
    internal fun queryAllOutboundTrafficStatsOrNull(): List<OutboundTrafficStat>? {
        if (!reloadLock.tryLock()) return null
        val payload = try {
            if (!isRunning()) return null
            coreController.queryAllOutboundTrafficStats()
        } finally {
            reloadLock.unlock()
        }
        return parseOutboundTrafficStats(payload)
    }

    private fun pauseTrafficForReload() {
        val stats = if (isRunning()) {
            try {
                parseOutboundTrafficStats(coreController.queryAllOutboundTrafficStats())
            } catch (e: Exception) {
                LogUtil.w(AppConfig.TAG, "TrafficStatsCollector: pre-reload flush failed", e)
                emptyList()
            }
        } else {
            emptyList()
        }
        TrafficStatsCollector.pauseForReload(stats)
    }

    private fun flushTrafficBeforeCarriedRestart() {
        try {
            val stats = parseOutboundTrafficStats(coreController.queryAllOutboundTrafficStats())
            TrafficStatsCollector.flushBeforeCarriedRestart(stats)
        } catch (e: Exception) {
            LogUtil.w(AppConfig.TAG, "TrafficStatsCollector: pre-restart flush failed", e)
        }
    }

    internal fun parseOutboundTrafficStats(payload: String): List<OutboundTrafficStat> {
        val result = ArrayList<OutboundTrafficStat>()

        payload.split(';').forEach { entry ->
            if (entry.isBlank()) return@forEach

            val parts = entry.split(',', limit = 3)
            if (parts.size != 3) return@forEach

            val value = parts[2].toLongOrNull() ?: return@forEach

            result.add(
                OutboundTrafficStat(
                    tag = parts[0],
                    direction = parts[1],
                    value = value,
                )
            )
        }
        return result
    }

    /**
     * Measures the connection delay for the current V2Ray configuration.
     * Tests with primary URL first, then falls back to alternative URL if needed.
     * Also fetches remote IP information if the delay test was successful.
     */
    private fun measureV2rayDelay(request: DelayRequest) {
        val requestId = request.id
        val service = getService() ?: return
        fun current() = synchronized(publicationLock) { !stopRequested && publicationLock.guid == request.guid }
        if (!isRunning() || isReloading || !current()) {
            MessageHelper.sendMsg2UI(service, AppConfig.MSG_MEASURE_DELAY_CANCEL, "", requestId)
            return
        }

        connectionTestScope.coroutineContext.cancelChildren()
        connectionTestScope.launch {
            var time = -1L
            var errorStr = ""

            try {
                time = coreController.measureDelay(SettingsManager.getDelayTestUrl(), SettingsManager.getRealPingTimeout())
            } catch (e: Exception) {
                LogUtil.e(AppConfig.TAG, "Delay measurement failed type=${e.javaClass.simpleName}")
                errorStr = e.javaClass.simpleName
            }
            if (time == -1L) {
                ensureActive()
                try {
                    time = coreController.measureDelay(SettingsManager.getDelayTestUrl(true), SettingsManager.getRealPingTimeout())
                } catch (e: Exception) {
                    LogUtil.e(AppConfig.TAG, "Delay measurement failed type=${e.javaClass.simpleName}")
                    errorStr = e.javaClass.simpleName
                }
            }

            ensureActive()
            val initialResult = ConnectionTestResult(
                delayMillis = time,
                errorMessage = errorStr,
                country = null,
                ipAddress = null,
            )
            withContext(Dispatchers.Main.immediate) {
                if (isRunning() && current()) {
                    MessageHelper.sendMsg2UI(service, AppConfig.MSG_MEASURE_DELAY_RESULT, initialResult, requestId)
                } else {
                    MessageHelper.sendMsg2UI(service, AppConfig.MSG_MEASURE_DELAY_CANCEL, "", requestId)
                    return@withContext
                }
            }

            if (!request.automatic && time >= 0 && current()) {
                val endpoint = SpeedtestManager.getRemoteIPInfo()
                if (endpoint != null && (endpoint.country != null || endpoint.ipAddress != null)) {
                    ensureActive()
                    val fullResult = ConnectionTestResult(
                        delayMillis = time,
                        errorMessage = errorStr,
                        country = endpoint.country,
                        ipAddress = endpoint.ipAddress,
                    )
                    withContext(Dispatchers.Main.immediate) {
                        if (isRunning() && current()) {
                            MessageHelper.sendMsg2UI(service, AppConfig.MSG_MEASURE_DELAY_RESULT, fullResult, requestId)
                        }
                    }
                }
            }
        }.invokeOnCompletion { cause ->
            if (cause is CancellationException) {
                MessageHelper.sendMsg2UI(service, AppConfig.MSG_MEASURE_DELAY_CANCEL, "", requestId)
            }
        }
    }

    private fun scheduleExitCountryLookup(
        service: Service,
        guid: String,
        config: ProfileItem,
        serverKey: String,
        probe: ActiveProbe,
        session: Any,
    ) {
        exitCountryScope.coroutineContext.cancelChildren()
        exitCountryScope.launch {
            val rawUrl = MmkvManager.decodeSettingsString(AppConfig.PREF_IP_API_URL)
                ?.takeIf { it.isNotBlank() } ?: AppConfig.IP_API_URL
            fun stillCurrent() = synchronized(publicationLock) {
                !stopRequested && isRunning() && exitCountrySession === session &&
                    publicationLock.guid == guid && currentConfig == config
            }
            ExitCountryLookup.runForSession(
                fetchCode = { ExitCountryLookup.fetch(probe, rawUrl, guid) },
                isStillCurrent = ::stillCurrent,
                commit = { code ->
                    synchronized(publicationLock) {
                        if (!stillCurrent()) return@synchronized
                        val saved = ExitCountryStore.save(serverKey, code) ?: return@synchronized
                        NotificationManager.updateExitCountry(guid, saved)
                        MessageHelper.sendMsg2UI(
                            service,
                            AppConfig.MSG_EXIT_COUNTRY_UPDATED,
                            ExitCountryUpdate(guid, saved),
                        )
                    }
                },
            )
        }
    }

    /**
     * Gets the current service instance.
     * @return The current service instance, or null if not available.
     */
    private fun getService(): Service? {
        return serviceControl?.get()?.getService()
    }

    /**
     * Core callback handler implementation for handling V2Ray core events.
     * Handles startup, shutdown, socket protection, and status emission.
     */
    private class CoreCallback : CoreCallbackHandler {
        /**
         * Called when V2Ray core starts up.
         * @return 0 for success, any other value for failure.
         */
        override fun startup(): Long {
            LogUtil.i(AppConfig.TAG, "StartCore-Manager: CoreCallback startup")
            return 0
        }

        /**
         * Called when V2Ray core shuts down.
         * @return 0 for success, any other value for failure.
         */
        override fun shutdown(): Long {
            LogUtil.i(AppConfig.TAG, "StartCore-Manager: CoreCallback shutdown")
            return 0
        }

        /**
         * Called when V2Ray core emits status information.
         * @param l Status code.
         * @param s Status message.
         * @return Always returns 0.
         */
        override fun onEmitStatus(l: Long, s: String?): Long {
            LogUtil.i(AppConfig.TAG, "StartCore-Manager: CoreCallback onEmitStatus $s")
            return 0
        }
    }

    /**
     * Process finder implementation for Xray core.
     * Uses ConnectivityManager to find the owning UID of a connection based on network parameters.
     */
    private class XrayProcessFinder(context: Context) : ProcessFinder {
        private val cm: ConnectivityManager? = context.getSystemService(ConnectivityManager::class.java)

        override fun findProcessByConnection(network: String, srcIP: String, srcPort: Long, destIP: String, destPort: Long): Long {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return -1L
            if (cm == null) return -1L
            val proto = when (network) {
                "tcp" -> OsConstants.IPPROTO_TCP
                "udp" -> OsConstants.IPPROTO_UDP
                else -> return -1L
            }

            if (destIP.isBlank() || destPort == 0L) {
                LogUtil.d(AppConfig.TAG, "ProcessFinder: Find $network connection from $srcIP:$srcPort to :$destPort, (no dest)")
                return -1L
            }

            return try {
                val uid = cm.getConnectionOwnerUid(
                    proto,
                    InetSocketAddress(srcIP, srcPort.toInt()),
                    InetSocketAddress(destIP, destPort.toInt())
                ).toLong()
                LogUtil.d(AppConfig.TAG, "ProcessFinder: Find $network connection from $srcIP:$srcPort to $destIP:$destPort, uid=$uid")
                //LogUtil.d(AppConfig.TAG, "ProcessFinder: Find $network connection from $srcIP:$srcPort to $destIP:$destPort, uid=$uid,${PackageUidResolver.uidToPackageName(uid.toString())}")

                uid
            } catch (_: Exception) {
                -1L
            }
        }
    }

    internal class ServiceReceivers(
        private val service: Service,
        private val mode: String,
        private val publication: ServicePublication,
    ) {
        private val registered = mutableListOf<BroadcastReceiver>()

        fun register(activeControl: () -> ServiceControl?) {
            val commands = ReceiveMessageHandler(activeControl, publication)
            val commandFilter = IntentFilter(AppConfig.BROADCAST_ACTION_SERVICE)
            ContextCompat.registerReceiver(service, commands, commandFilter, ContextCompat.RECEIVER_NOT_EXPORTED)
            registered.add(commands)

            val screen = ScreenReceiver(activeControl)
            val screenFilter = IntentFilter(Intent.ACTION_SCREEN_ON).apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_USER_PRESENT)
            }
            ContextCompat.registerReceiver(service, screen, screenFilter, ContextCompat.RECEIVER_EXPORTED)
            registered.add(screen)
        }

        @Synchronized
        fun unregister() {
            for (receiver in registered) {
                try {
                    service.unregisterReceiver(receiver)
                } catch (e: Exception) {
                    LogUtil.e(AppConfig.TAG, "$mode cleanup: failed to unregister ${receiver.javaClass.simpleName}", e)
                }
            }
            registered.clear()
        }
    }

    private class ReceiveMessageHandler(
        private val activeControl: () -> ServiceControl?,
        private val publication: ServicePublication,
    ) : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (intent?.action != AppConfig.BROADCAST_ACTION_SERVICE) return
            val serviceControl = activeControl() ?: return
            when (intent.getIntExtra("key", 0)) {
                AppConfig.MSG_REGISTER_CLIENT -> publication.register(serviceControl.getService())

                AppConfig.MSG_TIER_HISTORY -> {
                    if (!isOrderedBroadcast) return
                    val service = serviceControl.getService() as? CoreVpnService ?: return
                    val known = intent.serializable<TierCursor>("content") ?: return
                    val journal = service.tierJournal ?: return
                    MessageHelper.replyTierHistory(this, journal.reply(known, SystemClock::elapsedRealtime))
                }

                AppConfig.MSG_TIER_PAUSE -> (serviceControl.getService() as? CoreVpnService)?.onAutoTierPauseChanged()

                AppConfig.MSG_TRAFFIC_STATS -> {
                    if (!isOrderedBroadcast) return
                    val service = serviceControl.getService()
                    MessageHelper.replyTrafficStats(this, TrafficStatsCollector.onUiSnapshotRequested(service))
                }

                AppConfig.MSG_SPEED_SETTING_CHANGED -> {
                    val enabled = intent.serializable<Boolean>("content")
                        ?: (MmkvManager.decodeSettingsBool(AppConfig.PREF_SPEED_ENABLED) == true)
                    TrafficStatsCollector.onNotificationSpeedSettingChanged(serviceControl.getService(), enabled)
                }

                AppConfig.MSG_UNREGISTER_CLIENT -> {
                    // nothing to do
                }

                AppConfig.MSG_STATE_START -> {
                    // nothing to do
                }

                AppConfig.MSG_STATE_STOP -> {
                    LogUtil.i(AppConfig.TAG, "StartCore-Manager: Stop service")
                    synchronized(publicationLock) {
                        (serviceControl.getService() as? CoreVpnService)?.manualSwitch?.cancel()
                        sessionClock.onExplicitStop()
                    }
                    TrafficStatsCollector.onExplicitStop()
                    serviceControl.stopService()
                }

                AppConfig.MSG_STATE_RESTART -> {
                    LogUtil.i(AppConfig.TAG, "StartCore-Manager: Restart service")
                    // The UI and daemon run in separate processes, so acknowledge the active
                    // daemon before stopping it instead of relying on possibly stale UI state.
                    if (isOrderedBroadcast) resultCode = Activity.RESULT_OK

                    val service = serviceControl.getService()
                    val profileReload = intent.getStringExtra("content") == LauncherManager.RELOAD_PROFILE &&
                        SettingsManager.isVpnMode() && !SettingsManager.isRootMode()
                    if (service is CoreVpnService && (vpnBlocked || profileReload)) {
                        requestManualSwitch(service)
                        return
                    }
                    val pendingResult = goAsync()
                    val ticket = sessionClock.onRestartRequested(SystemClock.elapsedRealtime())
                    shutdownScope.launch {
                        try {
                            if (sessionClock.shouldRestart(ticket)) restartService(serviceControl, ticket).join()
                        } finally {
                            pendingResult.finish()
                        }
                    }
                }

                AppConfig.MSG_MEASURE_DELAY -> {
                    if (isOrderedBroadcast) resultCode = Activity.RESULT_OK
                    intent.serializable<DelayRequest>("content")?.let { measureV2rayDelay(it) }
                }
            }
        }
    }

    private class ScreenReceiver(private val activeControl: () -> ServiceControl?) : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            val serviceControl = activeControl() ?: return
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    LogUtil.i(AppConfig.TAG, "StartCore-Manager: Screen off")
                    TrafficStatsCollector.onScreenOff()
                }

                Intent.ACTION_SCREEN_ON -> {
                    LogUtil.i(AppConfig.TAG, "StartCore-Manager: Screen on")
                    TrafficStatsCollector.onScreenOn(serviceControl.getService())
                }
            }
        }
    }
}
