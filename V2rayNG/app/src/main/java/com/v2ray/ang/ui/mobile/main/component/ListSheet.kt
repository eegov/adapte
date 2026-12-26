package com.v2ray.ang.ui.mobile.main.component

import androidx.compose.animation.core.animate
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChangeIgnoreConsumed
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import com.v2ray.ang.ui.mobile.compose.AppMotion
import com.v2ray.ang.ui.mobile.compose.fine
import com.v2ray.ang.ui.mobile.compose.ramp
import kotlin.math.abs
import kotlin.math.sign
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** On this part of the way the main screen folds into the capsule. The rest belongs to the list alone. */
private const val FOLDED = 0.4f

/** Here the moving main button has turned into the body of the capsule, before the list can reach the button. */
private const val BODY_TAKES_OVER = 0.06f

/** The flying flag lies on the flag of the capsule and is no longer needed. */
private const val FLAG_LANDED = 0.54f

/**
 * One value moves the main screen into the capsule and back: 0 is the main screen, 1 is the server list.
 * A finger and a spring change the same value, so either can take over from the other at any point.
 *
 * Read [value] only while laying out or drawing. Composition uses [atPlayer] and [playerShown], which rarely change.
 */
@Stable
internal class ListSheetState(open: Boolean, private val scope: CoroutineScope) {
    var value by mutableFloatStateOf(if (open) 1f else 0f)
        private set
    val atPlayer by derivedStateOf { value <= 0f }
    val playerShown by derivedStateOf { value < 1f }
    val listShown by derivedStateOf { value > 0f }
    val coverShown by derivedStateOf { value < FLAG_LANDED }

    /** The top of the "Servers" bar, where the list starts to rise. */
    var travelPx by mutableFloatStateOf(0f)

    /** Height of the part above the rows that pulls the list down. */
    var headerPx = 0

    // Places in the coordinates of the root, measured by [track].
    var root: LayoutCoordinates? = null
    var cover by mutableStateOf(Rect.Zero)
    var modeButton by mutableStateOf(Rect.Zero)
    var mainButton by mutableStateOf(Rect.Zero)
    var capsule by mutableStateOf(Rect.Zero)

    /** How far the main screen has folded. Goes a little below 0 with the spring, so the flag still bounces. */
    val fold: Float
        get() = if (value <= 0f) value / 2 else ramp(value, 0f, FOLDED).let { it * it * (3 - 2 * it) }

    /** The one body that is the main button at first and the capsule at the end. */
    val body: Rect
        get() = if (mainButton.isEmpty || capsule.isEmpty) capsule else lerp(mainButton, capsule, fold.coerceIn(0f, 1f))

    /** The size of what is written on the [body], compared to the open capsule. */
    val bodyZoom: Float
        get() = if (capsule.isEmpty) 1f else body.let { minOf(it.width / capsule.width, it.height / capsule.height) }

    /**
     * The only flag on screen, on its way from [cover] to its place in the moving [body]. It gets small before it gets
     * down, so it does not cover the name in the capsule.
     *
     * @param inset from the start edge of the capsule to the middle of its flag.
     */
    fun flagPlace(inset: Float, side: Float, rtl: Boolean): Rect {
        if (capsule.isEmpty) return cover
        val zoom = bodyZoom
        val aside = (capsule.width / 2 - inset) * zoom
        val body = body
        val down = fold
        val shrink = 1f - (1f - down) * (1f - down)
        return Rect(
            Offset(
                lerp(cover.center.x, if (rtl) body.center.x + aside else body.center.x - aside, shrink),
                lerp(cover.center.y, body.center.y, down)
            ),
            lerp(cover.width, side * zoom, shrink).coerceAtLeast(0f) / 2
        )
    }

    // What is seen at which part of the way. The words change on the body while it moves, the rows wait for the flag.
    val playerAlpha: Float get() = 1f - ramp(value, 0f, 0.12f)
    val buttonAlpha: Float get() = if (value < BODY_TAKES_OVER) 1f else 0f
    val bodyAlpha: Float get() = ramp(value, 0f, BODY_TAKES_OVER)
    val capsuleAlpha: Float get() = ramp(value, 0.04f, 0.14f)
    val listAlpha: Float get() = ramp(value, 0.32f, 0.45f)
    /** The flag of the capsule appears under the flying one, which leaves only after that. */
    val capsuleFlagAlpha: Float get() = ramp(value, FOLDED, 0.46f)
    val coverAlpha: Float get() = 1f - ramp(value, 0.46f, FLAG_LANDED)

    /** How [value] follows a finger that moves up: 1 grows, -1 falls. */
    private var upward = 1f
    /** Where the sheet goes when no finger holds it. A drag changes it only by its [release]. */
    var target = open
        private set
    private var settling: Job? = null

    /** The rest of a spring is invisible, and a finger that comes then wants to scroll. */
    val catchable: Boolean get() = value > 0.02f && value < 0.98f

    fun settle(open: Boolean, velocity: Float = 0f) {
        target = open
        settling?.cancel()
        settling = scope.launch {
            animate(value, if (open) 1f else 0f, velocity, AppMotion.defaultSpatialSpec<Float>().fine()) { next, _ ->
                value = next
            }
        }
    }

    /** Follows a change that did not come from here, such as a tap or "Back". */
    fun follow(open: Boolean) {
        if (open == target) return
        // The pull of the capsule is over, so a finger that catches the sheet now leads it the usual way.
        upward = 1f
        settle(open)
    }

    /** Undoes a drag that did not end with a finger up. */
    fun cancel() = settle(target)

    fun canStart(at: Offset): Boolean = value < 0.5f || at.y < headerPx || capsule.contains(at)

    /** Takes the sheet from its spring. False when a finger that starts at [at] has nothing to pull this way. */
    fun grab(up: Boolean, at: Offset): Boolean {
        if (!catchable) upward = when {
            value < 0.5f -> if (up) 1f else return false
            // The capsule is the folded main screen, so it unfolds whichever way it is pulled.
            capsule.contains(at) -> if (up) -1f else 1f
            else -> if (up) return false else 1f
        }
        settling?.cancel()
        return true
    }

    fun dragBy(deltaY: Float) {
        if (travelPx > 0f) value = (value - upward * deltaY / travelPx).coerceIn(0f, 1f)
    }

    /** Ends a drag and returns whether it leads to the list. */
    fun release(velocityY: Float, flingPx: Float): Boolean {
        val velocity = if (travelPx > 0f) -upward * velocityY / travelPx else 0f
        val open = if (abs(velocityY) > flingPx) velocity > 0f else value > 0.5f
        settle(open, velocity)
        return open
    }
}

@Composable
internal fun rememberListSheetState(open: Boolean): ListSheetState {
    val scope = rememberCoroutineScope()
    return remember { ListSheetState(open, scope) }
}

/** One touch of the sheet, from the finger down to the finger up. */
internal class SheetGesture(
    private val sheet: ListSheetState,
    down: PointerInputChange,
    private val slop: Float,
    private val flingPx: Float,
    private val onReleased: (Boolean) -> Unit
) {
    private val start = down.position
    private val tracker = VelocityTracker().apply { addPointerInputChange(down) }
    private var total = Offset.Zero
    var dragging = false
        private set

    /** Returns false when the touch is over or belongs to somebody else. */
    fun follow(change: PointerInputChange): Boolean {
        if (change.changedToUpIgnoreConsumed()) {
            // The system took the touch, for example for the "home" gesture: Compose lifts the finger, already consumed.
            if (change.isConsumed) abandon()
            if (dragging) {
                // After a slow frame the last part of the way comes together with the end of the touch.
                sheet.dragBy(change.positionChangeIgnoreConsumed().y)
                // A finger that rested before it went up has no speed, and only this event tells the tracker so.
                tracker.addPointerInputChange(change)
                change.consume()
                dragging = false
                onReleased(sheet.release(tracker.calculateVelocity().y, flingPx))
            }
            return false
        }
        if (!dragging && change.isConsumed && total != Offset.Zero) return false
        val delta = change.positionChangeIgnoreConsumed()
        // With the points between two frames: without them a slow frame looks like a finger that stopped.
        tracker.addPointerInputChange(change)
        if (dragging) {
            sheet.dragBy(delta.y)
            change.consume()
            return true
        }
        total += delta
        if (abs(total.x) > slop && abs(total.x) > abs(total.y)) return false
        if (abs(total.y) > slop) {
            if (change.isConsumed || !sheet.grab(up = total.y < 0f, start)) return false
            dragging = true
            // The way beyond the slop already belongs to the drag, or the sheet lags behind the finger.
            sheet.dragBy(total.y - slop * sign(total.y))
            change.consume()
        }
        return true
    }

    /** The touch ended without a finger up, so nothing has been chosen. */
    fun abandon() {
        if (!dragging) return
        dragging = false
        sheet.cancel()
    }
}

/**
 * Drags the sheet. It sits on the root, because everything inside moves under the finger. At rest the children come
 * first and the open list keeps its scrolling. A moving sheet can be caught anywhere, taps still reach the children.
 */
internal fun Modifier.sheetDrag(sheet: ListSheetState, enabled: Boolean, onReleased: (Boolean) -> Unit): Modifier =
    if (!enabled) this else pointerInput(sheet) {
        val flingPx = 400.dp.toPx()
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val moving = sheet.catchable
            if (!moving && !sheet.canStart(down.position)) return@awaitEachGesture
            val gesture = SheetGesture(sheet, down, viewConfiguration.touchSlop, flingPx, onReleased)
            try {
                while (true) {
                    // A drag goes before the children, so what is consumed there can only be a touch taken by the system.
                    val pass = if (moving || gesture.dragging) PointerEventPass.Initial else PointerEventPass.Main
                    val change = awaitPointerEvent(pass).changes.firstOrNull { it.id == down.id } ?: break
                    if (!gesture.follow(change)) break
                }
            } finally {
                gesture.abandon()
            }
        }
    }

/** The root of the sheet: measures the way until the main screen has reported its bar. */
internal fun Modifier.sheetRoot(sheet: ListSheetState): Modifier = onPlaced {
    sheet.root = it
    if (sheet.travelPx == 0f) sheet.travelPx = it.size.height * 0.85f
}

/** Reports the place of the element inside the root of the sheet. */
internal fun Modifier.track(sheet: ListSheetState?, set: ListSheetState.(Rect) -> Unit): Modifier =
    if (sheet == null) this else onGloballyPositioned { coordinates ->
        val root = sheet.root?.takeIf { it.isAttached } ?: return@onGloballyPositioned
        sheet.set(root.localBoundingBoxOf(coordinates, clipBounds = false))
    }

/** Keeps the element composed and measured, but neither draws it nor lets touch and TalkBack find it. */
internal fun Modifier.placedWhen(visible: () -> Boolean): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints)
    layout(placeable.width, placeable.height) { if (visible()) placeable.place(0, 0) }
}
