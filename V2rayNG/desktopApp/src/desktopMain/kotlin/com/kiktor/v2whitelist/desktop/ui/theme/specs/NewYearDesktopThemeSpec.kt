package com.kiktor.v2whitelist.desktop.ui.theme.specs

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kiktor.v2whitelist.core.model.theme.AppVisualTheme
import com.kiktor.v2whitelist.core.model.theme.ConnectVisualState
import com.kiktor.v2whitelist.desktop.ui.i18n.AppStrings
import com.kiktor.v2whitelist.desktop.ui.theme.DesktopThemeSpec
import kotlinx.coroutines.isActive
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

/**
 * New Year winter theme for Desktop (Jetpack Compose):
 * deep winter sky with aurora, top garland, falling snow, crisp white text accents,
 * and a round connect button wearing a Santa hat with a spring-physics pom-pom.
 */
object NewYearDesktopThemeSpec : DesktopThemeSpec {
    override val theme: AppVisualTheme = AppVisualTheme.NEW_YEAR
    override fun title(strings: AppStrings): String = strings.visualThemeNewYear
    override val usesCustomBackdrop: Boolean = true
    override val usesCustomHero: Boolean = true

    override val colorScheme: ColorScheme = darkColorScheme(
        primary = Color(0xFF5BB8F5),
        onPrimary = Color(0xFF061322),
        secondary = Color(0xFFC62828),
        onSecondary = Color.White,
        tertiary = Color(0xFF4ADE80),
        background = Color(0xFF071324),
        onBackground = Color(0xFFF1F5F9),
        surface = Color(0xFF0C1F36),
        onSurface = Color(0xFFF1F5F9),
        surfaceVariant = Color(0xFF132D4A),
        onSurfaceVariant = Color(0xFFB8CCE0),
        outline = Color(0xFF2B4C70),
        error = Color(0xFFD32F2F),
        onError = Color.White
    )

    private class Snowflake(
        var x: Float,
        var y: Float,
        val radiusDp: Float,
        val speed: Float,
        val drift: Float,
        val phase: Float,
        val alpha: Float
    )

    private class HeroAnimState {
        var time: Float = 0f
        var swirl: Float = 0f
        var glow: Float = 0f
        var pressBounce: Float = 0f
        var pomAng: Float = 0f
        var pomVel: Float = 0f
    }

    private val bulbColors = listOf(
        Color(0xFFEF5350),
        Color(0xFFFFD54F),
        Color(0xFF4ADE80),
        Color(0xFF38BDF8)
    )

    @Composable
    override fun Backdrop(state: ConnectVisualState, modifier: Modifier) {
        val stateRef by rememberUpdatedState(state)
        val rng = remember { Random(2026) }
        val snowflakes = remember {
            Array(65) {
                Snowflake(
                    x = rng.nextFloat(),
                    y = rng.nextFloat(),
                    radiusDp = 1.2f + rng.nextFloat() * 2.3f,
                    speed = 0.045f + rng.nextFloat() * 0.085f,
                    drift = (rng.nextFloat() - 0.5f) * 0.03f,
                    phase = rng.nextFloat() * (2f * PI.toFloat()),
                    alpha = 0.38f + rng.nextFloat() * 0.56f
                )
            }
        }
        val garlandPath = remember { Path() }
        val animTime = remember { FloatArray(1) }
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
                    animTime[0] += dtSec
                    val currentState = stateRef
                    val speedMul = when (currentState) {
                        ConnectVisualState.CONNECTING -> 2.4f
                        ConnectVisualState.CONNECTED -> 0.9f
                        ConnectVisualState.ERROR -> 1.3f
                        ConnectVisualState.DISCONNECTED -> 1.0f
                    }
                    val wind = if (currentState == ConnectVisualState.CONNECTING) 0.15f else 0.02f
                    val t = animTime[0]

                    for (s in snowflakes) {
                        s.y += s.speed * speedMul * dtSec
                        s.x += (wind + sin(t * 1.4f + s.phase) * 0.025f + s.drift) * dtSec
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
                    frameTick = frameNanos
                }
            }
        }

        Canvas(modifier = modifier) {
            // Read frameTick so Compose invalidates the draw scope each frame.
            @Suppress("UNUSED_VARIABLE")
            val tick = frameTick
            val w = size.width
            val h = size.height
            val t = animTime[0]

            // Night winter sky
            drawRect(
                brush = Brush.verticalGradient(
                    colorStops = arrayOf(
                        0f to Color(0xFF071324),
                        0.55f to Color(0xFF0D233D),
                        1f to Color(0xFF112A38)
                    )
                )
            )

            // Aurora glow tinted by connection state
            val auroraColor = when (stateRef) {
                ConnectVisualState.CONNECTED -> Color(0xFF4ADE80).copy(alpha = 0.18f)
                ConnectVisualState.ERROR -> Color(0xFFFBBF24).copy(alpha = 0.15f)
                ConnectVisualState.CONNECTING -> Color(0xFF38BDF8).copy(alpha = 0.14f)
                ConnectVisualState.DISCONNECTED -> Color(0xFF38BDF8).copy(alpha = 0.10f)
            }
            drawRect(
                brush = Brush.radialGradient(
                    colors = listOf(auroraColor, Color.Transparent),
                    center = Offset(w * 0.5f, h * 0.22f),
                    radius = w * 0.72f
                )
            )

            // Gentle top garland
            val startY = 8.dp.toPx()
            val sagY = 26.dp.toPx()
            garlandPath.reset()
            garlandPath.moveTo(0f, startY)
            garlandPath.quadraticTo(w * 0.5f, sagY, w, startY)
            drawPath(
                path = garlandPath,
                color = Color(0x5594A3B8),
                style = Stroke(width = 1.4.dp.toPx())
            )

            val bulbCount = 14
            val bulbRadius = 3.2.dp.toPx()
            val glowRadius = 9.5.dp.toPx()
            for (i in 0 until bulbCount) {
                val u = (i + 0.5f) / bulbCount
                val bx = u * w
                val inv = 1f - u
                val by = inv * inv * startY + 2f * inv * u * sagY + u * u * startY + 2.5.dp.toPx()

                val baseColor = bulbColors[i % bulbColors.size]
                val pulse = 0.55f + 0.45f * sin(t * 3.0f + i * 0.9f)
                drawCircle(
                    color = baseColor.copy(alpha = 0.16f + pulse * 0.22f),
                    radius = glowRadius,
                    center = Offset(bx, by)
                )
                drawCircle(
                    color = baseColor.copy(alpha = 0.62f + pulse * 0.38f),
                    radius = bulbRadius,
                    center = Offset(bx, by)
                )
            }

            // Falling snow
            for (s in snowflakes) {
                drawCircle(
                    color = Color.White.copy(alpha = s.alpha),
                    radius = s.radiusDp.dp.toPx(),
                    center = Offset(s.x * w, s.y * h)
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
        val interactionSource = remember { MutableInteractionSource() }
        val isPressed by interactionSource.collectIsPressedAsState()
        val pressedRef by rememberUpdatedState(isPressed)
        val anim = remember { HeroAnimState() }
        val hatPath = remember { Path() }
        var frameTick by remember { mutableLongStateOf(0L) }

        LaunchedEffect(isPressed) {
            if (isPressed) {
                anim.pomVel += 3.2f
            }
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
                    val currentState = stateRef
                    anim.time += dtSec
                    anim.swirl = lerp(
                        anim.swirl,
                        if (currentState == ConnectVisualState.CONNECTING) 1f else 0f,
                        (dtSec * 4f).coerceIn(0f, 1f)
                    )
                    anim.glow = lerp(
                        anim.glow,
                        if (currentState == ConnectVisualState.CONNECTED || currentState == ConnectVisualState.ERROR) 1f else 0f,
                        (dtSec * 3.5f).coerceIn(0f, 1f)
                    )
                    anim.pressBounce = lerp(
                        anim.pressBounce,
                        if (pressedRef) 1f else 0f,
                        (dtSec * 14f).coerceIn(0f, 1f)
                    )

                    val targetAng = if (currentState == ConnectVisualState.CONNECTING) {
                        sin(anim.time * 9f) * 0.36f
                    } else {
                        sin(anim.time * 1.8f) * 0.09f
                    }
                    anim.pomVel += (targetAng - anim.pomAng) * 28f * dtSec
                    anim.pomVel *= 0.18f.pow(dtSec)
                    anim.pomAng += anim.pomVel * dtSec
                    frameTick = frameNanos
                }
            }
        }

        val scaleFactor = 1f - anim.pressBounce * 0.06f

        BoxWithConstraints(
            modifier = modifier
                .pointerHoverIcon(PointerIcon.Hand)
                .clickable(
                    interactionSource = interactionSource,
                    indication = null,
                    enabled = enabled,
                    onClick = onClick
                ),
            contentAlignment = Alignment.Center
        ) {
            val labelOffsetY = maxHeight * 0.05f
            Canvas(modifier = Modifier.fillMaxSize()) {
                @Suppress("UNUSED_VARIABLE")
                val tick = frameTick
                val w = size.width
                val h = size.height
                val r = min(w, h) * 0.34f
                val cx = w * 0.5f
                val cy = h * 0.55f
                val center = Offset(cx, cy)
                val currentState = stateRef

                // Soft outer glow
                if (anim.glow > 0.02f || anim.swirl > 0.02f) {
                    val glowRadius = r * (1.55f + sin(anim.time * 3f) * 0.06f)
                    val baseColor = when {
                        anim.swirl > anim.glow -> Color(0xFFFFD54F)
                        currentState == ConnectVisualState.ERROR -> Color(0xFFFBBF24)
                        else -> Color(0xFF4ADE80)
                    }
                    val intensity = maxOf(anim.glow, anim.swirl)
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(baseColor.copy(alpha = intensity * 0.32f), Color.Transparent),
                            center = center,
                            radius = glowRadius
                        ),
                        radius = glowRadius,
                        center = center
                    )
                }

                // Expanding golden rings while connecting
                if (anim.swirl > 0.02f) {
                    val strokeWidth = 2.2.dp.toPx()
                    for (i in 0 until 3) {
                        val p = (anim.time * 0.55f + i / 3f) % 1f
                        drawCircle(
                            color = Color(0xFFFFD54F).copy(alpha = (1f - p) * 0.65f * anim.swirl),
                            radius = r + p * r * 0.45f,
                            center = center,
                            style = Stroke(width = strokeWidth)
                        )
                    }
                }

                val bodyColors = when (currentState) {
                    ConnectVisualState.CONNECTED -> listOf(Color(0xFF43A047), Color(0xFF1B5E20))
                    ConnectVisualState.CONNECTING -> listOf(Color(0xFFFFB300), Color(0xFFE65100))
                    ConnectVisualState.ERROR -> listOf(Color(0xFFF59E0B), Color(0xFFB45309))
                    ConnectVisualState.DISCONNECTED -> listOf(Color(0xFF2C5282), Color(0xFF1A365D))
                }
                val rimColor = when (currentState) {
                    ConnectVisualState.CONNECTED -> Color(0xFFA5D6A7)
                    ConnectVisualState.CONNECTING -> Color(0xFFFFE082)
                    ConnectVisualState.ERROR -> Color(0xFFFDE68A)
                    ConnectVisualState.DISCONNECTED -> Color(0xFF90CDF4)
                }

                scale(scaleX = scaleFactor, scaleY = scaleFactor, pivot = center) {
                    // Button body & rim
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = bodyColors,
                            center = Offset(cx - r * 0.24f, cy - r * 0.29f),
                            radius = r * 1.15f
                        ),
                        radius = r,
                        center = center
                    )
                    drawCircle(
                        color = rimColor,
                        radius = r,
                        center = center,
                        style = Stroke(width = 3.dp.toPx())
                    )

                    // Santa hat perched on top of the button
                    val unit = r / 84f
                    withTransform({
                        translate(left = cx - 8f * unit, top = cy - r + 8f * unit)
                        rotate(degrees = -10.3f + anim.pomAng * 7f, pivot = Offset.Zero)
                    }) {
                        hatPath.reset()
                        hatPath.moveTo(-54f * unit, 4f * unit)
                        hatPath.quadraticTo(-24f * unit, -68f * unit, 22f * unit, -62f * unit)
                        hatPath.quadraticTo(
                            56f * unit, -56f * unit,
                            (72f + anim.pomAng * 22f) * unit, (-16f + abs(anim.pomAng) * 14f) * unit
                        )
                        hatPath.quadraticTo(36f * unit, -34f * unit, 48f * unit, 4f * unit)
                        hatPath.close()

                        drawPath(
                            path = hatPath,
                            brush = Brush.linearGradient(
                                colorStops = arrayOf(
                                    0f to Color(0xFFEF5350),
                                    0.65f to Color(0xFFC62828),
                                    1f to Color(0xFF8E0000)
                                ),
                                start = Offset(-50f * unit, -50f * unit),
                                end = Offset(50f * unit, 10f * unit)
                            )
                        )

                        // Pom-pom
                        drawCircle(
                            color = Color(0xFFF8FAFC),
                            radius = 12f * unit,
                            center = Offset(
                                (74f + anim.pomAng * 26f) * unit,
                                (-12f + abs(anim.pomAng) * 16f) * unit
                            )
                        )

                        // Fluffy brim (7 overlapping circles)
                        for (i in 0 until 7) {
                            drawCircle(
                                color = if (i % 2 == 0) Color.White else Color(0xFFF1F5F9),
                                radius = 11.2f * unit,
                                center = Offset(
                                    (-52f + i * 17.2f) * unit,
                                    (4f + sin(i.toFloat()) * 1.4f) * unit
                                )
                            )
                        }
                    }
                }
            }

            Text(
                text = label,
                color = Color.White,
                fontSize = 21.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .offset(y = labelOffsetY)
                    .graphicsLayer {
                        scaleX = scaleFactor
                        scaleY = scaleFactor
                    }
            )
        }
    }

    private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t
}
