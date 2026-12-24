package com.kiktor.v2whitelist.ui.theme.specs

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import com.kiktor.v2whitelist.R
import com.kiktor.v2whitelist.core.model.theme.AppVisualTheme
import com.kiktor.v2whitelist.core.model.theme.ConnectVisualState
import com.kiktor.v2whitelist.core.model.theme.SpaceWarpSimulation
import com.kiktor.v2whitelist.databinding.ActivityMainBinding
import com.kiktor.v2whitelist.ui.theme.AppThemeSpec
import com.kiktor.v2whitelist.ui.theme.ThemeBackdropRenderer
import com.kiktor.v2whitelist.ui.theme.ThemeHeroRenderer
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Space (Warp Jump) visual theme:
 * 3D starfield backdrop (drift -> hyperjump streaks -> calm orbit),
 * lightweight translucent glassmorphism status card, and a planet hero button
 * with tilted warp ring, orbiting satellite, shield aura, and the standard button label.
 */
object SpaceThemeSpec : AppThemeSpec {
    override val theme: AppVisualTheme = AppVisualTheme.SPACE
    override val titleRes: Int = R.string.visual_theme_space
    override val themeOverlayRes: Int = R.style.ThemeOverlay_App_Space
    override val prefersDarkSystemBars: Boolean = true
    override val usesCustomHero: Boolean = true

    override fun createBackdropRenderer(context: Context): ThemeBackdropRenderer =
        SpaceBackdropRenderer()

    override fun createHeroRenderer(context: Context): ThemeHeroRenderer =
        SpaceHeroRenderer()

    override fun applyMainScreenStyle(
        context: Context,
        binding: ActivityMainBinding,
        state: ConnectVisualState
    ) {
        val density = context.resources.displayMetrics.density
        val oneDp = (1f * density).toInt().coerceAtLeast(1)

        // Lightweight glassmorphism: translucent dark space fill + crisp cyan rim
        binding.statusCard.setCardBackgroundColor(0xA30F172A.toInt())
        binding.statusCard.strokeWidth = oneDp
        binding.statusCard.strokeColor = when (state) {
            ConnectVisualState.CONNECTED -> 0xB322D3EE.toInt()
            ConnectVisualState.CONNECTING -> 0xB3A855F7.toInt()
            ConnectVisualState.ERROR -> 0xB3EF4444.toInt()
            ConnectVisualState.DISCONNECTED -> 0x5E38BDF8
        }

        binding.btnOpenServerList.backgroundTintList = ColorStateList.valueOf(0x99162344.toInt())
        binding.btnOpenServerList.iconTint = ColorStateList.valueOf(0xFFEEF5FF.toInt())
        binding.btnOpenServerList.strokeWidth = oneDp
        binding.btnOpenServerList.strokeColor = ColorStateList.valueOf(0x6667CEF8)

        binding.btnSwitchServer.backgroundTintList = ColorStateList.valueOf(0x80133C5E.toInt())
        binding.btnSwitchServer.setTextColor(0xFFE0F2FE.toInt())
        binding.btnSwitchServer.iconTint = ColorStateList.valueOf(0xFF67CEF8.toInt())
        binding.btnSwitchServer.strokeWidth = oneDp
        binding.btnSwitchServer.strokeColor = ColorStateList.valueOf(0x8067CEF8.toInt())
    }
}

private class SpaceBackdropRenderer : ThemeBackdropRenderer {
    private val sim = SpaceWarpSimulation()
    private var state: ConnectVisualState = ConnectVisualState.DISCONNECTED

    private val bgPaint = Paint().apply { style = Paint.Style.FILL }
    private val starDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val starStreakPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private var cachedW = -1f
    private var cachedH = -1f

    override fun setState(state: ConnectVisualState) {
        this.state = state
    }

    override fun update(dtSec: Float) {
        sim.update(dtSec, state)
    }

    override fun draw(canvas: Canvas, width: Float, height: Float) {
        if (cachedW != width || cachedH != height) {
            cachedW = width
            cachedH = height
            bgPaint.shader = RadialGradient(
                width * 0.5f,
                height * 0.5f,
                maxOf(width, height) * 0.72f,
                intArrayOf(0xFF0E1730.toInt(), 0xFF050814.toInt(), 0xFF02030A.toInt()),
                floatArrayOf(0f, 0.70f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, width, height, bgPaint)

        val cx = width * 0.5f
        val cy = height * 0.48f
        val scaleX = width * 0.48f
        val scaleY = height * 0.42f

        for (s in sim.stars) {
            val sx = cx + (s.x / s.z) * scaleX
            val sy = cy + (s.y / s.z) * scaleY
            val px = cx + (s.x / s.prevZ) * scaleX
            val py = cy + (s.y / s.prevZ) * scaleY
            val depthAlpha = ((1f - s.z) * 1.4f).coerceIn(0f, 1f)
            val rgb = when (s.colorKind) {
                0 -> 0xE0F2FE
                1 -> 0xC4B5FD
                else -> 0xFFFFFF
            }

            if (sim.warp > 0.08f) {
                val alpha = (depthAlpha * (0.4f + sim.warp * 0.6f) * 255f).toInt().coerceIn(0, 255)
                starStreakPaint.color = (alpha shl 24) or rgb
                starStreakPaint.strokeWidth = (1f + (1f - s.z) * 2.1f) * (width / 420f).coerceAtLeast(1f)
                canvas.drawLine(px, py, sx, sy, starStreakPaint)
            } else {
                val alpha = (depthAlpha * 0.85f * 255f).toInt().coerceIn(0, 255)
                starDotPaint.color = (alpha shl 24) or rgb
                val radius = (0.9f + (1f - s.z) * 1.9f) * (width / 420f).coerceAtLeast(1f)
                canvas.drawCircle(sx, sy, radius, starDotPaint)
            }
        }
    }
}

private class SpaceHeroRenderer : ThemeHeroRenderer {
    override val replacesStandardButton: Boolean = true

    private val sim = SpaceWarpSimulation(starCount = 0)
    private var state: ConnectVisualState = ConnectVisualState.DISCONNECTED
    private var buttonLabel: String = ""
    private var isPressed: Boolean = false
    private var pressScale: Float = 1f

    private val ringRect = RectF()
    private val shieldPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val planetPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val satGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val satPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFF8FAFC.toInt()
        style = Paint.Style.FILL
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }

    override fun setState(state: ConnectVisualState) {
        this.state = state
    }

    override fun setButtonLabel(label: String) {
        this.buttonLabel = label
    }

    override fun onPressedChanged(pressed: Boolean) {
        isPressed = pressed
    }

    override fun update(dtSec: Float) {
        sim.update(dtSec, state)
        val targetScale = if (isPressed) 0.95f else 1f
        pressScale += (targetScale - pressScale) * (dtSec * 14f).coerceIn(0f, 1f)
    }

    override fun draw(canvas: Canvas, width: Float, height: Float) {
        val base = min(width, height)
        val cx = width / 2f
        val cy = height / 2f
        val r = base * 0.27f
        val ringRx = base * 0.41f
        val ringRy = base * 0.12f

        canvas.save()
        canvas.translate(cx, cy)
        canvas.scale(pressScale, pressScale)

        // Shield / nebula halo around planet
        val shieldR = r + base * 0.13f + sim.shieldPulse() * base * 0.015f
        val shieldColors = when {
            sim.errorGlow > 0.35f -> intArrayOf(0x55EF4444, 0x26B91C45, 0x00000000)
            sim.warp > 0.35f -> intArrayOf(0x59A855F7, 0x3338BDF8, 0x00000000)
            sim.orbit > 0.35f -> intArrayOf(0x5922D3EE, 0x2438BDF8, 0x00000000)
            else -> intArrayOf(0x3864748B, 0x1838BDF8, 0x00000000)
        }
        shieldPaint.shader = RadialGradient(
            0f, 0f, shieldR + base * 0.07f,
            shieldColors,
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(0f, 0f, shieldR + base * 0.07f, shieldPaint)

        val sx = cos(sim.satelliteAngleRad) * ringRx
        val sy = sin(sim.satelliteAngleRad) * ringRy
        val satGlowColor = if (state == ConnectVisualState.ERROR) 0x66EF4444 else 0x7338BDF8

        // Tilted warp ring (back arc) + satellite when behind planet
        ringRect.set(-ringRx, -ringRy, ringRx, ringRy)
        canvas.save()
        canvas.rotate(-20f)
        ringPaint.color = when {
            sim.errorGlow > 0.25f -> 0xB3EF4444.toInt()
            sim.warp > 0.2f -> 0xFFA855F7.toInt()
            sim.orbit > 0.2f -> 0xFF22D3EE.toInt()
            else -> 0x7394A3B8
        }
        ringPaint.strokeWidth = base * (if (sim.warp > 0.2f) 0.015f else 0.010f)
        canvas.drawArc(ringRect, 180f, 180f, false, ringPaint)
        if (sy < 0f) {
            satGlowPaint.color = satGlowColor
            canvas.drawCircle(sx, sy, base * 0.036f, satGlowPaint)
            canvas.drawCircle(sx, sy, base * 0.017f, satPaint)
        }
        canvas.restore()

        // Planet sphere
        val planetColors = when (state) {
            ConnectVisualState.CONNECTED -> intArrayOf(0xFF38BDF8.toInt(), 0xFF0284C7.toInt(), 0xFF082F49.toInt())
            ConnectVisualState.CONNECTING -> intArrayOf(0xFFC084FC.toInt(), 0xFF6D28D9.toInt(), 0xFF1E1B4B.toInt())
            ConnectVisualState.ERROR -> intArrayOf(0xFFF87171.toInt(), 0xFF991B45.toInt(), 0xFF2D0A1B.toInt())
            ConnectVisualState.DISCONNECTED -> intArrayOf(0xFF475569.toInt(), 0xFF1E293B.toInt(), 0xFF0F172A.toInt())
        }
        planetPaint.shader = RadialGradient(
            -r * 0.31f, -r * 0.34f, r * 1.15f,
            planetColors,
            floatArrayOf(0f, 0.56f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(0f, 0f, r, planetPaint)

        // Tilted warp ring (front arc) + satellite when in front of planet
        canvas.save()
        canvas.rotate(-20f)
        ringPaint.color = when {
            sim.errorGlow > 0.25f -> 0xFFFCA5A5.toInt()
            sim.warp > 0.2f -> 0xFF38BDF8.toInt()
            sim.orbit > 0.2f -> 0xFF67E8F9.toInt()
            else -> 0x99CBD5E1.toInt()
        }
        ringPaint.strokeWidth = base * (if (sim.warp > 0.2f) 0.017f else 0.011f)
        canvas.drawArc(ringRect, 0f, 180f, false, ringPaint)

        if (sy >= 0f) {
            satGlowPaint.color = satGlowColor
            canvas.drawCircle(sx, sy, base * 0.036f, satGlowPaint)
            canvas.drawCircle(sx, sy, base * 0.017f, satPaint)
        }
        canvas.restore()

        // Standard button label centered on the planet
        if (buttonLabel.isNotEmpty()) {
            var textSize = base * 0.082f
            textPaint.textSize = textSize
            val maxW = r * 1.62f
            val measured = textPaint.measureText(buttonLabel)
            if (measured > maxW && measured > 0f) {
                textSize *= (maxW / measured)
                textPaint.textSize = textSize
            }
            textPaint.setShadowLayer(base * 0.025f, 0f, base * 0.006f, 0x99020617.toInt())
            val baseline = -(textPaint.descent() + textPaint.ascent()) / 2f
            canvas.drawText(buttonLabel, 0f, baseline, textPaint)
            textPaint.clearShadowLayer()
        }

        canvas.restore()
    }
}
