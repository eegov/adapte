package com.v2ray.ang.handler

import com.v2ray.ang.dto.SubscriptionUpdateResult
import com.v2ray.ang.dto.entities.SubscriptionItem
import com.v2ray.ang.util.JsonUtil
import com.v2ray.ang.vm.formatSubscriptionUpdateMessage
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SubscriptionNameFilterTest {

    private fun compileValid(
        regex: String? = null,
        include: String? = null,
        exclude: String? = null,
    ): SubscriptionNameFilter {
        val compiled = SubscriptionNameFilter.compile(regexPattern = regex, include = include, exclude = exclude)
        assertNull(compiled.regexError, "Expected valid regex, got ${compiled.regexError}")
        return compiled
    }

    @Test
    fun includeLteAndExcludeHkFlagWorkTogetherCaseInsensitively() {
        val filter = compileValid(include = "LTE", exclude = "🇭🇰")

        assertTrue(filter.matches("DE LTE 01"))
        assertTrue(filter.matches("de lte 02"))
        assertFalse(filter.matches("🇭🇰 HK LTE"))
        assertFalse(filter.matches("LTE 🇭🇰 Mid"))
        assertFalse(filter.matches("DE Basic"))
    }

    @Test
    fun includeAloneRestrictsCaseInsensitively() {
        val filter = compileValid(include = "LTE")

        assertTrue(filter.matches("DE lte 01"))
        assertTrue(filter.matches("HK 🇭🇰 LTE"))
        assertFalse(filter.matches("DE Basic"))
        assertFalse(filter.matches(""))
    }

    @Test
    fun excludeAloneRemovesMatchingNamesIncludingFlagInMiddle() {
        val filter = compileValid(exclude = "🇭🇰")

        assertTrue(filter.matches("DE LTE 01"))
        assertTrue(filter.matches(""))
        assertFalse(filter.matches("DE 🇭🇰 LTE"))
        assertFalse(filter.matches("🇭🇰 HK 01"))
    }

    @Test
    fun emptyNullAndBlankFiltersDoNotRestrictSelection() {
        for (value in listOf(null, "", "   ")) {
            val filter = compileValid(regex = value, include = value, exclude = value)
            assertTrue(filter.matches("DE LTE 01"))
            assertTrue(filter.matches("HK 🇭🇰 LTE"))
            assertTrue(filter.matches(""))
        }
    }

    @Test
    fun literalRegexMetacharactersMatchLiterallyWithoutRegexInterpretation() {
        val dotFilter = compileValid(include = "v1.2")
        assertTrue(dotFilter.matches("Node v1.2 EU"))
        assertFalse(dotFilter.matches("Node v1X2 EU"))

        val plusFilter = compileValid(include = "LTE+")
        assertTrue(plusFilter.matches("DE lte+ 01"))
        assertFalse(plusFilter.matches("DE LTE 01"))

        val bracketFilter = compileValid(include = "[VIP]")
        assertTrue(bracketFilter.matches("DE [vip] Node"))
        assertFalse(bracketFilter.matches("DE V Node"))

        val parenFilter = compileValid(include = "(eu")
        assertTrue(parenFilter.matches("Fast (EU) 01"))
        assertFalse(parenFilter.matches("Fast EU 01"))

        val combinedMeta = compileValid(include = ".+[(")
        assertTrue(combinedMeta.matches("Test .+[("))
        assertFalse(combinedMeta.matches("Test a"))

        val excludeMeta = compileValid(exclude = "[test+")
        assertFalse(excludeMeta.matches("Node [TEST+ 1"))
        assertTrue(excludeMeta.matches("Node t 1"))
    }

    @Test
    fun legacyRegexAlonePreservesExistingSemantics() {
        val filter = compileValid(regex = "^DE\\s+LTE")

        assertTrue(filter.matches("DE LTE 01"))
        assertFalse(filter.matches("NL LTE 01"))
        // Existing behavior keeps profiles with empty remarks when only legacy regex is set.
        assertTrue(filter.matches(""))
    }

    @Test
    fun legacyRegexAndNewLiteralFiltersApplyTogether() {
        val filter = compileValid(regex = "^(DE|HK)", include = "LTE", exclude = "🇭🇰")

        assertTrue(filter.matches("DE LTE 01"))
        assertFalse(filter.matches("DE Basic 01"))
        assertFalse(filter.matches("HK 🇭🇰 LTE"))
        assertFalse(filter.matches("NL LTE 01"))
        assertTrue(compileValid(regex = "DE", include = "LTE").matches("DE LTE"))
        assertFalse(compileValid(regex = "DE", include = "LTE").matches(""))
    }

    @Test
    fun alternativeFormatsSkipLegacyRegexWhileEnforcingLiteralFilters() {
        val filter = compileValid(regex = "^DE", include = "LTE", exclude = "🇭🇰")

        assertFalse(filter.matches("HK LTE", applyLegacyRegex = true))
        assertTrue(filter.matches("HK LTE", applyLegacyRegex = false))
        assertFalse(filter.matches("HK 🇭🇰 LTE", applyLegacyRegex = false))
        assertFalse(filter.matches("DE Basic", applyLegacyRegex = false))
    }

    @Test
    fun invalidLegacyRegexOnlyAffectsNonEmptyStandardLinks() {
        val filter = SubscriptionNameFilter.compile(regexPattern = "[unclosed", include = "LTE", exclude = "🇭🇰")
        assertNotNull(filter.regexError)

        assertTrue(filter.hasInvalidRegexFor("DE LTE", applyLegacyRegex = true))
        assertFalse(filter.matches("DE LTE", applyLegacyRegex = true))

        assertFalse(filter.hasInvalidRegexFor("", applyLegacyRegex = true))
        assertFalse(filter.hasInvalidRegexFor("DE LTE", applyLegacyRegex = false))
        assertTrue(filter.matches("DE LTE", applyLegacyRegex = false))
        assertFalse(filter.matches("HK 🇭🇰 LTE", applyLegacyRegex = false))
        assertFalse(filter.matches("DE Basic", applyLegacyRegex = false))
    }

    @Test
    fun legacySubscriptionJsonDeserializesAndCompilesWithEmptyNewFilters() {
        val defaults = SubscriptionItem()
        assertEquals("", defaults.filterInclude)
        assertEquals("", defaults.filterExclude)

        val legacySub = JsonUtil.fromJson(
            """{"remarks":"Old","url":"https://example.com/sub","filter":"^DE"}""",
            SubscriptionItem::class.java,
        )!!
        assertEquals("", legacySub.filterInclude)
        assertEquals("", legacySub.filterExclude)
        val legacyFilter = SubscriptionNameFilter.compile(legacySub)
        assertNull(legacyFilter.regexError)
        assertTrue(legacyFilter.matches("DE Node"))
        assertFalse(legacyFilter.matches("US Node"))
        assertTrue(legacyFilter.matches("US Node", applyLegacyRegex = false))

        val explicitNullSub = JsonUtil.fromJson(
            """{"remarks":"Nulls","url":"https://example.com/sub","filterInclude":null,"filterExclude":null}""",
            SubscriptionItem::class.java,
        )!!
        val nullFilter = SubscriptionNameFilter.compile(explicitNullSub)
        assertNull(nullFilter.regexError)
        assertTrue(nullFilter.matches("Any Node"))
    }

    @Test
    fun subscriptionUpdateResultAggregatesFilteredEmptyFields() {
        val first = SubscriptionUpdateResult(configCount = 2, successCount = 1)
        val second = SubscriptionUpdateResult(filteredEmptyCount = 1, filteredEmptyGroups = listOf("Работа"))
        val third = SubscriptionUpdateResult(
            failureCount = 1,
            skipCount = 1,
            filteredEmptyCount = 1,
            filteredEmptyGroups = listOf("Резерв"),
        )

        val combined = first + second + third
        assertEquals(2, combined.configCount)
        assertEquals(1, combined.successCount)
        assertEquals(1, combined.failureCount)
        assertEquals(1, combined.skipCount)
        assertEquals(2, combined.filteredEmptyCount)
        assertEquals(listOf("Работа", "Резерв"), combined.filteredEmptyGroups)
    }

    @Test
    fun formatSubscriptionUpdateMessageCoversSingleAndBulkOutcomes() {
        val emptyMsg = "По фильтрам ничего не найдено. Текущие конфигурации сохранены"
        fun format(result: SubscriptionUpdateResult): String = formatSubscriptionUpdateMessage(
            result = result,
            noSubscriptionsText = { "Нет подписок" },
            updatedConfigsText = { count -> "Обновлено профилей: $count" },
            summaryText = { c, s, f, sk -> "Обновлено профилей: $c (успешно: $s, ошибки: $f, пропущено: $sk)" },
            filteredEmptyText = { emptyMsg },
            filteredEmptyForGroupsText = { groups -> "$groups: $emptyMsg" },
        )

        assertEquals("Нет подписок", format(SubscriptionUpdateResult()))
        assertEquals(
            "Обновлено профилей: 3",
            format(SubscriptionUpdateResult(configCount = 3, successCount = 1)),
        )
        assertEquals(
            "Работа: $emptyMsg",
            format(SubscriptionUpdateResult(filteredEmptyCount = 1, filteredEmptyGroups = listOf("Работа"))),
        )
        assertEquals(
            emptyMsg,
            format(SubscriptionUpdateResult(filteredEmptyCount = 1)),
        )
        assertEquals(
            "Работа, Резерв: $emptyMsg",
            format(
                SubscriptionUpdateResult(
                    filteredEmptyCount = 2,
                    filteredEmptyGroups = listOf("Работа", "Резерв"),
                )
            ),
        )
        assertEquals(
            "Обновлено профилей: 2 (успешно: 1, ошибки: 0, пропущено: 0)\nРезерв: $emptyMsg",
            format(
                SubscriptionUpdateResult(
                    configCount = 2,
                    successCount = 1,
                    filteredEmptyCount = 1,
                    filteredEmptyGroups = listOf("Резерв"),
                )
            ),
        )
        assertEquals(
            "Обновлено профилей: 2 (успешно: 1, ошибки: 1, пропущено: 1)\nРезерв: $emptyMsg",
            format(
                SubscriptionUpdateResult(
                    configCount = 2,
                    successCount = 1,
                    failureCount = 1,
                    skipCount = 1,
                    filteredEmptyCount = 1,
                    filteredEmptyGroups = listOf("Резерв"),
                )
            ),
        )
    }
}
