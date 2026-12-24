package com.kiktor.v2whitelist.desktop.state

import com.kiktor.v2whitelist.core.config.xray.XrayGeneratorOptions
import com.kiktor.v2whitelist.core.domain.esap.EsapMode
import com.kiktor.v2whitelist.core.domain.esap.EsapNetworkContext
import com.kiktor.v2whitelist.core.domain.esap.EsapStoreState
import com.kiktor.v2whitelist.core.domain.multitunnel.MultiTunnelConfig
import com.kiktor.v2whitelist.core.domain.multitunnel.MultiTunnelConstants
import com.kiktor.v2whitelist.core.domain.multitunnel.MultiTunnelCoordinator
import com.kiktor.v2whitelist.core.domain.multitunnel.MultiTunnelSnapshot
import com.kiktor.v2whitelist.core.domain.multitunnel.StandbyCandidateFinder
import com.kiktor.v2whitelist.core.domain.network.NetworkStatusChecker
import com.kiktor.v2whitelist.core.domain.ping.NodePingTester
import com.kiktor.v2whitelist.core.domain.security.BackupSecurityPolicy
import com.kiktor.v2whitelist.core.domain.selector.LocationFilterMode
import com.kiktor.v2whitelist.core.domain.selector.SmartServerFilterConfig
import com.kiktor.v2whitelist.core.domain.selector.SmartServerSelector
import com.kiktor.v2whitelist.core.domain.update.UpdateChecker
import com.kiktor.v2whitelist.core.model.AppScenario
import com.kiktor.v2whitelist.core.model.EConfigType
import com.kiktor.v2whitelist.core.model.ProfileItem
import com.kiktor.v2whitelist.core.model.logger.GeekModeLogger
import com.kiktor.v2whitelist.core.model.logger.NetworkAuditRoute
import com.kiktor.v2whitelist.core.model.logger.NetworkAuditStatus
import com.kiktor.v2whitelist.core.model.logger.ServiceNetworkAuditLog
import com.kiktor.v2whitelist.core.model.logger.ServiceNetworkModule
import com.kiktor.v2whitelist.core.model.network.ExitIpPolicy
import com.kiktor.v2whitelist.core.model.network.NetworkActivityPolicy
import com.kiktor.v2whitelist.core.model.network.NetworkActivityPreset
import com.kiktor.v2whitelist.core.model.network.ServiceRoutePolicy
import com.kiktor.v2whitelist.core.model.network.WinTunSelfTestPolicy
import com.kiktor.v2whitelist.core.model.network.withManualEdit
import com.kiktor.v2whitelist.core.model.theme.AppVisualTheme
import com.kiktor.v2whitelist.core.model.update.CheckUpdateResult
import com.kiktor.v2whitelist.core.model.update.TargetPlatform
import com.kiktor.v2whitelist.core.repository.ServerRepository
import com.kiktor.v2whitelist.core.repository.SettingsRepository
import com.kiktor.v2whitelist.core.subscription.defaults.DefaultSubscriptions
import com.kiktor.v2whitelist.core.subscription.model.CustomSubData
import com.kiktor.v2whitelist.core.subscription.network.DeviceHwidInfo
import com.kiktor.v2whitelist.core.subscription.network.GitHostAuthHelper
import com.kiktor.v2whitelist.core.subscription.network.GitHostAuthTokens
import com.kiktor.v2whitelist.core.subscription.network.HwidResponseError
import com.kiktor.v2whitelist.core.subscription.network.HwidSupport
import com.kiktor.v2whitelist.core.subscription.network.SubscriptionFetcher
import com.kiktor.v2whitelist.core.subscription.parser.SubscriptionParser
import com.kiktor.v2whitelist.core.subscription.status.SubStaleMode
import com.kiktor.v2whitelist.core.subscription.status.SubStatusDisplayConfig
import com.kiktor.v2whitelist.core.subscription.status.SubStatusKind
import com.kiktor.v2whitelist.core.subscription.status.SubscriptionStatusEvaluator
import com.kiktor.v2whitelist.core.subscription.tag.ServerTagResolver
import com.kiktor.v2whitelist.desktop.data.DesktopBackupPayload
import com.kiktor.v2whitelist.desktop.data.DesktopFileServerRepository
import com.kiktor.v2whitelist.desktop.data.DesktopFileSettingsRepository
import com.kiktor.v2whitelist.desktop.data.DesktopInspectionStore
import com.kiktor.v2whitelist.desktop.data.DesktopStorageManager
import com.kiktor.v2whitelist.desktop.data.ServerRecord
import com.kiktor.v2whitelist.desktop.data.ServersStorage
import com.kiktor.v2whitelist.desktop.data.SettingsStorage
import com.kiktor.v2whitelist.desktop.engine.AppSplitMode
import com.kiktor.v2whitelist.desktop.engine.AppSplitTunnelingConfig
import com.kiktor.v2whitelist.desktop.engine.DesktopBinaryResolver
import com.kiktor.v2whitelist.desktop.engine.DesktopCoreState
import com.kiktor.v2whitelist.desktop.engine.DesktopEsapManager
import com.kiktor.v2whitelist.desktop.engine.DesktopFullScanManager
import com.kiktor.v2whitelist.desktop.engine.DesktopFullScanMode
import com.kiktor.v2whitelist.desktop.engine.DesktopFullScanUiState
import com.kiktor.v2whitelist.desktop.engine.DesktopMultiTunnelBridge
import com.kiktor.v2whitelist.desktop.engine.DesktopProfileVerifier
import com.kiktor.v2whitelist.desktop.engine.DesktopProxyManager
import com.kiktor.v2whitelist.desktop.engine.DesktopServerListUiState
import com.kiktor.v2whitelist.desktop.engine.DesktopTunManager
import com.kiktor.v2whitelist.desktop.engine.TunEnginePreference
import com.kiktor.v2whitelist.desktop.engine.TunStartFailureReason
import com.kiktor.v2whitelist.desktop.engine.V2WCoreScanner
import com.kiktor.v2whitelist.desktop.engine.XrayDesktopRunner
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID

enum class DesktopTab {
    MAIN,
    SERVERS,
    SUBSCRIPTIONS,
    ESAP,
    GEEK_MODE,
    APPEARANCE,
    SETTINGS
}

enum class SubStatusType {
    UPDATING,
    FAILED,
    NO_SUBS,
    NEUTRAL_UPDATED,
    ACTUAL,
    OUTDATED
}

data class SubscriptionStatusInfo(
    val statusText: String,
    val timeText: String,
    val isActual: Boolean,
    val failedCount: Int,
    val type: SubStatusType = SubStatusType.NO_SUBS
)

class DesktopAppState(
    val serverRepo: ServerRepository = DesktopFileServerRepository(),
    val settingsRepo: SettingsRepository = DesktopFileSettingsRepository(),
    val xrayRunner: XrayDesktopRunner = XrayDesktopRunner(),
    private val scope: CoroutineScope = CoroutineScope(Dispatchers.Default + SupervisorJob()),
    val autoCheckNetworkOnStart: Boolean = true
) {
    private val internalStateScope = CoroutineScope(Dispatchers.Default + SupervisorJob())

    private val jsonHelper = Json {
        ignoreUnknownKeys = true
        isLenient = true
        prettyPrint = false
    }

    val servers: StateFlow<List<Pair<String, ProfileItem>>> = serverRepo.serversFlow
    val coreState: StateFlow<DesktopCoreState> = xrayRunner.coreState
    val lastError: StateFlow<String?> = xrayRunner.lastError
    val logs: StateFlow<List<String>> = GeekModeLogger.logs

    private val _selectedGuid = MutableStateFlow<String?>(serverRepo.getSelectedServerGuid())
    val selectedGuid: StateFlow<String?> = _selectedGuid.asStateFlow()

    private val _scenario = MutableStateFlow(settingsRepo.getAppScenario())
    val scenario: StateFlow<AppScenario> = _scenario.asStateFlow()

    private val _activeTab = MutableStateFlow(DesktopTab.MAIN)
    val activeTab: StateFlow<DesktopTab> = _activeTab.asStateFlow()

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _pingMap = MutableStateFlow<Map<String, Long>>(emptyMap())
    val pingMap: StateFlow<Map<String, Long>> = _pingMap.asStateFlow()

    private val _isUpdatingSub = MutableStateFlow(false)
    val isUpdatingSub: StateFlow<Boolean> = _isUpdatingSub.asStateFlow()
    val updatingSubIds = MutableStateFlow<Set<String>>(emptySet())

    private val _isV2WScanning = MutableStateFlow(false)
    val isV2WScanning: StateFlow<Boolean> = _isV2WScanning.asStateFlow()

    private val _smartConnectStatus = MutableStateFlow<String?>(null)
    val smartConnectStatus: StateFlow<String?> = _smartConnectStatus.asStateFlow()

    // --- Управление подписками (полный KMP список как в Android) ---
    private val _subscriptions = MutableStateFlow<List<CustomSubData>>(emptyList())
    val subscriptions: StateFlow<List<CustomSubData>> = _subscriptions.asStateFlow()

    private val _removedSubIds = MutableStateFlow<Set<String>>(emptySet())
    val removedSubIds: StateFlow<Set<String>> = _removedSubIds.asStateFlow()

    // Тикер для периодического пересчёта относительного времени подписки ("прошло X мин")
    private val _statusTick = MutableStateFlow(System.currentTimeMillis())

    // Настройки отображения статуса подписок на главном экране (раздел Оформление)
    val subShowStalenessStatus = MutableStateFlow(settingsRepo.getBoolean("pref_sub_show_staleness", false))
    val subStaleMode = MutableStateFlow(SubStaleMode.fromString(settingsRepo.getString("pref_sub_stale_mode", SubStaleMode.CALENDAR_HOUR.name)))
    val subStaleTimeoutMinutes = MutableStateFlow(
        settingsRepo.getInt("pref_sub_stale_timeout_min", 60)
            .coerceIn(SubscriptionStatusEvaluator.MIN_TIMEOUT_MINUTES, SubscriptionStatusEvaluator.MAX_TIMEOUT_MINUTES)
    )
    val subShowFailedStatus = MutableStateFlow(settingsRepo.getBoolean("pref_sub_show_failed", true))
    val subShowElapsedTime = MutableStateFlow(settingsRepo.getBoolean("pref_sub_show_elapsed", true))

    private val subStatusDisplayConfig: StateFlow<SubStatusDisplayConfig> = combine(
        subShowStalenessStatus,
        subStaleMode,
        subStaleTimeoutMinutes,
        subShowFailedStatus,
        subShowElapsedTime
    ) { showStale, mode, timeoutMin, showFailed, showElapsed ->
        SubStatusDisplayConfig(
            showStalenessStatus = showStale,
            staleMode = mode,
            staleTimeoutMinutes = timeoutMin,
            showFailedStatus = showFailed,
            showElapsedTime = showElapsed
        )
    }.stateIn(internalStateScope, SharingStarted.Eagerly, SubStatusDisplayConfig())

    // Счётчик сохранений/сбросов для синхронизации локального состояния экрана настроек
    val settingsRevision = MutableStateFlow(0L)

    // Статус подписок на главном экране
    val subscriptionStatus: StateFlow<SubscriptionStatusInfo> = combine(
        _subscriptions,
        _isUpdatingSub,
        _statusTick,
        subStatusDisplayConfig
    ) { subs, updating, _, cfg ->
        calculateSubscriptionStatus(subs, updating, cfg)
    }.stateIn(
        internalStateScope,
        SharingStarted.Eagerly,
        SubscriptionStatusInfo("Нет подписок", "", false, 0)
    )

    // Серверы, отфильтрованные по текущему выбранному сценарию (Авто, БС, ЧС, YouTube)
    val scenarioFilteredServers: StateFlow<List<Pair<String, ProfileItem>>> = combine(servers, _scenario, _subscriptions) { serverList, sc, subList ->
        filterServersByScenario(serverList, sc, subList)
    }.stateIn(internalStateScope, SharingStarted.Eagerly, emptyList())

    // Диалог настройки режима работы, скорости и проверки сервисов
    val showModeSettingsDialog = MutableStateFlow(false)

    // Фильтр локаций серверов (1-в-1 как в Android версии)
    val showLocationFilterDialog = MutableStateFlow(false)
    val locationFilterMode = MutableStateFlow(LocationFilterMode.fromString(settingsRepo.getString("pref_location_filter_mode", "EXCLUDE")))
    val locationFilterSet = MutableStateFlow<Set<String>>(
        try {
            val s = settingsRepo.getString("pref_location_filter_set", "")
            if (s.isNotBlank()) jsonHelper.decodeFromString<Set<String>>(s) else ServerTagResolver.getDefaultFilterSet()
        } catch (_: Exception) {
            ServerTagResolver.getDefaultFilterSet()
        }
    )

    val availableLocations: StateFlow<List<Map.Entry<String, Int>>> = combine(servers, _subscriptions) { serverList, subList ->
        val disabledSubIds = subList.filter { !it.enabled }.map { it.id }.toSet()
        val subRegexMap = subList.associate { it.id to it.groupRegex }
        val map = mutableMapOf<String, Int>()
        for ((_, profile) in serverList) {
            if (disabledSubIds.contains(profile.subscriptionId)) continue
            val regex = subRegexMap[profile.subscriptionId] ?: ""
            val tag = ServerTagResolver.resolveServerTag(profile.remarks, regex)
            map[tag] = (map[tag] ?: 0) + 1
        }
        map.entries.sortedByDescending { it.value }
    }.stateIn(internalStateScope, SharingStarted.Eagerly, emptyList())

    val subscriptionUrl = MutableStateFlow(settingsRepo.getString("subscription_url"))
    val xrayBinaryPath = MutableStateFlow(settingsRepo.getString("xray_path"))
    val v2wScanPath = MutableStateFlow(settingsRepo.getString("v2w_scan_path"))
    val httpPort = MutableStateFlow(settingsRepo.getHttpPort())
    val socksPort = MutableStateFlow(settingsRepo.getSocksPort())

    val isSystemProxyActive = MutableStateFlow(DesktopProxyManager.isSystemProxyEnabled())
    val autoEnableSystemProxy = MutableStateFlow(settingsRepo.getBoolean("auto_enable_system_proxy", true))
    val allowLan = MutableStateFlow(settingsRepo.getBoolean("allow_lan", false))
    val clipboardNotice = MutableStateFlow<String?>(null)

    // По умолчанию используем полный режим (TUN) на всех платформах до явного переключения пользователем
    val routingMode = MutableStateFlow(
        settingsRepo.getString("pref_routing_mode", "").let { saved ->
            if (saved == "TUN" || saved == "PROXY") saved
            else "TUN"
        }
    )
    val uiTheme = MutableStateFlow(settingsRepo.getString("ui_theme", "CYAN"))
    val uiCompactCards = MutableStateFlow(settingsRepo.getBoolean("ui_compact_cards", false))
    val minimizeToTray = MutableStateFlow(settingsRepo.getBoolean("minimize_to_tray", true))
    val windowsServiceDisabledByUser = MutableStateFlow(settingsRepo.getBoolean("pref_windows_service_disabled", false))
    val stopServiceOnExit = MutableStateFlow(settingsRepo.getBoolean("pref_stop_service_on_exit", false))

    // TUN & Sudo сессия (хранится только в памяти на время работы приложения)
    private enum class PendingSudoAction {
        NONE,
        START_SMART_CONNECT,
        SWITCH_TO_NEXT_SERVER,
        CONNECT_CURRENT,
        APPLY_TUN_MODE
    }
    var sessionSudoPassword: String? = null
        private set
    val showSudoDialog = MutableStateFlow(false)
    val sudoError = MutableStateFlow<String?>(null)
    val isVerifyingSudo = MutableStateFlow(false)
    private var pendingSudoAction: PendingSudoAction = PendingSudoAction.NONE

    // Предупреждение о несохраненных настройках при смене экрана
    val showUnsavedSettingsDialog = MutableStateFlow(false)
    var pendingTabToNavigate: DesktopTab? = null
    var isSettingsDirty: (() -> Boolean)? = null
    var saveSettingsAction: (() -> Unit)? = null
    var discardSettingsAction: (() -> Unit)? = null

    // Оформление
    val visualTheme = MutableStateFlow(
        AppVisualTheme.fromId(settingsRepo.getString("pref_visual_theme", AppVisualTheme.DEFAULT.id))
    )
    val themeMode = MutableStateFlow(settingsRepo.getString("pref_theme_mode", "DARK")) // SYSTEM, LIGHT, DARK
    val themePalette = MutableStateFlow(settingsRepo.getString("pref_theme_palette", "CYAN")) // CYAN, BLUE, MINT, PURPLE, AMBER, ROSE
    val pureBlackAmoled = MutableStateFlow(settingsRepo.getBoolean("pref_amoled_black", false))
    val appLanguage = MutableStateFlow(settingsRepo.getString("pref_app_language", "RU")) // SYSTEM, RU, EN, FA, ZH
    val meshGradientEnabled = MutableStateFlow(settingsRepo.getBoolean("pref_mesh_gradient_enabled", false))
    val meshGradientMode = MutableStateFlow(settingsRepo.getString("pref_mesh_gradient_mode", "STATIC")) // STATIC, BREATHING, REACTIVE

    val networkStatus = MutableStateFlow(NetworkStatusChecker.STATUS_FULL_INTERNET)
    val isPhysicalNetworkOffline = MutableStateFlow(false)
    val publicIpInfo = MutableStateFlow<String?>(null)
    val isCheckingNetwork = MutableStateFlow(false)

    val subscriptionUserAgent = MutableStateFlow(settingsRepo.getString("subscription_user_agent", "v2rayNG/1.10.x"))
    val subscriptionUpdateOnlyViaProxy = MutableStateFlow(settingsRepo.getBoolean("subscription_update_only_via_proxy", false))
    val subscriptionThreads = MutableStateFlow(settingsRepo.getInt("subscription_threads", 15).coerceIn(1, 20))
    val subscriptionAutoUpdate = MutableStateFlow(settingsRepo.getBoolean("subscription_auto_update", true))
    val subscriptionUpdateIntervalMinutes = MutableStateFlow(settingsRepo.getInt("subscription_update_interval_minutes", 30))
    val subscriptionUpdateOnStartup = MutableStateFlow(settingsRepo.getBoolean("subscription_update_on_startup", true))
    val yandexTranslateUpdateEnabled = MutableStateFlow(settingsRepo.getBoolean("pref_yandex_translate_update", false))

    // Сплит-туннелинг и раздельная маршрутизация
    val domainSplitTunnelingEnabled = MutableStateFlow(settingsRepo.getBoolean("pref_domain_split_tunneling", true))
    val domainWhitelistMode = MutableStateFlow(settingsRepo.getBoolean("pref_domain_whitelist_mode", false))
    val bypassRussianServices = MutableStateFlow(settingsRepo.getBoolean("pref_bypass_russian_services", true))
    val customDirectDomains = MutableStateFlow(settingsRepo.getString("custom_direct_domains", ""))
    val customProxyDomains = MutableStateFlow(settingsRepo.getString("custom_proxy_domains", ""))

    // Раздельное туннелирование по приложениям (TUN) и выбор TUN-драйвера
    val tunEnginePreference = MutableStateFlow(
        TunEnginePreference.fromString(settingsRepo.getString("pref_tun_engine", TunEnginePreference.AUTO.name))
    )
    val appSplitTunnelingEnabled = MutableStateFlow(settingsRepo.getBoolean("pref_app_split_enabled", false))
    val appSplitTunnelingMode = MutableStateFlow(
        AppSplitMode.fromString(settingsRepo.getString("pref_app_split_mode", AppSplitMode.BYPASS.name))
    )
    val appSplitDirectApps = MutableStateFlow(
        parseAppSplitList(settingsRepo.getString("pref_app_split_direct_apps", ""))
    )
    val appSplitProxyApps = MutableStateFlow(
        parseAppSplitList(settingsRepo.getString("pref_app_split_proxy_apps", ""))
    )
    val showAppSplitDialog = MutableStateFlow(false)

    private fun parseAppSplitList(raw: String): List<String> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return emptyList()
        return try {
            jsonHelper.decodeFromString<List<String>>(trimmed)
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinctBy { it.lowercase() }
        } catch (_: Exception) {
            trimmed.split(",", "\n")
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinctBy { it.lowercase() }
        }
    }

    // Личный прокси как конечный узел (цепочка: SmartConnect -> Конечный узел)
    val useCustomEndpoint = MutableStateFlow(settingsRepo.getBoolean("pref_custom_endpoint_enabled", false))
    val customEndpointUrl = MutableStateFlow(settingsRepo.getString("pref_custom_endpoint_url", ""))
    val customEndpointSubUrl = MutableStateFlow(settingsRepo.getString("pref_custom_endpoint_sub_url", ""))
    val endpointE2eCheckEnabled = MutableStateFlow(settingsRepo.getBoolean("pref_endpoint_e2e_check_enabled", true))

    // Личные сервера (Personal Servers)
    val personalServersEnabled = MutableStateFlow(settingsRepo.getBoolean("pref_personal_servers_enabled", false))
    val personalSelectedGuid = MutableStateFlow(settingsRepo.getString("pref_personal_selected_guid", ""))
    val personalIgnoreExitNode = MutableStateFlow(settingsRepo.getBoolean("pref_personal_ignore_exit_node", true))
    val personalAutoConnectOnStartup = MutableStateFlow(settingsRepo.getBoolean("pref_personal_auto_connect", true))
    val personalFallbackPublic = MutableStateFlow(settingsRepo.getBoolean("pref_personal_fallback_public", true))
    val personalBlacklistRule = MutableStateFlow(
        try {
            com.kiktor.v2whitelist.core.model.NetworkBindingRule.valueOf(
                settingsRepo.getString("pref_personal_blacklist_rule", com.kiktor.v2whitelist.core.model.NetworkBindingRule.USE_PERSONAL_AUTO.name)
            )
        } catch (_: Exception) {
            com.kiktor.v2whitelist.core.model.NetworkBindingRule.USE_PERSONAL_AUTO
        }
    )
    val personalWhitelistRule = MutableStateFlow(
        try {
            com.kiktor.v2whitelist.core.model.NetworkBindingRule.valueOf(
                settingsRepo.getString("pref_personal_whitelist_rule", com.kiktor.v2whitelist.core.model.NetworkBindingRule.USE_PUBLIC_SUBS.name)
            )
        } catch (_: Exception) {
            com.kiktor.v2whitelist.core.model.NetworkBindingRule.USE_PUBLIC_SUBS
        }
    )

    // Ручной выбор сервера vs сценарий (Авто, БС, ЧС, YouTube)
    val isManualSelection = MutableStateFlow(settingsRepo.getBoolean("pref_manual_server_selected", false))

    // Geek Mode state
    val globalSni = MutableStateFlow(settingsRepo.getString("pref_global_sni", ""))
    val cloudflareIp = MutableStateFlow(settingsRepo.getString("pref_cloudflare_ip", ""))
    val customUserAgent = MutableStateFlow(settingsRepo.getString("pref_custom_user_agent", "Auto (Default)"))
    val exitIp = MutableStateFlow<String?>(null)
    val exitIpError = MutableStateFlow<String?>(null)
    val isPingingVip = MutableStateFlow(false)
    val isFindingVip = MutableStateFlow(false)
    val isForcePinging = MutableStateFlow(false)
    val vipGuids: StateFlow<Set<String>> = serverRepo.vipGuidsFlow
    val vipCacheLimit = MutableStateFlow(settingsRepo.getInt("pref_vip_cache_limit", 5).coerceIn(1, 100))

    // Расширенные настройки ядра и VPN
    val smartConnectBatchSize = MutableStateFlow(settingsRepo.getInt("pref_smart_batch_size", 20))
    val verifyConcurrency = MutableStateFlow(settingsRepo.getInt("pref_verify_concurrency", 4).coerceIn(1, 10))
    val isWindowsServiceAvailable = MutableStateFlow(false)
    val windowsServiceInfo = MutableStateFlow(com.kiktor.v2whitelist.desktop.engine.WindowsServiceInfo())
    val smartDistributionPreset = MutableStateFlow(settingsRepo.getString("pref_smart_distribution", "EQUAL"))
    val useV2WCore = MutableStateFlow(settingsRepo.getBoolean("pref_use_v2w_core", true))
    val useFallbackScanner = MutableStateFlow(settingsRepo.getBoolean("pref_use_fallback_scanner", true))
    val tcpPrecheckConcurrency = MutableStateFlow(settingsRepo.getInt("pref_tcp_precheck_concurrency", 100).coerceIn(1, 200))
    val v2wCoreSockets = MutableStateFlow(settingsRepo.getInt("pref_v2w_core_sockets", 35).coerceIn(1, 100))
    val v2wFullVerifyMode = MutableStateFlow(settingsRepo.getBoolean("pref_v2w_full_verify_mode", true))

    val removeInsecureProfiles = MutableStateFlow(settingsRepo.getBoolean("pref_remove_insecure_profiles", true))
    val testProfileBeforeConnect = MutableStateFlow(settingsRepo.getBoolean("pref_test_before_connect", true))
    val serviceCheckEnabled = MutableStateFlow(settingsRepo.getBoolean("pref_service_check_enabled", false))
    val servicesList = MutableStateFlow(
        com.kiktor.v2whitelist.core.model.servicecheck.ServiceCheckItem.parseList(
            settingsRepo.getString("pref_service_check_items", "")
        )
    )
    val showServiceCheckDialog = MutableStateFlow(false)
    val isCheckingServices = MutableStateFlow(false)
    val serviceCheckResults = MutableStateFlow<List<com.kiktor.v2whitelist.core.model.servicecheck.ServiceCheckResult>?>(null)

    val speedTestOnCheck = MutableStateFlow(settingsRepo.getBoolean("pref_speed_test_on_check", true))
    val speedTestDownloadBytes = MutableStateFlow(
        settingsRepo.getInt("pref_speed_test_bytes", 2000000).let { if (it < 10000) 2000000 else it }
    )
    val speedTestTimeoutMs = MutableStateFlow(
        settingsRepo.getInt("pref_speed_test_timeout_ms", 3000).let { if (it < 500) 3000 else it }
    )
    val minSpeedThresholdMbps = MutableStateFlow(
        (settingsRepo.getString("pref_min_speed_mbps", "1.0").toDoubleOrNull() ?: 1.0).let { if (it < 0.0) 1.0 else it }
    )

    val autoFailover = MutableStateFlow(settingsRepo.getBoolean("pref_auto_failover", true))
    val heartbeatIntervalSeconds = MutableStateFlow(settingsRepo.getInt("pref_heartbeat_interval", 30))
    val smartFailover = MutableStateFlow(settingsRepo.getBoolean("pref_smart_failover", true))
    val failoverDegradationThresholdKb = MutableStateFlow(settingsRepo.getInt("pref_failover_degradation_kb", 3))
    val failoverStuckDurationSeconds = MutableStateFlow(settingsRepo.getInt("pref_failover_stuck_sec", 3))

    val multiTunnelEnabled = MutableStateFlow(settingsRepo.getBoolean(MultiTunnelConstants.PREF_ENABLED, false))
    val multiTunnelCount = MutableStateFlow(
        settingsRepo.getInt(MultiTunnelConstants.PREF_TUNNEL_COUNT, MultiTunnelConstants.MIN_TUNNEL_COUNT)
            .coerceIn(MultiTunnelConstants.MIN_TUNNEL_COUNT, MultiTunnelConstants.MAX_TUNNEL_COUNT)
    )
    val multiTunnelAutoReplenish = MutableStateFlow(settingsRepo.getBoolean(MultiTunnelConstants.PREF_AUTO_REPLENISH, true))

    val networkCheckEnabled = MutableStateFlow(settingsRepo.getBoolean("pref_network_check_enabled", true))
    val networkCheckPrimaryDomain = MutableStateFlow(settingsRepo.getString("pref_net_check_primary", "google.com"))
    val networkCheckFallbackDomain = MutableStateFlow(settingsRepo.getString("pref_net_check_fallback", "ya.ru"))

    val autoCheckUpdates = MutableStateFlow(settingsRepo.getBoolean("pref_auto_check_updates", true))
    val receiveBetaUpdates = MutableStateFlow(settingsRepo.getBoolean("pref_receive_beta_updates", false))
    val githubToken = MutableStateFlow(settingsRepo.getString("pref_token_github", ""))
    val gitlabToken = MutableStateFlow(settingsRepo.getString("pref_token_gitlab", ""))
    val codebergToken = MutableStateFlow(settingsRepo.getString("pref_token_codeberg", ""))
    val deviceHwid = MutableStateFlow(loadOrCreateDeviceHwid())

    private fun loadOrCreateDeviceHwid(): String {
        val existing = settingsRepo.getString("pref_device_hwid", "")
        if (HwidSupport.isValidHwid(existing)) return existing.trim().lowercase()
        val bytes = ByteArray(16)
        java.security.SecureRandom().nextBytes(bytes)
        val generated = HwidSupport.generateHwid(bytes)
        settingsRepo.setString("pref_device_hwid", generated)
        return generated
    }

    fun regenerateDeviceHwid(): String {
        val bytes = ByteArray(16)
        java.security.SecureRandom().nextBytes(bytes)
        val generated = HwidSupport.generateHwid(bytes)
        settingsRepo.setString("pref_device_hwid", generated)
        deviceHwid.value = generated
        return generated
    }

    internal fun currentDeviceHwidInfo(): DeviceHwidInfo {
        val os = when {
            DesktopProxyManager.isWindows -> "windows"
            DesktopProxyManager.isMac -> "macos"
            else -> "linux"
        }
        val verOs = System.getProperty("os.version").orEmpty()
        val model = "${System.getProperty("os.name").orEmpty()} (${System.getProperty("os.arch").orEmpty()})".trim()
        return DeviceHwidInfo(
            hwid = deviceHwid.value,
            deviceOs = os,
            verOs = verOs,
            deviceModel = model
        )
    }

    internal fun subscriptionHeadersProvider(sub: CustomSubData): (String) -> Map<String, String> {
        val tokens = currentGitTokens()
        val hwidHeaders = if (sub.sendHwid) HwidSupport.buildHeaders(currentDeviceHwidInfo()) else emptyMap()
        return { url ->
            val gitHeaders = GitHostAuthHelper.authHeadersForUrl(url, tokens)
            if (gitHeaders.isEmpty()) hwidHeaders
            else hwidHeaders + gitHeaders
        }
    }

    private fun formatHwidErrorMessage(subName: String, err: HwidResponseError): String = when (err) {
        HwidResponseError.MAX_DEVICES_REACHED -> "$subName: Достигнут лимит устройств по этой подписке"
        HwidResponseError.NOT_SUPPORTED -> "$subName: Сервер не поддерживает HWID"
    }

    internal fun currentGitTokens(): GitHostAuthTokens = GitHostAuthTokens(
        githubToken = githubToken.value,
        gitlabToken = gitlabToken.value,
        codebergToken = codebergToken.value
    )

    internal fun gitAuthHeadersProvider(): (String) -> Map<String, String> {
        val tokens = currentGitTokens()
        return { url -> GitHostAuthHelper.authHeadersForUrl(url, tokens) }
    }
    val connectionCheckServiceUrl = MutableStateFlow(settingsRepo.getString("pref_conn_check_url", "https://api.ip.sb/geoip"))
    val tunSelfTestUrl = MutableStateFlow(settingsRepo.getString("pref_tun_self_test_url", ""))

    val networkControlDisclaimerAccepted = MutableStateFlow(
        settingsRepo.getBoolean("pref_network_control_disclaimer_accepted", false)
    )
    val networkPolicy = MutableStateFlow(loadOrMigrateNetworkPolicy())

    private fun loadOrMigrateNetworkPolicy(): NetworkActivityPolicy {
        val raw = settingsRepo.getString("pref_network_activity_policy_json", "")
        NetworkActivityPolicy.fromJsonOrNull(raw)?.let { return it }

        val base = NetworkActivityPolicy.forPreset(NetworkActivityPreset.STANDARD)
        val subAuto = settingsRepo.getBoolean("subscription_auto_update", base.subAutoUpdateEnabled)
        val subInterval = settingsRepo.getInt("subscription_update_interval_minutes", base.subUpdateIntervalMinutes)
            .coerceIn(15, 10080)
        val subOnStart = settingsRepo.getBoolean("subscription_update_on_startup", base.subUpdateOnStartup)
        val subOnlyProxy = settingsRepo.getBoolean("subscription_update_only_via_proxy", false)
        val autoUpdates = settingsRepo.getBoolean("pref_auto_check_updates", base.appUpdateCheckEnabled)
        val geoDays = settingsRepo.getInt("pref_geo_auto_update_days", base.geoAutoUpdateDays).coerceIn(0, 90)
        val failover = settingsRepo.getBoolean("pref_auto_failover", base.heartbeatEnabled)
        val heartbeat = settingsRepo.getInt("pref_heartbeat_interval", base.heartbeatIntervalSec).coerceIn(5, 3600)
        val smartFail = settingsRepo.getBoolean("pref_smart_failover", base.trafficStallEnabled)
        val netCheck = settingsRepo.getBoolean("pref_network_check_enabled", base.startupNetworkCheckEnabled)
        val multiReplenish = settingsRepo.getBoolean(MultiTunnelConstants.PREF_AUTO_REPLENISH, base.multiTunnelAutoReplenish)

        val candidate = base.copy(
            subAutoUpdateEnabled = subAuto,
            subUpdateIntervalMinutes = subInterval,
            subUpdateOnStartup = subOnStart,
            subRoutePolicy = if (subOnlyProxy) ServiceRoutePolicy.VPN_ONLY else ServiceRoutePolicy.AUTO,
            appUpdateCheckEnabled = autoUpdates,
            geoAutoUpdateDays = geoDays,
            heartbeatEnabled = failover,
            heartbeatIntervalSec = heartbeat,
            trafficStallEnabled = smartFail,
            startupNetworkCheckEnabled = netCheck,
            networkArbitrationEnabled = netCheck,
            multiTunnelAutoReplenish = multiReplenish
        ).normalized()
        val migrated = candidate.copy(preset = NetworkActivityPolicy.detectPreset(candidate))
        settingsRepo.setString("pref_network_activity_policy_json", migrated.toJson())
        return migrated
    }

    fun acceptNetworkControlDisclaimer() {
        networkControlDisclaimerAccepted.value = true
        settingsRepo.setBoolean("pref_network_control_disclaimer_accepted", true)
    }

    fun applyNetworkPreset(preset: NetworkActivityPreset) {
        saveAndApplyNetworkPolicy(NetworkActivityPolicy.forPreset(preset))
    }

    fun updateNetworkPolicy(transform: (NetworkActivityPolicy) -> NetworkActivityPolicy) {
        saveAndApplyNetworkPolicy(networkPolicy.value.withManualEdit(transform))
    }

    fun saveNetworkControlEndpoints(
        delayOrIpUrl: String,
        primaryNetDomain: String,
        fallbackNetDomain: String,
        tunSelfTestUrlVal: String
    ) {
        val cleanIpUrl = sanitizeSingleLineInput(delayOrIpUrl)
        val cleanPrimary = sanitizeSingleLineInput(primaryNetDomain).ifBlank { "google.com" }
        val cleanFallback = sanitizeSingleLineInput(fallbackNetDomain).ifBlank { "ya.ru" }
        val cleanTunSelfTest = sanitizeSingleLineInput(tunSelfTestUrlVal)

        connectionCheckServiceUrl.value = cleanIpUrl
        networkCheckPrimaryDomain.value = cleanPrimary
        networkCheckFallbackDomain.value = cleanFallback
        tunSelfTestUrl.value = cleanTunSelfTest

        settingsRepo.runBatch {
            settingsRepo.setString("pref_conn_check_url", cleanIpUrl)
            settingsRepo.setString("pref_net_check_primary", cleanPrimary)
            settingsRepo.setString("pref_net_check_fallback", cleanFallback)
            settingsRepo.setString("pref_tun_self_test_url", cleanTunSelfTest)
        }
        settingsRevision.value++
    }

    private fun saveAndApplyNetworkPolicy(policy: NetworkActivityPolicy) {
        val normalized = policy.normalized()
        val finalPolicy = normalized.copy(preset = NetworkActivityPolicy.detectPreset(normalized))
        networkPolicy.value = finalPolicy
        subscriptionAutoUpdate.value = finalPolicy.subAutoUpdateEnabled
        subscriptionUpdateIntervalMinutes.value = finalPolicy.subUpdateIntervalMinutes
        subscriptionUpdateOnStartup.value = finalPolicy.subUpdateOnStartup
        subscriptionUpdateOnlyViaProxy.value = finalPolicy.subRoutePolicy == ServiceRoutePolicy.VPN_ONLY
        autoCheckUpdates.value = finalPolicy.appUpdateCheckEnabled
        geoAutoUpdateIntervalDays.value = finalPolicy.geoAutoUpdateDays
        autoFailover.value = finalPolicy.heartbeatEnabled
        heartbeatIntervalSeconds.value = finalPolicy.heartbeatIntervalSec
        smartFailover.value = finalPolicy.trafficStallEnabled
        networkCheckEnabled.value = finalPolicy.startupNetworkCheckEnabled
        multiTunnelAutoReplenish.value = finalPolicy.multiTunnelAutoReplenish

        settingsRepo.runBatch {
            settingsRepo.setString("pref_network_activity_policy_json", finalPolicy.toJson())
            settingsRepo.setBoolean("subscription_auto_update", finalPolicy.subAutoUpdateEnabled)
            settingsRepo.setInt("subscription_update_interval_minutes", finalPolicy.subUpdateIntervalMinutes)
            settingsRepo.setBoolean("subscription_update_on_startup", finalPolicy.subUpdateOnStartup)
            settingsRepo.setBoolean("subscription_update_only_via_proxy", finalPolicy.subRoutePolicy == ServiceRoutePolicy.VPN_ONLY)
            settingsRepo.setBoolean("pref_auto_check_updates", finalPolicy.appUpdateCheckEnabled)
            settingsRepo.setInt("pref_geo_auto_update_days", finalPolicy.geoAutoUpdateDays)
            settingsRepo.setBoolean("pref_auto_failover", finalPolicy.heartbeatEnabled)
            settingsRepo.setInt("pref_heartbeat_interval", finalPolicy.heartbeatIntervalSec)
            settingsRepo.setBoolean("pref_smart_failover", finalPolicy.trafficStallEnabled)
            settingsRepo.setBoolean("pref_network_check_enabled", finalPolicy.startupNetworkCheckEnabled)
            settingsRepo.setBoolean(MultiTunnelConstants.PREF_AUTO_REPLENISH, finalPolicy.multiTunnelAutoReplenish)
        }
        settingsRevision.value++
        restartPeriodicSubscriptionUpdates()
        restartPeriodicAppUpdateCheck()
    }

    // Обновления приложения ПроБел
    val isCheckingAppUpdate = MutableStateFlow(false)
    val availableAppUpdate = MutableStateFlow<CheckUpdateResult?>(null)
    val showAppUpdateDialog = MutableStateFlow(false)
    val appUpdateCheckMessage = MutableStateFlow<String?>(null)

    // Предупреждение о конфликтах с Zapret / сторонними TUN/VPN
    val conflictWarning = MutableStateFlow<com.kiktor.v2whitelist.desktop.engine.NetworkConflictWarning?>(null)
    private var conflictDismissedSignature: String? = null

    // Автообновление geoip.dat / geosite.dat
    val geoAutoUpdateIntervalDays = MutableStateFlow(settingsRepo.getInt("pref_geo_auto_update_days", 7).coerceIn(0, 30))
    val geoAssetsSource = MutableStateFlow(
        com.kiktor.v2whitelist.desktop.engine.DesktopGeoAssetsUpdater.normalizeSource(
            settingsRepo.getString(
                "pref_geo_files_sources",
                com.kiktor.v2whitelist.desktop.engine.DesktopGeoAssetsUpdater.DEFAULT_GEO_SOURCE
            )
        )
    )
    val geoAssetsLastUpdatedMs = MutableStateFlow(
        com.kiktor.v2whitelist.desktop.engine.DesktopGeoAssetsUpdater.getEffectiveLastUpdatedMillis(
            settingsRepo.getString("pref_geo_assets_last_update_ms", "").toLongOrNull() ?: 0L
        )
    )
    val isUpdatingGeoAssets = MutableStateFlow(false)
    val geoUpdateMessage = MutableStateFlow<String?>(null)

    // Базовые параметры VPN и ядра
    val preferIpv6 = MutableStateFlow(settingsRepo.getBoolean("pref_prefer_ipv6", false))
    val useLocalDns = MutableStateFlow(settingsRepo.getBoolean("pref_use_local_dns", true))
    val useFakeDns = MutableStateFlow(settingsRepo.getBoolean("pref_use_fakedns", false))
    val additionalHttpProxy = MutableStateFlow(settingsRepo.getBoolean("pref_add_http_proxy", false))
    val vpnDns = MutableStateFlow(settingsRepo.getString("pref_vpn_dns", "1.1.1.1"))
    val vpnBypassLan = MutableStateFlow(settingsRepo.getBoolean("pref_vpn_bypass_lan", true))
    val vpnInterfaceAddress = MutableStateFlow(settingsRepo.getString("pref_vpn_address", "10.10.14.1"))
    val vpnMtu = MutableStateFlow(settingsRepo.getInt("pref_vpn_mtu", 1500))

    val sniffingEnabled = MutableStateFlow(settingsRepo.getBoolean("pref_sniffing_enabled", true))
    val routeOnly = MutableStateFlow(settingsRepo.getBoolean("pref_route_only", false))
    val allowInsecure = MutableStateFlow(settingsRepo.getBoolean("pref_allow_insecure", false))
    val localProxyPort = MutableStateFlow(settingsRepo.getInt("pref_local_proxy_port", settingsRepo.getSocksPort()))
    val localProxyAuthEnabled = MutableStateFlow(settingsRepo.getBoolean("pref_local_proxy_auth_enabled", false))
    val localProxyLogin = MutableStateFlow(settingsRepo.getString("pref_local_proxy_login", ""))
    val localProxyPassword = MutableStateFlow(settingsRepo.getString("pref_local_proxy_pass", ""))
    val remoteDns = MutableStateFlow(settingsRepo.getString("pref_remote_dns", "1.1.1.1"))
    val internalDns = MutableStateFlow(settingsRepo.getString("pref_internal_dns", "77.88.8.8"))
    val dnsHosts = MutableStateFlow(settingsRepo.getString("pref_dns_hosts", ""))

    val muxEnabled = MutableStateFlow(settingsRepo.getBoolean("pref_mux_enabled", false))
    val muxTcpConcurrency = MutableStateFlow(settingsRepo.getInt("pref_mux_tcp", 8))
    val muxXudpConcurrency = MutableStateFlow(settingsRepo.getInt("pref_mux_xudp", 8))

    val fragmentEnabled = MutableStateFlow(settingsRepo.getBoolean("pref_fragment_enabled", false))
    val fragmentLength = MutableStateFlow(settingsRepo.getString("pref_fragment_length", "50-100"))
    val fragmentInterval = MutableStateFlow(settingsRepo.getString("pref_fragment_interval", "10-20"))
    val fragmentPackets = MutableStateFlow(settingsRepo.getString("pref_fragment_packets", "tlshello"))

    @Volatile
    private var activeTunBindInterface: String? = null

    private val isSyncingRemoteDefaults = java.util.concurrent.atomic.AtomicBoolean(false)
    private val _isSyncingRemoteDefaultsState = MutableStateFlow(false)
    val isSyncingRemoteDefaultsState: StateFlow<Boolean> = _isSyncingRemoteDefaultsState.asStateFlow()

    private val _remoteDefaultsLastSyncMs = MutableStateFlow(
        settingsRepo.getString("pref_remote_defaults_last_sync_ms", "0").toLongOrNull() ?: 0L
    )
    val remoteDefaultsLastSyncMs: StateFlow<Long> = _remoteDefaultsLastSyncMs.asStateFlow()

    private val _remoteDefaultsManifestUpdatedAt = MutableStateFlow(
        com.kiktor.v2whitelist.core.subscription.defaults.RemoteDefaultSubscriptionsSync.extractManifestUpdatedAt(
            settingsRepo.getString("pref_remote_defaults_cache_json", "")
        )
    )
    val remoteDefaultsManifestUpdatedAt: StateFlow<String> = _remoteDefaultsManifestUpdatedAt.asStateFlow()

    private val _remoteDefaultsLastOutcome = MutableStateFlow<
        com.kiktor.v2whitelist.core.subscription.defaults.RemoteDefaultsSyncOutcome?
    >(null)
    val remoteDefaultsLastOutcome: StateFlow<
        com.kiktor.v2whitelist.core.subscription.defaults.RemoteDefaultsSyncOutcome?
    > = _remoteDefaultsLastOutcome.asStateFlow()

    val serverSwitchCooldown = com.kiktor.v2whitelist.core.domain.failover.ServerSwitchCooldown()

    val esapManager = DesktopEsapManager(scope = scope)
    val esapState: StateFlow<EsapStoreState> = esapManager.state

    val smartConnectManager = com.kiktor.v2whitelist.desktop.engine.DesktopSmartConnectManager(
        serverRepo = serverRepo,
        settingsRepo = settingsRepo,
        xrayRunner = xrayRunner,
        subscriptionsProvider = { _subscriptions.value },
        networkStatusProvider = { networkStatus.value },
        bindInterfaceProvider = { if (DesktopTunManager.isTunActive) activeTunBindInterface else null },
        scope = scope,
        esapManager = esapManager,
        onNetworkStatusDetected = { status ->
            if (status != NetworkStatusChecker.STATUS_NO_INTERNET) {
                networkStatus.value = status
            }
        },
        switchCooldown = serverSwitchCooldown
    )

    private val multiTunnelBridge = DesktopMultiTunnelBridge(
        xrayRunner = xrayRunner,
        profileProvider = { guid -> serverRepo.getServerConfig(guid) },
        optionsProvider = { buildMultiTunnelGeneratorOptions() }
    )

    private val multiTunnelCoordinator = MultiTunnelCoordinator(
        scope = scope,
        bridge = multiTunnelBridge,
        candidateFinder = StandbyCandidateFinder { excludeGuids ->
            val found = smartConnectManager.findStandbyCandidate(excludeGuids)
            found?.let { (guid, profile) ->
                guid to profile.remarks.ifBlank { profile.server.orEmpty() }
            }
        },
        switchCooldown = serverSwitchCooldown,
        onSlotRemovedOnFailure = { guid, _ ->
            serverRepo.removeVipServer(guid)
        }
    )

    val multiTunnelSnapshot: StateFlow<MultiTunnelSnapshot> = multiTunnelCoordinator.snapshot

    val inspectionStore = DesktopInspectionStore(
        loadImmediately = autoCheckNetworkOnStart
    )

    val isSmartConnectActiveFlow: StateFlow<Boolean> = combine(
        _isV2WScanning,
        _smartConnectStatus
    ) { v2wScanning, statusText ->
        v2wScanning || statusText != null
    }.stateIn(internalStateScope, SharingStarted.Eagerly, false)

    val fullScanManager = DesktopFullScanManager(
        serverRepo = serverRepo,
        settingsRepo = settingsRepo,
        inspectionStore = inspectionStore,
        subscriptionsFlow = subscriptions,
        vipCandidateServersProvider = { scenarioFilteredServers.value },
        networkStatusProvider = { networkStatus.value },
        networkCheckEnabledProvider = { networkCheckEnabled.value },
        useCustomEndpointProvider = { useCustomEndpoint.value },
        customEndpointUrlProvider = { customEndpointUrl.value },
        personalIgnoreExitNodeProvider = { personalIgnoreExitNode.value },
        v2wScanPathProvider = { v2wScanPath.value.takeIf { it.isNotBlank() && java.io.File(it).exists() } },
        xrayBinaryPathProvider = { xrayBinaryPath.value.takeIf { it.isNotBlank() && java.io.File(it).exists() } },
        verifyConcurrencyProvider = { v2wCoreSockets.value },
        tcpConcurrencyProvider = { tcpPrecheckConcurrency.value },
        destUrlProvider = { V2WCoreScanner.resolveGenerate204DestUrl(connectionCheckServiceUrl.value) },
        servicesProvider = { servicesList.value },
        vipCacheLimitProvider = { vipCacheLimit.value },
        isSmartConnectRunningProvider = { isSmartConnectActiveFlow.value },
        isSmartConnectRunningFlow = isSmartConnectActiveFlow,
        selectedGuidFlow = selectedGuid,
        coreStateFlow = coreState,
        activeSocksPortProvider = {
            if (coreState.value == DesktopCoreState.RUNNING) socksPort.value else null
        },
        scope = scope,
        esapManager = esapManager
    )

    val fullScanState: StateFlow<DesktopFullScanUiState> = fullScanManager.scanState
    val serverListUiState: StateFlow<DesktopServerListUiState> = fullScanManager.uiState
    val scanCheckServicesEnabled: StateFlow<Boolean> = fullScanManager.scanCheckServicesEnabled

    init {
        com.kiktor.v2whitelist.desktop.util.DesktopLogExporter.initFileLogging(
            java.io.File(DesktopStorageManager.baseDir, "logs")
        )
        if (localProxyAuthEnabled.value) {
            ensureLocalProxyCredentialsGenerated()
        }
        syncLoopbackProxyAuthenticator()
        notifyEsapPrecompute()
        GeekModeLogger.log("DesktopApp", "v2whitelist Desktop инициализирован по спецификации UI ПроБел.")

        smartConnectManager.onStageChanged = { _, text ->
            _smartConnectStatus.value = text
        }
        smartConnectManager.onNodeVerified = { guid, latencyMs ->
            if (latencyMs > 0) {
                _pingMap.value = _pingMap.value + (guid to latencyMs)
            }
        }
        smartConnectManager.onServerConnected = { guid, _ ->
            _selectedGuid.value = guid
            isManualSelection.value = false
            settingsRepo.setBoolean("pref_manual_server_selected", false)
        }
        smartConnectManager.connectAction = { guid, _ ->
            _selectedGuid.value = guid
            isManualSelection.value = false
            settingsRepo.setBoolean("pref_manual_server_selected", false)
            connectCurrent()
        }

        // Автопоиск Xray бинарника
        val savedXray = settingsRepo.getString("xray_path")
        val isSavedXrayInvalid = savedXray.isNotBlank() && (!java.io.File(savedXray).exists() || DesktopBinaryResolver.isTemporaryMountPath(savedXray))
        if (isSavedXrayInvalid) {
            settingsRepo.setString("xray_path", "")
        }
        val effectiveXray = if (isSavedXrayInvalid) null else savedXray.ifBlank { null }
        val detectedXray = xrayRunner.findXrayExecutable(effectiveXray)
        if (detectedXray != null) {
            xrayBinaryPath.value = detectedXray.absolutePath
            if (!DesktopBinaryResolver.isTemporaryMountPath(detectedXray.absolutePath) && savedXray.isBlank()) {
                settingsRepo.setString("xray_path", detectedXray.absolutePath)
            }
            GeekModeLogger.log("DesktopApp", "Обнаружен исполняемый файл Xray: ${detectedXray.absolutePath}")
        }

        // Автопоиск v2w-scan / v2w-core бинарника
        val savedV2w = settingsRepo.getString("v2w_scan_path")
        val isSavedV2wInvalid = savedV2w.isNotBlank() && (!java.io.File(savedV2w).exists() || DesktopBinaryResolver.isTemporaryMountPath(savedV2w))
        if (isSavedV2wInvalid) {
            settingsRepo.setString("v2w_scan_path", "")
        }
        val effectiveV2w = if (isSavedV2wInvalid) null else savedV2w.ifBlank { null }
        val detectedScanner = V2WCoreScanner.findV2WScanExecutable(effectiveV2w)
        if (detectedScanner != null) {
            v2wScanPath.value = detectedScanner.absolutePath
            if (!DesktopBinaryResolver.isTemporaryMountPath(detectedScanner.absolutePath) && savedV2w.isBlank()) {
                settingsRepo.setString("v2w_scan_path", detectedScanner.absolutePath)
            }
            GeekModeLogger.log("DesktopApp", "Обнаружено ядро сканера: ${detectedScanner.absolutePath}")
        }

        // Загрузка и инициализация подписок
        loadSubscriptions()
        migrateLegacyModeAndSubscriptionsIfNeeded()

        // Проверка сети при старте (если разрешено)
        if (autoCheckNetworkOnStart && networkPolicy.value.startupNetworkCheckEnabled) {
            checkNetworkStatus()
        }

        // Запуск планировщика фонового обновления подписок
        restartPeriodicSubscriptionUpdates()

        // Проверка автообновления подписок при старте (если разрешено в настройках)
        checkStartupSubscriptionUpdate()

        // Наблюдатель за состоянием VPN: отложенное обновление через VPN при подключении
        scope.launch {
            coreState.collect { state ->
                val pol = networkPolicy.value
                val allowVpnConnectUpdate = pol.subUpdateOnVpnConnect &&
                    (pol.subAutoUpdateEnabled || (pol.subRoutePolicy == ServiceRoutePolicy.VPN_ONLY && pol.subUpdateOnStartup))
                if (state == DesktopCoreState.RUNNING && allowVpnConnectUpdate) {
                    val enabledSubs = _subscriptions.value.filter {
                        it.enabled && !com.kiktor.v2whitelist.core.model.PersonalServersConfig.isPersonalServer(it.id)
                    }
                    if (enabledSubs.isEmpty()) return@collect
                    val oldestUpdate = enabledSubs.minOfOrNull { it.lastUpdated } ?: 0L
                    val intervalMs = pol.subUpdateIntervalMinutes.coerceAtLeast(15) * 60 * 1000L
                    val hasFailed = enabledSubs.any { it.lastUpdateFailed }
                    val noRegularServers = serverRepo.serversFlow.value.none {
                        !com.kiktor.v2whitelist.core.model.PersonalServersConfig.isPersonalServer(it.second.subscriptionId)
                    }
                    val isExpired = oldestUpdate <= 0L || (System.currentTimeMillis() - oldestUpdate) >= intervalMs
                    if (isExpired || hasFailed || noRegularServers) {
                        delay(10_000L)
                        if (coreState.value == DesktopCoreState.RUNNING) {
                            GeekModeLogger.log("Subscriptions", "VPN активен: запуск отложенного обновления подписок через защищённое соединение...")
                            syncRemoteDefaultsIfDueAsync()
                            updateAllActiveSubscriptions()
                        }
                    }
                }
            }
        }

        // Тикер раз в 30 сек обновляет счётчик минут/часов с последнего обновления подписок
        scope.launch {
            while (true) {
                delay(30_000L)
                _statusTick.value = System.currentTimeMillis()
            }
        }

        // Автоматическая фоновая проверка обновлений при старте и периодически (если включено)
        restartPeriodicAppUpdateCheck()

        // Проверка конфликтующего ПО (Zapret / сторонние TUN/VPN) и плановое автообновление geo-баз и дефолтных подписок
        checkNetworkConflictsAsync()
        checkGeoAssetsAutoUpdateIfDue()
        syncRemoteDefaultsIfDueAsync()

        // Когда VPN подключается (актуально, если GitHub недоступен напрямую при старте),
        // повторно запускаем проверку обновлений при устаревшем/неудачном последнем чеке
        scope.launch {
            var prevState = coreState.value
            coreState.collect { currentState ->
                if (currentState == DesktopCoreState.RUNNING && prevState != DesktopCoreState.RUNNING) {
                    val pol = networkPolicy.value
                    val checkIntervalMs = if (pol.appUpdateCheckIntervalHours > 0) {
                        pol.appUpdateCheckIntervalHours.toLong() * 3_600_000L
                    } else {
                        6L * 3_600_000L
                    }
                    val stale = lastSuccessfulAppUpdateCheckMs == 0L ||
                        (System.currentTimeMillis() - lastSuccessfulAppUpdateCheckMs) >= checkIntervalMs
                    if (pol.appUpdateCheckEnabled && stale) {
                        delay(2500L)
                        if (coreState.value == DesktopCoreState.RUNNING && networkPolicy.value.appUpdateCheckEnabled) {
                            checkAppUpdate(manual = false)
                        }
                    }
                    delay(1500L)
                    if (coreState.value == DesktopCoreState.RUNNING) {
                        checkGeoAssetsAutoUpdateIfDue()
                    }
                }
                if (currentState != DesktopCoreState.RUNNING) {
                    isPhysicalNetworkOffline.value = false
                }
                prevState = currentState
            }
        }

        // Автоподключение доверенных серверов при старте (если включено в настройках)
        if (personalServersEnabled.value && personalAutoConnectOnStartup.value) {
            scope.launch {
                delay(1500L)
                if (coreState.value == DesktopCoreState.STOPPED) {
                    GeekModeLogger.log("DesktopApp", "Автоподключение доверенных серверов при запуске...")
                    startSmartConnect()
                }
            }
        }

        // Проверка и тихая регистрация службы Windows (только если пользователь не удалял службу вручную)
        if (DesktopTunManager.isWindows) {
            scope.launch(Dispatchers.IO) {
                var info = DesktopTunManager.inspectWindowsService()
                val wasInstalled = settingsRepo.getBoolean("pref_service_was_installed", false)
                if (info.scmState == null && wasInstalled && !windowsServiceDisabledByUser.value) {
                    // Служба была установлена ранее, но удалена пользователем (например, через sc delete)
                    windowsServiceDisabledByUser.value = true
                    settingsRepo.setBoolean("pref_windows_service_disabled", true)
                    GeekModeLogger.log("TUN", "Обнаружено внешнее удаление службы v2w-service — автоустановка отключена.")
                } else if (info.scmState != null) {
                    settingsRepo.setBoolean("pref_service_was_installed", true)
                }

                if (!windowsServiceDisabledByUser.value && !info.ipcReachable) {
                    if (info.scmState != null) {
                        // Служба уже зарегистрирована (по требованию). Стартуем при запуске только если нужен TUN и не включена экономия/остановка при выходе.
                        if (routingMode.value != "PROXY" && !stopServiceOnExit.value) {
                            DesktopTunManager.installOrStartService()
                            info = DesktopTunManager.inspectWindowsService()
                        }
                    } else if (DesktopTunManager.isWindowsAdmin()) {
                        if (DesktopTunManager.runSilentServiceInstall()) {
                            settingsRepo.setBoolean("pref_service_was_installed", true)
                            info = DesktopTunManager.inspectWindowsService()
                        }
                    } else if (DesktopTunManager.isInstalledDistribution() &&
                        !settingsRepo.getBoolean("pref_service_auto_prompted", false)
                    ) {
                        // Установленная (не portable) версия: один раз сами регистрируем службу (один UAC)
                        settingsRepo.setBoolean("pref_service_auto_prompted", true)
                        if (DesktopTunManager.installServiceViaUac()) {
                            settingsRepo.setBoolean("pref_service_was_installed", true)
                            info = DesktopTunManager.inspectWindowsService()
                        }
                    }
                }
                windowsServiceInfo.value = info
                isWindowsServiceAvailable.value = info.ipcReachable
            }
        }
    }

    fun refreshWindowsServiceStatus() {
        if (DesktopTunManager.isWindows) {
            scope.launch(Dispatchers.IO) {
                val info = DesktopTunManager.inspectWindowsService()
                windowsServiceInfo.value = info
                isWindowsServiceAvailable.value = info.ipcReachable
            }
        }
    }

    fun startWindowsService() {
        if (!DesktopTunManager.isWindows) return
        scope.launch(Dispatchers.IO) {
            DesktopTunManager.startServiceIfStopped()
            val info = DesktopTunManager.inspectWindowsService()
            windowsServiceInfo.value = info
            isWindowsServiceAvailable.value = info.ipcReachable
        }
    }

    fun installWindowsService(): Boolean {
        if (!DesktopTunManager.isWindows) return false
        windowsServiceDisabledByUser.value = false
        settingsRepo.setBoolean("pref_windows_service_disabled", false)
        val ok = DesktopTunManager.installServiceViaUac()
        if (ok) {
            settingsRepo.setBoolean("pref_service_was_installed", true)
        }
        refreshWindowsServiceStatus()
        return ok
    }

    fun uninstallWindowsService(): Boolean {
        if (!DesktopTunManager.isWindows) return false
        windowsServiceDisabledByUser.value = true
        settingsRepo.setBoolean("pref_windows_service_disabled", true)
        val ok = DesktopTunManager.uninstallServiceViaUac()
        refreshWindowsServiceStatus()
        return ok
    }

    fun setStopServiceOnExit(enabled: Boolean) {
        stopServiceOnExit.value = enabled
        settingsRepo.setBoolean("pref_stop_service_on_exit", enabled)
    }

    private fun loadSubscriptions() {
        val removedJson = settingsRepo.getString("pref_removed_custom_sub_ids", "")
        val removedSet = try {
            if (removedJson.isNotBlank()) jsonHelper.decodeFromString<List<String>>(removedJson).toSet() else emptySet()
        } catch (_: Exception) {
            emptySet()
        }
        _removedSubIds.value = removedSet

        val subsJson = settingsRepo.getString("pref_custom_sub_urls", "")
        val loadedList: List<CustomSubData> = try {
            if (subsJson.isNotBlank()) {
                jsonHelper.decodeFromString<List<CustomSubData>>(subsJson)
            } else {
                emptyList()
            }
        } catch (_: Exception) {
            emptyList()
        }

        val CURRENT_DEFAULTS_VERSION = 4
        val currentDefaultsVersion = settingsRepo.getInt("pref_defaults_version_v2", 1)
        val defaultIds = DefaultSubscriptions.PREPOPULATED_SUBS.map { it.id }.toSet()

        var currentList = loadedList
        if (currentDefaultsVersion < CURRENT_DEFAULTS_VERSION) {
            val obsoleteDefIds = currentList.filter { it.id.startsWith("def_") && !defaultIds.contains(it.id) }.map { it.id }.toSet()
            val allDeprecated = obsoleteDefIds + setOf(
                "def_cid_white", "def_bywarm_rser", "def_vsevj_obwl",
                "def_zieng2", "def_kizyak_white", "def_kizyak_white_v6", "def_kizyak_black",
                "def_kizyak_v7", "def_kizyak_v6", "def_kizyak_v6_bl", "def_kizyak_v8",
                "def_hiztin_gribi", "def_cyberportal_cp002", "def_cyberportal_cp035",
                "def_cyberportal_cp006", "def_cyberportal_cp008", "def_airlink_whitelist",
                "def_etoneya_gemini", "def_etoneya_ytm", "def_mifa_bobrik", "def_igareck_white"
            )
            // Пользовательские кастомные подписки (!id.startsWith("def_")) гарантированно сохраняются
            currentList = currentList.filter { !allDeprecated.contains(it.id) }
            settingsRepo.setInt("pref_defaults_version_v2", CURRENT_DEFAULTS_VERSION)
        }

        val cachedManifest = settingsRepo.getString("pref_remote_defaults_cache_json", "")
            .takeIf { it.isNotBlank() }
            ?.let { com.kiktor.v2whitelist.core.subscription.defaults.RemoteDefaultSubscriptionsSync.parseAndValidateManifest(it) }
        val defaultsToMerge = cachedManifest ?: DefaultSubscriptions.PREPOPULATED_SUBS
        val mergeResult = com.kiktor.v2whitelist.core.subscription.defaults.RemoteDefaultSubscriptionsSync.mergeSubscriptions(
            currentSubs = currentList,
            defaults = defaultsToMerge,
            removedSubIds = removedSet,
            isRemoteAuthoritative = (cachedManifest != null)
        )
        if (mergeResult.deletedDefaultIds.isNotEmpty()) {
            removeServersForDeletedSubIds(mergeResult.deletedDefaultIds)
        }
        val initialSubs = mergeResult.subscriptions
        if (currentList.isEmpty() || mergeResult.changed) {
            saveSubscriptionsToStorage(initialSubs)
            if (currentList.isEmpty()) {
                settingsRepo.setBoolean("pref_auto_subs_synced_v3", true)
            }
        }

        _subscriptions.value = initialSubs
    }

    private fun removeServersForDeletedSubIds(deletedIds: List<String>) {
        if (deletedIds.isEmpty()) return
        val deletedSet = deletedIds.toSet()
        val toRemoveGuids = serverRepo.serversFlow.value.filter { (_, profile) ->
            deletedSet.contains(profile.subscriptionId) ||
                deletedSet.any { id -> profile.subscriptionId == "custom_sub_$id" }
        }.map { it.first }
        if (toRemoveGuids.isNotEmpty()) {
            serverRepo.removeServers(toRemoveGuids)
            _selectedGuid.value = serverRepo.getSelectedServerGuid()
        }
    }

    fun syncRemoteDefaultsIfDueAsync(force: Boolean = false) {
        val policy = networkPolicy.value
        if (!force && (!autoCheckNetworkOnStart || !policy.remoteDefaultsSyncEnabled)) return
        val nowMs = System.currentTimeMillis()
        val lastSyncMs = settingsRepo.getString("pref_remote_defaults_last_sync_ms", "0").toLongOrNull() ?: 0L
        val intervalMs = policy.remoteDefaultsSyncIntervalDays.coerceAtLeast(1).toLong() * 24L * 60L * 60L * 1000L
        if (!force && lastSyncMs > 0L && (nowMs - lastSyncMs) < intervalMs) {
            return
        }
        val isRunning = coreState.value == DesktopCoreState.RUNNING
        val proxyPort = when (policy.subRoutePolicy) {
            ServiceRoutePolicy.VPN_ONLY -> {
                if (!isRunning || httpPort.value <= 0) {
                    ServiceNetworkAuditLog.record(
                        ServiceNetworkModule.REMOTE_DEFAULTS,
                        "subscriptions.json",
                        NetworkAuditRoute.BLOCKED,
                        NetworkAuditStatus.BLOCKED_BY_POLICY,
                        "VPN_ONLY without active VPN"
                    )
                    if (force) {
                        _remoteDefaultsLastOutcome.value =
                            com.kiktor.v2whitelist.core.subscription.defaults.RemoteDefaultsSyncOutcome(
                                status = com.kiktor.v2whitelist.core.subscription.defaults.RemoteDefaultsSyncStatus.BLOCKED_BY_POLICY
                            )
                    }
                    return
                }
                httpPort.value
            }
            ServiceRoutePolicy.DIRECT_ONLY -> 0
            ServiceRoutePolicy.AUTO -> if (isRunning && httpPort.value > 0) httpPort.value else 0
        }
        if (!isSyncingRemoteDefaults.compareAndSet(false, true)) return
        _isSyncingRemoteDefaultsState.value = true
        if (force) {
            _remoteDefaultsLastOutcome.value = null
        }

        scope.launch {
            try {
                val fetched = withContext(Dispatchers.IO) {
                    com.kiktor.v2whitelist.core.subscription.defaults.RemoteDefaultSubscriptionsSync.fetchManifestWithMeta(
                        httpProxyHost = "127.0.0.1",
                        httpProxyPort = proxyPort,
                        extraHeadersProvider = gitAuthHeadersProvider()
                    )
                }
                ServiceNetworkAuditLog.record(
                    ServiceNetworkModule.REMOTE_DEFAULTS,
                    "raw.githubusercontent.com/.../subscriptions.json",
                    if (proxyPort > 0) NetworkAuditRoute.VPN else NetworkAuditRoute.DIRECT,
                    if (fetched != null) NetworkAuditStatus.OK else NetworkAuditStatus.ERROR
                )
                if (fetched == null) {
                    if (force) {
                        _remoteDefaultsLastOutcome.value =
                            com.kiktor.v2whitelist.core.subscription.defaults.RemoteDefaultsSyncOutcome(
                                status = com.kiktor.v2whitelist.core.subscription.defaults.RemoteDefaultsSyncStatus.ERROR
                            )
                    }
                    return@launch
                }

                val rawManifest = fetched.rawJson
                val remoteDefaults = fetched.manifest.subscriptions
                val manifestUpdatedAt = fetched.manifest.updatedAt
                settingsRepo.setString("pref_remote_defaults_cache_json", rawManifest)
                settingsRepo.setString("pref_remote_defaults_last_sync_ms", nowMs.toString())
                _remoteDefaultsLastSyncMs.value = nowMs
                _remoteDefaultsManifestUpdatedAt.value = manifestUpdatedAt

                val mergeResult = com.kiktor.v2whitelist.core.subscription.defaults.RemoteDefaultSubscriptionsSync.mergeSubscriptions(
                    currentSubs = _subscriptions.value,
                    defaults = remoteDefaults,
                    removedSubIds = _removedSubIds.value,
                    isRemoteAuthoritative = true
                )
                if (mergeResult.changed) {
                    _subscriptions.value = mergeResult.subscriptions
                    saveSubscriptionsToStorage(mergeResult.subscriptions)
                    removeServersForDeletedSubIds(mergeResult.deletedDefaultIds)
                    GeekModeLogger.log(
                        "Subscriptions",
                        "Синхронизация subscriptions.json: всего=${mergeResult.subscriptions.size}, удалено=${mergeResult.deletedDefaultIds.size}"
                    )
                }
                _remoteDefaultsLastOutcome.value =
                    com.kiktor.v2whitelist.core.subscription.defaults.RemoteDefaultsSyncOutcome(
                        status = if (mergeResult.changed) {
                            com.kiktor.v2whitelist.core.subscription.defaults.RemoteDefaultsSyncStatus.UPDATED
                        } else {
                            com.kiktor.v2whitelist.core.subscription.defaults.RemoteDefaultsSyncStatus.UP_TO_DATE
                        },
                        addedCount = mergeResult.addedCount,
                        updatedCount = mergeResult.updatedCount,
                        removedCount = mergeResult.deletedDefaultIds.size,
                        manifestUpdatedAt = manifestUpdatedAt,
                        syncedAtMs = nowMs,
                        mirrorUsed = fetched.mirrorUrl
                    )
            } catch (e: Exception) {
                GeekModeLogger.log("Subscriptions", "Не удалось синхронизировать subscriptions.json: ${e.message}")
                if (force) {
                    _remoteDefaultsLastOutcome.value =
                        com.kiktor.v2whitelist.core.subscription.defaults.RemoteDefaultsSyncOutcome(
                            status = com.kiktor.v2whitelist.core.subscription.defaults.RemoteDefaultsSyncStatus.ERROR,
                            errorMessage = e.message.orEmpty()
                        )
                }
            } finally {
                _isSyncingRemoteDefaultsState.value = false
                isSyncingRemoteDefaults.set(false)
            }
        }
    }

    private fun saveSubscriptionsToStorage(subs: List<CustomSubData>) {
        try {
            val jsonStr = jsonHelper.encodeToString(subs)
            settingsRepo.setString("pref_custom_sub_urls", jsonStr)
        } catch (e: Exception) {
            GeekModeLogger.log("Subscriptions", "Ошибка сохранения подписок: ${e.message}")
        }
    }

    private fun isSameCalendarHour(t1: Long, t2: Long): Boolean {
        val c1 = Calendar.getInstance().apply { timeInMillis = t1 }
        val c2 = Calendar.getInstance().apply { timeInMillis = t2 }
        return c1.get(Calendar.YEAR) == c2.get(Calendar.YEAR) &&
            c1.get(Calendar.DAY_OF_YEAR) == c2.get(Calendar.DAY_OF_YEAR) &&
            c1.get(Calendar.HOUR_OF_DAY) == c2.get(Calendar.HOUR_OF_DAY)
    }

    private fun calculateSubscriptionStatus(
        subs: List<CustomSubData>,
        isUpdating: Boolean,
        config: SubStatusDisplayConfig = subStatusDisplayConfig.value
    ): SubscriptionStatusInfo {
        val enabledSubs = subs.filter {
            it.enabled && !com.kiktor.v2whitelist.core.model.PersonalServersConfig.isPersonalServer(it.id)
        }
        val failedCount = enabledSubs.count { it.lastUpdateFailed }
        val lastUpdateTime = enabledSubs.filter { it.lastUpdated > 0 }
            .minOfOrNull { it.lastUpdated } ?: 0L
        val nowMs = System.currentTimeMillis()

        val eval = SubscriptionStatusEvaluator.evaluate(
            lastUpdateMs = lastUpdateTime,
            failedCount = failedCount,
            isUpdating = isUpdating,
            nowMs = nowMs,
            isSameCalendarHour = ::isSameCalendarHour,
            config = config
        )

        val formattedTime = formatPassedTime(lastUpdateTime, includeElapsed = config.showElapsedTime)

        return when (eval.kind) {
            SubStatusKind.UPDATING -> SubscriptionStatusInfo(
                statusText = "Обновление…",
                timeText = "Загрузка серверов",
                isActual = true,
                failedCount = 0,
                type = SubStatusType.UPDATING
            )
            SubStatusKind.FAILED -> SubscriptionStatusInfo(
                statusText = "Сбой обновления (${eval.failedCount})",
                timeText = formattedTime,
                isActual = false,
                failedCount = eval.failedCount,
                type = SubStatusType.FAILED
            )
            SubStatusKind.NO_SUBS -> SubscriptionStatusInfo(
                statusText = "Нет подписок",
                timeText = "",
                isActual = false,
                failedCount = 0,
                type = SubStatusType.NO_SUBS
            )
            SubStatusKind.NEUTRAL_UPDATED -> SubscriptionStatusInfo(
                statusText = "Последнее обновление",
                timeText = formattedTime,
                isActual = true,
                failedCount = 0,
                type = SubStatusType.NEUTRAL_UPDATED
            )
            SubStatusKind.ACTUAL -> SubscriptionStatusInfo(
                statusText = "Актуальна",
                timeText = formattedTime,
                isActual = true,
                failedCount = 0,
                type = SubStatusType.ACTUAL
            )
            SubStatusKind.OUTDATED -> SubscriptionStatusInfo(
                statusText = "Устарела",
                timeText = formattedTime,
                isActual = false,
                failedCount = 0,
                type = SubStatusType.OUTDATED
            )
        }
    }

    private fun formatPassedTime(lastUpdateTime: Long, includeElapsed: Boolean = true): String {
        if (lastUpdateTime <= 0) return ""
        val timeFormatter = SimpleDateFormat("HH:mm", Locale.getDefault())
        val formattedTime = timeFormatter.format(Date(lastUpdateTime))
        if (!includeElapsed) return formattedTime
        val elapsedMins = (System.currentTimeMillis() - lastUpdateTime).coerceAtLeast(0L) / (60 * 1000)
        return if (elapsedMins < 60) {
            "$formattedTime (прошло $elapsedMins мин)"
        } else {
            val h = elapsedMins / 60
            val m = elapsedMins % 60
            "$formattedTime (прошло $h ч $m мин)"
        }
    }

    private fun filterServersByScenario(
        allServers: List<Pair<String, ProfileItem>>,
        sc: AppScenario,
        subList: List<CustomSubData>
    ): List<Pair<String, ProfileItem>> {
        if (allServers.isEmpty()) return emptyList()

        val subScenarioMap = subList.associate { it.id to it.targetScenarios }
        val subNameMap = subList.associate { it.name to it.targetScenarios }

        fun isMatchingSub(subIdOrName: String, target: String): Boolean {
            val scenarios = subScenarioMap[subIdOrName] ?: subNameMap[subIdOrName] ?: emptyList()
            return scenarios.contains(target)
        }

        val matched = when (sc) {
            AppScenario.AUTO -> {
                // Авторежим балансирует между серверами БС и ЧС
                allServers.filter { (_, p) ->
                    val sid = p.subscriptionId
                    isMatchingSub(sid, CustomSubData.SCENARIO_WHITELIST) || isMatchingSub(sid, CustomSubData.SCENARIO_BLACKLIST)
                }
            }
            AppScenario.WHITELIST -> {
                allServers.filter { (_, p) ->
                    isMatchingSub(p.subscriptionId, CustomSubData.SCENARIO_WHITELIST)
                }
            }
            AppScenario.VPN_BLACKLIST, AppScenario.YOUTUBE -> {
                allServers.filter { (_, p) ->
                    isMatchingSub(p.subscriptionId, CustomSubData.SCENARIO_BLACKLIST)
                }
            }
            else -> allServers
        }

        // Если для фильтра серверов не нашлось, возвращаем все, чтобы не оставлять список пустым
        return if (matched.isNotEmpty()) matched else allServers
    }

    fun setTab(tab: DesktopTab) {
        _activeTab.value = tab
    }

    fun promptTabChange(tab: DesktopTab) {
        if (_activeTab.value == DesktopTab.SETTINGS && tab != DesktopTab.SETTINGS && isSettingsDirty?.invoke() == true) {
            pendingTabToNavigate = tab
            showUnsavedSettingsDialog.value = true
        } else {
            setTab(tab)
        }
    }

    fun confirmSaveAndNavigate() {
        saveSettingsAction?.invoke()
        showUnsavedSettingsDialog.value = false
        val next = pendingTabToNavigate
        pendingTabToNavigate = null
        if (next != null) {
            setTab(next)
        }
    }

    fun confirmDiscardAndNavigate() {
        discardSettingsAction?.invoke()
        showUnsavedSettingsDialog.value = false
        val next = pendingTabToNavigate
        pendingTabToNavigate = null
        if (next != null) {
            setTab(next)
        }
    }

    fun cancelUnsavedDialog() {
        showUnsavedSettingsDialog.value = false
        pendingTabToNavigate = null
    }

    fun setSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun toggleRoutingMode() {
        val next = if (routingMode.value == "PROXY") "TUN" else "PROXY"
        setRoutingMode(next)
    }

    private fun ensureLinuxSudoForTun(action: PendingSudoAction): Boolean {
        if (routingMode.value == "TUN" && DesktopProxyManager.isLinux && sessionSudoPassword == null) {
            pendingSudoAction = action
            sudoError.value = null
            showSudoDialog.value = true
            return false
        }
        return true
    }

    fun setRoutingMode(mode: String) {
        if (mode == "TUN" && DesktopProxyManager.isLinux && sessionSudoPassword == null) {
            pendingSudoAction = PendingSudoAction.APPLY_TUN_MODE
            sudoError.value = null
            showSudoDialog.value = true
            return
        }
        applyRoutingMode(mode)
    }

    private fun applyRoutingMode(mode: String) {
        routingMode.value = mode
        settingsRepo.setString("pref_routing_mode", mode)
        GeekModeLogger.log("AppState", "Режим работы переключен на: $mode")
        if (coreState.value == DesktopCoreState.RUNNING) {
            if (mode == "PROXY" && DesktopTunManager.isTunActive) {
                DesktopTunManager.stop(sessionSudoPassword)
            }
            connectCurrent()
        } else if (mode == "TUN" && isSystemProxyActive.value) {
            DesktopProxyManager.disableSystemProxy()
            isSystemProxyActive.value = false
        }
    }

    fun submitSudoPassword(password: String) {
        if (password.isBlank()) {
            sudoError.value = "EMPTY_PASSWORD"
            return
        }

        scope.launch(Dispatchers.IO) {
            isVerifyingSudo.value = true
            sudoError.value = null

            val (valid, errorMsg) = verifySudoPassword(password)
            isVerifyingSudo.value = false

            if (valid) {
                sessionSudoPassword = password
                showSudoDialog.value = false
                sudoError.value = null
                val nextAction = pendingSudoAction
                pendingSudoAction = PendingSudoAction.NONE
                GeekModeLogger.log("TUN", "Права sudo успешно подтверждены (nextAction=$nextAction).")
                when (nextAction) {
                    PendingSudoAction.START_SMART_CONNECT -> startSmartConnect()
                    PendingSudoAction.SWITCH_TO_NEXT_SERVER -> switchToNextServer()
                    PendingSudoAction.CONNECT_CURRENT -> connectCurrent()
                    PendingSudoAction.APPLY_TUN_MODE, PendingSudoAction.NONE -> applyRoutingMode("TUN")
                }
            } else {
                sudoError.value = errorMsg ?: "INVALID_PASSWORD"
                GeekModeLogger.log("TUN", "Сбой подтверждения прав sudo: ${sudoError.value}")
            }
        }
    }

    fun dismissSudoDialog() {
        showSudoDialog.value = false
        sudoError.value = null
        pendingSudoAction = PendingSudoAction.NONE
    }

    private fun verifySudoPassword(password: String): Pair<Boolean, String?> {
        return try {
            val proc = ProcessBuilder("sudo", "-S", "-k", "-v")
                .redirectErrorStream(true)
                .start()
            proc.outputStream.bufferedWriter().use { writer ->
                writer.write("$password\n")
                writer.flush()
            }
            val output = StringBuilder()
            val reader = java.io.BufferedReader(java.io.InputStreamReader(proc.inputStream))
            var line: String?
            while (reader.readLine().also { line = it } != null) {
                output.appendLine(line)
            }
            val exited = proc.waitFor(4, java.util.concurrent.TimeUnit.SECONDS)
            if (!exited) {
                proc.destroyForcibly()
                try { proc.waitFor(1, java.util.concurrent.TimeUnit.SECONDS) } catch (_: Exception) {}
                return false to "Таймаут проверки sudo (процесс не ответил вовремя)."
            }
            val exitCode = proc.exitValue()
            if (exitCode == 0) {
                true to null
            } else {
                val outStr = output.toString().trim()
                val msg = when {
                    outStr.contains("без новых привилегий", ignoreCase = true) || outStr.contains("no new privs", ignoreCase = true) ->
                        "В системе задействован флаг PR_SET_NO_NEW_PRIVS (контейнер/песочница). Запуск sudo от root заблокирован ядром системы."
                    outStr.contains("incorrect password", ignoreCase = true) || outStr.contains("неверный пароль", ignoreCase = true) ->
                        "Неверный пароль sudo. Попробуйте снова."
                    outStr.isNotBlank() ->
                        "Ошибка sudo: $outStr"
                    else ->
                        "Неверный пароль sudo (код ошибки $exitCode)."
                }
                false to msg
            }
        } catch (e: Exception) {
            GeekModeLogger.log("TUN", "Исключение при проверке sudo: ${e.message}")
            false to "Сбой выполнения sudo: ${e.message}"
        }
    }

    fun setUiTheme(theme: String) {
        uiTheme.value = theme
        settingsRepo.setString("ui_theme", theme)
    }

    fun setVisualTheme(theme: AppVisualTheme) {
        visualTheme.value = theme
        settingsRepo.setString("pref_visual_theme", theme.id)
    }

    fun setThemeMode(mode: String) {
        themeMode.value = mode
        settingsRepo.setString("pref_theme_mode", mode)
    }

    fun setThemePalette(palette: String) {
        themePalette.value = palette
        settingsRepo.setString("pref_theme_palette", palette)
    }

    fun setPureBlackAmoled(enabled: Boolean) {
        pureBlackAmoled.value = enabled
        settingsRepo.setBoolean("pref_amoled_black", enabled)
    }

    fun setAppLanguage(lang: String) {
        appLanguage.value = lang
        settingsRepo.setString("pref_app_language", lang)
    }

    fun setMeshGradientEnabled(enabled: Boolean) {
        meshGradientEnabled.value = enabled
        settingsRepo.setBoolean("pref_mesh_gradient_enabled", enabled)
    }

    fun setMeshGradientMode(mode: String) {
        meshGradientMode.value = mode
        settingsRepo.setString("pref_mesh_gradient_mode", mode)
    }

    fun setUiCompactCards(compact: Boolean) {
        uiCompactCards.value = compact
        settingsRepo.setBoolean("ui_compact_cards", compact)
    }

    fun setMinimizeToTray(enabled: Boolean) {
        minimizeToTray.value = enabled
        settingsRepo.setBoolean("minimize_to_tray", enabled)
    }

    fun setSubShowStalenessStatus(enabled: Boolean) {
        subShowStalenessStatus.value = enabled
        settingsRepo.setBoolean("pref_sub_show_staleness", enabled)
    }

    fun setSubStaleMode(mode: SubStaleMode) {
        subStaleMode.value = mode
        settingsRepo.setString("pref_sub_stale_mode", mode.name)
    }

    fun setSubStaleTimeoutMinutes(minutes: Int) {
        val clamped = minutes.coerceIn(
            SubscriptionStatusEvaluator.MIN_TIMEOUT_MINUTES,
            SubscriptionStatusEvaluator.MAX_TIMEOUT_MINUTES
        )
        subStaleTimeoutMinutes.value = clamped
        settingsRepo.setInt("pref_sub_stale_timeout_min", clamped)
    }

    fun setSubShowFailedStatus(enabled: Boolean) {
        subShowFailedStatus.value = enabled
        settingsRepo.setBoolean("pref_sub_show_failed", enabled)
    }

    fun setSubShowElapsedTime(enabled: Boolean) {
        subShowElapsedTime.value = enabled
        settingsRepo.setBoolean("pref_sub_show_elapsed", enabled)
    }

    // --- Методы управления подписками ---
    fun toggleSubscriptionEnabled(subId: String) {
        val updated = _subscriptions.value.map {
            if (it.id == subId) it.copy(enabled = !it.enabled) else it
        }
        _subscriptions.value = updated
        saveSubscriptionsToStorage(updated)
    }

    fun saveSubscription(subData: CustomSubData) {
        val current = _subscriptions.value.toMutableList()
        val index = current.indexOfFirst { it.id == subData.id }
        if (index >= 0) {
            val existing = current[index]
            val markedModified = if (existing.id.startsWith("def_")) {
                existing.userModified || existing.hasEditableChangesComparedTo(subData)
            } else {
                subData.userModified
            }
            current[index] = subData.copy(userModified = markedModified)
        } else {
            val newSub = if (subData.id.isBlank()) subData.copy(id = "custom_sub_${UUID.randomUUID().toString().take(8)}") else subData
            current.add(newSub)
        }
        _subscriptions.value = current
        saveSubscriptionsToStorage(current)
    }

    fun reorderPublicSubscriptions(fromIndex: Int, toIndex: Int) {
        val all = _subscriptions.value
        val publicSubs = all
            .filter { !com.kiktor.v2whitelist.core.model.PersonalServersConfig.isPersonalServer(it.id) }
            .toMutableList()
        if (fromIndex == toIndex || fromIndex !in publicSubs.indices || toIndex !in publicSubs.indices) return
        val moved = publicSubs.removeAt(fromIndex)
        publicSubs.add(toIndex, moved)
        val personalSubs = all.filter {
            com.kiktor.v2whitelist.core.model.PersonalServersConfig.isPersonalServer(it.id)
        }
        val updated = publicSubs + personalSubs
        _subscriptions.value = updated
        saveSubscriptionsToStorage(updated)
    }

    fun movePublicSubscription(subId: String, delta: Int) {
        val publicSubs = _subscriptions.value.filter {
            !com.kiktor.v2whitelist.core.model.PersonalServersConfig.isPersonalServer(it.id)
        }
        val fromIdx = publicSubs.indexOfFirst { it.id == subId }
        if (fromIdx < 0) return
        val toIdx = (fromIdx + delta).coerceIn(0, publicSubs.lastIndex)
        reorderPublicSubscriptions(fromIdx, toIdx)
    }

    fun deleteSubscription(subId: String) {
        // Удаляем подписку из списка
        val subToRemove = _subscriptions.value.find { it.id == subId }
        val updated = _subscriptions.value.filter { it.id != subId }
        _subscriptions.value = updated
        saveSubscriptionsToStorage(updated)

        // Если это дефолтная подписка, добавляем в removedSubIds, чтобы не воскресала
        if (subId.startsWith("def_") || subToRemove?.id?.startsWith("def_") == true) {
            val newRemoved = _removedSubIds.value + subId
            _removedSubIds.value = newRemoved
            settingsRepo.setString("pref_removed_custom_sub_ids", jsonHelper.encodeToString(newRemoved.toList()))
        }

        // Удаляем все серверы этой подписки атомарным пакетом
        val allServers = servers.value
        val toRemoveGuids = allServers.filter {
            it.second.subscriptionId == subId || (subToRemove != null && it.second.subscriptionId == subToRemove.name)
        }.map { it.first }

        serverRepo.removeServers(toRemoveGuids)
        _selectedGuid.value = serverRepo.getSelectedServerGuid()
        GeekModeLogger.log("Subscriptions", "Подписка удалена: $subId (серверов удалено: ${toRemoveGuids.size})")
    }

    /**
     * Генерирует детерминированный стабильный GUID для сервера на основе его конфигурации.
     * Это гарантирует, что при повторных обновлениях подписок ID серверов не меняются,
     * а VIP-кэш и пинг не превращаются в осиротевшие shortid.
     */
    fun generateStableServerGuid(profile: ProfileItem): String {
        val hostOrSni = (profile.sni?.takeIf { it.isNotBlank() } ?: profile.host).orEmpty().trim().lowercase()
        val srv = profile.server.orEmpty().trim().lowercase()
        val pwd = profile.password.orEmpty().trim()
        val prefix = if (com.kiktor.v2whitelist.core.model.PersonalServersConfig.isPersonalServer(profile.subscriptionId)) {
            "personal:${profile.subscriptionId}:"
        } else {
            ""
        }
        val key = "$prefix${profile.configType}:$srv:${profile.serverPort}:$pwd:$hostOrSni"
        return try {
            val md = java.security.MessageDigest.getInstance("MD5")
            val digest = md.digest(key.toByteArray(Charsets.UTF_8))
            val sb = StringBuilder()
            for (b in digest) {
                sb.append(String.format("%02x", b))
            }
            val hex = sb.toString()
            "${hex.substring(0, 8)}-${hex.substring(8, 12)}-${hex.substring(12, 16)}-${hex.substring(16, 20)}-${hex.substring(20, 32)}"
        } catch (_: Exception) {
            UUID.randomUUID().toString()
        }
    }

    private var periodicSubUpdateJob: Job? = null

    fun restartPeriodicSubscriptionUpdates() {
        periodicSubUpdateJob?.cancel()
        val pol = networkPolicy.value
        if (!pol.subAutoUpdateEnabled) {
            GeekModeLogger.log("Subscriptions", "Фоновое автообновление подписок отключено в настройках.")
            return
        }

        val intervalMins = pol.subUpdateIntervalMinutes.coerceAtLeast(15)
        GeekModeLogger.log("Subscriptions", "Служба фонового автообновления активна (интервал: $intervalMins мин).")

        periodicSubUpdateJob = scope.launch(Dispatchers.Default) {
            var skippedLogged = false
            while (isActive) {
                delay(60_000L)

                val currentPolicy = networkPolicy.value
                if (!currentPolicy.subAutoUpdateEnabled) break

                val enabledSubs = _subscriptions.value.filter {
                    it.enabled && !com.kiktor.v2whitelist.core.model.PersonalServersConfig.isPersonalServer(it.id)
                }
                if (enabledSubs.isEmpty()) continue

                val currentIntervalMs = currentPolicy.subUpdateIntervalMinutes.coerceAtLeast(15) * 60 * 1000L
                val oldestUpdate = enabledSubs.minOfOrNull { it.lastUpdated } ?: 0L
                val now = System.currentTimeMillis()

                if (oldestUpdate > 0L && (now - oldestUpdate) < currentIntervalMs) {
                    skippedLogged = false
                    continue
                }

                if (coreState.value == DesktopCoreState.STARTING) {
                    continue
                }

                val onlyViaProxy = currentPolicy.subRoutePolicy == ServiceRoutePolicy.VPN_ONLY
                if (onlyViaProxy && coreState.value != DesktopCoreState.RUNNING) {
                    if (!skippedLogged) {
                        ServiceNetworkAuditLog.record(
                            ServiceNetworkModule.SUBSCRIPTION,
                            "periodic-sub-update",
                            NetworkAuditRoute.BLOCKED,
                            NetworkAuditStatus.BLOCKED_BY_POLICY,
                            "VPN_ONLY without active VPN"
                        )
                        GeekModeLogger.log(
                            "Subscriptions",
                            "Плановое фоновое обновление пропущено: политика «Только через VPN», но VPN сейчас не запущен."
                        )
                        skippedLogged = true
                    }
                    continue
                }

                skippedLogged = false
                GeekModeLogger.log(
                    "Subscriptions",
                    "Плановое фоновое обновление подписок по расписанию (${currentPolicy.subUpdateIntervalMinutes} мин)..."
                )
                updateAllActiveSubscriptions()
            }
        }
    }

    private fun checkStartupSubscriptionUpdate() {
        val pol = networkPolicy.value
        if (!pol.subUpdateOnStartup) {
            GeekModeLogger.log("Subscriptions", "Автообновление подписок при запуске выключено в настройках.")
            return
        }

        scope.launch(Dispatchers.Default) {
            delay(1500L)
            if (coreState.value == DesktopCoreState.STARTING) {
                GeekModeLogger.log("Subscriptions", "Автообновление при старте пропущено: выполняется сканирование/подключение.")
                return@launch
            }

            val enabledSubs = _subscriptions.value.filter {
                it.enabled && !com.kiktor.v2whitelist.core.model.PersonalServersConfig.isPersonalServer(it.id)
            }
            if (enabledSubs.isEmpty()) return@launch

            val oldestUpdate = enabledSubs.minOfOrNull { it.lastUpdated } ?: 0L
            val currentPolicy = networkPolicy.value
            val intervalMs = currentPolicy.subUpdateIntervalMinutes.coerceAtLeast(15) * 60 * 1000L
            val now = System.currentTimeMillis()
            val isExpired = oldestUpdate <= 0L || (now - oldestUpdate) >= intervalMs
            val noServers = serverRepo.serversFlow.value.none {
                !com.kiktor.v2whitelist.core.model.PersonalServersConfig.isPersonalServer(it.second.subscriptionId)
            }

            if (isExpired || noServers) {
                val isBsBlocked = networkStatus.value == NetworkStatusChecker.STATUS_WHITELIST_ONLY &&
                    coreState.value != DesktopCoreState.RUNNING
                val onlyViaProxy = currentPolicy.subRoutePolicy == ServiceRoutePolicy.VPN_ONLY
                if ((onlyViaProxy && coreState.value != DesktopCoreState.RUNNING) || isBsBlocked) {
                    GeekModeLogger.log(
                        "Subscriptions",
                        "Автообновление подписок при старте отложено до подключения VPN (режим БС / Только через VPN)."
                    )
                } else {
                    val reason = if (noServers) "список серверов пуст" else "подписки устарели (> ${currentPolicy.subUpdateIntervalMinutes} мин)"
                    GeekModeLogger.log("Subscriptions", "Запуск автообновления подписок при старте ($reason)...")
                    updateAllActiveSubscriptions()
                }
            } else {
                val minsAgo = (now - oldestUpdate) / (60 * 1000L)
                GeekModeLogger.log("Subscriptions", "Подписки актуальны (обновлены $minsAgo мин назад), автообновление при старте не требуется.")
            }
        }
    }

    private val yandexMutex = kotlinx.coroutines.sync.Mutex()
    @Volatile
    private var yandexCooldownUntilMs: Long = 0L

    private fun looksLikeYandexHtmlErrorOrChallenge(body: String): Boolean {
        val lower = body.lowercase()
        val isHtml = lower.contains("<html") || lower.contains("<!doctype")
        if (!isHtml) return false
        return lower.contains("smartcaptcha") ||
            lower.contains("showcaptcha") ||
            lower.contains("captcha.yandex") ||
            lower.contains("checkboxcaptcha") ||
            lower.contains("запросы, отправленные с вашего") ||
            lower.contains("подтвердите, что запросы") ||
            lower.contains("<title>ой!</title>") ||
            lower.contains("429 too many requests")
    }

    private suspend fun fetchViaYandexFirstMirror(
        mirrors: List<String>,
        userAgent: String,
        timeoutMs: Long
    ): Result<String> {
        val client = SubscriptionFetcher.createHttpClient(timeoutMs = timeoutMs)
        return try {
            var lastError: Throwable? = null
            for (mirror in mirrors) {
                try {
                    val bodyResult = yandexMutex.withLock {
                        val now = System.currentTimeMillis()
                        val waitMs = (yandexCooldownUntilMs - now).coerceAtLeast(0L)
                        if (waitMs > 0L) {
                            delay(waitMs.coerceAtMost(12_000L))
                        }
                        val encoded = java.net.URLEncoder.encode(mirror, "UTF-8")
                        val yandexUrl = "https://translate.yandex.ru/translate?lang=en-ru&view=compact&url=$encoded"
                        val res = SubscriptionFetcher.fetchSingle(client, yandexUrl, userAgent)
                        val gapMs = if (res.isSuccess) 450L else 1200L
                        yandexCooldownUntilMs = System.currentTimeMillis() + gapMs
                        res
                    }
                    if (bodyResult.isSuccess) {
                        val body = bodyResult.getOrNull().orEmpty()
                        if (looksLikeYandexHtmlErrorOrChallenge(body)) {
                            yandexCooldownUntilMs = System.currentTimeMillis() + 5000L
                            lastError = IllegalStateException("Яндекс вернул страницу проверки/ограничения")
                            continue
                        }
                        val preMatcher = Regex("<pre[^>]*>([\\s\\S]*?)</pre>", RegexOption.IGNORE_CASE).find(body)
                        val extracted = if (preMatcher != null) {
                            preMatcher.groupValues[1]
                        } else if (!body.contains("<html", ignoreCase = true) && !body.contains("<body", ignoreCase = true)) {
                            body
                        } else {
                            // Не превращаем произвольный HTML (без <pre>) в мусорную «подписку»
                            ""
                        }
                        val unescaped = extracted
                            .replace("&amp;", "&")
                            .replace("&lt;", "<")
                            .replace("&gt;", ">")
                            .replace("&quot;", "\"")
                            .replace("&#39;", "'")
                            .replace("&#x2F;", "/")
                            .replace("&#47;", "/")
                            .trim()
                        if (unescaped.isNotBlank()) {
                            return Result.success(unescaped)
                        } else {
                            lastError = IllegalStateException("Пустой ответ или отсутствует <pre> блок")
                        }
                    } else {
                        val err = bodyResult.exceptionOrNull()
                        if (err?.message?.contains("429") == true) {
                            yandexCooldownUntilMs = System.currentTimeMillis() + 6000L
                        }
                        lastError = err
                    }
                } catch (e: Exception) {
                    lastError = e
                }
            }
            Result.failure(lastError ?: IllegalStateException("Все зеркала через Яндекс.Переводчик не ответили"))
        } finally {
            client.close()
        }
    }

    private data class SubFetchOutcome(
        val fetchValue: com.kiktor.v2whitelist.core.subscription.network.SubscriptionFetchResult?,
        val parsed: List<com.kiktor.v2whitelist.core.model.ProfileItem>,
        val errorCode: String?,
        val errorDetail: String?
    )

    private suspend fun fetchAndParseSubscriptionWithRetry(
        sub: CustomSubData,
        mirrors: List<String>,
        ua: String,
        proxyP: Int,
        directOnly: Boolean,
        onlyViaProxy: Boolean,
        useYandex: Boolean
    ): SubFetchOutcome {
        val retryDelaysMs = longArrayOf(1500L, 3000L)
        val maxAttempts = retryDelaysMs.size + 1
        val subHeadersProvider = subscriptionHeadersProvider(sub)
        val creds = if (directOnly) null else activeProxyCredentials()
        val usedVpnRoute = !directOnly && coreState.value == DesktopCoreState.RUNNING && (creds != null || proxyP > 0)

        fun parseAndFilter(content: String): Pair<Int, List<com.kiktor.v2whitelist.core.model.ProfileItem>> {
            val rawParsed = SubscriptionParser.parse(content)
            var filtered = rawParsed
            if (sub.filter.isNotBlank()) {
                try {
                    val filterRegex = Regex(sub.filter)
                    filtered = rawParsed.filter { !filterRegex.containsMatchIn(it.remarks) }
                } catch (_: Exception) {}
            }
            for (p in filtered) {
                p.subscriptionId = sub.id
            }
            return rawParsed.size to filtered
        }

        var lastOutcome = SubFetchOutcome(
            fetchValue = null,
            parsed = emptyList(),
            errorCode = com.kiktor.v2whitelist.core.subscription.network.SubscriptionErrorClassifier.UNKNOWN,
            errorDetail = "Ошибка загрузки"
        )
        var auditRecorded = false

        for (attempt in 0 until maxAttempts) {
            var result = if (useYandex && !onlyViaProxy) {
                fetchViaYandexFirstMirror(mirrors, ua, timeoutMs = 12000L)
                    .map { com.kiktor.v2whitelist.core.subscription.network.SubscriptionFetchResult(it) }
            } else if (!directOnly && coreState.value == DesktopCoreState.RUNNING && creds != null) {
                com.kiktor.v2whitelist.desktop.engine.DesktopProxyHttpClient.fetchParallelWithMeta(
                    urls = mirrors,
                    userAgent = ua,
                    socksPort = socksPort.value,
                    proxyUser = creds.first,
                    proxyPass = creds.second,
                    timeoutMs = 12000L,
                    extraHeadersProvider = subHeadersProvider
                )
            } else {
                SubscriptionFetcher.fetchParallelWithMeta(
                    urls = mirrors,
                    userAgent = ua,
                    httpProxyHost = "127.0.0.1",
                    httpProxyPort = proxyP,
                    timeoutMs = 12000L,
                    extraHeadersProvider = subHeadersProvider
                )
            }

            var fetchValue = result.getOrNull()
            var hwidErr = fetchValue?.hwidError
            var rawParsedCount = 0
            var parsed: List<com.kiktor.v2whitelist.core.model.ProfileItem> = emptyList()

            if (hwidErr == null && result.isSuccess && fetchValue != null) {
                val (rawCount, filteredList) = parseAndFilter(fetchValue.content)
                rawParsedCount = rawCount
                parsed = filteredList
            }

            if (parsed.isNotEmpty()) {
                ServiceNetworkAuditLog.record(
                    ServiceNetworkModule.SUBSCRIPTION,
                    mirrors.first(),
                    if (usedVpnRoute) NetworkAuditRoute.VPN else NetworkAuditRoute.DIRECT,
                    NetworkAuditStatus.OK,
                    sub.name
                )
                return SubFetchOutcome(fetchValue = fetchValue, parsed = parsed, errorCode = null, errorDetail = null)
            }

            if (hwidErr != null) {
                ServiceNetworkAuditLog.record(
                    ServiceNetworkModule.SUBSCRIPTION,
                    mirrors.first(),
                    if (usedVpnRoute) NetworkAuditRoute.VPN else NetworkAuditRoute.DIRECT,
                    NetworkAuditStatus.ERROR,
                    sub.name
                )
                return SubFetchOutcome(
                    fetchValue = fetchValue,
                    parsed = emptyList(),
                    errorCode = com.kiktor.v2whitelist.core.subscription.network.SubscriptionErrorClassifier.classifyHwid(hwidErr),
                    errorDetail = formatHwidErrorMessage(sub.name, hwidErr)
                )
            }

            // Fallback через Яндекс.Переводчик при сбое ИЛИ пустом ответе (0 узлов), на последней попытке перед сдачей или сразу при сбое
            val canTryYandex = !onlyViaProxy &&
                yandexTranslateUpdateEnabled.value &&
                !useYandex &&
                coreState.value != DesktopCoreState.RUNNING
            if (canTryYandex && (result.isFailure || rawParsedCount == 0) && attempt == maxAttempts - 1) {
                GeekModeLogger.log("Subscriptions", "${sub.name}: прямой запрос не дал узлов, попытка через Яндекс.Переводчик...")
                val yandexRes = fetchViaYandexFirstMirror(mirrors, ua, timeoutMs = 12000L)
                    .map { com.kiktor.v2whitelist.core.subscription.network.SubscriptionFetchResult(it) }
                ServiceNetworkAuditLog.record(
                    ServiceNetworkModule.SUBSCRIPTION,
                    "translate.yandex.ru",
                    NetworkAuditRoute.DIRECT,
                    if (yandexRes.isSuccess) NetworkAuditStatus.OK else NetworkAuditStatus.ERROR,
                    "${sub.name} (Yandex)"
                )
                auditRecorded = true
                if (yandexRes.isSuccess) {
                    val yandexVal = yandexRes.getOrNull()
                    val (yRawCount, yFiltered) = parseAndFilter(yandexVal?.content.orEmpty())
                    if (yFiltered.isNotEmpty()) {
                        return SubFetchOutcome(
                            fetchValue = yandexVal,
                            parsed = yFiltered,
                            errorCode = null,
                            errorDetail = null
                        )
                    }
                    if (result.isFailure && yRawCount == 0) {
                        result = yandexRes
                        fetchValue = yandexVal
                        rawParsedCount = yRawCount
                        parsed = yFiltered
                    }
                }
            }

            // Если сервер вернул узлы, но пользовательский regex-фильтр отсёк все — не ретраим
            if (result.isSuccess && rawParsedCount > 0 && parsed.isEmpty()) {
                return SubFetchOutcome(
                    fetchValue = fetchValue,
                    parsed = emptyList(),
                    errorCode = com.kiktor.v2whitelist.core.subscription.network.SubscriptionErrorClassifier.ZERO_NODES,
                    errorDetail = "все узлы отфильтрованы"
                )
            }

            val errCode = if (result.isSuccess) {
                com.kiktor.v2whitelist.core.subscription.network.SubscriptionErrorClassifier.ZERO_NODES
            } else {
                com.kiktor.v2whitelist.core.subscription.network.SubscriptionErrorClassifier.classify(result.exceptionOrNull())
            }
            val errDetail = if (result.isSuccess) {
                "сервер не вернул узлов (0)"
            } else {
                result.exceptionOrNull()?.message ?: "Ошибка загрузки"
            }

            lastOutcome = SubFetchOutcome(
                fetchValue = fetchValue,
                parsed = emptyList(),
                errorCode = errCode,
                errorDetail = errDetail
            )

            val canRetry = attempt < retryDelaysMs.size &&
                com.kiktor.v2whitelist.core.subscription.network.SubscriptionErrorClassifier.isRetryableCode(errCode)
            if (!canRetry) break

            val delayMs = retryDelaysMs[attempt]
            GeekModeLogger.log(
                "Subscriptions",
                "${sub.name}: временная ошибка ($errCode), повтор ${attempt + 2}/$maxAttempts через ${delayMs}мс..."
            )
            delay(delayMs)
        }

        if (!auditRecorded) {
            ServiceNetworkAuditLog.record(
                ServiceNetworkModule.SUBSCRIPTION,
                mirrors.first(),
                if (usedVpnRoute) NetworkAuditRoute.VPN else NetworkAuditRoute.DIRECT,
                NetworkAuditStatus.ERROR,
                sub.name
            )
        }
        return lastOutcome
    }

    fun updateAllActiveSubscriptions() {
        if (_isUpdatingSub.value) return
        scope.launch {
            _isUpdatingSub.value = true
            GeekModeLogger.log("Subscriptions", "Начало обновления активных подписок...")
            try {
                val subRoutePolicy = networkPolicy.value.subRoutePolicy
                val onlyViaProxy = subRoutePolicy == ServiceRoutePolicy.VPN_ONLY
                val directOnly = subRoutePolicy == ServiceRoutePolicy.DIRECT_ONLY
                if (onlyViaProxy && coreState.value != DesktopCoreState.RUNNING) {
                    ServiceNetworkAuditLog.record(
                        ServiceNetworkModule.SUBSCRIPTION,
                        "all-subscriptions",
                        NetworkAuditRoute.BLOCKED,
                        NetworkAuditStatus.BLOCKED_BY_POLICY,
                        "VPN_ONLY without active VPN"
                    )
                    GeekModeLogger.log(
                        "Subscriptions",
                        "Обновление отменено: включена политика «Только через VPN», но VPN сейчас не запущен."
                    )
                    return@launch
                }

                val proxyP = if (!directOnly && coreState.value == DesktopCoreState.RUNNING) httpPort.value else 0
                val enabledSubs = _subscriptions.value.filter {
                    it.enabled && !com.kiktor.v2whitelist.core.model.PersonalServersConfig.isPersonalServer(it.id)
                }

                if (enabledSubs.isEmpty()) {
                    GeekModeLogger.log("Subscriptions", "Нет включенных подписок для обновления.")
                    return@launch
                }

                val concurrency = subscriptionThreads.value.coerceIn(1, 20)
                val semaphore = Semaphore(concurrency)
                val ua = subscriptionUserAgent.value.takeIf { it.isNotBlank() } ?: "v2rayNG/1.10.x"

                val isBsMode = networkStatus.value == NetworkStatusChecker.STATUS_WHITELIST_ONLY
                val useYandex = yandexTranslateUpdateEnabled.value && isBsMode && coreState.value != DesktopCoreState.RUNNING

                GeekModeLogger.log(
                    "Subscriptions",
                    "Обновление ${enabledSubs.size} подписок (потоков: $concurrency, UA: $ua" +
                            (if (useYandex) ", обход через Яндекс.Переводчик" else "") +
                            (if (proxyP > 0) ", через локальный прокси :$proxyP" else "") +
                            ")..."
                )

                val updatedSubsList = _subscriptions.value.toMutableList()
                val updatedSubsLock = Any()
                val pendingBatches = mutableListOf<Pair<Collection<String>, List<Pair<String, com.kiktor.v2whitelist.core.model.ProfileItem>>>>()
                val snapshotServers = serverRepo.serversFlow.value

                coroutineScope {
                    val jobs = enabledSubs.map { sub ->
                        launch(Dispatchers.IO) {
                            semaphore.withPermit {
                                val mirrors = SubscriptionFetcher.parseMirrors(sub.url)
                                if (mirrors.isEmpty()) return@withPermit

                                GeekModeLogger.log("Subscriptions", "Загрузка: ${sub.name} (зеркал: ${mirrors.size})")

                                val outcome = fetchAndParseSubscriptionWithRetry(
                                    sub = sub,
                                    mirrors = mirrors,
                                    ua = ua,
                                    proxyP = proxyP,
                                    directOnly = directOnly,
                                    onlyViaProxy = onlyViaProxy,
                                    useYandex = useYandex
                                )

                                var batch: List<Pair<String, com.kiktor.v2whitelist.core.model.ProfileItem>> = emptyList()
                                var oldForSub: List<String> = emptyList()
                                if (outcome.parsed.isNotEmpty()) {
                                    oldForSub = snapshotServers.filter {
                                        it.second.subscriptionId == sub.id || it.second.subscriptionId == sub.name
                                    }.map { it.first }
                                    batch = outcome.parsed.map { generateStableServerGuid(it) to it }
                                }

                                synchronized(updatedSubsLock) {
                                    val subIdx = updatedSubsList.indexOfFirst { it.id == sub.id }
                                    val userInfo = outcome.fetchValue?.userInfo
                                    val hwidErr = outcome.fetchValue?.hwidError
                                    if (hwidErr != null) {
                                        val msg = outcome.errorDetail ?: formatHwidErrorMessage(sub.name, hwidErr)
                                        GeekModeLogger.log("Subscriptions", msg)
                                        clipboardNotice.value = msg
                                        if (subIdx >= 0) {
                                            updatedSubsList[subIdx] = updatedSubsList[subIdx].copy(
                                                lastUpdateFailed = true,
                                                lastUpdateError = outcome.errorCode
                                            )
                                        }
                                    } else if (batch.isNotEmpty()) {
                                        pendingBatches.add(oldForSub to batch)
                                        if (subIdx >= 0) {
                                            val prev = updatedSubsList[subIdx]
                                            updatedSubsList[subIdx] = prev.copy(
                                                lastUpdated = System.currentTimeMillis(),
                                                lastUpdateFailed = false,
                                                lastUpdateError = null,
                                                uploadBytes = userInfo?.uploadBytes ?: prev.uploadBytes,
                                                downloadBytes = userInfo?.downloadBytes ?: prev.downloadBytes,
                                                totalBytes = userInfo?.totalBytes ?: prev.totalBytes,
                                                expireTimestampSec = userInfo?.expireTimestampSec ?: prev.expireTimestampSec
                                            )
                                        }
                                        GeekModeLogger.log("Subscriptions", "${sub.name}: +${batch.size} узлов")
                                    } else {
                                        val existingCount = snapshotServers.count {
                                            it.second.subscriptionId == sub.id || it.second.subscriptionId == sub.name
                                        }
                                        val errDetail = outcome.errorDetail ?: "Ошибка загрузки"
                                        GeekModeLogger.log(
                                            "Subscriptions",
                                            "${sub.name}: сбой ($errDetail). Ранее полученные серверы сохранены ($existingCount узлов)."
                                        )
                                        if (subIdx >= 0) {
                                            val prev = updatedSubsList[subIdx]
                                            updatedSubsList[subIdx] = prev.copy(
                                                lastUpdateFailed = true,
                                                lastUpdateError = outcome.errorCode,
                                                uploadBytes = userInfo?.uploadBytes ?: prev.uploadBytes,
                                                downloadBytes = userInfo?.downloadBytes ?: prev.downloadBytes,
                                                totalBytes = userInfo?.totalBytes ?: prev.totalBytes,
                                                expireTimestampSec = userInfo?.expireTimestampSec ?: prev.expireTimestampSec
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                    jobs.joinAll()
                }

                _subscriptions.value = updatedSubsList
                saveSubscriptionsToStorage(updatedSubsList)

                if (pendingBatches.isNotEmpty()) {
                    val removed = serverRepo.replaceSubscriptionsBatch(pendingBatches, deduplicate = true)
                    inspectionStore.setLastRemovedDuplicates(removed)
                    inspectionStore.flushToDisk()
                    GeekModeLogger.log("Subscriptions", "Пакетное сохранение (${pendingBatches.size} подписок) завершено, устранено дубликатов: $removed")
                    _selectedGuid.value = serverRepo.getSelectedServerGuid()
                    notifyEsapPrecompute()
                }
            } catch (e: Exception) {
                GeekModeLogger.log("Subscriptions", "Критический сбой обновления: ${e.message}")
            } finally {
                _isUpdatingSub.value = false
            }
        }
    }

    fun updateSingleSubscription(subId: String, onComplete: ((Boolean, Int) -> Unit)? = null) {
        if (updatingSubIds.value.contains(subId)) return
        val targetSub = _subscriptions.value.find { it.id == subId } ?: return

        updatingSubIds.value = updatingSubIds.value + subId
        scope.launch {
            GeekModeLogger.log("Subscriptions", "Обновление подписки: ${targetSub.name}...")
            try {
                val subRoutePolicy = networkPolicy.value.subRoutePolicy
                val onlyViaProxy = subRoutePolicy == ServiceRoutePolicy.VPN_ONLY
                val directOnly = subRoutePolicy == ServiceRoutePolicy.DIRECT_ONLY
                if (onlyViaProxy && coreState.value != DesktopCoreState.RUNNING) {
                    ServiceNetworkAuditLog.record(
                        ServiceNetworkModule.SUBSCRIPTION,
                        targetSub.name,
                        NetworkAuditRoute.BLOCKED,
                        NetworkAuditStatus.BLOCKED_BY_POLICY,
                        "VPN_ONLY without active VPN"
                    )
                    GeekModeLogger.log(
                        "Subscriptions",
                        "Обновление ${targetSub.name} отменено: включена политика «Только через VPN», но VPN сейчас не запущен."
                    )
                    onComplete?.invoke(false, 0)
                    return@launch
                }

                val proxyP = if (!directOnly && coreState.value == DesktopCoreState.RUNNING) httpPort.value else 0
                val ua = subscriptionUserAgent.value.takeIf { it.isNotBlank() } ?: "v2rayNG/1.10.x"
                val isBsMode = networkStatus.value == NetworkStatusChecker.STATUS_WHITELIST_ONLY
                val useYandex = yandexTranslateUpdateEnabled.value && isBsMode && coreState.value != DesktopCoreState.RUNNING

                val mirrors = SubscriptionFetcher.parseMirrors(targetSub.url)
                if (mirrors.isEmpty()) {
                    onComplete?.invoke(false, 0)
                    return@launch
                }

                val outcome = fetchAndParseSubscriptionWithRetry(
                    sub = targetSub,
                    mirrors = mirrors,
                    ua = ua,
                    proxyP = proxyP,
                    directOnly = directOnly,
                    onlyViaProxy = onlyViaProxy,
                    useYandex = useYandex
                )

                val updatedSubsList = _subscriptions.value.toMutableList()
                val subIdx = updatedSubsList.indexOfFirst { it.id == subId }
                val userInfo = outcome.fetchValue?.userInfo
                val hwidErr = outcome.fetchValue?.hwidError
                val parsed = outcome.parsed

                if (hwidErr != null) {
                    val msg = outcome.errorDetail ?: formatHwidErrorMessage(targetSub.name, hwidErr)
                    if (subIdx >= 0) {
                        updatedSubsList[subIdx] = updatedSubsList[subIdx].copy(
                            lastUpdateFailed = true,
                            lastUpdateError = outcome.errorCode
                        )
                    }
                    _subscriptions.value = updatedSubsList
                    saveSubscriptionsToStorage(updatedSubsList)
                    GeekModeLogger.log("Subscriptions", msg)
                    clipboardNotice.value = msg
                    onComplete?.invoke(false, 0)
                } else if (parsed.isNotEmpty()) {
                    val currentServers = serverRepo.serversFlow.value
                    val oldForSub = currentServers.filter {
                        it.second.subscriptionId == targetSub.id || it.second.subscriptionId == targetSub.name
                    }.map { it.first }

                    val prevExitUrl = customEndpointUrl.value.trim()
                    val prevExitParsed = if (prevExitUrl.isNotBlank()) com.kiktor.v2whitelist.core.config.UniversalConfigParser.parse(prevExitUrl) else null
                    val prevPersonalSelected = personalSelectedGuid.value

                    val batch = parsed.map { generateStableServerGuid(it) to it }
                    serverRepo.replaceSubscriptionsBatch(listOf(oldForSub to batch), deduplicate = true)
                    _selectedGuid.value = serverRepo.getSelectedServerGuid()

                    // Восстановление выбранного личного сервера при обновлении подписки
                    if (prevPersonalSelected.isNotBlank() && oldForSub.contains(prevPersonalSelected)) {
                        val oldProfile = currentServers.firstOrNull { it.first == prevPersonalSelected }?.second
                        val matchedInBatch = batch.firstOrNull { (_, p) ->
                            (oldProfile != null && p.server.equals(oldProfile.server, ignoreCase = true) && p.serverPort == oldProfile.serverPort && p.remarks == oldProfile.remarks) ||
                            (oldProfile != null && p.server.equals(oldProfile.server, ignoreCase = true) && p.serverPort == oldProfile.serverPort)
                        }
                        if (matchedInBatch != null) {
                            personalSelectedGuid.value = matchedInBatch.first
                            settingsRepo.setString("pref_personal_selected_guid", matchedInBatch.first)
                        }
                    }

                    // Восстановление выходного узла при обновлении доверенной подписки
                    if (useCustomEndpoint.value && prevExitUrl.isNotBlank()) {
                        val matchedExitInBatch = batch.firstOrNull { (_, p) ->
                            com.kiktor.v2whitelist.core.config.UniversalConfigParser.toUri(p) == prevExitUrl ||
                            (prevExitParsed != null && !p.server.isNullOrBlank() && p.server.equals(prevExitParsed.server, ignoreCase = true) && p.serverPort == prevExitParsed.serverPort)
                        }
                        if (matchedExitInBatch != null) {
                            val newUri = com.kiktor.v2whitelist.core.config.UniversalConfigParser.toUri(matchedExitInBatch.second) ?: prevExitUrl
                            customEndpointUrl.value = newUri
                            settingsRepo.setString("pref_custom_endpoint_url", newUri)
                            settingsRepo.setBoolean("pref_custom_endpoint_enabled", true)
                        }
                    }

                    if (subIdx >= 0) {
                        val prev = updatedSubsList[subIdx]
                        updatedSubsList[subIdx] = prev.copy(
                            lastUpdated = System.currentTimeMillis(),
                            lastUpdateFailed = false,
                            lastUpdateError = null,
                            uploadBytes = userInfo?.uploadBytes ?: prev.uploadBytes,
                            downloadBytes = userInfo?.downloadBytes ?: prev.downloadBytes,
                            totalBytes = userInfo?.totalBytes ?: prev.totalBytes,
                            expireTimestampSec = userInfo?.expireTimestampSec ?: prev.expireTimestampSec
                        )
                    }
                    _subscriptions.value = updatedSubsList
                    saveSubscriptionsToStorage(updatedSubsList)
                    notifyEsapPrecompute()
                    GeekModeLogger.log("Subscriptions", "${targetSub.name}: успешно обновлена, получено +${parsed.size} узлов")
                    onComplete?.invoke(true, parsed.size)
                } else {
                    val errDetail = outcome.errorDetail ?: "Ошибка загрузки"
                    val existingCount = serverRepo.serversFlow.value.count {
                        it.second.subscriptionId == targetSub.id || it.second.subscriptionId == targetSub.name
                    }
                    if (subIdx >= 0) {
                        val prev = updatedSubsList[subIdx]
                        updatedSubsList[subIdx] = prev.copy(
                            lastUpdateFailed = true,
                            lastUpdateError = outcome.errorCode,
                            uploadBytes = userInfo?.uploadBytes ?: prev.uploadBytes,
                            downloadBytes = userInfo?.downloadBytes ?: prev.downloadBytes,
                            totalBytes = userInfo?.totalBytes ?: prev.totalBytes,
                            expireTimestampSec = userInfo?.expireTimestampSec ?: prev.expireTimestampSec
                        )
                    }
                    _subscriptions.value = updatedSubsList
                    saveSubscriptionsToStorage(updatedSubsList)
                    GeekModeLogger.log(
                        "Subscriptions",
                        "${targetSub.name}: сбой ($errDetail). Ранее полученные серверы сохранены ($existingCount узлов)."
                    )
                    onComplete?.invoke(false, 0)
                }
            } catch (e: Exception) {
                GeekModeLogger.log("Subscriptions", "Сбой обновления ${targetSub.name}: ${e.message}")
                onComplete?.invoke(false, 0)
            } finally {
                updatingSubIds.value = updatingSubIds.value - subId
            }
        }
    }

    private suspend fun detectAndUpdatePhysicalNetworkStatus(
        timeoutMs: Long = 1800L,
        allowNoInternet: Boolean = false
    ) {
        if (!networkPolicy.value.startupNetworkCheckEnabled) {
            networkStatus.value = NetworkStatusChecker.STATUS_FULL_INTERNET
            return
        }
        if (DesktopTunManager.isTunActive) return
        val primaryDomain = networkCheckPrimaryDomain.value.trim().ifBlank { "google.com" }
        val fallbackDomain = networkCheckFallbackDomain.value.trim().ifBlank { "ya.ru" }
        val client = NetworkStatusChecker.createCheckClient(timeoutMs = timeoutMs)
        try {
            val status = withContext(Dispatchers.IO) {
                val ya = async {
                    NetworkStatusChecker.checkHttpAccess(
                        client,
                        "https://$fallbackDomain"
                    )
                }
                val google = async {
                    NetworkStatusChecker.checkHttpAccess(
                        client,
                        "https://$primaryDomain"
                    )
                }
                val yaOk = ya.await()
                val googleOk = google.await()
                when {
                    yaOk && googleOk -> NetworkStatusChecker.STATUS_FULL_INTERNET
                    yaOk && !googleOk -> NetworkStatusChecker.STATUS_WHITELIST_ONLY
                    else -> NetworkStatusChecker.STATUS_NO_INTERNET
                }
            }
            ServiceNetworkAuditLog.record(
                ServiceNetworkModule.NETWORK_CHECK,
                "$primaryDomain, $fallbackDomain",
                NetworkAuditRoute.DIRECT,
                if (status == NetworkStatusChecker.STATUS_NO_INTERNET) NetworkAuditStatus.ERROR else NetworkAuditStatus.OK,
                when (status) {
                    NetworkStatusChecker.STATUS_FULL_INTERNET -> "FULL_INTERNET"
                    NetworkStatusChecker.STATUS_WHITELIST_ONLY -> "WHITELIST_ONLY"
                    else -> "NO_INTERNET"
                }
            )
            if (allowNoInternet || status != NetworkStatusChecker.STATUS_NO_INTERNET) {
                networkStatus.value = status
            }
        } finally {
            client.close()
        }
    }

    fun checkNetworkStatus() {
        if (isCheckingNetwork.value) return
        scope.launch {
            isCheckingNetwork.value = true
            try {
                // Не перезаписываем статус сети (БС/ЧС) проверкой сквозь активный VPN/TUN:
                // через рабочий туннель google.com всегда доступен, что ломает контекст ЭСАП.
                if (!DesktopTunManager.isTunActive && coreState.value != DesktopCoreState.RUNNING) {
                    detectAndUpdatePhysicalNetworkStatus(timeoutMs = 3000L, allowNoInternet = true)
                }
                if (networkPolicy.value.exitIpPolicy == ExitIpPolicy.AUTO) {
                    fetchExitIp(manual = false)
                }
            } catch (e: Exception) {
                GeekModeLogger.log("NetworkStatus", "Ошибка проверки сети: ${e.message}")
            } finally {
                isCheckingNetwork.value = false
            }
        }
    }

    fun selectServer(guid: String) {
        _selectedGuid.value = guid
        serverRepo.setSelectedServerGuid(guid)
        isManualSelection.value = true
        settingsRepo.setBoolean("pref_manual_server_selected", true)
        if (coreState.value == DesktopCoreState.RUNNING) {
            connectCurrent()
        }
    }

    fun selectAndConnectServer(guid: String) {
        _selectedGuid.value = guid
        serverRepo.setSelectedServerGuid(guid)
        isManualSelection.value = true
        settingsRepo.setBoolean("pref_manual_server_selected", true)
        connectCurrent()
    }

    private fun migrateLegacyModeAndSubscriptionsIfNeeded() {
        when (_scenario.value) {
            AppScenario.YOUTUBE -> {
                _scenario.value = AppScenario.VPN_BLACKLIST
                settingsRepo.setAppScenario(AppScenario.VPN_BLACKLIST)
                minSpeedThresholdMbps.value = 10.0
                speedTestOnCheck.value = true
                settingsRepo.setString("pref_min_speed_mbps", "10.0")
                settingsRepo.setBoolean("pref_speed_test_on_check", true)
            }
            AppScenario.KEEP_CURRENT -> {
                _scenario.value = AppScenario.AUTO
                settingsRepo.setAppScenario(AppScenario.AUTO)
            }
            else -> Unit
        }

        val migrationKey = "pref_mode_redesign_v1_migrated"
        val ytSubsMigrationKey = "pref_subs_youtube_migrated_v1"
        val needRedesignMigration = !settingsRepo.getBoolean(migrationKey, false)
        val needYtSubsMigration = !settingsRepo.getBoolean(ytSubsMigrationKey, false)
        if (!needRedesignMigration && !needYtSubsMigration) return

        val defaultIds = DefaultSubscriptions.PREPOPULATED_SUBS.map { it.id }.toSet()
        val removed = _removedSubIds.value
        val currentSubs = _subscriptions.value.toMutableList()
        var changed = false

        for (i in currentSubs.indices) {
            val sub = currentSubs[i]
            val normalized = CustomSubData.normalizeScenarios(sub.targetScenarios)
            if (normalized != sub.targetScenarios) {
                currentSubs[i] = sub.copy(targetScenarios = normalized)
                changed = true
            }
        }

        if (needRedesignMigration) {
            for (defSub in DefaultSubscriptions.PREPOPULATED_SUBS) {
                if (removed.contains(defSub.id)) continue
                val idx = currentSubs.indexOfFirst { it.id == defSub.id }
                if (idx >= 0) {
                    if (!currentSubs[idx].enabled) {
                        currentSubs[idx] = currentSubs[idx].copy(enabled = true)
                        changed = true
                    }
                } else {
                    currentSubs.add(defSub.copy(enabled = true))
                    changed = true
                }
            }
            // На всякий случай убедимся, что все дефолтные подписки в списке включены
            for (i in currentSubs.indices) {
                val sub = currentSubs[i]
                if (defaultIds.contains(sub.id) && !removed.contains(sub.id) && !sub.enabled) {
                    currentSubs[i] = sub.copy(enabled = true)
                    changed = true
                }
            }
        }

        if (changed) {
            _subscriptions.value = currentSubs
            saveSubscriptionsToStorage(currentSubs)
        }
        if (needRedesignMigration) {
            settingsRepo.setBoolean(migrationKey, true)
        }
        if (needYtSubsMigration) {
            settingsRepo.setBoolean(ytSubsMigrationKey, true)
        }
    }

    fun promptModeSettingsDialog() {
        showModeSettingsDialog.value = true
    }

    fun dismissModeSettingsDialog() {
        showModeSettingsDialog.value = false
    }

    fun setMinSpeedMbps(mbps: Double) {
        val clean = mbps.coerceAtLeast(0.0)
        val formatted = if (clean % 1.0 == 0.0) "${clean.toInt()}.0" else clean.toString()
        minSpeedThresholdMbps.value = clean
        val speedEnabled = clean > 0.0
        speedTestOnCheck.value = speedEnabled
        settingsRepo.runBatch {
            settingsRepo.setString("pref_min_speed_mbps", formatted)
            settingsRepo.setBoolean("pref_speed_test_on_check", speedEnabled)
        }
        settingsRevision.value++
    }

    fun setScenario(sc: AppScenario) {
        val normalized = when (sc) {
            AppScenario.YOUTUBE -> AppScenario.VPN_BLACKLIST
            AppScenario.KEEP_CURRENT -> AppScenario.AUTO
            else -> sc
        }
        _scenario.value = normalized
        settingsRepo.setAppScenario(normalized)
        isManualSelection.value = false
        settingsRepo.setBoolean("pref_manual_server_selected", false)
        if (coreState.value == DesktopCoreState.RUNNING || coreState.value == DesktopCoreState.STARTING) {
            // Запуск автопоиска узлов под выбранный сценарий (Авто / БС / ЧС)
            startSmartConnect()
        }
    }

    fun toggleConnect() {
        if (coreState.value == DesktopCoreState.RUNNING || coreState.value == DesktopCoreState.STARTING) {
            stopCore()
        } else {
            if (fullScanState.value.isScanning) {
                GeekModeLogger.log("DesktopApp", "Невозможно подключиться: выполняется полное сканирование серверов.")
                return
            }
            if (isManualSelection.value && !_selectedGuid.value.isNullOrBlank()) {
                if (!ensureLinuxSudoForTun(PendingSudoAction.CONNECT_CURRENT)) return
                xrayRunner.markStarting()
                GeekModeLogger.log("DesktopApp", "Ручной режим: запуск выбранного сервера ${_selectedGuid.value}")
                connectCurrent()
            } else {
                if (!ensureLinuxSudoForTun(PendingSudoAction.START_SMART_CONNECT)) return
                xrayRunner.markStarting()
                GeekModeLogger.log("DesktopApp", "Авто-режим (${_scenario.value}): запуск SmartConnect...")
                startSmartConnect()
            }
        }
    }

    private var smartConnectJob: Job? = null

    fun startSmartConnect() {
        if (fullScanState.value.isScanning) {
            GeekModeLogger.log("SmartConnect", "Невозможно запустить автопоиск: идёт полное сканирование серверов.")
            return
        }
        if (!ensureLinuxSudoForTun(PendingSudoAction.START_SMART_CONNECT)) return
        smartConnectJob?.cancel()
        smartConnectManager.stop()
        V2WCoreScanner.stop()
        DesktopProfileVerifier.stop()
        _smartConnectStatus.value = com.kiktor.v2whitelist.desktop.ui.i18n.I18n.get(appLanguage.value).smartConnectScanning
        xrayRunner.markStarting()
        smartConnectJob = scope.launch {
            try {
                // Снимаем старый/зависший TUN перед поиском серверов, чтобы сканер и верификатор шли по физической сети
                withContext(Dispatchers.IO) {
                    DesktopTunManager.ensureStopped(sessionSudoPassword)
                }
                val ok = smartConnectManager.startSmartConnect(
                    scenario = _scenario.value,
                    minSpeedMbps = minSpeedThresholdMbps.value,
                    speedCheckEnabled = speedTestOnCheck.value
                )
                if (!ok && coreState.value == DesktopCoreState.STARTING) {
                    xrayRunner.setError("Нет доступных серверов под сценарий ${_scenario.value}")
                    _smartConnectStatus.value = null
                }
            } catch (e: CancellationException) {
                GeekModeLogger.log("AppState", "Автопоиск отменён пользователем.")
                _smartConnectStatus.value = null
                if (coreState.value == DesktopCoreState.STARTING) {
                    xrayRunner.setStopped()
                }
            } catch (e: Exception) {
                GeekModeLogger.log("AppState", "Ошибка автопоиска: ${e.message}")
                xrayRunner.setError(e.message ?: "Сбой автопоиска")
                _smartConnectStatus.value = null
            } finally {
                smartConnectManager.stop()
                V2WCoreScanner.stop()
                DesktopProfileVerifier.stop()
            }
        }
    }

    val isSwitchingServer = MutableStateFlow(false)

    fun switchToNextServer(fromFailover: Boolean = false) {
        if (isSwitchingServer.value) return
        if (!ensureLinuxSudoForTun(PendingSudoAction.SWITCH_TO_NEXT_SERVER)) return
        scope.launch {
            isSwitchingServer.value = true
            isManualSelection.value = false
            settingsRepo.setBoolean("pref_manual_server_selected", false)
            try {
                esapManager.onSessionEnded(
                    endedByFailure = fromFailover,
                    serversForPrecompute = serverRepo.serversFlow.value,
                    groupRegexMap = buildEsapGroupRegexMap()
                )
                val currentGuidBeforeSwitch = _selectedGuid.value
                val currentProfileBeforeSwitch = currentGuidBeforeSwitch?.let { serverRepo.getServerConfig(it) }
                val isCurrentPersonalBefore = currentProfileBeforeSwitch != null &&
                    com.kiktor.v2whitelist.core.model.PersonalServersConfig.isPersonalServer(currentProfileBeforeSwitch.subscriptionId)

                if (!isCurrentPersonalBefore && multiTunnelCoordinator.snapshot.value.isActive) {
                    val instantSlot = withContext(Dispatchers.IO) {
                        multiTunnelCoordinator.failoverToStandby(if (fromFailover) "failover" else "switch")
                    }
                    if (instantSlot != null) {
                        serverRepo.setSelectedServerGuid(instantSlot.serverGuid)
                        _selectedGuid.value = instantSlot.serverGuid
                        _smartConnectStatus.value = null
                        serverRepo.getServerConfig(instantSlot.serverGuid)?.let { p ->
                            onEsapSessionStarted(instantSlot.serverGuid, p)
                        }
                        GeekModeLogger.log(
                            "MultiTunnel",
                            "Мгновенное переключение на резерв ${instantSlot.chainTag}: ${instantSlot.serverRemarks}"
                        )
                        startFailoverWatchdog()
                        fetchExitIp()
                        return@launch
                    }
                }

                xrayRunner.markStarting()
                _smartConnectStatus.value = "Переключение на следующий сервер…"
                val bgBindIface = activeTunBindInterface?.trim()?.takeIf { it.isNotEmpty() }
                if (DesktopTunManager.isTunActive && bgBindIface != null) {
                    GeekModeLogger.log("AppState", "Фоновый перебор серверов через физический интерфейс $bgBindIface без разрыва TUN.")
                } else {
                    // Снимаем активный TUN, чтобы проверка кандидатов при переключении шла по физической сети
                    withContext(Dispatchers.IO) {
                        DesktopTunManager.ensureStopped(sessionSudoPassword)
                    }
                }
                val currentGuid = _selectedGuid.value
                val currentProfile = currentGuid?.let { serverRepo.getServerConfig(it) }
                val isCurrentPersonal = currentProfile != null && com.kiktor.v2whitelist.core.model.PersonalServersConfig.isPersonalServer(currentProfile.subscriptionId)

                if (personalServersEnabled.value && isCurrentPersonal) {
                    val allPersonal = servers.value.filter { com.kiktor.v2whitelist.core.model.PersonalServersConfig.isPersonalServer(it.second.subscriptionId) }
                    val otherPersonal = allPersonal.filter { it.first != _selectedGuid.value }
                    val next = otherPersonal.firstOrNull()
                    if (next != null) {
                        GeekModeLogger.log("AppState", "Переключение на следующий личный сервер: ${next.second.remarks}")
                        personalSelectedGuid.value = next.first
                        settingsRepo.setString("pref_personal_selected_guid", next.first)
                        selectServer(next.first)
                        connectCurrent()
                        return@launch
                    }
                    if (!personalFallbackPublic.value) {
                        xrayRunner.setError("Нет других доступных личных серверов")
                        _smartConnectStatus.value = null
                        return@launch
                    }
                }

                val current = _selectedGuid.value
                if (!isCurrentPersonal && !current.isNullOrBlank()) {
                    if (fromFailover) {
                        serverSwitchCooldown.markFailure(current)
                        serverRepo.removeVipServer(current)
                    } else {
                        serverSwitchCooldown.markManualSwitch(current)
                    }
                }
                val success = smartConnectManager.switchToNextServer(current)
                if (!success) {
                    GeekModeLogger.log("AppState", "Быстрое переключение не нашло узлов, запуск полного поиска...")
                    _smartConnectStatus.value = "Поиск альтернативных узлов…"
                    val fullSuccess = smartConnectManager.startSmartConnect(
                        scenario = _scenario.value,
                        minSpeedMbps = minSpeedThresholdMbps.value,
                        speedCheckEnabled = speedTestOnCheck.value,
                        excludeGuid = current
                    )
                    if (!fullSuccess) {
                        xrayRunner.setError("Нет доступных серверов под текущий сценарий")
                        _smartConnectStatus.value = null
                    }
                }
            } catch (e: CancellationException) {
                GeekModeLogger.log("AppState", "Смена сервера отменена пользователем.")
                _smartConnectStatus.value = null
            } catch (e: Exception) {
                GeekModeLogger.log("AppState", "Ошибка смены сервера: ${e.message}")
                xrayRunner.setError(e.message ?: "Сбой смены сервера")
                _smartConnectStatus.value = null
            } finally {
                isSwitchingServer.value = false
            }
        }
    }

    fun promptLocationFilterDialog() {
        showLocationFilterDialog.value = true
    }

    fun dismissLocationFilterDialog() {
        showLocationFilterDialog.value = false
    }

    fun setLocationFilterMode(mode: LocationFilterMode) {
        locationFilterMode.value = mode
        settingsRepo.setString("pref_location_filter_mode", mode.name)
        smartConnectManager.cleanVipCacheForFilter()
    }

    fun toggleLocationFilter(tag: String) {
        val current = locationFilterSet.value.toMutableSet()
        if (current.contains(tag)) {
            current.remove(tag)
        } else {
            current.add(tag)
        }
        locationFilterSet.value = current
        settingsRepo.setString("pref_location_filter_set", jsonHelper.encodeToString(current))
        smartConnectManager.cleanVipCacheForFilter()
    }

    fun resetLocationFilterToDefault() {
        val defaults = ServerTagResolver.getDefaultFilterSet()
        locationFilterSet.value = defaults
        settingsRepo.setString("pref_location_filter_set", jsonHelper.encodeToString(defaults))
        smartConnectManager.cleanVipCacheForFilter()
    }

    fun promptServiceCheckDialog() {
        showServiceCheckDialog.value = true
    }

    fun dismissServiceCheckDialog() {
        showServiceCheckDialog.value = false
    }

    fun promptAppSplitDialog() {
        showAppSplitDialog.value = true
    }

    fun dismissAppSplitDialog() {
        showAppSplitDialog.value = false
    }

    fun setTunEnginePreference(pref: TunEnginePreference) {
        tunEnginePreference.value = pref
        settingsRepo.setString("pref_tun_engine", pref.name)
    }

    fun setAppSplitEnabled(enabled: Boolean) {
        appSplitTunnelingEnabled.value = enabled
        settingsRepo.setBoolean("pref_app_split_enabled", enabled)
    }

    fun setAppSplitMode(mode: AppSplitMode) {
        appSplitTunnelingMode.value = mode
        settingsRepo.setString("pref_app_split_mode", mode.name)
    }

    fun setAppSplitRoute(appId: String, target: String) {
        val clean = appId.trim()
        if (clean.isEmpty()) return
        val key = clean.lowercase()
        val updatedDirect = appSplitDirectApps.value.filterNot { it.lowercase() == key }.toMutableList()
        val updatedProxy = appSplitProxyApps.value.filterNot { it.lowercase() == key }.toMutableList()
        when (target.uppercase()) {
            "DIRECT" -> updatedDirect.add(clean)
            "PROXY" -> updatedProxy.add(clean)
        }
        appSplitDirectApps.value = updatedDirect
        appSplitProxyApps.value = updatedProxy
        settingsRepo.setString("pref_app_split_direct_apps", jsonHelper.encodeToString(updatedDirect))
        settingsRepo.setString("pref_app_split_proxy_apps", jsonHelper.encodeToString(updatedProxy))
    }

    fun setServiceCheckEnabled(enabled: Boolean) {
        serviceCheckEnabled.value = enabled
        settingsRepo.setBoolean("pref_service_check_enabled", enabled)
        settingsRevision.value++
    }

    fun setMultiTunnelEnabled(enabled: Boolean) {
        multiTunnelEnabled.value = enabled
        settingsRepo.setBoolean(MultiTunnelConstants.PREF_ENABLED, enabled)
        settingsRevision.value++
    }

    fun setMultiTunnelCount(count: Int) {
        val clamped = count.coerceIn(MultiTunnelConstants.MIN_TUNNEL_COUNT, MultiTunnelConstants.MAX_TUNNEL_COUNT)
        multiTunnelCount.value = clamped
        settingsRepo.setInt(MultiTunnelConstants.PREF_TUNNEL_COUNT, clamped)
        settingsRevision.value++
    }

    fun setMultiTunnelAutoReplenish(enabled: Boolean) {
        multiTunnelAutoReplenish.value = enabled
        settingsRepo.setBoolean(MultiTunnelConstants.PREF_AUTO_REPLENISH, enabled)
        settingsRevision.value++
    }

    fun buildEsapGroupRegexMap(): Map<String, String> {
        val map = mutableMapOf<String, String>()
        for (sub in _subscriptions.value) {
            if (sub.groupRegex.isNotBlank()) {
                map[sub.id] = sub.groupRegex
                map[sub.name] = sub.groupRegex
                map["custom_sub_${sub.id}"] = sub.groupRegex
            }
        }
        return map
    }

    private fun resolveSubscriptionName(subId: String): String {
        val sub = _subscriptions.value.firstOrNull {
            it.id == subId || it.name == subId || "custom_sub_${it.id}" == subId
        }
        return sub?.name ?: subId.ifBlank { "Manual" }
    }

    private fun currentEsapContext(): EsapNetworkContext {
        return EsapNetworkContext.fromInternetStatus(networkStatus.value)
    }

    private fun currentEsapMode(profile: ProfileItem? = null): EsapMode {
        val endpointOn = if (profile != null) {
            !resolveActiveCustomEndpointUrl(profile).isNullOrBlank()
        } else {
            useCustomEndpoint.value && customEndpointUrl.value.isNotBlank()
        }
        return when {
            endpointOn -> EsapMode.EXIT_NODE
            serviceCheckEnabled.value -> EsapMode.SERVICES
            else -> EsapMode.STANDARD
        }
    }

    private fun onEsapSessionStarted(guid: String, profile: ProfileItem) {
        if (com.kiktor.v2whitelist.core.model.PersonalServersConfig.isPersonalServer(profile.subscriptionId)) return
        esapManager.onSessionStarted(
            guid = guid,
            profile = profile,
            subscriptionName = resolveSubscriptionName(profile.subscriptionId),
            groupRegexMap = buildEsapGroupRegexMap(),
            networkContext = currentEsapContext(),
            mode = currentEsapMode(profile)
        )
    }

    fun notifyEsapPrecompute() {
        esapManager.precomputeAllAsync(serverRepo.serversFlow.value, buildEsapGroupRegexMap())
    }

    fun clearEsapHistory() {
        esapManager.clearAll(serverRepo.serversFlow.value, buildEsapGroupRegexMap())
    }

    fun updateEsapStrategyPreferences(
        context: EsapNetworkContext,
        prefs: com.kiktor.v2whitelist.core.domain.esap.V2WStrategyPreferences
    ) {
        esapManager.updateStrategyPreferences(context, prefs)
    }

    fun resetEsapStrategySnapshot(context: EsapNetworkContext) {
        esapManager.resetStrategySnapshot(context)
    }

    private fun buildMultiTunnelGeneratorOptions(): XrayGeneratorOptions {
        val endpoint = if (useCustomEndpoint.value) customEndpointUrl.value.trim().ifBlank { null } else null
        return XrayGeneratorOptions(
            allowInsecureDefault = allowInsecure.value,
            customEndpointUrl = endpoint,
            muxEnabled = muxEnabled.value,
            muxConcurrency = muxTcpConcurrency.value,
            muxXudpConcurrency = muxXudpConcurrency.value,
            fragmentEnabled = fragmentEnabled.value,
            fragmentPackets = fragmentPackets.value,
            fragmentLength = fragmentLength.value,
            fragmentInterval = fragmentInterval.value,
            bindInterface = activeTunBindInterface
        )
    }

    fun toggleService(id: String, enabled: Boolean) {
        val updated = servicesList.value.map {
            if (it.id == id) it.copy(enabled = enabled) else it
        }
        servicesList.value = updated
        settingsRepo.setString(
            "pref_service_check_items",
            com.kiktor.v2whitelist.core.model.servicecheck.ServiceCheckItem.serializeList(updated)
        )
    }

    fun addCustomService(name: String, url: String) {
        val cleanUrl = when {
            url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true) -> url
            else -> "https://$url"
        }
        val newItem = com.kiktor.v2whitelist.core.model.servicecheck.ServiceCheckItem(
            id = "custom_" + System.currentTimeMillis(),
            name = name.trim(),
            url = cleanUrl.trim(),
            enabled = true,
            isCustom = true
        )
        val updated = servicesList.value + newItem
        servicesList.value = updated
        settingsRepo.setString(
            "pref_service_check_items",
            com.kiktor.v2whitelist.core.model.servicecheck.ServiceCheckItem.serializeList(updated)
        )
    }

    fun removeCustomService(id: String) {
        val updated = servicesList.value.filter { it.id != id }
        servicesList.value = updated
        settingsRepo.setString(
            "pref_service_check_items",
            com.kiktor.v2whitelist.core.model.servicecheck.ServiceCheckItem.serializeList(updated)
        )
    }

    fun resetServicesToDefault() {
        val defaults = com.kiktor.v2whitelist.core.model.servicecheck.ServiceCheckItem.DEFAULT_SERVICES
        servicesList.value = defaults
        settingsRepo.setString(
            "pref_service_check_items",
            com.kiktor.v2whitelist.core.model.servicecheck.ServiceCheckItem.serializeList(defaults)
        )
    }

    fun checkServicesAvailability() {
        if (isCheckingServices.value) return
        scope.launch {
            isCheckingServices.value = true
            try {
                GeekModeLogger.log("GeekMode", "Запуск параллельной проверки доступности сервисов...")
                val enabled = servicesList.value.filter { it.enabled }
                if (enabled.isEmpty()) {
                    GeekModeLogger.log("GeekMode", "Нет включенных сервисов для проверки.")
                    serviceCheckResults.value = emptyList()
                    return@launch
                }
                val activeSocksPort = if (coreState.value == DesktopCoreState.RUNNING) socksPort.value else null
                val activeHttpPort = if (coreState.value == DesktopCoreState.RUNNING) httpPort.value else null
                val creds = if (coreState.value == DesktopCoreState.RUNNING) activeProxyCredentials() else null
                if (activeHttpPort != null || activeSocksPort != null) {
                    GeekModeLogger.log("GeekMode", "Проверка сервисов через прокси (HTTP: $activeHttpPort, SOCKS: $activeSocksPort)...")
                } else {
                    GeekModeLogger.log("GeekMode", "Ядро не запущено — проверка прямого подключения к сервисам...")
                }
                val results = com.kiktor.v2whitelist.core.domain.servicecheck.ServiceAvailabilityChecker.checkServicesParallel(
                    services = enabled,
                    socksPort = activeSocksPort,
                    httpPort = activeHttpPort,
                    timeoutMs = 6000L,
                    socksUser = creds?.first,
                    socksPass = creds?.second
                )
                serviceCheckResults.value = results
                for (res in results) {
                    val statusStr = if (res.success) "Доступен (${res.latencyMs}ms)" else "Недоступен (${res.errorMessage ?: "code ${res.httpCode}"})"
                    GeekModeLogger.log("GeekMode", "Сервис ${res.service.name}: $statusStr")
                }
            } catch (e: Exception) {
                GeekModeLogger.log("GeekMode", "Ошибка проверки сервисов: ${e.message}")
            } finally {
                isCheckingServices.value = false
            }
        }
    }

    fun clearAllLocations() {
        val empty = emptySet<String>()
        locationFilterSet.value = empty
        settingsRepo.setString("pref_location_filter_set", jsonHelper.encodeToString(empty))
        smartConnectManager.cleanVipCacheForFilter()
    }

    fun stopCore() {
        connectJob?.cancel()
        connectJob = null
        smartConnectJob?.cancel()
        smartConnectJob = null
        smartConnectManager.stop()
        V2WCoreScanner.stop()
        isSwitchingServer.value = false
        stopFailoverWatchdog()
        esapManager.onSessionEnded(
            endedByFailure = false,
            serversForPrecompute = serverRepo.serversFlow.value,
            groupRegexMap = buildEsapGroupRegexMap()
        )
        multiTunnelBridge.clearTrackedSlots()
        scope.launch { multiTunnelCoordinator.stop() }
        _smartConnectStatus.value = null
        exitIp.value = null
        exitIpError.value = null
        activeTunBindInterface = null
        xrayRunner.stop()
        if (DesktopTunManager.isTunActive) {
            DesktopTunManager.stop(sessionSudoPassword)
        }
        if (isSystemProxyActive.value) {
            DesktopProxyManager.disableSystemProxy()
            isSystemProxyActive.value = false
        }
    }

    fun shutdownOnExit() {
        fullScanManager.stopFullScan()
        stopCore()
        if (DesktopTunManager.isWindows && stopServiceOnExit.value) {
            DesktopTunManager.stopWindowsService()
        }
    }

    fun toggleSystemProxy() {
        val target = !isSystemProxyActive.value
        if (target) {
            val success = DesktopProxyManager.enableSystemProxy(socksPort.value, httpPort.value)
            isSystemProxyActive.value = success
            if (success) {
                setAutoEnableSystemProxy(true)
                GeekModeLogger.log("Proxy", "Системный прокси ОС включён (SOCKS=${socksPort.value}, HTTP=${httpPort.value})")
            } else {
                GeekModeLogger.log("Proxy", "Не удалось включить системный прокси ОС")
                clipboardNotice.value = "Не удалось включить системный прокси ОС"
            }
        } else {
            DesktopProxyManager.disableSystemProxy()
            isSystemProxyActive.value = false
            setAutoEnableSystemProxy(false)
            GeekModeLogger.log("Proxy", "Системный прокси ОС отключён")
        }
    }

    fun setAutoEnableSystemProxy(enabled: Boolean) {
        autoEnableSystemProxy.value = enabled
        settingsRepo.setBoolean("auto_enable_system_proxy", enabled)
    }

    fun setAllowLan(enabled: Boolean) {
        allowLan.value = enabled
        settingsRepo.setBoolean("allow_lan", enabled)
        if (coreState.value == DesktopCoreState.RUNNING) {
            connectCurrent()
        }
    }

    fun copyToClipboard(text: String, label: String) {
        if (DesktopProxyManager.copyToClipboard(text)) {
            scope.launch {
                clipboardNotice.value = "Скопировано: $label"
                delay(2500)
                clipboardNotice.value = null
            }
        }
    }

    fun openUri(uri: String) {
        DesktopProxyManager.openUri(uri)
    }

    private var connectJob: Job? = null

    fun connectCurrent() {
        val guid = _selectedGuid.value ?: scenarioFilteredServers.value.firstOrNull()?.first ?: servers.value.firstOrNull()?.first ?: return
        val rawProfile = serverRepo.getServerConfig(guid) ?: return

        var profile = rawProfile
        val cfIp = cloudflareIp.value.trim()
        val gSni = globalSni.value.trim()
        if (cfIp.isNotBlank() && (profile.network == "ws" || profile.network == "httpupgrade" || profile.network == "grpc")) {
            profile = profile.copy(server = cfIp)
            GeekModeLogger.log("GeekMode", "Применён Cloudflare Clean IP: $cfIp для ${profile.remarks}")
        }
        if (gSni.isNotBlank()) {
            profile = profile.copy(sni = gSni)
            GeekModeLogger.log("GeekMode", "Применён Global SNI: $gSni для ${profile.remarks}")
        }

        if (!ensureLinuxSudoForTun(PendingSudoAction.CONNECT_CURRENT)) return

        checkNetworkConflictsAsync()

        connectJob?.cancel()
        connectJob = scope.launch {
            val listenAddr = if (allowLan.value) "0.0.0.0" else "127.0.0.1"
            val directDomains = if (domainSplitTunnelingEnabled.value) {
                customDirectDomains.value.split(",", "\n").map { it.trim() }.filter { it.isNotBlank() }
            } else emptyList()
            val proxyDomains = if (domainSplitTunnelingEnabled.value) {
                customProxyDomains.value.split(",", "\n").map { it.trim() }.filter { it.isNotBlank() }
            } else emptyList()

            val endpoint = resolveActiveCustomEndpointUrl(profile)
            exitIp.value = null
            exitIpError.value = null

            val currentSocksPort = socksPort.value
            val currentHttpPort = if (httpPort.value > 0 && httpPort.value != currentSocksPort) httpPort.value else currentSocksPort + 1

            _smartConnectStatus.value = "Запуск сетевого ядра Xray…"
            val isTunMode = routingMode.value != "PROXY"
            // Снимаем предыдущий TUN до определения физического интерфейса и запуска нового Xray/TUN
            if (DesktopTunManager.isTunActive || (DesktopTunManager.isWindows && isTunMode)) {
                withContext(Dispatchers.IO) {
                    DesktopTunManager.ensureStopped(sessionSudoPassword)
                }
            }
            // Определяем реальный контекст физической сети (БС/ЧС), пока TUN снят
            detectAndUpdatePhysicalNetworkStatus(timeoutMs = 1500L, allowNoInternet = false)
            // В TUN-режиме на Windows привязываем исходящие сокеты Xray к физическому адаптеру,
            // иначе трафик ядра (прямой/до сервера) заворачивается обратно в TUN и ломает интернет.
            val tunBindInterface = if (isTunMode && DesktopTunManager.isWindows)
                DesktopTunManager.detectPhysicalInterfaceNameForBind() else null
            activeTunBindInterface = tunBindInterface
            if (tunBindInterface != null) GeekModeLogger.log("TUN", "Xray привязан к интерфейсу: $tunBindInterface")
            syncLoopbackProxyAuthenticator()
            multiTunnelCoordinator.stop()
            multiTunnelBridge.clearTrackedSlots()
            val canMultiTunnel = multiTunnelEnabled.value &&
                !com.kiktor.v2whitelist.core.model.PersonalServersConfig.isPersonalServer(profile.subscriptionId)
            val activeProxyCreds = activeProxyCredentials()
            val started = xrayRunner.start(
                profile = profile,
                scenario = _scenario.value,
                xrayBinaryPath = xrayBinaryPath.value.takeIf { it.isNotBlank() && java.io.File(it).exists() },
                httpPort = currentHttpPort,
                socksPort = currentSocksPort,
                listenAddress = listenAddr,
                customDirectDomains = directDomains,
                customProxyDomains = proxyDomains,
                domainWhitelistMode = if (domainSplitTunnelingEnabled.value) domainWhitelistMode.value else false,
                upstreamProxyHost = null,
                upstreamProxyPort = null,
                upstreamProxyType = null,
                sudoPassword = null,
                socksUsername = activeProxyCreds?.first,
                socksPassword = activeProxyCreds?.second,
                remoteDns = remoteDns.value.ifBlank { null },
                internalDns = internalDns.value.ifBlank { null },
                dnsHosts = dnsHosts.value.ifBlank { null },
                allowInsecure = allowInsecure.value,
                sniffingEnabled = sniffingEnabled.value,
                routeOnly = routeOnly.value,
                muxEnabled = muxEnabled.value,
                muxConcurrency = muxTcpConcurrency.value,
                muxXudpConcurrency = muxXudpConcurrency.value,
                customEndpointUrl = endpoint,
                bypassRussianServices = bypassRussianServices.value,
                bypassPrivateIps = vpnBypassLan.value,
                preferIpv6 = preferIpv6.value,
                fragmentEnabled = fragmentEnabled.value,
                fragmentPackets = fragmentPackets.value,
                fragmentLength = fragmentLength.value,
                fragmentInterval = fragmentInterval.value,
                bindInterface = tunBindInterface,
                useFakeDns = isTunMode && useFakeDns.value,
                interceptDnsPort53 = isTunMode,
                multiTunnelEnabled = canMultiTunnel
            )
            if (started) {
                _smartConnectStatus.value = "Настройка маршрутизации (${routingMode.value})…"
                if (!isTunMode) {
                    activeTunBindInterface = null
                    if (DesktopTunManager.isTunActive) {
                        DesktopTunManager.stop(sessionSudoPassword)
                    }
                    if (autoEnableSystemProxy.value || isSystemProxyActive.value) {
                        DesktopProxyManager.enableSystemProxy(currentSocksPort, currentHttpPort)
                        isSystemProxyActive.value = true
                    }
                } else {
                    // Перед поднятием системного TUN убеждаемся, что выбранный сервер реально работает через локальный SOCKS5
                    val proxyReady = withContext(Dispatchers.IO) {
                        verifyLocalProxyBeforeTun(currentSocksPort)
                    }
                    if (!proxyReady) {
                        val srvName = profile.remarks.ifBlank { profile.server }
                        GeekModeLogger.log("TUN", "Сервер $srvName не отвечает через локальный прокси — отмена поднятия TUN.")
                        stopFailoverWatchdog()
                        if (autoFailover.value && !isSwitchingServer.value) {
                            GeekModeLogger.log("TUN", "Запуск переключения на рабочий сервер (режим TUN сохранён)...")
                            switchToNextServer()
                        } else {
                            xrayRunner.stop()
                            xrayRunner.setError("Сервер $srvName не отвечает (таймаут соединения)")
                            _smartConnectStatus.value = null
                        }
                        return@launch
                    }

                    // Режим TUN: запуск сетевого адаптера v2w-tun (tun2socks либо кастомный v2w-tun)
                    val parsedTunDns = vpnDns.value
                        .split(',', ';', '\n', '\r', ' ', '\t')
                        .map { it.trim() }
                        .filter { token ->
                            val parts = token.split('.')
                            parts.size == 4 && parts.all { it.toIntOrNull() in 0..255 }
                        }
                        .distinct()
                        .ifEmpty { listOf("1.1.1.1", "8.8.8.8") }
                    val tunStarted = withContext(Dispatchers.IO) {
                        DesktopTunManager.start(
                            socksPort = currentSocksPort,
                            serverAddress = profile.server,
                            sudoPassword = sessionSudoPassword,
                            tunIp = vpnInterfaceAddress.value.ifBlank { null },
                            tunEnginePreference = tunEnginePreference.value,
                            appSplitConfig = AppSplitTunnelingConfig(
                                enabled = appSplitTunnelingEnabled.value,
                                mode = appSplitTunnelingMode.value,
                                directApps = appSplitDirectApps.value,
                                proxyApps = appSplitProxyApps.value
                            ),
                            directDns = internalDns.value.trim().ifBlank { null },
                            allowServiceMode = !windowsServiceDisabledByUser.value,
                            selfTestUrl = when (networkPolicy.value.winTunSelfTestPolicy) {
                                WinTunSelfTestPolicy.FULL, WinTunSelfTestPolicy.CUSTOM_URL_ONLY -> tunSelfTestUrl.value
                                WinTunSelfTestPolicy.DISABLED -> ""
                            },
                            bypassLan = vpnBypassLan.value,
                            dnsServers = parsedTunDns
                        )
                    }
                    if (DesktopTunManager.isWindows && !windowsServiceDisabledByUser.value) {
                        val stPolicy = networkPolicy.value.winTunSelfTestPolicy
                        ServiceNetworkAuditLog.record(
                            ServiceNetworkModule.TUN_SELF_TEST,
                            tunSelfTestUrl.value.ifBlank { "1.1.1.1 / cp.cloudflare.com" },
                            if (stPolicy == WinTunSelfTestPolicy.DISABLED) NetworkAuditRoute.BLOCKED else NetworkAuditRoute.VPN,
                            when {
                                stPolicy == WinTunSelfTestPolicy.DISABLED -> NetworkAuditStatus.BLOCKED_BY_POLICY
                                tunStarted -> NetworkAuditStatus.OK
                                else -> NetworkAuditStatus.ERROR
                            },
                            stPolicy.name
                        )
                    }
                    if (tunStarted) {
                        GeekModeLogger.log("TUN", "Сетевой интерфейс v2w-tun успешно поднят. Весь трафик ОС направлен через TUN.")
                        refreshWindowsServiceStatus()
                        if (isSystemProxyActive.value) {
                            DesktopProxyManager.disableSystemProxy()
                            isSystemProxyActive.value = false
                        }
                    } else if (DesktopTunManager.isWindows && DesktopTunManager.lastStartSelfTestFailed) {
                        GeekModeLogger.log("TUN", "TUN интерфейс поднят, но самопроверка интернета через туннель не прошла (режим TUN сохранён).")
                        stopFailoverWatchdog()
                        if (autoFailover.value && !isSwitchingServer.value) {
                            clipboardNotice.value = "Самопроверка TUN не прошла — подбираем другой сервер…"
                            switchToNextServer()
                        } else {
                            xrayRunner.stop()
                            xrayRunner.setError("Самопроверка TUN не прошла. Подробности в логах службы v2w-service.")
                            _smartConnectStatus.value = null
                        }
                        return@launch
                    } else {
                        activeTunBindInterface = null
                        val failReason = DesktopTunManager.lastStartFailureReason
                        val reason = when (failReason) {
                            TunStartFailureReason.NO_DEFAULT_GATEWAY ->
                                "Не удалось определить физический шлюз по умолчанию для безопасного запуска TUN."
                            TunStartFailureReason.BINARY_NOT_FOUND ->
                                "Исполняемый файл TUN-движка не найден."
                            TunStartFailureReason.ROUTE_SETUP_FAILED ->
                                "Не удалось настроить системные маршруты для TUN."
                            TunStartFailureReason.PROCESS_EXITED ->
                                "TUN-процесс завершился с ошибкой при старте."
                            TunStartFailureReason.PRIVILEGE_REQUIRED, TunStartFailureReason.NONE, TunStartFailureReason.SERVICE_SELFTEST_FAILED -> when {
                                DesktopTunManager.isWindows ->
                                    "TUN адаптер (Wintun) не может быть запущен на Windows без прав Администратора."
                                else ->
                                    "TUN интерфейс не может быть поднят без прав root (драйвер tun не загружен или нет прав администратора)."
                            }
                        }
                        GeekModeLogger.log("TUN", "$reason Включен системный прокси как резерв.")
                        clipboardNotice.value = "$reason Включен системный прокси."
                        routingMode.value = "PROXY"
                        if (autoEnableSystemProxy.value) {
                            DesktopProxyManager.enableSystemProxy(currentSocksPort, currentHttpPort)
                            isSystemProxyActive.value = true
                        }
                    }
                }
                fetchExitIp(manual = false)
                _smartConnectStatus.value = null
                onEsapSessionStarted(guid, profile)
                if (canMultiTunnel && xrayRunner.isApiReady()) {
                    val pol = networkPolicy.value
                    multiTunnelCoordinator.start(
                        config = MultiTunnelConfig(
                            enabled = true,
                            tunnelCount = multiTunnelCount.value,
                            autoReplenish = pol.multiTunnelAutoReplenish,
                            standbyCheckIntervalMs = pol.multiTunnelStandbyIntervalSec.coerceAtLeast(10) * 1000L
                        ),
                        primaryGuid = guid,
                        primaryRemarks = profile.remarks.ifBlank { profile.server.orEmpty() }
                    )
                }
                startFailoverWatchdog()
            } else {
                stopFailoverWatchdog()
                _smartConnectStatus.value = null
            }
        }
    }

    private var failoverJob: Job? = null

    private fun startFailoverWatchdog() {
        failoverJob?.cancel()
        if (!networkPolicy.value.heartbeatEnabled) {
            GeekModeLogger.log("Failover", "Auto-Failover отключён в настройках Контроля сети.")
            return
        }

        failoverJob = scope.launch(Dispatchers.IO) {
            GeekModeLogger.log("Failover", "Watchdog авто-переключения запущен. Ожидание прогрева туннеля (10 сек)...")
            delay(10_000L)
            var consecutiveFails = 0
            while (isActive && coreState.value == DesktopCoreState.RUNNING) {
                val intervalSec = networkPolicy.value.heartbeatIntervalSec.coerceAtLeast(5)
                delay(intervalSec * 1000L)
                if (!isActive || coreState.value != DesktopCoreState.RUNNING) break

                val isAlive = testTunnelConnectivity()
                if (!isAlive) {
                    consecutiveFails++
                    GeekModeLogger.log("Failover", "Heartbeat проверка туннеля завершилась неудачей ($consecutiveFails/2)")
                    if (consecutiveFails >= 2) {
                        val physOk = isPhysicalNetworkAlive()
                        if (physOk) {
                            isPhysicalNetworkOffline.value = false
                            // Контрольная перепроверка туннеля после арбитража физической сети
                            if (testTunnelConnectivity()) {
                                consecutiveFails = 0
                                GeekModeLogger.log("Failover", "Туннель ответил на контрольной проверке после арбитража — переключение отменено.")
                                continue
                            }
                            GeekModeLogger.log("Failover", "Физическая сеть доступна, но туннель не отвечает. Запуск Auto-Failover...")
                            consecutiveFails = 0
                            withContext(Dispatchers.Main) {
                                switchToNextServer(fromFailover = true)
                            }
                            break
                        } else {
                            isPhysicalNetworkOffline.value = true
                            GeekModeLogger.log("Failover", "Физическая сеть недоступна, сбой не связан с сервером. Ожидание сети...")
                            while (isActive && coreState.value == DesktopCoreState.RUNNING && !isPhysicalNetworkAlive()) {
                                val recSec = networkPolicy.value.offlineRecoveryIntervalSec.coerceAtLeast(3)
                                delay(recSec * 1000L)
                            }
                            if (isActive && coreState.value == DesktopCoreState.RUNNING) {
                                isPhysicalNetworkOffline.value = false
                                consecutiveFails = 0
                                GeekModeLogger.log("Failover", "Физическая сеть восстановлена, возобновление мониторинга туннеля...")
                            }
                        }
                    }
                } else {
                    consecutiveFails = 0
                    isPhysicalNetworkOffline.value = false
                }
            }
        }
    }

    private fun stopFailoverWatchdog() {
        failoverJob?.cancel()
        failoverJob = null
        isPhysicalNetworkOffline.value = false
    }

    private suspend fun verifyLocalProxyBeforeTun(port: Int): Boolean {
        for (attempt in 1..2) {
            if (testTunnelConnectivity(port)) return true
            if (attempt < 2) delay(400L)
        }
        return false
    }

    internal fun generateProxyCredentials(): Pair<String, String> {
        val login = "v2w_${UUID.randomUUID().toString().replace("-", "").take(6)}"
        val pass = UUID.randomUUID().toString().replace("-", "").take(10)
        return login to pass
    }

    internal fun ensureLocalProxyCredentialsGenerated(): Pair<String, String> {
        val currentLogin = localProxyLogin.value.trim()
        val currentPass = localProxyPassword.value.trim()
        val (login, pass) = if (currentLogin.isNotBlank() && currentPass.isNotBlank()) {
            currentLogin to currentPass
        } else {
            val generated = generateProxyCredentials()
            (currentLogin.ifBlank { generated.first }) to (currentPass.ifBlank { generated.second })
        }
        if (login != localProxyLogin.value || pass != localProxyPassword.value) {
            localProxyLogin.value = login
            localProxyPassword.value = pass
            settingsRepo.runBatch {
                settingsRepo.setString("pref_local_proxy_login", login)
                settingsRepo.setString("pref_local_proxy_pass", pass)
            }
        }
        return login to pass
    }

    internal fun activeProxyCredentials(): Pair<String, String>? {
        if (routingMode.value != "PROXY" || !localProxyAuthEnabled.value) return null
        val user = localProxyLogin.value
        val pass = localProxyPassword.value
        return if (user.isNotBlank() && pass.isNotBlank()) user to pass else null
    }

    internal fun syncLoopbackProxyAuthenticator() {
        if (activeProxyCredentials() != null) {
            com.kiktor.v2whitelist.core.domain.security.LoopbackProxyAuthenticator.install(
                userProvider = { activeProxyCredentials()?.first.orEmpty() },
                passProvider = { activeProxyCredentials()?.second.orEmpty() },
                allowedPortsProvider = {
                    setOf(socksPort.value, httpPort.value).filter { it > 0 }.toSet()
                }
            )
        }
    }

    private fun testTunnelConnectivity(port: Int = socksPort.value): Boolean {
        val customUrl = V2WCoreScanner.resolveGenerate204DestUrl(connectionCheckServiceUrl.value)
        val checkUrls = listOfNotNull(
            customUrl,
            "https://cp.cloudflare.com/generate_204",
            "https://www.google.com/generate_204"
        ).distinct()

        syncLoopbackProxyAuthenticator()
        val proxy = java.net.Proxy(java.net.Proxy.Type.SOCKS, java.net.InetSocketAddress("127.0.0.1", port))

        for (checkUrl in checkUrls) {
            var conn: java.net.HttpURLConnection? = null
            try {
                val url = java.net.URI.create(checkUrl).toURL()
                conn = (url.openConnection(proxy) as java.net.HttpURLConnection).apply {
                    connectTimeout = 4000
                    readTimeout = 4000
                    instanceFollowRedirects = false
                    requestMethod = "GET"
                }
                val code = conn.responseCode
                if (code in 200..399) {
                    ServiceNetworkAuditLog.record(
                        ServiceNetworkModule.HEARTBEAT,
                        checkUrl,
                        NetworkAuditRoute.VPN,
                        NetworkAuditStatus.OK,
                        "HTTP $code"
                    )
                    return true
                }
            } catch (_: Exception) {
            } finally {
                try { conn?.disconnect() } catch (_: Exception) {}
            }
        }
        ServiceNetworkAuditLog.record(
            ServiceNetworkModule.HEARTBEAT,
            checkUrls.first(),
            NetworkAuditRoute.VPN,
            NetworkAuditStatus.ERROR,
            "All 204 probes failed"
        )
        return false
    }

    @Volatile
    private var lastActiveNetCheckTimeMs = 0L

    fun refreshActivePhysicalNetworkStatus(force: Boolean = false) {
        if (coreState.value != DesktopCoreState.RUNNING || !networkPolicy.value.networkArbitrationEnabled) {
            isPhysicalNetworkOffline.value = false
            return
        }
        val now = System.currentTimeMillis()
        if (!force && now - lastActiveNetCheckTimeMs < 3_000L) return
        lastActiveNetCheckTimeMs = now
        scope.launch(Dispatchers.IO) {
            val alive = isPhysicalNetworkAlive()
            if (coreState.value == DesktopCoreState.RUNNING) {
                isPhysicalNetworkOffline.value = !alive
            } else {
                isPhysicalNetworkOffline.value = false
            }
        }
    }

    private fun isPhysicalNetworkAlive(): Boolean {
        if (!networkPolicy.value.networkArbitrationEnabled) return true
        if (DesktopTunManager.isTunActive) {
            return DesktopTunManager.hasPhysicalDefaultGateway()
        }
        val ok = try {
            java.net.Socket().use { socket ->
                socket.connect(java.net.InetSocketAddress("1.1.1.1", 53), 2000)
                true
            }
        } catch (_: Exception) {
            try {
                java.net.Socket().use { socket ->
                    socket.connect(java.net.InetSocketAddress("77.88.8.8", 53), 2000)
                    true
                }
            } catch (_: Exception) {
                false
            }
        }
        ServiceNetworkAuditLog.record(
            ServiceNetworkModule.NETWORK_CHECK,
            "1.1.1.1:53 / 77.88.8.8:53",
            NetworkAuditRoute.DIRECT,
            if (ok) NetworkAuditStatus.OK else NetworkAuditStatus.ERROR,
            "Physical arbitration"
        )
        return ok
    }

    fun toggleVip(guid: String) {
        val currentVips = serverRepo.getVipServerGuids()
        if (currentVips.contains(guid)) {
            serverRepo.removeVipServer(guid)
        } else {
            serverRepo.addVipServer(guid, vipCacheLimit.value)
        }
    }

    fun removeVipServer(guid: String) {
        serverRepo.removeVipServer(guid)
        GeekModeLogger.log("GeekMode", "Сервер удален из списка топ-серверов")
    }

    fun setGlobalSni(sni: String) {
        globalSni.value = sni
        settingsRepo.setString("pref_global_sni", sni)
    }

    fun setCloudflareIp(ip: String) {
        cloudflareIp.value = ip
        settingsRepo.setString("pref_cloudflare_ip", ip)
    }

    fun setCustomUserAgent(ua: String) {
        customUserAgent.value = ua
        settingsRepo.setString("pref_custom_user_agent", ua)
    }

    private fun resolveActiveCustomEndpointUrl(profile: ProfileItem?): String? {
        sanitizeExitNode()
        val isPersonal = profile != null && com.kiktor.v2whitelist.core.model.PersonalServersConfig.isPersonalServer(profile.subscriptionId)
        if (isPersonal && personalIgnoreExitNode.value) return null
        if (!useCustomEndpoint.value || customEndpointUrl.value.isBlank()) return null

        val epUrl = customEndpointUrl.value.trim()
        val epParsed = com.kiktor.v2whitelist.core.config.UniversalConfigParser.parse(epUrl)
        if (profile != null && epParsed != null && epParsed.server == profile.server && epParsed.serverPort == profile.serverPort) {
            return null
        }
        return epUrl
    }

    private fun applyExitIpBody(text: String, isRunning: Boolean) {
        val ipMatch = Regex("\"ip\"\\s*:\\s*\"([^\"]+)\"").find(text)?.groupValues?.get(1)
        val country = Regex("\"(?:country_name|country)\"\\s*:\\s*\"([^\"]+)\"").find(text)?.groupValues?.get(1)
        if (ipMatch != null) {
            val full = "$ipMatch (${country ?: "Online"})"
            exitIp.value = full
            exitIpError.value = null
            publicIpInfo.value = full
            GeekModeLogger.log("GeekMode", "Exit IP определён: $full")
        } else if (isRunning) {
            exitIp.value = null
            exitIpError.value = "Некорректный ответ IP API"
        }
    }

    fun fetchExitIp(manual: Boolean = true) {
        scope.launch {
            val policy = networkPolicy.value
            val isRunning = coreState.value == DesktopCoreState.RUNNING
            val checkUrl = connectionCheckServiceUrl.value.trim().ifBlank { "https://api.myip.la/en?json" }
            when (policy.exitIpPolicy) {
                ExitIpPolicy.DISABLED -> {
                    ServiceNetworkAuditLog.record(
                        ServiceNetworkModule.EXIT_IP,
                        checkUrl,
                        NetworkAuditRoute.BLOCKED,
                        NetworkAuditStatus.BLOCKED_BY_POLICY,
                        "Disabled in NetworkControl"
                    )
                    return@launch
                }
                ExitIpPolicy.MANUAL_ONLY -> if (!manual) return@launch
                ExitIpPolicy.ON_VPN_CONNECT -> if (!manual && !isRunning) return@launch
                ExitIpPolicy.AUTO -> Unit
            }

            val routePolicy = policy.exitIpRoutePolicy
            if (routePolicy == ServiceRoutePolicy.VPN_ONLY && !isRunning) {
                ServiceNetworkAuditLog.record(
                    ServiceNetworkModule.EXIT_IP,
                    checkUrl,
                    NetworkAuditRoute.BLOCKED,
                    NetworkAuditStatus.BLOCKED_BY_POLICY,
                    "VPN_ONLY without active VPN"
                )
                return@launch
            }

            val useProxy = routePolicy != ServiceRoutePolicy.DIRECT_ONLY && isRunning
            val creds = if (useProxy) activeProxyCredentials() else null
            exitIpError.value = null
            if (useProxy && creds != null) {
                try {
                    val (code, text) = com.kiktor.v2whitelist.desktop.engine.DesktopProxyHttpClient.getText(
                        url = checkUrl,
                        socksPort = socksPort.value,
                        proxyUser = creds.first,
                        proxyPass = creds.second,
                        timeoutMs = 5000L
                    ).getOrThrow()
                    ServiceNetworkAuditLog.record(
                        ServiceNetworkModule.EXIT_IP,
                        checkUrl,
                        NetworkAuditRoute.VPN,
                        if (code in 200..299) NetworkAuditStatus.OK else NetworkAuditStatus.ERROR,
                        "HTTP $code"
                    )
                    if (code in 200..299) {
                        applyExitIpBody(text, isRunning = true)
                    } else {
                        exitIp.value = null
                        exitIpError.value = "HTTP $code через туннель"
                    }
                } catch (e: Exception) {
                    val detail = e.message?.takeIf { it.isNotBlank() } ?: e::class.simpleName ?: "Unknown error"
                    ServiceNetworkAuditLog.record(
                        ServiceNetworkModule.EXIT_IP,
                        checkUrl,
                        NetworkAuditRoute.VPN,
                        NetworkAuditStatus.ERROR,
                        detail
                    )
                    GeekModeLogger.log("GeekMode", "Не удалось определить Exit IP: $detail")
                    exitIp.value = null
                    val hasEndpoint = useCustomEndpoint.value && customEndpointUrl.value.isNotBlank()
                    exitIpError.value = if (hasEndpoint) "Нет ответа через конечный узел" else "Нет ответа через туннель"
                }
                return@launch
            }

            val proxyP = if (useProxy) httpPort.value else 0
            val client = SubscriptionFetcher.createHttpClient(
                httpProxyHost = "127.0.0.1",
                httpProxyPort = proxyP,
                timeoutMs = 5000L
            )
            try {
                val resp = client.get(checkUrl)
                ServiceNetworkAuditLog.record(
                    ServiceNetworkModule.EXIT_IP,
                    checkUrl,
                    if (proxyP > 0) NetworkAuditRoute.VPN else NetworkAuditRoute.DIRECT,
                    if (resp.status.value in 200..299) NetworkAuditStatus.OK else NetworkAuditStatus.ERROR,
                    "HTTP ${resp.status.value}"
                )
                if (resp.status.value in 200..299) {
                    applyExitIpBody(resp.bodyAsText(), isRunning)
                } else if (isRunning) {
                    exitIp.value = null
                    exitIpError.value = "HTTP ${resp.status.value} через туннель"
                }
            } catch (e: Exception) {
                val detail = e.message?.takeIf { it.isNotBlank() } ?: e::class.simpleName ?: "Unknown error"
                ServiceNetworkAuditLog.record(
                    ServiceNetworkModule.EXIT_IP,
                    checkUrl,
                    if (proxyP > 0) NetworkAuditRoute.VPN else NetworkAuditRoute.DIRECT,
                    NetworkAuditStatus.ERROR,
                    detail
                )
                GeekModeLogger.log("GeekMode", "Не удалось определить Exit IP: $detail")
                if (isRunning) {
                    exitIp.value = null
                    val hasEndpoint = useCustomEndpoint.value && customEndpointUrl.value.isNotBlank()
                    exitIpError.value = if (hasEndpoint) "Нет ответа через конечный узел" else "Нет ответа через туннель"
                }
            } finally {
                client.close()
            }
        }
    }

    fun forcePingTest() {
        val guid = _selectedGuid.value ?: return
        val profile = serverRepo.getServerConfig(guid) ?: return
        scope.launch {
            isForcePinging.value = true
            GeekModeLogger.log("GeekMode", "Force Ping: проверка ${profile.remarks}...")
            val ping = if (coreState.value == DesktopCoreState.RUNNING) {
                val creds = activeProxyCredentials()
                if (creds != null) {
                    var delayMs = com.kiktor.v2whitelist.desktop.engine.DesktopProxyHttpClient.testDelay(
                        socksPort = socksPort.value,
                        proxyUser = creds.first,
                        proxyPass = creds.second,
                        testUrl = "https://www.google.com/generate_204",
                        timeoutMs = 4500L
                    )
                    if (delayMs <= 0L) {
                        delayMs = com.kiktor.v2whitelist.desktop.engine.DesktopProxyHttpClient.testDelay(
                            socksPort = socksPort.value,
                            proxyUser = creds.first,
                            proxyPass = creds.second,
                            testUrl = "https://cp.cloudflare.com/generate_204",
                            timeoutMs = 4500L
                        )
                    }
                    delayMs
                } else {
                    val activeHttpPort = if (httpPort.value > 0 && httpPort.value != socksPort.value) httpPort.value else socksPort.value + 1
                    var delayMs = NodePingTester.testHttpProxyDelay(
                        proxyPort = activeHttpPort,
                        testUrl = "https://www.google.com/generate_204",
                        timeoutMs = 4500L
                    )
                    if (delayMs <= 0L) {
                        delayMs = NodePingTester.testHttpProxyDelay(
                            proxyPort = activeHttpPort,
                            testUrl = "https://cp.cloudflare.com/generate_204",
                            timeoutMs = 4500L
                        )
                    }
                    delayMs
                }
            } else {
                val xrayPath = settingsRepo.getString("xray_path").takeIf { it.isNotBlank() && java.io.File(it).exists() }
                val verifyRes = DesktopProfileVerifier.verifyProfile(
                    profile = profile,
                    xrayBinaryPath = xrayPath,
                    timeoutMs = 4500L,
                    speedCheckEnabled = false,
                    customEndpointUrl = resolveActiveCustomEndpointUrl(profile),
                    endpointE2eCheckEnabled = true
                )
                if (verifyRes.success && verifyRes.latencyMs > 0) {
                    verifyRes.latencyMs
                } else {
                    NodePingTester.testSingleTcp(profile)
                }
            }
            _pingMap.value = _pingMap.value + (guid to ping)
            GeekModeLogger.log("GeekMode", "Результат: ${if (ping > 0) "${ping}ms" else "Ошибка (-1)"}")
            fetchExitIp(manual = true)
            isForcePinging.value = false
        }
    }

    fun startOrStopFullScan(): Boolean {
        if (fullScanState.value.isScanning) {
            fullScanManager.stopFullScan()
            return true
        }
        return fullScanManager.startFullScan()
    }

    fun stopFullScan() {
        fullScanManager.stopFullScan()
    }

    fun setScanCheckServicesEnabled(enabled: Boolean) {
        fullScanManager.setScanCheckServicesEnabled(enabled)
    }

    fun toggleServerVip(guid: String) {
        val current = serverRepo.getVipServerGuids()
        if (guid in current) {
            serverRepo.removeVipServer(guid)
        } else {
            serverRepo.addVipServer(guid, vipCacheLimit.value)
        }
    }

    fun reinspectServer(guid: String) {
        fullScanManager.reinspectServer(guid)
    }

    fun runServerSpeedTest(guid: String) {
        fullScanManager.runSpeedTest(guid)
    }

    fun connectToServerDirectly(guid: String) {
        fullScanManager.stopFullScan()
        selectAndConnectServer(guid)
    }

    fun pingVipServers() {
        val scan = fullScanState.value
        if (scan.isScanning && scan.mode == DesktopFullScanMode.VIP_PING) {
            fullScanManager.stopFullScan()
            return
        }
        if (fullScanManager.pingVipNative()) {
            scope.launch {
                isPingingVip.value = true
                fullScanState.collect { st ->
                    if (!st.isScanning || st.mode != DesktopFullScanMode.VIP_PING) {
                        isPingingVip.value = false
                        return@collect
                    }
                }
            }
        }
    }

    fun findMoreVipServers() {
        val scan = fullScanState.value
        if (scan.isScanning && scan.mode == DesktopFullScanMode.VIP_FIND) {
            fullScanManager.stopFullScan()
            return
        }
        if (fullScanManager.findVipNative()) {
            scope.launch {
                isFindingVip.value = true
                fullScanState.collect { st ->
                    if (!st.isScanning || st.mode != DesktopFullScanMode.VIP_FIND) {
                        isFindingVip.value = false
                        return@collect
                    }
                }
            }
        }
    }

    fun deleteServer(guid: String) {
        val deletedProfile = serverRepo.getServerConfig(guid)
        if (_selectedGuid.value == guid && coreState.value == DesktopCoreState.RUNNING) {
            stopCore()
        }
        serverRepo.removeServer(guid)
        _selectedGuid.value = serverRepo.getSelectedServerGuid()
        if (deletedProfile != null) {
            val deletedUri = com.kiktor.v2whitelist.core.config.UniversalConfigParser.toUri(deletedProfile)
            if (!deletedUri.isNullOrBlank() && customEndpointUrl.value == deletedUri) {
                setExitNode(null)
            }
        }
    }

    fun sanitizeExitNode() {
        val epUrl = customEndpointUrl.value.trim()
        if (epUrl.isBlank()) {
            if (useCustomEndpoint.value) {
                useCustomEndpoint.value = false
                settingsRepo.setBoolean("pref_custom_endpoint_enabled", false)
            }
            return
        }
        val epParsed = com.kiktor.v2whitelist.core.config.UniversalConfigParser.parse(epUrl)
        val personalServers = servers.value.filter {
            com.kiktor.v2whitelist.core.model.PersonalServersConfig.isPersonalServer(it.second.subscriptionId)
        }
        val matchedProfile = personalServers.firstOrNull { (_, p) ->
            com.kiktor.v2whitelist.core.config.UniversalConfigParser.toUri(p) == epUrl ||
                (epParsed != null && !p.server.isNullOrBlank() && p.server.equals(epParsed.server, ignoreCase = true) && p.serverPort == epParsed.serverPort)
        }
        if (matchedProfile != null) {
            val latestUri = com.kiktor.v2whitelist.core.config.UniversalConfigParser.toUri(matchedProfile.second)
            if (!latestUri.isNullOrBlank() && latestUri != epUrl) {
                customEndpointUrl.value = latestUri
                settingsRepo.setString("pref_custom_endpoint_url", latestUri)
            }
        } else {
            GeekModeLogger.log("AppState", "Автоочистка некорректного/публичного конечного узла")
            useCustomEndpoint.value = false
            customEndpointUrl.value = ""
            settingsRepo.setBoolean("pref_custom_endpoint_enabled", false)
            settingsRepo.setString("pref_custom_endpoint_url", "")
        }
    }

    fun setExitNodeEnabled(enabled: Boolean) {
        if (enabled && customEndpointUrl.value.isBlank()) return
        useCustomEndpoint.value = enabled
        settingsRepo.setBoolean("pref_custom_endpoint_enabled", enabled)
        if (coreState.value == DesktopCoreState.RUNNING) {
            connectCurrent()
        }
    }

    fun setExitNode(guid: String?) {
        if (guid.isNullOrBlank()) {
            useCustomEndpoint.value = false
            customEndpointUrl.value = ""
            settingsRepo.setBoolean("pref_custom_endpoint_enabled", false)
            settingsRepo.setString("pref_custom_endpoint_url", "")
            GeekModeLogger.log("AppState", "Конечный узел отключен")
        } else {
            val profile = serverRepo.getServerConfig(guid)
            if (profile == null || !com.kiktor.v2whitelist.core.model.PersonalServersConfig.isPersonalServer(profile.subscriptionId)) {
                GeekModeLogger.log("AppState", "Отклонено назначение публичного сервера конечным узлом")
                useCustomEndpoint.value = false
                customEndpointUrl.value = ""
                settingsRepo.setBoolean("pref_custom_endpoint_enabled", false)
                settingsRepo.setString("pref_custom_endpoint_url", "")
                return
            }
            val uri = com.kiktor.v2whitelist.core.config.UniversalConfigParser.toUri(profile) ?: ""
            useCustomEndpoint.value = true
            customEndpointUrl.value = uri
            settingsRepo.setBoolean("pref_custom_endpoint_enabled", true)
            settingsRepo.setString("pref_custom_endpoint_url", uri)
            GeekModeLogger.log("AppState", "Назначен конечный узел: ${profile.remarks}")
        }
        if (coreState.value == DesktopCoreState.RUNNING) {
            connectCurrent()
        }
    }

    fun pingServer(guid: String) {
        val profile = serverRepo.getServerConfig(guid) ?: return
        scope.launch {
            val ping = NodePingTester.testSingleTcp(profile)
            _pingMap.value = _pingMap.value + (guid to ping)
        }
    }

    fun runSmartConnect(minSpeedMbps: Double = 1.0) {
        if (_isV2WScanning.value || fullScanState.value.isScanning) return
        if (!ensureLinuxSudoForTun(PendingSudoAction.START_SMART_CONNECT)) return
        scope.launch {
            _isV2WScanning.value = true
            try {
                smartConnectManager.startSmartConnect(
                    scenario = _scenario.value,
                    minSpeedMbps = minSpeedMbps,
                    speedCheckEnabled = true
                )
            } catch (e: Exception) {
                GeekModeLogger.log("SmartConnect", "Сбой: ${e.message}")
            } finally {
                _isV2WScanning.value = false
            }
        }
    }

    fun saveSettings(
        subUrl: String,
        xrayPath: String,
        v2wPath: String,
        httpP: Int,
        socksP: Int,
        autoSystemProxy: Boolean = autoEnableSystemProxy.value,
        lan: Boolean = allowLan.value,
        directDomains: String = customDirectDomains.value,
        proxyDomains: String = customProxyDomains.value,
        subUserAgent: String = subscriptionUserAgent.value,
        subThreads: Int = subscriptionThreads.value,
        subAutoUpdate: Boolean = subscriptionAutoUpdate.value,
        subIntervalMins: Int = subscriptionUpdateIntervalMinutes.value,
        subUpdateOnStart: Boolean = subscriptionUpdateOnStartup.value,
        subOnlyViaProxy: Boolean = subscriptionUpdateOnlyViaProxy.value,
        customEndpoint: Boolean = useCustomEndpoint.value,
        customEndpointConfig: String = customEndpointUrl.value,
        customEndpointSub: String = customEndpointSubUrl.value,
        endpointE2eCheck: Boolean = endpointE2eCheckEnabled.value,
        bypassRu: Boolean = bypassRussianServices.value,
        checkUrl: String = connectionCheckServiceUrl.value,
        smartBatch: Int = smartConnectBatchSize.value,
        smartPreset: String = smartDistributionPreset.value,
        v2wCore: Boolean = useV2WCore.value,
        fallbackScanner: Boolean = useFallbackScanner.value,
        tcpPrecheck: Int = tcpPrecheckConcurrency.value,
        v2wSockets: Int = v2wCoreSockets.value,
        v2wFullVerify: Boolean = v2wFullVerifyMode.value,
        removeInsecure: Boolean = removeInsecureProfiles.value,
        testBeforeConnect: Boolean = testProfileBeforeConnect.value,
        serviceCheck: Boolean = serviceCheckEnabled.value,
        speedTestCheck: Boolean = speedTestOnCheck.value,
        speedTestBytes: Int = speedTestDownloadBytes.value,
        speedTestTimeout: Int = speedTestTimeoutMs.value,
        minSpeed: Double = minSpeedThresholdMbps.value,
        autoFailoverEnabled: Boolean = autoFailover.value,
        heartbeatSec: Int = heartbeatIntervalSeconds.value,
        smartFailoverEnabled: Boolean = smartFailover.value,
        degradationKb: Int = failoverDegradationThresholdKb.value,
        stuckSec: Int = failoverStuckDurationSeconds.value,
        netCheckEnabled: Boolean = networkCheckEnabled.value,
        primaryDomain: String = networkCheckPrimaryDomain.value,
        fallbackDomain: String = networkCheckFallbackDomain.value,
        betaUpdates: Boolean = receiveBetaUpdates.value,
        githubTokenVal: String = githubToken.value,
        gitlabTokenVal: String = gitlabToken.value,
        codebergTokenVal: String = codebergToken.value,
        prefIpv6: Boolean = preferIpv6.value,
        localDnsVal: Boolean = useLocalDns.value,
        fakeDnsVal: Boolean = useFakeDns.value,
        addHttpProxyVal: Boolean = additionalHttpProxy.value,
        vpnDnsVal: String = vpnDns.value,
        vpnBypassLanVal: Boolean = vpnBypassLan.value,
        vpnAddressVal: String = vpnInterfaceAddress.value,
        vpnMtuVal: Int = vpnMtu.value,
        sniffingVal: Boolean = sniffingEnabled.value,
        routeOnlyVal: Boolean = routeOnly.value,
        allowInsecureVal: Boolean = allowInsecure.value,
        localPortVal: Int = socksP,
        localAuthEnabledVal: Boolean = localProxyAuthEnabled.value,
        localLoginVal: String = localProxyLogin.value,
        localPassVal: String = localProxyPassword.value,
        remoteDnsVal: String = remoteDns.value,
        internalDnsVal: String = internalDns.value,
        dnsHostsVal: String = dnsHosts.value,
        muxVal: Boolean = muxEnabled.value,
        muxTcpVal: Int = muxTcpConcurrency.value,
        muxXudpVal: Int = muxXudpConcurrency.value,
        fragmentVal: Boolean = fragmentEnabled.value,
        fragmentLenVal: String = fragmentLength.value,
        fragmentIntVal: String = fragmentInterval.value,
        fragmentPackVal: String = fragmentPackets.value,
        yandexUpdateVal: Boolean = yandexTranslateUpdateEnabled.value,
        domainSplitVal: Boolean = domainSplitTunnelingEnabled.value,
        domainWhitelistVal: Boolean = domainWhitelistMode.value,
        vipLimit: Int = vipCacheLimit.value,
        autoCheckUpdatesVal: Boolean = autoCheckUpdates.value,
        verifyConcurrencyVal: Int = verifyConcurrency.value,
        tunEnginePrefVal: TunEnginePreference = tunEnginePreference.value,
        appSplitEnabledVal: Boolean = appSplitTunnelingEnabled.value,
        appSplitModeVal: AppSplitMode = appSplitTunnelingMode.value,
        tunSelfTestUrlVal: String = tunSelfTestUrl.value
    ) {
        subscriptionUrl.value = subUrl
        xrayBinaryPath.value = xrayPath
        v2wScanPath.value = v2wPath
        autoEnableSystemProxy.value = autoSystemProxy
        allowLan.value = lan
        customDirectDomains.value = directDomains
        customProxyDomains.value = proxyDomains
        subscriptionUserAgent.value = subUserAgent
        subscriptionThreads.value = subThreads
        subscriptionAutoUpdate.value = subAutoUpdate
        val cleanCheckUrl = sanitizeSingleLineInput(checkUrl)
        val cleanTunSelfTestUrl = sanitizeSingleLineInput(tunSelfTestUrlVal)
        val cleanVpnDns = sanitizeSingleLineInput(vpnDnsVal)
        val cleanVpnAddress = sanitizeSingleLineInput(vpnAddressVal)
        val cleanLocalLogin = sanitizeSingleLineInput(localLoginVal)
        val cleanLocalPass = sanitizeSingleLineInput(localPassVal)
        val cleanRemoteDns = sanitizeSingleLineInput(remoteDnsVal)
        val cleanInternalDns = sanitizeSingleLineInput(internalDnsVal)
        val cleanDnsHosts = sanitizeMultilineInput(dnsHostsVal)

        subscriptionUpdateIntervalMinutes.value = subIntervalMins
        subscriptionUpdateOnStartup.value = subUpdateOnStart
        subscriptionUpdateOnlyViaProxy.value = subOnlyViaProxy
        useCustomEndpoint.value = customEndpoint
        customEndpointUrl.value = customEndpointConfig
        customEndpointSubUrl.value = customEndpointSub
        endpointE2eCheckEnabled.value = endpointE2eCheck
        fullScanManager.notifyConfigChanged()
        bypassRussianServices.value = bypassRu
        connectionCheckServiceUrl.value = cleanCheckUrl
        tunSelfTestUrl.value = cleanTunSelfTestUrl

        smartConnectBatchSize.value = smartBatch
        smartDistributionPreset.value = smartPreset
        useV2WCore.value = v2wCore
        useFallbackScanner.value = fallbackScanner
        val clampedTcp = tcpPrecheck.coerceIn(1, 200)
        val clampedV2w = v2wSockets.coerceIn(1, 100)
        tcpPrecheckConcurrency.value = clampedTcp
        v2wCoreSockets.value = clampedV2w
        v2wFullVerifyMode.value = v2wFullVerify
        removeInsecureProfiles.value = removeInsecure
        testProfileBeforeConnect.value = testBeforeConnect
        serviceCheckEnabled.value = serviceCheck
        speedTestOnCheck.value = speedTestCheck
        speedTestDownloadBytes.value = speedTestBytes
        speedTestTimeoutMs.value = speedTestTimeout
        minSpeedThresholdMbps.value = minSpeed
        autoFailover.value = autoFailoverEnabled
        heartbeatIntervalSeconds.value = heartbeatSec
        smartFailover.value = smartFailoverEnabled
        failoverDegradationThresholdKb.value = degradationKb
        failoverStuckDurationSeconds.value = stuckSec
        networkCheckEnabled.value = netCheckEnabled
        networkCheckPrimaryDomain.value = primaryDomain
        networkCheckFallbackDomain.value = fallbackDomain
        receiveBetaUpdates.value = betaUpdates
        val cleanGithubToken = sanitizeSingleLineInput(githubTokenVal)
        val cleanGitlabToken = sanitizeSingleLineInput(gitlabTokenVal)
        val cleanCodebergToken = sanitizeSingleLineInput(codebergTokenVal)
        githubToken.value = cleanGithubToken
        gitlabToken.value = cleanGitlabToken
        codebergToken.value = cleanCodebergToken
        preferIpv6.value = prefIpv6
        useLocalDns.value = localDnsVal
        useFakeDns.value = fakeDnsVal
        additionalHttpProxy.value = addHttpProxyVal
        vpnDns.value = cleanVpnDns
        vpnBypassLan.value = vpnBypassLanVal
        vpnInterfaceAddress.value = cleanVpnAddress
        vpnMtu.value = vpnMtuVal
        sniffingEnabled.value = sniffingVal
        routeOnly.value = routeOnlyVal
        allowInsecure.value = allowInsecureVal
        val targetSocks = if (localPortVal in 1024..65534 && localPortVal != socksPort.value) {
            localPortVal
        } else if (socksP in 1024..65534) {
            socksP
        } else if (localPortVal in 1024..65534) {
            localPortVal
        } else {
            10808
        }
        val effectiveSocks = targetSocks
        val effectiveHttp = if (httpP in 1024..65535 && httpP != effectiveSocks) {
            httpP
        } else {
            if (effectiveSocks < 65535) effectiveSocks + 1 else effectiveSocks - 1
        }
        localProxyPort.value = effectiveSocks
        socksPort.value = effectiveSocks
        httpPort.value = effectiveHttp

        localProxyAuthEnabled.value = localAuthEnabledVal
        val finalLocalLogin = if (localAuthEnabledVal && cleanLocalLogin.isBlank()) {
            generateProxyCredentials().first
        } else {
            cleanLocalLogin
        }
        val finalLocalPass = if (localAuthEnabledVal && cleanLocalPass.isBlank()) {
            generateProxyCredentials().second
        } else {
            cleanLocalPass
        }
        localProxyLogin.value = finalLocalLogin
        localProxyPassword.value = finalLocalPass
        remoteDns.value = cleanRemoteDns
        internalDns.value = cleanInternalDns
        dnsHosts.value = cleanDnsHosts
        muxEnabled.value = muxVal
        muxTcpConcurrency.value = muxTcpVal
        muxXudpConcurrency.value = muxXudpVal
        fragmentEnabled.value = fragmentVal
        fragmentLength.value = fragmentLenVal
        fragmentInterval.value = fragmentIntVal
        fragmentPackets.value = fragmentPackVal
        yandexTranslateUpdateEnabled.value = yandexUpdateVal
        domainSplitTunnelingEnabled.value = domainSplitVal
        domainWhitelistMode.value = domainWhitelistVal
        tunEnginePreference.value = tunEnginePrefVal
        appSplitTunnelingEnabled.value = appSplitEnabledVal
        appSplitTunnelingMode.value = appSplitModeVal
        vipCacheLimit.value = vipLimit
        autoCheckUpdates.value = autoCheckUpdatesVal
        val clampedConcurrency = verifyConcurrencyVal.coerceIn(1, 10)
        verifyConcurrency.value = clampedConcurrency

        settingsRepo.runBatch {
            settingsRepo.setString("subscription_url", subUrl)
            val persistXrayPath = if (DesktopBinaryResolver.isTemporaryMountPath(xrayPath)) "" else xrayPath
            val persistV2wPath = if (DesktopBinaryResolver.isTemporaryMountPath(v2wPath)) "" else v2wPath
            settingsRepo.setString("xray_path", persistXrayPath)
            settingsRepo.setString("v2w_scan_path", persistV2wPath)
            settingsRepo.setSocksPort(effectiveSocks)
            settingsRepo.setHttpPort(effectiveHttp)
            settingsRepo.setInt("pref_local_proxy_port", effectiveSocks)
            settingsRepo.setBoolean("auto_enable_system_proxy", autoSystemProxy)
            settingsRepo.setBoolean("allow_lan", lan)
            settingsRepo.setString("custom_direct_domains", directDomains)
            settingsRepo.setString("custom_proxy_domains", proxyDomains)
            settingsRepo.setString("subscription_user_agent", subUserAgent)
            settingsRepo.setInt("subscription_threads", subThreads)
            settingsRepo.setBoolean("subscription_auto_update", subAutoUpdate)
            settingsRepo.setInt("subscription_update_interval_minutes", subIntervalMins)
            settingsRepo.setBoolean("subscription_update_on_startup", subUpdateOnStart)
            settingsRepo.setBoolean("subscription_update_only_via_proxy", subOnlyViaProxy)
            settingsRepo.setBoolean("pref_custom_endpoint_enabled", customEndpoint)
            settingsRepo.setString("pref_custom_endpoint_url", customEndpointConfig)
            settingsRepo.setString("pref_custom_endpoint_sub_url", customEndpointSub)
            settingsRepo.setBoolean("pref_endpoint_e2e_check_enabled", endpointE2eCheck)
            settingsRepo.setBoolean("pref_bypass_russian_services", bypassRu)
            settingsRepo.setString("pref_conn_check_url", cleanCheckUrl)
            settingsRepo.setString("pref_tun_self_test_url", cleanTunSelfTestUrl)

            settingsRepo.setInt("pref_smart_batch_size", smartBatch)
            settingsRepo.setString("pref_smart_distribution", smartPreset)
            settingsRepo.setBoolean("pref_use_v2w_core", v2wCore)
            settingsRepo.setBoolean("pref_use_fallback_scanner", fallbackScanner)
            settingsRepo.setInt("pref_tcp_precheck_concurrency", clampedTcp)
            settingsRepo.setInt("pref_v2w_core_sockets", clampedV2w)
            settingsRepo.setBoolean("pref_v2w_full_verify_mode", v2wFullVerify)
            settingsRepo.setBoolean("pref_remove_insecure_profiles", removeInsecure)
            settingsRepo.setBoolean("pref_test_before_connect", testBeforeConnect)
            settingsRepo.setBoolean("pref_service_check_enabled", serviceCheck)
            settingsRepo.setBoolean("pref_speed_test_on_check", speedTestCheck)
            settingsRepo.setInt("pref_speed_test_bytes", speedTestBytes)
            settingsRepo.setInt("pref_speed_test_timeout_ms", speedTestTimeout)
            settingsRepo.setString("pref_min_speed_mbps", minSpeed.toString())
            settingsRepo.setBoolean("pref_auto_failover", autoFailoverEnabled)
            settingsRepo.setInt("pref_heartbeat_interval", heartbeatSec)
            settingsRepo.setBoolean("pref_smart_failover", smartFailoverEnabled)
            settingsRepo.setInt("pref_failover_degradation_kb", degradationKb)
            settingsRepo.setInt("pref_failover_stuck_sec", stuckSec)
            settingsRepo.setBoolean("pref_network_check_enabled", netCheckEnabled)
            settingsRepo.setString("pref_net_check_primary", primaryDomain)
            settingsRepo.setString("pref_net_check_fallback", fallbackDomain)
            settingsRepo.setBoolean("pref_receive_beta_updates", betaUpdates)
            settingsRepo.setString("pref_token_github", cleanGithubToken)
            settingsRepo.setString("pref_token_gitlab", cleanGitlabToken)
            settingsRepo.setString("pref_token_codeberg", cleanCodebergToken)
            settingsRepo.setBoolean("pref_auto_check_updates", autoCheckUpdatesVal)
            settingsRepo.setBoolean("pref_prefer_ipv6", prefIpv6)
            settingsRepo.setBoolean("pref_use_local_dns", localDnsVal)
            settingsRepo.setBoolean("pref_use_fakedns", fakeDnsVal)
            settingsRepo.setBoolean("pref_add_http_proxy", addHttpProxyVal)
            settingsRepo.setString("pref_vpn_dns", cleanVpnDns)
            settingsRepo.setBoolean("pref_vpn_bypass_lan", vpnBypassLanVal)
            settingsRepo.setString("pref_vpn_address", cleanVpnAddress)
            settingsRepo.setInt("pref_vpn_mtu", vpnMtuVal)
            settingsRepo.setBoolean("pref_sniffing_enabled", sniffingVal)
            settingsRepo.setBoolean("pref_route_only", routeOnlyVal)
            settingsRepo.setBoolean("pref_allow_insecure", allowInsecureVal)
            settingsRepo.setBoolean("pref_local_proxy_auth_enabled", localAuthEnabledVal)
            settingsRepo.setString("pref_local_proxy_login", finalLocalLogin)
            settingsRepo.setString("pref_local_proxy_pass", finalLocalPass)
            settingsRepo.setString("pref_remote_dns", cleanRemoteDns)
            settingsRepo.setString("pref_internal_dns", cleanInternalDns)
            settingsRepo.setString("pref_dns_hosts", cleanDnsHosts)
            settingsRepo.setBoolean("pref_mux_enabled", muxVal)
            settingsRepo.setInt("pref_mux_tcp", muxTcpVal)
            settingsRepo.setInt("pref_mux_xudp", muxXudpVal)
            settingsRepo.setBoolean("pref_fragment_enabled", fragmentVal)
            settingsRepo.setString("pref_fragment_length", fragmentLenVal)
            settingsRepo.setString("pref_fragment_interval", fragmentIntVal)
            settingsRepo.setString("pref_fragment_packets", fragmentPackVal)
            settingsRepo.setBoolean("pref_yandex_translate_update", yandexUpdateVal)
            settingsRepo.setBoolean("pref_domain_split_tunneling", domainSplitVal)
            settingsRepo.setBoolean("pref_domain_whitelist_mode", domainWhitelistVal)
            settingsRepo.setString("pref_tun_engine", tunEnginePrefVal.name)
            settingsRepo.setBoolean("pref_app_split_enabled", appSplitEnabledVal)
            settingsRepo.setString("pref_app_split_mode", appSplitModeVal.name)
            settingsRepo.setString("pref_app_split_direct_apps", jsonHelper.encodeToString(appSplitDirectApps.value))
            settingsRepo.setString("pref_app_split_proxy_apps", jsonHelper.encodeToString(appSplitProxyApps.value))
            settingsRepo.setInt("pref_vip_cache_limit", vipLimit)
            settingsRepo.setInt("pref_verify_concurrency", clampedConcurrency)
            val synced = networkPolicy.value.copy(
                subAutoUpdateEnabled = subAutoUpdate,
                subUpdateIntervalMinutes = subIntervalMins.coerceIn(15, 10080),
                subUpdateOnStartup = subUpdateOnStart,
                subRoutePolicy = when {
                    subOnlyViaProxy -> ServiceRoutePolicy.VPN_ONLY
                    networkPolicy.value.subRoutePolicy == ServiceRoutePolicy.VPN_ONLY -> ServiceRoutePolicy.AUTO
                    else -> networkPolicy.value.subRoutePolicy
                },
                appUpdateCheckEnabled = autoCheckUpdatesVal,
                heartbeatEnabled = autoFailoverEnabled,
                heartbeatIntervalSec = heartbeatSec.coerceIn(5, 3600),
                trafficStallEnabled = smartFailoverEnabled,
                startupNetworkCheckEnabled = netCheckEnabled
            ).normalized()
            val syncedWithPreset = synced.copy(preset = NetworkActivityPolicy.detectPreset(synced))
            networkPolicy.value = syncedWithPreset
            settingsRepo.setString("pref_network_activity_policy_json", syncedWithPreset.toJson())
        }

        restartPeriodicSubscriptionUpdates()
        restartPeriodicAppUpdateCheck()
        syncLoopbackProxyAuthenticator()
        settingsRevision.value++

        GeekModeLogger.log("Settings", "Настройки успешно сохранены.")
        if (isSystemProxyActive.value) {
            DesktopProxyManager.enableSystemProxy(effectiveSocks, effectiveHttp)
        }
        if (coreState.value == DesktopCoreState.RUNNING) {
            connectCurrent()
        }
    }

    /**
     * Сброс всех настроек, серверов, подписок и кэша к заводскому состоянию по одной кнопке.
     */
    fun resetAllSettingsAndData() {
        stopCore()
        DesktopProxyManager.disableSystemProxy()
        isSystemProxyActive.value = false

        serverRepo.clearAllServers()
        settingsRepo.clearAll()
        DesktopStorageManager.clearDiskStorage()

        // Сброс всех StateFlow-параметров к дефолтным значениям
        _scenario.value = AppScenario.AUTO
        showModeSettingsDialog.value = false
        _selectedGuid.value = null
        _pingMap.value = emptyMap()
        _removedSubIds.value = emptySet()
        isManualSelection.value = false
        locationFilterMode.value = LocationFilterMode.EXCLUDE
        locationFilterSet.value = ServerTagResolver.getDefaultFilterSet()

        subscriptionUrl.value = ""
        xrayBinaryPath.value = xrayRunner.findXrayExecutable(null)?.absolutePath.orEmpty()
        v2wScanPath.value = V2WCoreScanner.findV2WScanExecutable(null)?.absolutePath.orEmpty()
        socksPort.value = 10808
        httpPort.value = 10809
        localProxyPort.value = 10808
        autoEnableSystemProxy.value = true
        allowLan.value = false
        routingMode.value = "TUN"

        uiTheme.value = "CYAN"
        uiCompactCards.value = false
        minimizeToTray.value = true
        stopServiceOnExit.value = false
        settingsRepo.setBoolean("pref_stop_service_on_exit", false)
        subShowStalenessStatus.value = false
        subStaleMode.value = SubStaleMode.CALENDAR_HOUR
        subStaleTimeoutMinutes.value = 60
        subShowFailedStatus.value = true
        subShowElapsedTime.value = true
        visualTheme.value = AppVisualTheme.DEFAULT
        themeMode.value = "DARK"
        themePalette.value = "CYAN"
        pureBlackAmoled.value = false
        appLanguage.value = "RU"
        meshGradientEnabled.value = false
        meshGradientMode.value = "STATIC"

        subscriptionUserAgent.value = "v2rayNG/1.10.x"
        subscriptionUpdateOnlyViaProxy.value = false
        subscriptionThreads.value = 15
        subscriptionAutoUpdate.value = true
        subscriptionUpdateIntervalMinutes.value = 30
        subscriptionUpdateOnStartup.value = true
        yandexTranslateUpdateEnabled.value = false

        domainSplitTunnelingEnabled.value = true
        domainWhitelistMode.value = false
        tunEnginePreference.value = TunEnginePreference.AUTO
        appSplitTunnelingEnabled.value = false
        appSplitTunnelingMode.value = AppSplitMode.BYPASS
        appSplitDirectApps.value = emptyList()
        appSplitProxyApps.value = emptyList()
        bypassRussianServices.value = true
        customDirectDomains.value = ""
        customProxyDomains.value = ""

        useCustomEndpoint.value = false
        customEndpointUrl.value = ""
        customEndpointSubUrl.value = ""
        endpointE2eCheckEnabled.value = true

        personalServersEnabled.value = false
        personalSelectedGuid.value = ""
        personalIgnoreExitNode.value = true
        personalAutoConnectOnStartup.value = true
        personalFallbackPublic.value = true
        personalBlacklistRule.value = com.kiktor.v2whitelist.core.model.NetworkBindingRule.USE_PERSONAL_AUTO
        personalWhitelistRule.value = com.kiktor.v2whitelist.core.model.NetworkBindingRule.USE_PUBLIC_SUBS

        globalSni.value = ""
        cloudflareIp.value = ""
        customUserAgent.value = "Auto (Default)"
        vipCacheLimit.value = 5

        smartConnectBatchSize.value = 20
        verifyConcurrency.value = 4
        smartDistributionPreset.value = "EQUAL"
        useV2WCore.value = true
        useFallbackScanner.value = true
        tcpPrecheckConcurrency.value = 100
        v2wCoreSockets.value = 35
        v2wFullVerifyMode.value = true

        removeInsecureProfiles.value = true
        testProfileBeforeConnect.value = true
        serviceCheckEnabled.value = false
        servicesList.value = com.kiktor.v2whitelist.core.model.servicecheck.ServiceCheckItem.DEFAULT_SERVICES
        speedTestOnCheck.value = true
        speedTestDownloadBytes.value = 2000000
        speedTestTimeoutMs.value = 3000
        minSpeedThresholdMbps.value = 1.0

        autoFailover.value = true
        heartbeatIntervalSeconds.value = 30
        smartFailover.value = true
        failoverDegradationThresholdKb.value = 3
        failoverStuckDurationSeconds.value = 3
        multiTunnelEnabled.value = false
        multiTunnelCount.value = MultiTunnelConstants.MIN_TUNNEL_COUNT
        multiTunnelAutoReplenish.value = true

        networkCheckEnabled.value = true
        networkCheckPrimaryDomain.value = "google.com"
        networkCheckFallbackDomain.value = "ya.ru"
        autoCheckUpdates.value = true
        receiveBetaUpdates.value = false
        githubToken.value = ""
        gitlabToken.value = ""
        codebergToken.value = ""
        connectionCheckServiceUrl.value = "https://api.ip.sb/geoip"
        tunSelfTestUrl.value = ""
        settingsRepo.setString("pref_tun_self_test_url", "")

        preferIpv6.value = false
        useLocalDns.value = true
        useFakeDns.value = false
        additionalHttpProxy.value = false
        vpnDns.value = "1.1.1.1"
        vpnBypassLan.value = true
        vpnInterfaceAddress.value = "10.10.14.1"
        vpnMtu.value = 1500
        sniffingEnabled.value = true
        routeOnly.value = false
        allowInsecure.value = false
        localProxyAuthEnabled.value = false
        localProxyLogin.value = ""
        localProxyPassword.value = ""
        remoteDns.value = "1.1.1.1"
        internalDns.value = "77.88.8.8"
        dnsHosts.value = ""
        muxEnabled.value = false
        muxTcpConcurrency.value = 8
        muxXudpConcurrency.value = 8
        fragmentEnabled.value = false
        fragmentLength.value = "50-100"
        fragmentInterval.value = "10-20"
        fragmentPackets.value = "tlshello"
        geoAssetsSource.value = com.kiktor.v2whitelist.desktop.engine.DesktopGeoAssetsUpdater.DEFAULT_GEO_SOURCE
        settingsRepo.setString(
            "pref_geo_files_sources",
            com.kiktor.v2whitelist.desktop.engine.DesktopGeoAssetsUpdater.DEFAULT_GEO_SOURCE
        )

        settingsRevision.value++
        networkPolicy.value = NetworkActivityPolicy.forPreset(NetworkActivityPreset.STANDARD)
        settingsRepo.setString("pref_network_activity_policy_json", networkPolicy.value.toJson())
        restartPeriodicSubscriptionUpdates()
        restartPeriodicAppUpdateCheck()

        // Восстановление подписок по умолчанию
        _subscriptions.value = DefaultSubscriptions.PREPOPULATED_SUBS
        saveSubscriptionsToStorage(_subscriptions.value)

        clipboardNotice.value = "Все настройки, серверы и кэш успешно сброшены к начальным значениям."
        GeekModeLogger.log("AppState", "Полный сброс всех настроек, подписок и серверов выполнен.")
    }

    fun dismissUpdateBanner() {
        availableAppUpdate.value = null
    }

    fun dismissConflictWarning() {
        conflictDismissedSignature = conflictWarning.value?.items?.joinToString("|")
        conflictWarning.value = null
    }

    fun checkNetworkConflictsAsync() {
        scope.launch(Dispatchers.IO) {
            val detected = com.kiktor.v2whitelist.desktop.engine.DesktopConflictDetector.detectConflicts()
            if (detected == null) {
                conflictWarning.value = null
                return@launch
            }
            val sig = detected.items.joinToString("|")
            if (sig != conflictDismissedSignature) {
                conflictWarning.value = detected
            }
            GeekModeLogger.log("CONFLICT", "${detected.title}. ${detected.details}")
        }
    }

    fun setGeoAutoUpdateIntervalDays(days: Int) {
        val normalized = days.coerceIn(0, 30)
        geoAutoUpdateIntervalDays.value = normalized
        settingsRepo.setInt("pref_geo_auto_update_days", normalized)
        if (normalized > 0) {
            checkGeoAssetsAutoUpdateIfDue()
        }
    }

    fun setGeoAssetsSource(source: String) {
        val normalized = com.kiktor.v2whitelist.desktop.engine.DesktopGeoAssetsUpdater.normalizeSource(source)
        geoAssetsSource.value = normalized
        settingsRepo.setString("pref_geo_files_sources", normalized)
    }

    fun updateGeoAssetsNow(manual: Boolean = true) {
        if (isUpdatingGeoAssets.value) return
        isUpdatingGeoAssets.value = true
        if (manual) {
            geoUpdateMessage.value = "Загрузка geoip.dat и geosite.dat…"
        }
        scope.launch(Dispatchers.IO) {
            val proxyPort = if (coreState.value == DesktopCoreState.RUNNING && httpPort.value > 0) httpPort.value else null
            val creds = if (coreState.value == DesktopCoreState.RUNNING) activeProxyCredentials() else null
            val res = com.kiktor.v2whitelist.desktop.engine.DesktopGeoAssetsUpdater.updateNow(
                httpProxyPort = proxyPort,
                proxyUser = creds?.first,
                proxyPass = creds?.second,
                source = geoAssetsSource.value,
                gitTokens = currentGitTokens(),
                routePolicy = networkPolicy.value.geoRoutePolicy
            )
            res.updatedAtMs?.let { ts ->
                geoAssetsLastUpdatedMs.value = ts
                settingsRepo.setString("pref_geo_assets_last_update_ms", ts.toString())
            }
            if (manual || res.success) {
                geoUpdateMessage.value = res.message
            }
            isUpdatingGeoAssets.value = false
        }
    }

    fun checkGeoAssetsAutoUpdateIfDue() {
        val days = geoAutoUpdateIntervalDays.value
        val lastMs = geoAssetsLastUpdatedMs.value
        if (com.kiktor.v2whitelist.desktop.engine.DesktopGeoAssetsUpdater.isUpdateDue(days, lastMs)) {
            updateGeoAssetsNow(manual = false)
        }
    }

    fun openWebUrl(url: String) {
        try {
            if (java.awt.Desktop.isDesktopSupported() && java.awt.Desktop.getDesktop().isSupported(java.awt.Desktop.Action.BROWSE)) {
                java.awt.Desktop.getDesktop().browse(java.net.URI(url))
            } else {
                ProcessBuilder("xdg-open", url).start()
            }
        } catch (_: Exception) {
            try {
                ProcessBuilder("xdg-open", url).start()
            } catch (_: Exception) {}
        }
    }

    fun getDesktopTargetPlatform(): TargetPlatform.Desktop {
        val osProp = System.getProperty("os.name")?.lowercase().orEmpty()
        val archProp = System.getProperty("os.arch")?.lowercase().orEmpty()
        val os = when {
            osProp.contains("win") -> "windows"
            osProp.contains("mac") -> "mac"
            else -> "linux"
        }
        val arch = when {
            archProp.contains("aarch64") || archProp.contains("arm64") -> "arm64"
            archProp.contains("64") -> "x64"
            else -> "x86"
        }
        return TargetPlatform.Desktop(os = os, arch = arch)
    }

    private var periodicAppUpdateJob: Job? = null
    private var lastSuccessfulAppUpdateCheckMs: Long = 0L
    private var lastNotifiedUpdateVersion: String? = null

    fun restartPeriodicAppUpdateCheck() {
        periodicAppUpdateJob?.cancel()
        val pol = networkPolicy.value
        if (!pol.appUpdateCheckEnabled) return
        periodicAppUpdateJob = scope.launch(Dispatchers.Default) {
            if (pol.appUpdateCheckOnStartup) {
                delay(3000L)
                if (networkPolicy.value.appUpdateCheckEnabled) {
                    checkAppUpdate(manual = false)
                }
            }
            val hours = pol.appUpdateCheckIntervalHours
            if (hours <= 0) return@launch
            while (isActive) {
                val intervalMs = networkPolicy.value.appUpdateCheckIntervalHours.coerceAtLeast(1).toLong() * 3_600_000L
                delay(intervalMs)
                if (!networkPolicy.value.appUpdateCheckEnabled || networkPolicy.value.appUpdateCheckIntervalHours <= 0) break
                checkAppUpdate(manual = false)
            }
        }
    }

    private fun showDesktopUpdateNotification(version: String) {
        val title = "Доступно обновление ПроБел v$version"
        val message = "Откройте ПроБел, чтобы скачать и установить новую версию."
        scope.launch(Dispatchers.IO) {
            runCatching {
                when {
                    DesktopTunManager.isWindows -> {
                        val psScript = """
                            Add-Type -AssemblyName System.Windows.Forms
                            ${'$'}n = New-Object System.Windows.Forms.NotifyIcon
                            ${'$'}n.Icon = [System.Drawing.SystemIcons]::Information
                            ${'$'}n.Visible = ${'$'}true
                            ${'$'}n.ShowBalloonTip(5000, '${title.replace("'", "''")}', '${message.replace("'", "''")}', [System.Windows.Forms.ToolTipIcon]::Info)
                            Start-Sleep -Milliseconds 5500
                            ${'$'}n.Dispose()
                        """.trimIndent()
                        ProcessBuilder("powershell", "-NoProfile", "-WindowStyle", "Hidden", "-Command", psScript)
                            .redirectErrorStream(true)
                            .start()
                    }
                    else -> {
                        ProcessBuilder("notify-send", title, message).start()
                    }
                }
            }
        }
    }

    fun checkAppUpdate(manual: Boolean = false) {
        if (isCheckingAppUpdate.value) return
        scope.launch(Dispatchers.IO) {
            isCheckingAppUpdate.value = true
            appUpdateCheckMessage.value = null
            try {
                GeekModeLogger.log("UpdateChecker", "Проверка обновлений ПроБел (manual=$manual, beta=${receiveBetaUpdates.value})...")
                val platform = getDesktopTargetPlatform()
                var result: CheckUpdateResult? = null

                val gitProvider = gitAuthHeadersProvider()
                val routePolicy = networkPolicy.value.appUpdateRoutePolicy
                val isRunning = coreState.value == DesktopCoreState.RUNNING
                if (routePolicy == ServiceRoutePolicy.VPN_ONLY && !isRunning) {
                    ServiceNetworkAuditLog.record(
                        ServiceNetworkModule.APP_UPDATE,
                        GITHUB_REPO_API,
                        NetworkAuditRoute.BLOCKED,
                        NetworkAuditStatus.BLOCKED_BY_POLICY,
                        "VPN_ONLY without active VPN"
                    )
                    if (manual) {
                        appUpdateCheckMessage.value = "Заблокировано Контролем сети: требуется активный VPN"
                    }
                    return@launch
                }

                // Если ядро запущено и не DIRECT_ONLY — пробуем через локальный прокси,
                // при ошибке (и если разрешён DIRECT в AUTO) выполняем прямой запрос
                if (routePolicy != ServiceRoutePolicy.DIRECT_ONLY && isRunning) {
                    val creds = activeProxyCredentials()
                    if (creds != null && socksPort.value in 1..65535) {
                        val proxyRes = UpdateChecker.checkForUpdate(
                            apiUrl = GITHUB_REPO_API,
                            currentVersion = APP_VERSION,
                            targetPlatform = platform,
                            includePreRelease = receiveBetaUpdates.value,
                            customFetcher = { targetUrl ->
                                com.kiktor.v2whitelist.desktop.engine.DesktopProxyHttpClient.getText(
                                    url = targetUrl,
                                    socksPort = socksPort.value,
                                    proxyUser = creds.first,
                                    proxyPass = creds.second,
                                    timeoutMs = 10000L,
                                    headers = mapOf("User-Agent" to "v2whitelist-updater"),
                                    extraHeadersProvider = gitProvider
                                ).getOrNull()
                            }
                        )
                        ServiceNetworkAuditLog.record(
                            ServiceNetworkModule.APP_UPDATE,
                            GITHUB_REPO_API,
                            NetworkAuditRoute.VPN,
                            if (proxyRes.error == null) NetworkAuditStatus.OK else NetworkAuditStatus.ERROR,
                            "SOCKS5"
                        )
                        if (proxyRes.hasUpdate || proxyRes.error == null) {
                            result = proxyRes
                        }
                    } else {
                        val proxyPort = httpPort.value
                        if (proxyPort in 1..65535) {
                            val proxyClient = SubscriptionFetcher.createHttpClient(
                                httpProxyPort = proxyPort,
                                timeoutMs = 10000L
                            )
                            try {
                                val proxyRes = UpdateChecker.checkForUpdate(
                                    apiUrl = GITHUB_REPO_API,
                                    currentVersion = APP_VERSION,
                                    targetPlatform = platform,
                                    includePreRelease = receiveBetaUpdates.value,
                                    client = proxyClient,
                                    extraHeadersProvider = gitProvider
                                )
                                ServiceNetworkAuditLog.record(
                                    ServiceNetworkModule.APP_UPDATE,
                                    GITHUB_REPO_API,
                                    NetworkAuditRoute.VPN,
                                    if (proxyRes.error == null) NetworkAuditStatus.OK else NetworkAuditStatus.ERROR,
                                    "HTTP proxy"
                                )
                                if (proxyRes.hasUpdate || proxyRes.error == null) {
                                    result = proxyRes
                                }
                            } finally {
                                proxyClient.close()
                            }
                        }
                    }
                }

                if (result == null && routePolicy != ServiceRoutePolicy.VPN_ONLY) {
                    result = UpdateChecker.checkForUpdate(
                        apiUrl = GITHUB_REPO_API,
                        currentVersion = APP_VERSION,
                        targetPlatform = platform,
                        includePreRelease = receiveBetaUpdates.value,
                        extraHeadersProvider = gitProvider
                    )
                    ServiceNetworkAuditLog.record(
                        ServiceNetworkModule.APP_UPDATE,
                        GITHUB_REPO_API,
                        NetworkAuditRoute.DIRECT,
                        if (result.error == null) NetworkAuditStatus.OK else NetworkAuditStatus.ERROR,
                        "DIRECT"
                    )
                } else if (result == null) {
                    result = CheckUpdateResult(hasUpdate = false, error = "Нет ответа через VPN (VPN_ONLY)")
                }

                if (result.error == null) {
                    lastSuccessfulAppUpdateCheckMs = System.currentTimeMillis()
                }

                if (result.hasUpdate) {
                    GeekModeLogger.log("UpdateChecker", "Найдено обновление: v${result.latestVersion}")
                    availableAppUpdate.value = result
                    showAppUpdateDialog.value = true
                    if (!manual && !result.latestVersion.isNullOrBlank() && lastNotifiedUpdateVersion != result.latestVersion) {
                        lastNotifiedUpdateVersion = result.latestVersion
                        showDesktopUpdateNotification(result.latestVersion!!)
                    }
                } else {
                    if (manual) {
                        if (result.error != null) {
                            appUpdateCheckMessage.value = "Ошибка проверки: ${result.error}"
                            GeekModeLogger.log("UpdateChecker", "Ошибка проверки: ${result.error}")
                        } else {
                            appUpdateCheckMessage.value = "У вас установлена последняя версия (v$APP_VERSION)"
                            GeekModeLogger.log("UpdateChecker", "Установлена актуальная версия (v$APP_VERSION).")
                        }
                    }
                }
            } catch (e: Exception) {
                GeekModeLogger.log("UpdateChecker", "Сбой проверки обновлений: ${e.message}")
                if (manual) {
                    appUpdateCheckMessage.value = "Ошибка: ${e.message}"
                }
            } finally {
                isCheckingAppUpdate.value = false
            }
        }
    }

    fun exportBackupJson(): String {
        val settingsSnap = if (settingsRepo is DesktopFileSettingsRepository) {
            settingsRepo.exportSnapshot()
        } else {
            SettingsStorage(
                appScenario = _scenario.value.name,
                smartFailover = settingsRepo.isSmartFailoverEnabled(),
                socksPort = socksPort.value,
                httpPort = httpPort.value,
                stringMap = mapOf(
                    "custom_direct_domains" to customDirectDomains.value,
                    "custom_proxy_domains" to customProxyDomains.value,
                    "pref_tun_self_test_url" to tunSelfTestUrl.value,
                    "pref_conn_check_url" to connectionCheckServiceUrl.value,
                    "pref_routing_mode" to routingMode.value
                ),
                boolMap = mapOf(
                    "pref_domain_split_tunneling" to domainSplitTunnelingEnabled.value,
                    "pref_domain_whitelist_mode" to domainWhitelistMode.value,
                    "pref_bypass_russian_services" to bypassRussianServices.value,
                    "pref_vpn_bypass_lan" to vpnBypassLan.value,
                    "minimize_to_tray" to minimizeToTray.value,
                    "pref_stop_service_on_exit" to stopServiceOnExit.value
                )
            )
        }
        val serversSnap = if (serverRepo is DesktopFileServerRepository) {
            serverRepo.exportSnapshot()
        } else {
            ServersStorage(
                servers = serverRepo.serversFlow.value.map { ServerRecord(it.first, it.second) },
                selectedGuid = serverRepo.getSelectedServerGuid(),
                vipGuids = serverRepo.getVipServerGuids().toList()
            )
        }
        val sanitizedSettings = settingsSnap.copy(
            stringMap = BackupSecurityPolicy.sanitizeDesktopStringSettings(settingsSnap.stringMap)
        )
        val payload = DesktopBackupPayload(
            version = 1,
            exportedAtMs = System.currentTimeMillis(),
            settings = sanitizedSettings,
            servers = serversSnap
        )
        val prettyJson = Json { prettyPrint = true; ignoreUnknownKeys = true; encodeDefaults = true }
        return prettyJson.encodeToString(payload)
    }

    fun exportBackupToFile(file: java.io.File): Result<Unit> = runCatching {
        file.parentFile?.let { if (!it.exists()) it.mkdirs() }
        file.writeText(exportBackupJson(), Charsets.UTF_8)
        GeekModeLogger.log("Backup", "Резервная копия сохранена: ${file.absolutePath}")
        clipboardNotice.value = "Бэкап сохранён: ${file.name}"
    }.onFailure { err ->
        GeekModeLogger.log("Backup", "Ошибка экспорта бэкапа: ${err.message}")
    }

    fun inspectBackupSecurityChanges(rawJson: String): BackupSecurityPolicy.BackupSecurityDiff? {
        if (rawJson.length > BackupSecurityPolicy.MAX_BACKUP_BYTES || !BackupSecurityPolicy.checkJsonDepth(rawJson)) {
            return null
        }
        val payload = runCatching { jsonHelper.decodeFromString<DesktopBackupPayload>(rawJson) }.getOrNull() ?: return null
        val currentSnap = if (settingsRepo is DesktopFileSettingsRepository) settingsRepo.exportSnapshot() else SettingsStorage()
        return BackupSecurityPolicy.detectDesktopSecurityChanges(
            currentStrings = currentSnap.stringMap,
            currentBools = currentSnap.boolMap,
            incomingStrings = payload.settings.stringMap,
            incomingBools = payload.settings.boolMap
        )
    }

    fun importBackupJson(rawJson: String): Result<Int> = runCatching {
        require(rawJson.length <= BackupSecurityPolicy.MAX_BACKUP_BYTES) {
            "Файл резервной копии превышает допустимый размер"
        }
        require(BackupSecurityPolicy.checkJsonDepth(rawJson)) {
            "Некорректная или слишком глубокая структура JSON"
        }
        val decoded = jsonHelper.decodeFromString<DesktopBackupPayload>(rawJson)
        require(decoded.servers.servers.size <= BackupSecurityPolicy.MAX_SERVERS) {
            "Превышено максимальное число серверов в резервной копии"
        }

        val currentSnap = if (settingsRepo is DesktopFileSettingsRepository) settingsRepo.exportSnapshot() else SettingsStorage()
        val preservedLocalPaths = currentSnap.stringMap.filterKeys { key ->
            key.trim().lowercase() in BackupSecurityPolicy.FORBIDDEN_DESKTOP_SETTING_KEYS
        }
        val sanitizedStringMap = BackupSecurityPolicy.sanitizeDesktopStringSettings(decoded.settings.stringMap) + preservedLocalPaths
        val sanitizedSettings = decoded.settings.copy(
            socksPort = BackupSecurityPolicy.validatePort(decoded.settings.socksPort, 10808),
            httpPort = BackupSecurityPolicy.validatePort(decoded.settings.httpPort, 10809),
            stringMap = sanitizedStringMap
        )
        val securityDiff = BackupSecurityPolicy.detectDesktopSecurityChanges(
            currentStrings = currentSnap.stringMap,
            currentBools = currentSnap.boolMap,
            incomingStrings = sanitizedSettings.stringMap,
            incomingBools = sanitizedSettings.boolMap
        )
        if (securityDiff.hasChanges) {
            GeekModeLogger.log("Backup", "Бэкап изменил параметры безопасности: ${securityDiff.warnings.joinToString("; ")}")
        }
        val payload = decoded.copy(settings = sanitizedSettings)
        if (settingsRepo is DesktopFileSettingsRepository) {
            settingsRepo.importSnapshot(payload.settings)
        } else {
            settingsRepo.runBatch {
                settingsRepo.setAppScenario(
                    try { AppScenario.valueOf(payload.settings.appScenario) } catch (_: Exception) { AppScenario.AUTO }
                )
                settingsRepo.setSmartFailoverEnabled(payload.settings.smartFailover)
                settingsRepo.setSocksPort(payload.settings.socksPort)
                settingsRepo.setHttpPort(payload.settings.httpPort)
                payload.settings.stringMap.forEach { (k, v) -> settingsRepo.setString(k, v) }
                payload.settings.boolMap.forEach { (k, v) -> settingsRepo.setBoolean(k, v) }
                payload.settings.intMap.forEach { (k, v) -> settingsRepo.setInt(k, v) }
            }
        }
        if (serverRepo is DesktopFileServerRepository) {
            serverRepo.importSnapshot(payload.servers)
        } else {
            val oldGuids = serverRepo.getAllServerGuids()
            val newRecords = payload.servers.servers.map { it.guid to it.profile }
            serverRepo.replaceSubscriptionServers(oldGuids, newRecords)
            serverRepo.setSelectedServerGuid(payload.servers.selectedGuid)
            for (vip in payload.servers.vipGuids) {
                serverRepo.addVipServer(vip)
            }
        }
        reloadStateFromRepositories()
        GeekModeLogger.log("Backup", "Резервная копия восстановлена (серверов: ${payload.servers.servers.size})")
        clipboardNotice.value = "Бэкап восстановлен (серверов: ${payload.servers.servers.size})"
        payload.servers.servers.size
    }.onFailure { err ->
        GeekModeLogger.log("Backup", "Ошибка импорта бэкапа: ${err.message}")
    }

    fun importBackupFromFile(file: java.io.File): Result<Int> {
        return runCatching {
            require(file.exists() && file.isFile) { "Файл резервной копии не найден" }
            require(file.length() <= BackupSecurityPolicy.MAX_BACKUP_BYTES) {
                "Файл резервной копии превышает ${BackupSecurityPolicy.MAX_BACKUP_BYTES / (1024 * 1024)} МБ"
            }
            file.readText(Charsets.UTF_8)
        }.fold(
            onSuccess = { importBackupJson(it) },
            onFailure = { Result.failure(it) }
        )
    }

    private fun reloadStateFromRepositories() {
        _scenario.value = settingsRepo.getAppScenario()
        _selectedGuid.value = serverRepo.getSelectedServerGuid()
        socksPort.value = settingsRepo.getSocksPort()
        httpPort.value = settingsRepo.getHttpPort()
        localProxyPort.value = settingsRepo.getInt("pref_local_proxy_port", socksPort.value)
        subscriptionUrl.value = settingsRepo.getString("subscription_url")
        xrayBinaryPath.value = settingsRepo.getString("xray_path")
        v2wScanPath.value = settingsRepo.getString("v2w_scan_path")
        autoEnableSystemProxy.value = settingsRepo.getBoolean("auto_enable_system_proxy", true)
        allowLan.value = settingsRepo.getBoolean("allow_lan", false)
        routingMode.value = settingsRepo.getString("pref_routing_mode", "TUN").let { if (it == "TUN" || it == "PROXY") it else "TUN" }
        uiTheme.value = settingsRepo.getString("ui_theme", "CYAN")
        uiCompactCards.value = settingsRepo.getBoolean("ui_compact_cards", false)
        minimizeToTray.value = settingsRepo.getBoolean("minimize_to_tray", true)
        stopServiceOnExit.value = settingsRepo.getBoolean("pref_stop_service_on_exit", false)
        windowsServiceDisabledByUser.value = settingsRepo.getBoolean("pref_windows_service_disabled", false)
        subShowStalenessStatus.value = settingsRepo.getBoolean("pref_sub_show_staleness", false)
        subStaleMode.value = SubStaleMode.fromString(settingsRepo.getString("pref_sub_stale_mode", SubStaleMode.CALENDAR_HOUR.name))
        subStaleTimeoutMinutes.value = settingsRepo.getInt("pref_sub_stale_timeout_min", 60)
            .coerceIn(SubscriptionStatusEvaluator.MIN_TIMEOUT_MINUTES, SubscriptionStatusEvaluator.MAX_TIMEOUT_MINUTES)
        subShowFailedStatus.value = settingsRepo.getBoolean("pref_sub_show_failed", true)
        subShowElapsedTime.value = settingsRepo.getBoolean("pref_sub_show_elapsed", true)
        visualTheme.value = AppVisualTheme.fromId(settingsRepo.getString("pref_visual_theme", AppVisualTheme.DEFAULT.id))
        themeMode.value = settingsRepo.getString("pref_theme_mode", "DARK")
        themePalette.value = settingsRepo.getString("pref_theme_palette", "CYAN")
        pureBlackAmoled.value = settingsRepo.getBoolean("pref_pure_black_amoled", false)
        appLanguage.value = settingsRepo.getString("pref_app_language", "RU")
        meshGradientEnabled.value = settingsRepo.getBoolean("pref_mesh_gradient_enabled", false)
        meshGradientMode.value = settingsRepo.getString("pref_mesh_gradient_mode", "STATIC")

        locationFilterMode.value = LocationFilterMode.fromString(settingsRepo.getString("pref_location_filter_mode", "EXCLUDE"))
        locationFilterSet.value = try {
            val s = settingsRepo.getString("pref_location_filter_set", "")
            if (s.isNotBlank()) jsonHelper.decodeFromString<Set<String>>(s) else ServerTagResolver.getDefaultFilterSet()
        } catch (_: Exception) { ServerTagResolver.getDefaultFilterSet() }

        subscriptionUserAgent.value = settingsRepo.getString("subscription_user_agent", "v2rayNG/1.10.x")
        subscriptionUpdateOnlyViaProxy.value = settingsRepo.getBoolean("subscription_update_only_via_proxy", false)
        subscriptionThreads.value = settingsRepo.getInt("subscription_threads", 15).coerceIn(1, 20)
        subscriptionAutoUpdate.value = settingsRepo.getBoolean("subscription_auto_update", true)
        subscriptionUpdateIntervalMinutes.value = settingsRepo.getInt("subscription_update_interval_minutes", 30).coerceAtLeast(15)
        subscriptionUpdateOnStartup.value = settingsRepo.getBoolean("subscription_update_on_startup", true)
        yandexTranslateUpdateEnabled.value = settingsRepo.getBoolean("pref_yandex_translate_update", false)

        domainSplitTunnelingEnabled.value = settingsRepo.getBoolean("pref_domain_split_tunneling", true)
        domainWhitelistMode.value = settingsRepo.getBoolean("pref_domain_whitelist_mode", false)
        bypassRussianServices.value = settingsRepo.getBoolean("pref_bypass_russian_services", true)
        customDirectDomains.value = settingsRepo.getString("custom_direct_domains", "")
        customProxyDomains.value = settingsRepo.getString("custom_proxy_domains", "")

        tunEnginePreference.value = TunEnginePreference.fromString(settingsRepo.getString("pref_tun_engine", TunEnginePreference.AUTO.name))
        appSplitTunnelingEnabled.value = settingsRepo.getBoolean("pref_app_split_enabled", false)
        appSplitTunnelingMode.value = AppSplitMode.fromString(settingsRepo.getString("pref_app_split_mode", AppSplitMode.BYPASS.name))
        appSplitDirectApps.value = parseAppSplitList(settingsRepo.getString("pref_app_split_direct_apps", ""))
        appSplitProxyApps.value = parseAppSplitList(settingsRepo.getString("pref_app_split_proxy_apps", ""))

        useCustomEndpoint.value = settingsRepo.getBoolean("pref_custom_endpoint_enabled", false)
        customEndpointUrl.value = settingsRepo.getString("pref_custom_endpoint_url", "")
        customEndpointSubUrl.value = settingsRepo.getString("pref_custom_endpoint_sub_url", "")
        endpointE2eCheckEnabled.value = settingsRepo.getBoolean("pref_endpoint_e2e_check_enabled", true)

        personalServersEnabled.value = settingsRepo.getBoolean("pref_personal_servers_enabled", false)
        personalSelectedGuid.value = settingsRepo.getString("pref_personal_selected_guid", "")
        personalIgnoreExitNode.value = settingsRepo.getBoolean("pref_personal_ignore_exit_node", true)
        personalAutoConnectOnStartup.value = settingsRepo.getBoolean("pref_personal_auto_connect", true)
        personalFallbackPublic.value = settingsRepo.getBoolean("pref_personal_fallback_public", true)

        globalSni.value = settingsRepo.getString("pref_global_sni", "")
        cloudflareIp.value = settingsRepo.getString("pref_cloudflare_ip", "")
        customUserAgent.value = settingsRepo.getString("pref_custom_user_agent", "Auto (Default)")
        vipCacheLimit.value = settingsRepo.getInt("pref_vip_cache_limit", 5).coerceIn(1, 100)

        smartConnectBatchSize.value = settingsRepo.getInt("pref_smart_batch_size", 20)
        verifyConcurrency.value = settingsRepo.getInt("pref_verify_concurrency", 4).coerceIn(1, 10)
        smartDistributionPreset.value = settingsRepo.getString("pref_smart_distribution", "EQUAL")
        useV2WCore.value = settingsRepo.getBoolean("pref_use_v2w_core", true)
        useFallbackScanner.value = settingsRepo.getBoolean("pref_use_fallback_scanner", true)
        tcpPrecheckConcurrency.value = settingsRepo.getInt("pref_tcp_precheck_concurrency", 100).coerceIn(1, 200)
        v2wCoreSockets.value = settingsRepo.getInt("pref_v2w_core_sockets", 35).coerceIn(1, 100)
        v2wFullVerifyMode.value = settingsRepo.getBoolean("pref_v2w_full_verify_mode", true)

        removeInsecureProfiles.value = settingsRepo.getBoolean("pref_remove_insecure_profiles", true)
        testProfileBeforeConnect.value = settingsRepo.getBoolean("pref_test_before_connect", true)
        serviceCheckEnabled.value = settingsRepo.getBoolean("pref_service_check_enabled", false)
        servicesList.value = com.kiktor.v2whitelist.core.model.servicecheck.ServiceCheckItem.parseList(
            settingsRepo.getString("pref_service_check_items", "")
        )
        speedTestOnCheck.value = settingsRepo.getBoolean("pref_speed_test_on_check", true)
        speedTestDownloadBytes.value = settingsRepo.getInt("pref_speed_test_bytes", 2000000).let { if (it < 10000) 2000000 else it }
        speedTestTimeoutMs.value = settingsRepo.getInt("pref_speed_test_timeout_ms", 3000).let { if (it < 500) 3000 else it }
        minSpeedThresholdMbps.value = (settingsRepo.getString("pref_min_speed_mbps", "1.0").toDoubleOrNull() ?: 1.0).let { if (it < 0.0) 1.0 else it }

        autoFailover.value = settingsRepo.getBoolean("pref_auto_failover", true)
        heartbeatIntervalSeconds.value = settingsRepo.getInt("pref_heartbeat_interval", 30)
        smartFailover.value = settingsRepo.getBoolean("pref_smart_failover", true)
        failoverDegradationThresholdKb.value = settingsRepo.getInt("pref_failover_degradation_kb", 3)
        failoverStuckDurationSeconds.value = settingsRepo.getInt("pref_failover_stuck_sec", 3)
        multiTunnelEnabled.value = settingsRepo.getBoolean(MultiTunnelConstants.PREF_ENABLED, false)
        multiTunnelCount.value = settingsRepo.getInt(
            MultiTunnelConstants.PREF_TUNNEL_COUNT,
            MultiTunnelConstants.MIN_TUNNEL_COUNT
        ).coerceIn(MultiTunnelConstants.MIN_TUNNEL_COUNT, MultiTunnelConstants.MAX_TUNNEL_COUNT)
        multiTunnelAutoReplenish.value = settingsRepo.getBoolean(MultiTunnelConstants.PREF_AUTO_REPLENISH, true)

        networkCheckEnabled.value = settingsRepo.getBoolean("pref_network_check_enabled", true)
        networkCheckPrimaryDomain.value = settingsRepo.getString("pref_net_check_primary", "google.com")
        networkCheckFallbackDomain.value = settingsRepo.getString("pref_net_check_fallback", "ya.ru")
        autoCheckUpdates.value = settingsRepo.getBoolean("pref_auto_check_updates", true)
        receiveBetaUpdates.value = settingsRepo.getBoolean("pref_receive_beta_updates", false)
        githubToken.value = settingsRepo.getString("pref_token_github", "")
        gitlabToken.value = settingsRepo.getString("pref_token_gitlab", "")
        codebergToken.value = settingsRepo.getString("pref_token_codeberg", "")
        deviceHwid.value = loadOrCreateDeviceHwid()
        connectionCheckServiceUrl.value = settingsRepo.getString("pref_conn_check_url", "https://api.ip.sb/geoip")
        tunSelfTestUrl.value = settingsRepo.getString("pref_tun_self_test_url", "")

        preferIpv6.value = settingsRepo.getBoolean("pref_prefer_ipv6", false)
        useLocalDns.value = settingsRepo.getBoolean("pref_use_local_dns", true)
        useFakeDns.value = settingsRepo.getBoolean("pref_use_fakedns", false)
        additionalHttpProxy.value = settingsRepo.getBoolean("pref_add_http_proxy", false)
        vpnDns.value = settingsRepo.getString("pref_vpn_dns", "1.1.1.1")
        vpnBypassLan.value = settingsRepo.getBoolean("pref_vpn_bypass_lan", true)
        vpnInterfaceAddress.value = settingsRepo.getString("pref_vpn_address", "10.10.14.1")
        vpnMtu.value = settingsRepo.getInt("pref_vpn_mtu", 1500)
        sniffingEnabled.value = settingsRepo.getBoolean("pref_sniffing_enabled", true)
        routeOnly.value = settingsRepo.getBoolean("pref_route_only", false)
        allowInsecure.value = settingsRepo.getBoolean("pref_allow_insecure", false)
        localProxyAuthEnabled.value = settingsRepo.getBoolean("pref_local_proxy_auth_enabled", false)
        localProxyLogin.value = settingsRepo.getString("pref_local_proxy_login", "")
        localProxyPassword.value = settingsRepo.getString("pref_local_proxy_pass", "")
        remoteDns.value = settingsRepo.getString("pref_remote_dns", "1.1.1.1")
        internalDns.value = settingsRepo.getString("pref_internal_dns", "77.88.8.8")
        dnsHosts.value = settingsRepo.getString("pref_dns_hosts", "")
        muxEnabled.value = settingsRepo.getBoolean("pref_mux_enabled", false)
        muxTcpConcurrency.value = settingsRepo.getInt("pref_mux_tcp", 8)
        muxXudpConcurrency.value = settingsRepo.getInt("pref_mux_xudp", 8)
        fragmentEnabled.value = settingsRepo.getBoolean("pref_fragment_enabled", false)
        fragmentLength.value = settingsRepo.getString("pref_fragment_length", "50-100")
        fragmentInterval.value = settingsRepo.getString("pref_fragment_interval", "10-20")
        fragmentPackets.value = settingsRepo.getString("pref_fragment_packets", "tlshello")
        geoAutoUpdateIntervalDays.value = settingsRepo.getInt("pref_geo_auto_update_days", 7).coerceIn(0, 30)
        geoAssetsSource.value = com.kiktor.v2whitelist.desktop.engine.DesktopGeoAssetsUpdater.normalizeSource(
            settingsRepo.getString(
                "pref_geo_files_sources",
                com.kiktor.v2whitelist.desktop.engine.DesktopGeoAssetsUpdater.DEFAULT_GEO_SOURCE
            )
        )
        geoAssetsLastUpdatedMs.value = com.kiktor.v2whitelist.desktop.engine.DesktopGeoAssetsUpdater.getEffectiveLastUpdatedMillis(
            settingsRepo.getString("pref_geo_assets_last_update_ms", "").toLongOrNull() ?: 0L
        )

        loadSubscriptions()
        networkPolicy.value = loadOrMigrateNetworkPolicy()
        syncLoopbackProxyAuthenticator()
        settingsRevision.value++
        restartPeriodicSubscriptionUpdates()
        restartPeriodicAppUpdateCheck()
    }

    companion object {
        val APP_VERSION: String get() = com.kiktor.v2whitelist.desktop.DesktopBuildConfig.VERSION_NAME
        const val GITHUB_REPO_API = "https://api.github.com/repos/NullCoreDeveloper/v2whitelist/releases"
        const val GITHUB_RELEASES_WEB = "https://github.com/NullCoreDeveloper/v2whitelist/releases"

        internal fun sanitizeSingleLineInput(raw: String): String =
            raw.replace("\r", "").replace("\n", "").trim()

        internal fun sanitizeMultilineInput(raw: String): String =
            raw.replace("\r\n", "\n").replace("\r", "\n").trim()
    }
}
