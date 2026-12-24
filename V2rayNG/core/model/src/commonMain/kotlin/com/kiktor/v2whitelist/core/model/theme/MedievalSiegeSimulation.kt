package com.kiktor.v2whitelist.core.model.theme

import kotlin.math.PI
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/**
 * Shared procedural simulation for the Medieval Siege theme.
 * Works in a normalized scene coordinate space ([SCENE_WIDTH] x [SCENE_HEIGHT])
 * so Android Canvas and Desktop Compose Canvas render identical seamless transitions.
 */
class MedievalSiegeSimulation(
    seed: Int = 1347
) {
    class SmokeParticle(
        var x: Float,
        var y: Float,
        var vx: Float,
        var vy: Float,
        var radius: Float,
        var life: Float,
        val maxLife: Float
    )

    class Projectile(
        val sx: Float,
        val sy: Float,
        val tx: Float,
        val ty: Float,
        var t: Float,
        val duration: Float,
        val arcHeight: Float
    ) {
        fun currentX(): Float = sx + (tx - sx) * t
        fun currentY(): Float = sy + (ty - sy) * t - sin(t * PI.toFloat()) * arcHeight
    }

    class SparkParticle(
        var x: Float,
        var y: Float,
        var vx: Float,
        var vy: Float,
        var life: Float,
        val isOrange: Boolean
    )

    private val rng = Random(seed)

    var time: Float = 0f
        private set
    var siege: Float = 0f
        private set
    var damage: Float = 0f
        private set
    var victory: Float = 0f
        private set
    var shake: Float = 0f
        private set
    var shakeOffsetX: Float = 0f
        private set

    private var nextShotIn: Float = 0.25f

    val smoke: MutableList<SmokeParticle> = mutableListOf()
    val projectiles: MutableList<Projectile> = mutableListOf()
    val sparks: MutableList<SparkParticle> = mutableListOf()

    fun update(dtSec: Float, state: ConnectVisualState) {
        val dt = dtSec.coerceIn(0f, MAX_DT_SEC)
        if (dt <= 0f) return

        time += dt

        val targetSiege = if (state == ConnectVisualState.CONNECTING) 1f else 0f
        val targetDamage = when (state) {
            ConnectVisualState.CONNECTED -> 1f
            ConnectVisualState.CONNECTING -> 0.55f
            ConnectVisualState.ERROR -> 0.35f
            ConnectVisualState.DISCONNECTED -> 0f
        }
        val targetVictory = if (state == ConnectVisualState.CONNECTED) 1f else 0f

        siege = lerp(siege, targetSiege, (dt * 2.4f).coerceIn(0f, 1f))
        val damageSpeed = when (state) {
            ConnectVisualState.CONNECTING -> 0.55f
            ConnectVisualState.ERROR -> 0.9f
            else -> 1.35f
        }
        damage = lerp(damage, targetDamage, (dt * damageSpeed).coerceIn(0f, 1f))
        victory = lerp(victory, targetVictory, (dt * 1.5f).coerceIn(0f, 1f))
        shake = max(0f, shake - dt * 14f)
        shakeOffsetX = if (shake > 0.01f) (rng.nextFloat() - 0.5f) * shake else 0f

        // Spawn catapult projectiles during siege (CONNECTING)
        if (state == ConnectVisualState.CONNECTING) {
            nextShotIn -= dt
            if (nextShotIn <= 0f) {
                nextShotIn = 0.55f + rng.nextFloat() * 0.45f
                if (projectiles.size < MAX_PROJECTILES) {
                    val fromLeft = rng.nextBoolean()
                    projectiles.add(
                        Projectile(
                            sx = if (fromLeft) -10f else SCENE_WIDTH + 10f,
                            sy = SCENE_HEIGHT * (0.42f + rng.nextFloat() * 0.2f),
                            tx = SCENE_WIDTH * (0.32f + rng.nextFloat() * 0.36f),
                            ty = SCENE_HEIGHT * (0.40f + rng.nextFloat() * 0.22f),
                            t = 0f,
                            duration = 0.65f,
                            arcHeight = 80f
                        )
                    )
                }
            }
        } else {
            nextShotIn = 0.2f
        }

        // Spawn rising smoke once castle takes noticeable damage
        if (damage > 0.22f && smoke.size < MAX_SMOKE) {
            val smokeRate = if (siege > 0.3f) 13f else 5f
            if (rng.nextFloat() < dt * smokeRate) {
                smoke.add(
                    SmokeParticle(
                        x = SCENE_WIDTH * (0.32f + rng.nextFloat() * 0.36f),
                        y = SCENE_HEIGHT * (0.45f + rng.nextFloat() * 0.14f),
                        vx = 6f + (rng.nextFloat() - 0.5f) * 14f,
                        vy = -24f - rng.nextFloat() * 20f,
                        radius = 7f + rng.nextFloat() * 9f,
                        life = 1.8f,
                        maxLife = 1.8f
                    )
                )
            }
        }

        // Update smoke particles
        for (i in smoke.lastIndex downTo 0) {
            val sm = smoke[i]
            sm.life -= dt
            if (sm.life <= 0f) {
                smoke.removeAt(i)
                continue
            }
            sm.x += sm.vx * dt
            sm.y += sm.vy * dt
            sm.radius += dt * 7f
        }

        // Update projectiles and spawn impact sparks
        for (i in projectiles.lastIndex downTo 0) {
            val p = projectiles[i]
            p.t += dt / p.duration
            if (p.t >= 1f) {
                shake = min(7f, shake + 4f)
                repeat(9) { k ->
                    if (sparks.size < MAX_SPARKS) {
                        sparks.add(
                            SparkParticle(
                                x = p.tx,
                                y = p.ty,
                                vx = (rng.nextFloat() - 0.5f) * 140f,
                                vy = -50f - rng.nextFloat() * 100f,
                                life = 0.5f,
                                isOrange = k % 2 == 1
                            )
                        )
                    }
                }
                projectiles.removeAt(i)
            }
        }

        // Update sparks
        for (i in sparks.lastIndex downTo 0) {
            val sp = sparks[i]
            sp.life -= dt
            if (sp.life <= 0f) {
                sparks.removeAt(i)
                continue
            }
            sp.x += sp.vx * dt
            sp.y += sp.vy * dt
            sp.vy += 260f * dt
        }
    }

    fun reset() {
        time = 0f
        siege = 0f
        damage = 0f
        victory = 0f
        shake = 0f
        shakeOffsetX = 0f
        nextShotIn = 0.25f
        smoke.clear()
        projectiles.clear()
        sparks.clear()
    }

    companion object {
        const val SCENE_WIDTH: Float = 300f
        const val SCENE_HEIGHT: Float = 280f
        const val CENTER_X: Float = SCENE_WIDTH * 0.5f
        const val GROUND_Y: Float = SCENE_HEIGHT * 0.78f

        private const val MAX_DT_SEC: Float = 0.05f
        private const val MAX_SMOKE: Int = 40
        private const val MAX_PROJECTILES: Int = 8
        private const val MAX_SPARKS: Int = 64

        fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t
        fun clamp01(v: Float): Float = v.coerceIn(0f, 1f)
    }
}
