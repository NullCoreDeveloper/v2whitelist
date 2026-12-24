package com.kiktor.v2whitelist.core.model.theme

import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

/**
 * Shared procedural simulation for the Casino ("One-Armed Bandit") theme.
 * Drives lever pull spring-back, 3 reel spin/stop-bounce choreography,
 * comedic miss labels during CONNECTING, jackpot confetti burst, and
 * photosensitivity-safe marquee bulb chasing (<= 3 Hz).
 */
class CasinoSlotSimulation(
    seed: Int = 777
) {
    data class ConfettiParticle(
        var xNorm: Float,
        var yNorm: Float,
        var vxNorm: Float,
        var vyNorm: Float,
        val sizeFrac: Float,
        val isGold: Boolean,
        var life: Float,
        val maxLife: Float
    )

    private val rng = Random(seed)
    private var lastState: ConnectVisualState = ConnectVisualState.DISCONNECTED
    private var missTimer: Float = MISS_INTERVAL_SEC

    var time: Float = 0f
        private set
    var leverPull: Float = 0f
        private set
    private var leverTarget: Float = 0f

    var jackpotGlow: Float = 0f
        private set
    var errorGlow: Float = 0f
        private set

    val reelOffsets: FloatArray = FloatArray(REEL_COUNT)
    val reelSpeeds: FloatArray = FloatArray(REEL_COUNT)
    val reelStopTimers: FloatArray = FloatArray(REEL_COUNT)
    val reelStopBounce: FloatArray = FloatArray(REEL_COUNT)
    val reelLocked: BooleanArray = BooleanArray(REEL_COUNT)

    var missIndex: Int = 0
        private set

    val confetti: MutableList<ConfettiParticle> = mutableListOf()

    fun currentMissLabel(): String = MISS_LABELS[missIndex % MISS_LABELS.size]

    fun isReelLocked(index: Int): Boolean = index in 0 until REEL_COUNT && reelLocked[index]

    fun isReelSpinning(index: Int): Boolean {
        if (index !in 0 until REEL_COUNT) return false
        return lastState == ConnectVisualState.CONNECTING ||
            (lastState == ConnectVisualState.CONNECTED && !reelLocked[index])
    }

    /**
     * Normalized brightness [0.25..1.0] for marquee bulb [index].
     * Kept at safe frequency (<= 3 Hz) in all states.
     */
    fun bulbIntensity(index: Int, state: ConnectVisualState): Float {
        val freqHz = when (state) {
            ConnectVisualState.CONNECTING -> 2.4f
            ConnectVisualState.CONNECTED -> 2.0f
            ConnectVisualState.ERROR -> 1.2f
            ConnectVisualState.DISCONNECTED -> 0.7f
        }
        val wave = 0.5f + 0.5f * sin(time * freqHz * TWO_PI - index * 0.65f)
        return 0.25f + wave * 0.75f
    }

    fun update(dtSec: Float, state: ConnectVisualState) {
        val dt = dtSec.coerceIn(0f, MAX_DT_SEC)
        if (dt <= 0f) return

        if (state != lastState) {
            onStateEntered(state)
            lastState = state
        }

        time += dt

        // Lever pull & spring-back choreography
        if (state == ConnectVisualState.CONNECTING && leverTarget > 0.5f && leverPull > 0.92f) {
            leverTarget = 0f
        }
        val leverRate = if (leverTarget > 0.5f) 14f else 6.5f
        leverPull = lerp(leverPull, leverTarget, (dt * leverRate).coerceIn(0f, 1f))

        jackpotGlow = lerp(
            jackpotGlow,
            if (state == ConnectVisualState.CONNECTED) 1f else 0f,
            (dt * 4f).coerceIn(0f, 1f)
        )
        errorGlow = lerp(
            errorGlow,
            if (state == ConnectVisualState.ERROR) 1f else 0f,
            (dt * 4f).coerceIn(0f, 1f)
        )

        when (state) {
            ConnectVisualState.CONNECTING -> {
                missTimer -= dt
                if (missTimer <= 0f) {
                    missTimer = MISS_INTERVAL_SEC
                    missIndex = (missIndex + 1) % MISS_LABELS.size
                }
                for (i in 0 until REEL_COUNT) {
                    reelOffsets[i] = (reelOffsets[i] + reelSpeeds[i] * dt) % REEL_SYMBOLS.size
                    reelStopBounce[i] = 0f
                    reelLocked[i] = false
                }
            }

            ConnectVisualState.CONNECTED -> {
                for (i in 0 until REEL_COUNT) {
                    if (!reelLocked[i]) {
                        reelStopTimers[i] -= dt
                        reelOffsets[i] = (reelOffsets[i] + 22f * dt) % REEL_SYMBOLS.size
                        if (reelStopTimers[i] <= 0f) {
                            reelStopTimers[i] = 0f
                            reelLocked[i] = true
                            reelStopBounce[i] = 1f
                        }
                    } else if (reelStopBounce[i] > 0f) {
                        reelStopBounce[i] = (reelStopBounce[i] - dt * 5f).coerceAtLeast(0f)
                    }
                }
            }

            ConnectVisualState.ERROR,
            ConnectVisualState.DISCONNECTED -> {
                for (i in 0 until REEL_COUNT) {
                    reelStopBounce[i] = (reelStopBounce[i] - dt * 5f).coerceAtLeast(0f)
                }
            }
        }

        // Update confetti particles
        var idx = confetti.size - 1
        while (idx >= 0) {
            val p = confetti[idx]
            p.life -= dt
            if (p.life <= 0f) {
                confetti.removeAt(idx)
            } else {
                p.xNorm += p.vxNorm * dt
                p.yNorm += p.vyNorm * dt
                p.vyNorm += 0.95f * dt
            }
            idx--
        }
    }

    private fun onStateEntered(next: ConnectVisualState) {
        when (next) {
            ConnectVisualState.CONNECTING -> {
                leverTarget = 1f
                reelSpeeds[0] = 18f
                reelSpeeds[1] = 22f
                reelSpeeds[2] = 26f
                missTimer = MISS_INTERVAL_SEC
                for (i in 0 until REEL_COUNT) {
                    reelLocked[i] = false
                    reelStopTimers[i] = 0f
                    reelStopBounce[i] = 0f
                }
            }

            ConnectVisualState.CONNECTED -> {
                leverTarget = 0f
                reelStopTimers[0] = 0.16f
                reelStopTimers[1] = 0.44f
                reelStopTimers[2] = 0.72f
                for (i in 0 until REEL_COUNT) {
                    reelLocked[i] = false
                    reelStopBounce[i] = 0f
                }
                spawnConfettiBurst()
            }

            ConnectVisualState.ERROR -> {
                leverTarget = 0f
                for (i in 0 until REEL_COUNT) {
                    reelSpeeds[i] = 0f
                    reelStopTimers[i] = 0f
                    reelLocked[i] = true
                    reelStopBounce[i] = 0.6f
                }
            }

            ConnectVisualState.DISCONNECTED -> {
                leverTarget = 0f
                for (i in 0 until REEL_COUNT) {
                    reelSpeeds[i] = 0f
                    reelStopTimers[i] = 0f
                    reelLocked[i] = false
                    reelStopBounce[i] = 0f
                }
            }
        }
    }

    private fun spawnConfettiBurst() {
        confetti.clear()
        repeat(CONFETTI_COUNT) {
            val life = 1.2f + rng.nextFloat() * 0.85f
            confetti.add(
                ConfettiParticle(
                    xNorm = 0f,
                    yNorm = -0.02f,
                    vxNorm = (rng.nextFloat() - 0.5f) * 0.92f,
                    vyNorm = -0.32f - rng.nextFloat() * 0.56f,
                    sizeFrac = 0.011f + rng.nextFloat() * 0.011f,
                    isGold = rng.nextFloat() < 0.62f,
                    life = life,
                    maxLife = life
                )
            )
        }
    }

    private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t

    companion object {
        const val MAX_DT_SEC: Float = 0.05f
        const val REEL_COUNT: Int = 3
        const val CONFETTI_COUNT: Int = 34
        private const val MISS_INTERVAL_SEC: Float = 0.65f
        private const val TWO_PI: Float = (2.0 * PI).toFloat()

        // Pure text/symbol glyphs so rendering stays identical across Android and Desktop Linux
        val REEL_SYMBOLS: List<String> = listOf("DPI", "404", "LAG", "×", "OFF", "7", "★", "♦", "♣", "ERR")
        val MISS_LABELS: List<String> = listOf(
            "DPI | 404 | ×",
            "LAG | × | 404",
            "× | OFF | ERR"
        )
        val IDLE_SYMBOLS: List<String> = listOf("•", "★", "•")
        val ERROR_SYMBOLS: List<String> = listOf("404", "×", "DPI")
        val WIN_SYMBOLS_RU: List<String> = listOf("В", "П", "Н")
        val WIN_SYMBOLS_EN: List<String> = listOf("V", "P", "N")
    }
}
