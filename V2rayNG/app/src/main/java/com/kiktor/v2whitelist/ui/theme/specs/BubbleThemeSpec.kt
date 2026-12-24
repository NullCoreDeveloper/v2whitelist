package com.kiktor.v2whitelist.ui.theme.specs

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import com.kiktor.v2whitelist.R
import com.kiktor.v2whitelist.core.model.theme.AppVisualTheme
import com.kiktor.v2whitelist.core.model.theme.BubbleBgField
import com.kiktor.v2whitelist.core.model.theme.BubbleHeroSimulation
import com.kiktor.v2whitelist.core.model.theme.ConnectVisualState
import com.kiktor.v2whitelist.databinding.ActivityMainBinding
import com.kiktor.v2whitelist.ui.theme.AppThemeSpec
import com.kiktor.v2whitelist.ui.theme.ThemeBackdropRenderer
import com.kiktor.v2whitelist.ui.theme.ThemeHeroRenderer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Bubble Glass visual theme:
 * deep azure-lavender backdrop with rising transparent bubbles,
 * lightweight translucent glassmorphism status card (no heavy RenderEffect blur),
 * and an iridescent wobbling soap-bubble hero button displaying the standard label.
 */
object BubbleThemeSpec : AppThemeSpec {
    override val theme: AppVisualTheme = AppVisualTheme.BUBBLE
    override val titleRes: Int = R.string.visual_theme_bubble
    override val themeOverlayRes: Int = R.style.ThemeOverlay_App_Bubble
    override val prefersDarkSystemBars: Boolean = true
    override val usesCustomHero: Boolean = true

    override fun createBackdropRenderer(context: Context): ThemeBackdropRenderer =
        BubbleBackdropRenderer(context)

    override fun createHeroRenderer(context: Context): ThemeHeroRenderer =
        BubbleHeroRenderer()

    override fun applyMainScreenStyle(
        context: Context,
        binding: ActivityMainBinding,
        state: ConnectVisualState
    ) {
        val density = context.resources.displayMetrics.density
        val oneDp = (1f * density).toInt().coerceAtLeast(1)

        // Lightweight glassmorphism: translucent frosted fill + crisp luminous border
        binding.statusCard.setCardBackgroundColor(0x8A173654.toInt())
        binding.statusCard.strokeWidth = oneDp
        binding.statusCard.strokeColor = when (state) {
            ConnectVisualState.CONNECTED -> 0xB372EFDD.toInt()
            ConnectVisualState.CONNECTING -> 0xB3B886F5.toInt()
            ConnectVisualState.ERROR -> 0xB3E05372.toInt()
            ConnectVisualState.DISCONNECTED -> 0x6690E0EF
        }

        binding.btnOpenServerList.backgroundTintList = ColorStateList.valueOf(0x991C3A5B.toInt())
        binding.btnOpenServerList.iconTint = ColorStateList.valueOf(0xFFEEF7FF.toInt())
        binding.btnOpenServerList.strokeWidth = oneDp
        binding.btnOpenServerList.strokeColor = ColorStateList.valueOf(0x6690E0EF)

        binding.btnSwitchServer.backgroundTintList = ColorStateList.valueOf(0x801C4C66.toInt())
        binding.btnSwitchServer.setTextColor(0xFFE0FBFC.toInt())
        binding.btnSwitchServer.iconTint = ColorStateList.valueOf(0xFF72EFDD.toInt())
        binding.btnSwitchServer.strokeWidth = oneDp
        binding.btnSwitchServer.strokeColor = ColorStateList.valueOf(0x8072EFDD.toInt())
    }
}

private class BubbleBackdropRenderer(context: Context) : ThemeBackdropRenderer {
    private val density = context.resources.displayMetrics.density
    private val field = BubbleBgField()
    private var state: ConnectVisualState = ConnectVisualState.DISCONNECTED

    private val bgPaint = Paint().apply {
        color = 0xFF0B1C2E.toInt()
        style = Paint.Style.FILL
    }
    private val glowPaint = Paint().apply { style = Paint.Style.FILL }
    private val bubbleStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.1f * density
    }
    private val bubbleHighlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    override fun setState(state: ConnectVisualState) {
        this.state = state
    }

    override fun update(dtSec: Float) {
        field.update(dtSec, state)
    }

    override fun draw(canvas: Canvas, width: Float, height: Float) {
        canvas.drawRect(0f, 0f, width, height, bgPaint)

        val ox = sin(field.time * 0.45f) * 38f * density
        val oy = cos(field.time * 0.35f) * 32f * density
        glowPaint.shader = RadialGradient(
            width * 0.25f + ox,
            height * 0.25f + oy,
            width * 0.72f,
            intArrayOf(0x3648CAE4, 0x00000000),
            null,
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, width, height, glowPaint)

        glowPaint.shader = RadialGradient(
            width * 0.78f - ox * 0.6f,
            height * 0.74f - oy * 0.6f,
            width * 0.65f,
            intArrayOf(0x2BC77DFF, 0x00000000),
            null,
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, width, height, glowPaint)

        val minDim = min(width, height)
        for (b in field.bubbles) {
            val bx = field.displayX(b) * width
            val by = b.y * height
            val r = b.radiusFrac * minDim
            val strokeAlpha = (b.alpha * 255f).toInt().coerceIn(0, 255)
            bubbleStrokePaint.color = (strokeAlpha shl 24) or 0xE0FBFC
            canvas.drawCircle(bx, by, r, bubbleStrokePaint)

            val specAlpha = (b.alpha * 165f).toInt().coerceIn(0, 180)
            bubbleHighlightPaint.color = (specAlpha shl 24) or 0xFFFFFF
            canvas.drawCircle(bx - r * 0.32f, by - r * 0.32f, r * 0.18f, bubbleHighlightPaint)
        }
    }
}

private class BubbleHeroRenderer : ThemeHeroRenderer {
    override val replacesStandardButton: Boolean = true

    private val sim = BubbleHeroSimulation()
    private var state: ConnectVisualState = ConnectVisualState.DISCONNECTED
    private var buttonLabel: String = ""
    private var isPressed: Boolean = false

    private val bubblePath = Path()
    private val highlightRect = RectF()

    private val miniPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val glarePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xD2FFFFFF.toInt()
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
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
        sim.update(dtSec, state, isPressed)
    }

    override fun draw(canvas: Canvas, width: Float, height: Float) {
        val base = min(width, height)
        val cx = width / 2f
        val cy = height / 2f
        val baseR = base * 0.34f

        // Mini rising bubbles spawned during CONNECTING
        miniPaint.strokeWidth = base * 0.005f
        for (mb in sim.miniBubbles) {
            val alpha = ((mb.life / mb.maxLife).coerceIn(0f, 1f) * 185f).toInt()
            miniPaint.color = (alpha shl 24) or 0xE0FBFC
            canvas.drawCircle(
                cx + mb.xNorm * base,
                cy + mb.yNorm * base,
                mb.radiusFrac * base,
                miniPaint
            )
        }

        val floatY = sim.floatOffsetFrac() * base
        canvas.save()
        canvas.translate(cx, cy + floatY)

        bubblePath.reset()
        val steps = 72
        for (i in 0..steps) {
            val theta = (i.toFloat() / steps) * (2f * PI.toFloat())
            val r = sim.wobbleRadius(theta, baseR)
            val px = cos(theta) * r
            val py = sin(theta) * r
            if (i == 0) bubblePath.moveTo(px, py) else bubblePath.lineTo(px, py)
        }
        bubblePath.close()

        val outerTint = when (state) {
            ConnectVisualState.CONNECTED -> 0x5E72EFDD
            ConnectVisualState.ERROR -> 0x5CE05372
            else -> 0x4EC77DFF
        }
        fillPaint.shader = RadialGradient(
            -baseR * 0.30f,
            -baseR * 0.34f,
            baseR * 1.18f,
            intArrayOf(0x42FFFFFF, 0x1690E0EF, outerTint),
            floatArrayOf(0f, 0.56f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawPath(bubblePath, fillPaint)

        val cosA = cos(sim.shimmerAngleRad) * baseR
        val sinA = sin(sim.shimmerAngleRad) * baseR
        rimPaint.shader = LinearGradient(
            cosA, sinA, -cosA, -sinA,
            if (state == ConnectVisualState.ERROR) {
                intArrayOf(0xEBFF9EB3.toInt(), 0xD8FFFFFF.toInt(), 0xEBC2294B.toInt())
            } else {
                intArrayOf(0xEB72EFDD.toInt(), 0xD8FFFFFF.toInt(), 0xEBC77DFF.toInt())
            },
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP
        )
        rimPaint.strokeWidth = base * 0.012f
        canvas.drawPath(bubblePath, rimPaint)

        // Curved specular highlight arc
        val glareR = baseR * 0.78f
        highlightRect.set(-glareR, -glareR, glareR, glareR)
        glarePaint.strokeWidth = base * 0.020f
        canvas.drawArc(highlightRect, 202f, 54f, false, glarePaint)

        // Standard button label centered inside the bubble
        if (buttonLabel.isNotEmpty()) {
            var textSize = base * 0.088f
            textPaint.textSize = textSize
            val maxW = baseR * 1.48f
            val measured = textPaint.measureText(buttonLabel)
            if (measured > maxW && measured > 0f) {
                textSize *= (maxW / measured)
                textPaint.textSize = textSize
            }
            textPaint.setShadowLayer(base * 0.025f, 0f, base * 0.006f, 0x8804101D.toInt())
            val baseline = -(textPaint.descent() + textPaint.ascent()) / 2f
            canvas.drawText(buttonLabel, 0f, baseline, textPaint)
            textPaint.clearShadowLayer()
        }

        canvas.restore()
    }
}
