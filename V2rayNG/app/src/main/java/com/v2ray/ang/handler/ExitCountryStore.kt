package com.v2ray.ang.handler

import com.google.gson.JsonParser
import com.v2ray.ang.dto.entities.ProfileEntry
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.extension.isComplexType
import com.v2ray.ang.util.CountryFlag
import com.v2ray.ang.util.JsonUtil
import java.security.MessageDigest
import java.util.Locale

internal data class ExitCountryRecord(
    val countryCode: String,
    val updatedAtMs: Long,
)

/**
 * Per-batch cache for resolving subscription `nextProfile` and chain hop identities without
 * re-reading MMKV for every server in a group. Uses `containsKey` so `null` values are cached too.
 */
internal class ExitCountryBatchResolver(
    private val decodeSub: (String) -> String? = { MmkvManager.decodeSubscription(it)?.nextProfile },
    private val resolveEntryByRemarks: (String) -> ProfileEntry? = { SettingsManager.getProfileEntryViaRemarks(it) },
    private val decodeRaw: (String) -> String? = { MmkvManager.decodeServerRaw(it) },
) {
    private val nextProfileBySub = HashMap<String, String?>()
    private val entryByRemarks = HashMap<String, ProfileEntry?>()

    fun nextProfile(subscriptionId: String): String? {
        if (subscriptionId.isEmpty()) return null
        if (nextProfileBySub.containsKey(subscriptionId)) return nextProfileBySub[subscriptionId]
        return decodeSub(subscriptionId).also { nextProfileBySub[subscriptionId] = it }
    }

    fun resolveByRemarks(remarks: String): ProfileEntry? {
        if (remarks.isEmpty()) return null
        if (entryByRemarks.containsKey(remarks)) return entryByRemarks[remarks]
        return resolveEntryByRemarks(remarks).also { entryByRemarks[remarks] = it }
    }

    fun rawConfig(guid: String): String? = decodeRaw(guid)
}

/**
 * Remembers the exit country detected through a server's VPN tunnel.
 *
 * Records are keyed by a SHA-256 digest of the server's connection identity (including resolved
 * chain hop endpoints for `PROXYCHAIN` and subscription `nextProfile`) rather than its GUID,
 * so subscription updates keep known countries for unchanged servers while endpoint or chain edits
 * invalidate them immediately. A flag in the server's name always takes precedence over a detected country.
 */
internal object ExitCountryStore {
    internal const val TTL_MS: Long = 7L * 24L * 60L * 60L * 1000L
    internal const val MAX_ENTRIES: Int = 512

    private val NON_COUNTRY_CODES = setOf("AA", "XX", "ZZ")

    /**
     * Resolves the country code to display for [remarks]: a flag emoji in [remarks] always wins,
     * falling back to a valid [detectedCountry] when the name has none.
     */
    fun resolveFlagCode(remarks: String, detectedCountry: String?): String? =
        CountryFlag.countryCode(remarks) ?: normalizeCountryCode(detectedCountry)

    /**
     * Validates and normalizes an ISO 3166-1 alpha-2 country code.
     * Rejects non-2-letter strings and user-assigned placeholder codes (such as Cloudflare's "XX").
     */
    fun normalizeCountryCode(raw: String?): String? {
        val code = raw?.trim()?.uppercase(Locale.ROOT) ?: return null
        if (code.length != 2 || code.any { it !in 'A'..'Z' }) return null
        if (code in NON_COUNTRY_CODES) return null
        val first = code[0]
        val second = code[1]
        if (first == 'Q' && second in 'M'..'Z') return null
        if (first == 'X' && second != 'K') return null
        return code
    }

    /**
     * Extracts a valid 2-letter country code from an IP geolocation JSON payload.
     * Prefers explicit code fields over full country names so responses like ip-api.com work.
     */
    fun parseCountryCode(jsonBody: String?): String? {
        if (jsonBody.isNullOrBlank()) return null
        val root = runCatching { JsonParser.parseString(jsonBody) }
            .getOrNull()?.takeIf { it.isJsonObject }?.asJsonObject ?: return null

        fun stringField(obj: com.google.gson.JsonObject?, key: String): String? =
            obj?.get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString

        val location = root.get("location")?.takeIf { it.isJsonObject }?.asJsonObject
        val candidates = listOf(
            stringField(root, "country_code"),
            stringField(root, "countryCode"),
            stringField(location, "country_code"),
            stringField(location, "countryCode"),
            stringField(root, "country_iso"),
            stringField(root, "countryIso"),
            stringField(root, "country"),
        )
        return candidates.firstNotNullOfOrNull(::normalizeCountryCode)
    }

    fun isFresh(record: ExitCountryRecord?, nowMs: Long): Boolean {
        if (record == null) return false
        if (normalizeCountryCode(record.countryCode) == null) return false
        val age = nowMs - record.updatedAtMs
        return age in 0 until TTL_MS
    }

    /**
     * Returns true when the server has no flag in its name, can have a stable identity key,
     * and either has no cached exit country or its cached entry is older than [TTL_MS].
     */
    fun shouldLookup(
        profile: ProfileItem,
        cached: ExitCountryRecord?,
        nowMs: Long,
        nextProfile: String? = null,
        rawConfig: String? = null,
        chainIdentities: List<String>? = null,
    ): Boolean {
        if (CountryFlag.countryCode(profile.remarks) != null) return false
        if (serverKey(profile, nextProfile, rawConfig, chainIdentities) == null) return false
        return !isFresh(cached, nowMs)
    }

    /**
     * Computes a deterministic, secret-free key for [profile]'s exit path, or null for types
     * without a single stable exit (policy groups or custom configs without stored raw JSON).
     */
    fun serverKey(
        profile: ProfileItem,
        nextProfile: String? = null,
        rawConfig: String? = null,
        chainIdentities: List<String>? = null,
    ): String? {
        if (profile.configType == EConfigType.POLICYGROUP) return null
        val rawPart = if (profile.configType == EConfigType.CUSTOM || profile.configType == EConfigType.CUSTOM_OUTBOUND) {
            rawConfig?.takeIf { it.isNotBlank() } ?: return null
        } else {
            ""
        }
        val chainPart = chainIdentities?.joinToString("\u001F").orEmpty()
        val identityJson = JsonUtil.toJson(profile.duplicateIdentity())
        val payload = "v2|$identityJson|${nextProfile.orEmpty().trim()}|$rawPart|$chainPart"
        return sha256Hex(payload)
    }

    fun serverKeyFor(
        guid: String,
        profile: ProfileItem,
        resolver: ExitCountryBatchResolver = ExitCountryBatchResolver(),
    ): String? {
        if (profile.configType == EConfigType.POLICYGROUP) return null
        val raw = if (profile.configType == EConfigType.CUSTOM || profile.configType == EConfigType.CUSTOM_OUTBOUND) {
            resolver.rawConfig(guid)
        } else {
            null
        }
        val nextName = if (profile.configType == EConfigType.CUSTOM || profile.configType == EConfigType.PROXYCHAIN) {
            null
        } else {
            resolver.nextProfile(profile.subscriptionId)?.trim()?.takeIf { it.isNotEmpty() }
        }
        val chainIdentities = resolveChainIdentities(profile, nextName, resolver) ?: return null
        return serverKey(profile, nextName, raw, chainIdentities)
    }

    private fun resolveChainIdentities(
        profile: ProfileItem,
        nextName: String?,
        resolver: ExitCountryBatchResolver,
    ): List<String>? {
        if (profile.configType == EConfigType.PROXYCHAIN) {
            val hops = profile.proxyChainProfileList?.filter { it.isNotBlank() }.orEmpty()
            if (hops.isEmpty()) return null
            val resolved = ArrayList<String>(hops.size)
            for (remark in hops) {
                val hop = resolver.resolveByRemarks(remark) ?: return null
                val identity = singleHopIdentity(hop, resolver) ?: return null
                resolved.add(identity)
            }
            return resolved
        }
        if (nextName == null) return emptyList()
        val hop = resolver.resolveByRemarks(nextName)
            ?: return listOf("next-missing:$nextName")
        val identity = singleHopIdentity(hop, resolver) ?: return null
        return listOf("next:$identity")
    }

    private fun singleHopIdentity(hop: ProfileEntry, resolver: ExitCountryBatchResolver): String? {
        val type = hop.profile.configType
        if (type == EConfigType.CUSTOM || type == EConfigType.POLICYGROUP || type == EConfigType.PROXYCHAIN) {
            return null
        }
        if (type == EConfigType.CUSTOM_OUTBOUND) {
            val raw = resolver.rawConfig(hop.guid)?.takeIf { it.isNotBlank() } ?: return null
            return "custom_outbound:$raw"
        }
        if (type.isComplexType()) return null
        return JsonUtil.toJson(hop.profile.duplicateIdentity())
    }

    fun loadRecord(
        guid: String,
        profile: ProfileItem,
        resolver: ExitCountryBatchResolver = ExitCountryBatchResolver(),
    ): ExitCountryRecord? {
        if (CountryFlag.countryCode(profile.remarks) != null) return null
        val key = serverKeyFor(guid, profile, resolver) ?: return null
        return loadByKey(key)
    }

    fun loadCountry(
        guid: String,
        profile: ProfileItem,
        resolver: ExitCountryBatchResolver = ExitCountryBatchResolver(),
    ): String? = loadRecord(guid, profile, resolver)?.countryCode?.let(::normalizeCountryCode)

    fun loadCountryByKey(remarks: String, key: String?): String? {
        if (key == null || CountryFlag.countryCode(remarks) != null) return null
        return loadByKey(key)?.countryCode?.let(::normalizeCountryCode)
    }

    fun needsLookup(
        guid: String,
        profile: ProfileItem,
        nowMs: Long = System.currentTimeMillis(),
        resolver: ExitCountryBatchResolver = ExitCountryBatchResolver(),
    ): Boolean {
        if (CountryFlag.countryCode(profile.remarks) != null) return false
        val key = serverKeyFor(guid, profile, resolver) ?: return false
        return !isFresh(loadByKey(key), nowMs)
    }

    fun needsLookupByKey(remarks: String, key: String?, nowMs: Long = System.currentTimeMillis()): Boolean {
        if (key == null || CountryFlag.countryCode(remarks) != null) return false
        return !isFresh(loadByKey(key), nowMs)
    }

    fun loadByKey(key: String): ExitCountryRecord? {
        val json = MmkvManager.decodeExitCountry(key) ?: return null
        val record = JsonUtil.fromJsonSafe(json, ExitCountryRecord::class.java) ?: return null
        val code = normalizeCountryCode(record.countryCode) ?: return null
        return if (code == record.countryCode) record else record.copy(countryCode = code)
    }

    fun save(key: String, countryCode: String, nowMs: Long = System.currentTimeMillis()): String? {
        val code = normalizeCountryCode(countryCode) ?: return null
        val record = ExitCountryRecord(code, nowMs)
        MmkvManager.encodeExitCountry(key, JsonUtil.toJson(record))
        pruneOverflow(keepKey = key)
        return code
    }

    internal fun pruneOverflow(keepKey: String, maxEntries: Int = MAX_ENTRIES) {
        val keys = MmkvManager.allExitCountryKeys()
        if (keys.size <= maxEntries) return
        val toRemove = keys
            .asSequence()
            .filter { it != keepKey }
            .map { key -> key to (loadByKey(key)?.updatedAtMs ?: Long.MIN_VALUE) }
            .sortedBy { it.second }
            .take(keys.size - maxEntries)
            .map { it.first }
            .toList()
        if (toRemove.isNotEmpty()) {
            MmkvManager.removeExitCountries(toRemove)
        }
    }

    private fun sha256Hex(value: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
}
