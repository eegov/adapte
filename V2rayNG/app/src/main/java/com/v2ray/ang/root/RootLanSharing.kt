package com.v2ray.ang.root

import android.content.Context
import com.v2ray.ang.service.CoreVpnService
import com.v2ray.ang.service.VpnTunnel
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking


object RootLanSharing {

    private var lanSharingStarted = false
    private var lanShareJob: Job? = null

    internal fun startClientSharing(service: CoreVpnService, tunnel: VpnTunnel) {
        if (tunnel.sharingDns == null || lanShareJob != null) return
        lanSharingStarted = true
        lanShareJob = service.vpnScope.launch { RootProxyManager.startClientSharing(service, tunnel) }
    }

    /**
     * Remove LAN/tethering sharing rules + helper before stopping the core. Wait for the
     * async setup to finish first, otherwise a stop during setup tears down before the
     * rules are installed and they leak (orphan FORWARD/policy-routing rules + client tun).
     */
    fun stopClientSharing(context: Context) {
        if (!lanSharingStarted) return

        lanSharingStarted = false
        runBlocking { lanShareJob?.cancelAndJoin() }
        lanShareJob = null
        RootProxyManager.stop(context)
    }
}
