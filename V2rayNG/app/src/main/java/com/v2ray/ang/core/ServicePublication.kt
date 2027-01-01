package com.v2ray.ang.core

import android.app.Service
import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.RunningProfile
import com.v2ray.ang.helper.MessageHelper
import com.v2ray.ang.service.CoreVpnService

/** The manager holds this monitor across core publication and client registration. */
internal class ServicePublication(private val running: (String) -> RunningProfile?) {
    var guid: String? = null
        private set
    @Volatile var blocked = false
        private set

    fun isActiveForControls(reloadingTunnel: Boolean = false, coreRunning: () -> Boolean) =
        blocked || reloadingTunnel || coreRunning()

    fun publish(profile: String?) {
        guid = profile
        blocked = false
    }

    /** The caller serializes native operations with reloadLock. Stop must remain able to revoke ownership. */
    fun hold(
        service: Service,
        ownsTunnel: () -> Boolean,
        coreRunning: () -> Boolean,
        stopCore: () -> Unit,
        onStopped: () -> Unit,
    ): Boolean {
        if (!ownsTunnel()) return false
        if (coreRunning()) {
            if (!ownsTunnel()) return false
            stopCore()
            if (coreRunning()) return false
        }
        synchronized(this) {
            if (!ownsTunnel()) return false
            guid = null
            blocked = true
            try {
                onStopped()
            } finally {
                register(service)
            }
            return true
        }
    }

    @Synchronized
    fun register(service: Service) {
        if (blocked) {
            MessageHelper.sendMsg2UI(service, AppConfig.MSG_STATE_VPN_BLOCKED, "")
            return
        }
        if (service is CoreVpnService && service.manualSwitch.active) return
        val profile = guid?.let(running)
        if (profile == null) MessageHelper.sendMsg2UI(service, AppConfig.MSG_STATE_NOT_RUNNING, "")
        else MessageHelper.sendMsg2UI(service, AppConfig.MSG_STATE_RUNNING, profile)
    }
}
