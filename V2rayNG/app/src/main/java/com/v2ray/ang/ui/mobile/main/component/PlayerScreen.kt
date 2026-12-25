package com.v2ray.ang.ui.mobile.main.component

import android.os.SystemClock
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.v2ray.ang.R
import com.v2ray.ang.ui.mobile.compose.PingLevel
import com.v2ray.ang.ui.mobile.compose.color
import com.v2ray.ang.ui.mobile.main.MainAction
import com.v2ray.ang.ui.mobile.main.ModeButton
import com.v2ray.ang.ui.mobile.main.PlayerPhase
import com.v2ray.ang.ui.mobile.main.PlayerPing
import com.v2ray.ang.ui.mobile.main.PlayerState
import com.v2ray.ang.ui.mobile.main.formatUptime
import com.v2ray.ang.ui.mobile.main.nameWithoutFlag
import com.v2ray.ang.util.CountryFlag
import kotlinx.coroutines.delay

private val COVER_MAX = 348.dp
private val COVER_MIN = 96.dp
private val CONTENT_MAX = 480.dp

/** The main screen: one server, its state and one big button. It knows nothing about the ViewModel. */
@Composable
internal fun PlayerScreen(
    state: PlayerState,
    hint: ModeHint?,
    isLoading: Boolean,
    onAction: (MainAction) -> Unit,
    onMenu: () -> Unit,
    onAdd: () -> Unit,
    onOpenList: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top))
    ) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), Arrangement.SpaceBetween) {
            IconButton(onClick = onMenu, Modifier.size(48.dp)) {
                Icon(painterResource(R.drawable.ic_tune_24dp), stringResource(R.string.acc_open_menu))
            }
            IconButton(onClick = onAdd, Modifier.size(48.dp)) {
                Icon(painterResource(R.drawable.ic_add_24dp), stringResource(R.string.acc_add))
            }
        }
        LoadingLine(isLoading)
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val controls: @Composable ColumnScope.() -> Unit = {
                PlayerControls(state, hint, onAction, onAdd, onOpenList)
            }
            if (maxWidth > maxHeight) {
                Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                    PlayerCover(state, Modifier.weight(1f).fillMaxHeight())
                    Column(
                        Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 28.dp),
                        content = controls
                    )
                }
            } else {
                Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                    PlayerCover(state, Modifier.weight(1f).fillMaxWidth())
                    // Scrolls only when a large font makes the text taller than the screen.
                    Column(
                        Modifier.widthIn(max = CONTENT_MAX).verticalScroll(rememberScrollState()).padding(horizontal = 28.dp),
                        content = controls
                    )
                }
            }
        }
        ServersBar(onOpenList)
    }
}

@Composable
internal fun LoadingLine(visible: Boolean) {
    AnimatedVisibility(visible) { LinearProgressIndicator(Modifier.fillMaxWidth()) }
}

@Composable
private fun PlayerCover(state: PlayerState, modifier: Modifier) {
    BoxWithConstraints(modifier.padding(horizontal = 32.dp, vertical = 12.dp), Alignment.Center) {
        val side = minOf(maxWidth, maxHeight, COVER_MAX)
        // With a huge font on a small screen the text matters more than the picture.
        if (side >= COVER_MIN) {
            FlagCover(
                name = state.name,
                on = state.phase.isOn,
                pinned = state.mode == ModeButton.PINNED || state.mode == ModeButton.FIND_REPLACEMENT,
                dimmed = state.phase == PlayerPhase.NO_REPLY || state.phase == PlayerPhase.OFFLINE,
                modifier = Modifier.size(side)
            )
        }
    }
}

@Composable
private fun PlayerControls(
    state: PlayerState,
    hint: ModeHint?,
    onAction: (MainAction) -> Unit,
    onAdd: () -> Unit,
    onOpenList: () -> Unit
) {
    Text(
        text = playerTitle(state),
        modifier = Modifier.fillMaxWidth().semantics { heading() },
        fontSize = 28.sp,
        lineHeight = 34.sp,
        fontWeight = FontWeight.SemiBold,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis
    )
    val status: @Composable (Modifier) -> Unit = {
        PlayerStatus(state, onPing = { onAction(MainAction.TestCurrentServer) }, it)
    }
    val pill: @Composable () -> Unit = { state.mode?.let { ModePill(it, onAction) } }
    // A long text wraps next to the button, so the button does not jump when the server stops answering.
    // The clock with the latency or a large font may not fit there and moves the button to its own line.
    if (state.phase != PlayerPhase.CONNECTED && LocalDensity.current.fontScale <= 1.15f) {
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            status(Modifier.weight(1f).padding(end = 12.dp))
            pill()
        }
    } else {
        FlowRow(
            Modifier.fillMaxWidth().padding(top = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            itemVerticalAlignment = Alignment.CenterVertically
        ) {
            status(Modifier.padding(end = 12.dp))
            pill()
        }
    }
    val live = state.phase.isOn
    val radius by animateDpAsState(if (live) 28.dp else 40.dp, label = "ButtonShape")
    Button(
        onClick = {
            when (state.phase) {
                PlayerPhase.NO_SERVERS -> onAdd()
                PlayerPhase.NOT_SELECTED -> onOpenList()
                PlayerPhase.CONNECTING -> onAction(MainAction.CancelConnecting)
                else -> onAction(MainAction.ToggleService)
            }
        },
        enabled = state.phase != PlayerPhase.LOADING,
        modifier = Modifier.fillMaxWidth().padding(top = 20.dp).heightIn(min = 80.dp),
        shape = RoundedCornerShape(radius)
    ) {
        Text(
            stringResource(
                when (state.phase) {
                    PlayerPhase.NO_SERVERS -> R.string.player_add_subscription
                    PlayerPhase.NOT_SELECTED -> R.string.player_choose_server
                    PlayerPhase.CONNECTING -> R.string.action_cancel
                    else -> if (live) R.string.player_disconnect else R.string.player_connect
                }
            ),
            fontSize = 20.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center
        )
    }
    // Without an answer there is no latency to tap, so the check gets its own button instead of the hint.
    if (state.phase.isFailure && state.ping != null) {
        TextButton(
            onClick = { onAction(MainAction.TestCurrentServer) },
            enabled = state.ping != PlayerPing.Testing,
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp).heightIn(min = 48.dp)
        ) {
            Text(
                stringResource(
                    if (state.ping == PlayerPing.Testing) R.string.connection_test_testing else R.string.player_check_connection
                ),
                fontSize = 15.sp
            )
        }
        return
    }
    // The space stays reserved, so a passing hint does not move the button.
    Box(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(top = 12.dp), Alignment.TopCenter) {
        // Keeps the words on screen while they fade out.
        val last = remember { arrayOfNulls<ModeHint>(1) }
        if (hint != null) last[0] = hint
        AnimatedVisibility(hint != null, enter = fadeIn(), exit = fadeOut()) {
            last[0]?.let { HintText(stringResource(it.text)) }
        }
    }
}

@Composable
private fun HintText(text: String) = Text(
    text,
    modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
    fontSize = 15.sp,
    lineHeight = 21.sp,
    textAlign = TextAlign.Center,
    color = MaterialTheme.colorScheme.onSurfaceVariant
)

@Composable
internal fun playerTitle(state: PlayerState): String = when (state.phase) {
    PlayerPhase.LOADING -> ""
    PlayerPhase.NO_SERVERS -> stringResource(R.string.player_no_servers)
    PlayerPhase.NOT_SELECTED -> stringResource(R.string.player_not_selected)
    else -> state.name.ifEmpty { null }?.let { remember(it) { nameWithoutFlagIfDrawn(it) } }
        ?: if (state.missing) stringResource(R.string.toast_server_not_found_in_group) else ""
}

internal fun nameWithoutFlagIfDrawn(name: String): String =
    if (CountryFlag.countryCode(name) != null) nameWithoutFlag(name) else name

@Composable
internal fun phaseText(phase: PlayerPhase): String = when (phase) {
    PlayerPhase.LOADING -> ""
    PlayerPhase.NO_SERVERS -> stringResource(R.string.player_no_servers_hint)
    PlayerPhase.NOT_SELECTED, PlayerPhase.OFF -> stringResource(R.string.player_off)
    PlayerPhase.CONNECTING -> stringResource(R.string.player_connecting)
    PlayerPhase.CONNECTED -> stringResource(R.string.player_connected)
    PlayerPhase.OFFLINE -> stringResource(R.string.diag_offline)
    PlayerPhase.SEARCHING -> stringResource(R.string.player_searching)
    PlayerPhase.NO_REPLY -> stringResource(R.string.player_no_reply)
}

/** Ticks only here, so the rest of the screen is not recomposed every second. */
@Composable
internal fun uptimeText(startedAt: Long): String {
    var now by remember(startedAt) { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(startedAt) {
        while (true) {
            now = SystemClock.elapsedRealtime()
            delay(1000 - (now - startedAt).mod(1000L))
        }
    }
    return formatUptime(startedAt, now)
}

@Composable
private fun PlayerStatus(state: PlayerState, onPing: () -> Unit, modifier: Modifier) {
    val phase = phaseText(state.phase)
    Row(modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        // The live region holds only the phase: a running clock must not be read out every second.
        Box(Modifier.semantics {
            liveRegion = LiveRegionMode.Polite
            contentDescription = phase
        }) {
            Text(
                text = if (state.startedAt > 0) uptimeText(state.startedAt) else phase,
                style = MaterialTheme.typography.bodyLarge.copy(fontFeatureSettings = "tnum"),
                color = if (state.phase == PlayerPhase.NO_REPLY) MaterialTheme.colorScheme.error
                else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        state.ping?.takeIf { state.phase == PlayerPhase.CONNECTED }?.let { ping ->
            val label = stringResource(R.string.player_check_ping)
            TextButton(onClick = onPing, Modifier.heightIn(min = 48.dp)) {
                when (ping) {
                    PlayerPing.Unknown -> Text(label)
                    PlayerPing.Testing -> {
                        val testing = stringResource(R.string.connection_test_testing)
                        Text("…", Modifier.semantics { contentDescription = testing }, fontSize = 16.sp)
                    }
                    is PlayerPing.Measured -> Text(
                        stringResource(R.string.server_test_delay_value, ping.millis),
                        fontSize = 16.sp,
                        color = PingLevel.of(ping.millis).color
                    )
                }
            }
        }
    }
}

/** Pins the server or gives it back to auto failover. Opens its settings when failover is off or does not act. */
@Composable
private fun ModePill(mode: ModeButton, onAction: (MainAction) -> Unit) {
    Surface(
        onClick = {
            onAction(
                when (mode) {
                    ModeButton.AUTO -> MainAction.SetAutoTiersPaused(true)
                    ModeButton.PINNED, ModeButton.FIND_REPLACEMENT -> MainAction.SetAutoTiersPaused(false)
                    ModeButton.ENABLE, ModeButton.INACTIVE -> MainAction.ConfigureAutoTiers
                }
            )
        },
        shape = CircleShape,
        color = MaterialTheme.colorScheme.secondaryContainer
    ) {
        Row(
            Modifier.heightIn(min = 48.dp).padding(start = 14.dp, end = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                painterResource(if (mode == ModeButton.PINNED) R.drawable.ic_lock_24dp else R.drawable.ic_refresh_24dp),
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
            Text(
                stringResource(
                    when (mode) {
                        ModeButton.ENABLE -> R.string.player_mode_enable
                        ModeButton.INACTIVE -> R.string.player_mode_inactive
                        ModeButton.AUTO -> R.string.auto_tier_mode_auto
                        ModeButton.PINNED -> R.string.auto_tier_mode_pinned
                        ModeButton.FIND_REPLACEMENT -> R.string.player_mode_find
                    }
                ),
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium
            )
        }
    }
}

@Composable
private fun ServersBar(onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp),
        color = MaterialTheme.colorScheme.surfaceContainer
    ) {
        Column {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 68.dp).padding(horizontal = 28.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(stringResource(R.string.player_servers), fontSize = 17.sp, fontWeight = FontWeight.Medium)
                Icon(painterResource(R.drawable.ic_expand_less_24dp), contentDescription = null)
            }
            Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars))
        }
    }
}
