package com.kiktor.v2whitelist.desktop.ui.theme.specs

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kiktor.v2whitelist.core.model.theme.AppVisualTheme
import com.kiktor.v2whitelist.core.model.theme.BubbleBgField
import com.kiktor.v2whitelist.core.model.theme.BubbleHeroSimulation
import com.kiktor.v2whitelist.core.model.theme.ConnectVisualState
import com.kiktor.v2whitelist.desktop.ui.i18n.AppStrings
import com.kiktor.v2whitelist.desktop.ui.theme.DesktopThemeSpec
import kotlinx.coroutines.isActive
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Bubble Glass visual theme for Desktop (Jetpack Compose):
 * deep azure-lavender backdrop with rising transparent bubbles,
 * lightweight translucent glassmorphism surfaces (no heavy blur),
 * and an iridescent wobbling soap-bubble hero button displaying the standard label.
 */
object BubbleDesktopThemeSpec : DesktopThemeSpec {
    override val theme: AppVisualTheme = AppVisualTheme.BUBBLE
    override fun title(strings: AppStrings): String = strings.visualThemeBubble
    override val usesCustomBackdrop: Boolean = true
    override val usesCustomHero: Boolean = true
    override val statusCardAlpha: Float = 0.62f

    override val colorScheme: ColorScheme = darkColorScheme(
        primary = Color(0xFF60C7E8),
        onPrimary = Color(0xFF051622),
        secondary = Color(0xFFB886F5),
        onSecondary = Color(0xFF1A092E),
        tertiary = Color(0xFF72EFDD),
        background = Color(0xFF0B1C2E),
        onBackground = Color(0xFFEEF7FF),
        surface = Color(0xFF10263D),
        onSurface = Color(0xFFEEF7FF),
        surfaceVariant = Color(0xFF193552),
        onSurfaceVariant = Color(0xFFB4CCE3),
        outline = Color(0xFF456A8F),
        error = Color(0xFFC2294B),
        onError = Color.White
    )

    @Composable
    override fun Backdrop(state: ConnectVisualState, modifier: Modifier) {
        val stateRef by rememberUpdatedState(state)
        val field = remember { BubbleBgField() }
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
                    field.update(dtSec, stateRef)
                    frameTick = frameNanos
                }
            }
        }

        Canvas(modifier = modifier) {
            @Suppress("UNUSED_VARIABLE")
            val tick = frameTick
            val w = size.width
            val h = size.height

            drawRect(Color(0xFF0B1C2E))

            val ox = sin(field.time * 0.45f) * 44f
            val oy = cos(field.time * 0.35f) * 36f
            drawRect(
                brush = Brush.radialGradient(
                    colors = listOf(Color(0x3648CAE4), Color.Transparent),
                    center = Offset(w * 0.25f + ox, h * 0.25f + oy),
                    radius = maxOf(w, h) * 0.55f
                )
            )
            drawRect(
                brush = Brush.radialGradient(
                    colors = listOf(Color(0x2BC77DFF), Color.Transparent),
                    center = Offset(w * 0.78f - ox * 0.6f, h * 0.74f - oy * 0.6f),
                    radius = maxOf(w, h) * 0.50f
                )
            )

            val minDim = min(w, h)
            for (b in field.bubbles) {
                val bx = field.displayX(b) * w
                val by = b.y * h
                val r = b.radiusFrac * minDim
                drawCircle(
                    color = Color(0xFFE0FBFC).copy(alpha = b.alpha),
                    radius = r,
                    center = Offset(bx, by),
                    style = Stroke(width = 1.2f)
                )
                drawCircle(
                    color = Color.White.copy(alpha = (b.alpha * 0.65f).coerceIn(0f, 0.75f)),
                    radius = r * 0.18f,
                    center = Offset(bx - r * 0.32f, by - r * 0.32f)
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
        val stateRef by rememberUpdatedState(state)
        val sim = remember { BubbleHeroSimulation() }
        val interactionSource = remember { MutableInteractionSource() }
        val isPressed by interactionSource.collectIsPressedAsState()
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
                    sim.update(dtSec, stateRef, isPressed)
                    frameTick = frameNanos
                }
            }
        }

        Box(
            modifier = modifier
                .pointerHoverIcon(if (enabled) PointerIcon.Hand else PointerIcon.Default)
                .clickable(
                    enabled = enabled,
                    interactionSource = interactionSource,
                    indication = null,
                    onClick = onClick
                ),
            contentAlignment = Alignment.Center
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                @Suppress("UNUSED_VARIABLE")
                val tick = frameTick
                val base = min(size.width, size.height)
                val cx = size.width / 2f
                val cy = size.height / 2f
                val baseR = base * 0.34f

                // Mini rising bubbles spawned during CONNECTING
                for (mb in sim.miniBubbles) {
                    val alpha = (mb.life / mb.maxLife).coerceIn(0f, 1f) * 0.72f
                    drawCircle(
                        color = Color(0xFFE0FBFC).copy(alpha = alpha),
                        radius = mb.radiusFrac * base,
                        center = Offset(cx + mb.xNorm * base, cy + mb.yNorm * base),
                        style = Stroke(width = base * 0.005f)
                    )
                }

                val floatY = sim.floatOffsetFrac() * base
                translate(left = cx, top = cy + floatY) {
                    val path = Path()
                    val steps = 72
                    for (i in 0..steps) {
                        val theta = (i.toFloat() / steps) * (2f * PI.toFloat())
                        val r = sim.wobbleRadius(theta, baseR)
                        val px = cos(theta) * r
                        val py = sin(theta) * r
                        if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
                    }
                    path.close()

                    val outerTint = when (stateRef) {
                        ConnectVisualState.CONNECTED -> Color(0x5E72EFDD)
                        ConnectVisualState.ERROR -> Color(0x5CE05372)
                        else -> Color(0x4EC77DFF)
                    }
                    drawPath(
                        path = path,
                        brush = Brush.radialGradient(
                            colors = listOf(Color(0x42FFFFFF), Color(0x1690E0EF), outerTint),
                            center = Offset(-baseR * 0.30f, -baseR * 0.34f),
                            radius = baseR * 1.18f
                        )
                    )

                    val cosA = cos(sim.shimmerAngleRad) * baseR
                    val sinA = sin(sim.shimmerAngleRad) * baseR
                    val rimColors = if (stateRef == ConnectVisualState.ERROR) {
                        listOf(Color(0xEBFF9EB3), Color(0xD8FFFFFF), Color(0xEBC2294B))
                    } else {
                        listOf(Color(0xEB72EFDD), Color(0xD8FFFFFF), Color(0xEBC77DFF))
                    }
                    drawPath(
                        path = path,
                        brush = Brush.linearGradient(
                            colors = rimColors,
                            start = Offset(cosA, sinA),
                            end = Offset(-cosA, -sinA)
                        ),
                        style = Stroke(width = base * 0.012f)
                    )

                    val glareR = baseR * 0.78f
                    drawArc(
                        color = Color(0xD2FFFFFF),
                        startAngle = 202f,
                        sweepAngle = 54f,
                        useCenter = false,
                        topLeft = Offset(-glareR, -glareR),
                        size = Size(glareR * 2f, glareR * 2f),
                        style = Stroke(width = base * 0.020f, cap = StrokeCap.Round)
                    )
                }
            }

            if (label.isNotEmpty()) {
                Text(
                    text = label,
                    color = Color.White,
                    style = TextStyle(
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                        shadow = Shadow(
                            color = Color(0x9904101D),
                            offset = Offset(0f, 2f),
                            blurRadius = 8f
                        )
                    ),
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 32.dp)
                )
            }
        }
    }
}
