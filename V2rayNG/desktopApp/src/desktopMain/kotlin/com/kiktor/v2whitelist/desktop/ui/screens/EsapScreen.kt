package com.kiktor.v2whitelist.desktop.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.HelpOutline
import androidx.compose.material.icons.filled.Insights
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kiktor.v2whitelist.core.domain.esap.EsapEntityStats
import com.kiktor.v2whitelist.core.domain.esap.EsapExplainer
import com.kiktor.v2whitelist.core.domain.esap.EsapLocale
import com.kiktor.v2whitelist.core.domain.esap.EsapMode
import com.kiktor.v2whitelist.core.domain.esap.EsapNetworkContext
import com.kiktor.v2whitelist.core.domain.esap.EsapReport
import com.kiktor.v2whitelist.core.domain.esap.EsapScoreBreakdown
import com.kiktor.v2whitelist.core.domain.esap.EsapScorer
import com.kiktor.v2whitelist.desktop.state.DesktopAppState
import com.kiktor.v2whitelist.desktop.ui.i18n.LocalAppStrings
import com.kiktor.v2whitelist.desktop.ui.theme.AccentAmber
import com.kiktor.v2whitelist.desktop.ui.theme.AccentMint
import com.kiktor.v2whitelist.desktop.ui.theme.AccentRed
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun EsapScreen(state: DesktopAppState) {
    val strings = LocalAppStrings.current
    val esapState by state.esapState.collectAsState()
    val appLanguage by state.appLanguage.collectAsState()
    val meshEnabled by state.meshGradientEnabled.collectAsState()
    val esapLocale = remember(appLanguage) {
        val tag = if (appLanguage.equals("SYSTEM", ignoreCase = true)) {
            Locale.getDefault().language
        } else {
            appLanguage
        }
        EsapLocale.fromLanguageTag(tag)
    }

    var selectedContext by remember {
        mutableStateOf(
            if (state.networkStatus.value == 1) EsapNetworkContext.WHITELIST else EsapNetworkContext.BLACKLIST
        )
    }
    var selectedMode by remember { mutableStateOf(EsapMode.STANDARD) }
    var showHelpDialog by remember { mutableStateOf(false) }
    var showClearDialog by remember { mutableStateOf(false) }
    var expandedReportIds by remember { mutableStateOf<Set<String>>(emptySet()) }

    val bucket = remember(esapState, selectedContext) {
        esapState.bucketFor(selectedContext)
    }

    val rankedSubscriptions = remember(bucket, selectedMode) {
        bucket.subscriptions.values
            .map { it to EsapScorer.score(it, selectedMode) }
            .sortedByDescending { it.second.totalScore }
    }

    val rankedLocations = remember(bucket, selectedMode) {
        bucket.globalTags.values
            .map { it to EsapScorer.score(it, selectedMode) }
            .sortedByDescending { it.second.totalScore }
            .take(15)
    }

    val rankedSnis = remember(bucket, selectedMode) {
        bucket.snis.values
            .map { it to EsapScorer.score(it, selectedMode) }
            .sortedByDescending { it.second.totalScore }
            .take(15)
    }

    val filteredReports = remember(esapState.reports, selectedContext) {
        esapState.reports.filter { it.networkContext == selectedContext }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(if (meshEnabled) Color.Transparent else MaterialTheme.colorScheme.background)
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Заголовок + кнопки справки и сброса
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 16.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        Icons.Default.Insights,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(26.dp)
                    )
                    Text(
                        text = strings.esapTitle,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = strings.esapSubtitle,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { showHelpDialog = true }) {
                    Icon(Icons.Default.HelpOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(strings.esapHelpTitle, fontSize = 12.sp)
                }
                OutlinedButton(
                    onClick = { showClearDialog = true },
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = AccentRed)
                ) {
                    Icon(Icons.Default.DeleteOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(strings.esapClearBtn, fontSize = 12.sp)
                }
            }
        }

        // Панель фильтров: БС/ЧС + Режим
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                EsapFilterChip(
                    label = strings.esapContextWl,
                    selected = selectedContext == EsapNetworkContext.WHITELIST,
                    onClick = { selectedContext = EsapNetworkContext.WHITELIST }
                )
                EsapFilterChip(
                    label = strings.esapContextBl,
                    selected = selectedContext == EsapNetworkContext.BLACKLIST,
                    onClick = { selectedContext = EsapNetworkContext.BLACKLIST }
                )
            }

            Spacer(Modifier.width(8.dp))

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                EsapFilterChip(
                    label = strings.esapModeStandard,
                    selected = selectedMode == EsapMode.STANDARD,
                    onClick = { selectedMode = EsapMode.STANDARD }
                )
                EsapFilterChip(
                    label = strings.esapModeServices,
                    selected = selectedMode == EsapMode.SERVICES,
                    onClick = { selectedMode = EsapMode.SERVICES }
                )
                EsapFilterChip(
                    label = strings.esapModeExitNode,
                    selected = selectedMode == EsapMode.EXIT_NODE,
                    onClick = { selectedMode = EsapMode.EXIT_NODE }
                )
            }
        }

        if (rankedSubscriptions.isEmpty() && filteredReports.isEmpty()) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Box(modifier = Modifier.padding(32.dp), contentAlignment = Alignment.Center) {
                    Text(
                        text = strings.esapEmptyState,
                        fontSize = 14.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // 1. Рейтинг подписок + объяснитель
                item {
                    EsapChartCard(title = strings.esapSectionSubscriptions) {
                        if (rankedSubscriptions.isEmpty()) {
                            Text(strings.esapEmptySection, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        } else {
                            rankedSubscriptions.forEach { (stats, breakdown) ->
                                EsapEntityBarRow(
                                    title = stats.displayName,
                                    stats = stats,
                                    breakdown = breakdown,
                                    mode = selectedMode,
                                    explanation = EsapExplainer.explainEntity(stats, breakdown, selectedMode, esapLocale),
                                    samplesLabel = strings.esapCheckedCountLabel
                                )
                            }
                        }
                    }
                }

                // 2. Локации / regex-теги и SNI рядом
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        Box(modifier = Modifier.weight(1f)) {
                            EsapChartCard(title = strings.esapSectionLocations) {
                                if (rankedLocations.isEmpty()) {
                                    Text(strings.esapEmptySection, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                } else {
                                    rankedLocations.forEach { (stats, breakdown) ->
                                        EsapEntityBarRow(
                                            title = stats.displayName,
                                            stats = stats,
                                            breakdown = breakdown,
                                            mode = selectedMode,
                                            explanation = null,
                                            samplesLabel = strings.esapCheckedCountLabel
                                        )
                                    }
                                }
                            }
                        }

                        Box(modifier = Modifier.weight(1f)) {
                            EsapChartCard(title = strings.esapSectionSni) {
                                if (rankedSnis.isEmpty()) {
                                    Text(strings.esapEmptySection, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                } else {
                                    rankedSnis.forEach { (stats, breakdown) ->
                                        EsapEntityBarRow(
                                            title = stats.displayName,
                                            stats = stats,
                                            breakdown = breakdown,
                                            mode = selectedMode,
                                            explanation = null,
                                            samplesLabel = strings.esapCheckedCountLabel
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // 3. История отчётов
                item {
                    Text(
                        text = strings.esapSectionReports,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                }

                if (filteredReports.isEmpty()) {
                    item {
                        Text(
                            text = strings.esapEmptySection,
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else {
                    items(filteredReports, key = { it.id }) { report ->
                        val isExpanded = expandedReportIds.contains(report.id)
                        EsapReportCard(
                            report = report,
                            locale = esapLocale,
                            expanded = isExpanded,
                            onToggle = {
                                expandedReportIds = if (isExpanded) {
                                    expandedReportIds - report.id
                                } else {
                                    expandedReportIds + report.id
                                }
                            }
                        )
                    }
                }
            }
        }
    }

    if (showHelpDialog) {
        AlertDialog(
            onDismissRequest = { showHelpDialog = false },
            title = { Text(strings.esapHelpTitle, fontWeight = FontWeight.Bold) },
            text = { Text(strings.esapHelpBody, fontSize = 13.sp, lineHeight = 19.sp) },
            confirmButton = {
                TextButton(onClick = { showHelpDialog = false }) {
                    Text(strings.close)
                }
            }
        )
    }

    if (showClearDialog) {
        AlertDialog(
            onDismissRequest = { showClearDialog = false },
            title = { Text(strings.esapClearConfirmTitle, fontWeight = FontWeight.Bold) },
            text = { Text(strings.esapClearConfirmDesc, fontSize = 13.sp) },
            confirmButton = {
                TextButton(
                    onClick = {
                        state.clearEsapHistory()
                        showClearDialog = false
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = AccentRed)
                ) {
                    Text(strings.clear, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearDialog = false }) {
                    Text(strings.cancel)
                }
            }
        )
    }
}

@Composable
private fun EsapFilterChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.16f) else MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline),
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
        )
    }
}

@Composable
private fun EsapChartCard(
    title: String,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = title,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )
            content()
        }
    }
}

@Composable
private fun EsapEntityBarRow(
    title: String,
    stats: EsapEntityStats,
    breakdown: EsapScoreBreakdown,
    mode: EsapMode,
    explanation: String?,
    samplesLabel: String
) {
    val scoreInt = breakdown.totalScore.roundToInt().coerceIn(0, 100)
    val barColor: Color = when {
        scoreInt >= 70 -> AccentMint
        scoreInt >= 45 -> AccentAmber
        else -> AccentRed
    }
    val alivePart = breakdown.aliveRate?.let { " • ${(it * 100.0).roundToInt()}%" } ?: ""
    val extraBadge = when {
        mode == EsapMode.SERVICES && breakdown.serviceRate != null ->
            " | SVC ${(breakdown.serviceRate!! * 100.0).roundToInt()}%"
        mode == EsapMode.EXIT_NODE && breakdown.exitNodeRate != null ->
            " | EXIT ${(breakdown.exitNodeRate!! * 100.0).roundToInt()}%"
        breakdown.avgSpeedMbps != null ->
            " | ${EsapExplainer.formatOneDecimal(breakdown.avgSpeedMbps!!)} Mbps"
        else -> ""
    }

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = title,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(end = 8.dp)
            )
            Text(
                text = "$scoreInt/100$alivePart$extraBadge • $samplesLabel: ${stats.totalSamplesSeen}",
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = barColor
            )
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(8.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth((scoreInt / 100f).coerceIn(0.03f, 1f))
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(4.dp))
                    .background(barColor)
            )
        }

        if (!explanation.isNullOrBlank()) {
            Text(
                text = explanation,
                fontSize = 11.sp,
                lineHeight = 15.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun EsapReportCard(
    report: EsapReport,
    locale: EsapLocale,
    expanded: Boolean,
    onToggle: () -> Unit
) {
    val dateStr = remember(report.timestampMs) {
        SimpleDateFormat("dd.MM HH:mm:ss", Locale.getDefault()).format(Date(report.timestampMs))
    }
    val title = "${EsapExplainer.sourceLabel(report.source, locale)} • ${EsapExplainer.contextLabel(report.networkContext, locale)} • ${EsapExplainer.modeLabel(report.mode, locale)}"

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onToggle)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "$dateStr • ${report.totalAlive}/${report.totalChecked}" +
                            (report.topSubscriptionName?.let { " • Top: $it" } ?: ""),
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Icon(
                    imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            AnimatedVisibility(visible = expanded) {
                Column(
                    modifier = Modifier.padding(top = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))
                    Text(
                        text = EsapExplainer.explainReport(report, locale),
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
        }
    }
}
