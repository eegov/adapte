package com.v2ray.ang.ui.mobile.compose

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class LiveColorsTest {

    @Test
    fun snapToUpdatesSchemeAndQuantizedSchemeImmediately() = runBlocking {
        val light = lightColorScheme()
        val dark = darkColorScheme()
        val live = LiveColors(light)

        assertEquals(light.surface, live[{ surface }])
        assertEquals(light.surface, live.quantizedScheme().surface)

        live.snapTo(dark)

        assertEquals(dark, live.scheme)
        assertEquals(dark.surface, live[{ surface }])
        assertEquals(dark.surface, live.quantizedScheme().surface)
    }

    @Test
    fun resolveSubpageDirectionClassifiesPushPopAndReplace() {
        assertEquals(SubpageDirection.PUSH, resolveSubpageDirection(initialDepth = 1, targetDepth = 2))
        assertEquals(SubpageDirection.PUSH, resolveSubpageDirection(initialDepth = 2, targetDepth = 3))
        assertEquals(SubpageDirection.POP, resolveSubpageDirection(initialDepth = 3, targetDepth = 2))
        assertEquals(SubpageDirection.POP, resolveSubpageDirection(initialDepth = 2, targetDepth = 1))
        assertEquals(SubpageDirection.REPLACE, resolveSubpageDirection(initialDepth = 2, targetDepth = 2))
    }
}
