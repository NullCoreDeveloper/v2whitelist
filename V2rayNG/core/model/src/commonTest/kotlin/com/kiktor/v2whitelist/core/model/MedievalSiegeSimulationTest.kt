package com.kiktor.v2whitelist.core.model

import com.kiktor.v2whitelist.core.model.theme.ConnectVisualState
import com.kiktor.v2whitelist.core.model.theme.DotMatrixGlyphs
import com.kiktor.v2whitelist.core.model.theme.MedievalSiegeSimulation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class MedievalSiegeSimulationTest {

    @Test
    fun testDisconnectedStartsCalmWithIntactCastle() {
        val sim = MedievalSiegeSimulation(seed = 42)
        repeat(20) {
            sim.update(0.05f, ConnectVisualState.DISCONNECTED)
        }
        assertEquals(0f, sim.siege)
        assertEquals(0f, sim.damage)
        assertEquals(0f, sim.victory)
        assertTrue(sim.projectiles.isEmpty())
        assertTrue(sim.smoke.isEmpty())
    }

    @Test
    fun testConnectingTriggersSiegeAndProjectilesAndSmoke() {
        val sim = MedievalSiegeSimulation(seed = 7)
        var sawProjectile = false
        var sawSpark = false
        repeat(120) {
            sim.update(0.05f, ConnectVisualState.CONNECTING)
            if (sim.projectiles.isNotEmpty()) sawProjectile = true
            if (sim.sparks.isNotEmpty()) sawSpark = true
        }
        assertTrue(sim.siege > 0.9f, "Expected siege near 1.0, got ${sim.siege}")
        assertTrue(sim.damage > 0.45f, "Expected damage climbing during siege, got ${sim.damage}")
        assertTrue(sawProjectile, "Expected catapult projectiles during siege")
        assertTrue(sawSpark, "Expected impact sparks during siege")
    }

    @Test
    fun testConnectedTransitionsToRuinsWithVictoryBanner() {
        val sim = MedievalSiegeSimulation(seed = 11)
        repeat(160) {
            sim.update(0.05f, ConnectVisualState.CONNECTED)
        }
        assertTrue(sim.damage > 0.95f, "Expected full damage, got ${sim.damage}")
        assertTrue(sim.victory > 0.95f, "Expected full victory, got ${sim.victory}")
        assertTrue(sim.siege < 0.05f, "Expected siege ended, got ${sim.siege}")
    }

    @Test
    fun testResetRestoresInitialState() {
        val sim = MedievalSiegeSimulation(seed = 11)
        repeat(60) {
            sim.update(0.05f, ConnectVisualState.CONNECTING)
        }
        sim.reset()
        assertEquals(0f, sim.time)
        assertEquals(0f, sim.siege)
        assertEquals(0f, sim.damage)
        assertEquals(0f, sim.victory)
        assertTrue(sim.smoke.isEmpty())
        assertTrue(sim.projectiles.isEmpty())
        assertTrue(sim.sparks.isEmpty())
    }

    @Test
    fun testDotMatrixGlyphsCoverAllStateLabels() {
        for (state in ConnectVisualState.entries) {
            val label = DotMatrixGlyphs.labelForState(state)
            assertTrue(label.isNotEmpty())
            for (ch in label) {
                val bitmap = DotMatrixGlyphs.glyphFor(ch)
                assertNotNull(bitmap, "Missing dot-matrix glyph for '$ch' in label '$label'")
                assertEquals(DotMatrixGlyphs.GLYPH_HEIGHT, bitmap.size)
                assertTrue(bitmap.all { it.length == DotMatrixGlyphs.GLYPH_WIDTH })
            }
        }
    }
}
