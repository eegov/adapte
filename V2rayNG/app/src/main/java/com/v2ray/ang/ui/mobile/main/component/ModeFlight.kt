package com.v2ray.ang.ui.mobile.main.component

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import com.v2ray.ang.R
import com.v2ray.ang.ui.mobile.compose.LocalLiveColors
import com.v2ray.ang.ui.mobile.compose.live
import com.v2ray.ang.ui.mobile.compose.liveBackground
import com.v2ray.ang.ui.mobile.compose.ramp
import com.v2ray.ang.ui.mobile.main.ModeButton
import kotlin.math.PI
import kotlin.math.sin

/** The lock appears on the flag and flies into the mode button. The mode itself has already changed by then. */
@Stable
internal class ModeFlight {
    private val progress = Animatable(1f)
    val part: Float get() = progress.value
    var pinned by mutableStateOf(false)
        private set
    var shown by mutableStateOf(false)
        private set

    suspend fun play(pinned: Boolean) {
        // A second tap changes the badge that is already on screen instead of starting from nothing.
        val start = if (part < LEAVES) maxOf(part.coerceAtMost(SHOWN), 0f) else 0f
        this.pinned = pinned
        try {
            shown = true
            progress.snapTo(start)
            progress.animateTo(1f, tween(((1f - start) * 1100).toInt(), easing = LinearEasing))
        } finally {
            if (part >= 1f) shown = false
        }
    }

    suspend fun finish() {
        progress.snapTo(1f)
        shown = false
    }

    /** The icon of the button waits for the flying one. */
    val buttonIconAlpha: Float get() = if (part >= 1f) 1f else ramp(part, 0.82f, 0.95f)

    /** The flag gives way under the lock and swings when it is set free. */
    val coverScale: Float get() = if (pinned) 1f - 0.07f * swing else 1f
    val coverTurn: Float get() = if (pinned) 0f else 10f * swing
    private val swing: Float get() = if (part >= 1f) 0f else sin(PI * ramp(part, 0f, 0.6f)).toFloat()

    companion object {
        const val SHOWN = 0.2f
        const val LEAVES = 0.5f
    }
}

internal val ModeButton?.isPinned: Boolean get() = this == ModeButton.PINNED || this == ModeButton.FIND_REPLACEMENT

@Composable
internal fun rememberModeFlight(mode: ModeButton?, server: String, enabled: Boolean): ModeFlight {
    val flight = remember { ModeFlight() }
    val last = remember { arrayOfNulls<Any>(2) }
    LaunchedEffect(mode, server) {
        val before = last[0] as ModeButton?
        val sameServer = last[1] == server
        last[0] = mode
        last[1] = server
        val toggled = before != null && mode != null && before.isPinned != mode.isPinned &&
            setOf(before, mode) == setOf(ModeButton.AUTO, ModeButton.PINNED)
        if (toggled && sameServer && enabled) flight.play(mode.isPinned) else if (flight.shown) flight.finish()
    }
    return flight
}

/** Lies over the whole main screen and never takes touches. */
@Composable
internal fun ModeBadge(flight: ModeFlight, sheet: ListSheetState, modifier: Modifier) {
    if (!flight.shown) return
    val colors = LocalLiveColors.current
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Box(
        modifier
            .size(96.dp)
            .graphicsLayer {
                val part = flight.part
                val fly = ramp(part, ModeFlight.LEAVES, 0.95f).let { it * it * (3 - 2 * it) }
                val from = sheet.cover.center
                val to = if (sheet.modeButton.isEmpty) from else {
                    // The icon stands at the start edge of the button.
                    val inset = 23.dp.toPx()
                    Offset(
                        if (rtl) sheet.modeButton.right - inset else sheet.modeButton.left + inset,
                        sheet.modeButton.center.y
                    )
                }
                val at = lerp(from, to, fly)
                translationX = at.x - size.width / 2
                translationY = at.y - size.height / 2
                val zoom = lerp(0.4f, 1f, ramp(part, 0f, ModeFlight.SHOWN)) * lerp(1f, 0.25f, fly)
                scaleX = zoom
                scaleY = zoom
                alpha = if (sheet.cover.isEmpty) 0f else
                    ramp(part, 0f, 0.1f) * (1f - ramp(part, 0.85f, 1f)) * (1f - ramp(sheet.value, 0f, 0.3f))
            }
            .clip(CircleShape)
            .liveBackground(colors) { primary },
        Alignment.Center
    ) {
        val icon = if (flight.pinned) R.drawable.ic_lock_24dp else R.drawable.ic_refresh_24dp
        // A second tap in flight changes the picture, see the button in PlayerScreen.
        key(icon) {
            Icon(
                painterResource(icon),
                tint = live { onPrimary },
                contentDescription = null,
                modifier = Modifier.size(44.dp)
            )
        }
    }
}
