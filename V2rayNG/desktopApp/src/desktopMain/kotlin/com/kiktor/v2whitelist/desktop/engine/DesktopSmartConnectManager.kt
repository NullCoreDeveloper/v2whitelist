package com.kiktor.v2whitelist.desktop.engine

import com.kiktor.v2whitelist.core.domain.esap.EsapGradientRanker
import com.kiktor.v2whitelist.core.domain.esap.EsapMode
import com.kiktor.v2whitelist.core.domain.esap.EsapNetworkContext
import com.kiktor.v2whitelist.core.domain.esap.EsapServerSample
import com.kiktor.v2whitelist.core.domain.network.NetworkStatusChecker
import com.kiktor.v2whitelist.core.domain.personal.PersonalConnectDecision
import com.kiktor.v2whitelist.core.domain.personal.PersonalServerEvaluator
import com.kiktor.v2whitelist.core.domain.ping.NodePingTester
import com.kiktor.v2whitelist.core.domain.selector.LocationFilterMode
import com.kiktor.v2whitelist.core.domain.selector.SmartServerFilterConfig
import com.kiktor.v2whitelist.core.domain.selector.SmartServerSelector
import com.kiktor.v2whitelist.core.model.AppScenario
import com.kiktor.v2whitelist.core.model.EConfigType
import com.kiktor.v2whitelist.core.model.NetworkBindingRule
import com.kiktor.v2whitelist.core.model.PersonalServersConfig
import com.kiktor.v2whitelist.core.model.ProfileItem
import com.kiktor.v2whitelist.core.model.logger.GeekModeLogger
import com.kiktor.v2whitelist.core.subscription.model.CustomSubData
import com.kiktor.v2whitelist.core.repository.ServerRepository
import com.kiktor.v2whitelist.core.repository.SettingsRepository
import com.kiktor.v2whitelist.core.subscription.tag.ServerTagResolver
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.serialization.json.Json

enum class SmartConnectStage {
    IDLE,
    CHECKING_VIP,
    V2W_SCANNING,
    VERIFYING_NODE,
    FALLBACK_SCANNING,
    SUCCESS,
    FAILED
}

/**
 * Архитектурный менеджер интеллектуального поиска серверов на Desktop (1-в-1 архитектура Android):
 * 1. Проверка VIP-кэша проверенных серверов (Fast Path).
 * 2. Запуск v2w-core сканера (быстрый TCP + e2e handshake).
 * 3. Потоковая проверка кандидатов через Xray (HTTP 204 + порог скорости Мбит/с).
 * 4. Фоновое наполнение VIP-кэша накопившимися ответившими узлами (leftovers).
 * 5. Надежный фоллбек на классический сканер при сбое v2w-core.
 */
class DesktopSmartConnectManager(
    private val serverRepo: ServerRepository,
    private val settingsRepo: SettingsRepository,
    private val xrayRunner: XrayDesktopRunner,
    private val subscriptionsProvider: () -> List<CustomSubData> = { emptyList() },
    private val networkStatusProvider: () -> Int = { NetworkStatusChecker.STATUS_FULL_INTERNET },
    private val bindInterfaceProvider: () -> String? = { null },
    private val scope: CoroutineScope = CoroutineScope(Dispatchers.IO + SupervisorJob()),
    private val esapManager: DesktopEsapManager? = null,
    private val onNetworkStatusDetected: ((Int) -> Unit)? = null,
    private val switchCooldown: com.kiktor.v2whitelist.core.domain.failover.ServerSwitchCooldown =
        com.kiktor.v2whitelist.core.domain.failover.ServerSwitchCooldown()
) {
    private fun resolveBindInterface(): String? = bindInterfaceProvider()?.trim()?.takeIf { it.isNotEmpty() }
    var onStageChanged: ((SmartConnectStage, String) -> Unit)? = null
    var onServerConnected: ((guid: String, profile: ProfileItem) -> Unit)? = null
    var connectAction: ((guid: String, profile: ProfileItem) -> Unit)? = null
    var onNodeVerified: ((guid: String, latencyMs: Long) -> Unit)? = null

    private val vipFailCounters = java.util.concurrent.ConcurrentHashMap<String, Int>()

    private fun loadLocationFilterConfig(excludeGuid: String? = null, scenario: AppScenario): SmartServerFilterConfig {
        val filterModeStr = settingsRepo.getString("pref_location_filter_mode", "EXCLUDE")
        val locMode = LocationFilterMode.fromString(filterModeStr)
        val locSetJson = settingsRepo.getString("pref_location_filter_set", "")
        val locSet = try {
            if (locSetJson.isNotBlank()) Json.decodeFromString<Set<String>>(locSetJson) else ServerTagResolver.getDefaultFilterSet()
        } catch (_: Exception) {
            ServerTagResolver.getDefaultFilterSet()
        }

        val subs = subscriptionsProvider()
        val disabledSubIds = subs.filter { !it.enabled }
            .flatMap { listOf(it.id, it.name, "custom_sub_${it.id}") }
            .toSet()

        val groupRegexMap = mutableMapOf<String, String>()
        for (sub in subs) {
            if (sub.groupRegex.isNotBlank()) {
                groupRegexMap[sub.id] = sub.groupRegex
                groupRegexMap[sub.name] = sub.groupRegex
                groupRegexMap["custom_sub_${sub.id}"] = sub.groupRegex
            }
        }

        val subScenariosMap = mutableMapOf<String, Set<String>>()
        for (sub in subs) {
            val scSet = sub.targetScenarios.toSet()
            if (scSet.isNotEmpty()) {
                subScenariosMap[sub.id] = scSet
                subScenariosMap[sub.name] = scSet
                subScenariosMap["custom_sub_${sub.id}"] = scSet
            }
        }

        return SmartServerFilterConfig(
            excludeGuid = excludeGuid,
            disabledSubscriptionIds = disabledSubIds,
            locationFilterMode = locMode,
            locationFilterSet = locSet,
            groupRegexMap = groupRegexMap,
            appScenario = scenario,
            internetStatus = networkStatusProvider(),
            subscriptionScenariosMap = subScenariosMap,
            filterByScenario = true
        )
    }

    private var activeJob: Job? = null

    fun stop() {
        activeJob?.cancel()
        activeJob = null
        V2WCoreScanner.stop()
        DesktopProfileVerifier.stop()
    }

    private suspend fun detectPhysicalStatusIfDirect(): Int? {
        if (resolveBindInterface() != null) return null
        if (!settingsRepo.getBoolean("pref_network_check_enabled", true)) {
            onNetworkStatusDetected?.invoke(NetworkStatusChecker.STATUS_FULL_INTERNET)
            return NetworkStatusChecker.STATUS_FULL_INTERNET
        }
        val primary = settingsRepo.getString("pref_network_check_url_1", "google.com").ifBlank { "google.com" }
        val fallback = settingsRepo.getString("pref_network_check_url_2", "ya.ru").ifBlank { "ya.ru" }
        return try {
            val status = withTimeoutOrNull(2200L) {
                NetworkStatusChecker.checkInternetStatus(
                    foreignUrl = primary,
                    domesticUrl = fallback,
                    timeoutMs = 1500L
                )
            }
            if (status != null && status != NetworkStatusChecker.STATUS_NO_INTERNET) {
                onNetworkStatusDetected?.invoke(status)
            }
            status
        } catch (_: Exception) {
            null
        }
    }

    suspend fun resolveEffectiveScenario(scenario: AppScenario): AppScenario {
        val detected = detectPhysicalStatusIfDirect()
        if (scenario != AppScenario.AUTO) {
            return when (scenario) {
                AppScenario.WHITELIST -> AppScenario.WHITELIST
                else -> AppScenario.VPN_BLACKLIST
            }
        }
        val status = detected ?: networkStatusProvider()
        return if (status == NetworkStatusChecker.STATUS_WHITELIST_ONLY) {
            AppScenario.WHITELIST
        } else {
            AppScenario.VPN_BLACKLIST
        }
    }

    suspend fun startSmartConnect(
        scenario: AppScenario = settingsRepo.getAppScenario(),
        minSpeedMbps: Double = 1.0,
        speedCheckEnabled: Boolean = true,
        excludeGuid: String? = null
    ): Boolean = withContext(Dispatchers.IO) {
        val currentJob = coroutineContext[Job]
        if (activeJob != null && activeJob != currentJob) {
            activeJob?.cancel()
        }
        activeJob = currentJob
        V2WCoreScanner.stop()
        DesktopProfileVerifier.stop()
        var activeEsapFlush: (() -> Unit)? = null

        try {
            val effectiveScenario = resolveEffectiveScenario(scenario)
            GeekModeLogger.log("SmartConnect", "SmartConnect: выбранный сценарий: $scenario, эффективный: $effectiveScenario")

            val xrayPath = settingsRepo.getString("xray_path").takeIf { it.isNotBlank() && java.io.File(it).exists() }
            val v2wPath = settingsRepo.getString("v2w_scan_path").takeIf { it.isNotBlank() && java.io.File(it).exists() }
            val customEndpointUrl = if (settingsRepo.getBoolean("pref_custom_endpoint_enabled", false)) {
                settingsRepo.getString("pref_custom_endpoint_url").ifBlank { null }
            } else null
            val endpointE2eCheck = settingsRepo.getBoolean("pref_endpoint_e2e_check_enabled", true)
            val serviceCheckEnabled = settingsRepo.getBoolean("pref_service_check_enabled", false)
            val servicesList = com.kiktor.v2whitelist.core.model.servicecheck.ServiceCheckItem.parseList(
                settingsRepo.getString("pref_service_check_items", "")
            )
            val speedTestBytes = settingsRepo.getInt("pref_speed_test_bytes", 2_000_000).let {
                if (it < 10_000) 2_000_000L else it.toLong()
            }
            val speedTestTimeoutMs = settingsRepo.getInt("pref_speed_test_timeout_ms", 4000).let {
                if (it < 1000) 4000L else it.toLong()
            }
            val verifyConcurrency = settingsRepo.getInt("pref_verify_concurrency", 4).coerceIn(1, 10)
            val tcpPrecheckConcurrency = settingsRepo.getInt("pref_tcp_precheck_concurrency", 100).coerceIn(1, 200)
            val v2wCoreSockets = settingsRepo.getInt("pref_v2w_core_sockets", 35).coerceIn(1, 100)
            val v2wFullVerifyMode = settingsRepo.getBoolean("pref_v2w_full_verify_mode", true)
            val testBeforeConnect = settingsRepo.getBoolean("pref_test_before_connect", true)
            // pref_conn_check_url на Desktop по умолчанию указывает на GeoIP API (api.ip.sb/geoip),
            // поэтому передаём в v2w-core только URL, явно предназначенный для HTTP 204-проверки.
            val connCheckUrl = V2WCoreScanner.resolveGenerate204DestUrl(
                settingsRepo.getString("pref_conn_check_url", "")
            )

            // ══════════════════════════════════════════════════════════════════════════════
            // ЭТАП 0: Проверка и применение доверенных серверов (Personal Servers)
            // ══════════════════════════════════════════════════════════════════════════════
            val personalEnabled = settingsRepo.getBoolean("pref_personal_servers_enabled", false)
            if (personalEnabled) {
                val personalConfig = PersonalServersConfig(
                    enabled = true,
                    selectedServerGuid = settingsRepo.getString("pref_personal_selected_guid", "").takeIf { it.isNotBlank() },
                    ignoreExitNodeForPersonal = settingsRepo.getBoolean("pref_personal_ignore_exit_node", true),
                    autoConnectOnStartup = settingsRepo.getBoolean("pref_personal_auto_connect", true),
                    fallbackToPublicOnFailure = settingsRepo.getBoolean("pref_personal_fallback_public", true),
                    blacklistRule = try {
                        NetworkBindingRule.valueOf(settingsRepo.getString("pref_personal_blacklist_rule", NetworkBindingRule.USE_PERSONAL_AUTO.name))
                    } catch (_: Exception) {
                        NetworkBindingRule.USE_PERSONAL_AUTO
                    },
                    whitelistRule = try {
                        NetworkBindingRule.valueOf(settingsRepo.getString("pref_personal_whitelist_rule", NetworkBindingRule.USE_PUBLIC_SUBS.name))
                    } catch (_: Exception) {
                        NetworkBindingRule.USE_PUBLIC_SUBS
                    }
                )

                val allPersonalCandidates = serverRepo.serversFlow.value.filter {
                    PersonalServersConfig.isPersonalServer(it.second.subscriptionId)
                }

                val decision = PersonalServerEvaluator.evaluateScenario(
                    config = personalConfig,
                    effectiveScenario = effectiveScenario,
                    allPersonalCandidates = allPersonalCandidates
                )
                GeekModeLogger.log("SmartConnect", "PersonalServers: решение для $effectiveScenario -> $decision")

                val personalEndpointUrl = if (personalConfig.ignoreExitNodeForPersonal) null else customEndpointUrl

                when (decision) {
                    is PersonalConnectDecision.DirectNoVpn -> {
                        GeekModeLogger.log("SmartConnect", "PersonalServers: правило сценария DirectNoVpn")
                        onStageChanged?.invoke(SmartConnectStage.FAILED, "Правило сценария: Прямой интернет без VPN")
                        return@withContext false
                    }
                    is PersonalConnectDecision.ConnectPersonalDirect -> {
                        val sName = decision.profile.remarks.ifBlank { decision.profile.server }
                        onStageChanged?.invoke(SmartConnectStage.VERIFYING_NODE, "Проверка личного сервера: $sName…")
                        GeekModeLogger.log("SmartConnect", "Прямое подключение к личному серверу $sName (${decision.guid})")
                        val res = DesktopProfileVerifier.verifyProfile(
                            profile = decision.profile,
                            xrayBinaryPath = xrayPath,
                            speedCheckEnabled = false,
                            customEndpointUrl = personalEndpointUrl,
                            endpointE2eCheckEnabled = endpointE2eCheck,
                            serviceCheckEnabled = serviceCheckEnabled,
                            servicesToCheck = servicesList,
                            bindInterface = resolveBindInterface(),
                            onStatusUpdate = { text -> onStageChanged?.invoke(SmartConnectStage.VERIFYING_NODE, text) }
                        )
                        if (res.success) {
                            if (res.latencyMs > 0) {
                                onNodeVerified?.invoke(decision.guid, res.latencyMs)
                            }
                            onStageChanged?.invoke(SmartConnectStage.SUCCESS, "Подключено к личному серверу: $sName")
                            delay(250)
                            connectAndFinish(decision.guid, decision.profile)
                            return@withContext true
                        } else {
                            GeekModeLogger.log("SmartConnect", "Выбранный личный сервер $sName не отвечает.")
                            if (!personalConfig.fallbackToPublicOnFailure) {
                                onStageChanged?.invoke(SmartConnectStage.FAILED, "Выбранный личный сервер не отвечает")
                                return@withContext false
                            }
                            onStageChanged?.invoke(SmartConnectStage.V2W_SCANNING, "Личный сервер недоступен, переключение на сторонние подписки…")
                        }
                    }
                    is PersonalConnectDecision.ScanPersonalPool -> {
                        onStageChanged?.invoke(SmartConnectStage.V2W_SCANNING, "Поиск лучшего доверенного сервера (${decision.candidates.size} узлов)…")
                        GeekModeLogger.log("SmartConnect", "PersonalServers: сканирование пула из ${decision.candidates.size} узлов...")

                        var personalWinner: Pair<String, ProfileItem>? = null
                        val personalChannel = Channel<V2WScanCandidate>(Channel.UNLIMITED)

                        val pScanJob = launch(Dispatchers.IO) {
                            try {
                                V2WCoreScanner.runStreamingScan(
                                    servers = decision.candidates,
                                    customBinaryPath = v2wPath,
                                    firstOnly = false,
                                    concurrency = v2wCoreSockets,
                                    tcpConcurrency = tcpPrecheckConcurrency,
                                    fullVerifyMode = v2wFullVerifyMode,
                                    destUrl = connCheckUrl,
                                    endpointUrl = personalEndpointUrl,
                                    endpointE2e = endpointE2eCheck,
                                    serviceCheck = serviceCheckEnabled && personalEndpointUrl.isNullOrBlank(),
                                    services = servicesList,
                                    bindInterface = resolveBindInterface(),
                                    onNodeHit = { guid, profile, delayMs, checkedByV2W ->
                                        personalChannel.trySend(V2WScanCandidate(guid, profile, delayMs, checkedByV2W))
                                        personalWinner != null
                                    }
                                )
                            } finally {
                                personalChannel.close()
                            }
                        }

                        try {
                            for (candidate in personalChannel) {
                                if (!isActive) break
                                val pName = candidate.profile.remarks.ifBlank { candidate.profile.server }
                                onStageChanged?.invoke(SmartConnectStage.VERIFYING_NODE, "Проверяем личный сервер: $pName…")
                                val vRes = DesktopProfileVerifier.verifyProfile(
                                    profile = candidate.profile,
                                    xrayBinaryPath = xrayPath,
                                    speedCheckEnabled = speedCheckEnabled,
                                    minSpeedMbps = minSpeedMbps,
                                    customEndpointUrl = personalEndpointUrl,
                                    endpointE2eCheckEnabled = endpointE2eCheck,
                                    serviceCheckEnabled = serviceCheckEnabled,
                                    servicesToCheck = servicesList,
                                    speedOnlyMode = candidate.checkedByV2W && v2wFullVerifyMode,
                                    preMeasuredLatencyMs = candidate.delayMs,
                                    bindInterface = resolveBindInterface(),
                                    onStatusUpdate = { text -> onStageChanged?.invoke(SmartConnectStage.VERIFYING_NODE, text) }
                                )
                                if (vRes.success) {
                                    personalWinner = candidate.guid to candidate.profile
                                    val reportedLatency = if (vRes.latencyMs > 0) vRes.latencyMs else candidate.delayMs
                                    if (reportedLatency > 0) {
                                        onNodeVerified?.invoke(candidate.guid, reportedLatency)
                                    }
                                    pScanJob.cancel()
                                    V2WCoreScanner.stop()
                                    onStageChanged?.invoke(SmartConnectStage.SUCCESS, "Подключено к личному серверу: $pName")
                                    delay(250)
                                    connectAndFinish(candidate.guid, candidate.profile)
                                    return@withContext true
                                }
                            }
                        } finally {
                            pScanJob.cancel()
                            V2WCoreScanner.stop()
                        }

                        // Fallback на классический TCP пинг для личных узлов
                        GeekModeLogger.log("SmartConnect", "v2w-core не нашел рабочих личных узлов, пробуем TCP пинг...")
                        val pTcpResults = NodePingTester.testBatchTcp(decision.candidates, timeoutMs = 1500L)
                        for ((guid, profile, _) in pTcpResults) {
                            if (!isActive) return@withContext false
                            val pName = profile.remarks.ifBlank { profile.server }
                            onStageChanged?.invoke(SmartConnectStage.VERIFYING_NODE, "Проверяем скорость личного сервера: $pName…")
                            val vRes = DesktopProfileVerifier.verifyProfile(
                                profile = profile,
                                xrayBinaryPath = xrayPath,
                                speedCheckEnabled = speedCheckEnabled,
                                minSpeedMbps = minSpeedMbps,
                                customEndpointUrl = personalEndpointUrl,
                                endpointE2eCheckEnabled = endpointE2eCheck,
                                serviceCheckEnabled = serviceCheckEnabled,
                                servicesToCheck = servicesList,
                                bindInterface = resolveBindInterface(),
                                onStatusUpdate = { text -> onStageChanged?.invoke(SmartConnectStage.VERIFYING_NODE, text) }
                            )
                            if (vRes.success) {
                                if (vRes.latencyMs > 0) {
                                    onNodeVerified?.invoke(guid, vRes.latencyMs)
                                }
                                onStageChanged?.invoke(SmartConnectStage.SUCCESS, "Подключено к личному серверу: $pName")
                                delay(250)
                                connectAndFinish(guid, profile)
                                return@withContext true
                            }
                        }

                        GeekModeLogger.log("SmartConnect", "Все личные серверы не прошли проверку.")
                        if (!personalConfig.fallbackToPublicOnFailure) {
                            onStageChanged?.invoke(SmartConnectStage.FAILED, "Все доверенные серверы недоступны")
                            return@withContext false
                        }
                        onStageChanged?.invoke(SmartConnectStage.V2W_SCANNING, "Доверенные серверы недоступны, переключение на сторонние подписки…")
                    }
                    is PersonalConnectDecision.UsePublicSubscriptions -> {
                        GeekModeLogger.log("SmartConnect", "PersonalServers: ${decision.reason}")
                    }
                }
            }

            // ══════════════════════════════════════════════════════════════════════════════
            // Поиск по сторонним подпискам ПроБел (Public Subscriptions)
            // ══════════════════════════════════════════════════════════════════════════════
            val allServers = serverRepo.serversFlow.value
            val allPublicServers = allServers.filter {
                !PersonalServersConfig.isPersonalServer(it.second.subscriptionId)
            }
            if (allPublicServers.isEmpty()) {
                GeekModeLogger.log("SmartConnect", "Нет доступных сторонних серверов для поиска.")
                onStageChanged?.invoke(SmartConnectStage.FAILED, "Список сторонних серверов пуст")
                return@withContext false
            }

            // Фильтрация кандидатов по сценарию (БС / ЧС / YouTube / Авто) + градиентная выборка ЭСАП
            val filterConfig = loadLocationFilterConfig(excludeGuid = excludeGuid, scenario = scenario)
            val filtered = SmartServerSelector.filterServerPairs(allPublicServers, filterConfig)
            val esapContext = EsapNetworkContext.fromInternetStatus(networkStatusProvider())
            val esapMode = when {
                !customEndpointUrl.isNullOrBlank() -> EsapMode.EXIT_NODE
                serviceCheckEnabled -> EsapMode.SERVICES
                else -> EsapMode.STANDARD
            }
            val esapSamples = java.util.concurrent.ConcurrentHashMap<String, EsapServerSample>()
            activeEsapFlush = {
                flushSmartConnectEsap(esapSamples, esapContext, esapMode, allServers, filterConfig.groupRegexMap)
            }
            val subNameMap = buildSubNameMap()
            val candidates = esapManager?.rankCandidates(
                candidates = filtered,
                networkContext = esapContext,
                mode = esapMode,
                groupRegexMap = filterConfig.groupRegexMap
            ) ?: filtered.shuffled()
            if (candidates.isEmpty()) {
                GeekModeLogger.log("SmartConnect", "Нет серверов, соответствующих сценарию $scenario с учетом фильтра стран.")
                onStageChanged?.invoke(SmartConnectStage.FAILED, "Нет серверов под сценарий $scenario")
                return@withContext false
            }

            // ══════════════════════════════════════════════════════════════════════════════
            // ЭТАП 1: Проверка Топ-серверов (Fast Path через v2w-core + Xray)
            // ══════════════════════════════════════════════════════════════════════════════
            val vipGuids = serverRepo.getVipServerGuids().filter { it != excludeGuid }
            if (vipGuids.isNotEmpty()) {
                onStageChanged?.invoke(SmartConnectStage.CHECKING_VIP, "Быстрое подключение через топ серверов…")
                GeekModeLogger.log("SmartConnect", "Топ-кэш: проверка ${vipGuids.size} узлов (потоков: $verifyConcurrency)...")

                val rawVipCandidates = vipGuids.mapNotNull { guid -> candidates.find { it.first == guid } }
                val (freshVip, cooledVip) = switchCooldown.partitionWithFallback(
                    candidates = rawVipCandidates,
                    guidSelector = { it.first },
                    hardExcludeGuids = setOfNotNull(excludeGuid)
                )
                val vipCandidates = if (excludeGuid != null) freshVip else (freshVip + cooledVip)
                val vipWinner = checkTopCacheViaV2WOrFallback(
                    items = vipCandidates,
                    v2wPath = v2wPath,
                    v2wCoreSockets = v2wCoreSockets,
                    tcpPrecheckConcurrency = tcpPrecheckConcurrency,
                    v2wFullVerifyMode = v2wFullVerifyMode,
                    testBeforeConnect = testBeforeConnect,
                    connCheckUrl = connCheckUrl,
                    verifyConcurrency = verifyConcurrency,
                    xrayPath = xrayPath,
                    timeoutMs = speedTestTimeoutMs,
                    speedCheckEnabled = speedCheckEnabled,
                    minSpeedMbps = minSpeedMbps,
                    bytesToDownload = speedTestBytes,
                    customEndpointUrl = customEndpointUrl,
                    endpointE2eCheck = endpointE2eCheck,
                    serviceCheckEnabled = serviceCheckEnabled,
                    servicesList = servicesList,
                    onFailed = { guid, profile ->
                        val fails = (vipFailCounters[guid] ?: 0) + 1
                        vipFailCounters[guid] = fails
                        if (fails >= 3) {
                            GeekModeLogger.log("SmartConnect", "Топ-сервер ${profile.remarks} не прошел проверку 3 раза подряд ($fails/3), удаляем из топа.")
                            serverRepo.removeVipServer(guid)
                            vipFailCounters.remove(guid)
                        } else {
                            GeekModeLogger.log("SmartConnect", "Топ-сервер ${profile.remarks} временно недоступен (неудача $fails/3), сохраняем в топе.")
                        }
                    }
                )
                if (vipWinner != null) {
                    val (winPair, res) = vipWinner
                    val (guid, profile) = winPair
                    val serverName = profile.remarks.ifBlank { profile.server }
                    vipFailCounters[guid] = 0
                    if (res.latencyMs > 0) {
                        onNodeVerified?.invoke(guid, res.latencyMs)
                    }
                    esapSamples[guid] = buildEsapSample(
                        profile = profile,
                        success = true,
                        latencyMs = res.latencyMs,
                        speedMbps = res.speedMbps,
                        subNameMap = subNameMap,
                        regexMap = filterConfig.groupRegexMap,
                        isExitNode = !customEndpointUrl.isNullOrBlank(),
                        serviceCheckCount = if (serviceCheckEnabled && customEndpointUrl.isNullOrBlank()) servicesList.count { it.enabled } else 0
                    )
                    flushSmartConnectEsap(esapSamples, esapContext, esapMode, allServers, filterConfig.groupRegexMap)
                    GeekModeLogger.log("SmartConnect", "Топ-сервер подтвержден: ${profile.remarks} (${res.latencyMs}ms, ${res.speedMbps?.let { "%.2f".format(it) } ?: "—"} Мбит/с)")
                    onStageChanged?.invoke(SmartConnectStage.SUCCESS, "Нашли отличный сервер! Подключаемся к $serverName…")
                    delay(250)
                    connectAndFinish(guid, profile)
                    return@withContext true
                }
            }

            // ══════════════════════════════════════════════════════════════════════════════
            // ЭТАП 2: Потоковое сканирование через ядро v2w-core + параллельная Xray-проверка
            // ══════════════════════════════════════════════════════════════════════════════
            onStageChanged?.invoke(SmartConnectStage.V2W_SCANNING, "Ищем лучший сервер для вас…")
            GeekModeLogger.log(
                "SmartConnect",
                "Запуск ядра v2w-core для ${candidates.size} узлов (TCP pre-check: $tcpPrecheckConcurrency, проверка v2w: $v2wCoreSockets, Xray-замер: $verifyConcurrency, fullVerify=$v2wFullVerifyMode)..."
            )

            val channel = Channel<V2WScanCandidate>(Channel.UNLIMITED)
            val winnerFound = java.util.concurrent.atomic.AtomicBoolean(false)
            val winnerResult = CompletableDeferred<Pair<V2WScanCandidate, VerifyResult>?>()
            val leftovers = java.util.Collections.synchronizedList(mutableListOf<V2WScanCandidate>())

            val stratBucket = esapManager?.getStrategyBucket(esapContext)
            val scanJob = launch(Dispatchers.IO) {
                try {
                    V2WCoreScanner.runStreamingScan(
                        servers = candidates,
                        customBinaryPath = v2wPath,
                        firstOnly = false,
                        concurrency = v2wCoreSockets,
                        tcpConcurrency = tcpPrecheckConcurrency,
                        fullVerifyMode = v2wFullVerifyMode,
                        destUrl = connCheckUrl,
                        endpointUrl = customEndpointUrl,
                        endpointE2e = endpointE2eCheck,
                        serviceCheck = serviceCheckEnabled && customEndpointUrl.isNullOrBlank(),
                        services = servicesList,
                        bindInterface = resolveBindInterface(),
                        strategyPreferences = stratBucket?.first,
                        strategySnapshot = stratBucket?.second,
                        onStrategySnapshot = { snap -> esapManager?.recordStrategySnapshot(esapContext, snap) },
                        onNodeHit = { guid, profile, delayMs, checkedByV2W ->
                            esapSamples.putIfAbsent(
                                guid,
                                buildEsapSample(
                                    profile = profile,
                                    success = true,
                                    latencyMs = delayMs.takeIf { it > 0L },
                                    speedMbps = null,
                                    subNameMap = subNameMap,
                                    regexMap = filterConfig.groupRegexMap,
                                    isExitNode = !customEndpointUrl.isNullOrBlank(),
                                    serviceCheckCount = 0
                                )
                            )
                            channel.trySend(V2WScanCandidate(guid, profile, delayMs, checkedByV2W))
                            winnerFound.get()
                        }
                    )
                } finally {
                    channel.close()
                }
            }

            var stage2Connected = false
            try {
                coroutineScope {
                    val workers = (0 until verifyConcurrency).map {
                        launch(Dispatchers.IO) {
                            for (candidate in channel) {
                                if (!isActive || winnerFound.get()) break
                                val serverName = candidate.profile.remarks.ifBlank { candidate.profile.server }
                                val isSpeedOnly = candidate.checkedByV2W && v2wFullVerifyMode
                                val stageLabel = if (isSpeedOnly) {
                                    "Замер скорости: $serverName…"
                                } else {
                                    "Проверяем профиль: $serverName…"
                                }
                                onStageChanged?.invoke(SmartConnectStage.VERIFYING_NODE, stageLabel)
                                GeekModeLogger.log(
                                    "SmartConnect",
                                    "v2w-core нашел узел $serverName (${candidate.delayMs}ms, v2wChecked=${candidate.checkedByV2W}) -> Xray верификация..."
                                )

                                val verifyRes = if (!testBeforeConnect) {
                                    VerifyResult(success = true, latencyMs = candidate.delayMs.coerceAtLeast(1L))
                                } else {
                                    DesktopProfileVerifier.verifyProfile(
                                        profile = candidate.profile,
                                        xrayBinaryPath = xrayPath,
                                        timeoutMs = speedTestTimeoutMs,
                                        speedCheckEnabled = speedCheckEnabled,
                                        minSpeedMbps = minSpeedMbps,
                                        bytesToDownload = speedTestBytes,
                                        customEndpointUrl = customEndpointUrl,
                                        endpointE2eCheckEnabled = endpointE2eCheck,
                                        serviceCheckEnabled = serviceCheckEnabled,
                                        servicesToCheck = servicesList,
                                        speedOnlyMode = candidate.checkedByV2W && v2wFullVerifyMode,
                                        preMeasuredLatencyMs = candidate.delayMs,
                                        bindInterface = resolveBindInterface(),
                                        onStatusUpdate = { text ->
                                            if (!winnerFound.get()) {
                                                onStageChanged?.invoke(SmartConnectStage.VERIFYING_NODE, text)
                                            }
                                        }
                                    )
                                }

                                if (verifyRes.success) {
                                    esapSamples[candidate.guid] = buildEsapSample(
                                        profile = candidate.profile,
                                        success = true,
                                        latencyMs = if (verifyRes.latencyMs > 0) verifyRes.latencyMs else candidate.delayMs,
                                        speedMbps = verifyRes.speedMbps,
                                        subNameMap = subNameMap,
                                        regexMap = filterConfig.groupRegexMap,
                                        isExitNode = !customEndpointUrl.isNullOrBlank(),
                                        serviceCheckCount = if (serviceCheckEnabled && customEndpointUrl.isNullOrBlank()) servicesList.count { it.enabled } else 0
                                    )
                                    if (winnerFound.compareAndSet(false, true)) {
                                        winnerResult.complete(candidate to verifyRes)
                                        scanJob.cancel()
                                        V2WCoreScanner.stop()
                                        channel.close()
                                    }
                                    break
                                } else {
                                    esapSamples[candidate.guid] = buildEsapSample(
                                        profile = candidate.profile,
                                        success = verifyRes.isAlive,
                                        latencyMs = if (verifyRes.latencyMs > 0) verifyRes.latencyMs else candidate.delayMs.takeIf { it > 0L },
                                        speedMbps = verifyRes.speedMbps,
                                        subNameMap = subNameMap,
                                        regexMap = filterConfig.groupRegexMap,
                                        isExitNode = !customEndpointUrl.isNullOrBlank(),
                                        serviceCheckCount = if (verifyRes.isAlive && serviceCheckEnabled && customEndpointUrl.isNullOrBlank()) servicesList.count { it.enabled } else 0
                                    )
                                    GeekModeLogger.log("SmartConnect", "Узел $serverName не прошел проверку (${verifyRes.errorMessage ?: "таймаут"}), берем следующий...")
                                }
                            }
                        }
                    }

                    // Запускаем фонового наблюдателя завершения всех воркеров на случай 0 победителей
                    launch {
                        workers.joinAll()
                        if (!winnerResult.isCompleted) {
                            winnerResult.complete(null)
                        }
                    }

                    val win = winnerResult.await()
                    workers.forEach { it.cancel() }

                    if (win != null) {
                        val (winCandidate, verifyRes) = win
                        val serverName = winCandidate.profile.remarks.ifBlank { winCandidate.profile.server }
                        val reportedLatency = if (verifyRes.latencyMs > 0) verifyRes.latencyMs else winCandidate.delayMs
                        if (reportedLatency > 0) {
                            onNodeVerified?.invoke(winCandidate.guid, reportedLatency)
                        }
                        GeekModeLogger.log(
                            "SmartConnect",
                            "Победитель найден и верифицирован: $serverName (${reportedLatency}ms, ${verifyRes.speedMbps?.let { "%.2f".format(it) } ?: "—"} Мбит/с)!"
                        )

                        val limit = settingsRepo.getInt("pref_vip_cache_limit", 5)
                        serverRepo.addVipServer(winCandidate.guid, limit)

                        scanJob.cancel()
                        V2WCoreScanner.stop()

                        while (true) {
                            val extra = channel.tryReceive().getOrNull() ?: break
                            if (extra.guid != winCandidate.guid) {
                                leftovers.add(extra)
                            }
                        }

                        if (leftovers.isNotEmpty()) {
                            warmupLeftoversInVip(
                                leftovers = leftovers.toList(),
                                xrayPath = xrayPath,
                                speedCheckEnabled = speedCheckEnabled,
                                minSpeedMbps = minSpeedMbps,
                                customEndpointUrl = customEndpointUrl,
                                endpointE2eCheck = endpointE2eCheck,
                                serviceCheckEnabled = serviceCheckEnabled,
                                servicesList = servicesList,
                                v2wFullVerifyMode = v2wFullVerifyMode,
                                bytesToDownload = speedTestBytes,
                                timeoutMs = speedTestTimeoutMs
                            )
                        }

                        onStageChanged?.invoke(SmartConnectStage.SUCCESS, "Нашли отличный сервер! Подключаемся к $serverName…")
                        flushSmartConnectEsap(esapSamples, esapContext, esapMode, allServers, filterConfig.groupRegexMap)
                        delay(250)
                        connectAndFinish(winCandidate.guid, winCandidate.profile)
                        stage2Connected = true
                    }
                }
            } finally {
                scanJob.cancel()
                V2WCoreScanner.stop()
            }
            if (stage2Connected) return@withContext true

            // ══════════════════════════════════════════════════════════════════════════════
            // ЭТАП 3: Фоллбек на классический сканер (параллельная проверка)
            // ══════════════════════════════════════════════════════════════════════════════
            GeekModeLogger.log("SmartConnect", "v2w-core не нашел подходящих узлов. Фоллбек на классический сканер...")
            onStageChanged?.invoke(SmartConnectStage.FALLBACK_SCANNING, "v2w-core: переключение на старый сканер…")

            val tcpResults = NodePingTester.testBatchTcp(candidates, timeoutMs = 1500L)
            if (tcpResults.isNotEmpty()) {
                val fallbackWin = verifyListInParallel(
                    items = tcpResults.map { it.first to it.second },
                    concurrency = verifyConcurrency,
                    xrayPath = xrayPath,
                    timeoutMs = speedTestTimeoutMs,
                    speedCheckEnabled = speedCheckEnabled,
                    minSpeedMbps = minSpeedMbps,
                    bytesToDownload = speedTestBytes,
                    customEndpointUrl = customEndpointUrl,
                    endpointE2eCheck = endpointE2eCheck,
                    serviceCheckEnabled = serviceCheckEnabled,
                    servicesList = servicesList
                )
                if (fallbackWin != null) {
                    val (winPair, res) = fallbackWin
                    val (guid, profile) = winPair
                    val serverName = profile.remarks.ifBlank { profile.server }
                    val limit = settingsRepo.getInt("pref_vip_cache_limit", 5)
                    if (res.latencyMs > 0) {
                        onNodeVerified?.invoke(guid, res.latencyMs)
                    }
                    esapSamples[guid] = buildEsapSample(
                        profile = profile,
                        success = true,
                        latencyMs = res.latencyMs,
                        speedMbps = res.speedMbps,
                        subNameMap = subNameMap,
                        regexMap = filterConfig.groupRegexMap,
                        isExitNode = !customEndpointUrl.isNullOrBlank(),
                        serviceCheckCount = if (serviceCheckEnabled && customEndpointUrl.isNullOrBlank()) servicesList.count { it.enabled } else 0
                    )
                    flushSmartConnectEsap(esapSamples, esapContext, esapMode, allServers, filterConfig.groupRegexMap)
                    GeekModeLogger.log("SmartConnect", "Классический фоллбек нашел узел: $serverName")
                    serverRepo.addVipServer(guid, limit)
                    onStageChanged?.invoke(SmartConnectStage.SUCCESS, "Нашли отличный сервер! Подключаемся к $serverName…")
                    delay(250)
                    connectAndFinish(guid, profile)
                    return@withContext true
                }
            }

            GeekModeLogger.log("SmartConnect", "Все этапы завершены. Ни один узел не прошел проверку.")
            flushSmartConnectEsap(esapSamples, esapContext, esapMode, allServers, filterConfig.groupRegexMap)
            onStageChanged?.invoke(SmartConnectStage.FAILED, "Серверы не найдены. Попробуйте обновить список.")
            return@withContext false
        } finally {
            activeEsapFlush?.invoke()
            if (activeJob == currentJob) {
                activeJob = null
            }
            V2WCoreScanner.stop()
            DesktopProfileVerifier.stop()
        }
    }

    private fun connectAndFinish(guid: String, profile: ProfileItem) {
        serverRepo.setSelectedServerGuid(guid)
        if (connectAction != null) {
            connectAction?.invoke(guid, profile)
        } else {
            xrayRunner.start(
                profile = profile,
                scenario = settingsRepo.getAppScenario(),
                xrayBinaryPath = settingsRepo.getString("xray_path").ifBlank { null },
                httpPort = settingsRepo.getHttpPort(),
                socksPort = settingsRepo.getSocksPort(),
                customEndpointUrl = if (settingsRepo.getBoolean("pref_custom_endpoint_enabled", false)) {
                    settingsRepo.getString("pref_custom_endpoint_url").ifBlank { null }
                } else null
            )
        }
        onServerConnected?.invoke(guid, profile)
    }

    /**
     * Очистка VIP-кэша только от удаленных серверов (не удаляет сервера других локаций/сценариев).
     */
    fun cleanVipCacheForFilter() {
        val vips = serverRepo.getVipServerGuids()
        val allGuids = serverRepo.serversFlow.value.map { it.first }.toSet()
        for (g in vips) {
            if (!allGuids.contains(g)) {
                serverRepo.removeVipServer(g)
                vipFailCounters.remove(g)
            }
        }
    }

    /**
     * Быстрое переключение на следующий рабочий сервер (кнопка Сменить сервер).
     */
    suspend fun switchToNextServer(currentGuid: String?): Boolean = withContext(Dispatchers.IO) {
        val currentJob = coroutineContext[Job]
        if (activeJob != null && activeJob != currentJob) {
            activeJob?.cancel()
        }
        activeJob = currentJob
        V2WCoreScanner.stop()
        DesktopProfileVerifier.stop()
        var activeEsapFlush: (() -> Unit)? = null

        try {
            detectPhysicalStatusIfDirect()
            val allServers = serverRepo.serversFlow.value
            val allPublicServers = allServers.filter {
                !PersonalServersConfig.isPersonalServer(it.second.subscriptionId)
            }
            if (allPublicServers.isEmpty()) return@withContext false
            val filterConfig = loadLocationFilterConfig(excludeGuid = currentGuid, scenario = settingsRepo.getAppScenario())
            val candidates = SmartServerSelector.filterServerPairs(allPublicServers, filterConfig)
            if (candidates.isEmpty()) return@withContext false

            val customEndpointUrl = if (settingsRepo.getBoolean("pref_custom_endpoint_enabled", false)) {
                settingsRepo.getString("pref_custom_endpoint_url").ifBlank { null }
            } else null
            val serviceCheckEnabled = settingsRepo.getBoolean("pref_service_check_enabled", false)
            val servicesList = com.kiktor.v2whitelist.core.model.servicecheck.ServiceCheckItem.parseList(
                settingsRepo.getString("pref_service_check_items", "")
            )
            val esapCtx = EsapNetworkContext.fromInternetStatus(networkStatusProvider())
            val esapModeSwitch = when {
                !customEndpointUrl.isNullOrBlank() -> EsapMode.EXIT_NODE
                serviceCheckEnabled -> EsapMode.SERVICES
                else -> EsapMode.STANDARD
            }
            val subNameMap = buildSubNameMap()
            val esapSamples = java.util.concurrent.ConcurrentHashMap<String, EsapServerSample>()
            activeEsapFlush = {
                flushSmartConnectEsap(esapSamples, esapCtx, esapModeSwitch, allServers, filterConfig.groupRegexMap)
            }

            val xrayPath = settingsRepo.getString("xray_path").takeIf { it.isNotBlank() && java.io.File(it).exists() }
            val v2wPath = settingsRepo.getString("v2w_scan_path").takeIf { it.isNotBlank() && java.io.File(it).exists() }
            val endpointE2eCheck = settingsRepo.getBoolean("pref_endpoint_e2e_check_enabled", true)
            val limit = settingsRepo.getInt("pref_vip_cache_limit", 5)
            val verifyConcurrency = settingsRepo.getInt("pref_verify_concurrency", 4).coerceIn(1, 10)
            val tcpPrecheckConcurrency = settingsRepo.getInt("pref_tcp_precheck_concurrency", 100).coerceIn(1, 200)
            val v2wCoreSockets = settingsRepo.getInt("pref_v2w_core_sockets", 35).coerceIn(1, 100)
            val v2wFullVerifyMode = settingsRepo.getBoolean("pref_v2w_full_verify_mode", true)
            val testBeforeConnect = settingsRepo.getBoolean("pref_test_before_connect", true)
            val connCheckUrl = V2WCoreScanner.resolveGenerate204DestUrl(
                settingsRepo.getString("pref_conn_check_url", "")
            )
            val speedTestBytes = settingsRepo.getInt("pref_speed_test_bytes", 2_000_000).let {
                if (it < 10_000) 2_000_000L else it.toLong()
            }
            val speedTestTimeoutMs = settingsRepo.getInt("pref_speed_test_timeout_ms", 4000).let {
                if (it < 1000) 4000L else it.toLong()
            }

            // 1. Быстрый путь: Топ-кэш (сначала только свежие узлы вне cooldown)
            val vipGuids = serverRepo.getVipServerGuids().filter { it != currentGuid }
            val allVipCandidates = vipGuids.mapNotNull { guid -> candidates.find { it.first == guid } }
            val (freshVipCandidates, cooledVipCandidates) = switchCooldown.partitionWithFallback(
                candidates = allVipCandidates,
                guidSelector = { it.first },
                hardExcludeGuids = setOfNotNull(currentGuid)
            )
            if (freshVipCandidates.isNotEmpty()) {
                onStageChanged?.invoke(SmartConnectStage.CHECKING_VIP, "Быстрое подключение через топ серверов…")
                GeekModeLogger.log("SmartConnect", "Смена сервера: проверка ${freshVipCandidates.size} узлов из топ-кэша (вне cooldown)...")
                val vipWin = checkTopCacheViaV2WOrFallback(
                    items = freshVipCandidates,
                    v2wPath = v2wPath,
                    v2wCoreSockets = v2wCoreSockets,
                    tcpPrecheckConcurrency = tcpPrecheckConcurrency,
                    v2wFullVerifyMode = v2wFullVerifyMode,
                    testBeforeConnect = testBeforeConnect,
                    connCheckUrl = connCheckUrl,
                    verifyConcurrency = verifyConcurrency,
                    xrayPath = xrayPath,
                    timeoutMs = speedTestTimeoutMs,
                    speedCheckEnabled = false,
                    minSpeedMbps = 0.5,
                    bytesToDownload = speedTestBytes,
                    customEndpointUrl = customEndpointUrl,
                    endpointE2eCheck = endpointE2eCheck,
                    serviceCheckEnabled = serviceCheckEnabled,
                    servicesList = servicesList,
                    onFailed = { guid, profile ->
                        esapSamples[guid] = buildEsapSample(
                            profile = profile,
                            success = false,
                            latencyMs = null,
                            speedMbps = null,
                            subNameMap = subNameMap,
                            regexMap = filterConfig.groupRegexMap,
                            isExitNode = !customEndpointUrl.isNullOrBlank(),
                            serviceCheckCount = 0
                        )
                    }
                )
                if (vipWin != null) {
                    val (guid, profile) = vipWin.first
                    val res = vipWin.second
                    val serverName = profile.remarks.ifBlank { profile.server }
                    if (res.latencyMs > 0) {
                        onNodeVerified?.invoke(guid, res.latencyMs)
                    }
                    esapSamples[guid] = buildEsapSample(
                        profile = profile,
                        success = true,
                        latencyMs = res.latencyMs,
                        speedMbps = res.speedMbps,
                        subNameMap = subNameMap,
                        regexMap = filterConfig.groupRegexMap,
                        isExitNode = !customEndpointUrl.isNullOrBlank(),
                        serviceCheckCount = if (serviceCheckEnabled && customEndpointUrl.isNullOrBlank()) servicesList.count { it.enabled } else 0
                    )
                    flushSmartConnectEsap(esapSamples, esapCtx, esapModeSwitch, allServers, filterConfig.groupRegexMap)
                    activeEsapFlush = null
                    GeekModeLogger.log("SmartConnect", "Топ-сервер подтвержден при смене: $serverName")
                    onStageChanged?.invoke(SmartConnectStage.SUCCESS, "Подключаемся к $serverName…")
                    delay(250)
                    connectAndFinish(guid, profile)
                    return@withContext true
                }
            }

            // 2. Если свежий VIP не ответил — перебор свежих кандидатов (с учетом ЭСАП),
            // а если свежих рабочих нет — мягкий fallback на охлаждённые (в порядке давности)
            onStageChanged?.invoke(SmartConnectStage.VERIFYING_NODE, "Выбираем другой сервер…")
            val nonVipRaw = candidates.filter { !vipGuids.contains(it.first) }
            val (freshNonVip, cooledNonVip) = switchCooldown.partitionWithFallback(
                candidates = nonVipRaw,
                guidSelector = { it.first },
                hardExcludeGuids = setOfNotNull(currentGuid)
            )
            val rankedFreshNonVip = esapManager?.rankCandidates(freshNonVip, esapCtx, esapModeSwitch, filterConfig.groupRegexMap)
                ?: freshNonVip.shuffled()
            val cooledFallbackPool = (cooledVipCandidates + cooledNonVip).distinctBy { it.first }
            val candidateBatches = buildList {
                if (rankedFreshNonVip.isNotEmpty()) add(rankedFreshNonVip)
                if (cooledFallbackPool.isNotEmpty()) add(cooledFallbackPool)
            }

            for ((batchIdx, batch) in candidateBatches.withIndex()) {
                if (batchIdx > 0) {
                    GeekModeLogger.log(
                        "SmartConnect",
                        "Смена сервера: свежие узлы не подошли, проверяем ${batch.size} узлов после cooldown..."
                    )
                } else {
                    GeekModeLogger.log("SmartConnect", "Смена сервера: перебор ${batch.size} кандидатов (потоков: $verifyConcurrency)...")
                }
                val switchWin = verifyListInParallel(
                    items = batch,
                    concurrency = verifyConcurrency,
                    xrayPath = xrayPath,
                    timeoutMs = speedTestTimeoutMs,
                    speedCheckEnabled = false,
                    minSpeedMbps = 0.5,
                    bytesToDownload = speedTestBytes,
                    customEndpointUrl = customEndpointUrl,
                    endpointE2eCheck = endpointE2eCheck,
                    serviceCheckEnabled = serviceCheckEnabled,
                    servicesList = servicesList,
                    acceptPredicate = { res -> res.success && (res.latencyMs <= 0 || res.latencyMs < 3000L) },
                    onFailed = { guid, profile ->
                        esapSamples[guid] = buildEsapSample(
                            profile = profile,
                            success = false,
                            latencyMs = null,
                            speedMbps = null,
                            subNameMap = subNameMap,
                            regexMap = filterConfig.groupRegexMap,
                            isExitNode = !customEndpointUrl.isNullOrBlank(),
                            serviceCheckCount = 0
                        )
                    }
                )
                if (switchWin != null) {
                    val (winPair, res) = switchWin
                    val (guid, profile) = winPair
                    val serverName = profile.remarks.ifBlank { profile.server }
                    serverRepo.addVipServer(guid, limit)
                    if (res.latencyMs > 0) {
                        onNodeVerified?.invoke(guid, res.latencyMs)
                    }
                    esapSamples[guid] = buildEsapSample(
                        profile = profile,
                        success = true,
                        latencyMs = res.latencyMs,
                        speedMbps = res.speedMbps,
                        subNameMap = subNameMap,
                        regexMap = filterConfig.groupRegexMap,
                        isExitNode = !customEndpointUrl.isNullOrBlank(),
                        serviceCheckCount = if (serviceCheckEnabled && customEndpointUrl.isNullOrBlank()) servicesList.count { it.enabled } else 0
                    )
                    flushSmartConnectEsap(esapSamples, esapCtx, esapModeSwitch, allServers, filterConfig.groupRegexMap)
                    activeEsapFlush = null
                    GeekModeLogger.log("SmartConnect", "Новый узел подтвержден при смене: $serverName")
                    onStageChanged?.invoke(SmartConnectStage.SUCCESS, "Подключаемся к $serverName…")
                    delay(250)
                    connectAndFinish(guid, profile)
                    return@withContext true
                }
            }
            GeekModeLogger.log("SmartConnect", "Смена сервера: ни один узел не подошел.")
            onStageChanged?.invoke(SmartConnectStage.FAILED, "Серверы не найдены. Попробуйте обновить список.")
            return@withContext false
        } finally {
            activeEsapFlush?.invoke()
            if (activeJob == currentJob) {
                activeJob = null
            }
            V2WCoreScanner.stop()
            DesktopProfileVerifier.stop()
        }
    }

    private suspend fun checkTopCacheViaV2WOrFallback(
        items: List<Pair<String, ProfileItem>>,
        v2wPath: String?,
        v2wCoreSockets: Int,
        tcpPrecheckConcurrency: Int,
        v2wFullVerifyMode: Boolean,
        testBeforeConnect: Boolean,
        connCheckUrl: String?,
        verifyConcurrency: Int,
        xrayPath: String?,
        timeoutMs: Long,
        speedCheckEnabled: Boolean,
        minSpeedMbps: Double,
        bytesToDownload: Long,
        customEndpointUrl: String?,
        endpointE2eCheck: Boolean,
        serviceCheckEnabled: Boolean,
        servicesList: List<com.kiktor.v2whitelist.core.model.servicecheck.ServiceCheckItem>,
        onFailed: ((String, ProfileItem) -> Unit)? = null
    ): Pair<Pair<String, ProfileItem>, VerifyResult>? = coroutineScope {
        if (items.isEmpty()) return@coroutineScope null
        if (V2WCoreScanner.findV2WScanExecutable(v2wPath) == null) {
            return@coroutineScope verifyListInParallel(
                items = items,
                concurrency = verifyConcurrency,
                xrayPath = xrayPath,
                timeoutMs = timeoutMs,
                speedCheckEnabled = speedCheckEnabled,
                minSpeedMbps = minSpeedMbps,
                bytesToDownload = bytesToDownload,
                customEndpointUrl = customEndpointUrl,
                endpointE2eCheck = endpointE2eCheck,
                serviceCheckEnabled = serviceCheckEnabled,
                servicesList = servicesList,
                onFailed = onFailed
            )
        }

        val channel = Channel<V2WScanCandidate>(Channel.UNLIMITED)
        val seenGuids = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        val rejectedGuids = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        val winnerFound = java.util.concurrent.atomic.AtomicBoolean(false)
        val winnerResult = CompletableDeferred<Pair<Pair<String, ProfileItem>, VerifyResult>?>()

        val stratBucket = esapManager?.getStrategyBucket(EsapNetworkContext.fromInternetStatus(networkStatusProvider()))
        val scanJob = launch(Dispatchers.IO) {
            try {
                val netCtx = EsapNetworkContext.fromInternetStatus(networkStatusProvider())
                V2WCoreScanner.runStreamingScan(
                    servers = items,
                    customBinaryPath = v2wPath,
                    firstOnly = false,
                    concurrency = v2wCoreSockets,
                    tcpConcurrency = tcpPrecheckConcurrency,
                    fullVerifyMode = v2wFullVerifyMode,
                    destUrl = connCheckUrl,
                    endpointUrl = customEndpointUrl,
                    endpointE2e = endpointE2eCheck,
                    serviceCheck = serviceCheckEnabled && customEndpointUrl.isNullOrBlank(),
                    services = servicesList,
                    bindInterface = resolveBindInterface(),
                    strategyPreferences = stratBucket?.first,
                    strategySnapshot = stratBucket?.second,
                    onStrategySnapshot = { snap -> esapManager?.recordStrategySnapshot(netCtx, snap) },
                    onNodeHit = { guid, profile, delayMs, checkedByV2W ->
                        if (seenGuids.add(guid)) {
                            channel.trySend(V2WScanCandidate(guid, profile, delayMs, checkedByV2W))
                        }
                        winnerFound.get()
                    }
                )
            } finally {
                channel.close()
            }
        }

        val win = try {
            val workerCount = verifyConcurrency.coerceIn(1, items.size)
            val workers = (0 until workerCount).map {
                launch(Dispatchers.IO) {
                    for (candidate in channel) {
                        if (!isActive || winnerFound.get()) break
                        val serverName = candidate.profile.remarks.ifBlank { candidate.profile.server }
                        val res = if (!testBeforeConnect) {
                            VerifyResult(success = true, latencyMs = candidate.delayMs.coerceAtLeast(1L))
                        } else {
                            DesktopProfileVerifier.verifyProfile(
                                profile = candidate.profile,
                                xrayBinaryPath = xrayPath,
                                timeoutMs = timeoutMs,
                                speedCheckEnabled = speedCheckEnabled,
                                minSpeedMbps = minSpeedMbps,
                                bytesToDownload = bytesToDownload,
                                customEndpointUrl = customEndpointUrl,
                                endpointE2eCheckEnabled = endpointE2eCheck,
                                serviceCheckEnabled = serviceCheckEnabled,
                                servicesToCheck = servicesList,
                                speedOnlyMode = candidate.checkedByV2W && v2wFullVerifyMode,
                                preMeasuredLatencyMs = candidate.delayMs,
                                bindInterface = resolveBindInterface(),
                                onStatusUpdate = { text ->
                                    if (!winnerFound.get()) {
                                        onStageChanged?.invoke(SmartConnectStage.VERIFYING_NODE, text)
                                    }
                                }
                            )
                        }

                        if (res.success) {
                            val effectiveRes = if (res.latencyMs > 0) res else res.copy(latencyMs = candidate.delayMs)
                            if (winnerFound.compareAndSet(false, true)) {
                                winnerResult.complete((candidate.guid to candidate.profile) to effectiveRes)
                                scanJob.cancel()
                                V2WCoreScanner.stop()
                                channel.close()
                            }
                            break
                        } else {
                            GeekModeLogger.log("SmartConnect", "Топ-сервер $serverName не прошел проверку (${res.errorMessage ?: "таймаут"})")
                            if (rejectedGuids.add(candidate.guid)) {
                                onFailed?.invoke(candidate.guid, candidate.profile)
                            }
                        }
                    }
                }
            }

            launch {
                workers.joinAll()
                if (!winnerResult.isCompleted) {
                    winnerResult.complete(null)
                }
            }

            val resolved = winnerResult.await()
            workers.forEach { it.cancel() }
            resolved
        } finally {
            scanJob.cancel()
            V2WCoreScanner.stop()
        }

        if (win == null && isActive && networkStatusProvider() != NetworkStatusChecker.STATUS_NO_INTERNET && onFailed != null) {
            for ((guid, profile) in items) {
                if (rejectedGuids.add(guid)) {
                    onFailed.invoke(guid, profile)
                }
            }
        }
        win
    }

    private suspend fun verifyListInParallel(
        items: List<Pair<String, ProfileItem>>,
        concurrency: Int,
        xrayPath: String?,
        timeoutMs: Long,
        speedCheckEnabled: Boolean,
        minSpeedMbps: Double,
        bytesToDownload: Long,
        customEndpointUrl: String?,
        endpointE2eCheck: Boolean,
        serviceCheckEnabled: Boolean,
        servicesList: List<com.kiktor.v2whitelist.core.model.servicecheck.ServiceCheckItem>,
        acceptPredicate: (VerifyResult) -> Boolean = { it.success },
        onFailed: ((String, ProfileItem) -> Unit)? = null
    ): Pair<Pair<String, ProfileItem>, VerifyResult>? = coroutineScope {
        if (items.isEmpty()) return@coroutineScope null
        val queue = Channel<Pair<String, ProfileItem>>(items.size)
        for (item in items) queue.trySend(item)
        queue.close()

        val found = java.util.concurrent.atomic.AtomicBoolean(false)
        val resultDeferred = CompletableDeferred<Pair<Pair<String, ProfileItem>, VerifyResult>?>()
        val workerCount = concurrency.coerceIn(1, items.size)

        val workers = (0 until workerCount).map {
            launch(Dispatchers.IO) {
                for ((guid, profile) in queue) {
                    if (!isActive || found.get()) break
                    val serverName = profile.remarks.ifBlank { profile.server }
                    onStageChanged?.invoke(SmartConnectStage.VERIFYING_NODE, "Проверяем профиль: $serverName…")
                    val res = DesktopProfileVerifier.verifyProfile(
                        profile = profile,
                        xrayBinaryPath = xrayPath,
                        timeoutMs = timeoutMs,
                        speedCheckEnabled = speedCheckEnabled,
                        minSpeedMbps = minSpeedMbps,
                        bytesToDownload = bytesToDownload,
                        customEndpointUrl = customEndpointUrl,
                        endpointE2eCheckEnabled = endpointE2eCheck,
                        serviceCheckEnabled = serviceCheckEnabled,
                        servicesToCheck = servicesList,
                        bindInterface = resolveBindInterface(),
                        onStatusUpdate = { text ->
                            if (!found.get()) {
                                onStageChanged?.invoke(SmartConnectStage.VERIFYING_NODE, text)
                            }
                        }
                    )
                    if (acceptPredicate(res)) {
                        if (found.compareAndSet(false, true)) {
                            resultDeferred.complete((guid to profile) to res)
                            queue.close()
                        }
                        break
                    } else {
                        onFailed?.invoke(guid, profile)
                    }
                }
            }
        }

        launch {
            workers.joinAll()
            if (!resultDeferred.isCompleted) {
                resultDeferred.complete(null)
            }
        }

        val win = resultDeferred.await()
        workers.forEach { it.cancel() }
        win
    }

    private data class V2WScanCandidate(
        val guid: String,
        val profile: ProfileItem,
        val delayMs: Long,
        val checkedByV2W: Boolean
    )

    /**
     * Фоновая допроверка ответивших в v2w-core узлов для пополнения VIP-кэша.
     */
    private fun warmupLeftoversInVip(
        leftovers: List<V2WScanCandidate>,
        xrayPath: String?,
        speedCheckEnabled: Boolean,
        minSpeedMbps: Double,
        customEndpointUrl: String? = null,
        endpointE2eCheck: Boolean = true,
        serviceCheckEnabled: Boolean = false,
        servicesList: List<com.kiktor.v2whitelist.core.model.servicecheck.ServiceCheckItem> = emptyList(),
        v2wFullVerifyMode: Boolean = true,
        bytesToDownload: Long = 2_000_000L,
        timeoutMs: Long = 4000L
    ) {
        scope.launch(Dispatchers.IO) {
            val limit = settingsRepo.getInt("pref_vip_cache_limit", 5)
            val currentVips = serverRepo.getVipServerGuids()
            if (currentVips.size >= limit) {
                return@launch
            }
            val needed = limit - currentVips.size
            GeekModeLogger.log("SmartConnect", "Фоновое пополнение топ-кэша (свободно мест: $needed)...")
            var added = 0
            for (candidate in leftovers) {
                if (serverRepo.getVipServerGuids().size >= limit) break
                val res = DesktopProfileVerifier.verifyProfile(
                    profile = candidate.profile,
                    xrayBinaryPath = xrayPath,
                    timeoutMs = timeoutMs,
                    speedCheckEnabled = speedCheckEnabled,
                    minSpeedMbps = minSpeedMbps,
                    bytesToDownload = bytesToDownload,
                    customEndpointUrl = customEndpointUrl,
                    endpointE2eCheckEnabled = endpointE2eCheck,
                    serviceCheckEnabled = serviceCheckEnabled,
                    servicesToCheck = servicesList,
                    speedOnlyMode = candidate.checkedByV2W && v2wFullVerifyMode,
                    preMeasuredLatencyMs = candidate.delayMs,
                    bindInterface = resolveBindInterface()
                )
                if (res.success) {
                    serverRepo.addVipServer(candidate.guid, limit)
                    val lat = if (res.latencyMs > 0) res.latencyMs else candidate.delayMs
                    if (lat > 0) {
                        onNodeVerified?.invoke(candidate.guid, lat)
                    }
                    added++
                    GeekModeLogger.log("SmartConnect", "Узел ${candidate.profile.remarks} добавлен в топ-кэш.")
                    if (added >= needed) break
                }
            }
            if (added > 0) {
                GeekModeLogger.log("SmartConnect", "Фоновое пополнение топ-кэша завершено. Добавлено: $added узлов.")
            }
        }
    }

    /**
     * Фоновый поиск одного рабочего транзитного кандидата для Hot-Standby мульти-туннеля
     * без изменения текущего статуса подключения и без остановки активного Xray.
     */
    suspend fun findStandbyCandidate(excludeGuids: Set<String>): Pair<String, ProfileItem>? =
        withContext(Dispatchers.IO) {
            val customEndpointUrl = if (settingsRepo.getBoolean("pref_custom_endpoint_enabled", false)) {
                settingsRepo.getString("pref_custom_endpoint_url").ifBlank { null }
            } else null

            val allPublicServers = serverRepo.serversFlow.value.filter {
                !PersonalServersConfig.isPersonalServer(it.second.subscriptionId)
            }
            if (allPublicServers.isEmpty()) return@withContext null

            val filterConfig = loadLocationFilterConfig(scenario = settingsRepo.getAppScenario())
            val candidates = SmartServerSelector.filterServerPairs(allPublicServers, filterConfig)
                .filter { (guid, _) -> !excludeGuids.contains(guid) }
            if (candidates.isEmpty()) return@withContext null

            val serviceCheckEnabled = settingsRepo.getBoolean("pref_service_check_enabled", false) &&
                customEndpointUrl.isNullOrBlank()
            val servicesList = if (serviceCheckEnabled) {
                com.kiktor.v2whitelist.core.model.servicecheck.ServiceCheckItem.parseList(
                    settingsRepo.getString("pref_service_check_items", "")
                )
            } else emptyList()

            val esapMode = when {
                !customEndpointUrl.isNullOrBlank() -> EsapMode.EXIT_NODE
                serviceCheckEnabled -> EsapMode.SERVICES
                else -> EsapMode.STANDARD
            }

            val vipSet = serverRepo.getVipServerGuids().toSet()
            val vipCandidates = candidates.filter { vipSet.contains(it.first) }
            val regularFiltered = candidates.filter { !vipSet.contains(it.first) }
            val esapCtx = EsapNetworkContext.fromInternetStatus(networkStatusProvider())
            val regularOrdered = esapManager?.rankCandidates(
                regularFiltered,
                esapCtx,
                esapMode,
                filterConfig.groupRegexMap
            ) ?: regularFiltered.shuffled()

            val xrayPath = settingsRepo.getString("xray_path")
                .takeIf { it.isNotBlank() && java.io.File(it).exists() }
            val v2wPath = settingsRepo.getString("v2w_scan_path")
                .takeIf { it.isNotBlank() && java.io.File(it).exists() }
            val endpointE2eCheck = settingsRepo.getBoolean("pref_endpoint_e2e_check_enabled", true)
            val speedCheckEnabled = settingsRepo.getBoolean("pref_speed_test_on_check", true)
            val minSpeedMbps = if (speedCheckEnabled) {
                (settingsRepo.getString("pref_min_speed_mbps", "1.0").toDoubleOrNull() ?: 1.0).coerceAtLeast(0.0)
            } else 0.0
            val speedTestBytes = settingsRepo.getInt("pref_speed_test_bytes", 2_000_000).let {
                if (it < 10_000) 2_000_000L else it.toLong()
            }
            val timeoutMs = settingsRepo.getInt("pref_speed_test_timeout_ms", 3000).let {
                if (it < 1000) 3000L else it.toLong()
            }
            val concurrency = settingsRepo.getInt("pref_verify_concurrency", 4).coerceIn(1, 6)
            val bindIface = resolveBindInterface()
            val useV2wCore = settingsRepo.getBoolean("pref_use_v2w_core", true)
            val v2wFullVerifyMode = settingsRepo.getBoolean("pref_v2w_full_verify_mode", true)
            val v2wSockets = settingsRepo.getInt("pref_v2w_core_sockets", 35).coerceIn(8, 20)
            val tcpPrecheckConcurrency = settingsRepo.getInt("pref_tcp_precheck_concurrency", 100).coerceIn(24, 60)
            val connCheckUrl = V2WCoreScanner.resolveGenerate204DestUrl(
                settingsRepo.getString("pref_conn_check_url", "")
            )

            // 1. Основной путь: быстрый потоковый поиск через v2w-core (Top Cache + ESAP)
            if (useV2wCore) {
                val v2wPool = buildList {
                    addAll(vipCandidates)
                    addAll(regularOrdered.take(200))
                }
                if (v2wPool.isNotEmpty()) {
                    GeekModeLogger.log("MultiTunnel", "Desktop standby search via v2w-core: ${v2wPool.size} candidates")
                    val v2wChannel = Channel<V2WScanCandidate>(Channel.UNLIMITED)
                    val winnerFound = java.util.concurrent.atomic.AtomicBoolean(false)
                    val winnerResult = CompletableDeferred<Pair<String, ProfileItem>?>()

                    val stratBucket = esapManager?.getStrategyBucket(esapCtx)
                    val scanJob = launch(Dispatchers.IO) {
                        try {
                            V2WCoreScanner.runStreamingScan(
                                servers = v2wPool,
                                customBinaryPath = v2wPath,
                                firstOnly = false,
                                concurrency = v2wSockets,
                                tcpConcurrency = tcpPrecheckConcurrency,
                                fullVerifyMode = v2wFullVerifyMode,
                                destUrl = connCheckUrl,
                                endpointUrl = customEndpointUrl,
                                endpointE2e = endpointE2eCheck,
                                serviceCheck = serviceCheckEnabled,
                                services = servicesList,
                                bindInterface = bindIface,
                                strategyPreferences = stratBucket?.first,
                                strategySnapshot = stratBucket?.second,
                                onStrategySnapshot = { snap -> esapManager?.recordStrategySnapshot(esapCtx, snap) },
                                onNodeHit = { guid, profile, delayMs, checkedByV2W ->
                                    v2wChannel.trySend(V2WScanCandidate(guid, profile, delayMs, checkedByV2W))
                                    winnerFound.get()
                                }
                            )
                        } finally {
                            v2wChannel.close()
                        }
                    }

                    val v2wWinner = try {
                        coroutineScope {
                            val workerCount = concurrency.coerceIn(1, 4)
                            val workers = (0 until workerCount).map {
                                launch(Dispatchers.IO) {
                                    for (cand in v2wChannel) {
                                        if (!isActive || winnerFound.get()) break
                                        val res = DesktopProfileVerifier.verifyProfile(
                                            profile = cand.profile,
                                            xrayBinaryPath = xrayPath,
                                            timeoutMs = timeoutMs,
                                            speedCheckEnabled = speedCheckEnabled && minSpeedMbps > 0.0,
                                            minSpeedMbps = minSpeedMbps,
                                            bytesToDownload = speedTestBytes,
                                            customEndpointUrl = customEndpointUrl,
                                            endpointE2eCheckEnabled = endpointE2eCheck,
                                            serviceCheckEnabled = serviceCheckEnabled,
                                            servicesToCheck = servicesList,
                                            speedOnlyMode = cand.checkedByV2W && v2wFullVerifyMode,
                                            preMeasuredLatencyMs = cand.delayMs,
                                            bindInterface = bindIface
                                        )
                                        if (res.success && winnerFound.compareAndSet(false, true)) {
                                            if (res.latencyMs > 0L) {
                                                onNodeVerified?.invoke(cand.guid, res.latencyMs)
                                            }
                                            winnerResult.complete(cand.guid to cand.profile)
                                            scanJob.cancel()
                                            v2wChannel.close()
                                            break
                                        }
                                    }
                                }
                            }
                            launch {
                                workers.joinAll()
                                if (!winnerResult.isCompleted) {
                                    winnerResult.complete(null)
                                }
                            }
                            winnerResult.await()
                        }
                    } finally {
                        scanJob.cancel()
                    }
                    if (v2wWinner != null) return@withContext v2wWinner
                }
                if (!settingsRepo.getBoolean("pref_use_fallback_scanner", true)) {
                    return@withContext null
                }
            }

            // 2. Fallback: TCP precheck + Xray-проверка
            val orderedCandidates = buildList {
                addAll(vipCandidates)
                addAll(regularOrdered.take(80))
            }

            val tcpReachable = coroutineScope {
                val semaphore = kotlinx.coroutines.sync.Semaphore(32)
                orderedCandidates.map { pair ->
                    async {
                        semaphore.acquire()
                        try {
                            val host = pair.second.server.orEmpty()
                            val port = pair.second.serverPort?.toIntOrNull() ?: 443
                            val ok = host.isNotBlank() &&
                                com.kiktor.v2whitelist.core.domain.ping.rawTcpPing(host, port, 1200L) >= 0L
                            if (ok) pair else null
                        } finally {
                            semaphore.release()
                        }
                    }
                }.awaitAll().filterNotNull()
            }
            if (tcpReachable.isEmpty()) return@withContext null

            val queue = Channel<Pair<String, ProfileItem>>(tcpReachable.size)
            tcpReachable.forEach { queue.trySend(it) }
            queue.close()

            val found = java.util.concurrent.atomic.AtomicBoolean(false)
            val result = CompletableDeferred<Pair<String, ProfileItem>?>()

            coroutineScope {
                val workerCount = concurrency.coerceIn(1, tcpReachable.size)
                val workers = (0 until workerCount).map {
                    launch(Dispatchers.IO) {
                        for ((guid, profile) in queue) {
                            if (!isActive || found.get()) break
                            val res = DesktopProfileVerifier.verifyProfile(
                                profile = profile,
                                xrayBinaryPath = xrayPath,
                                timeoutMs = timeoutMs,
                                speedCheckEnabled = speedCheckEnabled && minSpeedMbps > 0.0,
                                minSpeedMbps = minSpeedMbps,
                                bytesToDownload = speedTestBytes,
                                customEndpointUrl = customEndpointUrl,
                                endpointE2eCheckEnabled = endpointE2eCheck,
                                serviceCheckEnabled = serviceCheckEnabled,
                                servicesToCheck = servicesList,
                                bindInterface = bindIface
                            )
                            if (res.success && found.compareAndSet(false, true)) {
                                if (res.latencyMs > 0L) {
                                    onNodeVerified?.invoke(guid, res.latencyMs)
                                }
                                result.complete(guid to profile)
                                queue.close()
                                break
                            }
                        }
                    }
                }
                launch {
                    workers.joinAll()
                    if (!result.isCompleted) {
                        result.complete(null)
                    }
                }
                result.await().also {
                    workers.forEach { it.cancel() }
                }
            }
        }

    private fun buildSubNameMap(): Map<String, String> {
        val map = mutableMapOf<String, String>()
        for (sub in subscriptionsProvider()) {
            map[sub.id] = sub.name
            map[sub.name] = sub.name
            map["custom_sub_${sub.id}"] = sub.name
        }
        return map
    }

    private fun buildEsapSample(
        profile: ProfileItem,
        success: Boolean,
        latencyMs: Long?,
        speedMbps: Double?,
        subNameMap: Map<String, String>,
        regexMap: Map<String, String>,
        isExitNode: Boolean,
        serviceCheckCount: Int
    ): EsapServerSample {
        val sid = profile.subscriptionId.ifBlank { "__manual__" }
        val subName = subNameMap[profile.subscriptionId] ?: sid
        val tag = ServerTagResolver.resolveServerTag(profile.remarks, regexMap[profile.subscriptionId])
        val sni = EsapGradientRanker.extractNormalizedSni(profile)
        return EsapServerSample(
            subscriptionId = sid,
            subscriptionName = subName,
            tag = tag,
            sni = sni,
            alive = success,
            servicesChecked = 0,
            servicesPassed = 0,
            exitNodeChecked = false,
            exitNodeOk = false,
            speedMbps = speedMbps?.takeIf { it >= 0.0 },
            latencyMs = latencyMs?.takeIf { it > 0L }
        )
    }

    private fun flushSmartConnectEsap(
        samples: MutableMap<String, EsapServerSample>,
        networkContext: EsapNetworkContext,
        mode: EsapMode,
        allServers: List<Pair<String, ProfileItem>>,
        regexMap: Map<String, String>
    ) {
        if (samples.isEmpty()) return
        val batch = samples.values.toList()
        samples.clear()
        esapManager?.recordSmartConnectReport(
            samples = batch,
            networkContext = networkContext,
            mode = mode,
            serversForPrecompute = allServers,
            groupRegexMap = regexMap
        )
    }
}

