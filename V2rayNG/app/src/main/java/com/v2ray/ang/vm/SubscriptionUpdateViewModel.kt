package com.v2ray.ang.vm

import android.app.Application
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.dto.SubscriptionUpdateMessage
import com.v2ray.ang.dto.SubscriptionUpdateResult
import com.v2ray.ang.dto.entities.SubscriptionCache
import com.v2ray.ang.handler.AngConfigManager
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.SettingsChangeManager
import com.v2ray.ang.helper.MessageHelper
import com.v2ray.ang.helper.NotificationHelper
import com.v2ray.ang.service.FILTERED_EMPTY_NOTIFICATION_ID
import com.v2ray.ang.service.filteredEmptyNotificationTag
import com.v2ray.ang.util.LogUtil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal fun BaseViewModel.showBatchImportResult(result: AngConfigManager.BatchImport) {
    val update = result.update
    when {
        update.failureCount > 0 -> toastError(
            getString(
                R.string.title_update_subscription_result, update.configCount,
                update.successCount, update.failureCount, update.skipCount,
            )
        )
        result.profiles > 0 -> toast(getString(R.string.title_import_config_count, result.profiles))
        !result.saved -> toastError(R.string.toast_failure)
    }
}

internal fun formatSubscriptionUpdateMessage(
    result: SubscriptionUpdateResult,
    noSubscriptionsText: () -> String,
    updatedConfigsText: (count: Int) -> String,
    summaryText: (configCount: Int, successCount: Int, failureCount: Int, skipCount: Int) -> String,
    filteredEmptyText: () -> String,
    filteredEmptyForGroupsText: (groups: String) -> String,
): String {
    val totalSubscriptions =
        result.successCount + result.failureCount + result.skipCount + result.filteredEmptyCount
    if (totalSubscriptions == 0) {
        return noSubscriptionsText()
    }

    val filteredNotice = if (result.filteredEmptyCount > 0) {
        val groupNames = result.filteredEmptyGroups.filter { it.isNotBlank() }
        if (groupNames.isNotEmpty()) {
            filteredEmptyForGroupsText(groupNames.joinToString(", "))
        } else {
            filteredEmptyText()
        }
    } else {
        null
    }

    return when {
        result.successCount > 0 &&
            result.failureCount == 0 &&
            result.skipCount == 0 &&
            result.filteredEmptyCount == 0 ->
            updatedConfigsText(result.configCount)

        result.filteredEmptyCount > 0 &&
            result.successCount == 0 &&
            result.failureCount == 0 &&
            result.skipCount == 0 ->
            filteredNotice!!

        else -> {
            val base = summaryText(
                result.configCount,
                result.successCount,
                result.failureCount,
                result.skipCount,
            )
            if (filteredNotice != null) "$base\n$filteredNotice" else base
        }
    }
}

internal fun runManualSubscriptionUpdate(
    subId: String?,
    decodeSubscriptions: () -> List<SubscriptionCache>,
    updateSubscription: (SubscriptionCache) -> SubscriptionUpdateResult,
    onGroupUpdateSucceeded: (subId: String, notificationTag: String) -> Unit,
): SubscriptionUpdateResult {
    val targets = if (subId != null) {
        listOfNotNull(decodeSubscriptions().find { it.guid == subId })
    } else {
        decodeSubscriptions()
    }
    return targets.fold(SubscriptionUpdateResult()) { acc, subCache ->
        val groupResult = updateSubscription(subCache)
        if (groupResult.successCount > 0 && groupResult.configCount > 0) {
            onGroupUpdateSucceeded(subCache.guid, filteredEmptyNotificationTag(subCache.guid))
        }
        acc + groupResult
    }
}

class SubscriptionUpdateViewModel(application: Application) : BaseViewModel(application) {

    fun getUpdatableSubscriptions(): List<SubscriptionCache> {
        return MmkvManager.decodeSubscriptions()
            .filter { it.subscription.enabled && it.subscription.url.isNotEmpty() }
    }

    fun updateSubscriptionsOnly(
        subId: String? = null,
        onLoadingStateChanged: ((Boolean) -> Unit)? = null,
        onUpdated: (() -> Unit)? = null
    ) {
        launchLoading {
            onLoadingStateChanged?.invoke(true)
            try {
                val result = withContext(Dispatchers.IO) {
                    runManualSubscriptionUpdate(
                        subId = subId,
                        decodeSubscriptions = MmkvManager::decodeSubscriptions,
                        updateSubscription = AngConfigManager::updateConfigViaSub,
                        onGroupUpdateSucceeded = { groupId, tag ->
                            runCatching {
                                NotificationHelper.cancel(
                                    context = app,
                                    tag = tag,
                                    notificationId = FILTERED_EMPTY_NOTIFICATION_ID,
                                )
                            }.onFailure { error ->
                                LogUtil.w(
                                    AppConfig.TAG,
                                    "Subscription update: failed to clear notification (group=$groupId)",
                                    error,
                                )
                            }
                        },
                    )
                }

                toast(
                    formatSubscriptionUpdateMessage(
                        result = result,
                        noSubscriptionsText = { getString(R.string.title_update_subscription_no_subscription) },
                        updatedConfigsText = { count ->
                            getQuantityString(R.plurals.title_update_config_count, count, count)
                        },
                        summaryText = { configCount, successCount, failureCount, skipCount ->
                            getString(
                                R.string.title_update_subscription_result,
                                configCount,
                                successCount,
                                failureCount,
                                skipCount,
                            )
                        },
                        filteredEmptyText = { getString(R.string.title_update_subscription_filtered_empty) },
                        filteredEmptyForGroupsText = { groups ->
                            getString(R.string.title_update_subscription_filtered_empty_group, groups)
                        },
                    )
                )
                if (result.configCount > 0) {
                    SettingsChangeManager.makeSetupGroupTab()
                }
                onUpdated?.invoke()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                LogUtil.e(AppConfig.TAG, "Subscription update failed", e)
                toastError(R.string.toast_failure)
            } finally {
                onLoadingStateChanged?.invoke(false)
            }
        }
    }

    fun updateSubscriptionsMore(
        subIds: List<String>? = null,
        onUpdated: (() -> Unit)? = null
    ) {
        if (subIds.isNullOrEmpty()) {
            onUpdated?.invoke()
            return
        }

        SettingsChangeManager.makeSetupGroupTab()
        MessageHelper.sendMsg2SubscriptionService(
            app,
            SubscriptionUpdateMessage(AppConfig.MSG_SUB_UPDATE_START, false, subIds)
        )

        toast(R.string.subscription_updater_job_tips)
        onUpdated?.invoke()
    }
}
