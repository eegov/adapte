package com.v2ray.ang.handler

import com.v2ray.ang.dto.entities.SubscriptionUsageInfo
import com.v2ray.ang.util.Base64Util
import com.v2ray.ang.util.Utils
import java.net.URI
import java.net.URLDecoder
import java.util.Locale

/**
 * Parses the account information subscription panels put in the response headers or leading
 * comment lines of the subscription URL (the de-facto standard shared by 3x-ui, Marzban,
 * Remnawave, Clash, v2rayN, Hiddify, Throne and others):
 *
 * - `Subscription-Userinfo: upload=<bytes>; download=<bytes>; total=<bytes>; expire=<unix seconds>`
 * - `Profile-Title: <text>` or `base64:<base64 text>`
 * - `Content-Disposition: attachment; filename*=UTF-8''<name>` or `filename="<name>"`
 * - `Support-Url: <link>` (usually a Telegram link)
 * - `Profile-Web-Page-Url: <link>` (the panel's subscription information page)
 * - `Announce: <text>` or `base64:<base64 text>` (plus leading `#announce:` / `#notice:` lines)
 *
 * Pure functions only, so the logic is covered by plain JVM tests.
 */
object SubscriptionInfoParser {
    private const val BASE64_PREFIX = "base64:"
    private const val MAX_TITLE_LENGTH = 100
    private const val MAX_ANNOUNCE_LENGTH = 1000
    private const val MAX_DISPOSITION_NAME_LENGTH = 64
    private const val MAX_URL_LENGTH = 2048
    private const val BODY_HEAD_CHARS = 16384
    internal const val DEFAULT_IMPORT_REMARKS = "import sub"

    /** Values at or above this are epoch milliseconds, not seconds (year 5138 in seconds). */
    private const val MILLIS_THRESHOLD = 100_000_000_000L

    private val SAFE_SCHEMES = setOf("http", "https", "tg")
    private val TELEGRAM_HOSTS = setOf("t.me", "telegram.me", "telegram.dog", "telegram.org")
    private val GENERIC_DISPOSITION_NAMES = setOf(
        "subscription", "sub", "config", "clash", "proxies", "profile", "profiles", "singbox", "sing-box"
    )
    private val DISPOSITION_EXTENSIONS = listOf(".yaml", ".yml", ".json", ".txt", ".conf")
    private val WHITESPACE_RUN = Regex("\\s+")

    private data class BodyMetadata(
        val userInfo: String? = null,
        val profileTitle: String? = null,
        val supportUrl: String? = null,
        val webPageUrl: String? = null,
        val announce: String? = null,
    )

    /**
     * Builds usage info from raw header values and optional leading body comments.
     *
     * @return null when the panel sent none of the supported metadata, so the UI shows nothing.
     */
    fun parse(
        userInfo: String?,
        profileTitle: String?,
        supportUrl: String?,
        webPageUrl: String?,
        decodeBase64: (String) -> String = Base64Util::decode,
        announce: String? = null,
        contentDisposition: String? = null,
        body: String? = null,
    ): SubscriptionUsageInfo? {
        val bodyMeta = parseBodyMetadata(body, decodeBase64)
        val fields = parseUserInfoFields(userInfo) ?: parseUserInfoFields(bodyMeta.userInfo)
        val title = decodeHeaderText(profileTitle, decodeBase64, MAX_TITLE_LENGTH, multiline = false)
            ?: decodeHeaderText(bodyMeta.profileTitle, decodeBase64, MAX_TITLE_LENGTH, multiline = false)
            ?: parseDispositionName(contentDisposition)
        val support = sanitizeLink(supportUrl) ?: sanitizeLink(bodyMeta.supportUrl)
        val webPage = sanitizeLink(webPageUrl) ?: sanitizeLink(bodyMeta.webPageUrl)
        val resolvedAnnounce = decodeHeaderText(announce, decodeBase64, MAX_ANNOUNCE_LENGTH, multiline = true)
            ?: decodeHeaderText(bodyMeta.announce, decodeBase64, MAX_ANNOUNCE_LENGTH, multiline = true)

        if (fields == null && title == null && support == null && webPage == null && resolvedAnnounce == null) {
            return null
        }

        return SubscriptionUsageInfo(
            upload = fields?.get("upload") ?: 0,
            download = fields?.get("download") ?: 0,
            total = fields?.get("total") ?: 0,
            expire = normalizeExpire(fields?.get("expire") ?: 0),
            title = title,
            supportUrl = support,
            webPageUrl = webPage,
            announce = resolvedAnnounce,
            hasTraffic = fields != null,
        )
    }

    /** Returns the fallback host name when a subscription URL has no explicit name or fragment. */
    fun fallbackRemarks(url: String): String {
        val host = runCatching { URI(Utils.fixIllegalUrl(url.trim())).host }.getOrNull()?.trim()
        return if (!host.isNullOrEmpty()) host.take(MAX_TITLE_LENGTH) else DEFAULT_IMPORT_REMARKS
    }

    /**
     * Resolves initial remarks and `autoRemarks` flag when importing a subscription URL.
     * Explicit `#fragment` names lock the manual name (`autoRemarks = false`); otherwise the URL
     * host (or `"import sub"`) is used and marked replaceable on the first provider title update.
     */
    fun resolveImportedRemarks(url: String): Pair<String, Boolean> {
        val trimmed = url.trim()
        val rawFragment = runCatching { URI(Utils.fixIllegalUrl(trimmed)).rawFragment }.getOrNull()
        val fragment = rawFragment?.let(::decodePercent)?.let { sanitizeTitle(it) }
        return if (fragment != null) {
            fragment to false
        } else {
            fallbackRemarks(trimmed) to true
        }
    }

    /**
     * Resolves remarks and `autoRemarks` when saving from the subscription editor.
     * Returns null when both remarks and URL are blank (invalid input).
     */
    fun resolveEditedRemarks(
        inputRemarks: String,
        url: String,
        autoRemarks: Boolean,
        cachedProviderTitle: String? = null,
    ): Pair<String, Boolean>? {
        val hasUrl = url.isNotBlank()
        val input = inputRemarks.trim()
        if (hasUrl && autoRemarks) {
            val resolved = cachedProviderTitle?.let(::sanitizeTitle)
                ?: input.take(MAX_TITLE_LENGTH).ifEmpty { fallbackRemarks(url) }
            return resolved to true
        }
        if (input.isEmpty()) {
            return if (hasUrl) fallbackRemarks(url) to true else null
        }
        return input.take(MAX_TITLE_LENGTH) to false
    }

    /**
     * Applies [providerTitle] only when the subscription name is still auto-managed (or empty/default),
     * preserving any name manually set by the user or imported via URL `#fragment`.
     */
    fun applyProviderTitle(
        currentRemarks: String,
        autoRemarks: Boolean,
        providerTitle: String?,
    ): Pair<String, Boolean> {
        val title = providerTitle?.let(::sanitizeTitle)
        val current = currentRemarks.trim()
        val canReplace = autoRemarks || current.isEmpty() || current == DEFAULT_IMPORT_REMARKS
        return if (title != null && canReplace) {
            title to true
        } else {
            currentRemarks to autoRemarks
        }
    }

    /**
     * The subscription URL itself answers with the panel's information page when it is opened in
     * a browser (3x-ui, Marzban), so it is the fallback target of the "info page" button.
     */
    fun withWebPageFallback(info: SubscriptionUsageInfo, subscriptionUrl: String): SubscriptionUsageInfo {
        if (info.webPageUrl != null) return info
        return info.copy(webPageUrl = sanitizeLink(subscriptionUrl))
    }

    /** Returns [raw] when it is an http(s) or tg:// link that is safe to hand to ACTION_VIEW. */
    fun sanitizeLink(raw: String?): String? {
        val value = raw?.trim().orEmpty()
        if (value.isEmpty() || value.length > MAX_URL_LENGTH) return null
        val uri = runCatching { URI(value) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return null
        if (scheme !in SAFE_SCHEMES) return null
        if (scheme != "tg" && uri.host.isNullOrEmpty()) return null
        return value
    }

    /** True for links that open in the Telegram app. */
    fun isTelegramLink(url: String?): Boolean {
        val uri = runCatching { URI(url.orEmpty().trim()) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return false
        if (scheme == "tg") return true
        return uri.host?.lowercase(Locale.ROOT) in TELEGRAM_HOSTS
    }

    private fun parseUserInfoFields(header: String?): Map<String, Long>? {
        if (header.isNullOrBlank()) return null
        val result = HashMap<String, Long>()
        for (part in header.split(';')) {
            val separator = part.indexOf('=')
            if (separator <= 0) continue
            val key = part.substring(0, separator).trim().lowercase(Locale.ROOT)
            val raw = part.substring(separator + 1).trim()
            val number = raw.toLongOrNull() ?: raw.toDoubleOrNull()?.takeIf { it.isFinite() }?.toLong()
            if (number != null) result[key] = number.coerceAtLeast(0)
        }
        return result.takeIf { it.isNotEmpty() }
    }

    private fun normalizeExpire(value: Long): Long =
        if (value >= MILLIS_THRESHOLD) value / 1000 else value

    private fun parseBodyMetadata(body: String?, decodeBase64: (String) -> String): BodyMetadata {
        if (body.isNullOrBlank()) return BodyMetadata()
        val head = body.trimStart().take(BODY_HEAD_CHARS)
        if (head.isEmpty()) return BodyMetadata()
        val decodedHead = decodeBase64HeadIfCommented(head, decodeBase64)
        val source = decodedHead ?: head

        var userInfo: String? = null
        var profileTitle: String? = null
        var webPageUrl: String? = null
        var supportUrl: String? = null
        var announce: String? = null

        for (rawLine in source.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            val comment = when {
                line.startsWith("#") -> line.substring(1).trim()
                line.startsWith("//") -> line.substring(2).trim()
                else -> break
            }
            val colon = comment.indexOf(':')
            if (colon <= 0) continue
            val key = comment.substring(0, colon).trim().lowercase(Locale.ROOT)
            val value = comment.substring(colon + 1).trim()
            if (value.isEmpty()) continue

            when (key) {
                "subscription-userinfo" -> if (userInfo == null) userInfo = value
                "profile-title" -> if (profileTitle == null) profileTitle = value
                "profile-web-page-url" -> if (webPageUrl == null) webPageUrl = value
                "support-url" -> if (supportUrl == null) supportUrl = value
                "announce", "notice" -> if (announce == null) announce = value
            }
        }

        return BodyMetadata(
            userInfo = userInfo,
            profileTitle = profileTitle,
            supportUrl = supportUrl,
            webPageUrl = webPageUrl,
            announce = announce,
        )
    }

    private fun decodeBase64HeadIfCommented(head: String, decodeBase64: (String) -> String): String? {
        val trimmed = head.trim()
        if (trimmed.startsWith("#") || trimmed.startsWith("//")) return null
        val compact = buildString(trimmed.length) {
            for (ch in trimmed) {
                if (!ch.isWhitespace()) append(ch)
            }
        }
        if (compact.length < 4 || !looksLikeBase64(compact)) return null
        val aligned = compact.take(compact.length and 3.inv())
        if (aligned.isEmpty()) return null
        val decoded = safeDecodeBase64(aligned, decodeBase64) ?: return null
        val leading = decoded.trimStart()
        return decoded.takeIf { leading.startsWith("#") || leading.startsWith("//") }
    }

    private fun looksLikeBase64(text: String): Boolean = text.all { ch ->
        ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9' || ch == '+' || ch == '/' || ch == '=' || ch == '-' || ch == '_'
    }

    private fun safeDecodeBase64(payload: String, decodeBase64: (String) -> String): String? {
        val normalized = normalizeBase64(payload)
        return runCatching { decodeBase64(normalized) }.getOrNull()?.takeIf { it.isNotEmpty() }
    }

    private fun normalizeBase64(raw: String): String {
        val standard = raw.replace('-', '+').replace('_', '/')
        val mod = standard.length % 4
        return if (mod == 0) standard else standard + "=".repeat(4 - mod)
    }

    internal fun parseDispositionName(header: String?): String? {
        if (header.isNullOrBlank()) return null
        val parts = ArrayList<StringBuilder>().apply { add(StringBuilder()) }
        var quoted = false
        for (ch in header) {
            if (ch == '"') quoted = !quoted
            if (ch == ';' && !quoted) parts.add(StringBuilder()) else parts.last().append(ch)
        }
        var plain = ""
        var extended = ""
        for (part in parts) {
            val str = part.toString()
            val eq = str.indexOf('=')
            if (eq < 0) continue
            val key = str.substring(0, eq).trim().lowercase(Locale.ROOT)
            var value = str.substring(eq + 1).trim()
            if (key == "filename*") {
                val quote = value.indexOf("''")
                if (quote >= 0) extended = decodePercent(value.substring(quote + 2))
            } else if (key == "filename") {
                if (value.length >= 2 && value.startsWith('"') && value.endsWith('"')) {
                    value = value.substring(1, value.length - 1)
                }
                plain = value
            }
        }
        var name = if (extended.isNotEmpty()) extended else plain
        if (extended.isEmpty()) {
            val slash = maxOf(name.lastIndexOf('/'), name.lastIndexOf('\\'))
            if (slash >= 0) name = name.substring(slash + 1)
        }
        name = name.trim()
        for (ext in DISPOSITION_EXTENSIONS) {
            if (name.endsWith(ext, ignoreCase = true)) {
                name = name.substring(0, name.length - ext.length)
                break
            }
        }
        name = sanitizeTitle(name) ?: return null
        if (name.length > MAX_DISPOSITION_NAME_LENGTH) return null
        if (name.lowercase(Locale.ROOT) in GENERIC_DISPOSITION_NAMES) return null
        return name
    }

    private fun decodeHeaderText(
        raw: String?,
        decodeBase64: (String) -> String,
        maxLength: Int,
        multiline: Boolean,
    ): String? {
        val value = raw?.trim().orEmpty()
        if (value.isEmpty()) return null
        val decoded = when {
            value.startsWith(BASE64_PREFIX, ignoreCase = true) -> {
                val payload = value.substring(BASE64_PREFIX.length).trim()
                if (payload.isEmpty()) "" else safeDecodeBase64(payload, decodeBase64).orEmpty()
            }

            value.contains('%') -> decodePercent(value)
            else -> value
        }
        return if (multiline) sanitizeMultiline(decoded, maxLength) else sanitizeTitle(decoded, maxLength)
    }

    private fun decodePercent(raw: String): String =
        runCatching { URLDecoder.decode(raw.replace("+", "%2B"), "UTF-8") }.getOrDefault(raw)

    private fun sanitizeTitle(raw: String, maxLength: Int = MAX_TITLE_LENGTH): String? {
        val cleaned = buildString(raw.length) {
            for (ch in raw) {
                append(if (ch.isISOControl()) ' ' else ch)
            }
        }.trim().replace(WHITESPACE_RUN, " ")
        return cleaned.take(maxLength).ifEmpty { null }
    }

    private fun sanitizeMultiline(raw: String, maxLength: Int = MAX_ANNOUNCE_LENGTH): String? {
        val normalized = raw.replace("\r\n", "\n").replace('\r', '\n')
        val cleaned = buildString(normalized.length) {
            for (ch in normalized) {
                if (ch == '\n' || ch == '\t' || !ch.isISOControl()) append(ch)
            }
        }.trim()
        return cleaned.take(maxLength).ifEmpty { null }
    }
}
