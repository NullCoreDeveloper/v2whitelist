package com.kiktor.v2whitelist.desktop.ui.theme.specs

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kiktor.v2whitelist.core.model.theme.AppVisualTheme
import com.kiktor.v2whitelist.core.model.theme.BonfireEmberField
import com.kiktor.v2whitelist.core.model.theme.BonfireSceneSimulation
import com.kiktor.v2whitelist.core.model.theme.ConnectVisualState
import com.kiktor.v2whitelist.desktop.ui.i18n.AppStrings
import com.kiktor.v2whitelist.desktop.ui.i18n.LocalAppStrings
import com.kiktor.v2whitelist.desktop.ui.theme.DesktopThemeSpec
import kotlinx.coroutines.isActive
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Bonfire (Souls-inspired) visual theme for Desktop (Jetpack Compose):
 * deep obsidian-ash backdrop with drifting embers, serif typography,
 * coiled sword in ash with layered flame, and localized "TUNNEL LIT" banner.
 */
object SoulsDesktopThemeSpec : DesktopThemeSpec {
    override val theme: AppVisualTheme = AppVisualTheme.SOULS
    override fun title(strings: AppStrings): String = strings.visualThemeSouls
    override val fontFamily: FontFamily = FontFamily.Serif
    override val usesCustomBackdrop: Boolean = true
    override val usesCustomHero: Boolean = true

    override val colorScheme: ColorScheme = darkColorScheme(
        primary = Color(0xFFD4A359),
        onPrimary = Color(0xFF1A1205),
        secondary = Color(0xFFB44418),
        onSecondary = Color.White,
        tertiary = Color(0xFFE5C178),
        background = Color(0xFF0E0D0C),
        onBackground = Color(0xFFF0E6D2),
        surface = Color(0xFF171412),
        onSurface = Color(0xFFF0E6D2),
        surfaceVariant = Color(0xFF231E1A),
        onSurfaceVariant = Color(0xFFC9B89C),
        outline = Color(0xFF6E5D46),
        error = Color(0xFFB91C1C),
        onError = Color.White
    )

    @Composable
    override fun Backdrop(state: ConnectVisualState, modifier: Modifier) {
        val stateRef by rememberUpdatedState(state)
        val field = remember { BonfireEmberField() }
        val warmIntensity = remember { floatArrayOf(0.04f) }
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
                    val current = stateRef
                    field.update(dtSec, current)
                    val targetWarm = when (current) {
                        ConnectVisualState.CONNECTED -> 0.24f
                        ConnectVisualState.CONNECTING -> 0.18f
                        ConnectVisualState.ERROR -> 0.10f
                        ConnectVisualState.DISCONNECTED -> 0.04f
                    }
                    warmIntensity[0] += (targetWarm - warmIntensity[0]) * (dtSec * 2f).coerceIn(0f, 1f)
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

            drawRect(color = Color(0xFF0E0D0C))

            val warm = warmIntensity[0]
            drawRect(
                brush = Brush.verticalGradient(
                    colors = listOf(
                        Color.Transparent,
                        Color(0xFFEA580C).copy(alpha = warm * 0.55f),
                        Color(0xFF7C2D12).copy(alpha = warm * 0.9f)
                    ),
                    startY = h * 0.25f,
                    endY = h
                )
            )

            val isCold = current == ConnectVisualState.DISCONNECTED
            for (e in field.embers) {
                val alpha = field.emberAlpha(e)
                if (alpha <= 0.01f) continue
                val color = when {
                    isCold -> Color(0xFFB4AA9B).copy(alpha = alpha * 0.28f)
                    current == ConnectVisualState.ERROR -> Color(0xFFDC2626).copy(alpha = alpha * 0.45f)
                    e.isGold -> Color(0xFFFEF08A).copy(alpha = alpha * 0.72f)
                    else -> Color(0xFFEA580C).copy(alpha = alpha * 0.58f)
                }
                drawCircle(
                    color = color,
                    radius = e.radius.dp.toPx(),
                    center = Offset(e.x * w, e.y * h)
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
        val interactionSource = remember { MutableInteractionSource() }
        val isPressed by interactionSource.collectIsPressedAsState()
        val pressedRef by rememberUpdatedState(isPressed)
        val sim = remember { BonfireSceneSimulation() }
        val flamePath = remember { Path() }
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
                    sim.update(dtSec, stateRef)
                    val targetPress = if (pressedRef) 1f else 0f
                    pressBounce[0] += (targetPress - pressBounce[0]) * (dtSec * 14f).coerceIn(0f, 1f)
                    frameTick = frameNanos
                }
            }
        }

        val scaleFactor = 1f - pressBounce[0] * 0.035f
        val bannerAlpha = sim.bannerAlpha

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
            val baseOffsetFromCenter = maxHeight * 0.19f

            Canvas(modifier = Modifier.fillMaxSize()) {
                @Suppress("UNUSED_VARIABLE")
                val tick = frameTick
                val w = size.width
                val h = size.height
                val unit = min(w, h) / 240f
                val cx = w * 0.5f
                val baseY = h * 0.69f
                val flame = sim.flame
                val t = sim.time
                val current = stateRef

                scale(scaleX = scaleFactor, scaleY = scaleFactor, pivot = Offset(cx, baseY)) {
                    // Warm radial bonfire halo
                    val haloR = (60f + flame * 98f + sin(t * 5f) * 5f) * unit
                    val haloCenter = Offset(cx, baseY - 34f * unit)
                    val haloCore = if (current == ConnectVisualState.ERROR) Color(0xFFB91C1C) else Color(0xFFFB923C)
                    val haloMid = if (current == ConnectVisualState.ERROR) Color(0xFF7F1D1D) else Color(0xFFEA580C)
                    drawCircle(
                        brush = Brush.radialGradient(
                            0f to haloCore.copy(alpha = (0.08f + flame * 0.34f).coerceIn(0f, 1f)),
                            0.55f to haloMid.copy(alpha = (0.03f + flame * 0.14f).coerceIn(0f, 1f)),
                            1f to Color.Transparent,
                            center = haloCenter,
                            radius = haloR
                        ),
                        radius = haloR,
                        center = haloCenter
                    )

                    // Ash mound base
                    drawOval(
                        color = Color(0xFF292524),
                        topLeft = Offset(cx - 60f * unit, baseY - 9f * unit),
                        size = Size(120f * unit, 30f * unit)
                    )
                    drawOval(
                        color = Color(0xFF3F3A36),
                        topLeft = Offset(cx - 44f * unit, baseY - 8f * unit),
                        size = Size(88f * unit, 20f * unit)
                    )

                    // Glowing coals
                    val coalColor = (if (current == ConnectVisualState.ERROR) Color(0xFFDC2626) else Color(0xFFEA580C))
                        .copy(alpha = (0.35f + sim.emberIntensity * 0.65f).coerceIn(0f, 1f))
                    for (i in -3..3) {
                        drawCircle(
                            color = coalColor,
                            radius = (2.4f + flame * 2.2f) * unit,
                            center = Offset(cx + i * 10f * unit, baseY + (4f + sin(i * 2f) * 3f) * unit)
                        )
                    }

                    // Multi-layer flame
                    val fH = (20f + flame * 84f) * unit
                    val fW = (13f + flame * 30f) * unit
                    val sway = sin(t * 6.5f) * (3.5f + flame * 7.5f) * unit
                    val sway2 = cos(t * 9.2f) * (2.5f + flame * 5.5f) * unit
                    val outerColor = if (current == ConnectVisualState.ERROR) Color(0xFFB91C1C) else Color(0xFFEA580C)

                    drawFlameLayer(
                        flamePath, cx, baseY + 2f * unit, fW, fH, sway,
                        outerColor.copy(alpha = (0.38f + flame * 0.54f).coerceIn(0f, 1f))
                    )
                    drawFlameLayer(
                        flamePath, cx, baseY + 2f * unit, fW * 0.65f, fH * 0.78f, sway2 * 0.8f,
                        Color(0xFFF59E0B).copy(alpha = (0.34f + flame * 0.58f).coerceIn(0f, 1f))
                    )
                    drawFlameLayer(
                        flamePath, cx, baseY + 2f * unit, fW * 0.34f, fH * 0.48f, sway * 0.4f,
                        Color(0xFFFEF08A).copy(alpha = (0.30f + flame * 0.66f).coerceIn(0f, 1f))
                    )

                    // Coiled sword planted in ash
                    rotate(degrees = 8f, pivot = Offset(cx, baseY)) {
                        drawLine(
                            color = Color(0xFFA8A29E),
                            start = Offset(cx, baseY + 4f * unit),
                            end = Offset(cx, baseY - 100f * unit),
                            strokeWidth = 3.8f * unit,
                            cap = StrokeCap.Round
                        )
                        var coilY = -18f
                        while (coilY >= -74f) {
                            drawLine(
                                color = Color(0xFF57534E),
                                start = Offset(cx - 4f * unit, baseY + coilY * unit),
                                end = Offset(cx + 4f * unit, baseY + (coilY - 6f) * unit),
                                strokeWidth = 1.6f * unit,
                                cap = StrokeCap.Round
                            )
                            coilY -= 14f
                        }
                        flamePath.reset()
                        flamePath.moveTo(cx - 16f * unit, baseY - 82f * unit)
                        flamePath.quadraticTo(cx, baseY - 76f * unit, cx + 16f * unit, baseY - 82f * unit)
                        drawPath(
                            path = flamePath,
                            color = Color(0xFFC89B54),
                            style = androidx.compose.ui.graphics.drawscope.Stroke(
                                width = 3.8f * unit,
                                cap = StrokeCap.Round
                            )
                        )
                        drawCircle(
                            color = Color(0xFFC89B54),
                            radius = 4.4f * unit,
                            center = Offset(cx, baseY - 102f * unit)
                        )
                    }
                }
            }

            // Localized "TUNNEL LIT" banner above the sword (real Compose Text for RU/EN/ZH/FA RTL)
            if (bannerAlpha > 0.03f) {
                Box(
                    modifier = Modifier
                        .offset(y = baseOffsetFromCenter - unitDp * 132f)
                        .width(unitDp * 224f)
                        .graphicsLayer { alpha = bannerAlpha }
                        .background(
                            Brush.horizontalGradient(
                                listOf(
                                    Color.Transparent,
                                    Color.Black.copy(alpha = 0.72f),
                                    Color.Transparent
                                )
                            )
                        )
                        .drawBehind {
                            val lineColor = Color(0xFFEAB308).copy(alpha = 0.55f)
                            drawLine(lineColor, Offset(size.width * 0.15f, 0f), Offset(size.width * 0.85f, 0f), 1.dp.toPx())
                            drawLine(lineColor, Offset(size.width * 0.15f, size.height), Offset(size.width * 0.85f, size.height), 1.dp.toPx())
                        }
                        .padding(vertical = 6.dp, horizontal = 8.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = strings.soulsBannerLit,
                        color = Color(0xFFEAB308),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Serif,
                        textAlign = TextAlign.Center
                    )
                }
            }

            // Standard button label strictly below the ash mound
            Text(
                text = label,
                color = when (state) {
                    ConnectVisualState.CONNECTED -> Color(0xFFFDE68A)
                    ConnectVisualState.ERROR -> Color(0xFFFCA5A5)
                    else -> Color(0xFFF0E6D2)
                },
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                fontFamily = FontFamily.Serif,
                modifier = Modifier
                    .offset(y = baseOffsetFromCenter + unitDp * 44f)
                    .graphicsLayer {
                        scaleX = scaleFactor
                        scaleY = scaleFactor
                    }
            )
        }
    }

    private fun DrawScope.drawFlameLayer(
        path: Path,
        cx: Float,
        baseY: Float,
        halfW: Float,
        height: Float,
        swayX: Float,
        color: Color
    ) {
        path.reset()
        path.moveTo(cx - halfW, baseY)
        path.quadraticTo(cx - halfW * 0.9f, baseY - height * 0.55f, cx + swayX, baseY - height)
        path.quadraticTo(cx + halfW * 0.9f, baseY - height * 0.55f, cx + halfW, baseY)
        path.close()
        drawPath(path = path, color = color)
    }
}
