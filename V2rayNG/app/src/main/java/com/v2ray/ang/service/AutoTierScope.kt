package com.v2ray.ang.service

import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.handler.AutoTierSettings
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.util.JsonUtil
import java.security.MessageDigest

/**
 * The stored part of the auto tier precondition. The daemon's monitor and the main screen both ask it,
 * so the toggle cannot promise a failover that the monitor will skip. Network and core state stay in the monitor.
 */
internal object AutoTierScope {
    fun eligible(guid: String): ProfileItem? =
        MmkvManager.decodeServerConfig(guid)?.takeIf(AutoTierPolicy::isEligibleProfile)

    /**
     * Returns the usable groups in tier order, or null when auto tiers do not act for [guid].
     *
     * @param unchanged Whether the stored profile is still the one that the core runs.
     */
    fun groupsFor(settings: AutoTierSettings, guid: String, unchanged: (ProfileItem) -> Boolean): List<TierGroup>? {
        if (MmkvManager.getSelectServer() != guid) return null
        val config = eligible(guid)?.takeIf(unchanged) ?: return null
        val own = config.subscriptionId.ifBlank { AppConfig.DEFAULT_SUBSCRIPTION_ID }
        return groupsForReplacement(settings, own, guid)?.takeIf { all ->
            all.any { it.id == own && guid in it.profiles }
        }
    }

    /** A refresh may have removed the active row, but must never opt its group into Auto. */
    fun groupsForReplacement(settings: AutoTierSettings, own: String, guid: String, rejected: String? = null): List<TierGroup>? {
        if (own !in settings.groupIds) return null
        val currentIds = MmkvManager.decodeSubsList().toSet()
        val groups = settings.groupIds.filter { it in currentIds }.mapNotNull { id ->
            val sub = MmkvManager.decodeSubscription(id) ?: return@mapNotNull null
            if (!AutoTierPolicy.isEligibleGroup(sub.prevProfile, sub.nextProfile)) return@mapNotNull null
            TierGroup(id, MmkvManager.decodeServerList(id).filterNot { it == rejected })
        }
        if (groups.none { group -> group.profiles.any { it != guid } }) return null
        return groups.takeIf { all -> all.any { it.id == own } }
    }

    /** Lets the UI process compare the running profile with the stored one without receiving its contents. */
    fun fingerprint(config: ProfileItem): String =
        MessageDigest.getInstance("SHA-256").digest(JsonUtil.toJson(config).toByteArray())
            .joinToString("") { "%02x".format(it) }
}
