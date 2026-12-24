package com.kiktor.v2whitelist.core.model.theme

import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

/**
 * Shared 3D starfield and warp-orbit simulation for the Space visual theme.
 * Keeps ~84 stars in a lightweight array with smooth transitions across
 * DISCONNECTED (drift), CONNECTING (hyperjump streaks), CONNECTED (orbit + shield),
 * and ERROR (decelerated alert glow).
 */
class SpaceWarpSimulation(
    starCount: Int = 84,
    seed: Int = 2049
) {
    data class Star(
        var x: Float,
        var y: Float,
        var z: Float,
        var prevZ: Float,
        val colorKind: Int
    )

    private val rng = Random(seed)

    var time: Float = 0f
        private set
    var warp: Float = 0f
        private set
    var orbit: Float = 0f
        private set
    var errorGlow: Float = 0f
        private set
    var satelliteAngleRad: Float = 0f
        private set

    val stars: List<Star> = List(starCount) {
        val z = 0.08f + rng.nextFloat() * 0.92f
        Star(
            x = (rng.nextFloat() - 0.5f) * 2f,
            y = (rng.nextFloat() - 0.5f) * 2f,
            z = z,
            prevZ = z,
            colorKind = rng.nextInt(3)
        )
    }

    fun update(dtSec: Float, state: ConnectVisualState) {
        val dt = dtSec.coerceIn(0f, MAX_DT_SEC)
        if (dt <= 0f) return

        time += dt

        val targetWarp = if (state == ConnectVisualState.CONNECTING) 1f else 0f
        val targetOrbit = if (state == ConnectVisualState.CONNECTED) 1f else 0f
        val targetError = if (state == ConnectVisualState.ERROR) 1f else 0f

        warp = lerp(warp, targetWarp, (dt * 2.8f).coerceIn(0f, 1f))
        orbit = lerp(orbit, targetOrbit, (dt * 2.2f).coerceIn(0f, 1f))
        errorGlow = lerp(errorGlow, targetError, (dt * 3.0f).coerceIn(0f, 1f))

        val baseSpeed = if (state == ConnectVisualState.ERROR) 0.03f else 0.08f
        val starSpeed = baseSpeed + warp * 1.9f + orbit * 0.06f

        for (s in stars) {
            s.prevZ = s.z
            s.z -= starSpeed * dt
            if (s.z <= 0.03f) {
                s.x = (rng.nextFloat() - 0.5f) * 2f
                s.y = (rng.nextFloat() - 0.5f) * 2f
                s.z = 1f
                s.prevZ = 1f
            }
        }

        val satSpeed = if (state == ConnectVisualState.ERROR) {
            0.35f
        } else {
            1.15f + warp * 4.5f + orbit * 0.35f
        }
        satelliteAngleRad = (satelliteAngleRad + dt * satSpeed) % TWO_PI
    }

    fun shieldPulse(): Float = sin(time * 2.5f)

    private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t

    companion object {
        const val MAX_DT_SEC: Float = 0.05f
        private const val TWO_PI: Float = (2.0 * PI).toFloat()
    }
}
