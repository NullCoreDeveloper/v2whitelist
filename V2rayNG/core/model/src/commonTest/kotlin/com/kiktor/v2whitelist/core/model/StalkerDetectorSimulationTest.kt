package com.kiktor.v2whitelist.core.model

import com.kiktor.v2whitelist.core.model.theme.ConnectVisualState
import com.kiktor.v2whitelist.core.model.theme.StalkerDetectorSimulation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class StalkerDetectorSimulationTest {

    @Test
    fun testStateTransitionsConverge() {
        val sim = StalkerDetectorSimulation(blipCount = 6, seed = 1337)
        assertEquals(6, sim.blips.size)

        repeat(80) { sim.update(0.03f, ConnectVisualState.CONNECTING) }
        assertTrue(sim.scan > 0.9f, "Scan should converge near 1.0 during CONNECTING, was ${sim.scan}")
        assertTrue(sim.lock < 0.05f, "Lock must stay low during CONNECTING, was ${sim.lock}")
        assertTrue(sim.errorGlow < 0.05f, "Error glow must stay low during CONNECTING")

        repeat(100) { sim.update(0.03f, ConnectVisualState.CONNECTED) }
        assertTrue(sim.lock > 0.95f, "Lock should converge near 1.0 when CONNECTED, was ${sim.lock}")
        assertTrue(sim.scan < 0.05f, "Scan should decay when CONNECTED, was ${sim.scan}")

        repeat(80) { sim.update(0.03f, ConnectVisualState.ERROR) }
        assertTrue(sim.errorGlow > 0.95f, "Error glow should rise in ERROR state, was ${sim.errorGlow}")
        assertTrue(sim.lock < 0.05f, "Lock should decay in ERROR state, was ${sim.lock}")
    }

    @Test
    fun testBlipIntensityAndPulseBounds() {
        val sim = StalkerDetectorSimulation(blipCount = 5, seed = 77)
        repeat(60) { sim.update(0.03f, ConnectVisualState.DISCONNECTED) }
        for (blip in sim.blips) {
            assertEquals(0f, sim.blipIntensity(blip), "Blips should be hidden when idle")
        }

        repeat(60) { sim.update(0.03f, ConnectVisualState.CONNECTING) }
        for (blip in sim.blips) {
            val alpha = sim.blipIntensity(blip)
            assertTrue(alpha in 0f..1f, "Blip intensity out of bounds: $alpha")
        }

        val scale = sim.artifactPulseScale()
        assertTrue(scale in 0.8f..1.2f, "Artifact pulse scale out of expected range: $scale")
    }
}
