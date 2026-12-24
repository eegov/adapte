package com.v2ray.ang.handler

import com.v2ray.ang.dto.entities.SubscriptionItem
import com.v2ray.ang.extension.isNotNullEmpty
import java.util.regex.PatternSyntaxException

internal class SubscriptionNameFilter private constructor(
    private val regex: Regex?,
    val regexError: PatternSyntaxException?,
    private val include: List<String>,
    private val exclude: List<String>,
) {
    fun matches(remarks: String, applyLegacyRegex: Boolean = true): Boolean {
        if (applyLegacyRegex && remarks.isNotNullEmpty()) {
            if (regexError != null) {
                return false
            }
            if (regex != null && !regex.containsMatchIn(remarks)) {
                return false
            }
        }
        if (exclude.any { remarks.contains(it, ignoreCase = true) }) {
            return false
        }
        if (include.isNotEmpty() && include.none { remarks.contains(it, ignoreCase = true) }) {
            return false
        }
        return true
    }

    fun hasInvalidRegexFor(remarks: String, applyLegacyRegex: Boolean): Boolean =
        applyLegacyRegex && regexError != null && remarks.isNotNullEmpty()

    companion object {
        val ALLOW_ALL = SubscriptionNameFilter(
            regex = null,
            regexError = null,
            include = emptyList(),
            exclude = emptyList(),
        )

        /**
         * Splits a "Contains" or "Does not contain" value into literal phrases, one per line.
         * CRLF, CR and LF end a line. Blank lines are skipped. A line is kept as typed, without
         * trimming or splitting on commas or spaces, so a single-line value keeps its old meaning.
         */
        fun parseLines(value: String?): List<String> =
            value.orEmpty().lines().filterNot { it.isBlank() }

        fun compile(subItem: SubscriptionItem?): SubscriptionNameFilter {
            if (subItem == null) return ALLOW_ALL
            return compile(
                regexPattern = subItem.filter,
                include = subItem.filterInclude,
                exclude = subItem.filterExclude,
            )
        }

        fun compile(
            regexPattern: String?,
            include: String?,
            exclude: String?,
        ): SubscriptionNameFilter {
            var compiledRegex: Regex? = null
            var regexError: PatternSyntaxException? = null
            if (regexPattern.isNotNullEmpty()) {
                try {
                    compiledRegex = Regex(pattern = regexPattern.orEmpty())
                } catch (e: PatternSyntaxException) {
                    regexError = e
                }
            }
            return SubscriptionNameFilter(
                regex = compiledRegex,
                regexError = regexError,
                include = parseLines(include),
                exclude = parseLines(exclude),
            )
        }
    }
}
