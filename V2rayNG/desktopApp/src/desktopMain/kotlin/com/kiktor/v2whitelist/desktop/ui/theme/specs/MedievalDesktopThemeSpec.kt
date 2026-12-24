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
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.withTransform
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
import com.kiktor.v2whitelist.core.model.theme.MedievalSiegeSimulation
import com.kiktor.v2whitelist.desktop.ui.i18n.AppStrings
import com.kiktor.v2whitelist.desktop.ui.theme.DesktopThemeSpec
import kotlinx.coroutines.isActive
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Medieval Siege theme for Desktop (Jetpack Compose):
 * stone castle (intact) -> catapult siege (fire, smoke, shaking, cracks) -> ruins with VPN banner.
 * Shares [MedievalSiegeSimulation] from :core:model with Android.
 */
object MedievalDesktopThemeSpec : DesktopThemeSpec {
    override val theme: AppVisualTheme = AppVisualTheme.MEDIEVAL
    override fun title(strings: AppStrings): String = strings.visualThemeMedieval
    override val usesCustomBackdrop: Boolean = true
    override val usesCustomHero: Boolean = true

    override val colorScheme: ColorScheme = darkColorScheme(
        primary = Color(0xFFE5A93C),
        onPrimary = Color(0xFF1A1205),
        secondary = Color(0xFF8D321B),
        onSecondary = Color.White,
        tertiary = Color(0xFF4ADE80),
        background = Color(0xFF181412),
        onBackground = Color(0xFFF5EFE6),
        surface = Color(0xFF211B18),
        onSurface = Color(0xFFF5EFE6),
        surfaceVariant = Color(0xFF2D2520),
        onSurfaceVariant = Color(0xFFD4C3AE),
        outline = Color(0xFF78685B),
        error = Color(0xFFD32F2F),
        onError = Color.White
    )

    private class BackdropAnimState {
        var time: Float = 0f
        var siege: Float = 0f
        var victory: Float = 0f
    }

    @Composable
    override fun Backdrop(state: ConnectVisualState, modifier: Modifier) {
        val stateRef by rememberUpdatedState(state)
        val anim = remember { BackdropAnimState() }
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
                    anim.time += dtSec
                    val currentState = stateRef
                    anim.siege = MedievalSiegeSimulation.lerp(
                        anim.siege,
                        if (currentState == ConnectVisualState.CONNECTING) 1f else 0f,
                        (dtSec * 2.4f).coerceIn(0f, 1f)
                    )
                    anim.victory = MedievalSiegeSimulation.lerp(
                        anim.victory,
                        if (currentState == ConnectVisualState.CONNECTED) 1f else 0f,
                        (dtSec * 1.5f).coerceIn(0f, 1f)
                    )
                    frameTick = frameNanos
                }
            }
        }

        Canvas(modifier = modifier) {
            @Suppress("UNUSED_VARIABLE")
            val tick = frameTick
            val w = size.width
            val h = size.height

            val topR = MedievalSiegeSimulation.lerp(28f, 72f, anim.siege).roundToInt().coerceIn(0, 255)
            val topG = MedievalSiegeSimulation.lerp(27f, 26f, anim.siege).roundToInt().coerceIn(0, 255)
            val topB = MedievalSiegeSimulation.lerp(36f, 22f, anim.siege).roundToInt().coerceIn(0, 255)

            drawRect(
                brush = Brush.verticalGradient(
                    colors = listOf(Color(topR, topG, topB), Color(0xFF181412))
                )
            )

            val emberCount = if (stateRef == ConnectVisualState.DISCONNECTED) 7 else 20
            val isVictory = anim.victory > 0.5f
            for (i in 0 until emberCount) {
                val u = (anim.time * (0.08f + (i % 5) * 0.03f) + i * 0.37f) % 1f
                val x = ((i * 73.1f) % w) + sin(anim.time + i) * 12.dp.toPx()
                val y = h * (1f - u)
                val r = (1.5f + (i % 2)).dp.toPx()
                val alpha = if (isVictory) {
                    (1f - u) * 0.40f
                } else {
                    (1f - u) * 0.50f * max(0.2f, anim.siege)
                }
                val color = if (isVictory) Color(0xFFFDE047) else Color(0xFFF97316)
                drawCircle(
                    color = color.copy(alpha = alpha.coerceIn(0f, 1f)),
                    radius = r,
                    center = Offset(x, y)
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

        val sim = remember { MedievalSiegeSimulation() }
        val path = remember { Path() }
        val pressBounce = remember { FloatArray(1) }
        val textMeasurer = rememberTextMeasurer()
        val bannerTextLayout = remember(textMeasurer) {
            textMeasurer.measure(
                text = "VPN",
                style = TextStyle(
                    color = Color(0xFFFEF08A),
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Bold
                )
            )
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
                    pressBounce[0] = MedievalSiegeSimulation.lerp(
                        pressBounce[0],
                        if (pressedRef) 1f else 0f,
                        (dtSec * 14f).coerceIn(0f, 1f)
                    )
                    frameTick = frameNanos
                }
            }
        }

        val scaleFactor = 1f - pressBounce[0] * 0.04f

        Box(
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
            Canvas(modifier = Modifier.fillMaxSize()) {
                @Suppress("UNUSED_VARIABLE")
                val tick = frameTick
                val w = size.width
                val h = size.height
                val sceneScale = min(
                    w / MedievalSiegeSimulation.SCENE_WIDTH,
                    h / MedievalSiegeSimulation.SCENE_HEIGHT
                )
                val offsetX = (w - MedievalSiegeSimulation.SCENE_WIDTH * sceneScale) * 0.5f
                val offsetY = (h - MedievalSiegeSimulation.SCENE_HEIGHT * sceneScale) * 0.5f

                val cx = MedievalSiegeSimulation.CENTER_X + sim.shakeOffsetX
                val gy = MedievalSiegeSimulation.GROUND_Y
                val dmg = sim.damage

                withTransform({
                    translate(left = offsetX, top = offsetY)
                    scale(scaleX = sceneScale, scaleY = sceneScale, pivot = Offset.Zero)
                    scale(
                        scaleX = scaleFactor,
                        scaleY = scaleFactor,
                        pivot = Offset(
                            MedievalSiegeSimulation.SCENE_WIDTH * 0.5f,
                            MedievalSiegeSimulation.SCENE_HEIGHT * 0.5f
                        )
                    )
                }) {
                    // Victory rays behind ruined castle
                    if (sim.victory > 0.02f) {
                        val rayAlpha = (0.18f * sim.victory).coerceIn(0f, 1f)
                        val rayBrush = Brush.verticalGradient(
                            colors = listOf(Color(0xFFFDE047).copy(alpha = rayAlpha), Color.Transparent),
                            startY = -145f,
                            endY = 70f
                        )
                        withTransform({ translate(left = cx, top = gy - 75f) }) {
                            for (i in -2..2) {
                                withTransform({ rotate(degrees = i * 9.2f, pivot = Offset.Zero) }) {
                                    path.reset()
                                    path.moveTo(-12f, -145f)
                                    path.lineTo(12f, -145f)
                                    path.lineTo(36f, 70f)
                                    path.lineTo(-36f, 70f)
                                    path.close()
                                    drawPath(path = path, brush = rayBrush)
                                }
                            }
                        }
                    }

                    // Ground mound
                    drawOval(
                        color = Color(0xFF3B312A),
                        topLeft = Offset(cx - 122f, gy - 8f),
                        size = Size(244f, 32f)
                    )

                    // Three castle towers
                    drawTower(path, cx - 32f, 64f, 132f, 0.36f, 0.8f, gy, dmg, sim.siege)
                    drawTower(path, cx - 90f, 40f, 100f, 0.28f, -1f, gy, dmg, sim.siege)
                    drawTower(path, cx + 50f, 40f, 100f, 0.44f, 1f, gy, dmg, sim.siege)

                    // Curtain wall
                    val wallHeight = 60f * (1f - dmg * 0.28f)
                    drawRect(
                        color = Color(0xFF5D554D),
                        topLeft = Offset(cx - 56f, gy - wallHeight),
                        size = Size(112f, wallHeight)
                    )

                    // Arched gate
                    path.reset()
                    path.moveTo(cx - 16f, gy)
                    path.lineTo(cx - 16f, gy - 26f)
                    path.arcTo(
                        rect = Rect(cx - 16f, gy - 42f, cx + 16f, gy - 10f),
                        startAngleDegrees = 180f,
                        sweepAngleDegrees = 180f,
                        forceMoveTo = false
                    )
                    path.lineTo(cx + 16f, gy)
                    path.close()
                    drawPath(path = path, color = Color(0xFF1B1512))

                    if (dmg >= 0.55f) {
                        drawPath(
                            path = path,
                            brush = Brush.radialGradient(
                                colors = listOf(
                                    Color(0xFFFDE047).copy(alpha = (0.85f * sim.victory).coerceIn(0f, 1f)),
                                    Color.Transparent
                                ),
                                center = Offset(cx, gy - 14f),
                                radius = 20f
                            )
                        )
                    } else {
                        var gx = -10f
                        while (gx <= 10f) {
                            drawLine(
                                color = Color(0xFF78716C),
                                start = Offset(cx + gx, gy - 36f),
                                end = Offset(cx + gx, gy),
                                strokeWidth = 2f
                            )
                            gx += 5f
                        }
                    }

                    // Victory banner with decorative "VPN" emblem
                    if (sim.victory > 0.03f) {
                        val poleHeight = 42f * sim.victory
                        val baseY = gy - wallHeight
                        val wave = sin(sim.time * 4.5f) * 3.5f

                        drawLine(
                            color = Color(0xFFD4A373),
                            start = Offset(cx, baseY),
                            end = Offset(cx, baseY - poleHeight),
                            strokeWidth = 2.5f
                        )

                        path.reset()
                        path.moveTo(cx, baseY - poleHeight)
                        path.lineTo(cx + 38f, baseY - poleHeight + 4f + wave)
                        path.lineTo(cx + 32f, baseY - poleHeight + 13f + wave)
                        path.lineTo(cx + 38f, baseY - poleHeight + 21f + wave)
                        path.lineTo(cx, baseY - poleHeight + 21f)
                        path.close()
                        drawPath(path = path, color = Color(0xFF16A34A))

                        drawText(
                            textLayoutResult = bannerTextLayout,
                            topLeft = Offset(cx + 7f, baseY - poleHeight + 5f + wave * 0.4f)
                        )
                    }

                    // Smoke particles
                    for (sm in sim.smoke) {
                        val alpha = MedievalSiegeSimulation.clamp01(sm.life / sm.maxLife) * 0.28f
                        drawCircle(
                            color = Color(0xFFB4AFAE).copy(alpha = alpha),
                            radius = sm.radius,
                            center = Offset(sm.x, sm.y)
                        )
                    }

                    // Catapult projectiles
                    for (p in sim.projectiles) {
                        drawCircle(
                            color = Color(0xFFFEF08A),
                            radius = 4.5f,
                            center = Offset(p.currentX(), p.currentY())
                        )
                    }

                    // Impact sparks
                    for (sp in sim.sparks) {
                        val alpha = MedievalSiegeSimulation.clamp01(sp.life * 2f)
                        drawCircle(
                            color = (if (sp.isOrange) Color(0xFFF97316) else Color(0xFFFDE047)).copy(alpha = alpha),
                            radius = 2.3f,
                            center = Offset(sp.x, sp.y)
                        )
                    }
                }
            }

            // Standard button label below the castle
            Text(
                text = label,
                color = when (state) {
                    ConnectVisualState.CONNECTED -> Color(0xFFFEF08A)
                    ConnectVisualState.ERROR -> Color(0xFFFDE68A)
                    else -> Color(0xFFF5EFE6)
                },
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Serif,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 10.dp)
                    .graphicsLayer {
                        scaleX = scaleFactor
                        scaleY = scaleFactor
                    }
            )
        }
    }

    private fun DrawScope.drawTower(
        path: Path,
        x: Float,
        tw: Float,
        fullHeight: Float,
        damageFactor: Float,
        roofSkew: Float,
        gy: Float,
        dmg: Float,
        siege: Float
    ) {
        val hc = fullHeight * (1f - dmg * damageFactor)
        val ty = gy - hc

        drawRect(color = Color(0xFF6B625A), topLeft = Offset(x, ty), size = Size(tw, hc))
        drawRect(color = Color(0xFF8B8076), topLeft = Offset(x, ty), size = Size(6f, hc))
        drawRect(color = Color(0xFF4B4540), topLeft = Offset(x + tw - 6f, ty), size = Size(6f, hc))

        val cnt = max(3, (tw / 12f).roundToInt())
        val bw = tw / (cnt * 1.45f)
        for (i in 0 until cnt) {
            val fl = MedievalSiegeSimulation.clamp01((dmg - (0.25f + (i % 3) * 0.25f)) * 2.8f)
            drawRect(
                color = Color(0xFF8B8076).copy(alpha = (1f - fl * 0.7f).coerceIn(0f, 1f)),
                topLeft = Offset(x + i * (tw / cnt) + 1f, ty - 8f + fl * 18f),
                size = Size(bw, 10f)
            )
        }

        drawRect(
            color = if (siege > 0.15f) Color(0xFFF97316) else Color(0xFF1E1A18),
            topLeft = Offset(x + tw * 0.5f - 3f, ty + 20f),
            size = Size(6f, 13f)
        )

        if (dmg < 0.85f) {
            val roofAlpha = MedievalSiegeSimulation.clamp01(1f - dmg * 1.35f)
            withTransform({
                translate(left = x + tw * 0.5f, top = ty - 6f)
                rotate(degrees = dmg * roofSkew * 25.8f, pivot = Offset.Zero)
            }) {
                path.reset()
                path.moveTo(-tw * 0.5f - 3f, 0f)
                path.lineTo(0f, -26f)
                path.lineTo(tw * 0.5f + 3f, 0f)
                path.close()
                drawPath(path = path, color = Color(0xFF7C2D12).copy(alpha = roofAlpha))
            }
        }
    }
}
