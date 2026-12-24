package com.kiktor.v2whitelist.core.model.theme

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/**
 * Shared rising background bubble field for the Bubble Glass theme.
 * Coordinates are normalized to [0..1] for consistent rendering on Android and Desktop.
 */
class BubbleBgField(
    count: Int = 22,
    seed: Int = 3141
) {
    class BgBubble(
        var x: Float,
        var y: Float,
        val radiusFrac: Float,
        val speed: Float,
        val driftAmp: Float,
        val phase: Float,
        val alpha: Float
    )

    private val rng = Random(seed)

    var time: Float = 0f
        private set

    val bubbles: List<BgBubble> = List(count) {
        BgBubble(
            x = rng.nextFloat(),
            y = rng.nextFloat(),
            radiusFrac = 0.012f + rng.nextFloat() * 0.036f,
            speed = 0.025f + rng.nextFloat() * 0.055f,
            driftAmp = 0.015f + rng.nextFloat() * 0.025f,
            phase = rng.nextFloat() * TWO_PI,
            alpha = 0.14f + rng.nextFloat() * 0.24f
        )
    }

    fun update(dtSec: Float, state: ConnectVisualState) {
        val dt = dtSec.coerceIn(0f, MAX_DT_SEC)
        if (dt <= 0f) return

        time += dt
        val speedMult = when (state) {
            ConnectVisualState.CONNECTING -> 2.1f
            ConnectVisualState.CONNECTED -> 0.85f
            ConnectVisualState.ERROR -> 0.55f
            ConnectVisualState.DISCONNECTED -> 1.0f
        }

        for (b in bubbles) {
            b.y -= b.speed * speedMult * dt
            if (b.y < -0.08f) {
                b.y = 1.08f
                b.x = rng.nextFloat()
            }
        }
    }

    fun displayX(bubble: BgBubble): Float {
        return (bubble.x + sin(time * 1.05f + bubble.phase) * bubble.driftAmp).coerceIn(-0.08f, 1.08f)
    }

    companion object {
        const val MAX_DT_SEC: Float = 0.05f
        private const val TWO_PI: Float = (2.0 * PI).toFloat()
    }
}

/**
 * Shared state and wobble-contour simulation for the Bubble Glass hero button.
 */
class BubbleHeroSimulation(
    seed: Int = 2718,
    private val maxMiniBubbles: Int = 24
) {
    class MiniBubble(
        var xNorm: Float,
        var yNorm: Float,
        val vxNorm: Float,
        val vyNorm: Float,
        val radiusFrac: Float,
        var life: Float,
        val maxLife: Float
    )

    private val rng = Random(seed)
    private val mutableMiniBubbles = mutableListOf<MiniBubble>()

    val miniBubbles: List<MiniBubble>
        get() = mutableMiniBubbles

    var time: Float = 0f
        private set
    var energy: Float = 0f
        private set
    var connected: Float = 0f
        private set
    var errorTint: Float = 0f
        private set
    var pressBounce: Float = 0f
        private set
    var shimmerAngleRad: Float = 0f
        private set

    fun update(dtSec: Float, state: ConnectVisualState, isPressed: Boolean = false) {
        val dt = dtSec.coerceIn(0f, BubbleBgField.MAX_DT_SEC)
        if (dt <= 0f) return

        time += dt
        val targetEnergy = if (state == ConnectVisualState.CONNECTING) 1f else 0f
        val targetConnected = if (state == ConnectVisualState.CONNECTED) 1f else 0f
        val targetError = if (state == ConnectVisualState.ERROR) 1f else 0f
        val targetBounce = if (isPressed) 1f else 0f

        energy = lerp(energy, targetEnergy, (dt * 3.5f).coerceIn(0f, 1f))
        connected = lerp(connected, targetConnected, (dt * 3.0f).coerceIn(0f, 1f))
        errorTint = lerp(errorTint, targetError, (dt * 3.2f).coerceIn(0f, 1f))
        pressBounce = lerp(pressBounce, targetBounce, (dt * 12f).coerceIn(0f, 1f))

        shimmerAngleRad = (shimmerAngleRad + dt * (0.4f + energy * 1.4f)) % TWO_PI

        if (state == ConnectVisualState.CONNECTING && mutableMiniBubbles.size < maxMiniBubbles) {
            if (rng.nextFloat() < dt * 9f) {
                val angle = rng.nextFloat() * TWO_PI
                val life = 1.2f + rng.nextFloat() * 0.6f
                mutableMiniBubbles.add(
                    MiniBubble(
                        xNorm = cos(angle) * 0.25f,
                        yNorm = sin(angle) * 0.25f,
                        vxNorm = (rng.nextFloat() - 0.5f) * 0.14f,
                        vyNorm = -0.18f - rng.nextFloat() * 0.20f,
                        radiusFrac = 0.012f + rng.nextFloat() * 0.022f,
                        life = life,
                        maxLife = life
                    )
                )
            }
        }

        val iterator = mutableMiniBubbles.iterator()
        while (iterator.hasNext()) {
            val mb = iterator.next()
            mb.life -= dt
            if (mb.life <= 0f) {
                iterator.remove()
            } else {
                mb.xNorm += mb.vxNorm * dt
                mb.yNorm += mb.vyNorm * dt
            }
        }
    }

    /**
     * Harmonic bubble contour radius relative to [baseRadius].
     */
    fun wobbleRadius(thetaRad: Float, baseRadius: Float): Float {
        val scaledBase = baseRadius * (1f + connected * 0.07f - pressBounce * 0.06f)
        val wobbleAmp = baseRadius * (0.026f + energy * 0.056f + pressBounce * 0.065f)
        val freq = 2.2f + energy * 3.4f
        val primary = sin(thetaRad * 3f + time * freq) * wobbleAmp
        val secondary = cos(thetaRad * 5f - time * freq * 0.8f) * wobbleAmp * 0.4f
        return scaledBase + primary + secondary
    }

    fun floatOffsetFrac(): Float = sin(time * 1.4f) * 0.018f

    private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t

    companion object {
        private const val TWO_PI: Float = (2.0 * PI).toFloat()
    }
}
