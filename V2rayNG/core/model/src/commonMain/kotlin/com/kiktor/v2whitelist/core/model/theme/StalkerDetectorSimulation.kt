package com.kiktor.v2whitelist.core.model.theme

import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

/**
 * Shared procedural simulation for the Zone / PDA ("Veles"-style detector) hero scene.
 * Drives radar sweep rotation, smooth scan/lock/error transitions, blinking LEDs,
 * and deterministic false-positive anomaly blips.
 */
class StalkerDetectorSimulation(
    blipCount: Int = 6,
    seed: Int = 2007
) {
    data class DetectorBlip(
        val angleRad: Float,
        val distanceFrac: Float,
        val phase: Float
    )

    private val rng = Random(seed)

    var time: Float = 0f
        private set
    var radarAngleRad: Float = 0f
        private set
    var scan: Float = 0f
        private set
    var lock: Float = 0f
        private set
    var errorGlow: Float = 0f
        private set
    var ledBlink: Float = 0f
        private set

    val blips: List<DetectorBlip> = List(blipCount) {
        DetectorBlip(
            angleRad = rng.nextFloat() * TWO_PI,
            distanceFrac = 0.28f + rng.nextFloat() * 0.56f,
            phase = rng.nextFloat() * TWO_PI
        )
    }

    fun update(dtSec: Float, state: ConnectVisualState) {
        val dt = dtSec.coerceIn(0f, MAX_DT_SEC)
        if (dt <= 0f) return

        time += dt
        val sweepSpeed = when (state) {
            ConnectVisualState.CONNECTING -> 3.2f
            ConnectVisualState.CONNECTED -> 0.9f
            ConnectVisualState.ERROR -> 1.4f
            ConnectVisualState.DISCONNECTED -> 0.3f
        }
        radarAngleRad = (radarAngleRad + dt * sweepSpeed) % TWO_PI

        val targetScan = if (state == ConnectVisualState.CONNECTING) 1f else 0f
        val targetLock = if (state == ConnectVisualState.CONNECTED) 1f else 0f
        val targetError = if (state == ConnectVisualState.ERROR) 1f else 0f

        scan = lerp(scan, targetScan, (dt * 3.0f).coerceIn(0f, 1f))
        lock = lerp(lock, targetLock, (dt * 2.8f).coerceIn(0f, 1f))
        errorGlow = lerp(errorGlow, targetError, (dt * 3.5f).coerceIn(0f, 1f))

        ledBlink = when (state) {
            ConnectVisualState.CONNECTING -> 0.5f + 0.5f * sin(time * 10f)
            ConnectVisualState.ERROR -> 0.5f + 0.5f * sin(time * 8f)
            ConnectVisualState.CONNECTED -> 1f
            ConnectVisualState.DISCONNECTED -> 0.15f
        }
    }

    /**
     * Returns normalized alpha [0..1] for an anomaly blip during scanning.
     */
    fun blipIntensity(blip: DetectorBlip): Float {
        if (scan <= 0.05f) return 0f
        val pulse = 0.5f + 0.5f * sin(time * 6f + blip.phase)
        if (pulse < 0.35f) return 0f
        return (pulse * scan * 0.9f).coerceIn(0f, 1f)
    }

    fun artifactPulseScale(): Float {
        return 1f + sin(time * 4.5f) * 0.14f
    }

    fun scanLineProgress(cycleSec: Float = 4.2f): Float {
        val safeCycle = cycleSec.coerceAtLeast(0.5f)
        return (time % safeCycle) / safeCycle
    }

    private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t

    companion object {
        const val MAX_DT_SEC: Float = 0.05f
        private const val TWO_PI: Float = (2.0 * PI).toFloat()
    }
}
