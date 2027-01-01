package com.v2ray.ang.service

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.core.CoreNativeManager
import com.v2ray.ang.dto.RealPingEvent
import com.v2ray.ang.dto.SubscriptionUpdateMessage
import com.v2ray.ang.dto.SubscriptionUpdateResult
import com.v2ray.ang.dto.entities.SubscriptionCache
import com.v2ray.ang.dto.entities.SubscriptionItem
import com.v2ray.ang.enums.NotificationChannelType
import com.v2ray.ang.extension.serializable
import com.v2ray.ang.handler.AngConfigManager
import com.v2ray.ang.handler.AppLocaleManager
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.helper.MessageHelper
import com.v2ray.ang.helper.NotificationHelper
import com.v2ray.ang.util.LogUtil
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

internal const val FILTERED_EMPTY_NOTIFICATION_ID = 14

internal fun filteredEmptyNotificationTag(subId: String): String =
    "subscription_filtered_empty:$subId"

private val QUERY_PARAM_REGEX = Regex("""\?\S+=""")
private val IPV6_LITERAL_REGEX = Regex("""(?i)\[[0-9a-f:]*:[0-9a-f:]*:[0-9a-f:]*]""")
private val HOST_WITH_PATH_OR_QUERY_REGEX = Regex(
    """(?i)(?:^|[^\p{L}\p{N}._-])(?:(?:[\p{L}\p{N}-]+\.)+(?:[\p{L}]{2,63}|xn--[a-z0-9-]{2,59})|(?:\d{1,3}\.){3}\d{1,3}|localhost)\.?(?::\d{1,5})?(?:/\S*|\?\S+)"""
)

internal fun containsNotificationUnsafeUrl(text: String): Boolean {
    if (text.isBlank()) return false
    if (text.contains("://")) return true
    if (text.contains("www.", ignoreCase = true)) return true
    if (QUERY_PARAM_REGEX.containsMatchIn(text)) return true
    if (IPV6_LITERAL_REGEX.containsMatchIn(text)) return true
    return HOST_WITH_PATH_OR_QUERY_REGEX.containsMatchIn(text)
}

internal fun safeNotificationGroupName(groupName: String): String? {
    val name = groupName.trim()
    return name.takeIf { it.isNotEmpty() && !containsNotificationUnsafeUrl(it) }
}

internal fun formatFilteredEmptyNotificationMessage(
    groupName: String,
    filteredEmptyText: () -> String,
    filteredEmptyForGroupText: (String) -> String,
): String {
    val safeName = safeNotificationGroupName(groupName)
    return if (safeName != null) {
        filteredEmptyForGroupText(safeName)
    } else {
        filteredEmptyText()
    }
}

internal fun formatUpdatingNotificationContent(
    groupName: String,
    updatingWithNameText: (String) -> String,
    neutralUpdatingText: () -> String,
): String {
    val safeName = safeNotificationGroupName(groupName)
    return if (safeName != null) {
        updatingWithNameText(safeName)
    } else {
        neutralUpdatingText()
    }
}

internal fun formatStageNotificationContent(
    groupName: String,
    neutralText: () -> String,
): String = safeNotificationGroupName(groupName) ?: neutralText()

internal fun formatTestingProgressNotificationContent(
    progressText: String,
    groupName: String,
    progressWithNameText: (progress: String, name: String) -> String,
): String {
    val safeName = safeNotificationGroupName(groupName)
    return if (safeName != null) {
        progressWithNameText(progressText, safeName)
    } else {
        progressText
    }
}

internal class SubscriptionTest(val guid: String, val subscription: SubscriptionItem, val revision: Long)

internal suspend fun runSubscriptionUpdateBatch(
    subIds: List<String>,
    forcedUpdate: Boolean,
    decodeSubscription: (String) -> SubscriptionItem?,
    shouldUpdate: () -> Boolean,
    shouldAutoTest: () -> Boolean,
    shouldAutoRemoveInvalid: () -> Boolean,
    shouldAutoSort: () -> Boolean,
    onUpdating: (SubscriptionCache) -> Unit = {},
    updateSubscription: (SubscriptionCache) -> SubscriptionUpdateResult,
    onFilteredEmpty: (SubscriptionCache, String, String) -> Unit,
    onUpdateSucceeded: (SubscriptionCache, String) -> Unit = { _, _ -> },
    testServers: suspend (SubscriptionTest) -> Unit,
    removeInvalidServers: (SubscriptionTest) -> Unit,
    sortServers: (SubscriptionTest) -> Unit,
    onFinished: (SubscriptionCache) -> Unit = {},
    onUpdateFailed: (String) -> Unit = {},
) {
    for (subId in subIds) {
        val subItem = decodeSubscription(subId) ?: continue
        if (!subItem.enabled || subItem.url.isEmpty()) {
            continue
        }

        val sub = SubscriptionCache(subId, subItem)
        onUpdating(sub)

        if (forcedUpdate || shouldUpdate()) {
            val notificationTag = filteredEmptyNotificationTag(subId)
            val result = updateSubscription(sub)
            when {
                result.filteredEmptyCount > 0 -> {
                    val groupLabel = result.filteredEmptyGroups.firstOrNull { it.isNotBlank() }
                        ?: subItem.remarks
                    onFilteredEmpty(sub, notificationTag, groupLabel)
                    onFinished(sub)
                    continue
                }

                result.successCount > 0 && result.configCount > 0 -> {
                    onUpdateSucceeded(sub, notificationTag)
                }

                else -> {
                    // Failed, skipped, or empty non-filter update must not trigger test/remove/sort on old profiles.
                    if (result.failureCount > 0) onUpdateFailed(notificationTag)
                    onFinished(sub)
                    continue
                }
            }
        }

        if (shouldAutoTest()) {
            val test = SubscriptionTest(sub.guid, sub.subscription, MmkvManager.testRevision())
            testServers(test)

            if (shouldAutoRemoveInvalid()) {
                removeInvalidServers(test)
            }
            if (shouldAutoSort()) {
                sortServers(test)
            }
        }

        onFinished(sub)
    }
}

class SubscriptionUpdateService : Service() {

    override fun attachBaseContext(newBase: Context?) {
        super.attachBaseContext(newBase?.let(AppLocaleManager::localizedContext))
    }

    private val serviceJob = Job()
    private val serviceScope = CoroutineScope(Dispatchers.IO + serviceJob)

    private val runningTasks = AtomicInteger(0)

    // manage active batch workers so each batch is independent and cancellable
    private val activeWorkers = Collections.synchronizedList(mutableListOf<RealPingWorkerService>())

    private val updateSemaphore = Semaphore(2)

    override fun onCreate() {
        super.onCreate()
        CoreNativeManager.initCoreEnv(this)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        LogUtil.i(AppConfig.TAG, "SubscriptionUpdateService is being destroyed")
        val snapshot = ArrayList(activeWorkers)
        snapshot.forEach { it.cancel() }
        activeWorkers.clear()
        serviceJob.cancel()
        NotificationHelper.stopForeground(this)
        NotificationHelper.cancel(NotificationChannelType.SUBSCRIPTION_UPDATE, this)
        super.onDestroy()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        NotificationHelper.startForeground(
            this,
            NotificationChannelType.SUBSCRIPTION_UPDATE,
            getString(R.string.title_pref_auto_update_subscription),
            getString(R.string.app_name)
        )
        val message = intent?.serializable<SubscriptionUpdateMessage>("content")
        if (message == null) {
            stopSelf(startId)
            return START_NOT_STICKY
        }

        when (message.key) {
            AppConfig.MSG_SUB_UPDATE_START -> handleUpdateStart(message)
            AppConfig.MSG_SUB_UPDATE_CANCEL -> {
                NotificationHelper.stopForeground(this)
                stopSelf(startId)
            }

            else -> {
                NotificationHelper.stopForeground(this)
                stopSelf(startId)
            }
        }
        return START_NOT_STICKY
    }

    private fun handleUpdateStart(message: SubscriptionUpdateMessage) {
        LogUtil.i(AppConfig.TAG, "SubscriptionUpdateService starting update task for ${message.subIds.size} subscriptions")

        runningTasks.incrementAndGet()
        serviceScope.launch {
            updateSemaphore.withPermit {
                try {
                    runSubscriptionUpdateBatch(
                        subIds = message.subIds,
                        forcedUpdate = message.forcedUpdate,
                        decodeSubscription = MmkvManager::decodeSubscription,
                        shouldUpdate = { MmkvManager.decodeSettingsBool(AppConfig.PREF_UPDATE_SUBSCRIPTION, false) },
                        shouldAutoTest = { MmkvManager.decodeSettingsBool(AppConfig.PREF_AUTO_TEST_AFTER_UPDATE_SUBSCRIPTION, false) },
                        shouldAutoRemoveInvalid = { MmkvManager.decodeSettingsBool(AppConfig.PREF_AUTO_REMOVE_INVALID_AFTER_TEST, false) },
                        shouldAutoSort = { MmkvManager.decodeSettingsBool(AppConfig.PREF_AUTO_SORT_AFTER_TEST, false) },
                        onUpdating = { sub ->
                            LogUtil.i(AppConfig.TAG, "SubscriptionUpdateService: Updating ${sub.guid}")
                            showNotification(
                                context = this@SubscriptionUpdateService,
                                titleResId = R.string.title_pref_auto_update_subscription,
                                content = formatUpdatingNotificationContent(
                                    groupName = sub.subscription.remarks,
                                    updatingWithNameText = { name ->
                                        getString(R.string.subscription_update_updating, name)
                                    },
                                    neutralUpdatingText = {
                                        getString(R.string.title_sub_update)
                                    },
                                )
                            )
                        },
                        updateSubscription = AngConfigManager::updateConfigViaSub,
                        onFilteredEmpty = { sub, tag, groupLabel ->
                            LogUtil.i(AppConfig.TAG, "SubscriptionUpdateService: filtered empty for ${sub.guid}, skipping test/remove/sort")
                            val content = formatFilteredEmptyNotificationMessage(
                                groupName = groupLabel,
                                filteredEmptyText = { getString(R.string.title_update_subscription_filtered_empty) },
                                filteredEmptyForGroupText = { name ->
                                    getString(R.string.title_update_subscription_filtered_empty_group, name)
                                },
                            )
                            showUpdateNotice(this@SubscriptionUpdateService, tag, content)
                        },
                        onUpdateFailed = { tag ->
                            val content = getString(R.string.title_update_subscription_result, 0, 0, 1, 0)
                            showUpdateNotice(this@SubscriptionUpdateService, tag, content)
                        },
                        onUpdateSucceeded = { _, tag ->
                            NotificationHelper.cancel(
                                context = this@SubscriptionUpdateService,
                                tag = tag,
                                notificationId = FILTERED_EMPTY_NOTIFICATION_ID,
                            )
                        },
                        testServers = ::testSubscriptionServers,
                        removeInvalidServers = { sub ->
                            LogUtil.i(AppConfig.TAG, "SubscriptionUpdateService: removing invalid servers for ${sub.guid}")
                            showNotification(
                                context = this@SubscriptionUpdateService,
                                titleResId = R.string.title_del_invalid_config,
                                content = formatStageNotificationContent(sub.subscription.remarks) {
                                    getString(R.string.app_name)
                                }
                            )
                            AngConfigManager.removeInvalidServer(sub.guid, sub.revision)
                        },
                        sortServers = { sub ->
                            LogUtil.i(AppConfig.TAG, "SubscriptionUpdateService: sorting servers for ${sub.guid}")
                            showNotification(
                                context = this@SubscriptionUpdateService,
                                titleResId = R.string.title_sort_by_test_results,
                                content = formatStageNotificationContent(sub.subscription.remarks) {
                                    getString(R.string.app_name)
                                }
                            )
                            AngConfigManager.sortByTestResultsForSub(sub.guid, sub.revision)
                        },
                        onFinished = { sub ->
                            LogUtil.i(AppConfig.TAG, "SubscriptionUpdateService: Finished ${sub.guid}")
                        },
                    )
                } catch (e: Exception) {
                    LogUtil.e(AppConfig.TAG, "SubscriptionUpdateService update failed", e)
                } finally {
                    if (runningTasks.decrementAndGet() == 0 && activeWorkers.isEmpty()) {
                        MessageHelper.sendMsg2UI(this@SubscriptionUpdateService, AppConfig.MSG_SUB_UPDATE_FINISH, "")
                        NotificationHelper.stopForeground(this@SubscriptionUpdateService)
                        stopSelf()
                    }
                }
            }
        }
    }

    private suspend fun testSubscriptionServers(sub: SubscriptionTest) {
        val subId = sub.guid
        LogUtil.i(AppConfig.TAG, "SubscriptionUpdateService: starting test phase")
        showNotification(
            context = this,
            titleResId = R.string.title_real_ping_all_server,
            content = formatStageNotificationContent(sub.subscription.remarks) {
                getString(R.string.app_name)
            }
        )

        val guids = MmkvManager.decodeServerList(subId)
        if (guids.isNotEmpty()) {
            val deferred = CompletableDeferred<Unit>()
            lateinit var worker: RealPingWorkerService
            worker = RealPingWorkerService(
                context = this,
                guids = guids,
                onEvent = { event ->
                    handleWorkerEvent(event, sub.subscription.remarks, sub.revision) {
                        activeWorkers.remove(worker)
                        deferred.complete(Unit)
                    }
                }
            )
            activeWorkers.add(worker)
            worker.start()
            deferred.await()
            LogUtil.i(AppConfig.TAG, "SubscriptionUpdateService: test phase finished")
        }
    }

    private fun handleWorkerEvent(event: RealPingEvent, remarks: String, revision: Long, onWorkerDone: () -> Unit) {
        when (event) {
            is RealPingEvent.Progress -> {
                val notificationText = formatTestingProgressNotificationContent(
                    progressText = event.text,
                    groupName = remarks,
                    progressWithNameText = { progress, name ->
                        getString(R.string.subscription_update_progress, progress, name)
                    },
                )
                showNotification(
                    context = this,
                    titleResId = R.string.title_real_ping_all_server,
                    content = notificationText
                )
                LogUtil.i(AppConfig.TAG, "SubscriptionUpdateService: ${event.text}")
            }

            is RealPingEvent.Result -> {
                MmkvManager.encodeServerTestDelayMillis(event.guid, event.delayMillis, "HTTP", event.outcome.name, null, revision)
            }

            is RealPingEvent.Finish -> {
                onWorkerDone()
            }
        }
    }

    private fun showNotification(context: Context, titleResId: Int, content: String) {
        NotificationHelper.notify(
            NotificationChannelType.SUBSCRIPTION_UPDATE,
            context,
            context.getString(titleResId),
            content
        )
    }

    private fun showUpdateNotice(context: Context, tag: String, content: String) {
        NotificationHelper.notify(
            channelType = NotificationChannelType.SUBSCRIPTION_UPDATE,
            context = context,
            title = context.getString(R.string.title_pref_auto_update_subscription),
            content = content,
            notificationId = FILTERED_EMPTY_NOTIFICATION_ID,
            bigText = true,
            tag = tag,
        )
    }
}
