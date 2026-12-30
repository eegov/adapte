package com.v2ray.ang.ui.mobile.main

import com.v2ray.ang.ui.mobile.main.component.ServerRowUiModel
import com.v2ray.ang.ui.mobile.main.component.nameWithoutFlagIfDrawn
import java.text.Collator
import java.util.Locale

/** Display-only server list sort modes. [DEFAULT] preserves provider/manual group order. */
enum class ServerSortMode {
    DEFAULT,
    LATENCY,
    NAME,
    COUNTRY,
}

/**
 * Computes the display order of [rows] strictly from in-memory row data (zero MMKV reads).
 *
 * - [ServerSortMode.DEFAULT] returns the original list as-is.
 * - [ServerSortMode.LATENCY] places reachable servers (`testDelayMillis > 0`) first, ordered by
 *   latency (flipped when [reversed]), keeping untested (`0`) and failed (`< 0`) rows at the end.
 * - [ServerSortMode.NAME] sorts by clean name without leading flag emoji using [locale] collation.
 * - [ServerSortMode.COUNTRY] groups by localized country display name for [ServerRowUiModel.flagCode]
 *   (servers without a country code always remain last), with localized name tie-breaks inside each country.
 */
internal fun sortServerRows(
    rows: List<ServerRowUiModel>,
    mode: ServerSortMode,
    reversed: Boolean,
    locale: Locale = Locale.getDefault(),
): List<ServerRowUiModel> {
    if (mode == ServerSortMode.DEFAULT || rows.size <= 1) return rows

    val collator = Collator.getInstance(locale).apply { strength = Collator.PRIMARY }
    val dir = if (reversed) -1 else 1
    val cleanNames = HashMap<String, String>(rows.size)
    fun cleanName(row: ServerRowUiModel): String =
        cleanNames.getOrPut(row.guid) { nameWithoutFlagIfDrawn(row.remarks) }

    return when (mode) {
        ServerSortMode.DEFAULT -> rows

        ServerSortMode.LATENCY -> rows.sortedWith { a, b ->
            val aOk = a.testDelayMillis > 0L
            val bOk = b.testDelayMillis > 0L
            when {
                aOk && bOk -> {
                    val cmp = a.testDelayMillis.compareTo(b.testDelayMillis) * dir
                    if (cmp != 0) cmp else collator.compare(cleanName(a), cleanName(b))
                }
                aOk -> -1
                bOk -> 1
                else -> {
                    // Untested (0) before failed (< 0) when both have no positive latency.
                    val aUntested = a.testDelayMillis == 0L
                    val bUntested = b.testDelayMillis == 0L
                    when {
                        aUntested && !bUntested -> -1
                        !aUntested && bUntested -> 1
                        else -> collator.compare(cleanName(a), cleanName(b))
                    }
                }
            }
        }

        ServerSortMode.NAME -> rows.sortedWith { a, b ->
            val cmp = collator.compare(cleanName(a), cleanName(b)) * dir
            if (cmp != 0) cmp else a.guid.compareTo(b.guid)
        }

        ServerSortMode.COUNTRY -> {
            val countryCache = HashMap<String, String>()
            fun countryLabel(code: String): String = countryCache.getOrPut(code) {
                runCatching {
                    Locale.Builder().setRegion(code).build().getDisplayCountry(locale)
                }.getOrNull()?.takeIf { it.isNotBlank() } ?: code
            }
            rows.sortedWith { a, b ->
                val ca = a.flagCode
                val cb = b.flagCode
                when {
                    ca != null && cb != null -> {
                        val cmp = collator.compare(countryLabel(ca), countryLabel(cb)) * dir
                        if (cmp != 0) cmp else collator.compare(cleanName(a), cleanName(b))
                    }
                    ca != null -> -1
                    cb != null -> 1
                    else -> collator.compare(cleanName(a), cleanName(b))
                }
            }
        }
    }
}
