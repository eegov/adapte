package com.v2ray.ang.handler

import android.text.TextUtils
import android.util.Base64
import android.util.Log
import com.v2ray.ang.dto.SubscriptionUpdateResult
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.dto.entities.SubscriptionCache
import com.v2ray.ang.dto.entities.SubscriptionItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.util.JsonUtil
import com.v2ray.ang.util.Utils
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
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

/** Multi-line "Contains" and "Does not contain" values on the real subscription update path. */
class SubscriptionNameFilterLinesUpdateTest {
    private val mainValues = mutableMapOf<String, String>()
    private val subValues = mutableMapOf<String, String>()
    private val profileValues = mutableMapOf<String, String>()
    private val rawValues = mutableMapOf<String, String>()

    @BeforeEach
    fun prepareStorage() {
        mainValues.clear()
        subValues.clear()
        profileValues.clear()
        rawValues.clear()
        MmkvTestStorage.resetAndBind(
            mainValues = mainValues,
            subValues = subValues,
            profileValues = profileValues,
            rawValues = rawValues,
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

    private fun v2raynLine(remarks: String): String {
        val json = """{"ConfigType":5,"ConfigVersion":4,"Remarks":"$remarks","Address":"v2n.example.com","Port":443,"Password":"12345678-1234-1234-1234-1234567890ab"}"""
        return "v2rayn://item/" + JavaBase64.getUrlEncoder().withoutPadding().encodeToString(json.toByteArray())
    }

    private fun seedGroup(
        subId: String,
        subItem: SubscriptionItem,
        profileIds: List<String>,
        selected: String,
    ): SubscriptionCache {
        subValues[subId] = JsonUtil.toJson(subItem)
        mainValues["SUB_SERVERS_$subId"] = JsonUtil.toJson(profileIds)
        mainValues["SELECTED_SERVER"] = selected
        profileIds.forEach { guid ->
            val profile = ProfileItem.create(EConfigType.VLESS).apply {
                subscriptionId = subId
                remarks = guid
                server = "old.example.com"
                serverPort = "443"
            }
            profileValues[guid] = JsonUtil.toJson(profile)
        }
        return SubscriptionCache(subId, subItem)
    }

    private fun remarksOf(subId: String): List<String?> =
        MmkvManager.decodeServerList(subId).map { MmkvManager.decodeServerConfig(it)?.remarks }

    private val exampleInclude = "LTE\r\n5G\r\n"
    private val exampleExclude = "Россия\nБеларусь\n  \nГонконг\n"

    @Test
    fun partialResultKeepsOnlyPassingProfilesInPayloadOrder() = withAndroidStubs {
        val sub = SubscriptionItem(
            remarks = "Пример",
            url = "https://example.com/sub",
            filterInclude = exampleInclude,
            filterExclude = exampleExclude,
        )
        val cache = seedGroup("sub-p", sub, listOf("old-1", "old-2"), selected = "old-2")
        val payload = listOf(
            vlessLink("LTE Варшава", "waw.example.com"),
            vlessLink("LTE Беларусь", "by.example.com"),
            v2raynLine("WiFi Париж"),
            v2raynLine("5G Берлин"),
            vlessLink("5G гонконг", "hk.example.com"),
            vlessLink("lte Россия", "ru.example.com"),
        ).joinToString("\r\n")

        val result = AngConfigManager.applySubscriptionUpdate(cache, payload)

        assertEquals(SubscriptionUpdateResult(configCount = 2, successCount = 1), result)
        assertEquals(listOf("LTE Варшава", "5G Берлин"), remarksOf("sub-p"))
        val updatedIds = MmkvManager.decodeServerList("sub-p")
        assertFalse("old-1" in updatedIds || "old-2" in updatedIds)
        assertTrue(MmkvManager.getSelectServer() in updatedIds)
    }

    @Test
    fun zeroMatchesKeepPreviousProfilesOrderAndSelection() = withAndroidStubs {
        val sub = SubscriptionItem(
            remarks = "Пример",
            url = "https://example.com/sub",
            lastUpdated = 4242L,
            filterInclude = exampleInclude,
            filterExclude = exampleExclude,
        )
        val oldIds = listOf("old-3", "old-1", "old-2")
        val cache = seedGroup("sub-z", sub, oldIds, selected = "old-1")
        val payload = listOf(
            vlessLink("LTE Беларусь", "by.example.com"),
            vlessLink("WiFi Париж", "par.example.com"),
            v2raynLine("5G Россия"),
        ).joinToString("\n")

        val result = AngConfigManager.applySubscriptionUpdate(cache, payload)

        assertEquals(
            SubscriptionUpdateResult(filteredEmptyCount = 1, filteredEmptyGroups = listOf("Пример")),
            result,
        )
        assertEquals(oldIds, MmkvManager.decodeServerList("sub-z"))
        assertEquals("old-1", MmkvManager.getSelectServer())
        oldIds.forEach { assertNotNull(MmkvManager.decodeServerConfig(it), "Expected preserved payload for $it") }
        verify(MmkvTestStorage.profiles, never()).removeValuesForKeys(any())
        assertEquals(4242L, MmkvManager.decodeSubscription("sub-z")?.lastUpdated)
    }

    @Test
    fun phrasesAndFlagsOnSeparateLinesFilterTheUpdate() = withAndroidStubs {
        val sub = SubscriptionItem(
            remarks = "Фразы",
            url = "https://example.com/sub",
            filterInclude = "🇩🇪\nHong Kong, Premium\n[VIP] (x2)",
            filterExclude = "🇭🇰\nTest, Beta",
        )
        val cache = seedGroup("sub-f", sub, listOf("old-f"), selected = "old-f")
        val payload = listOf(
            vlessLink("Berlin 🇩🇪 01", "de1.example.com"),
            vlessLink("Hong Kong, Premium 02", "hk1.example.com"),
            vlessLink("Hong Kong Premium 03", "hk2.example.com"),
            vlessLink("Hong Kong, Premium 🇭🇰 04", "hk3.example.com"),
            vlessLink("NL [VIP] (x2) 05", "nl1.example.com"),
            vlessLink("NL VIP x2 06", "nl2.example.com"),
            vlessLink("Frankfurt 🇩🇪 Test, Beta 07", "de2.example.com"),
            vlessLink("Frankfurt 🇩🇪 Test Beta 08", "de3.example.com"),
        ).joinToString("\n")

        val result = AngConfigManager.applySubscriptionUpdate(cache, payload)

        assertEquals(SubscriptionUpdateResult(configCount = 4, successCount = 1), result)
        assertEquals(
            listOf("Berlin 🇩🇪 01", "Hong Kong, Premium 02", "NL [VIP] (x2) 05", "Frankfurt 🇩🇪 Test Beta 08"),
            remarksOf("sub-f"),
        )
    }

    @Test
    fun legacyRegexKeepsItsScopeNextToLineLists() = withAndroidStubs {
        val sub = SubscriptionItem(
            remarks = "Regex",
            url = "https://example.com/sub",
            filter = "^DE",
            filterInclude = "LTE\n5G",
            filterExclude = "🇭🇰",
        )
        subValues["sub-r"] = JsonUtil.toJson(sub)
        val payload = listOf(
            vlessLink("DE LTE", "de1.example.com"),
            vlessLink("NL 5G", "nl1.example.com"),
            vlessLink("DE 🇭🇰 5G", "hk1.example.com"),
            vlessLink("DE WiFi", "de2.example.com"),
            v2raynLine("NL 5G V2N"),
            v2raynLine("NL 🇭🇰 LTE V2N"),
        ).joinToString("\n")

        val result = AngConfigManager.applySubscriptionUpdate(SubscriptionCache("sub-r", sub), payload)

        assertEquals(SubscriptionUpdateResult(configCount = 2, successCount = 1), result)
        assertEquals(setOf("DE LTE", "NL 5G V2N"), remarksOf("sub-r").toSet())
    }

    @Test
    fun multiLineValuesSurviveSaveAndReopenAndDriveTheNextUpdate() = withAndroidStubs {
        val include = "LTE\r\n5G\r\nHong Kong, Premium\r\n"
        val exclude = "Россия\n\n🇧🇾\n  \nГонконг"
        val edited = SubscriptionItem(
            remarks = "Сохранение",
            url = "https://example.com/sub",
            filter = "",
            filterInclude = include,
            filterExclude = exclude,
        )
        MmkvManager.encodeSubscription("sub-s", edited)

        val reopened = MmkvManager.decodeSubscription("sub-s")
        assertNotNull(reopened)
        assertEquals(include, reopened!!.filterInclude)
        assertEquals(exclude, reopened.filterExclude)
        assertEquals("", reopened.filter)
        assertTrue("sub-s" in MmkvManager.decodeSubsList())

        val payload = listOf(
            vlessLink("LTE Варшава", "waw.example.com"),
            vlessLink("5G Минск 🇧🇾", "by.example.com"),
            vlessLink("Hong Kong, Premium 01", "hk.example.com"),
            vlessLink("WiFi Париж", "par.example.com"),
        ).joinToString("\n")
        val result = AngConfigManager.applySubscriptionUpdate(SubscriptionCache("sub-s", reopened), payload)

        assertEquals(SubscriptionUpdateResult(configCount = 2, successCount = 1), result)
        assertEquals(listOf("LTE Варшава", "Hong Kong, Premium 01"), remarksOf("sub-s"))
        val afterUpdate = MmkvManager.decodeSubscription("sub-s")!!
        assertEquals(include, afterUpdate.filterInclude)
        assertEquals(exclude, afterUpdate.filterExclude)
    }

    @Test
    fun singleLineValuesUpdateAsBefore() = withAndroidStubs {
        val sub = SubscriptionItem(
            remarks = "Одна строка",
            url = "https://example.com/sub",
            filterInclude = " LTE",
            filterExclude = "🇭🇰",
        )
        subValues["sub-o"] = JsonUtil.toJson(sub)
        val payload = listOf(
            vlessLink("DE LTE", "de.example.com"),
            vlessLink("LTE-NL", "nl.example.com"),
            vlessLink("HK 🇭🇰 LTE", "hk.example.com"),
        ).joinToString("\n")

        val result = AngConfigManager.applySubscriptionUpdate(SubscriptionCache("sub-o", sub), payload)

        assertEquals(SubscriptionUpdateResult(configCount = 1, successCount = 1), result)
        assertEquals(listOf("DE LTE"), remarksOf("sub-o"))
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
