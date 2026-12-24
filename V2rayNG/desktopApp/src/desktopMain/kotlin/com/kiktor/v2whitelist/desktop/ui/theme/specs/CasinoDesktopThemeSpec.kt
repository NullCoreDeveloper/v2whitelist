package com.kiktor.v2whitelist.desktop.ui.theme.specs

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.shape.RoundedCornerShape
import com.kiktor.v2whitelist.core.model.theme.AppVisualTheme
import com.kiktor.v2whitelist.core.model.theme.CasinoSlotSimulation
import com.kiktor.v2whitelist.core.model.theme.ConnectVisualState
import com.kiktor.v2whitelist.desktop.ui.i18n.AppStrings
import com.kiktor.v2whitelist.desktop.ui.i18n.LocalAppStrings
import com.kiktor.v2whitelist.desktop.ui.theme.DesktopThemeSpec
import kotlinx.coroutines.isActive
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.sin

/**
 * Casino ("One-Armed Bandit") visual theme for Desktop (Jetpack Compose):
 * emerald felt backdrop with subtle gold diamond lattice, procedural 3-reel slot
 * machine with spring-back lever, marquee bulbs (<= 3 Hz), comedic miss labels,
 * localized V-P-N / В-П-Н jackpot, and confetti burst.
 * Deliberately hides the standard Start/Cancel/Stop text (preserved via semantics).
 */
object CasinoDesktopThemeSpec : DesktopThemeSpec {
    override val theme: AppVisualTheme = AppVisualTheme.CASINO
    override fun title(strings: AppStrings): String = strings.visualThemeCasino
    override val usesCustomBackdrop: Boolean = true
    override val usesCustomHero: Boolean = true

    override val colorScheme: ColorScheme = darkColorScheme(
        primary = Color(0xFFE6C35C),
        onPrimary = Color(0xFF1A1302),
        secondary = Color(0xFF34D399),
        onSecondary = Color(0xFF05261A),
        tertiary = Color(0xFFFDE047),
        background = Color(0xFF062118),
        onBackground = Color(0xFFFAF3DD),
        surface = Color(0xFF0A2B20),
        onSurface = Color(0xFFFAF3DD),
        surfaceVariant = Color(0xFF123C2D),
        onSurfaceVariant = Color(0xFFC9DFC9),
        outline = Color(0xFF6B7A50),
        error = Color(0xFFB91C1C),
        onError = Color.White
    )

    @Composable
    override fun Backdrop(state: ConnectVisualState, modifier: Modifier) {
        Canvas(modifier = modifier) {
            val w = size.width
            val h = size.height
            drawRect(
                brush = Brush.radialGradient(
                    colors = listOf(Color(0xFF13543E), Color(0xFF093024), Color(0xFF051A13)),
                    center = Offset(w * 0.5f, h * 0.42f),
                    radius = maxOf(w, h) * 0.72f
                )
            )

            val step = 42f
            val half = 14f
            val lineColor = Color(0x14D4AF37)
            val path = Path()
            var y = -step
            while (y < h + step) {
                var x = -step
                while (x < w + step) {
                    path.reset()
                    path.moveTo(x, y - half)
                    path.lineTo(x + half, y)
                    path.lineTo(x, y + half)
                    path.lineTo(x - half, y)
                    path.close()
                    drawPath(path, color = lineColor, style = Stroke(width = 1f))
                    x += step
                }
                y += step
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
        val sim = remember { CasinoSlotSimulation() }
        val interactionSource = remember { MutableInteractionSource() }
        val isPressed by interactionSource.collectIsPressedAsState()
        val pressScale = remember { floatArrayOf(1f) }
        var frameTick by remember { mutableLongStateOf(0L) }

        val winLetters = remember(strings.casinoReelWinLetters) {
            strings.casinoReelWinLetters
                .split(",")
                .map { it.trim() }
                .let { if (it.size == 3) it else CasinoSlotSimulation.WIN_SYMBOLS_EN }
        }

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

        val signText = when (state) {
            ConnectVisualState.CONNECTED -> strings.casinoSignJackpot
            ConnectVisualState.CONNECTING -> strings.casinoSignSpinning
            ConnectVisualState.ERROR -> strings.casinoSignError
            ConnectVisualState.DISCONNECTED -> strings.casinoSignIdle
        }
        val signTextColor = when (state) {
            ConnectVisualState.ERROR -> Color(0xFFFCA5A5)
            ConnectVisualState.CONNECTED -> Color(0xFFFEF08A)
            else -> Color(0xFFFCD34D)
        }
        val plateTextColor = when (state) {
            ConnectVisualState.CONNECTED -> Color(0xFF4ADE80)
            ConnectVisualState.CONNECTING,
            ConnectVisualState.ERROR -> Color(0xFFFCA5A5)
            ConnectVisualState.DISCONNECTED -> Color(0xFFFDE68A)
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
            // Read frameTick so Compose updates reel/miss labels smoothly
            @Suppress("UNUSED_VARIABLE")
            val activeTick = frameTick
            val plateText = when (state) {
                ConnectVisualState.CONNECTED -> strings.casinoPlateActive
                ConnectVisualState.CONNECTING -> "${strings.casinoPlateMissPrefix} ${sim.currentMissLabel()}"
                ConnectVisualState.ERROR -> strings.casinoPlateError
                ConnectVisualState.DISCONNECTED -> strings.casinoPlateIdle
            }

            val containerBase = if (maxWidth < maxHeight) maxWidth else maxHeight
            val bw = containerBase * 0.72f
            val bh = containerBase * 0.50f
            val offsetX = -containerBase * 0.042f
            val offsetY = containerBase * 0.02f

            val sw = bw * 0.72f
            val sh = containerBase * 0.10f
            val signOffsetY = offsetY - bh / 2f - sh * 0.38f

            val gap = bw * 0.04f
            val rw = (bw * 0.82f - gap * 2f) / 3f
            val rh = bh * 0.56f
            val reelTopOffsetY = offsetY + containerBase * 0.015f

            val pw = bw * 0.78f
            val ph = containerBase * 0.088f
            val plateOffsetY = offsetY + bh / 2f + ph * 0.10f

            Canvas(modifier = Modifier.fillMaxSize()) {
                @Suppress("UNUSED_VARIABLE")
                val tick = frameTick
                val base = min(size.width, size.height)
                val cabW = base * 0.72f
                val cabH = base * 0.50f
                val cx = size.width / 2f - base * 0.042f
                val cy = size.height / 2f + base * 0.02f

                translate(left = cx, top = cy) {
                    // Ambient jackpot / error glow
                    if (sim.jackpotGlow > 0.05f || sim.errorGlow > 0.05f) {
                        val isJackpot = sim.jackpotGlow >= sim.errorGlow
                        val glowColor = if (isJackpot) {
                            Color(0xFFFDE047).copy(alpha = (sim.jackpotGlow * 0.34f).coerceIn(0f, 0.38f))
                        } else {
                            Color(0xFFEF4444).copy(alpha = (sim.errorGlow * 0.30f).coerceIn(0f, 0.35f))
                        }
                        drawCircle(
                            brush = Brush.radialGradient(
                                colors = listOf(glowColor, Color.Transparent),
                                center = Offset.Zero,
                                radius = cabW * 0.78f
                            ),
                            radius = cabW * 0.78f,
                            center = Offset.Zero
                        )
                    }

                    // Lever on the right side
                    val lx = cabW / 2f + base * 0.012f
                    val ly = base * 0.025f
                    val leverAngle = -0.55f + (0.72f - (-0.55f)) * sim.leverPull
                    drawRoundRect(
                        color = Color(0xFFB45309),
                        topLeft = Offset(lx - base * 0.008f, ly - base * 0.068f),
                        size = Size(base * 0.060f, base * 0.136f),
                        cornerRadius = CornerRadius(base * 0.022f)
                    )
                    val kx = lx + base * 0.026f + sin(leverAngle * 0.45f) * base * 0.055f
                    val ky = ly - cos(leverAngle) * base * 0.24f
                    drawLine(
                        color = Color(0xFFE5E7EB),
                        start = Offset(lx + base * 0.026f, ly),
                        end = Offset(kx, ky),
                        strokeWidth = base * 0.022f,
                        cap = StrokeCap.Round
                    )
                    val knobR = base * 0.044f
                    drawCircle(color = Color(0xFFDC2626), radius = knobR, center = Offset(kx, ky))
                    drawCircle(
                        color = Color.White.copy(alpha = 0.5f),
                        radius = knobR * 0.28f,
                        center = Offset(kx - knobR * 0.32f, ky - knobR * 0.32f)
                    )

                    // Slot machine cabinet
                    val cabCorner = CornerRadius(base * 0.065f)
                    val cabStroke = when (stateRef) {
                        ConnectVisualState.CONNECTED -> Color(0xFFFDE047)
                        ConnectVisualState.ERROR -> Color(0xFFEF4444)
                        else -> Color(0xFFD4AF37)
                    }
                    drawRoundRect(
                        color = Color(0xFF7F1D1D),
                        topLeft = Offset(-cabW / 2f, -cabH / 2f),
                        size = Size(cabW, cabH),
                        cornerRadius = cabCorner
                    )
                    drawRoundRect(
                        color = cabStroke,
                        topLeft = Offset(-cabW / 2f, -cabH / 2f),
                        size = Size(cabW, cabH),
                        cornerRadius = cabCorner,
                        style = Stroke(width = base * 0.014f)
                    )

                    // 9 safe-frequency (<= 3 Hz) chasing marquee bulbs along top rim
                    val bulbCount = 9
                    val startX = -cabW / 2f + cabW * 0.10f
                    val endX = cabW / 2f - cabW * 0.10f
                    val bulbY = -cabH / 2f + base * 0.022f
                    val bulbR = base * 0.012f
                    for (i in 0 until bulbCount) {
                        val frac = i.toFloat() / (bulbCount - 1)
                        val bx = startX + (endX - startX) * frac
                        val intensity = sim.bulbIntensity(i, stateRef)
                        val col = when (stateRef) {
                            ConnectVisualState.CONNECTED -> if (i % 2 == 0) Color(0xFFFEF08A) else Color(0xFFF59E0B)
                            ConnectVisualState.ERROR -> Color(0xFFEF4444)
                            else -> Color(0xFFF59E0B)
                        }
                        drawCircle(
                            color = col.copy(alpha = (intensity * 0.44f).coerceIn(0f, 0.5f)),
                            radius = bulbR * 2.1f,
                            center = Offset(bx, bulbY)
                        )
                        drawCircle(
                            color = col.copy(alpha = intensity.coerceIn(0.32f, 1f)),
                            radius = bulbR,
                            center = Offset(bx, bulbY)
                        )
                    }

                    // Top marquee sign frame
                    val sW = cabW * 0.72f
                    val sH = base * 0.10f
                    val sY = -cabH / 2f - sH * 0.38f
                    drawRoundRect(
                        color = Color(0xFF1C1302),
                        topLeft = Offset(-sW / 2f, sY - sH / 2f),
                        size = Size(sW, sH),
                        cornerRadius = CornerRadius(base * 0.032f)
                    )
                    drawRoundRect(
                        color = if (stateRef == ConnectVisualState.ERROR) Color(0xFFEF4444) else Color(0xFFFCD34D),
                        topLeft = Offset(-sW / 2f, sY - sH / 2f),
                        size = Size(sW, sH),
                        cornerRadius = CornerRadius(base * 0.032f),
                        style = Stroke(width = base * 0.008f)
                    )

                    // Three reel boxes
                    val rGap = cabW * 0.04f
                    val rW = (cabW * 0.82f - rGap * 2f) / 3f
                    val rH = cabH * 0.56f
                    val rStartX = -(rW * 3f + rGap * 2f) / 2f
                    val rTop = -rH / 2f + base * 0.015f
                    val rCorner = CornerRadius(base * 0.036f)
                    for (i in 0 until CasinoSlotSimulation.REEL_COUNT) {
                        val rx = rStartX + i * (rW + rGap)
                        drawRoundRect(
                            color = Color(0xFFF8FAFC),
                            topLeft = Offset(rx, rTop),
                            size = Size(rW, rH),
                            cornerRadius = rCorner
                        )
                        val rStroke = when {
                            stateRef == ConnectVisualState.CONNECTED && sim.isReelLocked(i) -> Color(0xFFFDE047)
                            stateRef == ConnectVisualState.ERROR -> Color(0xFFEF4444)
                            else -> Color(0xFFD4AF37)
                        }
                        drawRoundRect(
                            color = rStroke,
                            topLeft = Offset(rx, rTop),
                            size = Size(rW, rH),
                            cornerRadius = rCorner,
                            style = Stroke(width = base * 0.008f)
                        )
                    }

                    // Bottom status plate frame
                    val pW = cabW * 0.78f
                    val pH = base * 0.088f
                    val pY = cabH / 2f + pH * 0.10f
                    drawRoundRect(
                        color = Color(0xFF1B1303),
                        topLeft = Offset(-pW / 2f, pY - pH / 2f),
                        size = Size(pW, pH),
                        cornerRadius = CornerRadius(base * 0.026f)
                    )
                    drawRoundRect(
                        color = if (stateRef == ConnectVisualState.ERROR) Color(0xFFEF4444) else Color(0xFFD4AF37),
                        topLeft = Offset(-pW / 2f, pY - pH / 2f),
                        size = Size(pW, pH),
                        cornerRadius = CornerRadius(base * 0.026f),
                        style = Stroke(width = base * 0.006f)
                    )

                    // Confetti burst
                    for (p in sim.confetti) {
                        val alpha = (p.life / p.maxLife).coerceIn(0f, 1f)
                        val col = if (p.isGold) Color(0xFFFDE047) else Color.White
                        drawCircle(
                            color = col.copy(alpha = alpha),
                            radius = p.sizeFrac * base,
                            center = Offset(p.xNorm * base, p.yNorm * base)
                        )
                    }
                }
            }

            // Top marquee sign label
            Text(
                text = signText,
                color = signTextColor,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .width(sw * 0.88f)
                    .offset(x = offsetX, y = signOffsetY)
            )

            // Three reel text labels rendered via Compose for crisp Cyrillic/symbols
            val symbols = CasinoSlotSimulation.REEL_SYMBOLS
            for (i in 0 until CasinoSlotSimulation.REEL_COUNT) {
                val reelOffsetX = offsetX + (rw + gap) * (i - 1)
                val isLockedWin = state == ConnectVisualState.CONNECTED && sim.isReelLocked(i)
                val bounceFrac = if (isLockedWin || state == ConnectVisualState.ERROR) {
                    -sin(sim.reelStopBounce[i] * PI.toFloat()) * (if (isLockedWin) 0.032f else 0.022f)
                } else {
                    0f
                }
                val reelText = when (state) {
                    ConnectVisualState.CONNECTING -> {
                        val idx = (floor(sim.reelOffsets[i]).toInt() + i * 3 + symbols.size * 10) % symbols.size
                        symbols[idx]
                    }
                    ConnectVisualState.CONNECTED -> {
                        if (!sim.isReelLocked(i)) {
                            val idx = (floor(sim.reelOffsets[i]).toInt() + symbols.size * 10) % symbols.size
                            symbols[idx]
                        } else {
                            winLetters[i]
                        }
                    }
                    ConnectVisualState.ERROR -> CasinoSlotSimulation.ERROR_SYMBOLS[i]
                    ConnectVisualState.DISCONNECTED -> CasinoSlotSimulation.IDLE_SYMBOLS[i]
                }
                val reelColor = when {
                    isLockedWin -> Color(0xFFB91C1C)
                    state == ConnectVisualState.ERROR -> Color(0xFF991B1B)
                    state == ConnectVisualState.DISCONNECTED -> Color(0xFF334155)
                    else -> Color(0xFF1E293B)
                }
                val reelFontSize = when {
                    isLockedWin -> 28.sp
                    state == ConnectVisualState.DISCONNECTED -> 22.sp
                    else -> 15.sp
                }

                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .width(rw)
                        .height(rh)
                        .offset(x = reelOffsetX, y = reelTopOffsetY + containerBase * bounceFrac)
                        .clip(RoundedCornerShape(8))
                ) {
                    Text(
                        text = reelText,
                        color = reelColor,
                        fontSize = reelFontSize,
                        fontWeight = FontWeight.Black,
                        textAlign = TextAlign.Center,
                        maxLines = 1
                    )
                }
            }

            // Bottom status plate label
            Text(
                text = plateText,
                color = plateTextColor,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .width(pw * 0.90f)
                    .offset(x = offsetX, y = plateOffsetY)
            )
        }
    }
}
