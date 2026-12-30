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
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.v2ray.ang.R
import com.v2ray.ang.dto.TrafficStatsSnapshot
import com.v2ray.ang.ui.mobile.compose.AdapteNavRow
import com.v2ray.ang.ui.mobile.compose.AdapteSettingGroup
import com.v2ray.ang.ui.mobile.compose.AppMotion
import com.v2ray.ang.ui.mobile.compose.PingLevel
import com.v2ray.ang.ui.mobile.compose.color
import com.v2ray.ang.ui.mobile.compose.pressFeedback
import com.v2ray.ang.ui.mobile.main.MainAction
import com.v2ray.ang.ui.mobile.main.ModeButton
import com.v2ray.ang.ui.mobile.main.PlayerPhase
import com.v2ray.ang.ui.mobile.main.PlayerPing
import com.v2ray.ang.ui.mobile.main.PlayerState
import com.v2ray.ang.ui.mobile.main.TrafficFormat

/**
 * Traffic tab: compact connection summary card, split Proxy/Direct speed & session tiles,
 * and quick access to the failover journal / diagnostics.
 */
@Composable
internal fun TrafficTabScreen(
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
            if (state.phase == PlayerPhase.CONNECTED && state.ping != null) {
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
                        modifier = Modifier
                            .fillMaxWidth()
                            .then(
                                if (onServerCard != null) {
                                    Modifier
                                        .clip(RoundedCornerShape(16.dp))
                                        .clickable(
                                            onClickLabel = stringResource(R.string.server_details),
                                            onClick = onServerCard,
                                        )
                                } else {
                                    Modifier
                                }
                            ),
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
                            Text(
                                text = playerTitle(state),
                                fontSize = 19.sp,
                                lineHeight = 24.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = scheme.onSurface,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            val statusColor = when (state.phase) {
                                PlayerPhase.NO_REPLY, PlayerPhase.OFFLINE -> scheme.error
                                PlayerPhase.SEARCHING -> scheme.primary
                                else -> scheme.onSurfaceVariant
                            }
                            Text(
                                text = if (state.startedAt > 0 && state.phase == PlayerPhase.CONNECTED) {
                                    uptimeText(state.startedAt)
                                } else {
                                    phaseText(state.phase)
                                },
                                fontSize = 13.sp,
                                lineHeight = 18.sp,
                                fontWeight = FontWeight.Medium,
                                color = statusColor,
                                style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(16.dp))

                    val primaryRadius by animateDpAsState(
                        targetValue = if (isLive || isConnecting) 18.dp else 28.dp,
                        animationSpec = AppMotion.fastSpatialSpec(),
                        label = "TrafficPrimaryRadius",
                    )
                    val primaryEnabled = state.phase != PlayerPhase.LOADING
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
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
                            modifier = Modifier
                                .weight(1f)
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

                        if (!isEmpty) {
                            state.mode?.let { mode ->
                                Surface(
                                    color = scheme.secondaryContainer,
                                    contentColor = scheme.onSecondaryContainer,
                                    shape = CircleShape,
                                    modifier = Modifier
                                        .heightIn(min = 50.dp)
                                        .pressFeedback(pressedScale = 0.94f)
                                        .clip(CircleShape)
                                        .clickable(role = Role.Button) { onAction(modeActionFor(mode)) },
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 16.dp),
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
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Split Proxy / Direct live tiles
            if (state.phase == PlayerPhase.CONNECTED) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    TrafficStatTile(
                        title = stringResource(R.string.traffic_proxy),
                        titleColor = scheme.primary,
                        downBps = traffic.proxyDownBps,
                        upBps = traffic.proxyUpBps,
                        sessionTotalBytes = traffic.sessionProxyDownBytes + traffic.sessionProxyUpBytes,
                        modifier = Modifier.weight(1f),
                    )
                    TrafficStatTile(
                        title = stringResource(R.string.traffic_direct),
                        titleColor = scheme.onSurface,
                        downBps = traffic.directDownBps,
                        upBps = traffic.directUpBps,
                        sessionTotalBytes = traffic.sessionDirectDownBytes + traffic.sessionDirectUpBytes,
                        modifier = Modifier.weight(1f),
                    )
                }
            } else {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = scheme.surfaceContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
                        Text(
                            text = stringResource(
                                when (state.phase) {
                                    PlayerPhase.SEARCHING -> R.string.traffic_searching_hint
                                    PlayerPhase.NO_REPLY, PlayerPhase.OFFLINE -> R.string.traffic_no_data
                                    else -> R.string.traffic_speed_unavailable
                                }
                            ),
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            color = scheme.onSurface,
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = stringResource(
                                if (state.phase == PlayerPhase.NO_REPLY || state.phase == PlayerPhase.OFFLINE) {
                                    R.string.traffic_no_data_hint
                                } else {
                                    R.string.traffic_turn_on_hint
                                }
                            ),
                            fontSize = 12.sp,
                            lineHeight = 17.sp,
                            color = scheme.onSurfaceVariant,
                        )
                    }
                }
            }

            // Events & Journal entry (expanded with recent TierJournal switches in Stage 4)
            AdapteSettingGroup(title = stringResource(R.string.traffic_events_section)) {
                row { shape ->
                    AdapteNavRow(
                        title = stringResource(R.string.traffic_journal),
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
    val (label, color) = when (ping) {
        PlayerPing.Unknown -> stringResource(R.string.player_check_ping) to scheme.primary
        PlayerPing.Testing -> "…" to scheme.primary
        is PlayerPing.Measured -> stringResource(R.string.server_test_delay_value, ping.millis) to PingLevel.of(ping.millis).color
    }
    Surface(
        color = scheme.surfaceContainer,
        shape = CircleShape,
        modifier = Modifier
            .heightIn(min = 38.dp)
            .clip(CircleShape)
            .clickable(role = Role.Button, onClick = onClick),
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label,
                color = color,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
            )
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
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = scheme.surfaceContainer,
        modifier = modifier,
    ) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 14.dp)) {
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
