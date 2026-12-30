package com.v2ray.ang.ui.mobile.main.component

import androidx.annotation.StringRes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import com.v2ray.ang.R
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.enums.NetworkType
import com.v2ray.ang.fmt.OutboundSummary
import com.v2ray.ang.ui.mobile.compose.LocalDarkTheme
import com.v2ray.ang.ui.mobile.compose.ProtocolColor
import com.v2ray.ang.ui.mobile.compose.color
import com.v2ray.ang.ui.mobile.compose.insecureColor
import com.v2ray.ang.ui.mobile.compose.live
import java.util.Locale

/**
 * How a server works, in the words of a row: protocol, transport, security. Prepared together with the row.
 *
 * @property title replaces the protocol where there is no single one, for example for a group.
 * @property transport null when there is nothing to add: plain TCP, or a transport that repeats the protocol.
 * @property insecure the certificate of the server is not checked.
 */
internal data class ServerTech(
    val protocol: String,
    val transport: String? = null,
    val security: String? = null,
    val insecure: Boolean = false,
    val color: ProtocolColor = ProtocolColor.OTHER,
    @param:StringRes val title: Int? = null,
    val custom: Boolean = false,
) {
    val securityText: String? = security?.let { if (insecure) "$it $INSECURE" else it }

    /** The line under the name, without [title]. */
    val line: String = listOfNotNull(protocol, transport, securityText).joinToString(" / ")

    companion object {
        const val INSECURE = "insecure"

        fun of(profile: ProfileItem, outbound: OutboundSummary? = null): ServerTech = when (profile.configType) {
            EConfigType.POLICYGROUP -> ServerTech("", title = R.string.server_kind_group)
            EConfigType.PROXYCHAIN -> ServerTech("", title = R.string.server_kind_chain)
            EConfigType.CUSTOM, EConfigType.CUSTOM_OUTBOUND ->
                if (outbound == null) ServerTech("", title = R.string.server_kind_custom, custom = true)
                else of(customProtocol(outbound.protocol), outbound.network, outbound.security, outbound.insecure)
                    .copy(custom = true)
            else -> of(profile.configType.name, profile.network, profile.security, checksNothing(profile))
        }

        /** The core ignores the flag when the certificate is pinned. */
        private fun checksNothing(profile: ProfileItem) =
            profile.insecure == true && profile.pinnedCA256.isNullOrEmpty()

        /** Xray has one Hysteria outbound, and it speaks only the second version. */
        private fun customProtocol(name: String) =
            if (name.equals(EConfigType.HYSTERIA.name, ignoreCase = true)) EConfigType.HYSTERIA2.name
            else name.uppercase(Locale.ROOT)

        private fun of(protocol: String, network: String?, security: String?, insecure: Boolean): ServerTech {
            val secured = security?.trim()?.uppercase(Locale.ROOT)?.takeUnless { it.isEmpty() || it == "NONE" }
            return ServerTech(
                protocol = protocol,
                transport = transportName(network)?.takeUnless { it == "TCP" || protocol.startsWith(it) },
                security = secured,
                insecure = insecure && secured == "TLS",
                color = ProtocolColor.of(protocol)
            )
        }

        private fun transportName(network: String?): String? = when (val name = network?.trim()?.lowercase(Locale.ROOT)) {
            null, "" -> null
            // Older and newer names of the same transports.
            "raw" -> "TCP"
            "splithttp" -> NetworkType.XHTTP.type.uppercase(Locale.ROOT)
            else -> name.uppercase(Locale.ROOT)
        }
    }
}

/** One text with colored parts, so a row stays as cheap as a row with a plain line. */
@Composable
internal fun ServerTechLine(
    tech: ServerTech,
    narrow: Boolean,
    modifier: Modifier = Modifier,
    onSolidColor: Color? = null,
) {
    val dark = LocalDarkTheme.current
    val title = tech.title?.let { stringResource(it) }
    val text = remember(tech, title, dark, onSolidColor) {
        when {
            title != null -> AnnotatedString(title)
            onSolidColor != null -> AnnotatedString(tech.line)
            else -> AnnotatedString.Builder(tech.line).apply {
                addStyle(SpanStyle(color = tech.color.color(dark), fontWeight = FontWeight.SemiBold), 0, tech.protocol.length)
                if (tech.insecure) {
                    addStyle(SpanStyle(color = insecureColor(dark)), tech.line.length - ServerTech.INSECURE.length, tech.line.length)
                }
            }.toAnnotatedString()
        }
    }
    if (onSolidColor != null) {
        Text(
            text = text,
            color = onSolidColor.copy(alpha = 0.82f),
            modifier = modifier.semantics { contentDescription = title ?: tech.line.replace(" / ", ", ") },
            style = MaterialTheme.typography.bodySmall,
            fontSize = if (narrow) 11.sp else 12.sp,
            lineHeight = if (narrow) 14.sp else 16.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    } else {
        Text(
            text = text,
            color = live { onSurfaceVariant },
            // TalkBack may read the slashes out.
            modifier = modifier.semantics { contentDescription = title ?: tech.line.replace(" / ", ", ") },
            style = MaterialTheme.typography.bodySmall,
            fontSize = if (narrow) 11.sp else 12.sp,
            lineHeight = if (narrow) 14.sp else 16.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
