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
import androidx.compose.ui.graphics.Color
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
import com.kiktor.v2whitelist.desktop.ui.theme.AccentAmber
import com.kiktor.v2whitelist.desktop.ui.theme.AccentMint
import com.kiktor.v2whitelist.desktop.ui.theme.AccentRed

private enum class DesktopNetworkSubTab { SETTINGS, AUDIT_LOG }
private enum class DesktopAuditFilter(val label: String) {
    ALL("Все"),
    DIRECT("DIRECT"),
    VPN("VPN"),
    BLOCKED("Блокировано"),
    ERRORS("Ошибки")
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NetworkControlSection(
    state: DesktopAppState,
    onBack: () -> Unit
) {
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
            title = { Text("Расширенное управление сетью", fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "Эти параметры напрямую управляют фоновыми опросами, обновлениями, Heartbeat-контролем и детектором БС/ЧС.\n\n" +
                        "Неправильная настройка (особенно отключение стартовой проверки БС/ЧС или арбитража сети) " +
                        "может сломать автоматический обход и переключение серверов. Если не уверены — оставьте пресет «Стандартный» или «Сдержанный».",
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                Button(onClick = { state.acceptNetworkControlDisclaimer() }) {
                    Text("Понимаю риски, открыть")
                }
            },
            dismissButton = {
                TextButton(onClick = onBack) {
                    Text("Назад")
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
            label = { Text("Настройки") },
            leadingIcon = { Icon(Icons.Default.Tune, null, modifier = Modifier.size(16.dp)) }
        )
        FilterChip(
            selected = subTab == DesktopNetworkSubTab.AUDIT_LOG,
            onClick = { subTab = DesktopNetworkSubTab.AUDIT_LOG },
            label = { Text("Журнал запросов (${auditEntries.size})") },
            leadingIcon = { Icon(Icons.Default.ReceiptLong, null, modifier = Modifier.size(16.dp)) }
        )
    }

    if (subTab == DesktopNetworkSubTab.AUDIT_LOG) {
        SettingsCard(
            title = "Локальный журнал служебных запросов (RAM)",
            icon = Icons.Default.ReceiptLong,
            description = "Последние ${ServiceNetworkAuditLog.MAX_ENTRIES} обращений ProBel в сеть. На диск не сохраняется."
        ) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                DesktopAuditFilter.entries.forEach { f ->
                    SettingsChip(
                        label = f.label,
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
                    Text(if (copiedNotice) "Скопировано" else "Копировать", fontSize = 12.sp)
                }
                OutlinedButton(
                    onClick = { ServiceNetworkAuditLog.clear() },
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Icon(Icons.Default.DeleteSweep, null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Очистить", fontSize = 12.sp)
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
                    text = "Служебных сетевых запросов по выбранному фильтру пока нет.",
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
        title = "Пресет сетевой активности",
        icon = Icons.Default.Speed,
        description = when (policy.preset) {
            NetworkActivityPreset.STANDARD -> "Стандартный: сбалансированная работа по умолчанию, штатные интервалы и полный контроль."
            NetworkActivityPreset.RESTRAINED -> "Сдержанный: меньше фонового шума (подписки раз в 6 ч, Heartbeat 120 с, Exit IP только при VPN)."
            NetworkActivityPreset.MINIMUM -> "Минимум: максимальное ограничение фона; критичные проверки (БС/ЧС, обновления, Heartbeat, арбитраж, Win TUN) сохранены."
            NetworkActivityPreset.CUSTOM -> "Пользовательский: конфигурация изменена вручную."
        }
    ) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            SettingsChip("Стандартный", policy.preset == NetworkActivityPreset.STANDARD) {
                state.applyNetworkPreset(NetworkActivityPreset.STANDARD)
            }
            SettingsChip("Сдержанный", policy.preset == NetworkActivityPreset.RESTRAINED) {
                state.applyNetworkPreset(NetworkActivityPreset.RESTRAINED)
            }
            SettingsChip("Минимум", policy.preset == NetworkActivityPreset.MINIMUM) {
                state.applyNetworkPreset(NetworkActivityPreset.MINIMUM)
            }
            SettingsChip("Пользовательский", policy.preset == NetworkActivityPreset.CUSTOM) {}
        }
        if (policy.preset != NetworkActivityPreset.STANDARD) {
            Spacer(Modifier.height(10.dp))
            TextButton(onClick = { state.applyNetworkPreset(NetworkActivityPreset.STANDARD) }) {
                Text("Сбросить к Стандартному")
            }
        }
    }

    // 1. Маршрутизация служебных запросов
    SettingsCard(
        title = "1. Маршрутизация служебных запросов (DIRECT / VPN)",
        icon = Icons.Default.AltRoute,
        description = "Определяет, что разрешено отправлять напрямую, а что строго через VPN-туннель"
    ) {
        RoutePolicyRow("Подписки и subscriptions.json", policy.subRoutePolicy) { r ->
            state.updateNetworkPolicy { it.copy(subRoutePolicy = r) }
        }
        RoutePolicyRow("Обновления приложения (GitHub Releases)", policy.appUpdateRoutePolicy) { r ->
            state.updateNetworkPolicy { it.copy(appUpdateRoutePolicy = r) }
        }
        RoutePolicyRow("Обновление Geo-баз (geoip / geosite)", policy.geoRoutePolicy) { r ->
            state.updateNetworkPolicy { it.copy(geoRoutePolicy = r) }
        }
        RoutePolicyRow("Запрос Exit IP", policy.exitIpRoutePolicy) { r ->
            state.updateNetworkPolicy { it.copy(exitIpRoutePolicy = r) }
        }
    }

    // 2. Фоновые обновления и синхронизация
    SettingsCard(
        title = "2. Фоновые обновления и синхронизация",
        icon = Icons.Default.CloudDownload,
        description = "Подписки, манифест дефолтных серверов, релизы ProBel и geo-базы"
    ) {
        SettingSwitchRow(
            title = "Автообновление подписок по расписанию",
            desc = "Периодическая загрузка активных подписок в фоне",
            checked = policy.subAutoUpdateEnabled
        ) { c -> state.updateNetworkPolicy { it.copy(subAutoUpdateEnabled = c) } }

        ChipOptionsRow(
            label = "Интервал обновления подписок",
            options = listOf(15 to "15 мин", 30 to "30 мин", 60 to "1 ч", 180 to "3 ч", 360 to "6 ч", 720 to "12 ч"),
            selected = policy.subUpdateIntervalMinutes
        ) { v -> state.updateNetworkPolicy { it.copy(subUpdateIntervalMinutes = v) } }

        SettingSwitchRow(
            title = "Обновлять подписки при запуске",
            desc = "Проверка актуальности подписок через 1.5 сек после старта",
            checked = policy.subUpdateOnStartup
        ) { c -> state.updateNetworkPolicy { it.copy(subUpdateOnStartup = c) } }

        SettingSwitchRow(
            title = "Докачивать подписки при подключении VPN",
            desc = "Отложенное обновление через 10 сек после подъёма туннеля, если данные устарели",
            checked = policy.subUpdateOnVpnConnect
        ) { c -> state.updateNetworkPolicy { it.copy(subUpdateOnVpnConnect = c) } }

        SettingSwitchRow(
            title = "Синхронизация списка дефолтных подписок (subscriptions.json)",
            desc = "Автоматическая загрузка обновлённого списка встроенных подписок",
            checked = policy.remoteDefaultsSyncEnabled
        ) { c -> state.updateNetworkPolicy { it.copy(remoteDefaultsSyncEnabled = c) } }

        ChipOptionsRow(
            label = "Интервал синхронизации subscriptions.json",
            options = listOf(1 to "1 день", 7 to "7 дней", 30 to "30 дней"),
            selected = policy.remoteDefaultsSyncIntervalDays
        ) { v -> state.updateNetworkPolicy { it.copy(remoteDefaultsSyncIntervalDays = v) } }

        SettingSwitchRow(
            title = "Проверка обновлений приложения (GitHub)",
            desc = "Уведомления о новых релизах ProBel",
            checked = policy.appUpdateCheckEnabled
        ) { c -> state.updateNetworkPolicy { it.copy(appUpdateCheckEnabled = c) } }

        SettingSwitchRow(
            title = "Проверять обновления при запуске",
            desc = "Запрос к GitHub API через 3 сек после старта программы",
            checked = policy.appUpdateCheckOnStartup
        ) { c -> state.updateNetworkPolicy { it.copy(appUpdateCheckOnStartup = c) } }

        ChipOptionsRow(
            label = "Периодическая проверка обновлений на ПК",
            options = listOf(0 to "Только при старте", 1 to "1 ч", 6 to "6 ч", 12 to "12 ч", 24 to "24 ч"),
            selected = policy.appUpdateCheckIntervalHours
        ) { v -> state.updateNetworkPolicy { it.copy(appUpdateCheckIntervalHours = v) } }

        ChipOptionsRow(
            label = "Автообновление Geo-баз (geoip / geosite)",
            options = listOf(0 to "Выкл", 1 to "1 д", 7 to "7 д", 14 to "14 д", 30 to "30 д"),
            selected = policy.geoAutoUpdateDays
        ) { v -> state.updateNetworkPolicy { it.copy(geoAutoUpdateDays = v) } }
    }

    // 3. Живучесть туннеля
    SettingsCard(
        title = "3. Живучесть туннеля (Heartbeat и Multi-Tunnel)",
        icon = Icons.Default.Autorenew,
        description = "Контроль обрывов соединения и фоновые пробы резервных слотов"
    ) {
        SettingSwitchRow(
            title = "Heartbeat (Auto-Failover)",
            desc = "Периодическая 204-проверка туннеля и автопереключение при сбое",
            checked = policy.heartbeatEnabled
        ) { c -> state.updateNetworkPolicy { it.copy(heartbeatEnabled = c) } }

        ChipOptionsRow(
            label = "Интервал Heartbeat",
            options = listOf(10 to "10 с", 30 to "30 с", 60 to "60 с", 120 to "120 с", 300 to "300 с"),
            selected = policy.heartbeatIntervalSec
        ) { v -> state.updateNetworkPolicy { it.copy(heartbeatIntervalSec = v) } }

        ChipOptionsRow(
            label = "Multi-Tunnel: интервал проверки резервов",
            options = listOf(15 to "15 с", 25 to "25 с", 60 to "60 с", 90 to "90 с", 180 to "180 с"),
            selected = policy.multiTunnelStandbyIntervalSec
        ) { v -> state.updateNetworkPolicy { it.copy(multiTunnelStandbyIntervalSec = v) } }

        SettingSwitchRow(
            title = "Multi-Tunnel: автопополнение резервных слотов",
            desc = "Автоматически подбирать замену при падении резервного сервера",
            checked = policy.multiTunnelAutoReplenish
        ) { c -> state.updateNetworkPolicy { it.copy(multiTunnelAutoReplenish = c) } }
    }

    // 4. Проверка сети, арбитраж, Exit IP и Win TUN
    SettingsCard(
        title = "4. Проверка сети, арбитраж, Exit IP и Win TUN",
        icon = Icons.Default.NetworkCheck,
        description = "Детектор БС/ЧС, восстановление при обрывах, Exit IP и самопроверка TUN"
    ) {
        SettingSwitchRow(
            title = "⚠️ Стартовая проверка сети (БС / ЧС)",
            desc = "Критично: отключение ломает автоопределение БС/ЧС и половину сценариев",
            checked = policy.startupNetworkCheckEnabled
        ) { c -> state.updateNetworkPolicy { it.copy(startupNetworkCheckEnabled = c) } }

        SettingSwitchRow(
            title = "⚠️ Арбитраж физической сети при сбоях",
            desc = "Проверяет реальный интернет мимо VPN перед переключением сервера",
            checked = policy.networkArbitrationEnabled
        ) { c -> state.updateNetworkPolicy { it.copy(networkArbitrationEnabled = c) } }

        ChipOptionsRow(
            label = "Интервал Offline Recovery",
            options = listOf(6 to "6 с", 20 to "20 с", 60 to "60 с"),
            selected = policy.offlineRecoveryIntervalSec
        ) { v -> state.updateNetworkPolicy { it.copy(offlineRecoveryIntervalSec = v) } }

        ChipOptionsRow(
            label = "Запрос Exit IP (флаг и IP туннеля)",
            options = listOf(
                ExitIpPolicy.AUTO to "Авто (всегда)",
                ExitIpPolicy.ON_VPN_CONNECT to "При активном VPN",
                ExitIpPolicy.MANUAL_ONLY to "Только вручную",
                ExitIpPolicy.DISABLED to "Выкл"
            ),
            selected = policy.exitIpPolicy
        ) { v -> state.updateNetworkPolicy { it.copy(exitIpPolicy = v) } }

        ChipOptionsRow(
            label = "Самопроверка Windows TUN (v2w-service)",
            options = listOf(
                WinTunSelfTestPolicy.FULL to "Полная",
                WinTunSelfTestPolicy.CUSTOM_URL_ONLY to "Только свой URL",
                WinTunSelfTestPolicy.DISABLED to "Выкл"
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
        title = "5. Адреса проверочных эндпоинтов",
        icon = Icons.Default.Dns,
        description = "Можно заменить стандартные домены (google.com, ya.ru, api.ip.sb) на собственные"
    ) {
        OutlinedTextField(
            value = ipUrlInput,
            onValueChange = { ipUrlInput = it.replace("\r", "").replace("\n", "") },
            label = { Text("URL проверки Exit IP") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = primaryInput,
            onValueChange = { primaryInput = it.replace("\r", "").replace("\n", "") },
            label = { Text("Домен проверки сети №1 (зарубежный)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = fallbackInput,
            onValueChange = { fallbackInput = it.replace("\r", "").replace("\n", "") },
            label = { Text("Домен проверки сети №2 (белый список)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = tunUrlInput,
            onValueChange = { tunUrlInput = it.replace("\r", "").replace("\n", "") },
            label = { Text("URL самопроверки Windows TUN (опционально)") },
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
                Text("Сохранить эндпоинты", fontSize = 12.sp)
            }
            if (endpointsSaved) {
                Text("Сохранено", fontSize = 12.sp, color = AccentMint, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RoutePolicyRow(
    title: String,
    current: ServiceRoutePolicy,
    onSelected: (ServiceRoutePolicy) -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Text(title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
        Spacer(Modifier.height(6.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            SettingsChip("Авто", current == ServiceRoutePolicy.AUTO) { onSelected(ServiceRoutePolicy.AUTO) }
            SettingsChip("Только через VPN", current == ServiceRoutePolicy.VPN_ONLY) { onSelected(ServiceRoutePolicy.VPN_ONLY) }
            SettingsChip("Напрямую (DIRECT)", current == ServiceRoutePolicy.DIRECT_ONLY) { onSelected(ServiceRoutePolicy.DIRECT_ONLY) }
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
