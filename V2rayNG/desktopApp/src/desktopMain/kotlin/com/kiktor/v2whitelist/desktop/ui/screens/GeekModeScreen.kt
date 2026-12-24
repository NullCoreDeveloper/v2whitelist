package com.kiktor.v2whitelist.desktop.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kiktor.v2whitelist.core.model.logger.GeekModeLogger
import com.kiktor.v2whitelist.desktop.engine.DesktopCoreState
import com.kiktor.v2whitelist.desktop.state.DesktopAppState
import com.kiktor.v2whitelist.desktop.ui.components.AskAiDialog
import com.kiktor.v2whitelist.desktop.ui.i18n.LocalAppStrings
import com.kiktor.v2whitelist.desktop.ui.theme.*
import com.kiktor.v2whitelist.desktop.util.DesktopLogExporter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.FileDialog
import java.awt.Frame
import java.io.File

private val USER_AGENTS = listOf(
    "Auto (Default)",
    "v2rayNG/1.10.x",
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36",
    "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.0 Safari/605.1.15",
    "Mozilla/5.0 (iPhone; CPU iPhone OS 17_1 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Mobile/15E148"
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GeekModeScreen(
    state: DesktopAppState,
    modifier: Modifier = Modifier
) {
    val strings = LocalAppStrings.current
    val logs by state.logs.collectAsState()
    val servers by state.servers.collectAsState()
    val selectedGuid by state.selectedGuid.collectAsState()
    val pings by state.pingMap.collectAsState()
    val exitIp by state.exitIp.collectAsState()
    val exitIpError by state.exitIpError.collectAsState()
    val vipGuids by state.vipGuids.collectAsState()
    val coreState by state.coreState.collectAsState()
    val meshEnabled by state.meshGradientEnabled.collectAsState()

    val currentSni by state.globalSni.collectAsState()
    val currentCfIp by state.cloudflareIp.collectAsState()
    val currentUa by state.customUserAgent.collectAsState()

    val isForcePinging by state.isForcePinging.collectAsState()
    val isPingingVip by state.isPingingVip.collectAsState()
    val isFindingVip by state.isFindingVip.collectAsState()
    val isCheckingServices by state.isCheckingServices.collectAsState()
    val serviceCheckResults by state.serviceCheckResults.collectAsState()
    val servicesList by state.servicesList.collectAsState()

    var sniInput by remember(currentSni) { mutableStateOf(currentSni) }
    var cfIpInput by remember(currentCfIp) { mutableStateOf(currentCfIp) }
    var uaExpanded by remember { mutableStateOf(false) }
    var logFilter by remember { mutableStateOf("") }
    var isExportingLogs by remember { mutableStateOf(false) }
    var exportStatusMsg by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    var showAskAiDialog by remember { mutableStateOf(false) }
    val coroutineScope = rememberCoroutineScope()

    val listState = rememberLazyListState()

    val activeProfile = remember(servers, selectedGuid) {
        val guid = selectedGuid ?: servers.firstOrNull()?.first
        servers.firstOrNull { it.first == guid }?.second
    }
    val activePing = selectedGuid?.let { pings[it] }

    val filteredLogs = remember(logs, logFilter) {
        if (logFilter.isBlank()) logs
        else logs.filter { it.contains(logFilter, ignoreCase = true) }
    }

    LaunchedEffect(filteredLogs.size) {
        if (filteredLogs.isNotEmpty()) {
            listState.animateScrollToItem(filteredLogs.size - 1)
        }
    }

    LaunchedEffect(Unit) {
        if (coreState == DesktopCoreState.RUNNING && exitIp == null) {
            state.fetchExitIp()
        }
    }

    val scrollState = rememberScrollState()

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(if (meshEnabled) Color.Transparent else MaterialTheme.colorScheme.background)
            .padding(20.dp)
            .verticalScroll(scrollState)
    ) {
        // Шапка Geek Mode
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.Terminal,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(24.dp)
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    text = strings.geekConsoleTitle,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onBackground
                )
                Spacer(Modifier.width(12.dp))
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant
                ) {
                    Text(
                        text = "${logs.size} ${strings.geekEvents}",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = {
                        val allLogsText = logs.joinToString("\n")
                        state.copyToClipboard(allLogsText, "All GeekMode Logs")
                    },
                    shape = RoundedCornerShape(8.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(strings.geekCopyLogs, fontSize = 12.sp)
                }

                OutlinedButton(
                    onClick = { GeekModeLogger.clear() },
                    shape = RoundedCornerShape(8.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Icon(Icons.Default.ClearAll, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(strings.geekClearLogs, fontSize = 12.sp)
                }
            }
        }

        Spacer(Modifier.height(14.dp))

        // 1. Инфо активного сервера: Имя, Протокол, Адрес (хост:порт), Пинг, Exit IP
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceVariant,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .clip(CircleShape)
                            .background(if (coreState == DesktopCoreState.RUNNING) AccentMint else MaterialTheme.colorScheme.outline)
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = activeProfile?.remarks ?: strings.geekNoServerSelected,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.padding(top = 2.dp)
                        ) {
                            Text(
                                text = "${strings.geekProtocolLabel}${activeProfile?.configType?.name ?: "—"}",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "•  ${strings.geekAddressLabel}${activeProfile?.server ?: "—"}:${activeProfile?.serverPort ?: "—"}",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            if (activePing != null && activePing > 0) {
                                Text(
                                    text = "•  ${strings.geekPingLabel}${activePing}ms",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = AccentMint
                                )
                            }
                        }
                    }
                }

                // Exit IP + кнопка обновить
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(horizontalAlignment = Alignment.End) {
                        Text(
                            text = strings.geekExitIpLabel,
                            fontSize = 10.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        val exitIpText = when {
                            exitIp != null -> exitIp!!
                            coreState == DesktopCoreState.RUNNING && !exitIpError.isNullOrBlank() -> exitIpError!!
                            else -> strings.geekExitIpUndefined
                        }
                        val exitIpColor = when {
                            exitIp != null -> AccentMint
                            coreState == DesktopCoreState.RUNNING && !exitIpError.isNullOrBlank() -> MaterialTheme.colorScheme.error
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        }
                        Text(
                            text = exitIpText,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = exitIpColor
                        )
                    }
                    IconButton(
                        onClick = { state.fetchExitIp() },
                        modifier = Modifier.size(32.dp).padding(start = 4.dp)
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = strings.geekExitIpLabel, modifier = Modifier.size(16.dp))
                    }
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        // 2. Три кнопки: Пинг-тест, Найти VIP, Пинг VIP
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = { state.forcePingTest() },
                enabled = !isForcePinging && selectedGuid != null,
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.weight(1f).height(38.dp),
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.surfaceVariant, contentColor = MaterialTheme.colorScheme.onSurface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
            ) {
                if (isForcePinging) {
                    CircularProgressIndicator(modifier = Modifier.size(13.dp), strokeWidth = 2.dp)
                } else {
                    Icon(Icons.Default.Bolt, null, modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.primary)
                }
                Spacer(Modifier.width(6.dp))
                Text(strings.geekPingTestBtn, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }

            Button(
                onClick = { state.findMoreVipServers() },
                enabled = !isFindingVip && servers.isNotEmpty(),
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.weight(1f).height(38.dp),
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.surfaceVariant, contentColor = MaterialTheme.colorScheme.onSurface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
            ) {
                if (isFindingVip) {
                    CircularProgressIndicator(modifier = Modifier.size(13.dp), strokeWidth = 2.dp)
                } else {
                    Icon(Icons.Default.Star, null, modifier = Modifier.size(14.dp), tint = AccentAmber)
                }
                Spacer(Modifier.width(6.dp))
                Text(strings.geekFindVipBtn, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }

            Button(
                onClick = { state.pingVipServers() },
                enabled = !isPingingVip && vipGuids.isNotEmpty(),
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.weight(1f).height(38.dp),
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.surfaceVariant, contentColor = MaterialTheme.colorScheme.onSurface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
            ) {
                if (isPingingVip) {
                    CircularProgressIndicator(modifier = Modifier.size(13.dp), strokeWidth = 2.dp)
                } else {
                    Icon(Icons.Default.Speed, null, modifier = Modifier.size(14.dp), tint = AccentMint)
                }
                Spacer(Modifier.width(6.dp))
                Text("${strings.geekPingVipBtn} (${vipGuids.size})", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
        }

        Spacer(Modifier.height(8.dp))

        // 2.5 Кнопка проверки доступности сервисов
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Button(
                onClick = { state.checkServicesAvailability() },
                enabled = !isCheckingServices,
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.weight(1f).height(38.dp),
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.surfaceVariant, contentColor = MaterialTheme.colorScheme.onSurface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
            ) {
                if (isCheckingServices) {
                    CircularProgressIndicator(modifier = Modifier.size(13.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(6.dp))
                    Text(strings.geekCheckingServicesBtn, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                } else {
                    Icon(Icons.Default.Language, null, modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(6.dp))
                    val enabledCount = servicesList.count { it.enabled }
                    Text("${strings.geekCheckServicesBtn} ($enabledCount)", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }

            IconButton(
                onClick = { state.promptServiceCheckDialog() },
                modifier = Modifier.size(38.dp)
            ) {
                Icon(Icons.Default.Tune, contentDescription = strings.geekTuneServicesDesc, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
            }
        }

        // Результаты проверки доступности сервисов
        serviceCheckResults?.let { results ->
            Spacer(Modifier.height(8.dp))
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = strings.geekServicesAvailabilityTitle,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        val okCount = results.count { it.success }
                        Text(
                            text = "$okCount / ${results.size} ${strings.geekServicesAvailableCount}",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (okCount == results.size) AccentMint else AccentRed
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        results.forEach { res ->
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = if (res.success) AccentMint.copy(alpha = 0.12f) else AccentRed.copy(alpha = 0.12f),
                                border = BorderStroke(1.dp, if (res.success) AccentMint.copy(alpha = 0.4f) else AccentRed.copy(alpha = 0.4f))
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = if (res.success) Icons.Default.CheckCircle else Icons.Default.Cancel,
                                        contentDescription = null,
                                        tint = if (res.success) AccentMint else AccentRed,
                                        modifier = Modifier.size(13.dp)
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Text(
                                        text = "${res.service.name}: " + if (res.success) "${res.latencyMs}ms" else "—",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // VIP Кэш
        if (vipGuids.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
                border = BorderStroke(1.dp, AccentAmber.copy(alpha = 0.3f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "${strings.geekVipCacheTitle} (${vipGuids.size}):",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = AccentAmber
                        )
                        if (coreState == DesktopCoreState.RUNNING && selectedGuid in vipGuids) {
                            TextButton(
                                onClick = { state.stopCore() },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                modifier = Modifier.height(26.dp)
                            ) {
                                Text(strings.geekStopVipBtn, fontSize = 11.sp, color = AccentRed, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        for (guid in vipGuids) {
                            val prof = servers.find { it.first == guid }?.second
                            val ping = pings[guid]
                            val isSelected = guid == selectedGuid
                            val isRunning = isSelected && coreState == DesktopCoreState.RUNNING

                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = when {
                                    isRunning -> AccentMint.copy(alpha = 0.25f)
                                    isSelected -> AccentAmber.copy(alpha = 0.25f)
                                    else -> MaterialTheme.colorScheme.surface
                                },
                                border = BorderStroke(1.dp, when {
                                    isRunning -> AccentMint
                                    isSelected -> AccentAmber
                                    else -> MaterialTheme.colorScheme.outline
                                }),
                                modifier = Modifier.clip(RoundedCornerShape(6.dp))
                            ) {
                                Row(
                                    modifier = Modifier.padding(start = 8.dp, end = 2.dp, top = 2.dp, bottom = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .clickable {
                                                if (isRunning) {
                                                    state.stopCore()
                                                } else {
                                                    state.selectAndConnectServer(guid)
                                                }
                                            }
                                            .padding(vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            imageVector = if (isRunning) Icons.Default.Stop else Icons.Default.PlayArrow,
                                            contentDescription = if (isRunning) strings.btnStop else strings.btnStart,
                                            tint = if (isRunning) AccentMint else if (isSelected) AccentAmber else MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(14.dp)
                                        )
                                        Spacer(Modifier.width(4.dp))
                                        val displayName = prof?.remarks?.takeIf { it.isNotBlank() }
                                            ?: prof?.server?.takeIf { it.isNotBlank() }
                                            ?: "Node (${guid.take(6)})"
                                        Text(
                                            text = displayName.take(22),
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = if (isRunning) AccentMint else MaterialTheme.colorScheme.onSurface
                                        )
                                        if (ping != null && ping > 0) {
                                            Text(
                                                text = " ${ping}ms",
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = AccentMint
                                            )
                                        }
                                    }
                                    Spacer(Modifier.width(4.dp))
                                    IconButton(
                                        onClick = { state.removeVipServer(guid) },
                                        modifier = Modifier.size(24.dp)
                                    ) {
                                        Icon(
                                            Icons.Default.Close,
                                            contentDescription = strings.geekRemoveVip,
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(13.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        // 3. DPI Bypass: Global SNI, Cloudflare Clean IP, Custom User-Agent
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = MaterialTheme.colorScheme.surfaceVariant,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(12.dp)) {
                Text(
                    text = strings.geekDpiBypassTitle,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Global SNI
                    OutlinedTextField(
                        value = sniInput,
                        onValueChange = {
                            sniInput = it
                            state.setGlobalSni(it)
                        },
                        label = { Text(strings.geekGlobalSniLabel, fontSize = 11.sp) },
                        placeholder = { Text("ya.ru, vk.com...", fontSize = 11.sp) },
                        textStyle = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                        singleLine = true,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.weight(1f)
                    )

                    // Cloudflare IP
                    OutlinedTextField(
                        value = cfIpInput,
                        onValueChange = {
                            cfIpInput = it
                            state.setCloudflareIp(it)
                        },
                        label = { Text(strings.geekCloudflareIpLabel, fontSize = 11.sp) },
                        placeholder = { Text("104.16.x.x...", fontSize = 11.sp) },
                        textStyle = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                        singleLine = true,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.weight(1f)
                    )

                    // User-Agent выпадающий
                    Box(modifier = Modifier.weight(1.1f)) {
                        OutlinedTextField(
                            value = currentUa,
                            onValueChange = { state.setCustomUserAgent(it) },
                            label = { Text(strings.geekCustomUaLabel, fontSize = 11.sp) },
                            textStyle = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                            singleLine = true,
                            trailingIcon = {
                                IconButton(onClick = { uaExpanded = !uaExpanded }) {
                                    Icon(Icons.Default.ArrowDropDown, null)
                                }
                            },
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        )
                        DropdownMenu(
                            expanded = uaExpanded,
                            onDismissRequest = { uaExpanded = false }
                        ) {
                            USER_AGENTS.forEach { ua ->
                                DropdownMenuItem(
                                    text = { Text(ua, fontSize = 11.sp) },
                                    onClick = {
                                        state.setCustomUserAgent(ua)
                                        uaExpanded = false
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        // 4. Логи ядра в реалтайме + экспорт диагностики
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = logFilter,
                onValueChange = { logFilter = it },
                placeholder = { Text(strings.geekLogFilterPlaceholder, fontSize = 11.sp) },
                leadingIcon = { Icon(Icons.Default.FilterList, null, modifier = Modifier.size(15.dp)) },
                trailingIcon = {
                    if (logFilter.isNotEmpty()) {
                        IconButton(onClick = { logFilter = "" }) {
                            Icon(Icons.Default.Clear, null, modifier = Modifier.size(14.dp))
                        }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.weight(1f).height(44.dp)
            )

            FilledTonalButton(
                onClick = { showAskAiDialog = true },
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.height(44.dp)
            ) {
                Icon(Icons.Default.AutoAwesome, null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(strings.geekAskAiBtn, fontSize = 12.sp)
            }

            FilledTonalButton(
                enabled = !isExportingLogs,
                onClick = {
                    if (isExportingLogs) return@FilledTonalButton
                    coroutineScope.launch {
                        isExportingLogs = true
                        exportStatusMsg = null
                        try {
                            val chosenFile = withContext(Dispatchers.IO) {
                                val dialog = FileDialog(null as Frame?, strings.geekExportLogsBtn, FileDialog.SAVE)
                                dialog.file = DesktopLogExporter.defaultZipFileName()
                                dialog.isVisible = true
                                val dir = dialog.directory
                                val file = dialog.file
                                if (dir != null && file != null) {
                                    val finalName = if (file.endsWith(".zip", ignoreCase = true)) file else "$file.zip"
                                    File(dir, finalName)
                                } else {
                                    null
                                }
                            }
                            if (chosenFile != null) {
                                val res = DesktopLogExporter.exportDiagnosticsZip(state, chosenFile)
                                res.onSuccess { saved ->
                                    GeekModeLogger.log("Diagnostics", "${strings.geekLogsSavedMsg}${saved.absolutePath}")
                                    exportStatusMsg = true to "${strings.geekLogsSavedMsg}${saved.absolutePath}"
                                }.onFailure { err ->
                                    val msg = err.message ?: "unknown"
                                    GeekModeLogger.log("Diagnostics", "${strings.geekLogsSaveFailedMsg}$msg")
                                    exportStatusMsg = false to "${strings.geekLogsSaveFailedMsg}$msg"
                                }
                            }
                        } finally {
                            isExportingLogs = false
                        }
                    }
                },
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.height(44.dp)
            ) {
                Icon(Icons.Default.Archive, null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(strings.geekExportLogsBtn, fontSize = 12.sp)
            }

            OutlinedButton(
                onClick = {
                    GeekModeLogger.clear()
                    exportStatusMsg = null
                },
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.height(44.dp)
            ) {
                Icon(Icons.Default.DeleteSweep, null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text(strings.geekClearLogsBtn, fontSize = 12.sp)
            }
        }

        if (showAskAiDialog) {
            AskAiDialog(
                state = state,
                strings = strings,
                onDismiss = { showAskAiDialog = false },
                onStatusMessage = { ok, msg -> exportStatusMsg = ok to msg }
            )
        }

        exportStatusMsg?.let { (ok, msg) ->
            Spacer(Modifier.height(4.dp))
            Text(
                text = msg,
                fontSize = 11.sp,
                color = if (ok) AccentMint else AccentRed,
                maxLines = 2
            )
        }

        Spacer(Modifier.height(8.dp))

        Surface(
            shape = RoundedCornerShape(10.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            modifier = Modifier.fillMaxWidth().height(280.dp)
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize().padding(10.dp)
            ) {
                items(filteredLogs) { line ->
                    val color = when {
                        line.contains("[ERROR]") || line.contains("error", ignoreCase = true) -> AccentRed
                        line.contains("[WARN]") || line.contains("warning", ignoreCase = true) -> AccentAmber
                        line.contains("[SUCCESS]") || line.contains("Успешно") || line.contains("Success") -> AccentMint
                        line.contains("[DEBUG]") -> MaterialTheme.colorScheme.onSurfaceVariant
                        else -> MaterialTheme.colorScheme.onSurface
                    }
                    Text(
                        text = line,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        color = color,
                        lineHeight = 15.sp
                    )
                }
            }
        }

        com.kiktor.v2whitelist.desktop.ui.components.ServiceAvailabilityDialog(state = state)
    }
}
