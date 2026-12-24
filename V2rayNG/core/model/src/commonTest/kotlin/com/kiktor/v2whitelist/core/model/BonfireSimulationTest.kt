package com.kiktor.v2whitelist.core.model

import com.kiktor.v2whitelist.core.model.theme.BonfireEmberField
import com.kiktor.v2whitelist.core.model.theme.BonfireSceneSimulation
import com.kiktor.v2whitelist.core.model.theme.ConnectVisualState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class BonfireSimulationTest {

    @Test
    fun testSceneFlameAndBannerConverge() {
        val sim = BonfireSceneSimulation()
        repeat(100) { sim.update(0.03f, ConnectVisualState.CONNECTING) }
        assertTrue(sim.flame > 0.6f, "Flame should grow during CONNECTING, was ${sim.flame}")
        assertTrue(sim.bannerAlpha < 0.05f, "Banner must stay hidden while CONNECTING")

        repeat(120) { sim.update(0.03f, ConnectVisualState.CONNECTED) }
        assertTrue(sim.flame > 0.95f, "Flame should reach full height when CONNECTED")
        assertTrue(sim.bannerAlpha > 0.95f, "Banner should fade in when CONNECTED")

        repeat(120) { sim.update(0.03f, ConnectVisualState.DISCONNECTED) }
        assertTrue(sim.flame < 0.15f, "Flame should die back to embers when DISCONNECTED")
        assertTrue(sim.bannerAlpha < 0.05f, "Banner should fade out when DISCONNECTED")
    }

    @Test
    fun testEmberFieldWrapsInsideBounds() {
        val field = BonfireEmberField(count = 24, seed = 42)
        assertEquals(24, field.embers.size)
        repeat(300) { field.update(0.03f, ConnectVisualState.CONNECTING) }
        for (e in field.embers) {
            assertTrue(e.x in 0f..1f, "Ember x out of bounds: ${e.x}")
            assertTrue(e.y in -0.05f..1.05f, "Ember y out of bounds: ${e.y}")
            val alpha = field.emberAlpha(e)
            assertTrue(alpha in 0f..1f, "Ember alpha out of bounds: $alpha")
        }
    }
}
