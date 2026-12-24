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
import com.kiktor.v2whitelist.core.model.theme.BonfireEmberField
import com.kiktor.v2whitelist.core.model.theme.BonfireSceneSimulation
import com.kiktor.v2whitelist.core.model.theme.ConnectVisualState
import com.kiktor.v2whitelist.databinding.ActivityMainBinding
import com.kiktor.v2whitelist.ui.theme.AppThemeSpec
import com.kiktor.v2whitelist.ui.theme.ThemeBackdropRenderer
import com.kiktor.v2whitelist.ui.theme.ThemeHeroRenderer
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Bonfire (Souls-inspired) theme:
 * deep obsidian-ash background with drifting embers, coiled sword in ash,
 * smoothly interpolating multi-layer flame, and localized "TUNNEL LIT" banner.
 */
object SoulsThemeSpec : AppThemeSpec {
    override val theme: AppVisualTheme = AppVisualTheme.SOULS
    override val titleRes: Int = R.string.visual_theme_souls
    override val themeOverlayRes: Int = R.style.ThemeOverlay_App_Souls
    override val prefersDarkSystemBars: Boolean = true
    override val usesCustomHero: Boolean = true

    override fun createBackdropRenderer(context: Context): ThemeBackdropRenderer =
        SoulsBackdropRenderer(context)

    override fun createHeroRenderer(context: Context): ThemeHeroRenderer =
        SoulsHeroRenderer(context)

    override fun applyMainScreenStyle(
        context: Context,
        binding: ActivityMainBinding,
        state: ConnectVisualState
    ) {
        val density = context.resources.displayMetrics.density
        val oneDp = (1f * density).toInt().coerceAtLeast(1)

        binding.statusCard.setCardBackgroundColor(0xE01C1815.toInt())
        binding.statusCard.strokeWidth = oneDp
        binding.statusCard.strokeColor = when (state) {
            ConnectVisualState.CONNECTED -> 0x99E5C178.toInt()
            ConnectVisualState.CONNECTING -> 0x80EA580C.toInt()
            ConnectVisualState.ERROR -> 0x99B91C1C.toInt()
            ConnectVisualState.DISCONNECTED -> 0x59D4A359
        }

        binding.btnOpenServerList.backgroundTintList = ColorStateList.valueOf(0xFF27211C.toInt())
        binding.btnOpenServerList.iconTint = ColorStateList.valueOf(0xFFF0E6D2.toInt())
        binding.btnOpenServerList.strokeWidth = oneDp
        binding.btnOpenServerList.strokeColor = ColorStateList.valueOf(0x59D4A359)

        binding.btnSwitchServer.backgroundTintList = ColorStateList.valueOf(0xFF332B24.toInt())
        binding.btnSwitchServer.setTextColor(0xFFF0E6D2.toInt())
        binding.btnSwitchServer.iconTint = ColorStateList.valueOf(0xFFE5C178.toInt())
        binding.btnSwitchServer.strokeWidth = oneDp
        binding.btnSwitchServer.strokeColor = ColorStateList.valueOf(0x73D4A359)
    }
}

private class SoulsBackdropRenderer(context: Context) : ThemeBackdropRenderer {
    private val density = context.resources.displayMetrics.density
    private val field = BonfireEmberField()
    private var state: ConnectVisualState = ConnectVisualState.DISCONNECTED
    private var warmIntensity: Float = 0.08f
    private var cachedWidth: Float = -1f
    private var cachedHeight: Float = -1f

    private val bgPaint = Paint().apply {
        color = 0xFF0E0D0C.toInt()
        style = Paint.Style.FILL
    }
    private val glowPaint = Paint().apply {
        style = Paint.Style.FILL
    }
    private val emberPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    override fun setState(state: ConnectVisualState) {
        this.state = state
    }

    override fun update(dtSec: Float) {
        field.update(dtSec, state)
        val targetWarm = when (state) {
            ConnectVisualState.CONNECTED -> 0.24f
            ConnectVisualState.CONNECTING -> 0.18f
            ConnectVisualState.ERROR -> 0.10f
            ConnectVisualState.DISCONNECTED -> 0.04f
        }
        warmIntensity += (targetWarm - warmIntensity) * (dtSec * 2f).coerceIn(0f, 1f)
    }

    override fun draw(canvas: Canvas, width: Float, height: Float) {
        canvas.drawRect(0f, 0f, width, height, bgPaint)

        if (cachedWidth != width || cachedHeight != height) {
            cachedWidth = width
            cachedHeight = height
            glowPaint.shader = LinearGradient(
                0f, height * 0.25f, 0f, height,
                intArrayOf(0x00EA580C, 0x33EA580C, 0x557C2D12),
                null,
                Shader.TileMode.CLAMP
            )
        }
        glowPaint.alpha = (warmIntensity * 255f).toInt().coerceIn(0, 255)
        canvas.drawRect(0f, 0f, width, height, glowPaint)

        val isCold = state == ConnectVisualState.DISCONNECTED
        for (e in field.embers) {
            val alpha = field.emberAlpha(e)
            if (alpha <= 0.01f) continue
            val color = when {
                isCold -> (0x00B4AA9B) or ((alpha * 0.28f * 255f).toInt().coerceIn(0, 255) shl 24)
                state == ConnectVisualState.ERROR -> (0x00DC2626) or ((alpha * 0.45f * 255f).toInt().coerceIn(0, 255) shl 24)
                e.isGold -> (0x00FEF08A) or ((alpha * 0.72f * 255f).toInt().coerceIn(0, 255) shl 24)
                else -> (0x00EA580C) or ((alpha * 0.58f * 255f).toInt().coerceIn(0, 255) shl 24)
            }
            emberPaint.color = color
            canvas.drawCircle(e.x * width, e.y * height, e.radius * density, emberPaint)
        }
    }
}

private class SoulsHeroRenderer(context: Context) : ThemeHeroRenderer {
    override val replacesStandardButton: Boolean = true

    private val density = context.resources.displayMetrics.density
    private val bannerText = context.getString(R.string.souls_banner_lit)
    private val sim = BonfireSceneSimulation()
    private var state: ConnectVisualState = ConnectVisualState.DISCONNECTED
    private var label: String = ""
    private var isPressed: Boolean = false
    private var pressBounce: Float = 0f

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val flamePath = Path()
    private val ovalRect = RectF()
    private val bannerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.SERIF
        textAlign = Paint.Align.CENTER
    }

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
        val targetPress = if (isPressed) 1f else 0f
        pressBounce += (targetPress - pressBounce) * (dtSec * 14f).coerceIn(0f, 1f)
    }

    override fun draw(canvas: Canvas, width: Float, height: Float) {
        val unit = min(width, height) / 240f
        val cx = width * 0.5f
        val baseY = height * 0.69f
        val scale = 1f - pressBounce * 0.035f
        val flame = sim.flame
        val t = sim.time

        canvas.save()
        canvas.translate(cx, baseY)
        canvas.scale(scale, scale)

        // Warm radial bonfire halo
        val haloR = (60f + flame * 98f + sin(t * 5f) * 5f) * unit
        val haloAlphaCenter = ((0.08f + flame * 0.34f) * 255f).toInt().coerceIn(0, 255)
        val haloAlphaMid = ((0.03f + flame * 0.14f) * 255f).toInt().coerceIn(0, 255)
        val haloRgb = if (state == ConnectVisualState.ERROR) 0x00B91C1C else 0x00FB923C
        val haloMidRgb = if (state == ConnectVisualState.ERROR) 0x007F1D1D else 0x00EA580C
        fillPaint.shader = RadialGradient(
            0f, -34f * unit, haloR,
            intArrayOf(
                haloRgb or (haloAlphaCenter shl 24),
                haloMidRgb or (haloAlphaMid shl 24),
                0x00000000
            ),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(0f, -34f * unit, haloR, fillPaint)
        fillPaint.shader = null

        // Ash mound base
        fillPaint.color = 0xFF292524.toInt()
        ovalRect.set(-60f * unit, -9f * unit, 60f * unit, 21f * unit)
        canvas.drawOval(ovalRect, fillPaint)
        fillPaint.color = 0xFF3F3A36.toInt()
        ovalRect.set(-44f * unit, -8f * unit, 44f * unit, 12f * unit)
        canvas.drawOval(ovalRect, fillPaint)

        // Glowing coals in the ash bed
        val coalAlpha = ((0.35f + sim.emberIntensity * 0.65f) * 255f).toInt().coerceIn(0, 255)
        val coalRgb = if (state == ConnectVisualState.ERROR) 0x00DC2626 else 0x00EA580C
        fillPaint.color = coalRgb or (coalAlpha shl 24)
        for (i in -3..3) {
            canvas.drawCircle(
                i * 10f * unit,
                (4f + sin(i * 2f) * 3f) * unit,
                (2.4f + flame * 2.2f) * unit,
                fillPaint
            )
        }

        // Layered flame tongues
        val fH = (20f + flame * 84f) * unit
        val fW = (13f + flame * 30f) * unit
        val sway = sin(t * 6.5f) * (3.5f + flame * 7.5f) * unit
        val sway2 = cos(t * 9.2f) * (2.5f + flame * 5.5f) * unit

        val outerRgb = if (state == ConnectVisualState.ERROR) 0x00B91C1C else 0x00EA580C
        drawFlameLayer(
            canvas, fW, fH, sway, 2f * unit,
            outerRgb or (((0.38f + flame * 0.54f) * 255f).toInt().coerceIn(0, 255) shl 24)
        )
        drawFlameLayer(
            canvas, fW * 0.65f, fH * 0.78f, sway2 * 0.8f, 2f * unit,
            0x00F59E0B or (((0.34f + flame * 0.58f) * 255f).toInt().coerceIn(0, 255) shl 24)
        )
        drawFlameLayer(
            canvas, fW * 0.34f, fH * 0.48f, sway * 0.4f, 2f * unit,
            0x00FEF08A or (((0.30f + flame * 0.66f) * 255f).toInt().coerceIn(0, 255) shl 24)
        )

        // Coiled sword planted in the ash
        canvas.save()
        canvas.rotate(8f)
        strokePaint.color = 0xFFA8A29E.toInt()
        strokePaint.strokeWidth = 3.8f * unit
        canvas.drawLine(0f, 4f * unit, 0f, -100f * unit, strokePaint)

        // Blade coils
        strokePaint.color = 0xFF57534E.toInt()
        strokePaint.strokeWidth = 1.6f * unit
        var coilY = -18f
        while (coilY >= -74f) {
            canvas.drawLine(-4f * unit, coilY * unit, 4f * unit, (coilY - 6f) * unit, strokePaint)
            coilY -= 14f
        }

        // Crossguard
        strokePaint.color = 0xFFC89B54.toInt()
        strokePaint.strokeWidth = 3.8f * unit
        flamePath.reset()
        flamePath.moveTo(-16f * unit, -82f * unit)
        flamePath.quadTo(0f, -76f * unit, 16f * unit, -82f * unit)
        canvas.drawPath(flamePath, strokePaint)

        // Pommel
        fillPaint.color = 0xFFC89B54.toInt()
        canvas.drawCircle(0f, -102f * unit, 4.4f * unit, fillPaint)
        canvas.restore()

        // Localized "TUNNEL LIT" banner above the sword when connected
        val bannerAlpha = sim.bannerAlpha
        if (bannerAlpha > 0.03f && bannerText.isNotEmpty()) {
            val barHalfW = 112f * unit
            val barY = -132f * unit
            val barH = 30f * unit
            val bgAlpha = (bannerAlpha * 0.72f * 255f).toInt().coerceIn(0, 255)
            fillPaint.shader = LinearGradient(
                -barHalfW, barY, barHalfW, barY,
                intArrayOf(0x00000000, bgAlpha shl 24, 0x00000000),
                null,
                Shader.TileMode.CLAMP
            )
            canvas.drawRect(-barHalfW, barY - barH * 0.5f, barHalfW, barY + barH * 0.5f, fillPaint)
            fillPaint.shader = null

            val lineAlpha = (bannerAlpha * 0.55f * 255f).toInt().coerceIn(0, 255)
            strokePaint.strokeWidth = 1f * unit
            strokePaint.color = 0x00EAB308 or (lineAlpha shl 24)
            canvas.drawLine(-barHalfW * 0.7f, barY - barH * 0.5f, barHalfW * 0.7f, barY - barH * 0.5f, strokePaint)
            canvas.drawLine(-barHalfW * 0.7f, barY + barH * 0.5f, barHalfW * 0.7f, barY + barH * 0.5f, strokePaint)

            bannerPaint.textSize = (13f * unit).coerceAtLeast(11.5f * density)
            bannerPaint.color = 0x00EAB308 or ((bannerAlpha * 255f).toInt().coerceIn(0, 255) shl 24)
            val fm = bannerPaint.fontMetrics
            canvas.drawText(bannerText, 0f, barY - (fm.ascent + fm.descent) * 0.5f, bannerPaint)
        }

        // Standard button label below the ash mound (never overlaps flame/sword)
        if (label.isNotEmpty()) {
            labelPaint.color = when (state) {
                ConnectVisualState.CONNECTED -> 0xFFFDE68A.toInt()
                ConnectVisualState.ERROR -> 0xFFFCA5A5.toInt()
                else -> 0xFFF0E6D2.toInt()
            }
            labelPaint.textSize = (12.5f * unit).coerceAtLeast(12f * density)
            canvas.drawText(label, 0f, 44f * unit, labelPaint)
        }

        canvas.restore()
    }

    private fun drawFlameLayer(
        canvas: Canvas,
        halfW: Float,
        height: Float,
        swayX: Float,
        baseY: Float,
        color: Int
    ) {
        flamePath.reset()
        flamePath.moveTo(-halfW, baseY)
        flamePath.quadTo(-halfW * 0.9f, -height * 0.55f, swayX, -height)
        flamePath.quadTo(halfW * 0.9f, -height * 0.55f, halfW, baseY)
        flamePath.close()
        fillPaint.color = color
        canvas.drawPath(flamePath, fillPaint)
    }
}
