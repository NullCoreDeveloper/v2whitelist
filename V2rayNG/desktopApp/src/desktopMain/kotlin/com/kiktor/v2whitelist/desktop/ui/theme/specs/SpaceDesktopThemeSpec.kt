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
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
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
import com.kiktor.v2whitelist.core.model.theme.ConnectVisualState
import com.kiktor.v2whitelist.core.model.theme.SpaceWarpSimulation
import com.kiktor.v2whitelist.desktop.ui.i18n.AppStrings
import com.kiktor.v2whitelist.desktop.ui.theme.DesktopThemeSpec
import kotlinx.coroutines.isActive
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Space (Warp Jump) visual theme for Desktop (Jetpack Compose):
 * 3D starfield backdrop (drift -> hyperjump streaks -> calm orbit),
 * lightweight translucent glassmorphism status card (`statusCardAlpha = 0.68f`),
 * and a planet hero button with tilted warp ring, orbiting satellite, shield aura,
 * and the standard Start/Cancel/Stop label.
 */
object SpaceDesktopThemeSpec : DesktopThemeSpec {
    override val theme: AppVisualTheme = AppVisualTheme.SPACE
    override fun title(strings: AppStrings): String = strings.visualThemeSpace
    override val usesCustomBackdrop: Boolean = true
    override val usesCustomHero: Boolean = true
    override val statusCardAlpha: Float = 0.68f

    override val colorScheme: ColorScheme = darkColorScheme(
        primary = Color(0xFF67CEF8),
        onPrimary = Color(0xFF041524),
        secondary = Color(0xFFC084FC),
        onSecondary = Color(0xFF1D0B38),
        tertiary = Color(0xFF22D3EE),
        background = Color(0xFF050814),
        onBackground = Color(0xFFEEF5FF),
        surface = Color(0xFF0A1024),
        onSurface = Color(0xFFEEF5FF),
        surfaceVariant = Color(0xFF141F3D),
        onSurfaceVariant = Color(0xFFB4C8E8),
        outline = Color(0xFF415A87),
        error = Color(0xFFB91C45),
        onError = Color.White
    )

    @Composable
    override fun Backdrop(state: ConnectVisualState, modifier: Modifier) {
        val stateRef by rememberUpdatedState(state)
        val sim = remember { SpaceWarpSimulation() }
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

            drawRect(
                brush = Brush.radialGradient(
                    colors = listOf(Color(0xFF0E1730), Color(0xFF050814), Color(0xFF02030A)),
                    center = Offset(w * 0.5f, h * 0.5f),
                    radius = maxOf(w, h) * 0.72f
                )
            )

            val cx = w * 0.5f
            val cy = h * 0.48f
            val scaleX = w * 0.48f
            val scaleY = h * 0.42f

            for (s in sim.stars) {
                val sx = cx + (s.x / s.z) * scaleX
                val sy = cy + (s.y / s.z) * scaleY
                val px = cx + (s.x / s.prevZ) * scaleX
                val py = cy + (s.y / s.prevZ) * scaleY
                val depthAlpha = ((1f - s.z) * 1.4f).coerceIn(0f, 1f)
                val baseColor = when (s.colorKind) {
                    0 -> Color(0xFFE0F2FE)
                    1 -> Color(0xFFC4B5FD)
                    else -> Color.White
                }

                if (sim.warp > 0.08f) {
                    val alpha = (depthAlpha * (0.4f + sim.warp * 0.6f)).coerceIn(0f, 1f)
                    drawLine(
                        color = baseColor.copy(alpha = alpha),
                        start = Offset(px, py),
                        end = Offset(sx, sy),
                        strokeWidth = 1f + (1f - s.z) * 2.1f,
                        cap = StrokeCap.Round
                    )
                } else {
                    val alpha = (depthAlpha * 0.85f).coerceIn(0f, 1f)
                    drawCircle(
                        color = baseColor.copy(alpha = alpha),
                        radius = 0.9f + (1f - s.z) * 1.9f,
                        center = Offset(sx, sy)
                    )
                }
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
        val sim = remember { SpaceWarpSimulation(starCount = 0) }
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
                    val target = if (isPressed) 0.95f else 1f
                    pressScale[0] += (target - pressScale[0]) * (dtSec * 14f).coerceIn(0f, 1f)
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
                val r = base * 0.27f
                val ringRx = base * 0.41f
                val ringRy = base * 0.12f

                translate(left = cx, top = cy) {
                    scale(scale = pressScale[0], pivot = Offset.Zero) {
                        // Shield / nebula halo around planet
                        val shieldR = r + base * 0.13f + sim.shieldPulse() * base * 0.015f
                        val shieldColors = when {
                            sim.errorGlow > 0.35f -> listOf(Color(0x55EF4444), Color(0x26B91C45), Color.Transparent)
                            sim.warp > 0.35f -> listOf(Color(0x59A855F7), Color(0x3338BDF8), Color.Transparent)
                            sim.orbit > 0.35f -> listOf(Color(0x5922D3EE), Color(0x2438BDF8), Color.Transparent)
                            else -> listOf(Color(0x3864748B), Color(0x1838BDF8), Color.Transparent)
                        }
                        drawCircle(
                            brush = Brush.radialGradient(
                                colors = shieldColors,
                                center = Offset.Zero,
                                radius = shieldR + base * 0.07f
                            ),
                            radius = shieldR + base * 0.07f,
                            center = Offset.Zero
                        )

                        val sx = cos(sim.satelliteAngleRad) * ringRx
                        val sy = sin(sim.satelliteAngleRad) * ringRy
                        val satGlow = if (stateRef == ConnectVisualState.ERROR) Color(0x66EF4444) else Color(0x7338BDF8)

                        // Tilted warp ring (back arc) + satellite when behind planet
                        val backRingColor = when {
                            sim.errorGlow > 0.25f -> Color(0xB3EF4444)
                            sim.warp > 0.2f -> Color(0xFFA855F7)
                            sim.orbit > 0.2f -> Color(0xFF22D3EE)
                            else -> Color(0x7394A3B8)
                        }
                        rotate(degrees = -20f, pivot = Offset.Zero) {
                            drawArc(
                                color = backRingColor,
                                startAngle = 180f,
                                sweepAngle = 180f,
                                useCenter = false,
                                topLeft = Offset(-ringRx, -ringRy),
                                size = Size(ringRx * 2f, ringRy * 2f),
                                style = Stroke(
                                    width = base * (if (sim.warp > 0.2f) 0.015f else 0.010f),
                                    cap = StrokeCap.Round
                                )
                            )
                            if (sy < 0f) {
                                drawCircle(color = satGlow, radius = base * 0.036f, center = Offset(sx, sy))
                                drawCircle(color = Color(0xFFF8FAFC), radius = base * 0.017f, center = Offset(sx, sy))
                            }
                        }

                        // Planet sphere
                        val planetColors = when (stateRef) {
                            ConnectVisualState.CONNECTED -> listOf(Color(0xFF38BDF8), Color(0xFF0284C7), Color(0xFF082F49))
                            ConnectVisualState.CONNECTING -> listOf(Color(0xFFC084FC), Color(0xFF6D28D9), Color(0xFF1E1B4B))
                            ConnectVisualState.ERROR -> listOf(Color(0xFFF87171), Color(0xFF991B45), Color(0xFF2D0A1B))
                            ConnectVisualState.DISCONNECTED -> listOf(Color(0xFF475569), Color(0xFF1E293B), Color(0xFF0F172A))
                        }
                        drawCircle(
                            brush = Brush.radialGradient(
                                colors = planetColors,
                                center = Offset(-r * 0.31f, -r * 0.34f),
                                radius = r * 1.15f
                            ),
                            radius = r,
                            center = Offset.Zero
                        )

                        // Tilted warp ring (front arc) + satellite when in front of planet
                        val frontRingColor = when {
                            sim.errorGlow > 0.25f -> Color(0xFFFCA5A5)
                            sim.warp > 0.2f -> Color(0xFF38BDF8)
                            sim.orbit > 0.2f -> Color(0xFF67E8F9)
                            else -> Color(0x99CBD5E1)
                        }
                        rotate(degrees = -20f, pivot = Offset.Zero) {
                            drawArc(
                                color = frontRingColor,
                                startAngle = 0f,
                                sweepAngle = 180f,
                                useCenter = false,
                                topLeft = Offset(-ringRx, -ringRy),
                                size = Size(ringRx * 2f, ringRy * 2f),
                                style = Stroke(
                                    width = base * (if (sim.warp > 0.2f) 0.017f else 0.011f),
                                    cap = StrokeCap.Round
                                )
                            )
                            if (sy >= 0f) {
                                drawCircle(color = satGlow, radius = base * 0.036f, center = Offset(sx, sy))
                                drawCircle(color = Color(0xFFF8FAFC), radius = base * 0.017f, center = Offset(sx, sy))
                            }
                        }
                    }
                }
            }

            if (label.isNotEmpty()) {
                Text(
                    text = label,
                    color = Color.White,
                    style = TextStyle(
                        fontSize = 19.sp,
                        fontWeight = FontWeight.Bold,
                        shadow = Shadow(
                            color = Color(0xAA020617),
                            offset = Offset(0f, 2f),
                            blurRadius = 8f
                        )
                    ),
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 36.dp)
                )
            }
        }
    }
}
