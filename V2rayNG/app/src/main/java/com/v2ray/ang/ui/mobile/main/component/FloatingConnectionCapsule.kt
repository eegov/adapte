package com.v2ray.ang.ui.mobile.main.component

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.v2ray.ang.R
import com.v2ray.ang.dto.TrafficStatsSnapshot
import com.v2ray.ang.ui.mobile.compose.AppMotion
import com.v2ray.ang.ui.mobile.compose.LocalDarkTheme
import com.v2ray.ang.ui.mobile.compose.pressFeedback
import com.v2ray.ang.ui.mobile.compose.rememberPowerSave
import com.v2ray.ang.ui.mobile.main.MainAction
import com.v2ray.ang.ui.mobile.main.ModeButton
import com.v2ray.ang.ui.mobile.main.PlayerPhase
import com.v2ray.ang.ui.mobile.main.PlayerState
import com.v2ray.ang.ui.mobile.main.TrafficFormat

internal data class CapsulePalette(
    val body: Color,
    val content: Color,
    val secondaryBg: Color,
    val secondaryContent: Color,
    val powerBg: Color,
    val powerContent: Color,
)

/**
 * Three-tone Metrolist-style capsule colors derived from the active [ColorScheme].
 * Works across all flag palettes, gray OFF schemes, and Android 12+ Dynamic Color.
 */
internal fun resolveCapsulePalette(
    scheme: ColorScheme,
    darkTheme: Boolean,
    phase: PlayerPhase,
): CapsulePalette = when {
    phase.isOn -> if (darkTheme) {
        CapsulePalette(
            body = scheme.primary,
            content = scheme.onPrimary,
            secondaryBg = scheme.primaryContainer,
            secondaryContent = scheme.onPrimaryContainer,
            powerBg = scheme.onPrimaryContainer,
            powerContent = scheme.onPrimary,
        )
    } else {
        CapsulePalette(
            body = scheme.primary,
            content = scheme.onPrimary,
            secondaryBg = lerp(scheme.primary, scheme.onPrimaryContainer, 0.45f),
            secondaryContent = scheme.primaryContainer,
            powerBg = scheme.primaryContainer,
            powerContent = scheme.onPrimaryContainer,
        )
    }

    phase == PlayerPhase.CONNECTING -> CapsulePalette(
        body = scheme.secondaryContainer,
        content = scheme.onSecondaryContainer,
        secondaryBg = scheme.surfaceContainer,
        secondaryContent = scheme.onSurface,
        powerBg = scheme.primary,
        powerContent = scheme.onPrimary,
    )

    else -> CapsulePalette(
        body = scheme.surfaceContainerHigh,
        content = scheme.onSurface,
        secondaryBg = scheme.surfaceContainer,
        secondaryContent = scheme.onSurface,
        powerBg = scheme.primary,
        powerContent = scheme.onPrimary,
    )
}

internal fun modeActionFor(mode: ModeButton): MainAction = when (mode) {
    ModeButton.AUTO -> MainAction.SetAutoTiersPaused(true)
    ModeButton.PINNED, ModeButton.FIND_REPLACEMENT -> MainAction.SetAutoTiersPaused(false)
    ModeButton.ENABLE -> MainAction.RequestEnableAutoTiers
    ModeButton.INACTIVE -> MainAction.ConfigureAutoTiers
}

internal fun modeLabelRes(mode: ModeButton): Int = when (mode) {
    ModeButton.ENABLE -> R.string.player_mode_enable
    ModeButton.INACTIVE -> R.string.player_mode_inactive
    ModeButton.AUTO -> R.string.auto_tier_mode_auto
    ModeButton.PINNED -> R.string.auto_tier_mode_pinned
    ModeButton.FIND_REPLACEMENT -> R.string.player_mode_find
}

/**
 * Floating Metrolist-style connection pill shown above the bottom navigation bar on Servers and Settings tabs.
 */
@Composable
internal fun FloatingConnectionCapsule(
    state: PlayerState,
    traffic: TrafficStatsSnapshot,
    serverKey: String,
    onAction: (MainAction) -> Unit,
    onOpenTraffic: () -> Unit,
    onLocateServer: () -> Unit,
    onChooseServer: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val darkTheme = LocalDarkTheme.current
    val targetPalette = resolveCapsulePalette(scheme, darkTheme, state.phase)

    val bodyColor by animateColorAsState(targetPalette.body, label = "CapsuleBody")
    val contentColor by animateColorAsState(targetPalette.content, label = "CapsuleContent")
    val secBg by animateColorAsState(targetPalette.secondaryBg, label = "CapsuleSecBg")
    val secFg by animateColorAsState(targetPalette.secondaryContent, label = "CapsuleSecFg")
    val powerBg by animateColorAsState(targetPalette.powerBg, label = "CapsulePowerBg")
    val powerFg by animateColorAsState(targetPalette.powerContent, label = "CapsulePowerFg")

    val isLive = state.phase.isOn
    val isConnecting = state.phase == PlayerPhase.CONNECTING
    val isActiveOrConnecting = isLive || isConnecting
    val powerCorner by animateDpAsState(
        targetValue = if (isActiveOrConnecting) 14.dp else 22.dp,
        animationSpec = AppMotion.fastSpatialSpec(),
        label = "CapsulePowerCorner",
    )
    val powerSave = rememberPowerSave()

    val title = playerTitle(state)
    val subtitle = when (state.phase) {
        PlayerPhase.CONNECTED -> TrafficFormat.formatCapsuleSpeed(traffic.proxyDownBps, traffic.directDownBps)
        else -> phaseText(state.phase)
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .pressFeedback(pressedScale = 0.985f),
        shape = CircleShape,
        color = bodyColor,
        contentColor = contentColor,
        shadowElevation = 6.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 60.dp)
                .padding(start = 10.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .clip(CircleShape)
                    .combinedClickable(
                        onClickLabel = stringResource(R.string.capsule_open_traffic),
                        onLongClickLabel = stringResource(R.string.title_locate_selected_config),
                        onClick = onOpenTraffic,
                        onLongClick = onLocateServer,
                    )
                    .padding(horizontal = 5.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                CookieFlag(
                    name = state.name,
                    size = 40.dp,
                    scalloped = state.mode == ModeButton.AUTO && !isConnecting && isLive,
                    spin = state.phase == PlayerPhase.CONNECTED || state.phase == PlayerPhase.SEARCHING,
                    fast = state.phase == PlayerPhase.SEARCHING,
                    connecting = isConnecting,
                    dimmed = state.phase == PlayerPhase.NO_REPLY || state.phase == PlayerPhase.OFFLINE,
                    off = !isActiveOrConnecting,
                    flagCode = state.flagCode,
                    ringColor = contentColor,
                    outlineColor = contentColor,
                )

                Column(modifier = Modifier.weight(1f)) {
                    key(serverKey, title) {
                        Text(
                            text = title,
                            color = contentColor,
                            fontSize = 15.sp,
                            lineHeight = 20.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.basicMarquee(
                                iterations = if (powerSave) 0 else 1,
                                initialDelayMillis = 3_000,
                                velocity = 30.dp,
                            ),
                        )
                    }
                    Text(
                        text = subtitle,
                        color = contentColor.copy(alpha = if (isActiveOrConnecting) 0.84f else 0.72f),
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontSize = 12.sp,
                            lineHeight = 16.sp,
                            fontFeatureSettings = "tnum",
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                state.mode?.let { mode ->
                    val modeDesc = stringResource(modeLabelRes(mode))
                    Surface(
                        color = secBg,
                        contentColor = secFg,
                        shape = CircleShape,
                        modifier = Modifier
                            .size(44.dp)
                            .pressFeedback(pressedScale = 0.92f),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .clickable(role = Role.Button) {
                                    onAction(modeActionFor(mode))
                                }
                                .semantics { contentDescription = modeDesc },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                painter = painterResource(
                                    if (mode == ModeButton.PINNED) R.drawable.ic_lock_24dp
                                    else R.drawable.ic_refresh_24dp
                                ),
                                contentDescription = null,
                                tint = secFg,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }

                val powerDesc = stringResource(
                    when {
                        isConnecting -> R.string.action_cancel
                        isLive -> R.string.player_disconnect
                        state.phase == PlayerPhase.NOT_SELECTED -> R.string.player_choose_server
                        else -> R.string.player_connect
                    }
                )
                val powerShape = RoundedCornerShape(powerCorner.coerceAtLeast(0.dp))
                Surface(
                    color = powerBg,
                    contentColor = powerFg,
                    shape = powerShape,
                    modifier = Modifier
                        .size(44.dp)
                        .pressFeedback(pressedScale = 0.92f),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .clickable(role = Role.Button) {
                                when (state.phase) {
                                    PlayerPhase.CONNECTING -> onAction(MainAction.CancelConnecting)
                                    PlayerPhase.NOT_SELECTED -> onChooseServer()
                                    else -> onAction(MainAction.ToggleService)
                                }
                            }
                            .semantics { contentDescription = powerDesc },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_power_24dp),
                            contentDescription = null,
                            tint = powerFg,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
        }
    }
}
