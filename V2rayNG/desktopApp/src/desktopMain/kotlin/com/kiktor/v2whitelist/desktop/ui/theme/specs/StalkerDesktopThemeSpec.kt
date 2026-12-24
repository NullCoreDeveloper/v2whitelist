package com.kiktor.v2whitelist.desktop.ui.theme.specs

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import com.kiktor.v2whitelist.core.model.theme.AppVisualTheme
import com.kiktor.v2whitelist.core.model.theme.ConnectVisualState
import com.kiktor.v2whitelist.core.model.theme.StalkerDetectorSimulation
import com.kiktor.v2whitelist.desktop.ui.i18n.AppStrings
import com.kiktor.v2whitelist.desktop.ui.i18n.LocalAppStrings
import com.kiktor.v2whitelist.desktop.ui.theme.DesktopThemeSpec
import kotlinx.coroutines.isActive
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Zone / PDA (Stalker-inspired) visual theme for Desktop (Jetpack Compose):
 * dark olive topographic PDA backdrop, monospace typography, procedural "Veles"-style
 * detector with LEDs, radar sweep, anomaly blips, artifact lock-on diamond, and
 * localized status plate (deliberately hides the standard Start/Cancel/Stop label).
 */
object StalkerDesktopThemeSpec : DesktopThemeSpec {
    override val theme: AppVisualTheme = AppVisualTheme.STALKER
    override fun title(strings: AppStrings): String = strings.visualThemeStalker
    override val fontFamily: FontFamily = FontFamily.Monospace
    override val usesCustomBackdrop: Boolean = true
    override val usesCustomHero: Boolean = true

    override val colorScheme: ColorScheme = darkColorScheme(
        primary = Color(0xFF9BB848),
        onPrimary = Color(0xFF101609),
        secondary = Color(0xFFD9A008),
        onSecondary = Color(0xFF171002),
        tertiary = Color(0xFF4ADE80),
        background = Color(0xFF141914),
        onBackground = Color(0xFFE5ECD6),
        surface = Color(0xFF1A2018),
        onSurface = Color(0xFFE5ECD6),
        surfaceVariant = Color(0xFF242C21),
        onSurfaceVariant = Color(0xFFB6C2A3),
        outline = Color(0xFF5C694C),
        error = Color(0xFFC83228),
        onError = Color.White
    )

    @Composable
    override fun Backdrop(state: ConnectVisualState, modifier: Modifier) {
        val stateRef by rememberUpdatedState(state)
        val sim = remember { StalkerDetectorSimulation(blipCount = 0) }
        var frameTick by remember { mutableLongStateOf(0L) }

        LaunchedEffect(Unit) {
            var lastNanos = 0L
            while (isActive) {
                withFrameNanos { frameNanos ->
                    val dtSec = if (lastNanos == 0L) {
                        0f
                    } else {
                        ((frameNanos - lastNanos) / 1_000_000_000f).coerceIn(0f, 0.05f)
                    }
                    lastNanos = frameNanos
                    sim.update(dtSec, stateRef)
                    frameTick = frameNanos
                }
            }
        }

        Canvas(modifier = modifier) {
            @Suppress("UNUSED_VARIABLE")
            val tick = frameTick
            val w = size.width
            val h = size.height

            drawRect(Color(0xFF141914))

            val step = 32f
            val gridColor = Color(0x10A3C644)
            var x = 0f
            while (x <= w) {
                drawLine(gridColor, Offset(x, 0f), Offset(x, h), strokeWidth = 1f)
                x += step
            }
            var y = 0f
            while (y <= h) {
                drawLine(gridColor, Offset(0f, y), Offset(w, y), strokeWidth = 1f)
                y += step
            }

            // Subtle topographic isolines
            val contourColor = Color(0x0DA3C644)
            rotate(degrees = 22f, pivot = Offset(w * 0.25f, h * 0.65f)) {
                drawOval(
                    color = contourColor,
                    topLeft = Offset(w * 0.25f - 140f, h * 0.65f - 78f),
                    size = Size(280f, 156f),
                    style = Stroke(width = 1.2f)
                )
                drawOval(
                    color = contourColor,
                    topLeft = Offset(w * 0.25f - 108f, h * 0.65f - 58f),
                    size = Size(216f, 116f),
                    style = Stroke(width = 1.2f)
                )
            }
            rotate(degrees = -19f, pivot = Offset(w * 0.78f, h * 0.30f)) {
                drawOval(
                    color = contourColor,
                    topLeft = Offset(w * 0.78f - 120f, h * 0.30f - 66f),
                    size = Size(240f, 132f),
                    style = Stroke(width = 1.2f)
                )
            }

            if (stateRef == ConnectVisualState.CONNECTING) {
                val sy = sim.scanLineProgress(3.8f) * h
                drawRect(
                    color = Color(0x18D9A008),
                    topLeft = Offset(0f, sy),
                    size = Size(w, 2.5f)
                )
            }
        }
    }

    @Composable
    override fun HeroButton(
        state: ConnectVisualState,
        label: String,
        enabled: Boolean,
        onClick: () -> Unit,
        modifier: Modifier
    ) {
        val strings = LocalAppStrings.current
        val stateRef by rememberUpdatedState(state)
        val sim = remember { StalkerDetectorSimulation() }
        val interactionSource = remember { MutableInteractionSource() }
        val isPressed by interactionSource.collectIsPressedAsState()
        val pressScale = remember { floatArrayOf(1f) }
        var frameTick by remember { mutableLongStateOf(0L) }

        LaunchedEffect(Unit) {
            var lastNanos = 0L
            while (isActive) {
                withFrameNanos { frameNanos ->
                    val dtSec = if (lastNanos == 0L) {
                        0f
                    } else {
                        ((frameNanos - lastNanos) / 1_000_000_000f).coerceIn(0f, 0.05f)
                    }
                    lastNanos = frameNanos
                    sim.update(dtSec, stateRef)
                    val target = if (isPressed) 0.96f else 1f
                    pressScale[0] += (target - pressScale[0]) * (dtSec * 14f).coerceIn(0f, 1f)
                    frameTick = frameNanos
                }
            }
        }

        val plateText = when (state) {
            ConnectVisualState.CONNECTED -> strings.stalkerDetectorLocked
            ConnectVisualState.CONNECTING -> strings.stalkerDetectorScanning
            ConnectVisualState.ERROR -> strings.stalkerDetectorError
            ConnectVisualState.DISCONNECTED -> strings.stalkerDetectorReady
        }
        val plateTextColor = when (state) {
            ConnectVisualState.CONNECTED -> Color(0xFFE4F9B3)
            ConnectVisualState.CONNECTING -> Color(0xFFFDE047)
            ConnectVisualState.ERROR -> Color(0xFFFECACA)
            ConnectVisualState.DISCONNECTED -> Color(0xFFE5ECD6)
        }

        BoxWithConstraints(
            modifier = modifier
                .pointerHoverIcon(if (enabled) PointerIcon.Hand else PointerIcon.Default)
                .semantics {
                    // Keep the standard Start/Cancel/Stop text accessible to screen readers
                    // even though it is deliberately hidden visually in this theme.
                    contentDescription = label
                }
                .clickable(
                    enabled = enabled,
                    interactionSource = interactionSource,
                    indication = null,
                    onClick = onClick
                )
                .graphicsLayer {
                    @Suppress("UNUSED_VARIABLE")
                    val tick = frameTick
                    scaleX = pressScale[0]
                    scaleY = pressScale[0]
                },
            contentAlignment = Alignment.Center
        ) {
            val containerBase = if (maxWidth < maxHeight) maxWidth else maxHeight
            val bodyW = containerBase * 0.68f
            val bodyH = containerBase * 0.80f
            val plateW = bodyW * 0.78f
            val plateCenterOffsetY = bodyH * 0.34f

            Canvas(modifier = Modifier.fillMaxSize()) {
                @Suppress("UNUSED_VARIABLE")
                val tick = frameTick
                val base = min(size.width, size.height)
                val bw = base * 0.68f
                val bh = base * 0.80f
                val corner = base * 0.10f
                val cx = size.width / 2f
                val cy = size.height / 2f

                translate(left = cx, top = cy) {
                    // Side grips
                    val gripW = base * 0.032f
                    val gripH = bh * 0.44f
                    drawRoundRect(
                        color = Color(0xFF1D221A),
                        topLeft = Offset(-bw / 2f - gripW * 0.72f, -gripH / 2f),
                        size = Size(gripW, gripH),
                        cornerRadius = CornerRadius(gripW * 0.45f)
                    )
                    drawRoundRect(
                        color = Color(0xFF1D221A),
                        topLeft = Offset(bw / 2f - gripW * 0.28f, -gripH / 2f),
                        size = Size(gripW, gripH),
                        cornerRadius = CornerRadius(gripW * 0.45f)
                    )

                    // Main detector casing
                    drawRoundRect(
                        brush = Brush.linearGradient(
                            colors = listOf(Color(0xFF394034), Color(0xFF262C22), Color(0xFF191D16)),
                            start = Offset(-bw / 2f, -bh / 2f),
                            end = Offset(bw / 2f, bh / 2f)
                        ),
                        topLeft = Offset(-bw / 2f, -bh / 2f),
                        size = Size(bw, bh),
                        cornerRadius = CornerRadius(corner)
                    )
                    drawRoundRect(
                        color = Color(0xFF5C664C),
                        topLeft = Offset(-bw / 2f, -bh / 2f),
                        size = Size(bw, bh),
                        cornerRadius = CornerRadius(corner),
                        style = Stroke(width = base * 0.010f)
                    )

                    // Top two LEDs
                    val ledY = -bh / 2f + bh * 0.10f
                    val ledSpacing = bw * 0.16f
                    val ledOuterR = base * 0.028f
                    val ledInnerR = base * 0.018f

                    val powerColor = when (stateRef) {
                        ConnectVisualState.CONNECTED -> Color(0xFFA3C644)
                        ConnectVisualState.ERROR -> Color(0xFFC83228)
                        else -> Color(0xFF4B5540)
                    }
                    val powerGlow = when (stateRef) {
                        ConnectVisualState.CONNECTED -> 0.9f
                        ConnectVisualState.ERROR -> 0.6f
                        else -> 0.12f
                    }
                    drawCircle(Color(0xFF10130E), radius = ledOuterR, center = Offset(-ledSpacing, ledY))
                    if (powerGlow > 0.05f) {
                        drawCircle(
                            color = powerColor.copy(alpha = (powerGlow * 0.45f).coerceIn(0f, 0.55f)),
                            radius = ledOuterR * 1.65f,
                            center = Offset(-ledSpacing, ledY)
                        )
                    }
                    drawCircle(powerColor, radius = ledInnerR, center = Offset(-ledSpacing, ledY))

                    val signalColor = when (stateRef) {
                        ConnectVisualState.CONNECTING -> Color(0xFFEAB308)
                        ConnectVisualState.CONNECTED -> Color(0xFF4ADE80)
                        ConnectVisualState.ERROR -> Color(0xFFEF4444)
                        ConnectVisualState.DISCONNECTED -> Color(0xFF3E4538)
                    }
                    val signalGlow = when (stateRef) {
                        ConnectVisualState.CONNECTING -> sim.ledBlink
                        ConnectVisualState.CONNECTED -> 0.95f
                        ConnectVisualState.ERROR -> sim.ledBlink
                        ConnectVisualState.DISCONNECTED -> 0f
                    }
                    drawCircle(Color(0xFF10130E), radius = ledOuterR, center = Offset(ledSpacing, ledY))
                    if (signalGlow > 0.05f) {
                        drawCircle(
                            color = signalColor.copy(alpha = (signalGlow * 0.45f).coerceIn(0f, 0.55f)),
                            radius = ledOuterR * 1.65f,
                            center = Offset(ledSpacing, ledY)
                        )
                    }
                    drawCircle(signalColor, radius = ledInnerR, center = Offset(ledSpacing, ledY))

                    // Radar screen
                    val sr = bw * 0.37f
                    val sy = -bh * 0.05f
                    drawCircle(Color(0xFF09140B), radius = sr, center = Offset(0f, sy))
                    drawCircle(
                        color = Color(0xFF6A7C51),
                        radius = sr,
                        center = Offset(0f, sy),
                        style = Stroke(width = base * 0.012f)
                    )

                    val clip = Path().apply {
                        addOval(
                            androidx.compose.ui.geometry.Rect(
                                left = -sr + base * 0.008f,
                                top = sy - sr + base * 0.008f,
                                right = sr - base * 0.008f,
                                bottom = sy + sr - base * 0.008f
                            )
                        )
                    }
                    clipPath(clip) {
                        val gridCol = Color(0x33A3C644)
                        val gridW = base * 0.004f
                        drawCircle(gridCol, radius = sr * 0.34f, center = Offset(0f, sy), style = Stroke(gridW))
                        drawCircle(gridCol, radius = sr * 0.67f, center = Offset(0f, sy), style = Stroke(gridW))
                        drawLine(gridCol, Offset(-sr, sy), Offset(sr, sy), strokeWidth = gridW)
                        drawLine(gridCol, Offset(0f, sy - sr), Offset(0f, sy + sr), strokeWidth = gridW)

                        if (stateRef != ConnectVisualState.DISCONNECTED) {
                            val sweepColor = when (stateRef) {
                                ConnectVisualState.CONNECTING -> Color(0x5CEAB308)
                                ConnectVisualState.ERROR -> Color(0x5CEF4444)
                                else -> Color(0x4CA3C644)
                            }
                            val lineColor = when (stateRef) {
                                ConnectVisualState.CONNECTING -> Color(0xFFEAB308)
                                ConnectVisualState.ERROR -> Color(0xFFEF4444)
                                else -> Color(0xFFA3C644)
                            }
                            val deg = Math.toDegrees(sim.radarAngleRad.toDouble()).toFloat()
                            rotate(degrees = deg, pivot = Offset(0f, sy)) {
                                drawArc(
                                    brush = Brush.linearGradient(
                                        colors = listOf(sweepColor, Color.Transparent),
                                        start = Offset(0f, sy),
                                        end = Offset(sr, sy)
                                    ),
                                    startAngle = -30f,
                                    sweepAngle = 30f,
                                    useCenter = true,
                                    topLeft = Offset(-sr, sy - sr),
                                    size = Size(sr * 2f, sr * 2f)
                                )
                                drawLine(
                                    color = lineColor,
                                    start = Offset(0f, sy),
                                    end = Offset(sr, sy),
                                    strokeWidth = base * 0.007f,
                                    cap = StrokeCap.Round
                                )
                            }
                        }

                        if (sim.scan > 0.05f) {
                            for (blip in sim.blips) {
                                val intensity = sim.blipIntensity(blip)
                                if (intensity <= 0f) continue
                                val angle = blip.angleRad + sim.time * 0.25f
                                val bx = cos(angle) * sr * blip.distanceFrac
                                val by = sy + sin(angle) * sr * blip.distanceFrac
                                drawCircle(
                                    color = Color(0xFFEAB308).copy(alpha = intensity),
                                    radius = base * 0.015f,
                                    center = Offset(bx, by)
                                )
                            }
                        }

                        if (sim.errorGlow > 0.05f) {
                            val alpha = (sim.errorGlow * (0.4f + 0.6f * sim.ledBlink)).coerceIn(0f, 1f)
                            val r = sr * 0.24f
                            val errCol = Color(0xFFEF4444).copy(alpha = alpha)
                            drawLine(errCol, Offset(-r, sy - r), Offset(r, sy + r), strokeWidth = base * 0.014f, cap = StrokeCap.Round)
                            drawLine(errCol, Offset(r, sy - r), Offset(-r, sy + r), strokeWidth = base * 0.014f, cap = StrokeCap.Round)
                        }

                        if (sim.lock > 0.05f) {
                            val ps = sim.artifactPulseScale() * sim.lock
                            val dw = sr * 0.17f
                            val dh = sr * 0.23f
                            scale(scale = ps, pivot = Offset(0f, sy)) {
                                drawCircle(
                                    color = Color(0xFFA3C644).copy(alpha = (sim.lock * 0.35f).coerceIn(0f, 0.45f)),
                                    radius = dh * 1.45f,
                                    center = Offset(0f, sy)
                                )
                                val diamond = Path().apply {
                                    moveTo(0f, sy - dh)
                                    lineTo(dw, sy)
                                    lineTo(0f, sy + dh)
                                    lineTo(-dw, sy)
                                    close()
                                }
                                drawPath(diamond, color = Color(0xFFD9F99D))
                                drawPath(diamond, color = Color(0xFF65A30D), style = Stroke(width = base * 0.006f))
                            }
                        }
                    }

                    // Bottom detector status plate
                    val pW = bw * 0.78f
                    val pH = bh * 0.145f
                    val pY = bh * 0.34f
                    val plateFill = when (stateRef) {
                        ConnectVisualState.CONNECTED -> Color(0xFF3F5228)
                        ConnectVisualState.ERROR -> Color(0xFF421916)
                        else -> Color(0xFF2B3126)
                    }
                    val plateStroke = when (stateRef) {
                        ConnectVisualState.CONNECTED -> Color(0xFFA3C644)
                        ConnectVisualState.CONNECTING -> Color(0xFFEAB308)
                        ConnectVisualState.ERROR -> Color(0xFFEF4444)
                        ConnectVisualState.DISCONNECTED -> Color(0xFF5C664C)
                    }
                    drawRoundRect(
                        color = plateFill,
                        topLeft = Offset(-pW / 2f, pY - pH / 2f),
                        size = Size(pW, pH),
                        cornerRadius = CornerRadius(base * 0.032f)
                    )
                    drawRoundRect(
                        color = plateStroke,
                        topLeft = Offset(-pW / 2f, pY - pH / 2f),
                        size = Size(pW, pH),
                        cornerRadius = CornerRadius(base * 0.032f),
                        style = Stroke(width = base * 0.007f)
                    )
                }
            }

            // Localized detector plate text rendered via Compose Text for crisp Cyrillic/CJK/RTL
            Text(
                text = plateText,
                color = plateTextColor,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .width(plateW * 0.92f)
                    .offset(y = plateCenterOffsetY)
            )
        }
    }
}
