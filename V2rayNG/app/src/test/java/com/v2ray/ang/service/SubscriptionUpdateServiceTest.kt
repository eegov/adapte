package com.v2ray.ang.service

import android.text.TextUtils
import android.util.Base64
import android.util.Log
import com.v2ray.ang.dto.SubscriptionUpdateResult
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.dto.entities.ServerAffiliationInfo
import com.v2ray.ang.dto.entities.SubscriptionItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.handler.AngConfigManager
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.MmkvTestStorage
import com.v2ray.ang.util.JsonUtil
import com.v2ray.ang.util.Utils
import kotlinx.coroutines.runBlocking
import okhttp3.Headers
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.any
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import java.net.URLEncoder
import java.util.Base64 as JavaBase64

class SubscriptionUpdateServiceTest {
    private val mainValues = mutableMapOf<String, String>()
    private val subValues = mutableMapOf<String, String>()
    private val profileValues = mutableMapOf<String, String>()
    private val affValues = mutableMapOf<String, String>()

    @BeforeEach
    fun prepareStorage() {
        mainValues.clear()
        subValues.clear()
        profileValues.clear()
        affValues.clear()
        MmkvTestStorage.resetAndBind(
            mainValues = mainValues,
            subValues = subValues,
            profileValues = profileValues,
            affValues = affValues,
        )
    }

    private fun withAndroidStubs(block: suspend () -> Unit) = runBlocking {
        mockStatic(Log::class.java).use {
            mockStatic(TextUtils::class.java).use {
                mockStatic(Base64::class.java).use { base64 ->
                    base64.`when`<ByteArray> {
                        Base64.decode(Mockito.anyString(), Mockito.anyInt())
                    }.thenAnswer { invocation ->
                        val input = (invocation.arguments[0] as String).replace('+', '-').replace('/', '_')
                        JavaBase64.getUrlDecoder().decode(input)
                    }
                    block()
                }
            }
        }
    }

    private fun vlessLink(remarks: String, host: String = "vless.example.com"): String {
        val fragment = URLEncoder.encode(remarks, Charsets.UTF_8.name()).replace("+", "%20")
        return "vless://12345678-1234-1234-1234-1234567890ab@$host:443?type=tcp&encryption=none#$fragment"
    }

    private fun v2raynLine(remarks: String): String {
        val json = """{"ConfigType":5,"ConfigVersion":4,"Remarks":"$remarks","Address":"v2n.example.com","Port":443,"Password":"12345678-1234-1234-1234-1234567890ab"}"""
        return "v2rayn://item/" + JavaBase64.getUrlEncoder().withoutPadding().encodeToString(json.toByteArray())
    }

    private fun seedOldProfiles(
        subId: String,
        sub: SubscriptionItem,
        oldOrder: List<String> = listOf("old-bad", "old-slow", "old-fast"),
        selected: String? = "old-slow",
    ) {
        subValues[subId] = JsonUtil.toJson(sub)
        mainValues["SUB_SERVERS_$subId"] = JsonUtil.toJson(oldOrder)
        if (selected != null) {
            mainValues["SELECTED_SERVER"] = selected
        }
        oldOrder.forEach { guid ->
            val profile = ProfileItem.create(EConfigType.VLESS).apply {
                subscriptionId = subId
                remarks = guid
                server = "old.example.com"
                serverPort = "443"
            }
            profileValues[guid] = JsonUtil.toJson(profile)
        }
        if ("old-bad" in oldOrder) affValues["old-bad"] = JsonUtil.toJson(ServerAffiliationInfo(testDelayMillis = -1L))
        if ("old-slow" in oldOrder) affValues["old-slow"] = JsonUtil.toJson(ServerAffiliationInfo(testDelayMillis = 500L))
        if ("old-fast" in oldOrder) affValues["old-fast"] = JsonUtil.toJson(ServerAffiliationInfo(testDelayMillis = 50L))
    }

    private fun emptyMessage(groupName: String): String = formatFilteredEmptyNotificationMessage(
        groupName = groupName,
        filteredEmptyText = { "По фильтрам ничего не найдено. Текущие конфигурации сохранены" },
        filteredEmptyForGroupText = { name ->
            "$name: По фильтрам ничего не найдено. Текущие конфигурации сохранены"
        },
    )

    @Test
    fun mixedBrokenZeroSingleGroupPreservesListOrderAndSelection() = withAndroidStubs {
        val brokenSub = SubscriptionItem(
            remarks = "MixedBroken",
            url = "https://example.com/broken",
            lastUpdated = 801L,
            filter = "[unclosed",
            filterInclude = "JP",
        )
        val oldOrder = listOf("old-bad", "old-slow", "old-fast")
        seedOldProfiles("sub-mbz", brokenSub, oldOrder = oldOrder, selected = "old-slow")
        val payload = listOf(vlessLink("DE LTE"), v2raynLine("HK LTE V2N")).joinToString("\n")
        val events = mutableListOf<String>()

        runSubscriptionUpdateBatch(
            subIds = listOf("sub-mbz"),
            forcedUpdate = true,
            decodeSubscription = MmkvManager::decodeSubscription,
            shouldUpdate = { true },
            shouldAutoTest = { true },
            shouldAutoRemoveInvalid = { true },
            shouldAutoSort = { true },
            updateSubscription = { sub ->
                events.add("update:${sub.guid}")
                AngConfigManager.applySubscriptionUpdate(sub, payload)
            },
            onFilteredEmpty = { sub, _, _ -> events.add("filtered:${sub.guid}") },
            onUpdateSucceeded = { sub, _ -> events.add("clear:${sub.guid}") },
            testServers = { events.add("test:${it.guid}") },
            removeInvalidServers = {
                events.add("remove:${it.guid}")
                AngConfigManager.removeInvalidServer(it.guid, it.revision)
            },
            sortServers = {
                events.add("sort:${it.guid}")
                AngConfigManager.sortByTestResultsForSub(it.guid, it.revision)
            },
        )

        assertEquals(listOf("update:sub-mbz"), events)
        assertEquals(oldOrder, MmkvManager.decodeServerList("sub-mbz"))
        assertEquals("old-slow", MmkvManager.getSelectServer())
        assertEquals(801L, MmkvManager.decodeSubscription("sub-mbz")?.lastUpdated)
        oldOrder.forEach { guid ->
            assertNotNull(MmkvManager.decodeServerConfig(guid), "Expected preserved payload for $guid")
        }
        verify(MmkvTestStorage.profiles, never()).removeValuesForKeys(any())
    }

    @Test
    fun mixedBrokenZeroThroughServicePreservesOldListAndContinuesNextGroup() = withAndroidStubs {
        val brokenSub = SubscriptionItem(
            remarks = "MixedBroken",
            url = "https://example.com/broken",
            lastUpdated = 801L,
            filter = "[unclosed",
            filterInclude = "JP",
        )
        val okSub = SubscriptionItem(
            remarks = "Working",
            url = "https://example.com/ok",
        )
        val brokenOldOrder = listOf("old-bad", "old-slow", "old-fast")
        seedOldProfiles("sub-mbz", brokenSub, oldOrder = brokenOldOrder, selected = "old-slow")
        seedOldProfiles("sub-ok", okSub, oldOrder = listOf("ok-old"), selected = null)

        val brokenPayload = listOf(vlessLink("DE LTE"), v2raynLine("HK LTE V2N")).joinToString("\n")
        val okPayload = listOf(
            vlessLink("DE 01", "de.example.com"),
            vlessLink("NL 02", "nl.example.com"),
        ).joinToString("\n")
        val events = mutableListOf<String>()

        runSubscriptionUpdateBatch(
            subIds = listOf("sub-mbz", "sub-ok"),
            forcedUpdate = true,
            decodeSubscription = MmkvManager::decodeSubscription,
            shouldUpdate = { true },
            shouldAutoTest = { true },
            shouldAutoRemoveInvalid = { true },
            shouldAutoSort = { true },
            updateSubscription = { sub ->
                events.add("update:${sub.guid}")
                if (sub.guid == "sub-mbz") {
                    AngConfigManager.applySubscriptionUpdate(sub, brokenPayload)
                } else {
                    AngConfigManager.applySubscriptionUpdate(sub, okPayload)
                }
            },
            onFilteredEmpty = { sub, _, _ -> events.add("filtered:${sub.guid}") },
            onUpdateSucceeded = { sub, tag -> events.add("clear:$tag") },
            testServers = { sub ->
                events.add("test:${sub.guid}")
                if (sub.guid == "sub-ok") {
                    val ids = MmkvManager.decodeServerList("sub-ok")
                    val bad = ids.first { MmkvManager.decodeServerConfig(it)?.remarks == "NL 02" }
                    val good = ids.first { MmkvManager.decodeServerConfig(it)?.remarks == "DE 01" }
                    affValues[bad] = JsonUtil.toJson(ServerAffiliationInfo(testDelayMillis = -1L))
                    affValues[good] = JsonUtil.toJson(ServerAffiliationInfo(testDelayMillis = 50L))
                }
            },
            removeInvalidServers = { sub ->
                events.add("remove:${sub.guid}")
                AngConfigManager.removeInvalidServer(sub.guid, sub.revision)
            },
            sortServers = { sub ->
                events.add("sort:${sub.guid}")
                AngConfigManager.sortByTestResultsForSub(sub.guid, sub.revision)
            },
        )

        assertEquals(
            listOf(
                "update:sub-mbz",
                "update:sub-ok",
                "clear:${filteredEmptyNotificationTag("sub-ok")}",
                "test:sub-ok",
                "remove:sub-ok",
                "sort:sub-ok",
            ),
            events,
        )
        assertEquals(brokenOldOrder, MmkvManager.decodeServerList("sub-mbz"))
        assertEquals(801L, MmkvManager.decodeSubscription("sub-mbz")?.lastUpdated)
        brokenOldOrder.forEach { guid ->
            assertNotNull(MmkvManager.decodeServerConfig(guid), "Expected preserved payload for $guid")
        }
        val remainingOkRemarks = MmkvManager.decodeServerList("sub-ok").map {
            MmkvManager.decodeServerConfig(it)?.remarks
        }
        assertEquals(listOf("DE 01"), remainingOkRemarks)
    }

    @Test
    fun networkFailureAndSkipPreserveOldProfilesWithoutFilteredEmptyNoticeAndContinue() = runBlocking {
        val events = mutableListOf<String>()
        val subs = mapOf(
            "sub-net-err" to SubscriptionItem(remarks = "Сеть", url = "https://example.com/net"),
            "sub-skip" to SubscriptionItem(remarks = "Пропуск", url = "https://example.com/skip"),
            "sub-ok" to SubscriptionItem(remarks = "Ок", url = "https://example.com/ok"),
        )

        runSubscriptionUpdateBatch(
            subIds = listOf("sub-net-err", "sub-skip", "sub-ok"),
            forcedUpdate = true,
            decodeSubscription = subs::get,
            shouldUpdate = { false },
            shouldAutoTest = { true },
            shouldAutoRemoveInvalid = { true },
            shouldAutoSort = { true },
            updateSubscription = { sub ->
                events.add("update:${sub.guid}")
                when (sub.guid) {
                    "sub-net-err" -> SubscriptionUpdateResult(failureCount = 1)
                    "sub-skip" -> SubscriptionUpdateResult(skipCount = 1)
                    else -> SubscriptionUpdateResult(configCount = 2, successCount = 1)
                }
            },
            onFilteredEmpty = { sub, _, _ -> events.add("filtered:${sub.guid}") },
            onUpdateSucceeded = { sub, tag -> events.add("clear:$tag") },
            testServers = { events.add("test:${it.guid}") },
            removeInvalidServers = { events.add("remove:${it.guid}") },
            sortServers = { events.add("sort:${it.guid}") },
            onFinished = { events.add("finished:${it.guid}") },
            onUpdateFailed = { events.add("failed:$it") },
        )

        assertEquals(
            listOf(
                "update:sub-net-err",
                "failed:${filteredEmptyNotificationTag("sub-net-err")}",
                "finished:sub-net-err",
                "update:sub-skip",
                "finished:sub-skip",
                "update:sub-ok",
                "clear:${filteredEmptyNotificationTag("sub-ok")}",
                "test:sub-ok",
                "remove:sub-ok",
                "sort:sub-ok",
                "finished:sub-ok",
            ),
            events,
        )
    }

    @Test
    fun filteredEmptyWithRealStoragePreservesOldProfilesEvenWhenInvalidAndUnsorted() = withAndroidStubs {
        val sub = SubscriptionItem(
            remarks = "Работа",
            url = "https://example.com/sub",
            lastUpdated = 1234L,
            filterInclude = "LTE",
            filterExclude = "🇭🇰",
        )
        val oldOrder = listOf("old-bad", "old-slow", "old-fast")
        seedOldProfiles("sub-a", sub, oldOrder = oldOrder, selected = "old-slow")

        val events = mutableListOf<String>()
        val notifications = mutableMapOf<Pair<String?, Int>, String>()

        runSubscriptionUpdateBatch(
            subIds = listOf("sub-a"),
            forcedUpdate = true,
            decodeSubscription = MmkvManager::decodeSubscription,
            shouldUpdate = { true },
            shouldAutoTest = { true },
            shouldAutoRemoveInvalid = { true },
            shouldAutoSort = { true },
            updateSubscription = { subCache ->
                events.add("update:${subCache.guid}")
                AngConfigManager.applySubscriptionUpdate(subCache, vlessLink("HK 🇭🇰 LTE"))
            },
            onFilteredEmpty = { _, tag, groupLabel ->
                notifications[tag to FILTERED_EMPTY_NOTIFICATION_ID] = emptyMessage(groupLabel)
            },
            onUpdateSucceeded = { sub, _ -> events.add("clear:${sub.guid}") },
            testServers = { events.add("test:${it.guid}") },
            removeInvalidServers = {
                events.add("remove:${it.guid}")
                AngConfigManager.removeInvalidServer(it.guid, it.revision)
            },
            sortServers = {
                events.add("sort:${it.guid}")
                AngConfigManager.sortByTestResultsForSub(it.guid, it.revision)
            },
        )

        assertEquals(listOf("update:sub-a"), events)
        assertEquals(
            mapOf(
                (filteredEmptyNotificationTag("sub-a") to FILTERED_EMPTY_NOTIFICATION_ID) to
                    "Работа: По фильтрам ничего не найдено. Текущие конфигурации сохранены",
            ),
            notifications,
        )
        assertEquals(oldOrder, MmkvManager.decodeServerList("sub-a"))
        assertEquals("old-slow", MmkvManager.getSelectServer())
        assertEquals(1234L, MmkvManager.decodeSubscription("sub-a")?.lastUpdated)
        oldOrder.forEach { guid ->
            assertNotNull(MmkvManager.decodeServerConfig(guid), "Expected preserved payload for $guid")
        }
        verify(MmkvTestStorage.profiles, never()).removeValuesForKeys(any())
    }

    @Test
    fun successfulUpdateRunsClearNoticeTestRemoveAndSortInOrder() = runBlocking {
        val events = mutableListOf<String>()
        val subs = mapOf(
            "sub-1" to SubscriptionItem(remarks = "Основная", url = "https://example.com/sub"),
        )

        runSubscriptionUpdateBatch(
            subIds = listOf("sub-1"),
            forcedUpdate = true,
            decodeSubscription = subs::get,
            shouldUpdate = { false },
            shouldAutoTest = { true },
            shouldAutoRemoveInvalid = { true },
            shouldAutoSort = { true },
            updateSubscription = {
                events.add("update:${it.guid}")
                SubscriptionUpdateResult(configCount = 2, successCount = 1)
            },
            onFilteredEmpty = { _, _, _ -> events.add("filtered") },
            onUpdateSucceeded = { _, tag -> events.add("clear:$tag") },
            testServers = { events.add("test:${it.guid}") },
            removeInvalidServers = { events.add("remove:${it.guid}") },
            sortServers = { events.add("sort:${it.guid}") },
        )

        assertEquals(
            listOf(
                "update:sub-1",
                "clear:${filteredEmptyNotificationTag("sub-1")}",
                "test:sub-1",
                "remove:sub-1",
                "sort:sub-1",
            ),
            events,
        )
    }

    @Test
    fun testOnlyModeWithoutUpdateRunsTestRemoveAndSort() = withAndroidStubs {
        val sub = SubscriptionItem(remarks = "Тест", url = "https://example.com/sub")
        seedOldProfiles("sub-1", sub, oldOrder = listOf("old-bad", "old-slow", "old-fast"), selected = "old-slow")
        val events = mutableListOf<String>()

        runSubscriptionUpdateBatch(
            subIds = listOf("sub-1"),
            forcedUpdate = false,
            decodeSubscription = MmkvManager::decodeSubscription,
            shouldUpdate = { false },
            shouldAutoTest = { true },
            shouldAutoRemoveInvalid = { true },
            shouldAutoSort = { true },
            updateSubscription = {
                events.add("update:${it.guid}")
                SubscriptionUpdateResult(failureCount = 1)
            },
            onFilteredEmpty = { _, _, _ -> events.add("filtered") },
            onUpdateSucceeded = { _, _ -> events.add("clear") },
            testServers = { events.add("test:${it.guid}") },
            removeInvalidServers = {
                events.add("remove:${it.guid}")
                AngConfigManager.removeInvalidServer(it.guid, it.revision)
            },
            sortServers = {
                events.add("sort:${it.guid}")
                AngConfigManager.sortByTestResultsForSub(it.guid, it.revision)
            },
        )

        assertEquals(listOf("test:sub-1", "remove:sub-1", "sort:sub-1"), events)
        assertEquals(listOf("old-fast", "old-slow"), MmkvManager.decodeServerList("sub-1"))
    }

    @Test
    fun separateRunsKeepIndependentGroupNotificationsReplaceDuplicatesAndClearOnlySucceededGroup() = runBlocking {
        val foregroundKey: Pair<String?, Int> = null to 13
        val coreTestKey: Pair<String?, Int> = null to 12
        val vpnKey: Pair<String?, Int> = null to 1
        val store = linkedMapOf(
            foregroundKey to "foreground",
            coreTestKey to "core-test",
            vpnKey to "vpn",
        )
        val subs = mapOf(
            "sub-a" to SubscriptionItem(remarks = "Основная", url = "https://secret-a.example.com/sub"),
            "sub-b" to SubscriptionItem(remarks = "Резерв", url = "https://secret-b.example.com/sub"),
        )
        val tagA = filteredEmptyNotificationTag("sub-a")
        val tagB = filteredEmptyNotificationTag("sub-b")

        suspend fun runOne(subId: String, result: SubscriptionUpdateResult) {
            runSubscriptionUpdateBatch(
                subIds = listOf(subId),
                forcedUpdate = true,
                decodeSubscription = subs::get,
                shouldUpdate = { false },
                shouldAutoTest = { false },
                shouldAutoRemoveInvalid = { false },
                shouldAutoSort = { false },
                updateSubscription = { result },
                onFilteredEmpty = { _, tag, groupLabel ->
                    store[tag to FILTERED_EMPTY_NOTIFICATION_ID] = emptyMessage(groupLabel)
                },
                onUpdateSucceeded = { _, tag ->
                    store.remove(tag to FILTERED_EMPTY_NOTIFICATION_ID)
                },
                testServers = {},
                removeInvalidServers = {},
                sortServers = {},
            )
            // Simulate SubscriptionUpdateService.onDestroy cancelling only untagged foreground ID 13.
            store.remove(foregroundKey)
        }

        // Run 1: A filtered empty -> A posted and survives foreground cancellation.
        runOne("sub-a", SubscriptionUpdateResult(filteredEmptyCount = 1, filteredEmptyGroups = listOf("Основная")))
        val msgA = store[tagA to FILTERED_EMPTY_NOTIFICATION_ID]
        assertEquals("Основная: По фильтрам ничего не найдено. Текущие конфигурации сохранены", msgA)
        assertFalse(msgA!!.contains("secret-a"))

        // Run 2: B filtered empty -> both A and B exist independently.
        runOne("sub-b", SubscriptionUpdateResult(filteredEmptyCount = 1, filteredEmptyGroups = listOf("Резерв")))
        assertEquals(
            "Резерв: По фильтрам ничего не найдено. Текущие конфигурации сохранены",
            store[tagB to FILTERED_EMPTY_NOTIFICATION_ID],
        )
        assertTrue((tagA to FILTERED_EMPTY_NOTIFICATION_ID) in store)
        assertEquals(2, store.keys.count { it.second == FILTERED_EMPTY_NOTIFICATION_ID })

        // Run 3: A filtered empty again -> replaces A in place, no duplicate copy.
        runOne("sub-a", SubscriptionUpdateResult(filteredEmptyCount = 1, filteredEmptyGroups = listOf("Основная")))
        assertEquals(2, store.keys.count { it.second == FILTERED_EMPTY_NOTIFICATION_ID })

        // Run 4: A succeeds -> removes A only; B and other channels remain untouched.
        runOne("sub-a", SubscriptionUpdateResult(configCount = 2, successCount = 1))
        assertFalse((tagA to FILTERED_EMPTY_NOTIFICATION_ID) in store)
        assertTrue((tagB to FILTERED_EMPTY_NOTIFICATION_ID) in store)
        assertEquals("core-test", store[coreTestKey])
        assertEquals("vpn", store[vpnKey])
    }

    @Test
    fun singleBatchPostsIndependentNotificationsAndSuccessClearsOnlyItsGroup() = runBlocking {
        val store = linkedMapOf<Pair<String?, Int>, String>()
        val subs = mapOf(
            "sub-a" to SubscriptionItem(remarks = "Основная", url = "https://example.com/a"),
            "sub-b" to SubscriptionItem(remarks = "Резерв", url = "https://example.com/b"),
        )
        val tagA = filteredEmptyNotificationTag("sub-a")
        val tagB = filteredEmptyNotificationTag("sub-b")

        runSubscriptionUpdateBatch(
            subIds = listOf("sub-a", "sub-b"),
            forcedUpdate = true,
            decodeSubscription = subs::get,
            shouldUpdate = { false },
            shouldAutoTest = { false },
            shouldAutoRemoveInvalid = { false },
            shouldAutoSort = { false },
            updateSubscription = { sub ->
                SubscriptionUpdateResult(filteredEmptyCount = 1, filteredEmptyGroups = listOf(sub.subscription.remarks))
            },
            onFilteredEmpty = { _, tag, groupLabel ->
                store[tag to FILTERED_EMPTY_NOTIFICATION_ID] = emptyMessage(groupLabel)
            },
            onUpdateSucceeded = { _, tag -> store.remove(tag to FILTERED_EMPTY_NOTIFICATION_ID) },
            testServers = {},
            removeInvalidServers = {},
            sortServers = {},
        )

        assertEquals(setOf(tagA to 14, tagB to 14), store.keys)

        runSubscriptionUpdateBatch(
            subIds = listOf("sub-a", "sub-b"),
            forcedUpdate = true,
            decodeSubscription = subs::get,
            shouldUpdate = { false },
            shouldAutoTest = { false },
            shouldAutoRemoveInvalid = { false },
            shouldAutoSort = { false },
            updateSubscription = { sub ->
                if (sub.guid == "sub-a") {
                    SubscriptionUpdateResult(configCount = 1, successCount = 1)
                } else {
                    SubscriptionUpdateResult(filteredEmptyCount = 1, filteredEmptyGroups = listOf(sub.subscription.remarks))
                }
            },
            onFilteredEmpty = { _, tag, groupLabel ->
                store[tag to FILTERED_EMPTY_NOTIFICATION_ID] = emptyMessage(groupLabel)
            },
            onUpdateSucceeded = { _, tag -> store.remove(tag to FILTERED_EMPTY_NOTIFICATION_ID) },
            testServers = {},
            removeInvalidServers = {},
            sortServers = {},
        )

        assertEquals(setOf(tagB to 14), store.keys)
        assertEquals(
            "Резерв: По фильтрам ничего не найдено. Текущие конфигурации сохранены",
            store[tagB to 14],
        )
    }

    @Test
    fun blankGroupNameUsesFallbackWithoutLeakingUrlOrProfileData() = runBlocking {
        val secretUrl = "https://secret.example.com/token"
        val subs = mapOf(
            "sub-blank" to SubscriptionItem(remarks = "", url = secretUrl),
        )
        var capturedTag: String? = null
        var capturedMessage: String? = null

        runSubscriptionUpdateBatch(
            subIds = listOf("sub-blank"),
            forcedUpdate = true,
            decodeSubscription = subs::get,
            shouldUpdate = { false },
            shouldAutoTest = { false },
            shouldAutoRemoveInvalid = { false },
            shouldAutoSort = { false },
            updateSubscription = { SubscriptionUpdateResult(filteredEmptyCount = 1) },
            onFilteredEmpty = { _, tag, groupLabel ->
                capturedTag = tag
                capturedMessage = emptyMessage(groupLabel)
            },
            testServers = {},
            removeInvalidServers = {},
            sortServers = {},
        )

        assertEquals(filteredEmptyNotificationTag("sub-blank"), capturedTag)
        assertFalse(capturedTag!!.contains("secret"))
        assertEquals("По фильтрам ничего не найдено. Текущие конфигурации сохранены", capturedMessage)
        assertFalse(capturedMessage!!.contains(secretUrl))
    }

    @Test
    fun sameDisplayRemarksForDifferentGroupIdsProduceDistinctTags() {
        assertNotEquals(
            filteredEmptyNotificationTag("guid-a"),
            filteredEmptyNotificationTag("guid-b"),
        )
    }

    @Test
    fun systemNotificationUsesGeneralTextWhenNameContainsUrl() {
        val generalText = "По фильтрам ничего не найдено. Текущие конфигурации сохранены"
        val unsafeNames = listOf(
            "example.org./sub/test",
            "https://sub.example.com/path",
            "HTTP://SUB.EXAMPLE.ORG/token",
            "vless://12345678-1234-1234-1234-1234567890ab@host.example.com:443#Node",
            "Мой VPN https://sub.example.com/u/42 🇩🇪",
            "www.example.com",
            "WWW.EXAMPLE.ORG/sub",
            "Подписка Www.Provider.Net 🇭🇰",
            "example.com/sub/token",
            "SUB.EXAMPLE.ORG/API/V1",
            "t.me/my_vpn_bot",
            "example.com?token=abc",
            "example.com/?token=abc&id=1",
            "sub.example.com:8443/sub",
            "Провайдер (example.com/sub/123) 🇩🇪",
            "🔗sub.example.com/key",
            "192.0.2.1/sub",
            "198.51.100.10:8080/sub?id=1",
            "192.0.2.1?k=v",
            "localhost:8080/sub",
            "xn--d1acpjx3f.xn--p1ai/sub",
            "пример.рф/sub?token=test",
            "пример.рф/sub",
            "ПРИМЕР.РФ/SUB?TOKEN=TEST",
            "Мой VPN пример.рф/sub?token=test 🇩🇪",
            "[2001:db8::1]:8080/sub?token=test",
            "[2001:db8::1]:8080/sub",
            "Резерв [2001:db8::1]:8080/sub?token=test 🇭🇰",
        )

        for (unsafeName in unsafeNames) {
            assertTrue(
                containsNotificationUnsafeUrl(unsafeName),
                "Expected URL to be detected in: $unsafeName",
            )
            assertEquals(
                generalText,
                emptyMessage(unsafeName),
                "Expected general text without group name for: $unsafeName",
            )
        }
    }

    @Test
    fun systemNotificationKeepsOrdinaryNamesWithEmojiAndFallsBackOnEmpty() {
        val generalText = "По фильтрам ничего не найдено. Текущие конфигурации сохранены"
        val safeNames = listOf(
            "Основная",
            "Основная LTE 🇩🇪",
            "🇭🇰 Гонконг + LTE [VIP]",
            "Работа (v2.4) / Резерв",
            "Node 1.2/fast",
            "provider.example",
            "Провайдер? Да",
        )

        for (safeName in safeNames) {
            assertFalse(
                containsNotificationUnsafeUrl(safeName),
                "Did not expect URL detection for: $safeName",
            )
            assertEquals("$safeName: $generalText", emptyMessage(safeName))
        }

        assertEquals(generalText, emptyMessage(""))
        assertEquals(generalText, emptyMessage("   "))
    }

    @Test
    fun profileTitleHeaderWithUrlUsesGeneralNotificationTextEndToEnd() = withAndroidStubs {
        val sub = SubscriptionItem(
            remarks = "Основная",
            url = "https://example.com/sub",
            autoRemarks = true,
            filterInclude = "LTE",
            filterExclude = "🇭🇰",
        )
        seedOldProfiles("sub-title", sub, oldOrder = listOf("old-1"), selected = "old-1")
        var capturedMessage: String? = null

        runSubscriptionUpdateBatch(
            subIds = listOf("sub-title"),
            forcedUpdate = true,
            decodeSubscription = MmkvManager::decodeSubscription,
            shouldUpdate = { true },
            shouldAutoTest = { false },
            shouldAutoRemoveInvalid = { false },
            shouldAutoSort = { false },
            updateSubscription = { subCache ->
                AngConfigManager.applySubscriptionUpdate(
                    it = subCache,
                    configText = vlessLink("HK 🇭🇰 LTE"),
                    responseHeaders = Headers.headersOf("Profile-Title", "VPN sub.example.com/secret?t=1"),
                )
            },
            onFilteredEmpty = { _, _, groupLabel ->
                capturedMessage = emptyMessage(groupLabel)
            },
            testServers = {},
            removeInvalidServers = {},
            sortServers = {},
        )

        assertNotNull(capturedMessage)
        val message = capturedMessage ?: error("Expected notification message")
        assertEquals("По фильтрам ничего не найдено. Текущие конфигурации сохранены", message)
        assertFalse(message.contains("sub.example.com"))
        assertFalse(message.contains("secret"))
    }

    @Test
    fun allStageNotificationsHideUnsafeUrlsAndPreserveOrdinaryNamesWithEmoji() {
        val generalEmpty = "По фильтрам ничего не найдено. Текущие конфигурации сохранены"
        fun updatingText(name: String) = formatUpdatingNotificationContent(
            groupName = name,
            updatingWithNameText = { "Обновление подписки: $it" },
            neutralUpdatingText = { "Обновить подписку" },
        )
        fun stageText(name: String) = formatStageNotificationContent(name) { "Adapté" }
        fun progressText(name: String) = formatTestingProgressNotificationContent(
            progressText = "3/10",
            groupName = name,
            progressWithNameText = { progress, safe -> "Тестирование $safe: $progress" },
        )

        val unsafeNames = listOf(
            "example.org./sub/test",
            "пример.рф/sub?token=test",
            "[2001:db8::1]:8080/sub?token=test",
            "Мой VPN пример.рф/sub?token=test 🇩🇪",
            "Резерв [2001:db8::1]:8080/sub?token=test 🇭🇰",
            "VPN https://sub.example.com/u/42",
            "www.example.com",
            "",
            "   ",
        )
        for (unsafeName in unsafeNames) {
            assertEquals("Обновить подписку", updatingText(unsafeName), "Updating text for $unsafeName")
            assertEquals("Adapté", stageText(unsafeName), "Stage text for $unsafeName")
            assertEquals("3/10", progressText(unsafeName), "Progress text for $unsafeName")
            assertEquals(generalEmpty, emptyMessage(unsafeName), "Empty warning text for $unsafeName")
        }

        val normalName = "Основная LTE 🇩🇪"
        assertEquals("Обновление подписки: Основная LTE 🇩🇪", updatingText(normalName))
        assertEquals("Основная LTE 🇩🇪", stageText(normalName))
        assertEquals("Тестирование Основная LTE 🇩🇪: 3/10", progressText(normalName))
        assertEquals("Основная LTE 🇩🇪: $generalEmpty", emptyMessage(normalName))
    }

    @Test
    fun unsafeRemarksAndProfileTitleAreHiddenAcrossAllStagesWithoutChangingStoredRemarks() = withAndroidStubs {
        // Case A: unsafe initial remarks during update + filtered-empty warning.
        val idnName = "пример.рф/sub?token=test"
        val idnSub = SubscriptionItem(
            remarks = idnName,
            url = "https://example.com/idn",
            filterInclude = "LTE",
            filterExclude = "🇭🇰",
        )
        seedOldProfiles("sub-idn", idnSub, oldOrder = listOf("old-1"), selected = "old-1")
        val idnNotifications = mutableListOf<String>()

        runSubscriptionUpdateBatch(
            subIds = listOf("sub-idn"),
            forcedUpdate = true,
            decodeSubscription = MmkvManager::decodeSubscription,
            shouldUpdate = { true },
            shouldAutoTest = { true },
            shouldAutoRemoveInvalid = { true },
            shouldAutoSort = { true },
            onUpdating = { sub ->
                idnNotifications.add(
                    formatUpdatingNotificationContent(
                        groupName = sub.subscription.remarks,
                        updatingWithNameText = { "Обновление подписки: $it" },
                        neutralUpdatingText = { "Обновить подписку" },
                    )
                )
            },
            updateSubscription = { sub ->
                AngConfigManager.applySubscriptionUpdate(sub, vlessLink("HK 🇭🇰 LTE"))
            },
            onFilteredEmpty = { _, _, groupLabel ->
                idnNotifications.add(emptyMessage(groupLabel))
            },
            testServers = { error("Test phase must not run on filtered empty") },
            removeInvalidServers = { error("Remove phase must not run on filtered empty") },
            sortServers = { error("Sort phase must not run on filtered empty") },
        )

        assertEquals(
            listOf(
                "Обновить подписку",
                "По фильтрам ничего не найдено. Текущие конфигурации сохранены",
            ),
            idnNotifications,
        )
        assertTrue(idnNotifications.none { it.contains("пример.рф") || it.contains("token=test") })
        assertEquals(idnName, MmkvManager.decodeSubscription("sub-idn")?.remarks)

        // Case B: Profile-Title introduces an IPv6 URL inside a string on successful update;
        // test start, test progress, remove-invalid and sort notifications must all hide it,
        // while stored remarks remains untouched.
        val ipv6Title = "Резерв [2001:db8::1]:8080/sub?token=test"
        val encodedIpv6Title = "base64:" + JavaBase64.getEncoder().encodeToString(ipv6Title.toByteArray(Charsets.UTF_8))
        val ipv6Sub = SubscriptionItem(
            remarks = "Основная",
            url = "https://example.com/ipv6",
            autoRemarks = true,
        )
        seedOldProfiles("sub-ipv6", ipv6Sub, oldOrder = listOf("v6-old"), selected = "v6-old")
        val stageNotifications = mutableListOf<String>()

        runSubscriptionUpdateBatch(
            subIds = listOf("sub-ipv6"),
            forcedUpdate = true,
            decodeSubscription = MmkvManager::decodeSubscription,
            shouldUpdate = { true },
            shouldAutoTest = { true },
            shouldAutoRemoveInvalid = { true },
            shouldAutoSort = { true },
            onUpdating = { sub ->
                stageNotifications.add(
                    formatUpdatingNotificationContent(
                        groupName = sub.subscription.remarks,
                        updatingWithNameText = { "Обновление подписки: $it" },
                        neutralUpdatingText = { "Обновить подписку" },
                    )
                )
            },
            updateSubscription = { sub ->
                AngConfigManager.applySubscriptionUpdate(
                    it = sub,
                    configText = vlessLink("DE LTE 01"),
                    responseHeaders = Headers.headersOf("Profile-Title", encodedIpv6Title),
                )
            },
            onFilteredEmpty = { _, _, _ -> error("Should not be filtered empty") },
            testServers = { sub ->
                stageNotifications.add(formatStageNotificationContent(sub.subscription.remarks) { "Adapté" })
                stageNotifications.add(
                    formatTestingProgressNotificationContent(
                        progressText = "1/1",
                        groupName = sub.subscription.remarks,
                        progressWithNameText = { progress, safe -> "Тестирование $safe: $progress" },
                    )
                )
            },
            removeInvalidServers = { sub ->
                stageNotifications.add(formatStageNotificationContent(sub.subscription.remarks) { "Adapté" })
            },
            sortServers = { sub ->
                stageNotifications.add(formatStageNotificationContent(sub.subscription.remarks) { "Adapté" })
            },
        )

        assertEquals(
            listOf(
                "Обновление подписки: Основная",
                "Adapté",
                "1/1",
                "Adapté",
                "Adapté",
            ),
            stageNotifications,
        )
        assertTrue(stageNotifications.none { it.contains("2001:db8::1") || it.contains("token=test") })
        assertEquals(ipv6Title, MmkvManager.decodeSubscription("sub-ipv6")?.remarks)
    }

    @Test
    fun disabledAndEmptyUrlSubscriptionsAreSkipped() = runBlocking {
        val events = mutableListOf<String>()
        val subs = mapOf(
            "disabled" to SubscriptionItem(remarks = "Off", url = "https://example.com/off", enabled = false),
            "empty-url" to SubscriptionItem(remarks = "Local", url = "", enabled = true),
            "valid" to SubscriptionItem(remarks = "On", url = "https://example.com/on", enabled = true),
        )

        runSubscriptionUpdateBatch(
            subIds = listOf("missing", "disabled", "empty-url", "valid"),
            forcedUpdate = true,
            decodeSubscription = subs::get,
            shouldUpdate = { false },
            shouldAutoTest = { false },
            shouldAutoRemoveInvalid = { false },
            shouldAutoSort = { false },
            updateSubscription = {
                events.add("update:${it.guid}")
                SubscriptionUpdateResult(configCount = 1, successCount = 1)
            },
            onFilteredEmpty = { _, _, _ -> events.add("filtered") },
            testServers = { events.add("test:${it.guid}") },
            removeInvalidServers = { events.add("remove:${it.guid}") },
            sortServers = { events.add("sort:${it.guid}") },
        )

        assertEquals(listOf("update:valid"), events)
    }

    companion object {
        @BeforeAll
        @JvmStatic
        fun initializeHandles() {
            MmkvTestStorage.ensureInitialized()
            Utils.getUuid()
        }
    }
}
