package com.v2ray.ang.ui.mobile.main.component

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.enums.NetworkType
import com.v2ray.ang.fmt.OutboundSummary
import com.v2ray.ang.handler.ExitCountryStore
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.ui.mobile.compose.LocalDarkTheme
import com.v2ray.ang.ui.mobile.compose.PingLevel
import com.v2ray.ang.ui.mobile.compose.ProtocolColor
import com.v2ray.ang.ui.mobile.compose.Themed
import com.v2ray.ang.ui.mobile.compose.color
import com.v2ray.ang.ui.mobile.main.MainAction
import com.v2ray.ang.ui.mobile.main.MainUiState
import com.v2ray.ang.ui.mobile.main.PlayerPhase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** What the card shows, read from the storage at once. */
internal class ServerCard(
    val profile: ProfileItem,
    val group: String,
    val flagCode: String?,
    val tech: ServerTech,
    val facts: List<ServerFact>,
    val testDelayMillis: Long,
)

internal data class ServerFact(@param:StringRes val label: Int, val value: String)

/**
 * The server whose name the main screen shows, or null when there is none. While the VPN is on it is the running one:
 * after a failover the selected server may be another one.
 */
internal fun MainUiState.playerServer(phase: PlayerPhase): String? = when {
    phase == PlayerPhase.LOADING || phase == PlayerPhase.NO_SERVERS || phase == PlayerPhase.NOT_SELECTED -> null
    activeProfile != null -> activeProfile.guid.takeUnless { activeProfile.missing || it.isEmpty() }
    isRunning -> null
    else -> selectedGuid?.ifEmpty { null }
}

/**
 * Settings of a server that are safe to look at next to other people. The address, keys and passwords are left out on
 * purpose, and so is an SNI that repeats the address.
 */
internal fun serverFacts(profile: ProfileItem, secured: Boolean): List<ServerFact> = buildList {
    fun add(@StringRes label: Int, value: String?) {
        if (!value.isNullOrBlank()) add(ServerFact(label, value.trim()))
    }
    if (profile.configType == EConfigType.POLICYGROUP || profile.configType == EConfigType.PROXYCHAIN) return@buildList
    // Port hopping replaces the port.
    add(R.string.server_card_port, profile.portHopping?.ifBlank { null } ?: profile.serverPort)
    if (secured) {
        add(R.string.server_lab_sni, profile.sni?.takeUnless { it.trim().equals(profile.server?.trim(), ignoreCase = true) })
        add(R.string.server_lab_stream_fingerprint, profile.fingerPrint)
        add(R.string.server_lab_stream_alpn, profile.alpn)
    }
    if (profile.configType == EConfigType.VLESS) add(R.string.server_card_flow, profile.flow)
    if (profile.network == NetworkType.XHTTP.type) add(R.string.server_lab_xhttp_mode, profile.xhttpMode)
}

/** Reads storage. Null when the server is gone. */
private fun loadServerCard(guid: String): ServerCard? {
    val profile = MmkvManager.decodeServerConfig(guid) ?: return null
    val tech = ServerTech.of(profile, OutboundSummary.load(guid, profile.configType))
    return ServerCard(
        profile = profile,
        group = MmkvManager.decodeSubscription(profile.subscriptionId.ifEmpty { AppConfig.DEFAULT_SUBSCRIPTION_ID })
            ?.remarks.orEmpty(),
        flagCode = ExitCountryStore.resolveFlagCode(profile.remarks, ExitCountryStore.loadCountry(guid, profile)),
        tech = tech,
        facts = serverFacts(profile, secured = tech.security != null),
        testDelayMillis = MmkvManager.decodeServerAffiliationInfo(guid)?.testDelayMillis ?: 0L,
    )
}

/** The card of one server with its actions. It never changes which server runs. */
// ModalBottomSheet is marked ExperimentalMaterial3Api. Drop the opt-in when Material 3 makes the sheet stable.
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ServerCardSheet(
    guid: String,
    uiState: MainUiState,
    onDismiss: () -> Unit,
    onAction: (MainAction) -> Unit,
    onShare: (ProfileItem) -> Unit,
    onRemove: (String) -> Unit,
) {
    var card by remember(guid) { mutableStateOf<ServerCard?>(null) }
    val latestDismiss by rememberUpdatedState(onDismiss)
    LaunchedEffect(guid, uiState.serversVersion, uiState.latencyRevision) {
        val loaded = withContext(Dispatchers.IO) { loadServerCard(guid) }
        if (loaded == null) latestDismiss() else card = loaded
    }
    val shown = card ?: return
    val running = uiState.isRunning && uiState.activeProfile?.guid == guid
    val ping = uiState.lastTest?.delayMillis?.takeIf { running } ?: shown.testDelayMillis
    Themed {
        ModalBottomSheet(
            onDismissRequest = onDismiss,
            sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded))
        ) {
            Column(Modifier.padding(start = 24.dp, end = 24.dp, bottom = 24.dp)) {
                // The buttons stay in reach when a long name and large text do not fit.
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                    Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        RoundFlag(shown.profile.remarks, 48.dp, flagCode = shown.flagCode)
                        Text(
                            remember(shown) { nameWithoutFlagIfDrawn(shown.profile.remarks) },
                            Modifier.weight(1f).semantics { heading() },
                            fontSize = 24.sp,
                            lineHeight = 30.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    CardFacts(shown, ping, Modifier.padding(top = 20.dp, bottom = 20.dp))
                }
                CardButtons { size ->
                    // The card closes first, so an editor or a dialog never opens under it.
                    CardButton(R.drawable.ic_edit_24dp, R.string.action_edit, size, Modifier.weight(1f)) {
                        onDismiss()
                        onAction(MainAction.EditServer(guid, shown.profile))
                    }
                    CardButton(R.drawable.ic_share_24dp, R.string.action_share, size, Modifier.weight(1f)) {
                        onDismiss()
                        onShare(shown.profile)
                    }
                    CardButton(
                        R.drawable.ic_delete_24dp, R.string.action_delete, size, Modifier.weight(1f),
                        color = MaterialTheme.colorScheme.error
                    ) {
                        onDismiss()
                        onRemove(shown.profile.remarks)
                    }
                }
            }
        }
    }
}

private val OVER_TCP = setOf(ProtocolColor.VLESS, ProtocolColor.VMESS, ProtocolColor.TROJAN)

@Composable
private fun CardFacts(card: ServerCard, ping: Long, modifier: Modifier) = Column(modifier, Arrangement.spacedBy(12.dp)) {
    val tech = card.tech
    val dark = LocalDarkTheme.current
    if (card.group.isNotBlank()) Fact(R.string.server_card_group, card.group)
    val title = tech.title
    if (title != null) Fact(R.string.server_card_protocol, stringResource(title)) else {
        Fact(
            R.string.server_card_protocol,
            if (tech.custom) stringResource(R.string.server_card_custom, tech.protocol) else tech.protocol,
            tech.color.color(dark)
        )
        // The row leaves plain TCP out, but the card has room for it.
        (tech.transport ?: "TCP".takeIf { tech.color in OVER_TCP })?.let { Fact(R.string.server_card_transport, it) }
        tech.security?.let {
            Fact(R.string.server_card_security, if (tech.insecure) stringResource(R.string.server_card_insecure, it) else it)
        }
    }
    if (ping != 0L) Fact(
        R.string.server_card_latency,
        if (ping < 0) stringResource(R.string.player_ping_none) else stringResource(R.string.server_test_delay_value, ping),
        PingLevel.of(ping).color
    )
    card.facts.forEach { Fact(it.label, it.value) }
}

@Composable
private fun Fact(@StringRes label: Int, value: String, color: Color = Color.Unspecified) = Row(
    Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
    horizontalArrangement = Arrangement.spacedBy(12.dp)
) {
    Text(
        stringResource(label), Modifier.weight(0.38f), MaterialTheme.colorScheme.onSurfaceVariant,
        fontSize = 16.sp, lineHeight = 22.sp
    )
    Text(value, Modifier.weight(0.62f), color, fontSize = 16.sp, lineHeight = 22.sp)
}

/** Three buttons share the width. A label that does not fit makes all of them smaller, so they still look alike. */
@Composable
private fun CardButtons(content: @Composable RowScope.(TextUnit) -> Unit) = BoxWithConstraints(Modifier.fillMaxWidth()) {
    val labels = listOf(R.string.action_edit, R.string.action_share, R.string.action_delete).map { stringResource(it) }
    val style = LocalTextStyle.current.merge(fontSize = 15.sp, fontWeight = FontWeight.Medium)
    val measurer = rememberTextMeasurer()
    val room = with(LocalDensity.current) { ((maxWidth - BUTTON_GAP * 2) / 3 - BUTTON_PADDING * 2).toPx() }
    val widest = remember(labels, style, measurer) { labels.maxOf { measurer.measure(it, style, maxLines = 1).size.width } }
    Row(horizontalArrangement = Arrangement.spacedBy(BUTTON_GAP)) {
        content(style.fontSize * (room / (widest + 1)).coerceIn(0.5f, 1f))
    }
}

private val BUTTON_GAP = 8.dp
private val BUTTON_PADDING = 6.dp

@Composable
private fun CardButton(
    @DrawableRes icon: Int,
    @StringRes label: Int,
    size: TextUnit,
    modifier: Modifier,
    color: Color = MaterialTheme.colorScheme.onSurface,
    onClick: () -> Unit
) = FilledTonalButton(
    onClick = onClick,
    modifier = modifier.heightIn(min = 64.dp),
    shape = RoundedCornerShape(24.dp),
    colors = ButtonDefaults.filledTonalButtonColors(MaterialTheme.colorScheme.surfaceContainerHighest, color),
    contentPadding = PaddingValues(horizontal = BUTTON_PADDING, vertical = 8.dp)
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Icon(painterResource(icon), contentDescription = null, modifier = Modifier.size(24.dp))
        Text(stringResource(label), fontSize = size, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}
