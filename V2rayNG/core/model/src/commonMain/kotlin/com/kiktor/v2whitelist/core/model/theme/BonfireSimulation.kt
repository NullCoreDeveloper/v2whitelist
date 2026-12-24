package com.kiktor.v2whitelist.core.model.theme

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random

/**
 * Shared procedural ember/ash particle field for the Bonfire (Souls-inspired) backdrop.
 * Coordinates are normalized to [0..1] so Android Canvas and Desktop Compose Canvas stay consistent.
 */
class BonfireEmberField(
    count: Int = 36,
    seed: Int = 1041
) {
    class EmberParticle(
        var x: Float,
        var y: Float,
        val speed: Float,
        val drift: Float,
        val radius: Float,
        val phase: Float,
        val isGold: Boolean
    )

    private val rng = Random(seed)

    var time: Float = 0f
        private set

    val embers: List<EmberParticle> = List(count) {
        EmberParticle(
            x = 0.12f + rng.nextFloat() * 0.76f,
            y = rng.nextFloat(),
            speed = 0.045f + rng.nextFloat() * 0.095f,
            drift = 0.015f + rng.nextFloat() * 0.032f,
            radius = 1.1f + rng.nextFloat() * 2.1f,
            phase = rng.nextFloat() * (2f * PI.toFloat()),
            isGold = rng.nextFloat() < 0.28f
        )
    }

    fun update(dtSec: Float, state: ConnectVisualState) {
        val dt = dtSec.coerceIn(0f, MAX_DT_SEC)
        if (dt <= 0f) return

        time += dt
        val speedMult = when (state) {
            ConnectVisualState.CONNECTING -> 2.1f
            ConnectVisualState.CONNECTED -> 1.2f
            ConnectVisualState.ERROR -> 0.7f
            ConnectVisualState.DISCONNECTED -> 0.48f
        }

        for (e in embers) {
            e.y -= e.speed * speedMult * dt
            e.x += sin(time * 1.4f + e.phase) * e.drift * dt
            if (e.y < -0.04f) {
                e.y = 1.04f
                e.x = 0.18f + rng.nextFloat() * 0.64f
            }
            if (e.x < 0.02f) e.x = 0.02f
            if (e.x > 0.98f) e.x = 0.98f
        }
    }

    fun emberAlpha(ember: EmberParticle): Float {
        return (1f - abs(ember.y - 0.5f) * 1.7f).coerceIn(0f, 1f)
    }

    companion object {
        const val MAX_DT_SEC: Float = 0.05f
    }
}

/**
 * Shared state interpolator for the Bonfire (Souls-inspired) central hero scene.
 */
class BonfireSceneSimulation {
    var time: Float = 0f
        private set
    var flame: Float = 0.08f
        private set
    var bannerAlpha: Float = 0f
        private set
    var emberIntensity: Float = 0.15f
        private set

    fun update(dtSec: Float, state: ConnectVisualState) {
        val dt = dtSec.coerceIn(0f, BonfireEmberField.MAX_DT_SEC)
        if (dt <= 0f) return

        time += dt

        val targetFlame = when (state) {
            ConnectVisualState.CONNECTED -> 1.0f
            ConnectVisualState.CONNECTING -> 0.72f
            ConnectVisualState.ERROR -> 0.14f
            ConnectVisualState.DISCONNECTED -> 0.08f
        }
        val targetBanner = if (state == ConnectVisualState.CONNECTED) 1.0f else 0.0f
        val targetEmber = when (state) {
            ConnectVisualState.CONNECTED -> 1.0f
            ConnectVisualState.CONNECTING -> 0.8f
            ConnectVisualState.ERROR -> 0.45f
            ConnectVisualState.DISCONNECTED -> 0.15f
        }

        flame = lerp(flame, targetFlame, (dt * 2.0f).coerceIn(0f, 1f))
        bannerAlpha = lerp(bannerAlpha, targetBanner, (dt * 1.7f).coerceIn(0f, 1f))
        emberIntensity = lerp(emberIntensity, targetEmber, (dt * 2.2f).coerceIn(0f, 1f))
    }

    private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t
}
