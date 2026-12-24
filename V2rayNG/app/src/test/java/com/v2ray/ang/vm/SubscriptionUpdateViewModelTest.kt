package com.v2ray.ang.vm

import android.text.TextUtils
import android.util.Base64
import android.util.Log
import com.v2ray.ang.dto.SubscriptionUpdateResult
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.dto.entities.SubscriptionCache
import com.v2ray.ang.dto.entities.SubscriptionItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.handler.AngConfigManager
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.MmkvTestStorage
import com.v2ray.ang.service.FILTERED_EMPTY_NOTIFICATION_ID
import com.v2ray.ang.service.filteredEmptyNotificationTag
import com.v2ray.ang.util.JsonUtil
import com.v2ray.ang.util.Utils
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito
import org.mockito.Mockito.mockStatic
import java.net.URLEncoder
import java.util.Base64 as JavaBase64

class SubscriptionUpdateViewModelTest {
    private val mainValues = mutableMapOf<String, String>()
    private val subValues = mutableMapOf<String, String>()
    private val profileValues = mutableMapOf<String, String>()

    @BeforeEach
    fun prepareStorage() {
        mainValues.clear()
        subValues.clear()
        profileValues.clear()
        MmkvTestStorage.resetAndBind(
            mainValues = mainValues,
            subValues = subValues,
            profileValues = profileValues,
        )
    }

    private fun withAndroidStubs(block: () -> Unit) {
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

    private fun baseNotificationStore(): LinkedHashMap<Pair<String?, Int>, String> = linkedMapOf(
        (null to 13) to "foreground",
        (null to 12) to "core-test",
        (null to 1) to "vpn",
        (filteredEmptyNotificationTag("sub-a") to FILTERED_EMPTY_NOTIFICATION_ID) to "warn-a",
        (filteredEmptyNotificationTag("sub-b") to FILTERED_EMPTY_NOTIFICATION_ID) to "warn-b",
    )

    @Test
    fun singleGroupManualUpdateSuccessClearsOnlyThatGroupAndPreservesOthers() {
        val store = baseNotificationStore()
        val subs = listOf(
            SubscriptionCache("sub-a", SubscriptionItem(remarks = "Основная", url = "https://example.com/a")),
            SubscriptionCache("sub-b", SubscriptionItem(remarks = "Резерв", url = "https://example.com/b")),
        )

        val result = runManualSubscriptionUpdate(
            subId = "sub-a",
            decodeSubscriptions = { subs },
            updateSubscription = { SubscriptionUpdateResult(configCount = 2, successCount = 1) },
            onGroupUpdateSucceeded = { _, tag -> store.remove(tag to FILTERED_EMPTY_NOTIFICATION_ID) },
        )

        assertEquals(SubscriptionUpdateResult(configCount = 2, successCount = 1), result)
        assertFalse((filteredEmptyNotificationTag("sub-a") to FILTERED_EMPTY_NOTIFICATION_ID) in store)
        assertTrue((filteredEmptyNotificationTag("sub-b") to FILTERED_EMPTY_NOTIFICATION_ID) in store)
        assertEquals("foreground", store[null to 13])
        assertEquals("core-test", store[null to 12])
        assertEquals("vpn", store[null to 1])
    }

    @Test
    fun singleGroupManualUpdateFailureSkipAndFilteredEmptyKeepWarning() {
        val subs = listOf(
            SubscriptionCache("sub-a", SubscriptionItem(remarks = "Основная", url = "https://example.com/a")),
            SubscriptionCache("sub-b", SubscriptionItem(remarks = "Резерв", url = "https://example.com/b")),
        )
        val nonSuccessResults = listOf(
            SubscriptionUpdateResult(failureCount = 1),
            SubscriptionUpdateResult(skipCount = 1),
            SubscriptionUpdateResult(filteredEmptyCount = 1, filteredEmptyGroups = listOf("Основная")),
        )

        for (outcome in nonSuccessResults) {
            val store = baseNotificationStore()
            val result = runManualSubscriptionUpdate(
                subId = "sub-a",
                decodeSubscriptions = { subs },
                updateSubscription = { outcome },
                onGroupUpdateSucceeded = { _, tag -> store.remove(tag to FILTERED_EMPTY_NOTIFICATION_ID) },
            )

            assertEquals(outcome, result)
            assertTrue((filteredEmptyNotificationTag("sub-a") to FILTERED_EMPTY_NOTIFICATION_ID) in store)
            assertTrue((filteredEmptyNotificationTag("sub-b") to FILTERED_EMPTY_NOTIFICATION_ID) in store)
            assertEquals("foreground", store[null to 13])
            assertEquals("core-test", store[null to 12])
            assertEquals("vpn", store[null to 1])
        }
    }

    @Test
    fun allGroupsManualUpdateClearsSucceededAWhileKeepingBOnFailureSkipOrFilteredEmpty() {
        val subs = listOf(
            SubscriptionCache("sub-a", SubscriptionItem(remarks = "Основная", url = "https://example.com/a")),
            SubscriptionCache("sub-b", SubscriptionItem(remarks = "Резерв", url = "https://example.com/b")),
        )
        val bOutcomes = listOf(
            SubscriptionUpdateResult(failureCount = 1),
            SubscriptionUpdateResult(skipCount = 1),
            SubscriptionUpdateResult(filteredEmptyCount = 1, filteredEmptyGroups = listOf("Резерв")),
        )

        for (bOutcome in bOutcomes) {
            val store = baseNotificationStore()
            val result = runManualSubscriptionUpdate(
                subId = null,
                decodeSubscriptions = { subs },
                updateSubscription = { sub ->
                    if (sub.guid == "sub-a") {
                        SubscriptionUpdateResult(configCount = 2, successCount = 1)
                    } else {
                        bOutcome
                    }
                },
                onGroupUpdateSucceeded = { _, tag -> store.remove(tag to FILTERED_EMPTY_NOTIFICATION_ID) },
            )

            assertEquals(SubscriptionUpdateResult(configCount = 2, successCount = 1) + bOutcome, result)
            assertFalse((filteredEmptyNotificationTag("sub-a") to FILTERED_EMPTY_NOTIFICATION_ID) in store)
            assertTrue((filteredEmptyNotificationTag("sub-b") to FILTERED_EMPTY_NOTIFICATION_ID) in store)
            assertEquals("foreground", store[null to 13])
            assertEquals("core-test", store[null to 12])
            assertEquals("vpn", store[null to 1])
        }
    }

    @Test
    fun allGroupsManualUpdateClearsBothWhenBothSucceedAndMissingSubIdCancelsNothing() {
        val subs = listOf(
            SubscriptionCache("sub-a", SubscriptionItem(remarks = "Основная", url = "https://example.com/a")),
            SubscriptionCache("sub-b", SubscriptionItem(remarks = "Резерв", url = "https://example.com/b")),
        )
        val store = baseNotificationStore()

        val allOk = runManualSubscriptionUpdate(
            subId = null,
            decodeSubscriptions = { subs },
            updateSubscription = { SubscriptionUpdateResult(configCount = 1, successCount = 1) },
            onGroupUpdateSucceeded = { _, tag -> store.remove(tag to FILTERED_EMPTY_NOTIFICATION_ID) },
        )
        assertEquals(SubscriptionUpdateResult(configCount = 2, successCount = 2), allOk)
        assertFalse((filteredEmptyNotificationTag("sub-a") to FILTERED_EMPTY_NOTIFICATION_ID) in store)
        assertFalse((filteredEmptyNotificationTag("sub-b") to FILTERED_EMPTY_NOTIFICATION_ID) in store)
        assertEquals("foreground", store[null to 13])
        assertEquals("core-test", store[null to 12])
        assertEquals("vpn", store[null to 1])

        val storeMissing = baseNotificationStore()
        val missing = runManualSubscriptionUpdate(
            subId = "does-not-exist",
            decodeSubscriptions = { subs },
            updateSubscription = { error("Should not be called") },
            onGroupUpdateSucceeded = { _, tag -> storeMissing.remove(tag to FILTERED_EMPTY_NOTIFICATION_ID) },
        )
        assertEquals(SubscriptionUpdateResult(), missing)
        assertTrue((filteredEmptyNotificationTag("sub-a") to FILTERED_EMPTY_NOTIFICATION_ID) in storeMissing)
        assertTrue((filteredEmptyNotificationTag("sub-b") to FILTERED_EMPTY_NOTIFICATION_ID) in storeMissing)
    }

    @Test
    fun manualUpdateAllWithRealStorageClearsOnlyReplacedGroup() = withAndroidStubs {
        val subA = SubscriptionItem(
            remarks = "Основная",
            url = "https://example.com/a",
            filterInclude = "LTE",
        )
        val subB = SubscriptionItem(
            remarks = "Резерв",
            url = "https://example.com/b",
            filterInclude = "LTE",
            filterExclude = "🇭🇰",
        )
        mainValues["SUB_IDS"] = JsonUtil.toJson(listOf("sub-a", "sub-b"))
        subValues["sub-a"] = JsonUtil.toJson(subA)
        subValues["sub-b"] = JsonUtil.toJson(subB)
        mainValues["SUB_SERVERS_sub-a"] = JsonUtil.toJson(listOf("a-old"))
        mainValues["SUB_SERVERS_sub-b"] = JsonUtil.toJson(listOf("b-old-1", "b-old-2"))
        listOf("a-old" to "sub-a", "b-old-1" to "sub-b", "b-old-2" to "sub-b").forEach { (id, subId) ->
            val profile = ProfileItem.create(EConfigType.VLESS).apply {
                subscriptionId = subId
                remarks = id
                server = "old.example.com"
                serverPort = "443"
            }
            profileValues[id] = JsonUtil.toJson(profile)
        }

        val store = baseNotificationStore()
        val result = runManualSubscriptionUpdate(
            subId = null,
            decodeSubscriptions = MmkvManager::decodeSubscriptions,
            updateSubscription = { sub ->
                if (sub.guid == "sub-a") {
                    AngConfigManager.applySubscriptionUpdate(sub, vlessLink("DE LTE 01", "de.example.com"))
                } else {
                    AngConfigManager.applySubscriptionUpdate(sub, vlessLink("HK 🇭🇰 LTE", "hk.example.com"))
                }
            },
            onGroupUpdateSucceeded = { _, tag -> store.remove(tag to FILTERED_EMPTY_NOTIFICATION_ID) },
        )

        assertEquals(
            SubscriptionUpdateResult(
                configCount = 1,
                successCount = 1,
                filteredEmptyCount = 1,
                filteredEmptyGroups = listOf("Резерв"),
            ),
            result,
        )
        assertEquals(
            listOf("DE LTE 01"),
            MmkvManager.decodeServerList("sub-a").map { MmkvManager.decodeServerConfig(it)?.remarks },
        )
        assertEquals(listOf("b-old-1", "b-old-2"), MmkvManager.decodeServerList("sub-b"))
        assertFalse((filteredEmptyNotificationTag("sub-a") to FILTERED_EMPTY_NOTIFICATION_ID) in store)
        assertTrue((filteredEmptyNotificationTag("sub-b") to FILTERED_EMPTY_NOTIFICATION_ID) in store)
        assertEquals("foreground", store[null to 13])
        assertEquals("core-test", store[null to 12])
        assertEquals("vpn", store[null to 1])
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
