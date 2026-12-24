package com.kiktor.v2whitelist.desktop.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kiktor.v2whitelist.core.model.theme.AppVisualTheme
import com.kiktor.v2whitelist.desktop.state.DesktopAppState
import com.kiktor.v2whitelist.desktop.ui.i18n.LocalAppStrings
import com.kiktor.v2whitelist.desktop.ui.theme.*

@Composable
fun AppearanceScreen(
    state: DesktopAppState,
    modifier: Modifier = Modifier
) {
    val strings = LocalAppStrings.current
    val visualTheme by state.visualTheme.collectAsState()
    val themeMode by state.themeMode.collectAsState()
    val themePalette by state.themePalette.collectAsState()
    val isAmoled by state.pureBlackAmoled.collectAsState()
    val appLanguage by state.appLanguage.collectAsState()
    val meshEnabled by state.meshGradientEnabled.collectAsState()
    val meshMode by state.meshGradientMode.collectAsState()

    val themeSpec = remember(visualTheme) { DesktopThemeRegistry.get(visualTheme) }
    val isTransparentBg = meshEnabled || themeSpec.usesCustomBackdrop
    val isCustomTheme = visualTheme.isCustom
    val classicControlsEnabled = !isCustomTheme

    val scrollState = rememberScrollState()

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(if (isTransparentBg) Color.Transparent else MaterialTheme.colorScheme.background)
            .padding(24.dp)
            .verticalScroll(scrollState)
    ) {
        // Заголовок
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Palette, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(24.dp))
            Spacer(Modifier.width(10.dp))
            Text(
                text = strings.appearanceTitle,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onBackground
            )
        }
        Text(
            text = strings.appearanceSubtitle,
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 2.dp)
        )

        Spacer(Modifier.height(20.dp))

        // 0. Стиль оформления (глобальные визуальные темы)
        AppearanceCard(title = strings.visualThemeCardTitle, meshEnabled = isTransparentBg) {
            Text(
                text = strings.visualThemeCardDesc,
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DesktopThemeRegistry.availableThemes().forEach { themeOption ->
                    val label = when (themeOption) {
                        AppVisualTheme.CLASSIC -> strings.visualThemeClassic
                        AppVisualTheme.NEW_YEAR -> strings.visualThemeNewYear
                        else -> themeOption.id
                    }
                    OptionChip(
                        label = label,
                        selected = visualTheme == themeOption,
                        onClick = { state.setVisualTheme(themeOption) }
                    )
                }
            }
        }

        Spacer(Modifier.height(16.dp))

        // 1. Тема интерфейса: Как в системе (авто), светлая, темная
        AppearanceCard(title = strings.themeCardTitle, meshEnabled = isTransparentBg) {
            Text(
                text = if (isCustomTheme) strings.visualThemeClassicOnlyHint else strings.themeCardDesc,
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OptionChip(
                    label = strings.themeSystem,
                    selected = themeMode.equals("SYSTEM", ignoreCase = true),
                    enabled = classicControlsEnabled,
                    onClick = { state.setThemeMode("SYSTEM") }
                )
                OptionChip(
                    label = strings.themeLight,
                    selected = themeMode.equals("LIGHT", ignoreCase = true),
                    enabled = classicControlsEnabled,
                    onClick = { state.setThemeMode("LIGHT") }
                )
                OptionChip(
                    label = strings.themeDark,
                    selected = themeMode.equals("DARK", ignoreCase = true),
                    enabled = classicControlsEnabled,
                    onClick = { state.setThemeMode("DARK") }
                )
            }
        }

        Spacer(Modifier.height(16.dp))

        // 2. Цветовая палитра: настраиваемый акцент вместо Material You
        AppearanceCard(title = strings.paletteCardTitle, meshEnabled = isTransparentBg) {
            Text(
                text = if (isCustomTheme) strings.visualThemeClassicOnlyHint else strings.paletteCardDesc,
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                ColorPaletteOption(name = "Cyan", color = AccentCyan, selected = themePalette == "CYAN", enabled = classicControlsEnabled, onClick = { state.setThemePalette("CYAN") })
                ColorPaletteOption(name = "Blue", color = AccentBlue, selected = themePalette == "BLUE", enabled = classicControlsEnabled, onClick = { state.setThemePalette("BLUE") })
                ColorPaletteOption(name = "Mint", color = AccentMint, selected = themePalette == "MINT", enabled = classicControlsEnabled, onClick = { state.setThemePalette("MINT") })
                ColorPaletteOption(name = "Purple", color = AccentPurple, selected = themePalette == "PURPLE", enabled = classicControlsEnabled, onClick = { state.setThemePalette("PURPLE") })
                ColorPaletteOption(name = "Amber", color = AccentAmber, selected = themePalette == "AMBER", enabled = classicControlsEnabled, onClick = { state.setThemePalette("AMBER") })
                ColorPaletteOption(name = "Rose", color = AccentRose, selected = themePalette == "ROSE", enabled = classicControlsEnabled, onClick = { state.setThemePalette("ROSE") })
            }
        }

        Spacer(Modifier.height(16.dp))

        // 3. Чистый черный (AMOLED)
        AppearanceCard(title = strings.amoledCardTitle, meshEnabled = isTransparentBg) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 16.dp)) {
                    Text(
                        text = strings.amoledSwitchTitle,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = if (isCustomTheme) strings.visualThemeClassicOnlyHint else strings.amoledSwitchDesc,
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 2.dp)
                    )
                }
                Switch(
                    checked = isAmoled,
                    enabled = classicControlsEnabled,
                    onCheckedChange = { state.setPureBlackAmoled(it) }
                )
            }
        }

        Spacer(Modifier.height(16.dp))

        // 4. Язык
        AppearanceCard(title = strings.languageCardTitle, meshEnabled = isTransparentBg) {
            Text(
                text = strings.languageCardDesc,
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OptionChip(label = strings.langSystem, selected = appLanguage == "SYSTEM", onClick = { state.setAppLanguage("SYSTEM") })
                OptionChip(label = "Русский", selected = appLanguage == "RU", onClick = { state.setAppLanguage("RU") })
                OptionChip(label = "English", selected = appLanguage == "EN", onClick = { state.setAppLanguage("EN") })
                OptionChip(label = "فارسی (Farsi)", selected = appLanguage == "FA", onClick = { state.setAppLanguage("FA") })
                OptionChip(label = "简体中文", selected = appLanguage == "ZH", onClick = { state.setAppLanguage("ZH") })
            }
        }

        Spacer(Modifier.height(16.dp))

        // 5. Градиентные фоны (Mesh)
        AppearanceCard(title = strings.meshCardTitle, meshEnabled = isTransparentBg) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 16.dp)) {
                    Text(
                        text = strings.meshSwitchTitle,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = if (isCustomTheme) strings.visualThemeClassicOnlyHint else strings.meshSwitchDesc,
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 2.dp)
                    )
                }
                Switch(
                    checked = meshEnabled,
                    enabled = classicControlsEnabled,
                    onCheckedChange = { state.setMeshGradientEnabled(it) }
                )
            }

            if (meshEnabled && classicControlsEnabled) {
                Spacer(Modifier.height(12.dp))
                HorizontalDivider(color = MaterialTheme.colorScheme.outline)
                Spacer(Modifier.height(12.dp))
                Text(
                    text = strings.meshModeLabel,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OptionChip(
                        label = strings.meshModeStatic,
                        selected = meshMode.equals("STATIC", ignoreCase = true),
                        onClick = { state.setMeshGradientMode("STATIC") }
                    )
                    OptionChip(
                        label = strings.meshModeBreathing,
                        selected = meshMode.equals("BREATHING", ignoreCase = true),
                        onClick = { state.setMeshGradientMode("BREATHING") }
                    )
                    OptionChip(
                        label = strings.meshModeReactive,
                        selected = meshMode.equals("REACTIVE", ignoreCase = true),
                        onClick = { state.setMeshGradientMode("REACTIVE") }
                    )
                }
            }
        }

        Spacer(Modifier.height(16.dp))

        // 6. Отображение статуса подписок на главном экране
        val showStaleness by state.subShowStalenessStatus.collectAsState()
        val staleMode by state.subStaleMode.collectAsState()
        val staleTimeoutMin by state.subStaleTimeoutMinutes.collectAsState()
        val showFailed by state.subShowFailedStatus.collectAsState()
        val showElapsed by state.subShowElapsedTime.collectAsState()
        var timeoutInput by remember(staleTimeoutMin) { mutableStateOf(staleTimeoutMin.toString()) }

        AppearanceCard(title = strings.subStatusCardTitle, meshEnabled = isTransparentBg) {
            Text(
                text = strings.subStatusCardDesc,
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(10.dp))

            AppearanceSwitchRow(
                title = strings.subShowStalenessTitle,
                desc = strings.subShowStalenessDesc,
                checked = showStaleness,
                onCheckedChange = { state.setSubShowStalenessStatus(it) }
            )

            if (showStaleness) {
                Spacer(Modifier.height(10.dp))
                Text(
                    text = strings.subStaleModeLabel,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OptionChip(
                        label = strings.subStaleModeCalendarHour,
                        selected = staleMode == com.kiktor.v2whitelist.core.subscription.status.SubStaleMode.CALENDAR_HOUR,
                        onClick = {
                            state.setSubStaleMode(com.kiktor.v2whitelist.core.subscription.status.SubStaleMode.CALENDAR_HOUR)
                        }
                    )
                    OptionChip(
                        label = strings.subStaleModeRelative,
                        selected = staleMode == com.kiktor.v2whitelist.core.subscription.status.SubStaleMode.RELATIVE,
                        onClick = {
                            state.setSubStaleMode(com.kiktor.v2whitelist.core.subscription.status.SubStaleMode.RELATIVE)
                        }
                    )
                }

                if (staleMode == com.kiktor.v2whitelist.core.subscription.status.SubStaleMode.RELATIVE) {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = strings.subStaleTimeoutLabel,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(6.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        listOf(15, 30, 60, 180, 360, 1440).forEach { mins ->
                            val label = if (mins < 60) "$mins м" else "${mins / 60} ч"
                            OptionChip(
                                label = label,
                                selected = staleTimeoutMin == mins,
                                onClick = { state.setSubStaleTimeoutMinutes(mins) }
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = timeoutInput,
                        onValueChange = { raw ->
                            val digits = raw.filter { it.isDigit() }
                            timeoutInput = digits
                            digits.toIntOrNull()?.takeIf { it > 0 }?.let {
                                state.setSubStaleTimeoutMinutes(it)
                            }
                        },
                        label = { Text(strings.subStaleTimeoutLabel) },
                        singleLine = true,
                        modifier = Modifier.width(220.dp)
                    )
                }
            }

            Spacer(Modifier.height(10.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outline)
            Spacer(Modifier.height(10.dp))

            AppearanceSwitchRow(
                title = strings.subShowFailedTitle,
                desc = strings.subShowFailedDesc,
                checked = showFailed,
                onCheckedChange = { state.setSubShowFailedStatus(it) }
            )

            Spacer(Modifier.height(8.dp))

            AppearanceSwitchRow(
                title = strings.subShowElapsedTitle,
                desc = strings.subShowElapsedDesc,
                checked = showElapsed,
                onCheckedChange = { state.setSubShowElapsedTime(it) }
            )
        }
    }
}

@Composable
private fun AppearanceSwitchRow(
    title: String,
    desc: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 16.dp)) {
            Text(
                text = title,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = desc,
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 2.dp)
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange
        )
    }
}

@Composable
private fun AppearanceCard(
    title: String,
    meshEnabled: Boolean = false,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = if (meshEnabled) 0.82f else 1f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(18.dp)) {
            Text(
                text = title,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(Modifier.height(10.dp))
            content()
        }
    }
}

@Composable
private fun OptionChip(
    label: String,
    selected: Boolean,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            1.dp,
            if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
        ),
        modifier = Modifier
            .alpha(if (enabled) 1f else 0.45f)
            .clickable(enabled = enabled) { onClick() }
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
        )
    }
}

@Composable
private fun ColorPaletteOption(
    name: String,
    color: Color,
    selected: Boolean,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .alpha(if (enabled) 1f else 0.45f)
            .clickable(enabled = enabled) { onClick() }
            .padding(4.dp)
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(CircleShape)
                .background(color)
                .then(
                    if (selected) Modifier.clip(CircleShape).background(Color.White.copy(alpha = 0.2f))
                    else Modifier
                ),
            contentAlignment = Alignment.Center
        ) {
            if (selected) {
                Box(
                    modifier = Modifier
                        .size(12.dp)
                        .clip(CircleShape)
                        .background(Color.White)
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = name,
            fontSize = 11.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
