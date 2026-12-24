package com.kiktor.v2whitelist.core.model

import com.kiktor.v2whitelist.core.model.theme.CasinoSlotSimulation
import com.kiktor.v2whitelist.core.model.theme.ConnectVisualState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CasinoSlotSimulationTest {

    @Test
    fun testLeverPullAndSpringBackDuringConnecting() {
        val sim = CasinoSlotSimulation()
        var maxPull = 0f
        repeat(40) {
            sim.update(0.04f, ConnectVisualState.CONNECTING)
            if (sim.leverPull > maxPull) maxPull = sim.leverPull
        }
        assertTrue(maxPull > 0.9f, "Expected lever to pull down, maxPull=$maxPull")
        assertTrue(sim.leverPull < maxPull, "Expected lever to spring back after pulling")
        assertTrue(sim.isReelSpinning(0))
        assertTrue(sim.isReelSpinning(1))
        assertTrue(sim.isReelSpinning(2))
    }

    @Test
    fun testSequentialReelLockAndConfettiOnConnected() {
        val sim = CasinoSlotSimulation()
        sim.update(0.04f, ConnectVisualState.CONNECTING)
        sim.update(0.04f, ConnectVisualState.CONNECTED)

        assertEquals(CasinoSlotSimulation.CONFETTI_COUNT, sim.confetti.size)
        assertFalse(sim.isReelLocked(0))
        assertFalse(sim.isReelLocked(1))
        assertFalse(sim.isReelLocked(2))

        // After ~0.24s first reel should lock while the third is still spinning
        repeat(5) { sim.update(0.04f, ConnectVisualState.CONNECTED) }
        assertTrue(sim.isReelLocked(0))
        assertFalse(sim.isReelLocked(2))

        // After ~1.0s all reels are locked and jackpotGlow is high
        repeat(20) { sim.update(0.04f, ConnectVisualState.CONNECTED) }
        assertTrue(sim.isReelLocked(0))
        assertTrue(sim.isReelLocked(1))
        assertTrue(sim.isReelLocked(2))
        assertTrue(sim.jackpotGlow > 0.9f)
    }

    @Test
    fun testErrorLocksReelsAndRaisesErrorGlow() {
        val sim = CasinoSlotSimulation()
        repeat(25) { sim.update(0.04f, ConnectVisualState.ERROR) }
        assertTrue(sim.errorGlow > 0.9f)
        assertTrue(sim.isReelLocked(0))
        assertTrue(sim.isReelLocked(1))
        assertTrue(sim.isReelLocked(2))
    }
}
