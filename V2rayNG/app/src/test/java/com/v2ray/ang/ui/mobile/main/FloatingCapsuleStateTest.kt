package com.v2ray.ang.ui.mobile.main

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import com.v2ray.ang.ui.mobile.compose.adapteDark
import com.v2ray.ang.ui.mobile.compose.adapteLight
import com.v2ray.ang.ui.mobile.compose.flagSchemes
import com.v2ray.ang.ui.mobile.compose.interpolateColorScheme
import com.v2ray.ang.ui.mobile.main.component.MainTab
import com.v2ray.ang.ui.mobile.main.component.modeActionFor
import com.v2ray.ang.ui.mobile.main.component.resolveCapsulePalette
import com.v2ray.ang.ui.mobile.main.component.shouldShowFloatingCapsule
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FloatingCapsuleStateTest {

    @Test
    fun capsuleVisibilityMatchesTabAndPhaseRules() {
        assertFalse(shouldShowFloatingCapsule(MainTab.TRAFFIC, PlayerPhase.CONNECTED))
        assertFalse(shouldShowFloatingCapsule(MainTab.TRAFFIC, PlayerPhase.OFF))
        assertFalse(shouldShowFloatingCapsule(MainTab.SERVERS, PlayerPhase.NO_SERVERS))
        assertFalse(shouldShowFloatingCapsule(MainTab.SERVERS, PlayerPhase.LOADING))
        assertFalse(shouldShowFloatingCapsule(MainTab.SETTINGS, PlayerPhase.NO_SERVERS))

        assertTrue(shouldShowFloatingCapsule(MainTab.SERVERS, PlayerPhase.OFF))
        assertTrue(shouldShowFloatingCapsule(MainTab.SERVERS, PlayerPhase.CONNECTING))
        assertTrue(shouldShowFloatingCapsule(MainTab.SERVERS, PlayerPhase.CONNECTED))
        assertTrue(shouldShowFloatingCapsule(MainTab.SETTINGS, PlayerPhase.CONNECTED))
        assertTrue(shouldShowFloatingCapsule(MainTab.SETTINGS, PlayerPhase.OFF))
    }

    @Test
    fun threeToneCapsulePaletteDistinguishesBodySecondaryAndPowerInDarkAndLight() {
        val schemes = flagSchemes(0xFFE8B923.toInt())
        for ((darkTheme, scheme) in listOf(true to schemes.dark, false to schemes.light)) {
            val live = resolveCapsulePalette(scheme, darkTheme, PlayerPhase.CONNECTED)
            assertEquals(scheme.primary, live.body)
            assertEquals(scheme.onPrimary, live.content)
            assertNotEquals(live.body, live.secondaryBg)
            assertNotEquals(live.body, live.powerBg)
            assertNotEquals(live.secondaryBg, live.powerBg)

            val connecting = resolveCapsulePalette(scheme, darkTheme, PlayerPhase.CONNECTING)
            assertEquals(scheme.secondaryContainer, connecting.body)
            assertEquals(scheme.onSecondaryContainer, connecting.content)

            val off = resolveCapsulePalette(scheme, darkTheme, PlayerPhase.OFF)
            assertEquals(scheme.surfaceContainerHigh, off.body)
            assertEquals(scheme.primary, off.powerBg)
        }
    }

    @Test
    fun modeActionsMatchModeButtons() {
        assertEquals(MainAction.SetAutoTiersPaused(true), modeActionFor(ModeButton.AUTO))
        assertEquals(MainAction.SetAutoTiersPaused(false), modeActionFor(ModeButton.PINNED))
        assertEquals(MainAction.SetAutoTiersPaused(false), modeActionFor(ModeButton.FIND_REPLACEMENT))
        assertEquals(MainAction.RequestEnableAutoTiers, modeActionFor(ModeButton.ENABLE))
        assertEquals(MainAction.ConfigureAutoTiers, modeActionFor(ModeButton.INACTIVE))
    }

    @Test
    fun colorSchemeInterpolationEndpointsAndMidpoint() {
        val from = darkColorScheme().adapteDark()
        val to = lightColorScheme().adapteLight()
        assertEquals(from, interpolateColorScheme(from, to, 0f))
        assertEquals(to, interpolateColorScheme(from, to, 1f))
        val mid = interpolateColorScheme(from, to, 0.5f)
        assertNotEquals(from.primary, mid.primary)
        assertNotEquals(to.primary, mid.primary)
        assertNotEquals(from.surface, mid.surface)
        assertNotEquals(to.surface, mid.surface)
    }
}
