package com.v2ray.ang.handler

import com.v2ray.ang.dto.entities.SubscriptionItem
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SubscriptionNameFilterLinesTest {

    private fun compile(include: String? = "", exclude: String? = "", regex: String? = ""): SubscriptionNameFilter {
        val filter = SubscriptionNameFilter.compile(regexPattern = regex, include = include, exclude = exclude)
        assertNull(filter.regexError)
        return filter
    }

    private fun SubscriptionNameFilter.passing(vararg names: String, applyLegacyRegex: Boolean = true): List<String> =
        names.filter { matches(it, applyLegacyRegex) }

    @Test
    fun anyIncludeLineIsEnoughAndAnyExcludeLineWins() {
        val filter = compile(
            include = "LTE\n5G",
            exclude = "Россия\nБеларусь\nГонконг",
        )

        assertEquals(
            listOf("LTE Варшава", "5G Берлин"),
            filter.passing("LTE Варшава", "5G Берлин", "LTE Беларусь", "WiFi Париж", "5G Россия", "LTE Гонконг 5G"),
        )
    }

    @Test
    fun includeAndExcludeLinesIgnoreCaseIncludingCyrillic() {
        val filter = compile(include = "lte\n5g", exclude = "беларусь")

        assertEquals(
            listOf("LTE Варшава", "5G Берлин", "Lte гродно"),
            filter.passing("LTE Варшава", "5G Берлин", "Lte гродно", "LTE БЕЛАРУСЬ"),
        )
    }

    @Test
    fun crlfCrLfAndBlankLinesAreHandled() {
        assertEquals(listOf("LTE", "5G"), SubscriptionNameFilter.parseLines("LTE\r\n5G\r\n"))
        assertEquals(listOf("LTE", "5G"), SubscriptionNameFilter.parseLines("LTE\r5G"))
        assertEquals(listOf("LTE", "5G"), SubscriptionNameFilter.parseLines("\n  \nLTE\n\t\n\r\n5G\n \n"))
        assertEquals(emptyList<String>(), SubscriptionNameFilter.parseLines(" \r\n\t\n"))
        assertEquals(emptyList<String>(), SubscriptionNameFilter.parseLines(null))

        val crlf = compile(include = "LTE\r\n5G\r\n", exclude = "Беларусь\r\n")
        assertEquals(
            listOf("LTE Варшава", "5G Берлин"),
            crlf.passing("LTE Варшава", "5G Берлин", "LTE Беларусь", "WiFi Париж"),
        )
    }

    @Test
    fun blankOnlyFieldsDoNotRestrictSelection() {
        val filter = compile(include = "\n \r\n\t", exclude = "  \n")

        assertEquals(
            listOf("LTE Варшава", "WiFi Париж", ""),
            filter.passing("LTE Варшава", "WiFi Париж", ""),
        )
    }

    @Test
    fun phrasesWithSpacesAndCommasAreNotSplit() {
        val filter = compile(include = "Hong Kong, Premium\nNew York")

        assertEquals(
            listOf("Hong Kong, Premium 01", "new york 02"),
            filter.passing("Hong Kong, Premium 01", "new york 02", "Hong Kong Premium 03", "Premium 04", "Kong 05", "York 06"),
        )

        val exclude = compile(exclude = "Hong Kong, Premium")
        assertEquals(
            listOf("Hong Kong 01", "Premium 02"),
            exclude.passing("Hong Kong 01", "Premium 02", "HONG KONG, PREMIUM 03"),
        )
    }

    @Test
    fun flagsOnSeparateLinesMatchLiterallyWithoutAutomaticMapping() {
        val filter = compile(include = "🇩🇪\n🇵🇱", exclude = "🇭🇰")

        assertEquals(
            listOf("DE 🇩🇪 01", "Варшава 🇵🇱"),
            filter.passing("DE 🇩🇪 01", "Варшава 🇵🇱", "🇩🇪 🇭🇰 02", "Germany 03", "Польша 04"),
        )

        val byWord = compile(exclude = "Гонконг\nHong Kong")
        assertEquals(listOf("HK 🇭🇰 01"), byWord.passing("HK 🇭🇰 01", "Гонконг 02"))
    }

    @Test
    fun specialCharactersOnEachLineAreLiteral() {
        val filter = compile(include = "[VIP]\n(x2)\nA+B\n*\n?\n|\n\\\n^\n$\n.")

        assertEquals(
            listOf("DE [VIP]", "NL (x2)", "A+B 01", "star*", "q?", "a|b", "back\\slash", "^up", "us$", "v1.2"),
            filter.passing(
                "DE [VIP]", "NL (x2)", "A+B 01", "star*", "q?", "a|b", "back\\slash", "^up", "us$", "v1.2",
                "DE VIP", "NL x2", "AAB", "plain",
            ),
        )
    }

    @Test
    fun singleLineValuesKeepTheirPreviousMeaning() {
        val leadingSpace = compile(include = " LTE")
        assertEquals(listOf("DE LTE"), leadingSpace.passing("DE LTE", "LTE-DE", "DELTE"))

        val trailingSpace = compile(exclude = "HK ")
        assertEquals(listOf("HK", "HK-01"), trailingSpace.passing("HK", "HK-01", "HK 01"))

        val single = compile(include = "LTE", exclude = "🇭🇰")
        assertEquals(listOf("DE LTE", "nl lte"), single.passing("DE LTE", "nl lte", "HK 🇭🇰 LTE", "US Basic"))
    }

    @Test
    fun emptyNameIsDroppedOnlyWhenIncludeListIsSet() {
        assertFalse(compile(include = "LTE\n5G").matches(""))
        assertTrue(compile(exclude = "LTE\n5G").matches(""))
    }

    @Test
    fun legacyRegexStillAppliesOnlyWhereRequestedAlongsideLines() {
        val filter = compile(include = "LTE\n5G", exclude = "🇭🇰", regex = "^DE")

        assertEquals(listOf("DE LTE", "DE 5G"), filter.passing("DE LTE", "DE 5G", "NL 5G", "DE 🇭🇰 LTE", "DE WiFi"))
        assertEquals(
            listOf("DE LTE", "NL 5G"),
            filter.passing("DE LTE", "NL 5G", "NL 🇭🇰 LTE", "NL WiFi", applyLegacyRegex = false),
        )
    }

    @Test
    fun subscriptionItemWithMultiLineValuesCompilesTheSameAsExplicitArguments() {
        val item = SubscriptionItem(
            filter = "",
            filterInclude = "LTE\r\n5G\r\n",
            filterExclude = "Россия\nБеларусь\n\nГонконг",
        )
        val filter = SubscriptionNameFilter.compile(item)

        assertEquals(
            listOf("LTE Варшава", "5G Берлин"),
            filter.passing("LTE Варшава", "5G Берлин", "LTE Беларусь", "WiFi Париж"),
        )
    }
}
