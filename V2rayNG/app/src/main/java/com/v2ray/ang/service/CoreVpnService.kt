package com.v2ray.ang.service

import android.annotation.SuppressLint
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Network
import android.net.ProxyInfo
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.StrictMode
import com.v2ray.ang.AppConfig
import com.v2ray.ang.AppConfig.LOOPBACK
import com.v2ray.ang.contracts.ServiceControl
import com.v2ray.ang.contracts.Tun2SocksControl
import com.v2ray.ang.core.CoreServiceManager
import com.v2ray.ang.core.ManualSwitch
import com.v2ray.ang.handler.AppLocaleManager
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.NotificationManager
import com.v2ray.ang.root.RootLanSharing
import com.v2ray.ang.util.LogUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.lang.ref.SoftReference
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

@SuppressLint("VpnServicePolicy")
class CoreVpnService : VpnService(), ServiceControl {
    private val vpnInterface = AtomicReference<ParcelFileDescriptor?>(null)
    @Volatile private var isRunning = false
    @Volatile internal var tunnel: VpnTunnel? = null
        private set
    private var tun2SocksService: Tun2SocksControl? = null
    private val isStartingLock = AtomicBoolean(false)
    internal val vpnPendingOrOpen: Boolean
        get() = isStartingLock.get() || vpnInterface.get() != null || manualSwitch.active
    internal val vpnScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    internal val manualSwitch = ManualSwitch()
    private var autoTierJob: Job? = null
    @Volatile internal var tierJournal: TierJournal? = null
        private set
    private val _autoTierPauseVersion = MutableStateFlow(0L)
    internal val autoTierPauseVersion = _autoTierPauseVersion.asStateFlow()

    /** The stored settings hold the pause itself. This only wakes the monitor, which re-reads them. */
    internal fun onAutoTierPauseChanged() = _autoTierPauseVersion.update { it + 1 }

    override fun onCreate() {
        super.onCreate()
        LogUtil.i(AppConfig.TAG, "StartCore-VPN: Service created")
        val policy = StrictMode.ThreadPolicy.Builder().permitAll().build()
        StrictMode.setThreadPolicy(policy)
        CoreServiceManager.serviceControl = SoftReference(this)
    }

    override fun onRevoke() {
        LogUtil.w(AppConfig.TAG, "StartCore-VPN: Permission revoked")
        stopAllService()
    }

//    override fun onLowMemory() {
//        stopV2Ray()
//        super.onLowMemory()
//    }

    override fun onDestroy() {
        vpnScope.cancel()
        if (isRunning) stopAllService()
        super.onDestroy()
        LogUtil.i(AppConfig.TAG, "StartCore-VPN: Service destroyed")

        unlockStart()
        NotificationManager.cancelNotification()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        NotificationManager.ensureForeground()
        if (isRunning && manualSwitch.active) return START_STICKY
        // A held TUN still owns the VPN route even when both native starts have failed.
        if (isRunning && vpnInterface.get() != null) {
            if (CoreServiceManager.vpnBlocked) CoreServiceManager.requestManualSwitch(this)
            return START_STICKY
        }
        // Always-on VPN restarts from OS deliver intent.action == SERVICE_INTERFACE or null intent.
        // Reset any stuck start lock left by a killed process to allow setupVpnService() to run.
        val isSystemVpnStart = intent == null || intent.action == SERVICE_INTERFACE
        if (isSystemVpnStart) {
            unlockStart()
        }
        if (!tryLockStart()) {
            LogUtil.w(AppConfig.TAG, "StartCore-VPN: Start already in progress")
            return START_NOT_STICKY
        }
        LogUtil.i(AppConfig.TAG, "StartCore-VPN: Service command received, systemVpnStart=$isSystemVpnStart")
        if (!setupVpnService()) {
            CoreServiceManager.onStartFailed()
            unlockStart()
            // Stop service if setup fails to avoid infinite restart loops (START_STICKY)
            stopSelf()
            return START_NOT_STICKY
        }
        startService()
        return START_STICKY
    }

    override fun getService(): Service {
        return this
    }

    override fun startService() {
        val descriptor = vpnInterface.get()
        if (descriptor == null) {
            LogUtil.e(AppConfig.TAG, "StartCore-VPN: Interface not initialized")
            return
        }
        if (!CoreServiceManager.startCoreLoop(descriptor)) {
            LogUtil.e(AppConfig.TAG, "StartCore-VPN: Failed to start core loop")
            stopAllService()
            return
        }

        autoTierJob?.cancel()
        val journal = TierJournal()
        tierJournal = journal
        autoTierJob = vpnScope.launch {
            AutoTierMonitor(this@CoreVpnService, journal).run()
        }

        resumeSharing()
    }

    override fun stopService() {
        stopAllService(true)
    }

    override fun vpnProtect(socket: Int): Boolean {
        return protect(socket)
    }

    override fun setUnderlyingNetworks(networks: Array<Network>?): Boolean {
        return super<VpnService>.setUnderlyingNetworks(networks)
    }

    override fun attachBaseContext(newBase: Context?) {
        val context = newBase?.let(AppLocaleManager::localizedContext)
        super.attachBaseContext(context)
    }

    /**
     * Sets up the VPN service.
     * Prepares the VPN and configures it if preparation is successful.
     */
    private fun setupVpnService(): Boolean {
        val prepare = prepare(this)
        if (prepare != null) {
            LogUtil.e(AppConfig.TAG, "StartCore-VPN: Permission not granted")
            return false
        }

        if (!configureVpnService(VpnTunnel.capture(MmkvManager.getSelectServer()))) {
            LogUtil.e(AppConfig.TAG, "StartCore-VPN: Configuration failed")
            stopAllService()
            return false
        }

        runTun2socks()
        return true
    }

    /**
     * Configures the VPN service.
     * @return True if the VPN service was configured successfully, false otherwise.
     */
    private fun configureVpnService(settings: VpnTunnel): Boolean {
        val builder = Builder()

        // Configure network settings (addresses, routing and DNS)
        configureNetworkSettings(builder, settings)

        // Configure app-specific settings (session name and per-app proxy)
        configurePerAppProxy(builder, settings)

        // Close the old interface since the parameters have been changed
        vpnInterface.getAndSet(null)?.let { closeInterface(it, "old interface") }

        // Configure platform-specific features
        configurePlatformFeatures(builder, settings)

        // Create a new interface using the builder and save the parameters
        try {
            val established = builder.establish()!!
            tunnel = settings
            vpnInterface.set(established)
            LogUtil.i(AppConfig.TAG, "VPN setup: interface established")
            isRunning = true
            return true
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "VPN setup: failed to establish interface", e)
        }
        return false
    }

    /**
     * Configures the basic network settings for the VPN.
     * This includes IP addresses, routing rules, and DNS servers.
     *
     * @param builder The VPN Builder to configure
     */
    private fun configureNetworkSettings(builder: Builder, settings: VpnTunnel) {
        val bypassLan = settings.bypassLan

        // Configure IPv4 settings
        builder.setMtu(settings.mtu)
        builder.addAddress(settings.ipv4, 30)

        // Configure routing rules
        if (bypassLan) {
            AppConfig.ROUTED_IP_LIST.forEach {
                val addr = it.split('/')
                builder.addRoute(addr[0], addr[1].toInt())
            }
        } else {
            builder.addRoute("0.0.0.0", 0)
        }

        // Configure IPv6 if enabled
        if (settings.ipv6 != null) {
            builder.addAddress(settings.ipv6, 126)
            if (bypassLan) {
                builder.addRoute("2000::", 3) // Currently only 1/8 of total IPv6 is in use
                builder.addRoute("fc00::", 18) // Xray-core default FakeIPv6 Pool
            } else {
                builder.addRoute("::", 0)
            }
        }

        // Configure DNS servers
        settings.dns.forEach { builder.addDnsServer(it) }

        //builder.setSession(V2RayServiceManager.getRunningServerName())
    }

    /**
     * Configures platform-specific VPN features for different Android versions.
     *
     * @param builder The VPN Builder to configure
     */
    private fun configurePlatformFeatures(builder: Builder, settings: VpnTunnel) {
        // Android Q (API 29) and above: Configure metering and HTTP proxy
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            builder.setMetered(false)
            if (settings.httpPort != null) {
                builder.setHttpProxy(ProxyInfo.buildDirectProxy(LOOPBACK, settings.httpPort))
            }
        }
    }

    /**
     * Configures per-app proxy rules for the VPN builder.
     *
     * - If per-app proxy is not enabled, disallow the VPN service's own package.
     * - If no apps are selected, disallow the VPN service's own package.
     * - If bypass mode is enabled, disallow all selected apps (including self).
     * - If proxy mode is enabled, only allow the selected apps (excluding self).
     *
     * @param builder The VPN Builder to configure.
     */
    private fun configurePerAppProxy(builder: Builder, settings: VpnTunnel) {
        settings.apps.forEach {
            try {
                if (settings.bypassApps) {
                    // In bypass mode, disallow the selected apps
                    builder.addDisallowedApplication(it)
                } else {
                    // In proxy mode, only allow the selected apps
                    builder.addAllowedApplication(it)
                }
            } catch (e: PackageManager.NameNotFoundException) {
                LogUtil.e(AppConfig.TAG, "StartCore-VPN: Failed to configure app", e)
            }
        }
    }

    /**
     * Runs the tun2socks process.
     * Starts the tun2socks process with the appropriate parameters.
     */
    private fun runTun2socks() {
        val descriptor = vpnInterface.get() ?: return
        val settings = tunnel ?: return
        if (settings.hev != null) {
            tun2SocksService = TProxyService(
                tunnel = settings,
                context = applicationContext,
                vpnInterface = descriptor,
                isRunningProvider = { isRunning },
                restartCallback = { runTun2socks() }
            )
        } else {
            tun2SocksService = null
        }

        tun2SocksService?.startTun2Socks()
    }

    @Synchronized
    internal fun stopSharingForRestart() {
        if (isRunning) RootLanSharing.stopClientSharing(this)
    }

    @Synchronized
    internal fun resumeSharing() {
        if (isRunning) tunnel?.let { RootLanSharing.startClientSharing(this, it) }
    }

    @Synchronized
    internal fun replaceTunnel(settings: VpnTunnel): ParcelFileDescriptor {
        check(isRunning)
        if (settings != tunnel) {
            tun2SocksService?.stopTun2Socks()
            tun2SocksService = null
            tunnel = null
            check(configureVpnService(settings))
            runTun2socks()
        }
        return checkNotNull(vpnInterface.get())
    }

    @Synchronized
    private fun stopAllService(isForced: Boolean = true) {
        manualSwitch.cancel()
        autoTierJob?.cancel()
        autoTierJob = null
        tierJournal = null
        unlockStart()

        val wasRunning = isRunning
        isRunning = false
        tunnel = null
        val tun2Socks = tun2SocksService
        tun2SocksService = null
        val descriptor = if (isForced) vpnInterface.getAndSet(null) else null
        if (!wasRunning && tun2Socks == null && descriptor == null && !CoreServiceManager.isRunning()) {
            if (isForced) stopSelf()
            return
        }

        tun2Socks?.stopTun2Socks()

        RootLanSharing.stopClientSharing(this)

        if (isForced) stopSelf()
        CoreServiceManager.stopCoreLoop {
            closeInterface(descriptor, "VPN interface")
        }
    }

    private fun closeInterface(descriptor: ParcelFileDescriptor?, label: String) {
        if (descriptor == null) return
        try {
            descriptor.close()
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "StartCore-VPN: Failed to close $label", e)
        }
    }

    fun tryLockStart(): Boolean {
        LogUtil.w(AppConfig.TAG, "StartCore-VPN: tryLockStart: ${isStartingLock.get()}")
        return isStartingLock.compareAndSet(false, true)
    }

    fun unlockStart() {
        isStartingLock.set(false)
        LogUtil.w(AppConfig.TAG, "StartCore-VPN: unlockStart")
    }
}
