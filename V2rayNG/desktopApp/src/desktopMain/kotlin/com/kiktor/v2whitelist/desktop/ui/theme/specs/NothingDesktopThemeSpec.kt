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
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kiktor.v2whitelist.core.model.theme.AppVisualTheme
import com.kiktor.v2whitelist.core.model.theme.ConnectVisualState
import com.kiktor.v2whitelist.core.model.theme.DotMatrixGlyphs
import com.kiktor.v2whitelist.desktop.ui.i18n.AppStrings
import com.kiktor.v2whitelist.desktop.ui.theme.DesktopThemeSpec
import kotlinx.coroutines.isActive
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sin

/**
 * Nothing-inspired OLED monochrome theme for Desktop (Jetpack Compose):
 * deep #050505 background, dot-matrix grid, red scan beam during connecting,
 * 24-segment Glyph LED ring, signature #D71921 dot, and shared 5x7 dot-matrix dial.
 */
object NothingDesktopThemeSpec : DesktopThemeSpec {
    override val theme: AppVisualTheme = AppVisualTheme.NOTHING
    override fun title(strings: AppStrings): String = strings.visualThemeNothing
    override val fontFamily: FontFamily = FontFamily.Monospace
    override val usesCustomBackdrop: Boolean = true
    override val usesCustomHero: Boolean = true

    override val colorScheme: ColorScheme = darkColorScheme(
        primary = Color(0xFFD4D4D8),
        onPrimary = Color(0xFF09090B),
        secondary = Color(0xFFD71921),
        onSecondary = Color.White,
        tertiary = Color(0xFFE4E4E7),
        background = Color(0xFF050505),
        onBackground = Color(0xFFF4F4F5),
        surface = Color(0xFF0E0E0E),
        onSurface = Color(0xFFF4F4F5),
        surfaceVariant = Color(0xFF171717),
        onSurfaceVariant = Color(0xFFA1A1AA),
        outline = Color(0xFF52525B),
        error = Color(0xFFD71921),
        onError = Color.White
    )

    @Composable
    override fun Backdrop(state: ConnectVisualState, modifier: Modifier) {
        val stateRef by rememberUpdatedState(state)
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
                    frameTick = frameNanos
                }
            }
        }

        Canvas(modifier = modifier) {
            @Suppress("UNUSED_VARIABLE")
            val tick = frameTick
            val w = size.width
            val h = size.height

            drawRect(color = Color(0xFF050505))

            val step = 18.dp.toPx()
            val dotRadius = 0.85.dp.toPx()
            val dotColor = Color.White.copy(alpha = 0.085f)
            var y = 10.dp.toPx()
            while (y < h) {
                var x = 10.dp.toPx()
                while (x < w) {
                    drawCircle(color = dotColor, radius = dotRadius, center = Offset(x, y))
                    x += step
                }
                y += step
            }

            if (stateRef == ConnectVisualState.CONNECTING) {
                val scanY = (animTime[0] * 160.dp.toPx()) % h
                val band = 22.dp.toPx()
                drawRect(
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            Color.Transparent,
                            Color(0x26D71921),
                            Color.Transparent
                        ),
                        startY = scanY - band,
                        endY = scanY + band
                    ),
                    topLeft = Offset(0f, scanY - band),
                    size = Size(w, band * 2f)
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
        val animTime = remember { FloatArray(1) }
        val pressBounce = remember { FloatArray(1) }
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
                    val targetPress = if (pressedRef) 1f else 0f
                    pressBounce[0] += (targetPress - pressBounce[0]) * (dtSec * 14f).coerceIn(0f, 1f)
                    frameTick = frameNanos
                }
            }
        }

        val scaleFactor = 1f - pressBounce[0] * 0.04f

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
            val unitDp = min(maxWidth.value, maxHeight.value).dp / 240f
            Canvas(modifier = Modifier.fillMaxSize()) {
                @Suppress("UNUSED_VARIABLE")
                val tick = frameTick
                val w = size.width
                val h = size.height
                val center = Offset(w * 0.5f, h * 0.5f)
                val unit = min(w, h) / 240f
                val discRadius = 74f * unit
                val ringRadius = 96f * unit
                val currentState = stateRef
                val t = animTime[0]

                scale(scaleX = scaleFactor, scaleY = scaleFactor, pivot = center) {
                    // Matte OLED core disc
                    drawCircle(color = Color(0xFF0E0E0E), radius = discRadius, center = center)
                    drawCircle(
                        color = Color.White.copy(alpha = 0.16f),
                        radius = discRadius,
                        center = center,
                        style = Stroke(width = 1.2.dp.toPx())
                    )

                    // 24-segment Glyph LED ring
                    val segments = 24
                    val head = (t * 1.45f) % 1f
                    val sweepStep = 360f / segments
                    val sweepGap = 4f
                    val arcTopLeft = Offset(center.x - ringRadius, center.y - ringRadius)
                    val arcSize = Size(ringRadius * 2f, ringRadius * 2f)
                    val stroke = Stroke(width = 6.2f * unit, cap = StrokeCap.Round)

                    for (i in 0 until segments) {
                        val startAngle = i * sweepStep - 90f
                        var alpha = 0.16f + 0.08f * sin(t * 1.8f)
                        var baseColor = Color.White

                        when (currentState) {
                            ConnectVisualState.CONNECTING -> {
                                var d = abs(i.toFloat() / segments - head)
                                d = min(d, 1f - d)
                                if (d < 0.22f) {
                                    alpha = 1f - d / 0.22f
                                    baseColor = if (d < 0.06f) Color(0xFFD71921) else Color.White
                                } else {
                                    alpha = 0.10f
                                }
                            }
                            ConnectVisualState.CONNECTED -> {
                                alpha = 0.94f
                            }
                            ConnectVisualState.ERROR -> {
                                alpha = 0.22f + 0.50f * (0.5f + 0.5f * sin(t * 4f))
                                baseColor = Color(0xFFD71921)
                            }
                            ConnectVisualState.DISCONNECTED -> Unit
                        }

                        drawArc(
                            color = baseColor.copy(alpha = alpha.coerceIn(0f, 1f)),
                            startAngle = startAngle,
                            sweepAngle = sweepStep - sweepGap,
                            useCenter = false,
                            topLeft = arcTopLeft,
                            size = arcSize,
                            style = stroke
                        )
                    }

                    // Signature red dot
                    val dotOn = currentState == ConnectVisualState.CONNECTED ||
                        (currentState == ConnectVisualState.CONNECTING && sin(t * 10f) > 0f) ||
                        (currentState == ConnectVisualState.ERROR && sin(t * 5f) > 0f)
                    drawCircle(
                        color = if (dotOn) Color(0xFFD71921) else Color(0xFF2C2C2E),
                        radius = 4.5f * unit,
                        center = Offset(center.x, center.y - 38f * unit)
                    )

                    // Shared 5x7 dot-matrix dial text (OFF / SCAN / ON / ERR)
                    val matrixText = DotMatrixGlyphs.labelForState(currentState)
                    val dotR = (if (matrixText.length > 3) 2.1f else 3.0f) * unit
                    val pitch = (if (matrixText.length > 3) 5.2f else 7.6f) * unit
                    drawDotText(matrixText, center.x, center.y - 2f * unit, dotR, pitch)
                }
            }

            // Standard button label below the matrix dial
            Text(
                text = label,
                color = when (state) {
                    ConnectVisualState.CONNECTING, ConnectVisualState.ERROR -> Color(0xFFFCA5A5)
                    else -> Color(0xFFA1A1AA)
                },
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                fontFamily = FontFamily.Monospace,
                modifier = Modifier
                    .offset(y = unitDp * 44f * scaleFactor)
                    .graphicsLayer {
                        scaleX = scaleFactor
                        scaleY = scaleFactor
                    }
            )
        }
    }

    private fun DrawScope.drawDotText(
        text: String,
        cx: Float,
        cy: Float,
        dotRadius: Float,
        pitch: Float
    ) {
        val glyphW = DotMatrixGlyphs.GLYPH_WIDTH
        val glyphH = DotMatrixGlyphs.GLYPH_HEIGHT
        val charGap = 1
        val totalCols = text.length * glyphW + (text.length - 1) * charGap
        val startX = cx - (totalCols - 1) * pitch * 0.5f
        val startY = cy - (glyphH - 1) * pitch * 0.5f

        var colOffset = 0
        for (ch in text) {
            val bitmap = DotMatrixGlyphs.glyphFor(ch)
            if (bitmap != null) {
                for (row in 0 until glyphH) {
                    val line = bitmap[row]
                    for (col in 0 until glyphW) {
                        val isOn = line[col] == '1'
                        drawCircle(
                            color = if (isOn) Color.White else Color.White.copy(alpha = 0.08f),
                            radius = dotRadius,
                            center = Offset(
                                startX + (colOffset + col) * pitch,
                                startY + row * pitch
                            )
                        )
                    }
                }
            }
            colOffset += glyphW + charGap
        }
    }
}
