package com.v2ray.ang.ui.mobile.main.component

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.v2ray.ang.R
import com.v2ray.ang.dto.TierEvent
import com.v2ray.ang.dto.TrafficStatsSnapshot
import com.v2ray.ang.ui.mobile.compose.AdapteActionBottomSheet
import com.v2ray.ang.ui.mobile.compose.AdapteInfoRow
import com.v2ray.ang.ui.mobile.compose.AdapteNavRow
import com.v2ray.ang.ui.mobile.compose.AdapteSettingGroup
import com.v2ray.ang.ui.mobile.compose.AppMotion
import com.v2ray.ang.ui.mobile.compose.PingLevel
import com.v2ray.ang.ui.mobile.compose.color
import com.v2ray.ang.ui.mobile.compose.pressFeedback
import com.v2ray.ang.ui.mobile.main.MainAction
import com.v2ray.ang.ui.mobile.main.MainUiState
import com.v2ray.ang.ui.mobile.main.ModeButton
import com.v2ray.ang.ui.mobile.main.PlayerPhase
import com.v2ray.ang.ui.mobile.main.PlayerPing
import com.v2ray.ang.ui.mobile.main.PlayerState
import com.v2ray.ang.ui.mobile.main.TrafficFormat
import com.v2ray.ang.ui.mobile.subscriptions.currentUiLocale
import com.v2ray.ang.vm.MainViewModel

private const val MAX_TRAFFIC_TAB_EVENTS = 2

internal enum class TrafficChannelDetail { PROXY, DIRECT }

/** Selects up to [MAX_TRAFFIC_TAB_EVENTS] most recent server changes for the Traffic tab summary. */
internal fun recentTrafficFailoverChanges(events: List<TierEvent>): List<TierChange> =
    presentTierChanges(events).take(MAX_TRAFFIC_TAB_EVENTS)

/**
 * Traffic tab: compact raised-flag connection card, split tappable Proxy/Direct live tiles with
 * session detail sheets, and the last 2 automatic failover events + Journal link.
 */
@Composable
internal fun TrafficTabScreen(
    mainViewModel: MainViewModel,
    uiState: MainUiState,
    state: PlayerState,
    traffic: TrafficStatsSnapshot,
    isLoading: Boolean,
    onAction: (MainAction) -> Unit,
    onAdd: () -> Unit,
    onChooseServer: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    onServerCard: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val isLive = state.phase.isOn
    val isConnecting = state.phase == PlayerPhase.CONNECTING
    val isEmpty = state.phase == PlayerPhase.NO_SERVERS || state.phase == PlayerPhase.LOADING

    val tierState by mainViewModel.tierState.collectAsStateWithLifecycle()
    val events = if (uiState.isRunning) tierState.history.events else emptyList()
    val recentChanges = remember(events) { recentTrafficFailoverChanges(events) }
    var eventNames by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    LaunchedEffect(recentChanges) {
        if (recentChanges.isEmpty()) {
            eventNames = emptyMap()
        } else {
            val ids = recentChanges.flatMap { change ->
                listOfNotNull(change.presented.event.guid, change.presented.event.decision?.previousGuid)
            }.filter { it.isNotBlank() }.toSet()
            eventNames = mainViewModel.eventNames(ids)
        }
    }
    val locale = currentUiLocale()
    val journalTexts = remember(eventNames, uiState.groups, locale) {
        JournalTexts(
            names = eventNames,
            groups = uiState.groups.filter { it.id.isNotEmpty() }.associate { it.id to it.remarks },
            locale = locale,
        )
    }

    var detailChannelName by rememberSaveable { mutableStateOf<String?>(null) }
    val detailChannel = detailChannelName?.let { name ->
        TrafficChannelDetail.entries.firstOrNull { it.name == name }
    }
    var openedEventKey by rememberSaveable { mutableStateOf<String?>(null) }
    val openedEvent = openedEventKey?.let { key -> recentChanges.firstOrNull { it.key == key } }

    detailChannel?.let { channel ->
        TrafficChannelDetailSheet(
            channel = channel,
            traffic = traffic,
            onDismiss = { detailChannelName = null },
        )
    }
    openedEvent?.let { change ->
        TrafficEventDetailSheet(
            change = change,
            texts = journalTexts,
            onDismiss = { openedEventKey = null },
        )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(scheme.surface)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 12.dp, top = 8.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = stringResource(R.string.nav_traffic),
                fontSize = 22.sp,
                lineHeight = 28.sp,
                fontWeight = FontWeight.SemiBold,
                color = scheme.onSurface,
                modifier = Modifier.semantics { heading() },
            )
            if (state.phase.isOn && state.ping != null) {
                TrafficHeaderPingChip(
                    ping = state.ping,
                    onClick = { onAction(MainAction.TestCurrentServer) },
                )
            }
        }
        LoadingLine(isLoading)

        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // Compact raised-flag connection card
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = scheme.surfaceContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        CookieFlag(
                            name = state.name,
                            size = 68.dp,
                            scalloped = state.mode == ModeButton.AUTO && !isConnecting && isLive,
                            spin = state.phase == PlayerPhase.CONNECTED || state.phase == PlayerPhase.SEARCHING,
                            fast = state.phase == PlayerPhase.SEARCHING,
                            connecting = isConnecting,
                            dimmed = state.phase == PlayerPhase.NO_REPLY || state.phase == PlayerPhase.OFFLINE,
                            off = !isLive && !isConnecting,
                            flagCode = state.flagCode,
                            ringColor = scheme.primary,
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .then(
                                        if (onServerCard != null) {
                                            Modifier
                                                .clip(RoundedCornerShape(12.dp))
                                                .clickable(
                                                    onClickLabel = stringResource(R.string.server_details),
                                                    onClick = onServerCard,
                                                )
                                        } else {
                                            Modifier
                                        }
                                    ),
                            ) {
                                Text(
                                    text = playerTitle(state),
                                    fontSize = 19.sp,
                                    lineHeight = 24.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = scheme.onSurface,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (state.groupName != null || state.tech != null) {
                                    Spacer(modifier = Modifier.height(2.dp))
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        state.groupName?.let { groupName ->
                                            Text(
                                                text = groupName,
                                                fontSize = 12.sp,
                                                lineHeight = 16.sp,
                                                color = scheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f, fill = false),
                                            )
                                            if (state.tech != null) {
                                                Text(
                                                    text = "\u00B7",
                                                    fontSize = 12.sp,
                                                    lineHeight = 16.sp,
                                                    color = scheme.onSurfaceVariant,
                                                )
                                            }
                                        }
                                        state.tech?.let { tech ->
                                            ServerTechLine(tech = tech, narrow = false)
                                        }
                                    }
                                }
                            }
                            Spacer(modifier = Modifier.height(4.dp))
                            val phaseLabel = phaseText(state.phase)
                            val statusColor = when (state.phase) {
                                PlayerPhase.BLOCKED, PlayerPhase.NO_REPLY, PlayerPhase.OFFLINE -> scheme.error
                                PlayerPhase.SEARCHING -> scheme.primary
                                else -> scheme.onSurfaceVariant
                            }
                            // Only the phase is announced as a live region; the ticking uptime stays silent.
                            Box(
                                modifier = Modifier.clearAndSetSemantics {
                                    liveRegion = LiveRegionMode.Polite
                                    contentDescription = phaseLabel
                                },
                            ) {
                                Text(
                                    text = if (state.startedAt > 0 && state.phase == PlayerPhase.CONNECTED) {
                                        uptimeText(state.startedAt)
                                    } else {
                                        phaseLabel
                                    },
                                    fontSize = 13.sp,
                                    lineHeight = 18.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = statusColor,
                                    style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(16.dp))

                    val primaryRadius by animateDpAsState(
                        targetValue = if (isLive || isConnecting) 18.dp else 28.dp,
                        animationSpec = AppMotion.fastSpatialSpec(),
                        label = "TrafficPrimaryRadius",
                    )
                    val primaryEnabled = state.phase != PlayerPhase.LOADING
                    val stackButtons = LocalDensity.current.fontScale > 1.15f
                    val primaryButton: @Composable (Modifier) -> Unit = { btnModifier ->
                        Button(
                            onClick = {
                                when (state.phase) {
                                    PlayerPhase.NO_SERVERS -> onAdd()
                                    PlayerPhase.NOT_SELECTED -> onChooseServer()
                                    PlayerPhase.CONNECTING -> onAction(MainAction.CancelConnecting)
                                    else -> onAction(MainAction.ToggleService)
                                }
                            },
                            enabled = primaryEnabled,
                            shape = RoundedCornerShape(primaryRadius.coerceAtLeast(0.dp)),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = scheme.primary,
                                contentColor = scheme.onPrimary,
                            ),
                            modifier = btnModifier
                                .heightIn(min = 50.dp)
                                .pressFeedback(primaryEnabled),
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_power_24dp),
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.size(8.dp))
                            Text(
                                text = stringResource(
                                    when (state.phase) {
                                        PlayerPhase.NO_SERVERS -> R.string.player_add_subscription
                                        PlayerPhase.NOT_SELECTED -> R.string.player_choose_server
                                        PlayerPhase.CONNECTING -> R.string.action_cancel
                                        else -> if (isLive) R.string.player_disconnect else R.string.player_connect
                                    }
                                ),
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    val modePill: (@Composable (Modifier) -> Unit)? = if (!isEmpty && state.mode != null) {
                        val mode = state.mode
                        { pillModifier ->
                            Surface(
                                color = scheme.secondaryContainer,
                                contentColor = scheme.onSecondaryContainer,
                                shape = CircleShape,
                                modifier = pillModifier
                                    .heightIn(min = 50.dp)
                                    .pressFeedback(pressedScale = 0.94f),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .heightIn(min = 50.dp)
                                        .clickable(role = Role.Button) { onAction(modeActionFor(mode)) }
                                        .padding(horizontal = 14.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                                ) {
                                    Icon(
                                        painter = painterResource(
                                            if (mode == ModeButton.PINNED) R.drawable.ic_lock_24dp
                                            else R.drawable.ic_refresh_24dp
                                        ),
                                        contentDescription = null,
                                        modifier = Modifier.size(17.dp),
                                    )
                                    Text(
                                        text = stringResource(modeLabelRes(mode)),
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    } else null

                    if (stackButtons && modePill != null) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            primaryButton(Modifier.fillMaxWidth())
                            modePill(Modifier.fillMaxWidth())
                        }
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            primaryButton(Modifier.weight(1f))
                            modePill?.invoke(Modifier.widthIn(max = 156.dp))
                        }
                    }
                }
            }

            // Split Proxy / Direct live tiles (tap opens session breakdown sheet)
            if (state.phase == PlayerPhase.CONNECTED) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    TrafficStatTile(
                        title = "Proxy",
                        titleColor = scheme.primary,
                        downBps = traffic.proxyDownBps,
                        upBps = traffic.proxyUpBps,
                        sessionTotalBytes = traffic.sessionProxyTotalBytes,
                        onClick = { detailChannelName = TrafficChannelDetail.PROXY.name },
                        modifier = Modifier.weight(1f),
                    )
                    TrafficStatTile(
                        title = "Direct",
                        titleColor = scheme.onSurface,
                        downBps = traffic.directDownBps,
                        upBps = traffic.directUpBps,
                        sessionTotalBytes = traffic.sessionDirectTotalBytes,
                        onClick = { detailChannelName = TrafficChannelDetail.DIRECT.name },
                        modifier = Modifier.weight(1f),
                    )
                }
            } else {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = scheme.surfaceContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    val hintRes = when (state.phase) {
                        PlayerPhase.BLOCKED, PlayerPhase.NO_REPLY, PlayerPhase.OFFLINE ->
                            if (state.mode == ModeButton.FIND_REPLACEMENT) R.string.traffic_no_data_hint else null
                        PlayerPhase.SEARCHING, PlayerPhase.CONNECTING -> null
                        else -> R.string.traffic_turn_on_hint
                    }
                    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
                        Text(
                            text = when (state.phase) {
                                PlayerPhase.SEARCHING -> stringResource(R.string.traffic_searching_hint)
                                PlayerPhase.CONNECTING -> phaseText(PlayerPhase.CONNECTING)
                                PlayerPhase.BLOCKED, PlayerPhase.NO_REPLY, PlayerPhase.OFFLINE -> stringResource(R.string.traffic_no_data)
                                else -> stringResource(R.string.traffic_speed_unavailable)
                            },
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            color = scheme.onSurface,
                        )
                        hintRes?.let { resId ->
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = stringResource(resId),
                                fontSize = 12.sp,
                                lineHeight = 17.sp,
                                color = scheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            // Last 2 automatic failover events + Journal link
            AdapteSettingGroup(
                title = stringResource(R.string.traffic_events_section),
                modifier = Modifier.padding(top = 0.dp),
            ) {
                recentChanges.forEach { change ->
                    row { shape ->
                        AdapteNavRow(
                            title = changeTitle(change, journalTexts),
                            subtitle = changeReason(change, journalTexts),
                            shape = shape,
                            onClick = { openedEventKey = change.key },
                        )
                    }
                }
                row { shape ->
                    AdapteNavRow(
                        title = stringResource(R.string.traffic_journal),
                        subtitle = if (recentChanges.isEmpty() && uiState.isRunning) {
                            stringResource(R.string.traffic_events_empty)
                        } else null,
                        shape = shape,
                        onClick = onOpenDiagnostics,
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@Composable
private fun TrafficHeaderPingChip(
    ping: PlayerPing,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        color = scheme.surfaceContainer,
        shape = CircleShape,
        modifier = Modifier
            .heightIn(min = 38.dp)
            .pressFeedback(enabled = ping != PlayerPing.Testing, pressedScale = 0.94f),
    ) {
        Box(
            modifier = Modifier
                .heightIn(min = 38.dp)
                .clickable(enabled = ping != PlayerPing.Testing, role = Role.Button, onClick = onClick)
                .padding(horizontal = 14.dp, vertical = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            when (ping) {
                PlayerPing.Testing -> PingDotsIndicator(color = scheme.primary)
                PlayerPing.Unknown -> Text(
                    text = stringResource(R.string.player_check_ping),
                    color = scheme.primary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                is PlayerPing.Measured -> Text(
                    text = stringResource(R.string.server_test_delay_value, ping.millis),
                    color = PingLevel.of(ping.millis).color,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                )
            }
        }
    }
}

@Composable
private fun TrafficStatTile(
    title: String,
    titleColor: Color,
    downBps: Long,
    upBps: Long,
    sessionTotalBytes: Long,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(20.dp)
    Surface(
        shape = shape,
        color = scheme.surfaceContainer,
        modifier = modifier.pressFeedback(pressedScale = 0.98f),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(role = Role.Button, onClick = onClick)
                .padding(horizontal = 14.dp, vertical = 14.dp),
        ) {
            Text(
                text = title,
                color = titleColor,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "\u2193 ${TrafficFormat.formatFullSpeed(downBps)}",
                color = scheme.onSurface,
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = "\u2191 ${TrafficFormat.formatFullSpeed(upBps)}",
                color = scheme.onSurfaceVariant,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
            )
            Spacer(modifier = Modifier.height(10.dp))
            HorizontalDivider(color = scheme.outlineVariant.copy(alpha = 0.6f))
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.traffic_session_total, TrafficFormat.formatBytes(sessionTotalBytes)),
                color = scheme.onSurfaceVariant,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
            )
        }
    }
}

@Composable
private fun TrafficChannelDetailSheet(
    channel: TrafficChannelDetail,
    traffic: TrafficStatsSnapshot,
    onDismiss: () -> Unit,
) {
    val isProxy = channel == TrafficChannelDetail.PROXY
    val downBytes = if (isProxy) traffic.sessionProxyDownBytes else traffic.sessionDirectDownBytes
    val upBytes = if (isProxy) traffic.sessionProxyUpBytes else traffic.sessionDirectUpBytes
    val totalBytes = if (isProxy) traffic.sessionProxyTotalBytes else traffic.sessionDirectTotalBytes

    AdapteActionBottomSheet(
        title = stringResource(if (isProxy) R.string.traffic_proxy_session else R.string.traffic_direct_session),
        note = if (isProxy) null else stringResource(R.string.traffic_direct_note),
        onDismiss = onDismiss,
    ) {
        row { shape ->
            AdapteInfoRow(
                title = stringResource(R.string.traffic_download),
                subtitle = TrafficFormat.formatBytes(downBytes),
                shape = shape,
            )
        }
        row { shape ->
            AdapteInfoRow(
                title = stringResource(R.string.traffic_upload),
                subtitle = TrafficFormat.formatBytes(upBytes),
                shape = shape,
            )
        }
        row { shape ->
            AdapteInfoRow(
                title = stringResource(R.string.traffic_total),
                subtitle = TrafficFormat.formatBytes(totalBytes),
                shape = shape,
            )
        }
    }
}

@Composable
private fun TrafficEventDetailSheet(
    change: TierChange,
    texts: JournalTexts,
    onDismiss: () -> Unit,
) {
    val presented = change.presented
    val event = presented.event
    val entry = presented.entry
    val route = resolveEventRoute(event, entry, texts.names)
    val measurements = measurementLines(presented, texts)

    AdapteActionBottomSheet(
        title = changeTitle(change, texts),
        note = changeReason(change, texts),
        onDismiss = onDismiss,
    ) {
        row { shape ->
            AdapteInfoRow(
                title = stringResource(entry.title),
                subtitle = eventTime(presented, texts),
                shape = shape,
            )
        }
        route.source?.let { source ->
            row { shape ->
                AdapteInfoRow(
                    title = stringResource(R.string.diag_from_server, formatProfileLabel(source)),
                    shape = shape,
                )
            }
        }
        route.target?.let { target ->
            row { shape ->
                AdapteInfoRow(
                    title = stringResource(R.string.diag_to_server, formatProfileLabel(target)),
                    subtitle = rankAndGroup(presented, texts),
                    shape = shape,
                )
            }
        }
        if (measurements.isNotEmpty()) {
            row { shape ->
                AdapteInfoRow(
                    title = measurements.first(),
                    subtitle = measurements.drop(1).joinToString("\n").ifEmpty { null },
                    shape = shape,
                )
            }
        }
    }
}
