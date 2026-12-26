package com.v2ray.ang.handler

import android.text.TextUtils
import android.util.Base64
import android.util.Log
import com.v2ray.ang.AppConfig.DEFAULT_SUBSCRIPTION_ID
import com.v2ray.ang.dto.SubscriptionUpdateResult
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.dto.entities.SubscriptionCache
import com.v2ray.ang.dto.entities.SubscriptionItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.service.AutoTierPolicy
import com.v2ray.ang.service.TierGroup
import com.v2ray.ang.util.JsonUtil
import com.v2ray.ang.util.Utils
import com.v2ray.ang.vm.formatSubscriptionUpdateMessage
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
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

class SubscriptionNameFilterUpdateTest {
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

    private fun vlessLink(remarks: String, host: String = "vless.example.com", port: Int = 443): String {
        val fragment = URLEncoder.encode(remarks, Charsets.UTF_8.name()).replace("+", "%20")
        return "vless://12345678-1234-1234-1234-1234567890ab@$host:$port?type=tcp&encryption=none#$fragment"
    }

    private fun v2raynLine(remarks: String): String {
        val json = """{"ConfigType":5,"ConfigVersion":4,"Remarks":"$remarks","Address":"v2n.example.com","Port":443,"Password":"12345678-1234-1234-1234-1234567890ab"}"""
        return "v2rayn://item/" + JavaBase64.getUrlEncoder().withoutPadding().encodeToString(json.toByteArray())
    }

    private fun customJsonArray(vararg remarksList: String): String =
        remarksList.joinToString(prefix = "[", postfix = "]") { remarks ->
            """{"remarks":"$remarks","inbounds":[],"outbounds":[{"tag":"proxy","protocol":"socks","settings":{"address":"custom.example.com","port":1080}}],"routing":{}}"""
        }

    private fun customOutboundJson(tag: String): String =
        """{"tag":"$tag","protocol":"vless","settings":{"vnext":[{"address":"out.example.com","port":443}]}}"""

    private fun seedGroup(
        subId: String,
        subItem: SubscriptionItem,
        profileIds: List<String>,
        selected: String? = profileIds.getOrNull(1),
        remarksById: Map<String, String> = emptyMap(),
    ): SubscriptionCache {
        subValues[subId] = JsonUtil.toJson(subItem)
        mainValues["SUB_SERVERS_$subId"] = JsonUtil.toJson(profileIds)
        if (selected != null) {
            mainValues["SELECTED_SERVER"] = selected
        }
        profileIds.forEach { guid ->
            val profile = ProfileItem.create(EConfigType.VLESS).apply {
                subscriptionId = subId
                remarks = remarksById[guid] ?: guid
                server = "old.example.com"
                serverPort = "443"
            }
            profileValues[guid] = JsonUtil.toJson(profile)
        }
        return SubscriptionCache(subId, subItem)
    }

    private fun assertExistingGroupUntouched(
        subId: String,
        expectedIds: List<String>,
        expectedSelected: String,
        expectedLastUpdated: Long,
    ) {
        assertEquals(expectedIds, MmkvManager.decodeServerList(subId))
        assertEquals(expectedSelected, MmkvManager.getSelectServer())
        expectedIds.forEach { guid ->
            assertNotNull(MmkvManager.decodeServerConfig(guid), "Expected preserved payload for $guid")
        }
        verify(MmkvTestStorage.profiles, never()).removeValuesForKeys(any())
        assertEquals(expectedLastUpdated, MmkvManager.decodeSubscription(subId)?.lastUpdated)
    }

    @Test
    fun zeroMatchPlainTextPreservesExistingProfilesOrderAndSelection() = withAndroidStubs {
        val sub = SubscriptionItem(
            remarks = "Работа",
            url = "https://example.com/sub",
            lastUpdated = 12345L,
            filterInclude = "LTE",
            filterExclude = "🇭🇰",
        )
        val cache = seedGroup("sub-a", sub, listOf("old-1", "old-2", "old-3"), selected = "old-2")
        val payload = listOf(vlessLink("HK 🇭🇰 LTE"), vlessLink("DE Basic")).joinToString("\n")

        val result = AngConfigManager.applySubscriptionUpdate(cache, payload)

        assertEquals(
            SubscriptionUpdateResult(
                filteredEmptyCount = 1,
                filteredEmptyGroups = listOf("Работа"),
            ),
            result,
        )
        assertExistingGroupUntouched("sub-a", listOf("old-1", "old-2", "old-3"), "old-2", 12345L)
    }

    @Test
    fun zeroMatchBase64PreservesExistingProfilesWithoutUnfilteredFallback() = withAndroidStubs {
        val sub = SubscriptionItem(
            remarks = "Работа",
            url = "https://example.com/sub",
            lastUpdated = 12345L,
            filterInclude = "LTE",
            filterExclude = "🇭🇰",
        )
        val cache = seedGroup("sub-a", sub, listOf("old-1", "old-2", "old-3"), selected = "old-2")
        val plain = listOf(vlessLink("HK 🇭🇰 LTE"), vlessLink("US Basic")).joinToString("\n")
        val base64Payload = JavaBase64.getEncoder().encodeToString(plain.toByteArray())

        val result = AngConfigManager.applySubscriptionUpdate(cache, base64Payload)

        assertEquals(
            SubscriptionUpdateResult(
                filteredEmptyCount = 1,
                filteredEmptyGroups = listOf("Работа"),
            ),
            result,
        )
        assertExistingGroupUntouched("sub-a", listOf("old-1", "old-2", "old-3"), "old-2", 12345L)
    }

    @Test
    fun invalidFormatAndInvalidRegexReturnFailureDistinctFromFilteredEmpty() = withAndroidStubs {
        val formatSub = SubscriptionItem(
            remarks = "Формат",
            url = "https://example.com/sub",
            lastUpdated = 111L,
            filterInclude = "LTE",
        )
        val formatCache = seedGroup("sub-f", formatSub, listOf("f-1", "f-2"), selected = "f-2")

        val formatResult = AngConfigManager.applySubscriptionUpdate(formatCache, "<html>error</html>")
        assertEquals(SubscriptionUpdateResult(failureCount = 1), formatResult)
        assertExistingGroupUntouched("sub-f", listOf("f-1", "f-2"), "f-2", 111L)

        val regexSub = SubscriptionItem(
            remarks = "Regex",
            url = "https://example.com/sub",
            lastUpdated = 222L,
            filter = "[unclosed",
            filterInclude = "LTE",
        )
        val regexCache = seedGroup("sub-r", regexSub, listOf("r-1", "r-2"), selected = "r-1")

        val regexResult = AngConfigManager.applySubscriptionUpdate(regexCache, vlessLink("DE LTE 01"))
        assertEquals(SubscriptionUpdateResult(failureCount = 1), regexResult)
        assertExistingGroupUntouched("sub-r", listOf("r-1", "r-2"), "r-1", 222L)
    }

    @Test
    fun successfulFilteredUpdateExcludesOldCandidateFromGroupAndAutoTiers() = withAndroidStubs {
        val sub = SubscriptionItem(
            remarks = "Основная",
            url = "https://example.com/sub",
            filterInclude = "LTE",
            filterExclude = "🇭🇰",
        )
        val cache = seedGroup(
            subId = "sub-a",
            subItem = sub,
            profileIds = listOf("old-keep", "old-hk-candidate"),
            selected = "old-hk-candidate",
            remarksById = mapOf(
                "old-keep" to "Old DE LTE",
                "old-hk-candidate" to "HK 🇭🇰 LTE",
            ),
        )
        val payload = listOf(
            vlessLink("DE LTE 01", "de.example.com"),
            vlessLink("HK 🇭🇰 LTE 02", "hk.example.com"),
            vlessLink("NL lte 03", "nl.example.com"),
            vlessLink("US Basic 04", "us.example.com"),
        ).joinToString("\n")

        val result = AngConfigManager.applySubscriptionUpdate(cache, payload)
        assertEquals(SubscriptionUpdateResult(configCount = 2, successCount = 1), result)

        val updatedIds = MmkvManager.decodeServerList("sub-a")
        val updatedRemarks = updatedIds.map { MmkvManager.decodeServerConfig(it)?.remarks }
        assertEquals(listOf("DE LTE 01", "NL lte 03"), updatedRemarks)
        assertFalse("old-hk-candidate" in updatedIds)
        assertNull(MmkvManager.decodeServerConfig("old-hk-candidate"))
        assertTrue(MmkvManager.getSelectServer() in updatedIds)

        val probedCandidates = mutableListOf<String>()
        val target = runBlocking {
            val policy = AutoTierPolicy()
            val groups = listOf(TierGroup("sub-a", updatedIds))
            policy.evaluate(updatedIds[0], groups, now = 0L) { guid, _ ->
                guid != updatedIds[0]
            }
            policy.evaluate(updatedIds[0], groups, now = 5_000L) { guid, _ ->
                if (guid != updatedIds[0]) {
                    probedCandidates.add(guid)
                    true
                } else {
                    false
                }
            }
        }
        assertEquals(listOf(updatedIds[1]), probedCandidates)
        assertEquals(updatedIds[1], target)
        assertFalse("old-hk-candidate" in probedCandidates)
    }

    @Test
    fun customJsonArraySupportsFilteringAndPreservesExistingOnZeroMatch() = withAndroidStubs {
        val sub = SubscriptionItem(
            remarks = "CustomArray",
            url = "https://example.com/sub",
            lastUpdated = 55L,
            filterInclude = "LTE",
            filterExclude = "🇭🇰",
        )
        val cache = seedGroup("sub-c", sub, listOf("c-old"), selected = "c-old")
        val payload = customJsonArray("DE LTE Custom", "HK 🇭🇰 LTE Custom")

        val updated = AngConfigManager.applySubscriptionUpdate(cache, payload)
        assertEquals(SubscriptionUpdateResult(configCount = 1, successCount = 1), updated)
        val ids = MmkvManager.decodeServerList("sub-c")
        assertEquals(listOf("DE LTE Custom"), ids.map { MmkvManager.decodeServerConfig(it)?.remarks })

        val noMatchSub = sub.copy(filterInclude = "JP", lastUpdated = 77L)
        subValues["sub-c"] = JsonUtil.toJson(noMatchSub)
        val currentSelection = MmkvManager.getSelectServer()!!
        Mockito.clearInvocations(MmkvTestStorage.profiles)

        val zeroMatch = AngConfigManager.applySubscriptionUpdate(SubscriptionCache("sub-c", noMatchSub), payload)
        assertEquals(
            SubscriptionUpdateResult(filteredEmptyCount = 1, filteredEmptyGroups = listOf("CustomArray")),
            zeroMatch,
        )
        assertExistingGroupUntouched("sub-c", ids, currentSelection, 77L)
    }

    @Test
    fun customOutboundJsonSupportsFilteringAndPreservesExistingOnZeroMatch() = withAndroidStubs {
        val sub = SubscriptionItem(
            remarks = "Outbound",
            url = "https://example.com/sub",
            lastUpdated = 88L,
            filterInclude = "LTE",
            filterExclude = "🇭🇰",
        )
        val cache = seedGroup("sub-o", sub, listOf("o-old"), selected = "o-old")

        val zeroMatch = AngConfigManager.applySubscriptionUpdate(cache, customOutboundJson("HK 🇭🇰 LTE"))
        assertEquals(
            SubscriptionUpdateResult(filteredEmptyCount = 1, filteredEmptyGroups = listOf("Outbound")),
            zeroMatch,
        )
        assertExistingGroupUntouched("sub-o", listOf("o-old"), "o-old", 88L)

        val matched = AngConfigManager.applySubscriptionUpdate(cache, customOutboundJson("DE LTE Outbound"))
        assertEquals(SubscriptionUpdateResult(configCount = 1, successCount = 1), matched)
        assertEquals(
            listOf("DE LTE Outbound"),
            MmkvManager.decodeServerList("sub-o").map { MmkvManager.decodeServerConfig(it)?.remarks },
        )
    }

    @Test
    fun v2raynLinesSupportFilteringAndPreserveExistingOnZeroMatch() = withAndroidStubs {
        val sub = SubscriptionItem(
            remarks = "V2N",
            url = "https://example.com/sub",
            lastUpdated = 99L,
            filterInclude = "LTE",
            filterExclude = "🇭🇰",
        )
        val cache = seedGroup("sub-v", sub, listOf("v-old"), selected = "v-old")
        val payload = listOf(v2raynLine("DE LTE V2N"), v2raynLine("HK 🇭🇰 LTE V2N")).joinToString("\n")

        val updated = AngConfigManager.applySubscriptionUpdate(cache, payload)
        assertEquals(SubscriptionUpdateResult(configCount = 1, successCount = 1), updated)
        val ids = MmkvManager.decodeServerList("sub-v")
        assertEquals(listOf("DE LTE V2N"), ids.map { MmkvManager.decodeServerConfig(it)?.remarks })

        val noMatchSub = sub.copy(filterInclude = "JP", lastUpdated = 100L)
        subValues["sub-v"] = JsonUtil.toJson(noMatchSub)
        val currentSelection = MmkvManager.getSelectServer()!!
        Mockito.clearInvocations(MmkvTestStorage.profiles)

        val zeroMatch = AngConfigManager.applySubscriptionUpdate(SubscriptionCache("sub-v", noMatchSub), payload)
        assertEquals(
            SubscriptionUpdateResult(filteredEmptyCount = 1, filteredEmptyGroups = listOf("V2N")),
            zeroMatch,
        )
        assertExistingGroupUntouched("sub-v", ids, currentSelection, 100L)
    }

    @Test
    fun wireguardConfSupportsFilteringAndPreservesExistingOnZeroMatch() = withAndroidStubs {
        val wgConf = """
            [Interface]
            PrivateKey = cHJpdmF0ZS1rZXktZm9yLXRlc3RzLW9ubHktMDAwMDAwMA=
            Address = 10.0.0.2/32
            [Peer]
            PublicKey = cHVibGljLWtleS1mb3ItdGVzdHMtb25seS0wMDAwMDAwMA==
            Endpoint = wg.example.com:51820
        """.trimIndent()
        val filteredSub = SubscriptionItem(
            remarks = "WG",
            url = "https://example.com/sub",
            lastUpdated = 33L,
            filterInclude = "LTE",
        )
        val cache = seedGroup("sub-w", filteredSub, listOf("w-old"), selected = "w-old")

        val zeroMatch = AngConfigManager.applySubscriptionUpdate(cache, wgConf)
        assertEquals(
            SubscriptionUpdateResult(filteredEmptyCount = 1, filteredEmptyGroups = listOf("WG")),
            zeroMatch,
        )
        assertExistingGroupUntouched("sub-w", listOf("w-old"), "w-old", 33L)

        val openSub = filteredSub.copy(filterInclude = "")
        subValues["sub-w"] = JsonUtil.toJson(openSub)
        val updated = AngConfigManager.applySubscriptionUpdate(SubscriptionCache("sub-w", openSub), wgConf)
        assertEquals(SubscriptionUpdateResult(configCount = 1, successCount = 1), updated)
        assertEquals(1, MmkvManager.decodeServerList("sub-w").size)
    }

    @Test
    fun manualImportOutsideSubscriptionRemainsUnchanged() = withAndroidStubs {
        val strictSub = SubscriptionItem(
            remarks = "Strict",
            url = "https://example.com/sub",
            filterInclude = "LTE",
            filterExclude = "🇭🇰",
        )
        seedGroup("sub-a", strictSub, listOf("old-1"), selected = "old-1")

        val (count, countSub) = AngConfigManager.importBatchConfig(vlessLink("HK 🇭🇰 LTE"), "", append = true)

        assertEquals(1 to 0, count to countSub)
        val defaultIds = MmkvManager.decodeServerList(DEFAULT_SUBSCRIPTION_ID)
        assertEquals(listOf("HK 🇭🇰 LTE"), defaultIds.map { MmkvManager.decodeServerConfig(it)?.remarks })
    }

    @Test
    fun legacySubscriptionJsonWithoutNewFieldsUpdatesNormally() = withAndroidStubs {
        val legacyJson = """{"remarks":"Legacy","url":"https://example.com/sub"}"""
        subValues["sub-l"] = legacyJson
        val legacySub = MmkvManager.decodeSubscription("sub-l")!!
        val payload = listOf(vlessLink("DE 01"), vlessLink("HK 🇭🇰 02")).joinToString("\n")

        val result = AngConfigManager.applySubscriptionUpdate(SubscriptionCache("sub-l", legacySub), payload)

        assertEquals(SubscriptionUpdateResult(configCount = 2, successCount = 1), result)
        assertEquals(2, MmkvManager.decodeServerList("sub-l").size)
    }

    @Test
    fun bulkUpdateSummaryIncludesGroupWithZeroFilterMatches() = withAndroidStubs {
        val okSub = SubscriptionItem(remarks = "Основная", url = "https://example.com/ok")
        val emptySub = SubscriptionItem(
            remarks = "Резерв",
            url = "https://example.com/empty",
            lastUpdated = 500L,
            filterInclude = "LTE",
            filterExclude = "🇭🇰",
        )
        val okCache = seedGroup("sub-ok", okSub, listOf("ok-old"), selected = "ok-old")
        val emptyCache = seedGroup("sub-empty", emptySub, listOf("e-old-1", "e-old-2"), selected = "e-old-2")

        val okResult = AngConfigManager.applySubscriptionUpdate(
            okCache,
            listOf(vlessLink("DE 01"), vlessLink("NL 02")).joinToString("\n"),
        )
        Mockito.clearInvocations(MmkvTestStorage.profiles)
        val emptyResult = AngConfigManager.applySubscriptionUpdate(
            emptyCache,
            vlessLink("HK 🇭🇰 LTE"),
        )
        val combined = okResult + emptyResult

        assertEquals(2, combined.configCount)
        assertEquals(1, combined.successCount)
        assertEquals(1, combined.filteredEmptyCount)
        assertEquals(listOf("Резерв"), combined.filteredEmptyGroups)
        assertExistingGroupUntouched("sub-empty", listOf("e-old-1", "e-old-2"), "e-old-2", 500L)

        val message = formatSubscriptionUpdateMessage(
            result = combined,
            noSubscriptionsText = { "Нет подписок" },
            updatedConfigsText = { count -> "Обновлено профилей: $count" },
            summaryText = { c, s, f, sk -> "Обновлено профилей: $c (успешно: $s, ошибки: $f, пропущено: $sk)" },
            filteredEmptyText = { "По фильтрам ничего не найдено. Текущие конфигурации сохранены" },
            filteredEmptyForGroupsText = { groups ->
                "$groups: По фильтрам ничего не найдено. Текущие конфигурации сохранены"
            },
        )
        assertEquals(
            "Обновлено профилей: 2 (успешно: 1, ошибки: 0, пропущено: 0)\n" +
                "Резерв: По фильтрам ничего не найдено. Текущие конфигурации сохранены",
            message,
        )
    }

    @Test
    fun legacyJsonSubscriptionWithRegexAndEmptyNewFieldsKeepsBothProfiles() = withAndroidStubs {
        val legacyJson = """{"remarks":"OldJson","url":"https://example.com/sub","filter":"^DE"}"""
        subValues["sub-lj"] = legacyJson
        val legacySub = MmkvManager.decodeSubscription("sub-lj")!!
        val payload = customJsonArray("DE", "HK")

        val result = AngConfigManager.applySubscriptionUpdate(SubscriptionCache("sub-lj", legacySub), payload)

        assertEquals(SubscriptionUpdateResult(configCount = 2, successCount = 1), result)
        val remarks = MmkvManager.decodeServerList("sub-lj").map { MmkvManager.decodeServerConfig(it)?.remarks }
        assertEquals(listOf("DE", "HK"), remarks)
    }

    @Test
    fun legacyV2raynSubscriptionWithRegexAndEmptyNewFieldsKeepsBothProfiles() = withAndroidStubs {
        val legacyJson = """{"remarks":"OldV2N","url":"https://example.com/sub","filter":"^DE"}"""
        subValues["sub-lv"] = legacyJson
        val legacySub = MmkvManager.decodeSubscription("sub-lv")!!
        val payload = listOf(v2raynLine("DE"), v2raynLine("HK")).joinToString("\n")

        val result = AngConfigManager.applySubscriptionUpdate(SubscriptionCache("sub-lv", legacySub), payload)

        assertEquals(SubscriptionUpdateResult(configCount = 2, successCount = 1), result)
        val remarks = MmkvManager.decodeServerList("sub-lv").map { MmkvManager.decodeServerConfig(it)?.remarks }
        assertEquals(listOf("DE", "HK"), remarks)
    }

    @Test
    fun standardLinksWithRegexAndEmptyNewFieldsFilterByRegexOnly() = withAndroidStubs {
        val legacyJson = """{"remarks":"OldLinks","url":"https://example.com/sub","filter":"^DE"}"""
        subValues["sub-ll"] = legacyJson
        val legacySub = MmkvManager.decodeSubscription("sub-ll")!!
        val payload = listOf(vlessLink("DE", "de.example.com"), vlessLink("HK", "hk.example.com")).joinToString("\n")

        val result = AngConfigManager.applySubscriptionUpdate(SubscriptionCache("sub-ll", legacySub), payload)

        assertEquals(SubscriptionUpdateResult(configCount = 1, successCount = 1), result)
        val remarks = MmkvManager.decodeServerList("sub-ll").map { MmkvManager.decodeServerConfig(it)?.remarks }
        assertEquals(listOf("DE"), remarks)
    }

    @Test
    fun mixedListPreservesLegacyRegexScopeAndAppliesNewFieldsToAllFormats() = withAndroidStubs {
        val regexOnlySub = SubscriptionItem(
            remarks = "MixedRegex",
            url = "https://example.com/sub",
            filter = "^DE",
        )
        subValues["sub-mr"] = JsonUtil.toJson(regexOnlySub)
        val regexOnlyPayload = listOf(
            vlessLink("DE Link", "de.example.com"),
            vlessLink("HK Link", "hk.example.com"),
            v2raynLine("DE V2N"),
            v2raynLine("HK V2N"),
        ).joinToString("\n")

        val regexOnlyResult = AngConfigManager.applySubscriptionUpdate(
            SubscriptionCache("sub-mr", regexOnlySub),
            regexOnlyPayload,
        )
        assertEquals(SubscriptionUpdateResult(configCount = 3, successCount = 1), regexOnlyResult)
        val regexOnlyRemarks = MmkvManager.decodeServerList("sub-mr").map {
            MmkvManager.decodeServerConfig(it)?.remarks
        }
        assertEquals(setOf("DE Link", "DE V2N", "HK V2N"), regexOnlyRemarks.toSet())

        val combinedSub = SubscriptionItem(
            remarks = "MixedCombined",
            url = "https://example.com/sub",
            filter = "^DE",
            filterInclude = "LTE",
            filterExclude = "🇭🇰",
        )
        subValues["sub-mc"] = JsonUtil.toJson(combinedSub)
        val combinedPayload = listOf(
            vlessLink("DE LTE", "de1.example.com"),
            vlessLink("HK LTE", "hk1.example.com"),
            vlessLink("DE 🇭🇰 LTE", "hk2.example.com"),
            v2raynLine("HK LTE V2N"),
            v2raynLine("HK 🇭🇰 LTE V2N"),
            v2raynLine("DE Basic V2N"),
        ).joinToString("\n")

        val combinedResult = AngConfigManager.applySubscriptionUpdate(
            SubscriptionCache("sub-mc", combinedSub),
            combinedPayload,
        )
        assertEquals(SubscriptionUpdateResult(configCount = 2, successCount = 1), combinedResult)
        val combinedRemarks = MmkvManager.decodeServerList("sub-mc").map {
            MmkvManager.decodeServerConfig(it)?.remarks
        }
        assertEquals(setOf("DE LTE", "HK LTE V2N"), combinedRemarks.toSet())
    }

    @Test
    fun jsonAndV2raynApplyNewLiteralFieldsIndependentlyOfRegexAndInvalidRegex() = withAndroidStubs {
        val jsonPayload = customJsonArray("DE LTE", "HK LTE", "HK 🇭🇰 LTE", "DE Basic")
        val regexAndLiteralSub = SubscriptionItem(
            remarks = "JsonCombo",
            url = "https://example.com/sub",
            filter = "^DE",
            filterInclude = "LTE",
            filterExclude = "🇭🇰",
        )
        subValues["sub-jc"] = JsonUtil.toJson(regexAndLiteralSub)
        val jsonComboResult = AngConfigManager.applySubscriptionUpdate(
            SubscriptionCache("sub-jc", regexAndLiteralSub),
            jsonPayload,
        )
        assertEquals(SubscriptionUpdateResult(configCount = 2, successCount = 1), jsonComboResult)
        assertEquals(
            setOf("DE LTE", "HK LTE"),
            MmkvManager.decodeServerList("sub-jc").map { MmkvManager.decodeServerConfig(it)?.remarks }.toSet(),
        )

        val brokenRegexJsonSub = SubscriptionItem(
            remarks = "JsonBrokenRegex",
            url = "https://example.com/sub",
            lastUpdated = 700L,
            filter = "[unclosed",
            filterInclude = "LTE",
            filterExclude = "🇭🇰",
        )
        val brokenJsonCache = seedGroup("sub-jb", brokenRegexJsonSub, listOf("jb-old"), selected = "jb-old")
        val brokenJsonUpdated = AngConfigManager.applySubscriptionUpdate(
            brokenJsonCache,
            customJsonArray("DE LTE", "HK 🇭🇰 LTE"),
        )
        assertEquals(SubscriptionUpdateResult(configCount = 1, successCount = 1), brokenJsonUpdated)
        assertEquals(
            listOf("DE LTE"),
            MmkvManager.decodeServerList("sub-jb").map { MmkvManager.decodeServerConfig(it)?.remarks },
        )

        val brokenRegexJsonEmptySub = brokenRegexJsonSub.copy(filterInclude = "JP", lastUpdated = 701L)
        subValues["sub-jbe"] = JsonUtil.toJson(brokenRegexJsonEmptySub)
        val brokenJsonEmptyCache = seedGroup("sub-jbe", brokenRegexJsonEmptySub, listOf("jbe-old"), selected = "jbe-old")
        Mockito.clearInvocations(MmkvTestStorage.profiles)
        val brokenJsonEmpty = AngConfigManager.applySubscriptionUpdate(
            brokenJsonEmptyCache,
            customJsonArray("DE LTE", "HK 🇭🇰 LTE"),
        )
        assertEquals(
            SubscriptionUpdateResult(filteredEmptyCount = 1, filteredEmptyGroups = listOf("JsonBrokenRegex")),
            brokenJsonEmpty,
        )
        assertExistingGroupUntouched("sub-jbe", listOf("jbe-old"), "jbe-old", 701L)

        val brokenRegexV2nSub = SubscriptionItem(
            remarks = "V2NBrokenRegex",
            url = "https://example.com/sub",
            filter = "[unclosed",
            filterInclude = "LTE",
            filterExclude = "🇭🇰",
        )
        subValues["sub-vb"] = JsonUtil.toJson(brokenRegexV2nSub)
        val brokenV2nUpdated = AngConfigManager.applySubscriptionUpdate(
            SubscriptionCache("sub-vb", brokenRegexV2nSub),
            listOf(v2raynLine("DE LTE V2N"), v2raynLine("HK 🇭🇰 LTE V2N")).joinToString("\n"),
        )
        assertEquals(SubscriptionUpdateResult(configCount = 1, successCount = 1), brokenV2nUpdated)
        assertEquals(
            listOf("DE LTE V2N"),
            MmkvManager.decodeServerList("sub-vb").map { MmkvManager.decodeServerConfig(it)?.remarks },
        )

        val mixedBrokenSub = SubscriptionItem(
            remarks = "MixedBroken",
            url = "https://example.com/sub",
            lastUpdated = 800L,
            filter = "[unclosed",
            filterInclude = "LTE",
        )
        subValues["sub-mb"] = JsonUtil.toJson(mixedBrokenSub)
        val mixedBrokenUpdated = AngConfigManager.applySubscriptionUpdate(
            SubscriptionCache("sub-mb", mixedBrokenSub),
            listOf(vlessLink("DE LTE"), v2raynLine("HK LTE V2N")).joinToString("\n"),
        )
        assertEquals(SubscriptionUpdateResult(configCount = 1, successCount = 1), mixedBrokenUpdated)
        assertEquals(
            listOf("HK LTE V2N"),
            MmkvManager.decodeServerList("sub-mb").map { MmkvManager.decodeServerConfig(it)?.remarks },
        )

        val mixedBrokenZeroSub = mixedBrokenSub.copy(filterInclude = "JP", lastUpdated = 801L)
        val mixedBrokenZeroCache = seedGroup("sub-mbz", mixedBrokenZeroSub, listOf("mbz-old"), selected = "mbz-old")
        Mockito.clearInvocations(MmkvTestStorage.profiles)
        val mixedBrokenZero = AngConfigManager.applySubscriptionUpdate(
            mixedBrokenZeroCache,
            listOf(vlessLink("DE LTE"), v2raynLine("HK LTE V2N")).joinToString("\n"),
        )
        assertEquals(SubscriptionUpdateResult(failureCount = 1), mixedBrokenZero)
        assertExistingGroupUntouched("sub-mbz", listOf("mbz-old"), "mbz-old", 801L)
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
