package com.kiktor.v2whitelist.ui.theme.specs

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import com.kiktor.v2whitelist.R
import com.kiktor.v2whitelist.core.model.theme.AppVisualTheme
import com.kiktor.v2whitelist.core.model.theme.CasinoSlotSimulation
import com.kiktor.v2whitelist.core.model.theme.ConnectVisualState
import com.kiktor.v2whitelist.databinding.ActivityMainBinding
import com.kiktor.v2whitelist.ui.theme.AppThemeSpec
import com.kiktor.v2whitelist.ui.theme.ThemeBackdropRenderer
import com.kiktor.v2whitelist.ui.theme.ThemeHeroRenderer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.sin

/**
 * Casino ("One-Armed Bandit") visual theme:
 * emerald felt backdrop with gold diamond lattice, gold-framed status card,
 * and a procedural 3-reel slot machine with spring-back lever, marquee bulbs (<= 3 Hz),
 * comedic misses while connecting, localized V-P-N / В-П-Н jackpot, and confetti burst.
 * Deliberately hides the standard Start/Cancel/Stop text (preserved via contentDescription).
 */
object CasinoThemeSpec : AppThemeSpec {
    override val theme: AppVisualTheme = AppVisualTheme.CASINO
    override val titleRes: Int = R.string.visual_theme_casino
    override val themeOverlayRes: Int = R.style.ThemeOverlay_App_Casino
    override val prefersDarkSystemBars: Boolean = true
    override val usesCustomHero: Boolean = true

    override fun createBackdropRenderer(context: Context): ThemeBackdropRenderer =
        CasinoBackdropRenderer(context)

    override fun createHeroRenderer(context: Context): ThemeHeroRenderer =
        CasinoHeroRenderer(context)

    override fun applyMainScreenStyle(
        context: Context,
        binding: ActivityMainBinding,
        state: ConnectVisualState
    ) {
        val density = context.resources.displayMetrics.density
        val borderPx = (1.5f * density).toInt().coerceAtLeast(1)

        binding.statusCard.setCardBackgroundColor(0xE80A241B.toInt())
        binding.statusCard.strokeWidth = borderPx
        binding.statusCard.strokeColor = when (state) {
            ConnectVisualState.CONNECTED -> 0xFFFDE047.toInt()
            ConnectVisualState.CONNECTING -> 0xFFE6C35C.toInt()
            ConnectVisualState.ERROR -> 0xFFEF4444.toInt()
            ConnectVisualState.DISCONNECTED -> 0xB3D4AF37.toInt()
        }

        binding.btnOpenServerList.backgroundTintList = ColorStateList.valueOf(0xFF4A3A0E.toInt())
        binding.btnOpenServerList.iconTint = ColorStateList.valueOf(0xFFFDEEA8.toInt())
        binding.btnOpenServerList.strokeWidth = (1f * density).toInt().coerceAtLeast(1)
        binding.btnOpenServerList.strokeColor = ColorStateList.valueOf(0xB3E6C35C.toInt())

        binding.btnSwitchServer.backgroundTintList = ColorStateList.valueOf(0xFF4A3A0E.toInt())
        binding.btnSwitchServer.setTextColor(0xFFFDEEA8.toInt())
        binding.btnSwitchServer.iconTint = ColorStateList.valueOf(0xFFE6C35C.toInt())
        binding.btnSwitchServer.strokeWidth = (1f * density).toInt().coerceAtLeast(1)
        binding.btnSwitchServer.strokeColor = ColorStateList.valueOf(0xCCE6C35C.toInt())
    }
}

private class CasinoBackdropRenderer(context: Context) : ThemeBackdropRenderer {
    override val isAnimated: Boolean = false

    private val density = context.resources.displayMetrics.density
    private val bgPaint = Paint().apply { style = Paint.Style.FILL }
    private val diamondPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x14D4AF37
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
    }
    private val diamondPath = Path()
    private var cachedW = -1f
    private var cachedH = -1f

    override fun draw(canvas: Canvas, width: Float, height: Float) {
        if (cachedW != width || cachedH != height) {
            cachedW = width
            cachedH = height
            bgPaint.shader = RadialGradient(
                width * 0.5f,
                height * 0.42f,
                maxOf(width, height) * 0.72f,
                intArrayOf(0xFF13543E.toInt(), 0xFF093024.toInt(), 0xFF051A13.toInt()),
                floatArrayOf(0f, 0.6f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, width, height, bgPaint)

        val step = 34f * density
        val half = 12f * density
        var y = -step
        while (y < height + step) {
            var x = -step
            while (x < width + step) {
                diamondPath.reset()
                diamondPath.moveTo(x, y - half)
                diamondPath.lineTo(x + half, y)
                diamondPath.lineTo(x, y + half)
                diamondPath.lineTo(x - half, y)
                diamondPath.close()
                canvas.drawPath(diamondPath, diamondPaint)
                x += step
            }
            y += step
        }
    }
}

private class CasinoHeroRenderer(context: Context) : ThemeHeroRenderer {
    override val replacesStandardButton: Boolean = true

    private val sim = CasinoSlotSimulation()
    private var state: ConnectVisualState = ConnectVisualState.DISCONNECTED
    private var isPressed: Boolean = false
    private var pressScale: Float = 1f

    private val signIdle = context.getString(R.string.casino_sign_idle)
    private val signSpinning = context.getString(R.string.casino_sign_spinning)
    private val signJackpot = context.getString(R.string.casino_sign_jackpot)
    private val signError = context.getString(R.string.casino_sign_error)

    private val plateIdle = context.getString(R.string.casino_plate_idle)
    private val plateMissPrefix = context.getString(R.string.casino_plate_miss_prefix)
    private val plateActive = context.getString(R.string.casino_plate_active)
    private val plateError = context.getString(R.string.casino_plate_error)

    private val winLetters: List<String> = context.getString(R.string.casino_reel_win_letters)
        .split(",")
        .map { it.trim() }
        .let { if (it.size == 3) it else CasinoSlotSimulation.WIN_SYMBOLS_EN }

    private val bodyRect = RectF()
    private val leverBaseRect = RectF()
    private val signRect = RectF()
    private val plateRect = RectF()
    private val reelRect = RectF()
    private val reelClip = Path()

    private val bodyFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF7F1D1D.toInt()
        style = Paint.Style.FILL
    }
    private val bodyStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val leverBasePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFB45309.toInt()
        style = Paint.Style.FILL
    }
    private val leverRodPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFE5E7EB.toInt()
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val leverKnobPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFDC2626.toInt()
        style = Paint.Style.FILL
    }
    private val knobSpecPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x80FFFFFF.toInt()
        style = Paint.Style.FILL
    }
    private val signFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF1C1302.toInt()
        style = Paint.Style.FILL
    }
    private val signStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val signTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val reelBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFF8FAFC.toInt()
        style = Paint.Style.FILL
    }
    private val reelStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val reelTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val bulbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val plateFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF1B1303.toInt()
        style = Paint.Style.FILL
    }
    private val plateStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFD4AF37.toInt()
        style = Paint.Style.STROKE
    }
    private val plateTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val confettiPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    override fun setState(state: ConnectVisualState) {
        this.state = state
    }

    override fun setButtonLabel(label: String) {
        // Deliberately hidden visually on Casino theme; TalkBack uses ThemeHeroView.contentDescription.
    }

    override fun onPressedChanged(pressed: Boolean) {
        isPressed = pressed
    }

    override fun update(dtSec: Float) {
        sim.update(dtSec, state)
        val targetScale = if (isPressed) 0.96f else 1f
        pressScale += (targetScale - pressScale) * (dtSec * 14f).coerceIn(0f, 1f)
    }

    override fun draw(canvas: Canvas, width: Float, height: Float) {
        val base = min(width, height)
        val bw = base * 0.72f
        val bh = base * 0.50f
        val cx = width / 2f - base * 0.042f
        val cy = height / 2f + base * 0.02f

        canvas.save()
        canvas.translate(cx, cy)
        canvas.scale(pressScale, pressScale)

        // Ambient jackpot / error glow behind cabinet
        if (sim.jackpotGlow > 0.05f || sim.errorGlow > 0.05f) {
            val isJackpot = sim.jackpotGlow >= sim.errorGlow
            val glowAlpha = if (isJackpot) sim.jackpotGlow * 0.34f else sim.errorGlow * 0.30f
            val glowRgb = if (isJackpot) 0xFDE047 else 0xEF4444
            glowPaint.shader = RadialGradient(
                0f, 0f, bw * 0.78f,
                intArrayOf(((glowAlpha * 255f).toInt().coerceIn(0, 255) shl 24) or glowRgb, 0x00000000),
                null,
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(0f, 0f, bw * 0.78f, glowPaint)
        }

        // Lever on the right side
        val lx = bw / 2f + base * 0.012f
        val ly = base * 0.025f
        val leverAngle = -0.55f + (0.72f - (-0.55f)) * sim.leverPull
        leverBaseRect.set(lx - base * 0.008f, ly - base * 0.068f, lx + base * 0.052f, ly + base * 0.068f)
        canvas.drawRoundRect(leverBaseRect, base * 0.022f, base * 0.022f, leverBasePaint)

        val kx = lx + base * 0.026f + sin(leverAngle * 0.45f) * base * 0.055f
        val ky = ly - cos(leverAngle) * base * 0.24f
        leverRodPaint.strokeWidth = base * 0.022f
        canvas.drawLine(lx + base * 0.026f, ly, kx, ky, leverRodPaint)
        val knobR = base * 0.044f
        canvas.drawCircle(kx, ky, knobR, leverKnobPaint)
        canvas.drawCircle(kx - knobR * 0.32f, ky - knobR * 0.32f, knobR * 0.28f, knobSpecPaint)

        // Main slot machine cabinet
        val corner = base * 0.065f
        bodyRect.set(-bw / 2f, -bh / 2f, bw / 2f, bh / 2f)
        canvas.drawRoundRect(bodyRect, corner, corner, bodyFillPaint)
        bodyStrokePaint.strokeWidth = base * 0.014f
        bodyStrokePaint.color = when (state) {
            ConnectVisualState.CONNECTED -> 0xFFFDE047.toInt()
            ConnectVisualState.ERROR -> 0xFFEF4444.toInt()
            else -> 0xFFD4AF37.toInt()
        }
        canvas.drawRoundRect(bodyRect, corner, corner, bodyStrokePaint)

        // 9 safe-frequency (<= 3 Hz) chasing marquee bulbs along top rim of the cabinet
        val bulbCount = 9
        val bulbStartX = -bw / 2f + bw * 0.10f
        val bulbEndX = bw / 2f - bw * 0.10f
        val bulbY = -bh / 2f + base * 0.022f
        val bulbR = base * 0.012f
        for (i in 0 until bulbCount) {
            val frac = i.toFloat() / (bulbCount - 1)
            val bx = bulbStartX + (bulbEndX - bulbStartX) * frac
            val intensity = sim.bulbIntensity(i, state)
            val rgb = when (state) {
                ConnectVisualState.CONNECTED -> if (i % 2 == 0) 0xFEF08A else 0xF59E0B
                ConnectVisualState.ERROR -> 0xEF4444
                else -> 0xF59E0B
            }
            val haloAlpha = (intensity * 110f).toInt().coerceIn(0, 120)
            bulbPaint.color = (haloAlpha shl 24) or rgb
            canvas.drawCircle(bx, bulbY, bulbR * 2.1f, bulbPaint)
            val coreAlpha = (intensity * 255f).toInt().coerceIn(80, 255)
            bulbPaint.color = (coreAlpha shl 24) or rgb
            canvas.drawCircle(bx, bulbY, bulbR, bulbPaint)
        }

        // Top marquee sign
        val sw = bw * 0.72f
        val sh = base * 0.10f
        val sy = -bh / 2f - sh * 0.38f
        signRect.set(-sw / 2f, sy - sh / 2f, sw / 2f, sy + sh / 2f)
        canvas.drawRoundRect(signRect, base * 0.032f, base * 0.032f, signFillPaint)
        signStrokePaint.strokeWidth = base * 0.008f
        signStrokePaint.color = if (state == ConnectVisualState.ERROR) 0xFFEF4444.toInt() else 0xFFFCD34D.toInt()
        canvas.drawRoundRect(signRect, base * 0.032f, base * 0.032f, signStrokePaint)

        val signText = when (state) {
            ConnectVisualState.CONNECTED -> signJackpot
            ConnectVisualState.CONNECTING -> signSpinning
            ConnectVisualState.ERROR -> signError
            ConnectVisualState.DISCONNECTED -> signIdle
        }
        signTextPaint.color = when (state) {
            ConnectVisualState.ERROR -> 0xFFFCA5A5.toInt()
            ConnectVisualState.CONNECTED -> 0xFFFEF08A.toInt()
            else -> 0xFFFCD34D.toInt()
        }
        drawFittedText(canvas, signText, 0f, sy, sw * 0.86f, base * 0.045f, signTextPaint)

        // Three reels
        val gap = bw * 0.04f
        val rw = (bw * 0.82f - gap * 2f) / 3f
        val rh = bh * 0.56f
        val startX = -(rw * 3f + gap * 2f) / 2f
        val reelTop = -rh / 2f + base * 0.015f
        val reelCenterY = reelTop + rh / 2f
        val reelCorner = base * 0.036f
        val symbols = CasinoSlotSimulation.REEL_SYMBOLS

        for (i in 0 until CasinoSlotSimulation.REEL_COUNT) {
            val rx = startX + i * (rw + gap)
            val rcx = rx + rw / 2f
            reelRect.set(rx, reelTop, rx + rw, reelTop + rh)

            canvas.save()
            reelClip.reset()
            reelClip.addRoundRect(reelRect, reelCorner, reelCorner, Path.Direction.CW)
            canvas.clipPath(reelClip)
            canvas.drawRect(reelRect, reelBgPaint)

            when (state) {
                ConnectVisualState.CONNECTING -> {
                    val off = sim.reelOffsets[i]
                    val bi = floor(off).toInt()
                    val fr = off - bi
                    reelTextPaint.color = 0xFF1E293B.toInt()
                    reelTextPaint.textSize = base * 0.068f
                    for (j in -1..1) {
                        val symIdx = (bi + j + i * 3 + symbols.size * 10) % symbols.size
                        val y = reelCenterY + (j - fr) * (rh * 0.48f)
                        drawFittedText(canvas, symbols[symIdx], rcx, y, rw * 0.84f, base * 0.068f, reelTextPaint)
                    }
                }

                ConnectVisualState.CONNECTED -> {
                    if (!sim.isReelLocked(i)) {
                        val symIdx = (floor(sim.reelOffsets[i]).toInt() + symbols.size * 10) % symbols.size
                        reelTextPaint.color = 0xFF1E293B.toInt()
                        drawFittedText(canvas, symbols[symIdx], rcx, reelCenterY, rw * 0.84f, base * 0.068f, reelTextPaint)
                    } else {
                        val bounceY = -sin(sim.reelStopBounce[i] * PI.toFloat()) * base * 0.032f
                        reelTextPaint.color = 0xFFB91C1C.toInt()
                        drawFittedText(canvas, winLetters[i], rcx, reelCenterY + bounceY, rw * 0.80f, base * 0.125f, reelTextPaint)
                    }
                }

                ConnectVisualState.ERROR -> {
                    val bounceY = -sin(sim.reelStopBounce[i] * PI.toFloat()) * base * 0.022f
                    reelTextPaint.color = 0xFF991B1B.toInt()
                    drawFittedText(
                        canvas,
                        CasinoSlotSimulation.ERROR_SYMBOLS[i],
                        rcx,
                        reelCenterY + bounceY,
                        rw * 0.84f,
                        base * 0.072f,
                        reelTextPaint
                    )
                }

                ConnectVisualState.DISCONNECTED -> {
                    reelTextPaint.color = 0xFF334155.toInt()
                    drawFittedText(
                        canvas,
                        CasinoSlotSimulation.IDLE_SYMBOLS[i],
                        rcx,
                        reelCenterY,
                        rw * 0.80f,
                        base * 0.095f,
                        reelTextPaint
                    )
                }
            }
            canvas.restore()

            reelStrokePaint.strokeWidth = base * 0.008f
            reelStrokePaint.color = when {
                state == ConnectVisualState.CONNECTED && sim.isReelLocked(i) -> 0xFFFDE047.toInt()
                state == ConnectVisualState.ERROR -> 0xFFEF4444.toInt()
                else -> 0xFFD4AF37.toInt()
            }
            canvas.drawRoundRect(reelRect, reelCorner, reelCorner, reelStrokePaint)
        }

        // Bottom status plate
        val pw = bw * 0.78f
        val ph = base * 0.088f
        val py = bh / 2f + ph * 0.10f
        plateRect.set(-pw / 2f, py - ph / 2f, pw / 2f, py + ph / 2f)
        canvas.drawRoundRect(plateRect, base * 0.026f, base * 0.026f, plateFillPaint)
        plateStrokePaint.strokeWidth = base * 0.006f
        plateStrokePaint.color = if (state == ConnectVisualState.ERROR) 0xFFEF4444.toInt() else 0xFFD4AF37.toInt()
        canvas.drawRoundRect(plateRect, base * 0.026f, base * 0.026f, plateStrokePaint)

        val plateText = when (state) {
            ConnectVisualState.CONNECTED -> plateActive
            ConnectVisualState.CONNECTING -> "$plateMissPrefix ${sim.currentMissLabel()}"
            ConnectVisualState.ERROR -> plateError
            ConnectVisualState.DISCONNECTED -> plateIdle
        }
        plateTextPaint.color = when (state) {
            ConnectVisualState.CONNECTED -> 0xFF4ADE80.toInt()
            ConnectVisualState.CONNECTING -> 0xFFFCA5A5.toInt()
            ConnectVisualState.ERROR -> 0xFFFCA5A5.toInt()
            ConnectVisualState.DISCONNECTED -> 0xFFFDE68A.toInt()
        }
        drawFittedText(canvas, plateText, 0f, py, pw * 0.90f, base * 0.038f, plateTextPaint)

        // Jackpot confetti burst
        for (p in sim.confetti) {
            val alpha = ((p.life / p.maxLife).coerceIn(0f, 1f) * 255f).toInt()
            val rgb = if (p.isGold) 0xFDE047 else 0xFFFFFF
            confettiPaint.color = (alpha shl 24) or rgb
            canvas.drawCircle(p.xNorm * base, p.yNorm * base, p.sizeFrac * base, confettiPaint)
        }

        canvas.restore()
    }

    private fun drawFittedText(
        canvas: Canvas,
        text: String,
        cx: Float,
        cy: Float,
        maxWidth: Float,
        preferredSize: Float,
        paint: Paint
    ) {
        var size = preferredSize
        paint.textSize = size
        val measured = paint.measureText(text)
        if (measured > maxWidth && measured > 0f) {
            size *= (maxWidth / measured)
            paint.textSize = size
        }
        val baseline = cy - (paint.descent() + paint.ascent()) / 2f
        canvas.drawText(text, cx, baseline, paint)
    }
}
