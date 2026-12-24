package com.kiktor.v2whitelist.ui.theme.specs

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.Typeface
import com.kiktor.v2whitelist.R
import com.kiktor.v2whitelist.core.model.theme.AppVisualTheme
import com.kiktor.v2whitelist.core.model.theme.ConnectVisualState
import com.kiktor.v2whitelist.databinding.ActivityMainBinding
import com.kiktor.v2whitelist.ui.theme.AppThemeSpec
import com.kiktor.v2whitelist.ui.theme.ThemeBackdropRenderer
import com.kiktor.v2whitelist.ui.theme.ThemeHeroRenderer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

/**
 * New Year winter theme (idea by Anton):
 * deep winter sky with aurora, gentle top garland, falling snow,
 * and a round connect button wearing a Santa hat with a spring-physics pom-pom.
 */
object NewYearThemeSpec : AppThemeSpec {
    override val theme: AppVisualTheme = AppVisualTheme.NEW_YEAR
    override val titleRes: Int = R.string.visual_theme_new_year
    override val themeOverlayRes: Int = R.style.ThemeOverlay_App_NewYear
    override val prefersDarkSystemBars: Boolean = true
    override val usesCustomHero: Boolean = true

    override fun createBackdropRenderer(context: Context): ThemeBackdropRenderer =
        NewYearBackdropRenderer(context)

    override fun createHeroRenderer(context: Context): ThemeHeroRenderer =
        NewYearHeroRenderer(context)

    override fun applyMainScreenStyle(
        context: Context,
        binding: ActivityMainBinding,
        state: ConnectVisualState
    ) {
        val density = context.resources.displayMetrics.density
        val oneDp = (1f * density).toInt().coerceAtLeast(1)

        binding.statusCard.setCardBackgroundColor(0xBF10263D.toInt())
        binding.statusCard.strokeWidth = oneDp
        binding.statusCard.strokeColor = 0x47FFD54F

        binding.btnOpenServerList.backgroundTintList = ColorStateList.valueOf(0x28FFFFFF)
        binding.btnOpenServerList.iconTint = ColorStateList.valueOf(0xFFF8FAFC.toInt())
        binding.btnOpenServerList.strokeWidth = oneDp
        binding.btnOpenServerList.strokeColor = ColorStateList.valueOf(0x4DFFFFFF)

        binding.btnSwitchServer.backgroundTintList = ColorStateList.valueOf(0x5C2E7D32)
        binding.btnSwitchServer.setTextColor(0xFFE8F5E9.toInt())
        binding.btnSwitchServer.iconTint = ColorStateList.valueOf(0xFFE8F5E9.toInt())
        binding.btnSwitchServer.strokeWidth = oneDp
        binding.btnSwitchServer.strokeColor = ColorStateList.valueOf(0x7366BB6A)
    }
}

private class NewYearBackdropRenderer(context: Context) : ThemeBackdropRenderer {
    private val density = context.resources.displayMetrics.density
    private val rng = Random(2026)

    private var state: ConnectVisualState = ConnectVisualState.DISCONNECTED
    private var time: Float = 0f
    private var cachedWidth: Int = 0
    private var cachedHeight: Int = 0

    private val skyPaint = Paint(Paint.DITHER_FLAG)
    private val auroraPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val snowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }
    private val wirePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x5594A3B8
        style = Paint.Style.STROKE
        strokeWidth = 1.4f * density
    }
    private val bulbGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val bulbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val garlandPath = Path()

    private class Snowflake(
        var x: Float,
        var y: Float,
        val radiusPx: Float,
        val speed: Float,
        val drift: Float,
        val phase: Float,
        val alpha: Int
    )

    private val snowflakes = Array(55) {
        Snowflake(
            x = rng.nextFloat(),
            y = rng.nextFloat(),
            radiusPx = (1.1f + rng.nextFloat() * 2.2f) * density,
            speed = 0.045f + rng.nextFloat() * 0.085f,
            drift = (rng.nextFloat() - 0.5f) * 0.03f,
            phase = rng.nextFloat() * (2f * PI.toFloat()),
            alpha = 95 + rng.nextInt(145)
        )
    }

    private val bulbColors = intArrayOf(
        0xFFEF5350.toInt(),
        0xFFFFD54F.toInt(),
        0xFF4ADE80.toInt(),
        0xFF38BDF8.toInt()
    )

    override fun onSizeChanged(width: Int, height: Int) {
        cachedWidth = width
        cachedHeight = height
        rebuildSkyShader()
        rebuildAuroraShader()
    }

    override fun setState(state: ConnectVisualState) {
        if (this.state == state) return
        this.state = state
        rebuildAuroraShader()
    }

    override fun update(dtSec: Float) {
        time += dtSec
        val speedMul = when (state) {
            ConnectVisualState.CONNECTING -> 2.4f
            ConnectVisualState.CONNECTED -> 0.9f
            ConnectVisualState.ERROR -> 1.3f
            ConnectVisualState.DISCONNECTED -> 1.0f
        }
        val wind = if (state == ConnectVisualState.CONNECTING) 0.16f else 0.02f

        for (s in snowflakes) {
            s.y += s.speed * speedMul * dtSec
            s.x += (wind + sin(time * 1.4f + s.phase) * 0.025f + s.drift) * dtSec
            if (s.y > 1.04f) {
                s.y = -0.04f
                s.x = rng.nextFloat()
            }
            if (s.x > 1.05f) {
                s.x = -0.05f
            } else if (s.x < -0.05f) {
                s.x = 1.05f
            }
        }
    }

    override fun draw(canvas: Canvas, width: Float, height: Float) {
        canvas.drawRect(0f, 0f, width, height, skyPaint)
        canvas.drawRect(0f, 0f, width, height, auroraPaint)
        drawTopGarland(canvas, width)

        for (s in snowflakes) {
            snowPaint.alpha = s.alpha
            canvas.drawCircle(s.x * width, s.y * height, s.radiusPx, snowPaint)
        }
    }

    private fun drawTopGarland(canvas: Canvas, width: Float) {
        val startY = 8f * density
        val sagY = 26f * density
        garlandPath.reset()
        garlandPath.moveTo(0f, startY)
        garlandPath.quadTo(width * 0.5f, sagY, width, startY)
        canvas.drawPath(garlandPath, wirePaint)

        val bulbCount = 10
        val bulbRadius = 3.0f * density
        val glowRadius = 9.0f * density
        for (i in 0 until bulbCount) {
            val t = (i + 0.5f) / bulbCount
            val bx = t * width
            val inv = 1f - t
            val by = inv * inv * startY + 2f * inv * t * sagY + t * t * startY + 2.5f * density

            val baseColor = bulbColors[i % bulbColors.size]
            val pulse = 0.55f + 0.45f * sin(time * 3.0f + i * 0.9f)
            val glowAlpha = (42 + (pulse * 55f).toInt()).coerceIn(0, 255)
            val coreAlpha = (155 + (pulse * 100f).toInt()).coerceIn(0, 255)

            bulbGlowPaint.color = (baseColor and 0x00FFFFFF) or (glowAlpha shl 24)
            canvas.drawCircle(bx, by, glowRadius, bulbGlowPaint)

            bulbPaint.color = (baseColor and 0x00FFFFFF) or (coreAlpha shl 24)
            canvas.drawCircle(bx, by, bulbRadius, bulbPaint)
        }
    }

    private fun rebuildSkyShader() {
        if (cachedWidth <= 0 || cachedHeight <= 0) return
        val h = cachedHeight.toFloat()
        skyPaint.shader = LinearGradient(
            0f, 0f, 0f, h,
            intArrayOf(0xFF071324.toInt(), 0xFF0D233D.toInt(), 0xFF112A38.toInt()),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP
        )
    }

    private fun rebuildAuroraShader() {
        if (cachedWidth <= 0 || cachedHeight <= 0) return
        val w = cachedWidth.toFloat()
        val h = cachedHeight.toFloat()
        val auroraColor = when (state) {
            ConnectVisualState.CONNECTED -> 0x2E4ADE80
            ConnectVisualState.ERROR -> 0x26FBBF24
            ConnectVisualState.CONNECTING -> 0x2238BDF8
            ConnectVisualState.DISCONNECTED -> 0x1A38BDF8
        }
        auroraPaint.shader = RadialGradient(
            w * 0.5f, h * 0.22f, w * 0.8f,
            auroraColor, 0x00000000,
            Shader.TileMode.CLAMP
        )
    }
}

private class NewYearHeroRenderer(context: Context) : ThemeHeroRenderer {
    override val replacesStandardButton: Boolean = true

    private val density = context.resources.displayMetrics.density
    private var state: ConnectVisualState = ConnectVisualState.DISCONNECTED
    private var label: String = ""
    private var isPressed: Boolean = false

    private var time: Float = 0f
    private var swirl: Float = 0f
    private var glow: Float = 0f
    private var pressBounce: Float = 0f
    private var pomAng: Float = 0f
    private var pomVel: Float = 0f

    private var radius: Float = 0f
    private var centerX: Float = 0f
    private var centerY: Float = 0f

    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val ripplePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.2f * density
    }
    private val buttonFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val buttonStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3.0f * density
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val hatPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val furPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val hatPath = Path()

    override fun onSizeChanged(width: Int, height: Int) {
        val minDim = min(width, height).toFloat()
        radius = minDim * 0.34f
        centerX = width * 0.5f
        centerY = height * 0.55f
        labelPaint.textSize = (radius * 0.25f).coerceAtLeast(16f * density)
        rebuildButtonShader()
        rebuildHatShader()
    }

    override fun setState(state: ConnectVisualState) {
        if (this.state == state) return
        this.state = state
        rebuildButtonShader()
    }

    override fun setButtonLabel(label: String) {
        this.label = label
    }

    override fun onPressedChanged(pressed: Boolean) {
        if (pressed && !isPressed) {
            pomVel += 3.2f
        }
        isPressed = pressed
    }

    override fun update(dtSec: Float) {
        time += dtSec
        swirl = lerp(swirl, if (state == ConnectVisualState.CONNECTING) 1f else 0f, (dtSec * 4f).coerceIn(0f, 1f))
        glow = lerp(
            glow,
            if (state == ConnectVisualState.CONNECTED || state == ConnectVisualState.ERROR) 1f else 0f,
            (dtSec * 3.5f).coerceIn(0f, 1f)
        )
        pressBounce = lerp(pressBounce, if (isPressed) 1f else 0f, (dtSec * 14f).coerceIn(0f, 1f))

        val targetAng = if (state == ConnectVisualState.CONNECTING) {
            sin(time * 9f) * 0.36f
        } else {
            sin(time * 1.8f) * 0.09f
        }
        pomVel += (targetAng - pomAng) * 28f * dtSec
        pomVel *= 0.18f.pow(dtSec)
        pomAng += pomVel * dtSec
    }

    override fun draw(canvas: Canvas, width: Float, height: Float) {
        if (radius <= 0f) return

        // Soft outer glow
        if (glow > 0.02f || swirl > 0.02f) {
            val glowRadius = radius * (1.55f + sin(time * 3f) * 0.06f)
            val baseColor = when {
                swirl > glow -> 0x00FFD54F
                state == ConnectVisualState.ERROR -> 0x00FBBF24
                else -> 0x004ADE80
            }
            val intensity = maxOf(glow, swirl)
            val alpha = (intensity * 82f).toInt().coerceIn(0, 255)
            glowPaint.shader = RadialGradient(
                centerX, centerY, glowRadius,
                baseColor or (alpha shl 24),
                0x00000000,
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(centerX, centerY, glowRadius, glowPaint)
        }

        // Expanding golden rings during CONNECTING
        if (swirl > 0.02f) {
            for (i in 0 until 3) {
                val p = (time * 0.55f + i / 3f) % 1f
                val alpha = ((1f - p) * 165f * swirl).toInt().coerceIn(0, 255)
                ripplePaint.color = 0x00FFD54F or (alpha shl 24)
                canvas.drawCircle(centerX, centerY, radius + p * radius * 0.45f, ripplePaint)
            }
        }

        val scale = 1f - pressBounce * 0.06f
        canvas.save()
        canvas.translate(centerX, centerY)
        canvas.scale(scale, scale)

        // Button body & rim
        canvas.drawCircle(0f, 0f, radius, buttonFillPaint)
        buttonStrokePaint.color = when (state) {
            ConnectVisualState.CONNECTED -> 0xFFA5D6A7.toInt()
            ConnectVisualState.CONNECTING -> 0xFFFFE082.toInt()
            ConnectVisualState.ERROR -> 0xFFFDE68A.toInt()
            ConnectVisualState.DISCONNECTED -> 0xFF90CDF4.toInt()
        }
        canvas.drawCircle(0f, 0f, radius, buttonStrokePaint)

        // Button label (strictly from standard R.string.*)
        if (label.isNotEmpty()) {
            val fm = labelPaint.fontMetrics
            val textY = radius * 0.07f - (fm.ascent + fm.descent) * 0.5f
            canvas.drawText(label, 0f, textY, labelPaint)
        }

        // Santa hat perched on top of the button
        val unit = radius / 84f
        canvas.save()
        canvas.translate(-8f * unit, -radius + 8f * unit)
        canvas.rotate((-10.3f + pomAng * 7f))

        hatPath.reset()
        hatPath.moveTo(-54f * unit, 4f * unit)
        hatPath.quadTo(-24f * unit, -68f * unit, 22f * unit, -62f * unit)
        hatPath.quadTo(
            56f * unit, -56f * unit,
            (72f + pomAng * 22f) * unit, (-16f + abs(pomAng) * 14f) * unit
        )
        hatPath.quadTo(36f * unit, -34f * unit, 48f * unit, 4f * unit)
        hatPath.close()
        canvas.drawPath(hatPath, hatPaint)

        // Pom-pom
        furPaint.color = 0xFFF8FAFC.toInt()
        canvas.drawCircle(
            (74f + pomAng * 26f) * unit,
            (-12f + abs(pomAng) * 16f) * unit,
            12f * unit,
            furPaint
        )

        // Fluffy brim (7 overlapping circles)
        for (i in 0 until 7) {
            furPaint.color = if (i % 2 == 0) Color.WHITE else 0xFFF1F5F9.toInt()
            canvas.drawCircle(
                (-52f + i * 17.2f) * unit,
                (4f + sin(i.toFloat()) * 1.4f) * unit,
                11.2f * unit,
                furPaint
            )
        }

        canvas.restore()
        canvas.restore()
    }

    private fun rebuildButtonShader() {
        if (radius <= 0f) return
        val colors = when (state) {
            ConnectVisualState.CONNECTED -> intArrayOf(0xFF43A047.toInt(), 0xFF1B5E20.toInt())
            ConnectVisualState.CONNECTING -> intArrayOf(0xFFFFB300.toInt(), 0xFFE65100.toInt())
            ConnectVisualState.ERROR -> intArrayOf(0xFFF59E0B.toInt(), 0xFFB45309.toInt())
            ConnectVisualState.DISCONNECTED -> intArrayOf(0xFF2C5282.toInt(), 0xFF1A365D.toInt())
        }
        buttonFillPaint.shader = RadialGradient(
            -radius * 0.24f, -radius * 0.29f, radius * 1.15f,
            colors[0], colors[1],
            Shader.TileMode.CLAMP
        )
    }

    private fun rebuildHatShader() {
        if (radius <= 0f) return
        val unit = radius / 84f
        hatPaint.shader = LinearGradient(
            -50f * unit, -50f * unit, 50f * unit, 10f * unit,
            intArrayOf(0xFFEF5350.toInt(), 0xFFC62828.toInt(), 0xFF8E0000.toInt()),
            floatArrayOf(0f, 0.65f, 1f),
            Shader.TileMode.CLAMP
        )
    }

    private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t
}
