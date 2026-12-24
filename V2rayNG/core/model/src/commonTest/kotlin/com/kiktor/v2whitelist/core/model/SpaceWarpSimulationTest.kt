package com.kiktor.v2whitelist.core.model

import com.kiktor.v2whitelist.core.model.theme.ConnectVisualState
import com.kiktor.v2whitelist.core.model.theme.SpaceWarpSimulation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SpaceWarpSimulationTest {

    @Test
    fun testStarCountAndWarpTransition() {
        val sim = SpaceWarpSimulation(starCount = 84)
        assertEquals(84, sim.stars.size)

        repeat(35) { sim.update(0.04f, ConnectVisualState.CONNECTING) }
        assertTrue(sim.warp > 0.9f, "Expected warp close to 1, got ${sim.warp}")
        assertTrue(sim.orbit < 0.05f)
        assertTrue(sim.stars.all { it.z in 0.03f..1.0f })
    }

    @Test
    fun testOrbitAndErrorTransitions() {
        val sim = SpaceWarpSimulation()
        repeat(45) { sim.update(0.04f, ConnectVisualState.CONNECTED) }
        assertTrue(sim.orbit > 0.9f, "Expected orbit close to 1, got ${sim.orbit}")
        assertTrue(sim.warp < 0.05f)

        repeat(40) { sim.update(0.04f, ConnectVisualState.ERROR) }
        assertTrue(sim.errorGlow > 0.9f, "Expected errorGlow close to 1, got ${sim.errorGlow}")
        assertTrue(sim.orbit < 0.1f)
    }

    @Test
    fun testSatelliteAngleAdvances() {
        val sim = SpaceWarpSimulation()
        val initial = sim.satelliteAngleRad
        sim.update(0.04f, ConnectVisualState.CONNECTING)
        assertTrue(sim.satelliteAngleRad != initial)
    }
}
