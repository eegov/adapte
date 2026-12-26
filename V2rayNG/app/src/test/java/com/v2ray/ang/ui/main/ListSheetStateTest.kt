package com.v2ray.ang.ui.main

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputChange
import com.v2ray.ang.ui.mobile.main.component.ListSheetState
import com.v2ray.ang.ui.mobile.main.component.SheetGesture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ListSheetStateTest {
    private val middle = Offset(500f, 900f)
    private val onCapsule = Offset(500f, 1950f)

    /** The scope is finished, so springs never run and only the finger moves the sheet. */
    private fun sheet(open: Boolean) = ListSheetState(open, CoroutineScope(Job().apply { cancel() })).apply {
        travelPx = 1000f
        headerPx = 300
        capsule = Rect(0f, 1900f, 1000f, 2000f)
    }

    @Test
    fun mainScreenOpensOnlyUpwards() {
        val sheet = sheet(open = false)
        assertFalse(sheet.grab(up = false, middle))
        assertTrue(sheet.grab(up = true, middle))
        sheet.dragBy(-400f)
        assertEquals(0.4f, sheet.value, 0.001f)
    }

    @Test
    fun openListScrollsAndIsPulledByItsHeaderOnly() {
        val sheet = sheet(open = true)
        assertFalse(sheet.canStart(middle))
        assertTrue(sheet.canStart(Offset(500f, 100f)))
        assertFalse(sheet.grab(up = true, Offset(500f, 100f)))
        assertTrue(sheet.grab(up = false, Offset(500f, 100f)))
        sheet.dragBy(250f)
        assertEquals(0.75f, sheet.value, 0.001f)
    }

    @Test
    fun capsuleUnfoldsInBothDirections() {
        for (up in listOf(true, false)) {
            val sheet = sheet(open = true)
            assertTrue(sheet.canStart(onCapsule))
            assertTrue(sheet.grab(up, onCapsule))
            sheet.dragBy(if (up) -300f else 300f)
            assertEquals(0.7f, sheet.value, 0.001f)
        }
    }

    @Test
    fun movingSheetIsCaughtAnywhereAndInAnyDirection() {
        val sheet = sheet(open = false)
        sheet.grab(up = true, middle)
        sheet.dragBy(-500f)
        assertTrue(sheet.catchable)
        assertTrue(sheet.grab(up = false, middle))
        sheet.dragBy(200f)
        assertEquals(0.3f, sheet.value, 0.001f)
    }

    @Test
    fun flingWinsOverPosition() {
        val sheet = sheet(open = false)
        sheet.grab(up = true, middle)
        sheet.dragBy(-200f)
        assertFalse(sheet.release(velocityY = -100f, flingPx = 400f))
        assertTrue(sheet.release(velocityY = -900f, flingPx = 400f))
        sheet.dragBy(-600f)
        assertTrue(sheet.release(velocityY = 0f, flingPx = 400f))
        assertFalse(sheet.release(velocityY = 900f, flingPx = 400f))
    }

    /** A finger that moves in steps of 10 ms. Every call returns whether the gesture goes on. */
    private inner class Finger(private val sheet: ListSheetState, private var at: Offset) {
        var released: Boolean? = null
        private var time = 1000L
        private val gesture = SheetGesture(sheet, change(at, pressed = true, wasPressed = false), 20f, 400f) { released = it }

        private fun change(to: Offset, pressed: Boolean, wasPressed: Boolean = true, consumed: Boolean = false) =
            PointerInputChange(PointerId(1), time, to, pressed, time - 10, at, wasPressed, consumed).apply {
                // The velocity is measured by this field, which only Compose itself fills.
                PointerInputChange::class.java.getDeclaredField("originalEventPosition").run {
                    isAccessible = true
                    setLong(this@apply, to.packedValue)
                }
            }

        fun moveBy(y: Float, steps: Int = 10) = repeat(steps) {
            time += 10
            val to = at + Offset(0f, y / steps)
            gesture.follow(change(to, pressed = true))
            at = to
        }

        fun up(afterMs: Long = 10) {
            time += afterMs
            gesture.follow(change(at, pressed = false))
        }

        /** What Compose sends when the system takes the touch away, for example for the "home" gesture. */
        fun cancel() {
            gesture.follow(change(at, pressed = false, consumed = true))
        }
    }

    @Test
    fun flickOpensTheList() {
        val finger = Finger(sheet(open = false), middle)
        finger.moveBy(-300f)
        finger.up()
        assertEquals(true, finger.released)
    }

    @Test
    fun touchTakenByTheSystemChangesNothing() {
        for (open in listOf(false, true)) {
            val sheet = sheet(open)
            val finger = Finger(sheet, if (open) onCapsule else middle)
            finger.moveBy(-700f)
            assertEquals(if (open) 0.32f else 0.68f, sheet.value, 0.001f)
            finger.cancel()
            assertNull(finger.released)
            assertEquals(open, sheet.target)
        }
    }

    @Test
    fun fingerThatStoppedDoesNotFling() {
        val finger = Finger(sheet(open = false), middle)
        finger.moveBy(-300f)
        finger.up(afterMs = 1000)
        assertEquals(false, finger.released)
    }

    @Test
    fun listOpenedByTapFollowsTheFingerAfterThePullOfTheCapsule() {
        val sheet = sheet(open = true)
        sheet.grab(up = true, onCapsule)
        sheet.dragBy(-480f)
        assertFalse(sheet.release(velocityY = -900f, flingPx = 400f))
        sheet.follow(open = true)
        assertTrue(sheet.grab(up = false, middle))
        sheet.dragBy(200f)
        assertEquals(0.32f, sheet.value, 0.001f)
    }

    @Test
    fun caughtPullOfTheCapsuleGoesOn() {
        val sheet = sheet(open = true)
        sheet.grab(up = true, onCapsule)
        sheet.dragBy(-300f)
        sheet.release(velocityY = -900f, flingPx = 400f)
        assertTrue(sheet.grab(up = true, middle))
        sheet.dragBy(-200f)
        assertEquals(0.5f, sheet.value, 0.001f)
    }

    /** A phone upright and lying, in pixels of a screen with a density of 3. */
    private val screens = listOf(
        Triple(Rect(100f, 330f, 980f, 1210f), Rect(84f, 1640f, 996f, 1880f), Rect(36f, 1950f, 1044f, 2178f)),
        Triple(Rect(300f, 200f, 900f, 800f), Rect(1290f, 520f, 2320f, 760f), Rect(516f, 800f, 1884f, 1028f))
    )

    private fun onTheWay(check: ListSheetState.(flag: Rect) -> Unit) {
        for ((flag, button, folded) in screens) for (rtl in listOf(false, true)) for (step in 0..100) {
            val sheet = sheet(open = false).apply {
                cover = flag
                mainButton = button
                capsule = folded
                dragBy(-10f * step)
            }
            sheet.check(sheet.flagPlace(inset = 114f, side = 144f, rtl))
        }
    }

    @Test
    fun bodyLeadsFromTheButtonToTheCapsule() = onTheWay {
        if (value == 0f) assertEquals(mainButton, body)
        if (value > 0.41f) assertEquals(capsule, body)
        // The button leaves only when the body has covered it, and the body is never left without words for long.
        assertTrue(buttonAlpha == 1f || bodyAlpha == 1f)
        if (value > 0.1f) assertTrue(capsuleAlpha > 0.5f)
    }

    @Test
    fun oneFlagIsAlwaysSeen() = onTheWay { flag ->
        if (value == 0f) assertEquals(cover, flag)
        assertTrue(coverAlpha == 1f || capsuleFlagAlpha == 1f)
        // The second flag may appear only exactly under the first one.
        if (capsuleFlagAlpha > 0f) {
            assertEquals(144f, flag.width, 0.5f)
            assertEquals(capsule.center.y, flag.center.y, 0.5f)
            assertEquals(capsule.width / 2 - 114f, kotlin.math.abs(flag.center.x - capsule.center.x), 0.5f)
        }
    }

    @Test
    fun rowsWaitUntilTheFlagIsOnTheCapsule() = onTheWay { flag ->
        if (listAlpha > 0.1f) assertTrue(flag.center.y > body.top, "at $value")
    }
}
