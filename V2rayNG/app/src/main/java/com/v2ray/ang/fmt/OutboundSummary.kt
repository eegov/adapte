package com.v2ray.ang.fmt

import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.handler.MmkvManager
import java.io.IOException
import java.io.StringReader

/**
 * The technology of a server inside a custom JSON config.
 *
 * A subscription may bring hundreds of such configs, so this walks through the text and skips everything else instead
 * of building the whole config. It picks the outbound that [CustomFmt.parse] picks.
 */
data class OutboundSummary(
    val protocol: String,
    val network: String? = null,
    val security: String? = null,
    val insecure: Boolean = false,
) {
    companion object {
        private val protocols = EConfigType.entries.mapTo(HashSet()) { it.name.lowercase() }

        /** Reads storage. Null for a profile that is not a custom config or cannot be read. */
        fun load(guid: String, type: EConfigType): OutboundSummary? {
            if (type != EConfigType.CUSTOM && type != EConfigType.CUSTOM_OUTBOUND) return null
            return MmkvManager.decodeServerRaw(guid)?.let { parse(it, single = type == EConfigType.CUSTOM_OUTBOUND) }
        }

        /** @param single [json] is one outbound and not a config with a list of them. */
        fun parse(json: String, single: Boolean = false): OutboundSummary? = try {
            JsonReader(StringReader(json)).use { reader ->
                reader.strictness = Strictness.LENIENT
                if (single) reader.outbound() else reader.firstOutbound()
            }
        } catch (_: IOException) {
            null
        } catch (_: IllegalStateException) {
            null
        }

        private fun JsonReader.firstOutbound(): OutboundSummary? {
            var found: OutboundSummary? = null
            fields { name ->
                if (name != "outbounds" || found != null || peek() != JsonToken.BEGIN_ARRAY) return@fields skipValue()
                beginArray()
                while (hasNext()) if (found == null) found = outbound() else skipValue()
                endArray()
            }
            return found
        }

        private fun JsonReader.outbound(): OutboundSummary? {
            var protocol: String? = null
            var network: String? = null
            var security: String? = null
            var insecure = false
            var pinned = false
            fields { name ->
                when (name) {
                    "protocol" -> protocol = text()
                    "streamSettings" -> fields { stream ->
                        when (stream) {
                            "network" -> network = text()
                            "security" -> security = text()
                            "tlsSettings" -> fields { tls ->
                                when {
                                    tls == "allowInsecure" && peek() == JsonToken.BOOLEAN -> insecure = nextBoolean()
                                    tls == "pinnedPeerCertSha256" -> pinned = !text().isNullOrEmpty()
                                    else -> skipValue()
                                }
                            }
                            else -> skipValue()
                        }
                    }
                    else -> skipValue()
                }
            }
            return protocol?.takeIf { it.lowercase() in protocols }?.let { OutboundSummary(it, network, security, insecure && !pinned) }
        }

        /** Calls [read] for every field of an object. It must read or skip the value. */
        private inline fun JsonReader.fields(read: (String) -> Unit) {
            if (peek() != JsonToken.BEGIN_OBJECT) return skipValue()
            beginObject()
            while (hasNext()) read(nextName())
            endObject()
        }

        private fun JsonReader.text(): String? =
            if (peek() == JsonToken.STRING) nextString() else null.also { skipValue() }
    }
}
