package com.kiktor.v2whitelist.desktop.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kiktor.v2whitelist.core.model.logger.NetworkAuditRoute
import com.kiktor.v2whitelist.core.model.logger.NetworkAuditStatus
import com.kiktor.v2whitelist.core.model.logger.ServiceNetworkAuditLog
import com.kiktor.v2whitelist.core.model.network.ExitIpPolicy
import com.kiktor.v2whitelist.core.model.network.NetworkActivityPreset
import com.kiktor.v2whitelist.core.model.network.ServiceRoutePolicy
import com.kiktor.v2whitelist.core.model.network.WinTunSelfTestPolicy
import com.kiktor.v2whitelist.desktop.state.DesktopAppState
import com.kiktor.v2whitelist.desktop.ui.i18n.LocalAppStrings
import com.kiktor.v2whitelist.desktop.ui.i18n.NetworkControlStrings
import com.kiktor.v2whitelist.desktop.ui.theme.AccentAmber
import com.kiktor.v2whitelist.desktop.ui.theme.AccentMint
import com.kiktor.v2whitelist.desktop.ui.theme.AccentRed

private enum class DesktopNetworkSubTab { SETTINGS, AUDIT_LOG }
private enum class DesktopAuditFilter { ALL, DIRECT, VPN, BLOCKED, ERRORS }

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NetworkControlSection(
    state: DesktopAppState,
    onBack: () -> Unit
) {
    val nc = LocalAppStrings.current.networkControl
    val policy by state.networkPolicy.collectAsState()
    val disclaimerAccepted by state.networkControlDisclaimerAccepted.collectAsState()
    val auditEntries by ServiceNetworkAuditLog.entries.collectAsState()

    var subTab by remember { mutableStateOf(DesktopNetworkSubTab.SETTINGS) }
    var auditFilter by remember { mutableStateOf(DesktopAuditFilter.ALL) }
    var copiedNotice by remember { mutableStateOf(false) }

    LaunchedEffect(copiedNotice) {
        if (copiedNotice) {
            kotlinx.coroutines.delay(2000L)
            copiedNotice = false
        }
    }

    if (!disclaimerAccepted) {
        AlertDialog(
            onDismissRequest = onBack,
            icon = { Icon(Icons.Default.Warning, contentDescription = null, tint = AccentAmber) },
            title = { Text(nc.disclaimerTitle, fontWeight = FontWeight.Bold) },
            text = { Text(nc.disclaimerMsg, fontSize = 13.sp) },
            confirmButton = {
                Button(onClick = { state.acceptNetworkControlDisclaimer() }) {
                    Text(nc.disclaimerAccept)
                }
            },
            dismissButton = {
                TextButton(onClick = onBack) {
                    Text(nc.disclaimerCancel)
                }
            }
        )
    }

    Row(
        modifier = Modifier.fillMaxWidth().padding(bottom = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        FilterChip(
            selected = subTab == DesktopNetworkSubTab.SETTINGS,
            onClick = { subTab = DesktopNetworkSubTab.SETTINGS },
            label = { Text(nc.tabSettings) },
            leadingIcon = { Icon(Icons.Default.Tune, null, modifier = Modifier.size(16.dp)) }
        )
        FilterChip(
            selected = subTab == DesktopNetworkSubTab.AUDIT_LOG,
            onClick = { subTab = DesktopNetworkSubTab.AUDIT_LOG },
            label = { Text(nc.tabAuditLog(auditEntries.size)) },
            leadingIcon = { Icon(Icons.Default.ReceiptLong, null, modifier = Modifier.size(16.dp)) }
        )
    }

    if (subTab == DesktopNetworkSubTab.AUDIT_LOG) {
        SettingsCard(
            title = nc.logTitle,
            icon = Icons.Default.ReceiptLong,
            description = nc.logDesc(ServiceNetworkAuditLog.MAX_ENTRIES)
        ) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                val filterLabels = listOf(
                    DesktopAuditFilter.ALL to nc.logFilterAll,
                    DesktopAuditFilter.DIRECT to nc.logFilterDirect,
                    DesktopAuditFilter.VPN to nc.logFilterVpn,
                    DesktopAuditFilter.BLOCKED to nc.logFilterBlocked,
                    DesktopAuditFilter.ERRORS to nc.logFilterErrors
                )
                filterLabels.forEach { (f, label) ->
                    SettingsChip(
                        label = label,
                        selected = auditFilter == f,
                        onClick = { auditFilter = f }
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(
                    onClick = {
                        val txt = ServiceNetworkAuditLog.exportText()
                        if (txt.isNotBlank()) {
                            runCatching {
                                val sel = java.awt.datatransfer.StringSelection(txt)
                                java.awt.Toolkit.getDefaultToolkit().systemClipboard.setContents(sel, null)
                                copiedNotice = true
                            }
                        }
                    },
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Icon(Icons.Default.ContentCopy, null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (copiedNotice) nc.logCopied else nc.logCopy, fontSize = 12.sp)
                }
                OutlinedButton(
                    onClick = { ServiceNetworkAuditLog.clear() },
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Icon(Icons.Default.DeleteSweep, null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(nc.logClear, fontSize = 12.sp)
                }
            }
            Spacer(Modifier.height(12.dp))

            val filtered = remember(auditEntries, auditFilter) {
                when (auditFilter) {
                    DesktopAuditFilter.ALL -> auditEntries
                    DesktopAuditFilter.DIRECT -> auditEntries.filter { it.route == NetworkAuditRoute.DIRECT }
                    DesktopAuditFilter.VPN -> auditEntries.filter { it.route == NetworkAuditRoute.VPN }
                    DesktopAuditFilter.BLOCKED -> auditEntries.filter {
                        it.route == NetworkAuditRoute.BLOCKED || it.status == NetworkAuditStatus.BLOCKED_BY_POLICY
                    }
                    DesktopAuditFilter.ERRORS -> auditEntries.filter { it.status == NetworkAuditStatus.ERROR }
                }
            }

            if (filtered.isEmpty()) {
                Text(
                    text = nc.logEmpty,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 12.dp)
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    filtered.take(150).forEach { entry ->
                        val routeColor = when (entry.route) {
                            NetworkAuditRoute.VPN -> AccentMint
                            NetworkAuditRoute.DIRECT -> AccentAmber
                            NetworkAuditRoute.BLOCKED -> AccentRed
                        }
                        val statusColor = when (entry.status) {
                            NetworkAuditStatus.OK -> AccentMint
                            NetworkAuditStatus.ERROR -> AccentRed
                            NetworkAuditStatus.BLOCKED_BY_POLICY -> AccentRed
                        }
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.surface,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(10.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = "${ServiceNetworkAuditLog.formatTime(entry.timestampMs)}  [${entry.module.label}]",
                                        fontSize = 11.sp,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Text(
                                            text = entry.route.label,
                                            fontSize = 11.sp,
                                            fontFamily = FontFamily.Monospace,
                                            fontWeight = FontWeight.Bold,
                                            color = routeColor
                                        )
                                        Text(
                                            text = entry.status.label,
                                            fontSize = 11.sp,
                                            fontFamily = FontFamily.Monospace,
                                            color = statusColor
                                        )
                                    }
                                }
                                Text(
                                    text = entry.host + if (entry.detail.isNotBlank()) " — ${entry.detail}" else "",
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(top = 3.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
        return
    }

    // 0. Карточка пресетов
    SettingsCard(
        title = nc.presetsTitle,
        icon = Icons.Default.Speed,
        description = when (policy.preset) {
            NetworkActivityPreset.STANDARD -> nc.presetDescStandard
            NetworkActivityPreset.RESTRAINED -> nc.presetDescRestrained
            NetworkActivityPreset.MINIMUM -> nc.presetDescMinimum
            NetworkActivityPreset.CUSTOM -> nc.presetDescCustom
        }
    ) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            SettingsChip(nc.presetStandard, policy.preset == NetworkActivityPreset.STANDARD) {
                state.applyNetworkPreset(NetworkActivityPreset.STANDARD)
            }
            SettingsChip(nc.presetRestrained, policy.preset == NetworkActivityPreset.RESTRAINED) {
                state.applyNetworkPreset(NetworkActivityPreset.RESTRAINED)
            }
            SettingsChip(nc.presetMinimum, policy.preset == NetworkActivityPreset.MINIMUM) {
                state.applyNetworkPreset(NetworkActivityPreset.MINIMUM)
            }
            SettingsChip(nc.presetCustom, policy.preset == NetworkActivityPreset.CUSTOM) {}
        }
        if (policy.preset != NetworkActivityPreset.STANDARD) {
            Spacer(Modifier.height(10.dp))
            TextButton(onClick = { state.applyNetworkPreset(NetworkActivityPreset.STANDARD) }) {
                Text(nc.resetToStandard)
            }
        }
    }

    // 1. Маршрутизация служебных запросов
    SettingsCard(
        title = nc.sec1Title,
        icon = Icons.Default.AltRoute,
        description = nc.sec1Desc
    ) {
        RoutePolicyRow(nc.routeSubs, policy.subRoutePolicy, nc) { r ->
            state.updateNetworkPolicy { it.copy(subRoutePolicy = r) }
        }
        RoutePolicyRow(nc.routeAppUpdate, policy.appUpdateRoutePolicy, nc) { r ->
            state.updateNetworkPolicy { it.copy(appUpdateRoutePolicy = r) }
        }
        RoutePolicyRow(nc.routeGeo, policy.geoRoutePolicy, nc) { r ->
            state.updateNetworkPolicy { it.copy(geoRoutePolicy = r) }
        }
        RoutePolicyRow(nc.routeExitIp, policy.exitIpRoutePolicy, nc) { r ->
            state.updateNetworkPolicy { it.copy(exitIpRoutePolicy = r) }
        }
    }

    // 2. Фоновые обновления и синхронизация
    SettingsCard(
        title = nc.sec2Title,
        icon = Icons.Default.CloudDownload,
        description = nc.sec2Desc
    ) {
        SettingSwitchRow(
            title = nc.subAutoUpdateTitle,
            desc = nc.subAutoUpdateDesc,
            checked = policy.subAutoUpdateEnabled
        ) { c -> state.updateNetworkPolicy { it.copy(subAutoUpdateEnabled = c) } }

        ChipOptionsRow(
            label = nc.subIntervalLabel,
            options = listOf(
                15 to nc.unitMin(15),
                30 to nc.unitMin(30),
                60 to nc.unitHour(1),
                180 to nc.unitHour(3),
                360 to nc.unitHour(6),
                720 to nc.unitHour(12)
            ),
            selected = policy.subUpdateIntervalMinutes
        ) { v -> state.updateNetworkPolicy { it.copy(subUpdateIntervalMinutes = v) } }

        SettingSwitchRow(
            title = nc.subOnStartupTitle,
            desc = nc.subOnStartupDesc,
            checked = policy.subUpdateOnStartup
        ) { c -> state.updateNetworkPolicy { it.copy(subUpdateOnStartup = c) } }

        SettingSwitchRow(
            title = nc.subOnVpnTitle,
            desc = nc.subOnVpnDesc,
            checked = policy.subUpdateOnVpnConnect
        ) { c -> state.updateNetworkPolicy { it.copy(subUpdateOnVpnConnect = c) } }

        SettingSwitchRow(
            title = nc.remoteDefaultsTitle,
            desc = nc.remoteDefaultsDesc,
            checked = policy.remoteDefaultsSyncEnabled
        ) { c -> state.updateNetworkPolicy { it.copy(remoteDefaultsSyncEnabled = c) } }

        ChipOptionsRow(
            label = nc.remoteDefaultsIntervalLabel,
            options = listOf(1 to nc.unitDay(1), 7 to nc.unitDay(7), 30 to nc.unitDay(30)),
            selected = policy.remoteDefaultsSyncIntervalDays
        ) { v -> state.updateNetworkPolicy { it.copy(remoteDefaultsSyncIntervalDays = v) } }

        SettingSwitchRow(
            title = nc.appUpdateCheckTitle,
            desc = nc.appUpdateCheckDesc,
            checked = policy.appUpdateCheckEnabled
        ) { c -> state.updateNetworkPolicy { it.copy(appUpdateCheckEnabled = c) } }

        SettingSwitchRow(
            title = nc.appUpdateOnStartupTitle,
            desc = nc.appUpdateOnStartupDesc,
            checked = policy.appUpdateCheckOnStartup
        ) { c -> state.updateNetworkPolicy { it.copy(appUpdateCheckOnStartup = c) } }

        ChipOptionsRow(
            label = nc.appUpdateIntervalLabel,
            options = listOf(
                0 to nc.appUpdateOnStartOnly,
                1 to nc.unitHour(1),
                6 to nc.unitHour(6),
                12 to nc.unitHour(12),
                24 to nc.unitHour(24)
            ),
            selected = policy.appUpdateCheckIntervalHours
        ) { v -> state.updateNetworkPolicy { it.copy(appUpdateCheckIntervalHours = v) } }

        ChipOptionsRow(
            label = nc.geoIntervalLabel,
            options = listOf(
                0 to nc.off,
                1 to nc.unitDay(1),
                7 to nc.unitDay(7),
                14 to nc.unitDay(14),
                30 to nc.unitDay(30)
            ),
            selected = policy.geoAutoUpdateDays
        ) { v -> state.updateNetworkPolicy { it.copy(geoAutoUpdateDays = v) } }
    }

    // 3. Живучесть туннеля
    SettingsCard(
        title = nc.sec3Title,
        icon = Icons.Default.Autorenew,
        description = nc.sec3Desc
    ) {
        SettingSwitchRow(
            title = nc.heartbeatTitle,
            desc = nc.heartbeatDesc,
            checked = policy.heartbeatEnabled
        ) { c -> state.updateNetworkPolicy { it.copy(heartbeatEnabled = c) } }

        ChipOptionsRow(
            label = nc.heartbeatIntervalLabel,
            options = listOf(
                10 to nc.unitSec(10),
                30 to nc.unitSec(30),
                60 to nc.unitSec(60),
                120 to nc.unitSec(120),
                300 to nc.unitSec(300)
            ),
            selected = policy.heartbeatIntervalSec
        ) { v -> state.updateNetworkPolicy { it.copy(heartbeatIntervalSec = v) } }

        ChipOptionsRow(
            label = nc.multiTunnelIntervalLabel,
            options = listOf(
                15 to nc.unitSec(15),
                25 to nc.unitSec(25),
                60 to nc.unitSec(60),
                90 to nc.unitSec(90),
                180 to nc.unitSec(180)
            ),
            selected = policy.multiTunnelStandbyIntervalSec
        ) { v -> state.updateNetworkPolicy { it.copy(multiTunnelStandbyIntervalSec = v) } }

        SettingSwitchRow(
            title = nc.multiTunnelReplenishTitle,
            desc = nc.multiTunnelReplenishDesc,
            checked = policy.multiTunnelAutoReplenish
        ) { c -> state.updateNetworkPolicy { it.copy(multiTunnelAutoReplenish = c) } }
    }

    // 4. Проверка сети, арбитраж, Exit IP и Win TUN
    SettingsCard(
        title = nc.sec4Title,
        icon = Icons.Default.NetworkCheck,
        description = nc.sec4Desc
    ) {
        SettingSwitchRow(
            title = nc.startupNetCheckTitle,
            desc = nc.startupNetCheckDesc,
            checked = policy.startupNetworkCheckEnabled
        ) { c -> state.updateNetworkPolicy { it.copy(startupNetworkCheckEnabled = c) } }

        SettingSwitchRow(
            title = nc.netArbitrationTitle,
            desc = nc.netArbitrationDesc,
            checked = policy.networkArbitrationEnabled
        ) { c -> state.updateNetworkPolicy { it.copy(networkArbitrationEnabled = c) } }

        ChipOptionsRow(
            label = nc.offlineRecoveryLabel,
            options = listOf(6 to nc.unitSec(6), 20 to nc.unitSec(20), 60 to nc.unitSec(60)),
            selected = policy.offlineRecoveryIntervalSec
        ) { v -> state.updateNetworkPolicy { it.copy(offlineRecoveryIntervalSec = v) } }

        ChipOptionsRow(
            label = nc.exitIpLabel,
            options = listOf(
                ExitIpPolicy.AUTO to nc.exitIpAuto,
                ExitIpPolicy.ON_VPN_CONNECT to nc.exitIpOnVpn,
                ExitIpPolicy.MANUAL_ONLY to nc.exitIpManual,
                ExitIpPolicy.DISABLED to nc.off
            ),
            selected = policy.exitIpPolicy
        ) { v -> state.updateNetworkPolicy { it.copy(exitIpPolicy = v) } }

        ChipOptionsRow(
            label = nc.winTunSelfTestLabel,
            options = listOf(
                WinTunSelfTestPolicy.FULL to nc.winTunFull,
                WinTunSelfTestPolicy.CUSTOM_URL_ONLY to nc.winTunCustomOnly,
                WinTunSelfTestPolicy.DISABLED to nc.off
            ),
            selected = policy.winTunSelfTestPolicy
        ) { v -> state.updateNetworkPolicy { it.copy(winTunSelfTestPolicy = v) } }
    }

    // 5. Проверочные эндпоинты
    val curIpUrl by state.connectionCheckServiceUrl.collectAsState()
    val curPrimary by state.networkCheckPrimaryDomain.collectAsState()
    val curFallback by state.networkCheckFallbackDomain.collectAsState()
    val curTunUrl by state.tunSelfTestUrl.collectAsState()

    var ipUrlInput by remember(curIpUrl) { mutableStateOf(curIpUrl) }
    var primaryInput by remember(curPrimary) { mutableStateOf(curPrimary) }
    var fallbackInput by remember(curFallback) { mutableStateOf(curFallback) }
    var tunUrlInput by remember(curTunUrl) { mutableStateOf(curTunUrl) }
    var endpointsSaved by remember { mutableStateOf(false) }

    LaunchedEffect(endpointsSaved) {
        if (endpointsSaved) {
            kotlinx.coroutines.delay(2500L)
            endpointsSaved = false
        }
    }

    SettingsCard(
        title = nc.sec5Title,
        icon = Icons.Default.Dns,
        description = nc.sec5Desc
    ) {
        OutlinedTextField(
            value = ipUrlInput,
            onValueChange = { ipUrlInput = it.replace("\r", "").replace("\n", "") },
            label = { Text(nc.endpointExitIpUrl) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = primaryInput,
            onValueChange = { primaryInput = it.replace("\r", "").replace("\n", "") },
            label = { Text(nc.endpointPrimaryNet) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = fallbackInput,
            onValueChange = { fallbackInput = it.replace("\r", "").replace("\n", "") },
            label = { Text(nc.endpointFallbackNet) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = tunUrlInput,
            onValueChange = { tunUrlInput = it.replace("\r", "").replace("\n", "") },
            label = { Text(nc.endpointWinTunUrl) },
            placeholder = { Text("https://ya.ru") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(
                onClick = {
                    state.saveNetworkControlEndpoints(
                        delayOrIpUrl = ipUrlInput,
                        primaryNetDomain = primaryInput,
                        fallbackNetDomain = fallbackInput,
                        tunSelfTestUrlVal = tunUrlInput
                    )
                    endpointsSaved = true
                },
                shape = RoundedCornerShape(8.dp)
            ) {
                Text(nc.saveEndpoints, fontSize = 12.sp)
            }
            if (endpointsSaved) {
                Text(nc.saved, fontSize = 12.sp, color = AccentMint, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RoutePolicyRow(
    title: String,
    current: ServiceRoutePolicy,
    nc: NetworkControlStrings,
    onSelected: (ServiceRoutePolicy) -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Text(title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
        Spacer(Modifier.height(6.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            SettingsChip(nc.routeAuto, current == ServiceRoutePolicy.AUTO) { onSelected(ServiceRoutePolicy.AUTO) }
            SettingsChip(nc.routeVpnOnly, current == ServiceRoutePolicy.VPN_ONLY) { onSelected(ServiceRoutePolicy.VPN_ONLY) }
            SettingsChip(nc.routeDirectOnly, current == ServiceRoutePolicy.DIRECT_ONLY) { onSelected(ServiceRoutePolicy.DIRECT_ONLY) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> ChipOptionsRow(
    label: String,
    options: List<Pair<T, String>>,
    selected: T,
    onSelected: (T) -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Text(label, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(6.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            options.forEach { (value, text) ->
                SettingsChip(text, selected == value) { onSelected(value) }
            }
        }
    }
}
