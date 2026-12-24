package com.kiktor.v2whitelist.core.model

import com.kiktor.v2whitelist.core.model.theme.ConnectVisualState
import com.kiktor.v2whitelist.core.model.theme.NetrunnerMatrixSimulation
import com.kiktor.v2whitelist.core.model.theme.NetrunnerRainField
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NetrunnerSimulationTest {

    @Test
    fun testMatrixStepsAndGlitchBounds() {
        val sim = NetrunnerMatrixSimulation(seed = 77)
        val initialStep = sim.activeStep

        repeat(40) {
            sim.update(0.03f, ConnectVisualState.CONNECTING)
            assertTrue(
                abs(sim.glitchOffsetUnits) <= NetrunnerMatrixSimulation.MAX_GLITCH_UNITS + 0.01f,
                "Glitch offset exceeded limit: ${sim.glitchOffsetUnits}"
            )
        }
        assertTrue(sim.activeStep != initialStep, "Active step should advance during CONNECTING")
        assertTrue(sim.isCellHot(sim.activeStep / 4, sim.activeStep % 4, ConnectVisualState.CONNECTING))
        assertFalse(sim.isCellHot(0, 0, ConnectVisualState.CONNECTED))

        repeat(100) { sim.update(0.03f, ConnectVisualState.CONNECTED) }
        assertTrue(sim.bypassProgress > 0.95f, "Bypass progress should converge to 1 when CONNECTED")
        assertTrue(abs(sim.glitchOffsetUnits) < 0.05f, "Glitch should settle when CONNECTED")
    }

    @Test
    fun testRainColumnsAndHudLabels() {
        val rain = NetrunnerRainField(columnCount = 12, tokensPerColumn = 8, seed = 9)
        assertEquals(12, rain.columns.size)
        repeat(200) { rain.update(0.04f, ConnectVisualState.CONNECTING) }
        for (col in rain.columns) {
            assertTrue(col.xNorm in 0f..1f)
            assertTrue(col.yNorm in -0.5f..1.5f)
            assertEquals(8, col.tokens.size)
        }
        assertEquals("[ JACK IN ]", NetrunnerMatrixSimulation.hudLabelForState(ConnectVisualState.DISCONNECTED))
        assertEquals("[ DECRYPTING ICE... ]", NetrunnerMatrixSimulation.hudLabelForState(ConnectVisualState.CONNECTING))
        assertEquals("[ ICE BYPASSED ]", NetrunnerMatrixSimulation.hudLabelForState(ConnectVisualState.CONNECTED))
        assertEquals("[ ICE ERROR ]", NetrunnerMatrixSimulation.hudLabelForState(ConnectVisualState.ERROR))
    }
}
