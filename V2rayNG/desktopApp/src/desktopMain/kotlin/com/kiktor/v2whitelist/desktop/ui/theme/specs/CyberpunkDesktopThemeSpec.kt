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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kiktor.v2whitelist.core.model.theme.AppVisualTheme
import com.kiktor.v2whitelist.core.model.theme.ConnectVisualState
import com.kiktor.v2whitelist.core.model.theme.NetrunnerMatrixSimulation
import com.kiktor.v2whitelist.core.model.theme.NetrunnerRainField
import com.kiktor.v2whitelist.desktop.ui.i18n.AppStrings
import com.kiktor.v2whitelist.desktop.ui.theme.DesktopThemeSpec
import kotlinx.coroutines.isActive
import kotlin.math.min

/**
 * Netrunner (Cyberpunk Breach Protocol) visual theme for Desktop (Jetpack Compose):
 * calm cyan system primary (#22B8C9) for comfortable button contrast, monospace typography,
 * cascading hex backdrop, chamfered 4x4 breach matrix, and subtle glitch during connecting.
 */
object CyberpunkDesktopThemeSpec : DesktopThemeSpec {
    override val theme: AppVisualTheme = AppVisualTheme.CYBERPUNK
    override fun title(strings: AppStrings): String = strings.visualThemeCyberpunk
    override val fontFamily: FontFamily = FontFamily.Monospace
    override val usesCustomBackdrop: Boolean = true
    override val usesCustomHero: Boolean = true

    override val colorScheme: ColorScheme = darkColorScheme(
        primary = Color(0xFF22B8C9),
        onPrimary = Color(0xFF061318),
        secondary = Color(0xFFD61945),
        onSecondary = Color.White,
        tertiary = Color(0xFFE5D220),
        background = Color(0xFF0A0A12),
        onBackground = Color(0xFFEBF4FF),
        surface = Color(0xFF12121F),
        onSurface = Color(0xFFEBF4FF),
        surfaceVariant = Color(0xFF1B1B2E),
        onSurfaceVariant = Color(0xFFA3B1CC),
        outline = Color(0xFF44506E),
        error = Color(0xFFC81E42),
        onError = Color.White
    )

    @Composable
    override fun Backdrop(state: ConnectVisualState, modifier: Modifier) {
        val stateRef by rememberUpdatedState(state)
        val rain = remember { NetrunnerRainField() }
        val textMeasurer = rememberTextMeasurer()
        val baseStyle = remember {
            TextStyle(
                fontFamily = FontFamily.Monospace,
                fontSize = 10.sp,
                fontWeight = FontWeight.Normal
            )
        }
        val measuredTokens = remember(textMeasurer, baseStyle) {
            NetrunnerMatrixSimulation.HEX_TOKENS.associateWith { token ->
                textMeasurer.measure(text = token, style = baseStyle)
            }
        }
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
                    rain.update(dtSec, stateRef)
                    frameTick = frameNanos
                }
            }
        }

        Canvas(modifier = modifier) {
            @Suppress("UNUSED_VARIABLE")
            val tick = frameTick
            val w = size.width
            val h = size.height
            val current = stateRef

            drawRect(color = Color(0xFF0A0A12))

            val baseColor: Color
            val baseAlpha: Float
            when (current) {
                ConnectVisualState.CONNECTED -> {
                    baseColor = Color(0xFF00F0FF)
                    baseAlpha = 0.20f
                }
                ConnectVisualState.CONNECTING, ConnectVisualState.ERROR -> {
                    baseColor = Color(0xFFFF003C)
                    baseAlpha = 0.26f
                }
                ConnectVisualState.DISCONNECTED -> {
                    baseColor = Color(0xFFFCEE0A)
                    baseAlpha = 0.11f
                }
            }

            val lineStep = 17.dp.toPx()
            val pad = 20.dp.toPx()
            for (col in rain.columns) {
                val x = col.xNorm * w
                val count = col.tokens.size
                for (j in 0 until count) {
                    val y = col.yNorm * h - j * lineStep
                    if (y < -pad || y > h + pad) continue
                    val fade = (1f - j.toFloat() / count).coerceIn(0f, 1f)
                    val alpha = (baseAlpha * fade).coerceIn(0f, 1f)
                    if (alpha <= 0.01f) continue
                    val layout = measuredTokens[col.tokens[j]] ?: continue
                    drawText(
                        textLayoutResult = layout,
                        color = baseColor.copy(alpha = alpha),
                        topLeft = Offset(x - layout.size.width * 0.5f, y - layout.size.height * 0.5f)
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
        val interactionSource = remember { MutableInteractionSource() }
        val isPressed by interactionSource.collectIsPressedAsState()
        val pressedRef by rememberUpdatedState(isPressed)
        val sim = remember { NetrunnerMatrixSimulation() }
        val boxPath = remember { Path() }
        val pressBounce = remember { FloatArray(1) }
        val textMeasurer = rememberTextMeasurer()
        val headerLayout = remember(textMeasurer) {
            textMeasurer.measure(
                text = "BREACH_MATRIX // 4x4",
                style = TextStyle(
                    fontFamily = FontFamily.Monospace,
                    fontSize = 8.5.sp,
                    fontWeight = FontWeight.Bold
                )
            )
        }
        val cellLayouts = remember(textMeasurer) {
            NetrunnerMatrixSimulation.HEX_TOKENS.associateWith { token ->
                textMeasurer.measure(
                    text = token,
                    style = TextStyle(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                )
            }
        }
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
                    val targetPress = if (pressedRef) 1f else 0f
                    pressBounce[0] += (targetPress - pressBounce[0]) * (dtSec * 14f).coerceIn(0f, 1f)
                    frameTick = frameNanos
                }
            }
        }

        val scaleFactor = 1f - pressBounce[0] * 0.04f
        val accent = when (state) {
            ConnectVisualState.CONNECTED -> Color(0xFF00F0FF)
            ConnectVisualState.CONNECTING, ConnectVisualState.ERROR -> Color(0xFFFF003C)
            ConnectVisualState.DISCONNECTED -> Color(0xFFFCEE0A)
        }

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
            val unitDp = min(maxWidth.value, maxHeight.value).dp / 260f
            val centerShiftY = -maxHeight * 0.05f

            Canvas(modifier = Modifier.fillMaxSize()) {
                @Suppress("UNUSED_VARIABLE")
                val tick = frameTick
                val w = size.width
                val h = size.height
                val unit = min(w, h) / 260f
                val cx = w * 0.5f + sim.glitchOffsetUnits * unit
                val cy = h * 0.45f
                val current = stateRef

                val boxFill = when (current) {
                    ConnectVisualState.CONNECTED -> Color(0xEB061820)
                    ConnectVisualState.CONNECTING, ConnectVisualState.ERROR -> Color(0xEB1C080E)
                    ConnectVisualState.DISCONNECTED -> Color(0xEB0E0E16)
                }

                scale(scaleX = scaleFactor, scaleY = scaleFactor, pivot = Offset(cx, cy)) {
                    // Outer rotating tech ring
                    rotate(degrees = Math.toDegrees(sim.ringAngleRad.toDouble()).toFloat(), pivot = Offset(cx, cy)) {
                        drawCircle(
                            color = accent.copy(alpha = 0.45f),
                            radius = 108f * unit,
                            center = Offset(cx, cy),
                            style = Stroke(
                                width = 2f * unit,
                                pathEffect = PathEffect.dashPathEffect(
                                    floatArrayOf(18f * unit, 10f * unit, 6f * unit, 10f * unit),
                                    0f
                                )
                            )
                        )
                    }

                    // Chamfered 4x4 breach matrix box
                    val half = 78f * unit
                    val cut = 17f * unit
                    boxPath.reset()
                    boxPath.moveTo(cx - half + cut, cy - half)
                    boxPath.lineTo(cx + half, cy - half)
                    boxPath.lineTo(cx + half, cy + half - cut)
                    boxPath.lineTo(cx + half - cut, cy + half)
                    boxPath.lineTo(cx - half, cy + half)
                    boxPath.lineTo(cx - half, cy - half + cut)
                    boxPath.close()

                    drawPath(path = boxPath, color = boxFill)
                    drawPath(path = boxPath, color = accent, style = Stroke(width = 2.2f * unit))

                    // Header line inside box
                    drawText(
                        textLayoutResult = headerLayout,
                        color = accent,
                        topLeft = Offset(cx - half + 16f * unit, cy - half + 9f * unit)
                    )

                    // 4x4 hex byte grid
                    val cell = 29f * unit
                    val gx0 = cx - cell * 2f + cell * 0.5f
                    val gy0 = cy - cell * 2f + cell * 0.5f + 8f * unit
                    for (r in 0 until NetrunnerMatrixSimulation.GRID_SIZE) {
                        for (c in 0 until NetrunnerMatrixSimulation.GRID_SIZE) {
                            val idx = r * NetrunnerMatrixSimulation.GRID_SIZE + c
                            val x = gx0 + c * cell
                            val y = gy0 + r * cell
                            val isHot = sim.isCellHot(r, c, current)
                            val isBypassed = current == ConnectVisualState.CONNECTED

                            drawRect(
                                color = when {
                                    isBypassed -> Color(0x2900F0FF)
                                    isHot -> Color(0x57FF003C)
                                    else -> Color(0x0AFFFFFF)
                                },
                                topLeft = Offset(x - 11.5f * unit, y - 10.5f * unit),
                                size = Size(23f * unit, 21f * unit)
                            )

                            val layout = cellLayouts[sim.gridTokens[idx]] ?: continue
                            val textColor = when {
                                isBypassed -> Color(0xFF00F0FF)
                                isHot -> Color.White
                                current == ConnectVisualState.CONNECTING || current == ConnectVisualState.ERROR ->
                                    Color(0xFFFF4D79).copy(alpha = 0.72f)
                                else -> Color(0xFFFCEE0A).copy(alpha = 0.72f)
                            }
                            drawText(
                                textLayoutResult = layout,
                                color = textColor,
                                topLeft = Offset(x - layout.size.width * 0.5f, y - layout.size.height * 0.5f)
                            )
                        }
                    }
                }
            }

            // Decorative HUD line strictly below the matrix box
            Text(
                text = NetrunnerMatrixSimulation.hudLabelForState(state),
                color = accent,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                modifier = Modifier
                    .offset(y = centerShiftY + unitDp * 96f)
                    .graphicsLayer {
                        scaleX = scaleFactor
                        scaleY = scaleFactor
                    }
            )

            // Standard button label strictly below the HUD line
            Text(
                text = label,
                color = when (state) {
                    ConnectVisualState.CONNECTED -> Color(0xFFB8F2FA)
                    ConnectVisualState.CONNECTING, ConnectVisualState.ERROR -> Color(0xFFFCA5A5)
                    else -> Color(0xFFEBF4FF)
                },
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                fontFamily = FontFamily.Monospace,
                modifier = Modifier
                    .offset(y = centerShiftY + unitDp * 116f)
                    .graphicsLayer {
                        scaleX = scaleFactor
                        scaleY = scaleFactor
                    }
            )
        }
    }
}
