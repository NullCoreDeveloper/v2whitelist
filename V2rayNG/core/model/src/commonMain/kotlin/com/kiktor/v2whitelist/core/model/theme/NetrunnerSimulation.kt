package com.kiktor.v2whitelist.core.model.theme

import kotlin.math.PI
import kotlin.random.Random

/**
 * Shared hex-stream rain field for the Netrunner (Breach Protocol) backdrop.
 */
class NetrunnerRainField(
    columnCount: Int = 18,
    tokensPerColumn: Int = 10,
    seed: Int = 2077
) {
    class RainColumn(
        val xNorm: Float,
        var yNorm: Float,
        val speed: Float,
        val tokens: Array<String>
    )

    private val rng = Random(seed)

    val columns: List<RainColumn> = List(columnCount) { idx ->
        val xBase = (idx + 0.5f) / columnCount
        val jitter = (rng.nextFloat() - 0.5f) * (0.35f / columnCount)
        RainColumn(
            xNorm = (xBase + jitter).coerceIn(0.02f, 0.98f),
            yNorm = rng.nextFloat() * 1.4f - 0.2f,
            speed = 0.08f + rng.nextFloat() * 0.14f,
            tokens = Array(tokensPerColumn) {
                NetrunnerMatrixSimulation.HEX_TOKENS[rng.nextInt(NetrunnerMatrixSimulation.HEX_TOKENS.size)]
            }
        )
    }

    private var refreshTimer: Float = 0.3f

    fun update(dtSec: Float, state: ConnectVisualState) {
        val dt = dtSec.coerceIn(0f, MAX_DT_SEC)
        if (dt <= 0f) return

        val speedMult = when (state) {
            ConnectVisualState.CONNECTING -> 2.4f
            ConnectVisualState.ERROR -> 1.5f
            ConnectVisualState.CONNECTED -> 0.85f
            ConnectVisualState.DISCONNECTED -> 0.55f
        }

        for (col in columns) {
            col.yNorm += col.speed * speedMult * dt
            if (col.yNorm > 1.45f) {
                col.yNorm = -0.15f - rng.nextFloat() * 0.25f
                col.tokens[rng.nextInt(col.tokens.size)] =
                    NetrunnerMatrixSimulation.HEX_TOKENS[rng.nextInt(NetrunnerMatrixSimulation.HEX_TOKENS.size)]
            }
        }

        refreshTimer -= dt
        if (refreshTimer <= 0f) {
            refreshTimer = if (state == ConnectVisualState.CONNECTING) 0.11f else 0.45f
            val col = columns[rng.nextInt(columns.size)]
            col.tokens[rng.nextInt(col.tokens.size)] =
                NetrunnerMatrixSimulation.HEX_TOKENS[rng.nextInt(NetrunnerMatrixSimulation.HEX_TOKENS.size)]
        }
    }

    companion object {
        const val MAX_DT_SEC: Float = 0.05f
    }
}

/**
 * Shared 4x4 breach matrix simulation for the Netrunner hero scene.
 */
class NetrunnerMatrixSimulation(
    seed: Int = 7702
) {
    private val rng = Random(seed)

    val gridTokens: Array<String> = Array(GRID_SIZE * GRID_SIZE) {
        HEX_TOKENS[rng.nextInt(HEX_TOKENS.size)]
    }

    var time: Float = 0f
        private set
    var ringAngleRad: Float = 0f
        private set
    var bypassProgress: Float = 0f
        private set
    var activeStep: Int = 0
        private set
    var glitchOffsetUnits: Float = 0f
        private set

    private var stepTimer: Float = STEP_INTERVAL_SEC

    fun update(dtSec: Float, state: ConnectVisualState) {
        val dt = dtSec.coerceIn(0f, NetrunnerRainField.MAX_DT_SEC)
        if (dt <= 0f) return

        time += dt
        val rotSpeed = when (state) {
            ConnectVisualState.CONNECTING -> 1.45f
            ConnectVisualState.ERROR -> -0.6f
            ConnectVisualState.CONNECTED -> 0.22f
            ConnectVisualState.DISCONNECTED -> 0.25f
        }
        ringAngleRad = (ringAngleRad + rotSpeed * dt) % (2f * PI.toFloat())

        val targetBypass = if (state == ConnectVisualState.CONNECTED) 1f else 0f
        bypassProgress = lerp(bypassProgress, targetBypass, (dt * 3.0f).coerceIn(0f, 1f))

        when (state) {
            ConnectVisualState.CONNECTING -> {
                stepTimer -= dt
                if (stepTimer <= 0f) {
                    stepTimer = STEP_INTERVAL_SEC
                    activeStep = (activeStep + 1) % (GRID_SIZE * GRID_SIZE)
                    gridTokens[activeStep] = HEX_TOKENS[rng.nextInt(HEX_TOKENS.size)]
                    glitchOffsetUnits = if (rng.nextFloat() < 0.4f) {
                        (rng.nextFloat() - 0.5f) * (MAX_GLITCH_UNITS * 2f)
                    } else {
                        0f
                    }
                }
            }
            ConnectVisualState.ERROR -> {
                stepTimer -= dt
                if (stepTimer <= 0f) {
                    stepTimer = 0.28f
                    glitchOffsetUnits = if (rng.nextFloat() < 0.5f) {
                        (rng.nextFloat() - 0.5f) * (MAX_GLITCH_UNITS * 1.4f)
                    } else {
                        0f
                    }
                }
            }
            else -> {
                glitchOffsetUnits = lerp(glitchOffsetUnits, 0f, (dt * 12f).coerceIn(0f, 1f))
            }
        }
    }

    fun isCellHot(row: Int, col: Int, state: ConnectVisualState): Boolean {
        if (state != ConnectVisualState.CONNECTING) return false
        val idx = row * GRID_SIZE + col
        return idx == activeStep || row == activeStep / GRID_SIZE
    }

    private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t

    companion object {
        const val GRID_SIZE: Int = 4
        const val STEP_INTERVAL_SEC: Float = 0.14f
        const val MAX_GLITCH_UNITS: Float = 4.5f

        val HEX_TOKENS: Array<String> = arrayOf(
            "1C", "55", "BD", "E9", "7A", "FF", "0F", "A4", "3E", "9C"
        )

        fun hudLabelForState(state: ConnectVisualState): String = when (state) {
            ConnectVisualState.CONNECTED -> "[ ICE BYPASSED ]"
            ConnectVisualState.CONNECTING -> "[ DECRYPTING ICE... ]"
            ConnectVisualState.ERROR -> "[ ICE ERROR ]"
            ConnectVisualState.DISCONNECTED -> "[ JACK IN ]"
        }
    }
}
