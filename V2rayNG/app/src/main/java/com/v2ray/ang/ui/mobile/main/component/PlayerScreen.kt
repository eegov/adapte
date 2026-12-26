package com.v2ray.ang.ui.mobile.main.component

import android.os.SystemClock
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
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
import com.v2ray.ang.ui.mobile.compose.LocalLiveColors
import com.v2ray.ang.ui.mobile.compose.PingLevel
import com.v2ray.ang.ui.mobile.compose.Themed
import com.v2ray.ang.ui.mobile.compose.color
import com.v2ray.ang.ui.mobile.compose.live
import com.v2ray.ang.ui.mobile.compose.liveBackground
import com.v2ray.ang.ui.mobile.compose.pressFeedback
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

/**
 * The main screen: one server, its state and one big button. It knows nothing about the ViewModel.
 *
 * With a [sheet] it only leaves a place for the flag. The flag itself lies above both screens and flies between them.
 */
@Composable
internal fun PlayerScreen(
    state: PlayerState,
    hint: ModeHint?,
    isLoading: Boolean,
    onAction: (MainAction) -> Unit,
    onMenu: () -> Unit,
    onAdd: () -> Unit,
    onOpenList: () -> Unit,
    modifier: Modifier = Modifier,
    onServerCard: (() -> Unit)? = null,
    sheet: ListSheetState? = null,
    flight: ModeFlight? = null
) {
    Column(
        modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top))
    ) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), Arrangement.SpaceBetween) {
            IconButton(onClick = onMenu, Modifier.size(48.dp)) {
                Icon(painterResource(R.drawable.ic_tune_24dp), live { onSurface }, stringResource(R.string.title_settings))
            }
            // With servers it stands next to the groups in the list.
            if (state.phase == PlayerPhase.NO_SERVERS) IconButton(onClick = onAdd, Modifier.size(48.dp)) {
                Icon(painterResource(R.drawable.ic_add_24dp), live { onSurface }, stringResource(R.string.acc_add))
            }
        }
        LoadingLine(isLoading)
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val controls: @Composable ColumnScope.() -> Unit = {
                PlayerControls(state, hint, sheet, flight, onAction, onAdd, onOpenList, onServerCard)
            }
            if (maxWidth > maxHeight) {
                Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                    PlayerCover(state, sheet, Modifier.weight(1f).fillMaxHeight())
                    Column(
                        Modifier.weight(1f).scrollWhenTall().padding(horizontal = 28.dp),
                        content = controls
                    )
                }
            } else {
                Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                    PlayerCover(state, sheet, Modifier.weight(1f).fillMaxWidth())
                    // Scrolls only when a large font makes the text taller than the screen.
                    Column(
                        Modifier.widthIn(max = CONTENT_MAX).scrollWhenTall().padding(horizontal = 28.dp),
                        content = controls
                    )
                }
            }
        }
        ServersBar(onOpenList, Modifier.track(sheet) { travelPx = it.top })
    }
}

/** An enabled scroll takes every vertical drag, even with nothing to scroll, and the list could not be pulled up. */
@Composable
private fun Modifier.scrollWhenTall(): Modifier {
    val state = rememberScrollState()
    val tall by remember { derivedStateOf { state.maxValue in 1 until Int.MAX_VALUE } }
    return verticalScroll(state, enabled = tall)
}

@Composable
internal fun LoadingLine(visible: Boolean) {
    AnimatedVisibility(visible) { Themed { LinearProgressIndicator(Modifier.fillMaxWidth()) } }
}

@Composable
private fun PlayerCover(state: PlayerState, sheet: ListSheetState?, modifier: Modifier) {
    BoxWithConstraints(modifier.padding(horizontal = 32.dp, vertical = 12.dp), Alignment.Center) {
        val side = minOf(maxWidth, maxHeight, COVER_MAX)
        // With a huge font on a small screen the text matters more than the picture.
        val place = Modifier.size(if (side >= COVER_MIN) side else 0.dp)
        if (sheet != null) Box(place.track(sheet) { cover = it })
        else FlagCover(state.name, state.phase, state.mode.isPinned, place, flagCode = state.flagCode)
    }
}

@Composable
private fun PlayerControls(
    state: PlayerState,
    hint: ModeHint?,
    sheet: ListSheetState?,
    flight: ModeFlight?,
    onAction: (MainAction) -> Unit,
    onAdd: () -> Unit,
    onOpenList: () -> Unit,
    onServerCard: (() -> Unit)?
) {
    val colors = LocalLiveColors.current
    Text(
        text = playerTitle(state),
        color = live { onSurface },
        modifier = Modifier
            .fadeOnFold(sheet)
            .fillMaxWidth()
            .wrapContentWidth(Alignment.Start)
            .then(
                if (onServerCard == null) Modifier else Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(onClickLabel = stringResource(R.string.server_details), onClick = onServerCard)
            )
            .semantics { heading() },
        fontSize = 28.sp,
        lineHeight = 34.sp,
        fontWeight = FontWeight.SemiBold,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis
    )
    val status: @Composable (Modifier) -> Unit = {
        PlayerStatus(state, onPing = { onAction(MainAction.TestCurrentServer) }, it)
    }
    val pill: @Composable () -> Unit = { state.mode?.let { ModePill(it, sheet, flight, onAction) } }
    // A long text wraps next to the button, so the button does not jump when the server stops answering.
    // The clock with the latency or a large font may not fit there and moves the button to its own line.
    if (state.phase != PlayerPhase.CONNECTED && LocalDensity.current.fontScale <= 1.15f) {
        Row(Modifier.fadeOnFold(sheet).fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            status(Modifier.weight(1f).padding(end = 12.dp))
            pill()
        }
    } else {
        FlowRow(
            Modifier.fadeOnFold(sheet).fillMaxWidth().padding(top = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            itemVerticalAlignment = Alignment.CenterVertically
        ) {
            status(Modifier.padding(end = 12.dp))
            pill()
        }
    }
    val live = state.phase.isOn
    val enabled = state.phase != PlayerPhase.LOADING
    val radius = animateDpAsState(
        mainButtonRadius(live), MaterialTheme.motionScheme.fastSpatialSpec(), label = "ButtonShape"
    )
    Button(
        onClick = {
            when (state.phase) {
                PlayerPhase.NO_SERVERS -> onAdd()
                PlayerPhase.NOT_SELECTED -> onOpenList()
                PlayerPhase.CONNECTING -> onAction(MainAction.CancelConnecting)
                else -> onAction(MainAction.ToggleService)
            }
        },
        enabled = enabled,
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 20.dp)
            .track(sheet) { mainButton = it }
            .moveWithBody(sheet)
            .pressFeedback(enabled)
            .graphicsLayer {
                shape = RoundedCornerShape(radius.value.coerceAtLeast(0.dp))
                clip = true
            }
            .drawBehind { drawRect(if (enabled) colors[{ primary }] else colors[{ surfaceContainerHigh }]) }
            .heightIn(min = 80.dp),
        shape = RectangleShape,
        colors = ButtonDefaults.buttonColors(
            containerColor = Color.Transparent, disabledContainerColor = Color.Transparent
        )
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
            color = if (enabled) live { onPrimary } else live { onSurfaceVariant },
            fontSize = 20.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center
        )
    }
    // One place of one height in the middle between the button and the bar, so nothing on the screen moves when the
    // words in it change. It has room for two lines of a hint.
    val place = with(LocalDensity.current) { HINT_LINE.toDp() * 2 } + 18.dp
    Box(Modifier.fadeOnFold(sheet).fillMaxWidth().heightIn(min = place), Alignment.Center) {
        // Without an answer there is no latency to tap, so the check gets its own button instead of the hint.
        if (state.phase.isFailure && state.ping != null) CheckButton(state.ping == PlayerPing.Testing) {
            onAction(MainAction.TestCurrentServer)
        } else PassingHint(hint)
    }
}

internal fun mainButtonRadius(on: Boolean) = if (on) 28.dp else 40.dp

/** The words of the main screen give way to the same words on the capsule. */
private fun Modifier.fadeOnFold(sheet: ListSheetState?): Modifier = if (sheet == null) this else graphicsLayer {
    compositingStrategy = CompositingStrategy.ModulateAlpha
    alpha = sheet.playerAlpha
}

/** Keeps the button exactly under the body of the capsule until the body has replaced it. */
private fun Modifier.moveWithBody(sheet: ListSheetState?): Modifier = if (sheet == null) this else graphicsLayer {
    val from = sheet.mainButton
    val to = sheet.body
    if (sheet.value <= 0f || from.isEmpty || to.isEmpty) return@graphicsLayer
    translationX = to.center.x - from.center.x
    translationY = to.center.y - from.center.y
    scaleX = to.width / from.width
    scaleY = to.height / from.height
    alpha = sheet.buttonAlpha
}

@Composable
private fun CheckButton(testing: Boolean, onClick: () -> Unit) {
    TextButton(
        onClick = onClick,
        enabled = !testing,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
    ) {
        Text(
            stringResource(
                if (testing) R.string.connection_test_testing else R.string.player_check_connection
            ),
            color = if (testing) live { onSurfaceVariant } else live { primary },
            fontSize = 15.sp
        )
    }
}

@Composable
private fun PassingHint(hint: ModeHint?) {
    // Keeps the words on screen while they fade out.
    val last = remember { arrayOfNulls<ModeHint>(1) }
    if (hint != null) last[0] = hint
    AnimatedVisibility(hint != null, enter = fadeIn(), exit = fadeOut()) {
        last[0]?.let { HintText(stringResource(it.text)) }
    }
}

private val HINT_LINE = 21.sp

@Composable
private fun HintText(text: String) = Text(
    text,
    modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
    fontSize = 15.sp,
    lineHeight = HINT_LINE,
    textAlign = TextAlign.Center,
    color = live { onSurfaceVariant }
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
                color = if (state.phase == PlayerPhase.NO_REPLY) live { error } else live { onSurfaceVariant }
            )
        }
        state.ping?.takeIf { state.phase == PlayerPhase.CONNECTED }?.let { ping ->
            val label = stringResource(R.string.player_check_ping)
            TextButton(onClick = onPing, Modifier.heightIn(min = 48.dp)) {
                when (ping) {
                    PlayerPing.Unknown -> Text(label, live { primary })
                    PlayerPing.Testing -> {
                        val testing = stringResource(R.string.connection_test_testing)
                        Text("…", live { primary }, Modifier.semantics { contentDescription = testing }, fontSize = 16.sp)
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
private fun ModePill(mode: ModeButton, sheet: ListSheetState?, flight: ModeFlight?, onAction: (MainAction) -> Unit) {
    Row(
        Modifier
            .track(sheet) { modeButton = it }
            .pressFeedback(pressedScale = 0.94f)
            .clip(CircleShape)
            .liveBackground(LocalLiveColors.current) { secondaryContainer }
            .clickable(role = Role.Button) {
                onAction(
                    when (mode) {
                        ModeButton.AUTO -> MainAction.SetAutoTiersPaused(true)
                        ModeButton.PINNED, ModeButton.FIND_REPLACEMENT -> MainAction.SetAutoTiersPaused(false)
                        ModeButton.ENABLE -> MainAction.RequestEnableAutoTiers
                        ModeButton.INACTIVE -> MainAction.ConfigureAutoTiers
                    }
                )
            }
            .heightIn(min = 48.dp)
            .padding(start = 14.dp, end = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        val icon = if (mode == ModeButton.PINNED) R.drawable.ic_lock_24dp else R.drawable.ic_refresh_24dp
        // An Icon with a ColorProducer keeps drawing its first picture, so another picture needs a new Icon.
        key(icon) {
            Icon(
                painterResource(icon),
                tint = live { onSecondaryContainer },
                contentDescription = null,
                modifier = Modifier.size(18.dp).graphicsLayer { alpha = flight?.buttonIconAlpha ?: 1f }
            )
        }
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
            color = live { onSecondaryContainer },
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium
        )
    }
}

internal val BAR_RADIUS = 32.dp

@Composable
private fun ServersBar(onClick: () -> Unit, modifier: Modifier) {
    Column(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(topStart = BAR_RADIUS, topEnd = BAR_RADIUS))
            .liveBackground(LocalLiveColors.current) { surfaceContainer }
            .clickable(role = Role.Button, onClick = onClick)
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 68.dp).padding(horizontal = 28.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                stringResource(R.string.player_servers), live { onSurface }, fontSize = 17.sp, fontWeight = FontWeight.Medium
            )
            Icon(painterResource(R.drawable.ic_expand_less_24dp), live { onSurface }, contentDescription = null)
        }
        Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars))
    }
}
