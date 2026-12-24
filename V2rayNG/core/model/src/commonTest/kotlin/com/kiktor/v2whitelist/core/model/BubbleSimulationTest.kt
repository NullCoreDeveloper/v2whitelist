package com.kiktor.v2whitelist.core.model

import com.kiktor.v2whitelist.core.model.theme.BubbleBgField
import com.kiktor.v2whitelist.core.model.theme.BubbleHeroSimulation
import com.kiktor.v2whitelist.core.model.theme.ConnectVisualState
import kotlin.math.PI
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class BubbleSimulationTest {

    @Test
    fun testBgFieldWrapsWithinBounds() {
        val field = BubbleBgField(count = 18, seed = 99)
        assertEquals(18, field.bubbles.size)
        repeat(400) { field.update(0.03f, ConnectVisualState.CONNECTING) }
        for (b in field.bubbles) {
            assertTrue(b.x in 0f..1f, "Bubble x out of bounds: ${b.x}")
            assertTrue(b.y in -0.1f..1.1f, "Bubble y out of bounds: ${b.y}")
            assertTrue(b.alpha in 0f..1f, "Bubble alpha out of bounds: ${b.alpha}")
        }
    }

    @Test
    fun testHeroEnergyConnectedAndWobbleBounds() {
        val sim = BubbleHeroSimulation(seed = 123, maxMiniBubbles = 12)

        repeat(80) { sim.update(0.03f, ConnectVisualState.CONNECTING) }
        assertTrue(sim.energy > 0.95f, "Energy should rise during CONNECTING, was ${sim.energy}")
        assertTrue(sim.connected < 0.05f, "Connected must stay low during CONNECTING")
        assertTrue(sim.miniBubbles.size <= 12, "Mini bubble pool must respect max cap")

        repeat(100) { sim.update(0.03f, ConnectVisualState.CONNECTED) }
        assertTrue(sim.connected > 0.95f, "Connected should rise when CONNECTED, was ${sim.connected}")
        assertTrue(sim.energy < 0.05f, "Energy should settle when CONNECTED")

        repeat(100) { sim.update(0.03f, ConnectVisualState.ERROR) }
        assertTrue(sim.errorTint > 0.95f, "Error tint should rise in ERROR state, was ${sim.errorTint}")

        val baseR = 100f
        for (i in 0..16) {
            val theta = (i / 16f) * (2f * PI.toFloat())
            val r = sim.wobbleRadius(theta, baseR)
            assertTrue(r in 75f..130f, "Wobble radius out of safe range: $r")
        }
    }
}
