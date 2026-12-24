package com.kiktor.v2whitelist.ui.theme.specs

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import com.kiktor.v2whitelist.R
import com.kiktor.v2whitelist.core.model.theme.AppVisualTheme
import com.kiktor.v2whitelist.core.model.theme.ConnectVisualState
import com.kiktor.v2whitelist.core.model.theme.MedievalSiegeSimulation
import com.kiktor.v2whitelist.databinding.ActivityMainBinding
import com.kiktor.v2whitelist.ui.theme.AppThemeSpec
import com.kiktor.v2whitelist.ui.theme.ThemeBackdropRenderer
import com.kiktor.v2whitelist.ui.theme.ThemeHeroRenderer
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Medieval Siege theme:
 * stone castle (intact) -> catapult siege (fire, smoke, shaking, cracks) -> ruins with VPN banner.
 * Uses the shared [MedievalSiegeSimulation] from :core:model for seamless transitions.
 */
object MedievalThemeSpec : AppThemeSpec {
    override val theme: AppVisualTheme = AppVisualTheme.MEDIEVAL
    override val titleRes: Int = R.string.visual_theme_medieval
    override val themeOverlayRes: Int = R.style.ThemeOverlay_App_Medieval
    override val prefersDarkSystemBars: Boolean = true
    override val usesCustomHero: Boolean = true

    override fun createBackdropRenderer(context: Context): ThemeBackdropRenderer =
        MedievalBackdropRenderer(context)

    override fun createHeroRenderer(context: Context): ThemeHeroRenderer =
        MedievalHeroRenderer(context)

    override fun applyMainScreenStyle(
        context: Context,
        binding: ActivityMainBinding,
        state: ConnectVisualState
    ) {
        val density = context.resources.displayMetrics.density
        val oneDp = (1f * density).toInt().coerceAtLeast(1)

        binding.statusCard.setCardBackgroundColor(0xD9241E1A.toInt())
        binding.statusCard.strokeWidth = oneDp
        binding.statusCard.strokeColor = when (state) {
            ConnectVisualState.CONNECTED -> 0x804ADE80.toInt()
            ConnectVisualState.CONNECTING -> 0x80F97316.toInt()
            ConnectVisualState.ERROR -> 0x80F59E0B.toInt()
            ConnectVisualState.DISCONNECTED -> 0x66D4A373
        }

        binding.btnOpenServerList.backgroundTintList = ColorStateList.valueOf(0x2BE5A93C)
        binding.btnOpenServerList.iconTint = ColorStateList.valueOf(0xFFFDE08A.toInt())
        binding.btnOpenServerList.strokeWidth = oneDp
        binding.btnOpenServerList.strokeColor = ColorStateList.valueOf(0x66E5A93C)

        binding.btnSwitchServer.backgroundTintList = ColorStateList.valueOf(0x66166534)
        binding.btnSwitchServer.setTextColor(0xFFECFDF5.toInt())
        binding.btnSwitchServer.iconTint = ColorStateList.valueOf(0xFFECFDF5.toInt())
        binding.btnSwitchServer.strokeWidth = oneDp
        binding.btnSwitchServer.strokeColor = ColorStateList.valueOf(0x804ADE80.toInt())
    }
}

private class MedievalBackdropRenderer(context: Context) : ThemeBackdropRenderer {
    private val density = context.resources.displayMetrics.density
    private var state: ConnectVisualState = ConnectVisualState.DISCONNECTED
    private var time: Float = 0f
    private var siege: Float = 0f
    private var victory: Float = 0f
    private var lastSkyTopColor: Int = 0
    private var cachedHeight: Int = 0

    private val skyPaint = Paint(Paint.DITHER_FLAG)
    private val emberPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    override fun onSizeChanged(width: Int, height: Int) {
        cachedHeight = height
        rebuildSkyShader(force = true)
    }

    override fun setState(state: ConnectVisualState) {
        this.state = state
    }

    override fun update(dtSec: Float) {
        time += dtSec
        val targetSiege = if (state == ConnectVisualState.CONNECTING) 1f else 0f
        val targetVictory = if (state == ConnectVisualState.CONNECTED) 1f else 0f
        siege = MedievalSiegeSimulation.lerp(siege, targetSiege, (dtSec * 2.4f).coerceIn(0f, 1f))
        victory = MedievalSiegeSimulation.lerp(victory, targetVictory, (dtSec * 1.5f).coerceIn(0f, 1f))
        rebuildSkyShader(force = false)
    }

    override fun draw(canvas: Canvas, width: Float, height: Float) {
        canvas.drawRect(0f, 0f, width, height, skyPaint)

        val emberCount = if (state == ConnectVisualState.DISCONNECTED) 7 else 20
        val isVictory = victory > 0.5f
        for (i in 0 until emberCount) {
            val t = (time * (0.08f + (i % 5) * 0.03f) + i * 0.37f) % 1f
            val x = ((i * 73.1f) % width) + sin(time + i) * 12f * density
            val y = height * (1f - t)
            val r = (1.5f + (i % 2)) * density
            val alpha = if (isVictory) {
                ((1f - t) * 0.40f * 255f).toInt()
            } else {
                ((1f - t) * 0.50f * max(0.2f, siege) * 255f).toInt()
            }.coerceIn(0, 255)
            emberPaint.color = if (isVictory) {
                (0x00FDE047 or (alpha shl 24))
            } else {
                (0x00F97316 or (alpha shl 24))
            }
            canvas.drawCircle(x, y, r, emberPaint)
        }
    }

    private fun rebuildSkyShader(force: Boolean) {
        if (cachedHeight <= 0) return
        val r = MedievalSiegeSimulation.lerp(28f, 72f, siege).roundToInt().coerceIn(0, 255)
        val g = MedievalSiegeSimulation.lerp(27f, 26f, siege).roundToInt().coerceIn(0, 255)
        val b = MedievalSiegeSimulation.lerp(36f, 22f, siege).roundToInt().coerceIn(0, 255)
        val topColor = Color.rgb(r, g, b)
        if (!force && topColor == lastSkyTopColor) return
        lastSkyTopColor = topColor
        skyPaint.shader = LinearGradient(
            0f, 0f, 0f, cachedHeight.toFloat(),
            topColor, 0xFF181412.toInt(),
            Shader.TileMode.CLAMP
        )
    }
}

private class MedievalHeroRenderer(context: Context) : ThemeHeroRenderer {
    override val replacesStandardButton: Boolean = true

    private val density = context.resources.displayMetrics.density
    private val sim = MedievalSiegeSimulation()
    private var state: ConnectVisualState = ConnectVisualState.DISCONNECTED
    private var label: String = ""
    private var isPressed: Boolean = false
    private var pressBounce: Float = 0f

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    private val bannerTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFEF08A.toInt()
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textAlign = Paint.Align.LEFT
        textSize = 9f
    }
    private val path = Path()
    private val ovalRect = RectF()
    private val gateRect = RectF()

    override fun setState(state: ConnectVisualState) {
        this.state = state
    }

    override fun setButtonLabel(label: String) {
        this.label = label
    }

    override fun onPressedChanged(pressed: Boolean) {
        isPressed = pressed
    }

    override fun update(dtSec: Float) {
        sim.update(dtSec, state)
        pressBounce = MedievalSiegeSimulation.lerp(
            pressBounce,
            if (isPressed) 1f else 0f,
            (dtSec * 14f).coerceIn(0f, 1f)
        )
    }

    override fun draw(canvas: Canvas, width: Float, height: Float) {
        val sceneScale = min(
            width / MedievalSiegeSimulation.SCENE_WIDTH,
            height / MedievalSiegeSimulation.SCENE_HEIGHT
        )
        val offsetX = (width - MedievalSiegeSimulation.SCENE_WIDTH * sceneScale) * 0.5f
        val offsetY = (height - MedievalSiegeSimulation.SCENE_HEIGHT * sceneScale) * 0.5f

        val cx = MedievalSiegeSimulation.CENTER_X + sim.shakeOffsetX
        val gy = MedievalSiegeSimulation.GROUND_Y
        val dmg = sim.damage
        val pressScale = 1f - pressBounce * 0.04f

        canvas.save()
        canvas.translate(offsetX, offsetY)
        canvas.scale(sceneScale, sceneScale)
        canvas.translate(MedievalSiegeSimulation.SCENE_WIDTH * 0.5f, MedievalSiegeSimulation.SCENE_HEIGHT * 0.5f)
        canvas.scale(pressScale, pressScale)
        canvas.translate(-MedievalSiegeSimulation.SCENE_WIDTH * 0.5f, -MedievalSiegeSimulation.SCENE_HEIGHT * 0.5f)

        // Victory sunbeams behind ruined castle
        if (sim.victory > 0.02f) {
            drawVictoryRays(canvas, cx, gy - 75f, sim.victory)
        }

        // Ground mound
        fillPaint.shader = null
        fillPaint.color = 0xFF3B312A.toInt()
        ovalRect.set(cx - 122f, gy - 8f, cx + 122f, gy + 24f)
        canvas.drawOval(ovalRect, fillPaint)

        // Three castle towers (center, left, right)
        drawTower(canvas, cx - 32f, 64f, 132f, 0.36f, 0.8f, gy, dmg)
        drawTower(canvas, cx - 90f, 40f, 100f, 0.28f, -1f, gy, dmg)
        drawTower(canvas, cx + 50f, 40f, 100f, 0.44f, 1f, gy, dmg)

        // Main curtain wall
        val wallHeight = 60f * (1f - dmg * 0.28f)
        fillPaint.color = 0xFF5D554D.toInt()
        canvas.drawRect(cx - 56f, gy - wallHeight, cx + 56f, gy, fillPaint)

        // Arched gate
        path.reset()
        path.moveTo(cx - 16f, gy)
        path.lineTo(cx - 16f, gy - 26f)
        gateRect.set(cx - 16f, gy - 42f, cx + 16f, gy - 10f)
        path.arcTo(gateRect, 180f, 180f, false)
        path.lineTo(cx + 16f, gy)
        path.close()
        fillPaint.color = 0xFF1B1512.toInt()
        canvas.drawPath(path, fillPaint)

        if (dmg >= 0.55f) {
            val alpha = (0.85f * sim.victory * 255f).toInt().coerceIn(0, 255)
            fillPaint.shader = RadialGradient(
                cx, gy - 14f, 20f,
                0x00FDE047 or (alpha shl 24),
                0x00FDE047,
                Shader.TileMode.CLAMP
            )
            canvas.drawPath(path, fillPaint)
            fillPaint.shader = null
        } else {
            strokePaint.color = 0xFF78716C.toInt()
            strokePaint.strokeWidth = 2f
            var gx = -10f
            while (gx <= 10f) {
                canvas.drawLine(cx + gx, gy - 36f, cx + gx, gy, strokePaint)
                gx += 5f
            }
        }

        // Raised victory banner with decorative "VPN" emblem
        if (sim.victory > 0.03f) {
            val poleHeight = 42f * sim.victory
            val baseY = gy - wallHeight
            val wave = sin(sim.time * 4.5f) * 3.5f

            strokePaint.color = 0xFFD4A373.toInt()
            strokePaint.strokeWidth = 2.5f
            canvas.drawLine(cx, baseY, cx, baseY - poleHeight, strokePaint)

            path.reset()
            path.moveTo(cx, baseY - poleHeight)
            path.lineTo(cx + 38f, baseY - poleHeight + 4f + wave)
            path.lineTo(cx + 32f, baseY - poleHeight + 13f + wave)
            path.lineTo(cx + 38f, baseY - poleHeight + 21f + wave)
            path.lineTo(cx, baseY - poleHeight + 21f)
            path.close()
            fillPaint.color = 0xFF16A34A.toInt()
            canvas.drawPath(path, fillPaint)

            canvas.drawText("VPN", cx + 7f, baseY - poleHeight + 14f + wave * 0.4f, bannerTextPaint)
        }

        // Smoke particles
        for (sm in sim.smoke) {
            val alpha = (MedievalSiegeSimulation.clamp01(sm.life / sm.maxLife) * 0.28f * 255f)
                .toInt()
                .coerceIn(0, 255)
            fillPaint.color = 0x00B4AFAE or (alpha shl 24)
            canvas.drawCircle(sm.x, sm.y, sm.radius, fillPaint)
        }

        // Catapult projectiles
        fillPaint.color = 0xFFFEF08A.toInt()
        for (p in sim.projectiles) {
            canvas.drawCircle(p.currentX(), p.currentY(), 4.5f, fillPaint)
        }

        // Impact sparks
        for (sp in sim.sparks) {
            val alpha = (MedievalSiegeSimulation.clamp01(sp.life * 2f) * 255f).toInt().coerceIn(0, 255)
            val rgb = if (sp.isOrange) 0x00F97316 else 0x00FDE047
            fillPaint.color = rgb or (alpha shl 24)
            canvas.drawCircle(sp.x, sp.y, 2.3f, fillPaint)
        }

        // Standard button label below the castle (never replaced by theme-specific copy)
        if (label.isNotEmpty()) {
            textPaint.color = when (state) {
                ConnectVisualState.CONNECTED -> 0xFFFEF08A.toInt()
                ConnectVisualState.ERROR -> 0xFFFDE68A.toInt()
                else -> 0xFFF5EFE6.toInt()
            }
            textPaint.textSize = max(14f, 16f / max(0.7f, sceneScale / density))
            canvas.drawText(label, MedievalSiegeSimulation.CENTER_X, MedievalSiegeSimulation.SCENE_HEIGHT - 16f, textPaint)
        }

        canvas.restore()
    }

    private fun drawVictoryRays(canvas: Canvas, cx: Float, cy: Float, victory: Float) {
        val alpha = (0.18f * victory * 255f).toInt().coerceIn(0, 255)
        fillPaint.shader = LinearGradient(
            0f, -145f, 0f, 70f,
            0x00FDE047 or (alpha shl 24),
            0x00FDE047,
            Shader.TileMode.CLAMP
        )
        canvas.save()
        canvas.translate(cx, cy)
        for (i in -2..2) {
            canvas.save()
            canvas.rotate(i * 9.2f)
            path.reset()
            path.moveTo(-12f, -145f)
            path.lineTo(12f, -145f)
            path.lineTo(36f, 70f)
            path.lineTo(-36f, 70f)
            path.close()
            canvas.drawPath(path, fillPaint)
            canvas.restore()
        }
        canvas.restore()
        fillPaint.shader = null
    }

    private fun drawTower(
        canvas: Canvas,
        x: Float,
        tw: Float,
        fullHeight: Float,
        damageFactor: Float,
        roofSkew: Float,
        gy: Float,
        dmg: Float
    ) {
        val hc = fullHeight * (1f - dmg * damageFactor)
        val ty = gy - hc

        fillPaint.shader = null
        fillPaint.color = 0xFF6B625A.toInt()
        canvas.drawRect(x, ty, x + tw, gy, fillPaint)
        fillPaint.color = 0xFF8B8076.toInt()
        canvas.drawRect(x, ty, x + 6f, gy, fillPaint)
        fillPaint.color = 0xFF4B4540.toInt()
        canvas.drawRect(x + tw - 6f, ty, x + tw, gy, fillPaint)

        // Battlements that gradually crumble with damage
        val cnt = max(3, (tw / 12f).roundToInt())
        val bw = tw / (cnt * 1.45f)
        for (i in 0 until cnt) {
            val fl = MedievalSiegeSimulation.clamp01((dmg - (0.25f + (i % 3) * 0.25f)) * 2.8f)
            val alpha = ((1f - fl * 0.7f) * 255f).toInt().coerceIn(0, 255)
            fillPaint.color = 0x008B8076 or (alpha shl 24)
            val bx = x + i * (tw / cnt) + 1f
            val by = ty - 8f + fl * 18f
            canvas.drawRect(bx, by, bx + bw, by + 10f, fillPaint)
        }

        // Arrow slit window (glows warm orange during siege)
        fillPaint.color = if (sim.siege > 0.15f) 0xFFF97316.toInt() else 0xFF1E1A18.toInt()
        canvas.drawRect(x + tw * 0.5f - 3f, ty + 20f, x + tw * 0.5f + 3f, ty + 33f, fillPaint)

        // Tilting pitched roof that fades out in ruins
        if (dmg < 0.85f) {
            val roofAlpha = (MedievalSiegeSimulation.clamp01(1f - dmg * 1.35f) * 255f)
                .toInt()
                .coerceIn(0, 255)
            canvas.save()
            canvas.translate(x + tw * 0.5f, ty - 6f)
            canvas.rotate(dmg * roofSkew * 25.8f)
            fillPaint.color = 0x007C2D12 or (roofAlpha shl 24)
            path.reset()
            path.moveTo(-tw * 0.5f - 3f, 0f)
            path.lineTo(0f, -26f)
            path.lineTo(tw * 0.5f + 3f, 0f)
            path.close()
            canvas.drawPath(path, fillPaint)
            canvas.restore()
        }
    }
}
