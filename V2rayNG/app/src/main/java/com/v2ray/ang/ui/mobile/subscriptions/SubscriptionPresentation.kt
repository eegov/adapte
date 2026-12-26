package com.v2ray.ang.ui.mobile.subscriptions

import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.entities.SubscriptionCache
import com.v2ray.ang.dto.entities.SubscriptionItem
import com.v2ray.ang.dto.entities.SubscriptionUsageInfo
import com.v2ray.ang.extension.moveItem
import com.v2ray.ang.extension.toTrafficString
import com.v2ray.ang.handler.AutoTierSettings
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.service.AutoTierPolicy
import com.v2ray.ang.util.JsonUtil
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.ceil

private const val MILLIS_PER_DAY = 86_400_000L
private const val SOON_THRESHOLD_DAYS = 3

/** Localized string templates for pure JVM formatting of subscription metadata. */
internal data class SubscriptionFormatStrings(
    val trafficOf: (used: String, total: String) -> String,
    val trafficUnlimited: (used: String) -> String,
    val expiryUntil: (date: String) -> String,
    val expiryDaysLeft: (days: Int) -> String,
    val expiryExpired: String,
    val manualGroupSubtitle: String,
    val updateDisabledSubtitle: String,
    val updatedTodayAt: (time: String) -> String,
    val updatedYesterdayAt: (time: String) -> String,
    val updatedAllTodayAt: (time: String) -> String,
    val updatedAllYesterdayAt: (time: String) -> String,
    val updatedAllOn: (dateTime: String) -> String,
)

/** Formatted subscription account info for both the server-list card and the info bottom sheet. */
internal data class FormattedSubscriptionInfo(
    val trafficText: String?,
    val progress: Float?,
    val expiryText: String?,
    val expirySoon: Boolean,
    val announcement: String?,
    val supportUrl: String?,
    val webPageUrl: String?,
) {
    /** Summary line for subscription rows and the subscription page note. */
    val summaryLine: String?
        get() = listOfNotNull(trafficText, expiryText).joinToString(", ").ifEmpty { null }

    /** True when the card on the server list has anything worth showing. */
    val hasCardContent: Boolean
        get() = trafficText != null || expiryText != null || announcement != null ||
            supportUrl != null || webPageUrl != null

    /** True when the "From provider" section on the subscription page has any row. */
    val hasProviderSection: Boolean
        get() = announcement != null || supportUrl != null || webPageUrl != null
}

internal fun formatSubscriptionInfo(
    usageInfo: SubscriptionUsageInfo?,
    nowMillis: Long,
    locale: Locale,
    strings: SubscriptionFormatStrings,
): FormattedSubscriptionInfo? {
    if (usageInfo == null) return null
    val hasTrafficValues = usageInfo.showTraffic && (usageInfo.used > 0L || usageInfo.total > 0L)
    val trafficText = if (hasTrafficValues) {
        val usedStr = usageInfo.used.toTrafficString()
        if (usageInfo.total > 0L) {
            strings.trafficOf(usedStr, usageInfo.total.toTrafficString())
        } else {
            strings.trafficUnlimited(usedStr)
        }
    } else null

    val progress = if (usageInfo.showTraffic && usageInfo.total > 0L) {
        (usageInfo.used.toDouble() / usageInfo.total.toDouble()).toFloat().coerceIn(0f, 1f)
    } else null

    val (expiryText, expirySoon) = formatExpiry(usageInfo.expire, nowMillis, locale, strings)
    val announcement = usageInfo.announce?.trim()?.takeIf { it.isNotEmpty() }
    val supportUrl = usageInfo.supportUrl?.trim()?.takeIf { it.isNotEmpty() }
    val webPageUrl = usageInfo.webPageUrl?.trim()?.takeIf { it.isNotEmpty() }

    val formatted = FormattedSubscriptionInfo(
        trafficText = trafficText,
        progress = progress,
        expiryText = expiryText,
        expirySoon = expirySoon,
        announcement = announcement,
        supportUrl = supportUrl,
        webPageUrl = webPageUrl,
    )
    return formatted.takeIf { it.hasCardContent }
}

internal fun formatExpiry(
    expireEpochSeconds: Long,
    nowMillis: Long,
    locale: Locale,
    strings: SubscriptionFormatStrings,
): Pair<String?, Boolean> {
    if (expireEpochSeconds <= 0L) return null to false
    val expireMillis = expireEpochSeconds * 1000L
    val remaining = expireMillis - nowMillis
    if (remaining <= 0L) return strings.expiryExpired to true
    if (remaining <= SOON_THRESHOLD_DAYS * MILLIS_PER_DAY) {
        val days = ceil(remaining.toDouble() / MILLIS_PER_DAY).toInt().coerceIn(1, SOON_THRESHOLD_DAYS)
        return strings.expiryDaysLeft(days) to true
    }
    val nowCal = Calendar.getInstance(locale).apply { timeInMillis = nowMillis }
    val expCal = Calendar.getInstance(locale).apply { timeInMillis = expireMillis }
    val pattern = if (nowCal.get(Calendar.YEAR) == expCal.get(Calendar.YEAR)) "d MMMM" else "d MMMM yyyy"
    val dateStr = SimpleDateFormat(pattern, locale).format(Date(expireMillis))
    return strings.expiryUntil(dateStr) to false
}

/** Subtitle shown under each subscription in the subscriptions list. */
internal fun formatSubscriptionListSubtitle(
    sub: SubscriptionItem,
    nowMillis: Long,
    locale: Locale,
    strings: SubscriptionFormatStrings,
): String? {
    if (sub.url.isBlank()) return strings.manualGroupSubtitle
    val summary = formatSubscriptionInfo(sub.usageInfo, nowMillis, locale, strings)?.summaryLine
    val parts = buildList {
        if (summary != null) add(summary)
        if (!sub.enabled) add(strings.updateDisabledSubtitle)
    }
    return parts.joinToString(" · ").ifEmpty { null }
}

/** Formats a single subscription's lastUpdated timestamp ("Сегодня в 18:20", etc.). */
internal fun formatSingleLastUpdated(
    lastUpdatedMillis: Long,
    nowMillis: Long,
    locale: Locale,
    strings: SubscriptionFormatStrings,
): String? {
    if (lastUpdatedMillis <= 0L) return null
    val timeStr = SimpleDateFormat("HH:mm", locale).format(Date(lastUpdatedMillis))
    return when (dayDiff(lastUpdatedMillis, nowMillis, locale)) {
        0 -> strings.updatedTodayAt(timeStr)
        1 -> strings.updatedYesterdayAt(timeStr)
        else -> {
            val nowCal = Calendar.getInstance(locale).apply { timeInMillis = nowMillis }
            val tsCal = Calendar.getInstance(locale).apply { timeInMillis = lastUpdatedMillis }
            val pattern = if (nowCal.get(Calendar.YEAR) == tsCal.get(Calendar.YEAR)) "d MMMM, HH:mm" else "d MMMM yyyy, HH:mm"
            SimpleDateFormat(pattern, locale).format(Date(lastUpdatedMillis))
        }
    }
}

/** Formats the newest lastUpdated timestamp across all URL subscriptions for "Update all". */
internal fun formatLatestLastUpdated(
    subscriptions: List<SubscriptionCache>,
    nowMillis: Long,
    locale: Locale,
    strings: SubscriptionFormatStrings,
): String? {
    val latest = subscriptions
        .asSequence()
        .filter { it.subscription.url.isNotBlank() && it.subscription.lastUpdated > 0L }
        .maxOfOrNull { it.subscription.lastUpdated }
        ?: return null
    val timeStr = SimpleDateFormat("HH:mm", locale).format(Date(latest))
    return when (dayDiff(latest, nowMillis, locale)) {
        0 -> strings.updatedAllTodayAt(timeStr)
        1 -> strings.updatedAllYesterdayAt(timeStr)
        else -> {
            val nowCal = Calendar.getInstance(locale).apply { timeInMillis = nowMillis }
            val tsCal = Calendar.getInstance(locale).apply { timeInMillis = latest }
            val pattern = if (nowCal.get(Calendar.YEAR) == tsCal.get(Calendar.YEAR)) "d MMMM, HH:mm" else "d MMMM yyyy, HH:mm"
            strings.updatedAllOn(SimpleDateFormat(pattern, locale).format(Date(latest)))
        }
    }
}

private fun dayDiff(tsMillis: Long, nowMillis: Long, locale: Locale): Int {
    val nowCal = Calendar.getInstance(locale).apply { timeInMillis = nowMillis }
    val tsCal = Calendar.getInstance(locale).apply { timeInMillis = tsMillis }
    if (nowCal.get(Calendar.YEAR) == tsCal.get(Calendar.YEAR)) {
        return nowCal.get(Calendar.DAY_OF_YEAR) - tsCal.get(Calendar.DAY_OF_YEAR)
    }
    // Check yesterday across a year boundary.
    val yesterday = (nowCal.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, -1) }
    if (yesterday.get(Calendar.YEAR) == tsCal.get(Calendar.YEAR) &&
        yesterday.get(Calendar.DAY_OF_YEAR) == tsCal.get(Calendar.DAY_OF_YEAR)
    ) {
        return 1
    }
    return 2
}

/** Stable key identifying an announcement read state per group without storing raw text. */
internal fun announcementReadKey(groupId: String, announcement: String): String =
    "$groupId:${announcement.hashCode()}"

/**
 * Proposes default groups when enabling Auto failover from the intro sheet or master switch.
 * Prefers eligible URL subscriptions in list order; falls back to eligible manual groups if none.
 */
internal fun proposeAutoTierGroups(subscriptions: List<SubscriptionCache>): List<String> {
    val eligible = subscriptions.filter {
        AutoTierPolicy.isEligibleGroup(it.subscription.prevProfile, it.subscription.nextProfile)
    }
    val urlEligible = eligible.filter { it.subscription.url.isNotBlank() }
    return (if (urlEligible.isNotEmpty()) urlEligible else eligible).map { it.guid }
}

/** One row in the "Subscription order" section of the Auto failover screen. */
internal data class AutoTierGroupRow(
    val guid: String,
    val name: String,
    val selected: Boolean,
    val eligible: Boolean,
    val isPrimary: Boolean,
    val canMoveUp: Boolean,
    val canMoveDown: Boolean,
)

/**
 * Builds the displayed order of groups for the Auto failover screen:
 * selected eligible groups first in priority order, followed by the remaining groups in list order.
 */
internal fun buildAutoTierGroupRows(
    subscriptions: List<SubscriptionCache>,
    selectedGroupIds: List<String>,
): List<AutoTierGroupRow> {
    val byId = subscriptions.associateBy { it.guid }
    val selected = selectedGroupIds.filter { id ->
        val sub = byId[id]?.subscription ?: return@filter false
        AutoTierPolicy.isEligibleGroup(sub.prevProfile, sub.nextProfile)
    }
    val selectedSet = selected.toSet()
    val rows = ArrayList<AutoTierGroupRow>(subscriptions.size)
    selected.forEachIndexed { index, id ->
        val sub = byId.getValue(id).subscription
        rows += AutoTierGroupRow(
            guid = id,
            name = sub.remarks,
            selected = true,
            eligible = true,
            isPrimary = index == 0,
            canMoveUp = index > 0,
            canMoveDown = index < selected.lastIndex,
        )
    }
    subscriptions.forEach { cache ->
        if (cache.guid !in selectedSet) {
            val eligible = AutoTierPolicy.isEligibleGroup(cache.subscription.prevProfile, cache.subscription.nextProfile)
            rows += AutoTierGroupRow(
                guid = cache.guid,
                name = cache.subscription.remarks,
                selected = false,
                eligible = eligible,
                isPrimary = false,
                canMoveUp = false,
                canMoveDown = false,
            )
        }
    }
    return rows
}

/** Moves [guid] by [delta] (-1 for up, +1 for down) inside [selectedGroupIds]. */
internal fun moveSelectedGroup(selectedGroupIds: List<String>, guid: String, delta: Int): List<String>? {
    val from = selectedGroupIds.indexOf(guid)
    if (from < 0) return null
    val to = from + delta
    if (to !in selectedGroupIds.indices) return null
    return selectedGroupIds.toMutableList().apply {
        val item = removeAt(from)
        add(to, item)
    }
}

/**
 * Reorders [fromId] to [toId]'s position inside a fresh subscription ID list from storage.
 * Keeps any newly imported IDs that were not yet present in an older UI snapshot.
 */
internal fun reorderSubscriptionIds(storedIds: List<String>, fromId: String, toId: String): List<String>? {
    val fromIndex = storedIds.indexOf(fromId)
    val toIndex = storedIds.indexOf(toId)
    if (fromIndex < 0 || toIndex < 0 || fromIndex == toIndex) return null
    return storedIds.toMutableList().apply { moveItem(fromIndex, toIndex) }
}

/**
 * Persists the last non-empty Auto failover group order in a dedicated setting key so turning
 * Auto off and leaving the screen remembers both priority order and excluded groups without
 * altering [AutoTierSettings] or its persisted JSON schema.
 */
internal object AutoTierRememberedGroups {
    fun load(): List<String> {
        val raw = MmkvManager.decodeSettingsString(AppConfig.PREF_AUTO_TIER_LAST_GROUPS) ?: return emptyList()
        return runCatching { JsonUtil.fromJson(raw, Array<String>::class.java)?.toList().orEmpty() }
            .getOrDefault(emptyList())
            .filter { it.isNotBlank() }
            .distinct()
    }

    fun save(groupIds: List<String>) {
        val cleaned = groupIds.filter { it.isNotBlank() }.distinct()
        if (cleaned.isEmpty()) return
        MmkvManager.encodeSettings(AppConfig.PREF_AUTO_TIER_LAST_GROUPS, JsonUtil.toJson(cleaned))
    }

    /**
     * Resolves which groups to enable when turning Auto on (master switch or main-screen intro):
     * restores remembered eligible groups in their saved order, falling back to default proposal.
     */
    fun resolveGroupsToEnable(
        subscriptions: List<SubscriptionCache>,
        rememberedIds: List<String> = load(),
    ): List<String> {
        val eligibleById = subscriptions
            .filter { AutoTierPolicy.isEligibleGroup(it.subscription.prevProfile, it.subscription.nextProfile) }
            .associateBy { it.guid }
        val restored = rememberedIds.filter { it in eligibleById }
        return restored.ifEmpty { proposeAutoTierGroups(subscriptions) }
    }
}

/** Atomic user intents on the Auto failover screen, applied to fresh storage state under lock. */
internal sealed interface AutoTierAction {
    data class SetEnabled(val enabled: Boolean) : AutoTierAction
    data class SetGroupSelected(val groupId: String, val selected: Boolean) : AutoTierAction
    data class MoveGroup(val groupId: String, val delta: Int) : AutoTierAction
    data class SetField(val field: AutoTierSettings.Field, val value: Int) : AutoTierAction
    data object ResetFields : AutoTierAction
}

internal sealed interface AutoTierActionOutcome {
    data object NoChange : AutoTierActionOutcome
    data object NoEligibleGroups : AutoTierActionOutcome
    data class Update(
        val settings: AutoTierSettings,
        val unpauseIfEnabling: Boolean = false,
        val rememberedGroups: List<String>? = null,
    ) : AutoTierActionOutcome
}

internal fun AutoTierSettings.withField(field: AutoTierSettings.Field, value: Int): AutoTierSettings = when (field) {
    AutoTierSettings.Field.INTERVAL -> copy(intervalSeconds = value)
    AutoTierSettings.Field.RETRY -> copy(retrySeconds = value)
    AutoTierSettings.Field.TIMEOUT -> copy(timeoutSeconds = value)
    AutoTierSettings.Field.RECOVERY -> copy(recoverySeconds = value)
    AutoTierSettings.Field.DOWNLOAD -> copy(downloadSeconds = value)
    AutoTierSettings.Field.SPEED -> copy(minKibPerSecond = value)
}

/**
 * Applies [action] to a freshly loaded [current] [AutoTierSettings] and [subscriptions] list so
 * rapid consecutive taps compose sequentially instead of overwriting each other with stale state.
 */
internal fun computeAutoTierAction(
    action: AutoTierAction,
    current: AutoTierSettings,
    subscriptions: List<SubscriptionCache>,
    rememberedIds: List<String>,
): AutoTierActionOutcome {
    val eligibleIds = subscriptions
        .filter { AutoTierPolicy.isEligibleGroup(it.subscription.prevProfile, it.subscription.nextProfile) }
        .mapTo(HashSet()) { it.guid }
    val currentSelected = current.groupIds.filter { it in eligibleIds }.distinct()

    return when (action) {
        is AutoTierAction.SetEnabled -> {
            if (action.enabled) {
                if (currentSelected.isNotEmpty()) return AutoTierActionOutcome.NoChange
                val nextIds = AutoTierRememberedGroups.resolveGroupsToEnable(subscriptions, rememberedIds)
                if (nextIds.isEmpty()) {
                    AutoTierActionOutcome.NoEligibleGroups
                } else {
                    AutoTierActionOutcome.Update(
                        settings = current.copy(groupIds = nextIds),
                        unpauseIfEnabling = true,
                        rememberedGroups = nextIds,
                    )
                }
            } else {
                if (currentSelected.isEmpty()) return AutoTierActionOutcome.NoChange
                AutoTierActionOutcome.Update(
                    settings = current.copy(groupIds = emptyList()),
                    rememberedGroups = currentSelected,
                )
            }
        }

        is AutoTierAction.SetGroupSelected -> {
            if (action.selected) {
                if (action.groupId !in eligibleIds || action.groupId in currentSelected) {
                    return AutoTierActionOutcome.NoChange
                }
                val nextIds = currentSelected + action.groupId
                AutoTierActionOutcome.Update(
                    settings = current.copy(groupIds = nextIds),
                    rememberedGroups = nextIds,
                )
            } else {
                if (action.groupId !in currentSelected) return AutoTierActionOutcome.NoChange
                val nextIds = currentSelected - action.groupId
                AutoTierActionOutcome.Update(
                    settings = current.copy(groupIds = nextIds),
                    // Keep the last active order if removing this group turns Auto off.
                    rememberedGroups = nextIds.ifEmpty { currentSelected },
                )
            }
        }

        is AutoTierAction.MoveGroup -> {
            val reordered = moveSelectedGroup(currentSelected, action.groupId, action.delta)
                ?: return AutoTierActionOutcome.NoChange
            AutoTierActionOutcome.Update(
                settings = current.copy(groupIds = reordered),
                rememberedGroups = reordered,
            )
        }

        is AutoTierAction.SetField -> {
            if (action.value !in action.field.range) return AutoTierActionOutcome.NoChange
            val updated = current.withField(action.field, action.value).copy(groupIds = currentSelected)
            if (updated == current) return AutoTierActionOutcome.NoChange
            AutoTierActionOutcome.Update(settings = updated)
        }

        AutoTierAction.ResetFields -> {
            val defaults = AutoTierSettings().copy(groupIds = currentSelected)
            AutoTierActionOutcome.Update(settings = defaults)
        }
    }
}

/** Capitalizes the first character for standalone display in the info sheet ("до 14 марта" -> "До 14 марта"). */
internal fun String.capitalizeFirst(locale: Locale): String =
    replaceFirstChar { if (it.isLowerCase()) it.titlecase(locale) else it.toString() }
