package com.kiktor.v2whitelist.handler

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.util.Log
import androidx.core.content.ContextCompat
import com.kiktor.v2whitelist.handler.GeekModeLogger
import com.kiktor.v2whitelist.AppConfig
import com.kiktor.v2whitelist.dto.ProfileItem
import com.kiktor.v2whitelist.dto.SubscriptionItem
import com.kiktor.v2whitelist.dto.SubscriptionCache
import com.kiktor.v2whitelist.enums.EConfigType
import com.kiktor.v2whitelist.handler.MmkvManager
import com.kiktor.v2whitelist.handler.AngConfigManager
import com.kiktor.v2whitelist.handler.V2rayConfigManager
import com.kiktor.v2whitelist.handler.V2RayNativeManager
import com.kiktor.v2whitelist.handler.V2RayServiceManager
import com.kiktor.v2whitelist.util.MessageUtil
import com.kiktor.v2whitelist.util.Utils
import com.kiktor.v2whitelist.R
import com.kiktor.v2whitelist.core.model.NetworkBindingRule
import com.kiktor.v2whitelist.ui.LocationFilterActivity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.Job
import kotlin.random.Random
import java.util.concurrent.atomic.AtomicBoolean
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import libv2ray.CoreCallbackHandler
import libv2ray.CoreController

class ScanningStateHolder {
    private val activeInProcess = AtomicBoolean(false)
    private val tokenSeq = java.util.concurrent.atomic.AtomicLong(0L)
    private val ownerToken = java.util.concurrent.atomic.AtomicLong(0L)
    private val _flow = MutableStateFlow(false)
    val flow: StateFlow<Boolean> = _flow.asStateFlow()

    fun get(): Boolean {
        if (activeInProcess.get()) return true
        val isScanning = MmkvManager.decodeSettingsBool(AppConfig.PREF_IS_SCANNING, false)
        if (!isScanning) return false
        val startTime = MmkvManager.decodeSettingsLong("pref_scanning_start_time", 0L)
        if (startTime > 0 && System.currentTimeMillis() - startTime > 90_000L) {
            // Защита от зависшего лока (процесс был убит или упал во время сканирования)
            set(false)
            return false
        }
        return true
    }
    fun touch() {
        if (activeInProcess.get() || MmkvManager.decodeSettingsBool(AppConfig.PREF_IS_SCANNING, false)) {
            MmkvManager.encodeSettings("pref_scanning_start_time", System.currentTimeMillis())
        }
    }
    fun set(value: Boolean) {
        if (!value) {
            ownerToken.set(0L)
        }
        activeInProcess.set(value)
        _flow.value = value
        MmkvManager.encodeSettings(AppConfig.PREF_IS_SCANNING, value)
        if (value) {
            MmkvManager.encodeSettings("pref_scanning_start_time", System.currentTimeMillis())
        } else {
            MmkvManager.encodeSettings("pref_scanning_start_time", 0L)
        }
    }
    fun acquireToken(): Long {
        synchronized(this) {
            if (get()) return 0L
            val token = tokenSeq.incrementAndGet()
            ownerToken.set(token)
            activeInProcess.set(true)
            _flow.value = true
            MmkvManager.encodeSettings(AppConfig.PREF_IS_SCANNING, true)
            MmkvManager.encodeSettings("pref_scanning_start_time", System.currentTimeMillis())
            return token
        }
    }
    fun releaseToken(token: Long): Boolean {
        synchronized(this) {
            if (token <= 0L || !ownerToken.compareAndSet(token, 0L)) {
                return false
            }
            activeInProcess.set(false)
            _flow.value = false
            MmkvManager.encodeSettings(AppConfig.PREF_IS_SCANNING, false)
            MmkvManager.encodeSettings("pref_scanning_start_time", 0L)
            return true
        }
    }
    fun forceReset() {
        synchronized(this) {
            set(false)
        }
    }
    fun compareAndSet(expect: Boolean, update: Boolean): Boolean {
        synchronized(this) {
            val current = get()
            if (current == expect) {
                set(update)
                return true
            }
            return false
        }
    }
}

object SmartConnectManager {
    private const val PREF_SERVER_SWITCH_COOLDOWN = "pref_server_switch_cooldown"

    val isScanning = ScanningStateHolder()
    private val vipFailCounters = java.util.concurrent.ConcurrentHashMap<String, Int>()

    val switchCooldown = com.kiktor.v2whitelist.core.domain.failover.ServerSwitchCooldown(
        readExternalSnapshot = {
            runCatching {
                com.kiktor.v2whitelist.core.domain.failover.ServerSwitchCooldown.decodeSnapshot(
                    MmkvManager.decodeSettingsString(PREF_SERVER_SWITCH_COOLDOWN)
                )
            }.getOrDefault(emptyMap())
        },
        writeExternalSnapshot = { snapshot ->
            runCatching {
                MmkvManager.encodeSettings(
                    PREF_SERVER_SWITCH_COOLDOWN,
                    com.kiktor.v2whitelist.core.domain.failover.ServerSwitchCooldown.encodeSnapshot(snapshot)
                )
            }
        }
    )

    suspend fun markServerFailed(guid: String) {
        if (guid.isBlank()) return
        switchCooldown.markFailure(guid)
        vipFailCounters.remove(guid)
        runCatching { MmkvManager.removeVipServer(guid) }
    }

    private fun sendStatus(context: Context, status: String) {
        isScanning.touch()
        MessageUtil.sendMsg2UI(context, AppConfig.MSG_UI_STATUS_UPDATE, status)
        // Если идёт поиск — обновляем текст уведомления (беззвучно)
        if (isScanning.get()) {
            NotificationManager.updateScanningNotification(context, status)
        }
    }


    private fun loadCustomSubs(): List<com.kiktor.v2whitelist.core.subscription.model.CustomSubData> {
        val json = MmkvManager.decodeSettingsString(AppConfig.PREF_CUSTOM_SUB_URLS)
        if (json.isNullOrEmpty()) return emptyList()
        return try {
            com.kiktor.v2whitelist.util.JsonUtil.fromJson(json, Array<com.kiktor.v2whitelist.core.subscription.model.CustomSubData>::class.java)?.toList() ?: emptyList()
        } catch (e: Exception) {
            emptyList()
        }
    }



    fun filterServerPairs(
        candidates: List<Pair<String, ProfileItem>>, 
        excludeGuid: String? = null,
        filterByScenario: Boolean = true,
        overrideInternetStatus: Int? = null
    ): List<Pair<String, ProfileItem>> {
        val disabledSubIds = loadCustomSubs().filter { !it.enabled }.map { "custom_sub_${it.id}" }.toSet()
        
        val filterModeStr = MmkvManager.decodeSettingsString(
            AppConfig.PREF_LOCATION_FILTER_MODE,
            AppConfig.LOCATION_FILTER_MODE_EXCLUDE
        ) ?: AppConfig.LOCATION_FILTER_MODE_EXCLUDE
        val locationMode = com.kiktor.v2whitelist.core.domain.selector.LocationFilterMode.fromString(filterModeStr)

        val filterSet = MmkvManager.decodeSettingsStringSet(AppConfig.PREF_LOCATION_FILTER_SET)
            ?: com.kiktor.v2whitelist.ui.LocationFilterActivity.getDefaultFilterSet()
            
        val groupRegexMap = com.kiktor.v2whitelist.ui.LocationFilterActivity.getGroupRegexMap()
        val filterInsecure = MmkvManager.decodeSettingsBool(AppConfig.PREF_FILTER_INSECURE_PROFILES, true)

        val scenario = SubscriptionHelper.getCurrentScenario()

        val internetStatus = overrideInternetStatus ?: NetworkManager.checkInternetStatus()
        val subScenariosMap = SubscriptionHelper.getSubScenariosMap()

        val config = com.kiktor.v2whitelist.core.domain.selector.SmartServerFilterConfig(
            excludeGuid = excludeGuid,
            disabledSubscriptionIds = disabledSubIds,
            filterInsecure = filterInsecure,
            locationFilterMode = locationMode,
            locationFilterSet = filterSet,
            groupRegexMap = groupRegexMap,
            appScenario = scenario,
            internetStatus = internetStatus,
            subscriptionScenariosMap = subScenariosMap,
            filterByScenario = filterByScenario
        )

        return com.kiktor.v2whitelist.core.domain.selector.SmartServerSelector.filterServerPairs(candidates, config)
    }

    fun filterServers(
        allServers: List<String>,
        excludeGuid: String? = null,
        filterByScenario: Boolean = true,
        overrideInternetStatus: Int? = null
    ): List<Pair<String, ProfileItem>> {
        val candidates = allServers.mapNotNull { guid ->
            val profile = MmkvManager.decodeServerConfig(guid)
            if (profile != null && !com.kiktor.v2whitelist.core.model.PersonalServersConfig.isPersonalServer(profile.subscriptionId)) {
                guid to profile
            } else null
        }
        return filterServerPairs(candidates, excludeGuid, filterByScenario, overrideInternetStatus)
    }

    /**
     * Прямое мгновенное подключение к конкретному серверу (например, из экрана Личных серверов).
     */
    suspend fun connectDirectlyTo(context: Context, guid: String): Boolean = withContext(Dispatchers.IO) {
        val profile = MmkvManager.decodeServerConfig(guid) ?: return@withContext false
        sendStatus(context, context.getString(R.string.status_connecting_to, profile.remarks))
        connectToBest(context, Triple(guid, profile, 0L), isStartup = false)
        NotificationManager.cancelFailoverNotification()
        return@withContext true
    }

    fun cleanVipCacheForFilter() {
        val allServers = MmkvManager.decodeServerList().toSet()
        val currentVipGuids = MmkvManager.getVipCache()
        for (guid in currentVipGuids) {
            if (!allServers.contains(guid)) {
                MmkvManager.removeVipServer(guid)
                vipFailCounters.remove(guid)
            }
        }
        val currentSelected = MmkvManager.getSelectServer()
        if (currentSelected != null && currentSelected.isNotEmpty() && !allServers.contains(currentSelected)) {
            MmkvManager.setSelectServer("")
        }
    }




    private fun recordVipFailure(guid: String, remarks: String) {
        val fails = (vipFailCounters[guid] ?: 0) + 1
        vipFailCounters[guid] = fails
        if (fails >= 3) {
            GeekModeLogger.log("SmartConnect", "Top Cache: server $remarks ($guid) failed check 3 times ($fails/3), removing")
            MmkvManager.removeVipServer(guid)
            vipFailCounters.remove(guid)
        } else {
            GeekModeLogger.log("SmartConnect", "Top Cache: server $remarks ($guid) temporarily failed check ($fails/3), keeping in Top")
        }
    }

    const val SUBSCRIPTION_ID = "v2whitelist_hardcoded_sub"
    const val UPDATE_INTERVAL_MS = 60 * 60 * 1000L // 1 hour



    /**
     * Быстрый путь (Fast Path): проверяем серверы из Топ-кэша.
     */
    private suspend fun checkVipCacheAndConnect(
        context: Context,
        isStartup: Boolean = false,
        excludeGuid: String? = null,
        networkContext: com.kiktor.v2whitelist.core.domain.esap.EsapNetworkContext? = null,
        internetStatus: Int? = null,
        useSwitchCooldown: Boolean = false,
        allowCooledFallback: Boolean = true,
        scanToken: Long = 0L
    ): Boolean {
        val vipGuids = MmkvManager.getVipCache()
        if (vipGuids.isEmpty()) return false

        val resolvedCtx = networkContext ?: AndroidEsapManager.resolveNetworkContext(internetStatus)
        val resolvedNetStatus = internetStatus ?: if (resolvedCtx == com.kiktor.v2whitelist.core.domain.esap.EsapNetworkContext.WHITELIST) 1 else 0
        GeekModeLogger.log("SmartConnect", "Top Cache: checking ${vipGuids.size} servers (esap=$resolvedCtx)")
        
        val vipCandidates = mutableListOf<Pair<String, ProfileItem>>()
        val invalidGuids = mutableListOf<String>()
        for (guid in vipGuids) {
            val profile = MmkvManager.decodeServerConfig(guid)
            if (profile != null) {
                vipCandidates.add(Pair(guid, profile))
            } else {
                invalidGuids.add(guid)
            }
        }
        
        invalidGuids.forEach { MmkvManager.removeVipServer(it) }
        
        val rawFilteredVip = filterServerPairs(
            vipCandidates,
            excludeGuid = excludeGuid,
            overrideInternetStatus = resolvedNetStatus
        )
        val filteredVipCandidates = if (useSwitchCooldown) {
            val (freshVip, cooledVip) = switchCooldown.partitionWithFallback(
                candidates = rawFilteredVip,
                guidSelector = { it.first },
                hardExcludeGuids = setOfNotNull(excludeGuid)
            )
            when {
                freshVip.isNotEmpty() -> freshVip
                allowCooledFallback -> cooledVip
                else -> emptyList()
            }
        } else {
            rawFilteredVip
        }
        if (filteredVipCandidates.isEmpty()) {
            GeekModeLogger.log("SmartConnect", "Top Cache: no Top servers match current filters")
            return false
        }
        
        sendStatus(context, context.getString(R.string.status_checking_vip_servers))

        if (MmkvManager.isV2wCoreEnabled()) {
            val rejectedGuids = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
            val v2wSuccess = V2WScannerEngine.runV2WCoreScan(
                context = context,
                servers = filteredVipCandidates,
                isStartup = isStartup,
                internetStatus = resolvedNetStatus,
                sendStatus = { status -> sendStatus(context, status) },
                connectToBest = { best, startup ->
                    connectToBest(context, best, startup, isFromVipCache = true, networkContext = resolvedCtx, scanToken = scanToken)
                },
                showInitStatus = false,
                showNoServersStatus = false,
                cacheLeftovers = false,
                onCandidateConnected = { guid, _ -> vipFailCounters[guid] = 0 },
                onCandidateRejected = { guid, profile ->
                    if (rejectedGuids.add(guid)) {
                        recordVipFailure(guid, profile.remarks)
                    }
                }
            )
            if (v2wSuccess) {
                return true
            }
            if (kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]?.isActive != false &&
                NetworkManager.checkInternetStatus() != 2
            ) {
                for ((guid, profile) in filteredVipCandidates) {
                    if (rejectedGuids.add(guid)) {
                        recordVipFailure(guid, profile.remarks)
                    }
                }
            }
            GeekModeLogger.log("SmartConnect", "Top Cache: v2w-core found no working servers in Top cache")
            return false
        }
        
        val results = NodeTesterManager.testServers(context, filteredVipCandidates)
        val profileCheckEnabled = MmkvManager.decodeSettingsBool(AppConfig.PREF_PROFILE_CHECK_ENABLED, true)
        
        val validResults = results.filter { it.third < Long.MAX_VALUE }
        
        if (profileCheckEnabled) {
            for (candidate in validResults) {
                if (NodeTesterManager.verifyProfile(context, candidate.first)) {
                    vipFailCounters[candidate.first] = 0
                    connectToBest(context, candidate, isStartup, isFromVipCache = true, networkContext = resolvedCtx, scanToken = scanToken)
                    val leftovers = validResults.filter { it.first != candidate.first }
                    if (leftovers.isNotEmpty()) {
                        NodeTesterManager.verifyAndCacheLeftovers(context.applicationContext, leftovers)
                    }
                    return true
                } else {
                    recordVipFailure(candidate.first, candidate.second.remarks)
                }
            }
        } else {
            val candidate = validResults.firstOrNull()
            if (candidate != null) {
                vipFailCounters[candidate.first] = 0
                connectToBest(context, candidate, isStartup, isFromVipCache = true, networkContext = resolvedCtx, scanToken = scanToken)
                val leftovers = validResults.filter { it.first != candidate.first }
                if (leftovers.isNotEmpty()) {
                    NodeTesterManager.verifyAndCacheLeftovers(context.applicationContext, leftovers)
                }
                return true
            }
        }
        
        GeekModeLogger.log("SmartConnect", "Top Cache: all valid servers failed")
        return false
    }

    

    private suspend fun connectToBest(
        context: Context,
        best: Triple<String, ProfileItem, Long>,
        isStartup: Boolean = false,
        isFromVipCache: Boolean = false,
        networkContext: com.kiktor.v2whitelist.core.domain.esap.EsapNetworkContext = AndroidEsapManager.resolveNetworkContext(),
        scanToken: Long = 0L
    ) {
        val subId = best.second.subscriptionId
        val esapCtx = networkContext
        val esapMode = AndroidEsapManager.resolveCurrentMode()
        val svcCount = if (esapMode == com.kiktor.v2whitelist.core.domain.esap.EsapMode.SERVICES) {
            ServiceCheckManager.loadServices().count { it.enabled }
        } else 0
        AndroidEsapManager.recordSmartConnectCandidate(
            guid = best.first,
            profile = best.second,
            alive = true,
            latencyMs = best.third,
            isExitNode = esapMode == com.kiktor.v2whitelist.core.domain.esap.EsapMode.EXIT_NODE,
            serviceCount = svcCount
        )
        AndroidEsapManager.flushSmartConnectReport(context, esapCtx, esapMode)

        val subName = if (subId.isNotEmpty()) MmkvManager.decodeSubscription(subId)?.remarks?.takeIf { it.isNotBlank() } else null
        val subSuffix = if (subName != null) " [$subName]" else ""
        val displayName = "${best.second.remarks}$subSuffix"
        GeekModeLogger.log("SmartConnect", "Smart Connect: Selected $displayName (${best.third}ms)")
        if (isFromVipCache) {
            sendStatus(context, context.getString(R.string.status_using_cached_server, displayName))
        } else {
            sendStatus(context, context.getString(R.string.status_connecting_to, displayName))
        }
        MmkvManager.setSelectServer(best.first)

        MmkvManager.addVipServer(best.first)
        MmkvManager.saveLastConnectedServer(best.first)
        GeekModeLogger.log("SmartConnect", "SmartConnect: server ${best.second.remarks} saved to top cache")

        // Завершаем фазу сканирования до запуска/переключения сервиса, чтобы MSG_STATE_START_SUCCESS
        // сразу переключил главный экран в статус "Подключено" (освобождаем только свой токен)
        if (scanToken > 0L) {
            isScanning.releaseToken(scanToken)
        }
        NotificationManager.cancelScanningNotification(context)

        val isRunning = V2RayServiceManager.isRunning() || V2RayServiceManager.isKillswitchHoldActive()
        if (isRunning) {
            MessageUtil.sendMsg2Service(context, AppConfig.MSG_STATE_SWITCH_SERVER, "")
        } else {
            withContext(Dispatchers.Main) {
                V2RayServiceManager.startVService(context.applicationContext)
            }
        }
        
        if (isStartup) {
            val isAutoUpdateEnabled = MmkvManager.decodeSettingsBool(AppConfig.SUBSCRIPTION_AUTO_UPDATE, true)
            if (isAutoUpdateEnabled) {
                val allSubs = MmkvManager.decodeSubscriptions()
                val regularEnabledSubs = allSubs.filter {
                    it.subscription.enabled &&
                        !com.kiktor.v2whitelist.core.model.PersonalServersConfig.isPersonalServer(it.guid)
                }
                if (regularEnabledSubs.isNotEmpty()) {
                    val oldestUpdate = regularEnabledSubs.minOfOrNull { it.subscription.lastUpdated } ?: 0L
                    val intervalMins = MmkvManager.decodeSettingsString(
                        AppConfig.SUBSCRIPTION_AUTO_UPDATE_INTERVAL,
                        AppConfig.SUBSCRIPTION_DEFAULT_UPDATE_INTERVAL
                    )?.toLongOrNull()?.coerceAtLeast(15L) ?: 30L
                    val intervalMs = intervalMins * 60_000L

                    if (System.currentTimeMillis() - oldestUpdate >= intervalMs) {
                        // Не дёргаем обновление во время установки соединения (особенно на БС):
                        // ждём стабилизации VPN-туннеля и запускаем тихий фоновый воркер WorkManager.
                        CoroutineScope(Dispatchers.IO + kotlinx.coroutines.SupervisorJob()).launch {
                            try {
                                delay(12_000L)
                                if (!V2RayServiceManager.isRunning()) {
                                    return@launch
                                }
                                GeekModeLogger.log(
                                    "SmartConnect",
                                    "VPN активен: запуск отложенного фонового обновления подписок через SubscriptionUpdaterWorker"
                                )
                                SubscriptionHelper.syncRemoteDefaultsIfDue(context.applicationContext)
                                com.kiktor.v2whitelist.service.SubscriptionUpdaterWorker.runOnce(context.applicationContext)
                            } catch (e: Exception) {
                                GeekModeLogger.log("SmartConnect", "smartConnect: deferred worker trigger failed: $e")
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * Logic for "Smart Connect" - filter, sort by RealPing, and connect to best.
     */
    suspend fun smartConnect(context: Context): Boolean = withContext(Dispatchers.IO) {
        val scanToken = isScanning.acquireToken()
        if (scanToken <= 0L) {
            GeekModeLogger.log("SmartConnect", "smartConnect: already scanning, ignoring duplicate call")
            return@withContext false
        }
        val testingMsg = context.getString(R.string.status_testing_servers)
        NotificationManager.showScanningNotification(context, testingMsg)
        sendStatus(context, testingMsg)
        var activeEsapCtx = AndroidEsapManager.resolveNetworkContext()
        var activeEsapMode = AndroidEsapManager.resolveCurrentMode()
        try {
            PersonalServersManager.sanitizeExitNode()
            // Ждем появления интернета (dzen.ru) перед тем, как трогать кэш и удалять мертвые серверы
            NetworkManager.waitForInternet(context)

            // ── Приоритет личных серверов (Personal Servers) ──────────────────────────
            val personalConfig = PersonalServersManager.getConfig()
            if (personalConfig.enabled) {
                val personalCandidates = PersonalServersManager.getPersonalServers()
                val isWifi = NetworkManager.isWifiActive(context)
                val isCellular = NetworkManager.isCellularActive(context)
                val isBsJamming = NetworkManager.checkInternetStatus() == 1

                val decision = com.kiktor.v2whitelist.core.domain.personal.PersonalServerEvaluator.evaluate(
                    config = personalConfig,
                    isWifi = isWifi,
                    isCellular = isCellular,
                    isBsJamming = isBsJamming,
                    allPersonalCandidates = personalCandidates
                )

                when (decision) {
                    is com.kiktor.v2whitelist.core.domain.personal.PersonalConnectDecision.ConnectPersonalDirect -> {
                        GeekModeLogger.log("SmartConnect", "PersonalServers: Direct connect to ${decision.profile.remarks}")
                        sendStatus(context, context.getString(R.string.status_connecting_to, decision.profile.remarks))
                        connectToBest(context, Triple(decision.guid, decision.profile, 0L), isStartup = true, scanToken = scanToken)
                        NotificationManager.cancelFailoverNotification()
                        return@withContext true
                    }
                    is com.kiktor.v2whitelist.core.domain.personal.PersonalConnectDecision.ScanPersonalPool -> {
                        GeekModeLogger.log("SmartConnect", "PersonalServers: Scanning personal pool of ${decision.candidates.size} servers")
                        sendStatus(context, context.getString(R.string.status_personal_scanning))
                        val results = NodeTesterManager.testServers(
                            context,
                            decision.candidates,
                            totalTimeoutMs = 10000L,
                            perServerTimeoutMs = 4000L
                        )
                        val valid = results.filter { it.third < Long.MAX_VALUE }
                        val bestPersonal = valid.firstOrNull()
                        if (bestPersonal != null) {
                            GeekModeLogger.log("SmartConnect", "PersonalServers: Found working personal server: ${bestPersonal.second.remarks}")
                            connectToBest(context, bestPersonal, isStartup = true, scanToken = scanToken)
                            NotificationManager.cancelFailoverNotification()
                            return@withContext true
                        }
                        GeekModeLogger.log("SmartConnect", "PersonalServers: All personal servers failed")
                        if (!personalConfig.fallbackToPublicOnFailure) {
                            sendStatus(context, context.getString(R.string.status_personal_all_failed))
                            return@withContext false
                        }
                        sendStatus(context, context.getString(R.string.status_personal_failed_fallback))
                        // Продолжаем к публичному пулу ниже
                    }
                    is com.kiktor.v2whitelist.core.domain.personal.PersonalConnectDecision.DirectNoVpn -> {
                        GeekModeLogger.log("SmartConnect", "PersonalServers: Rule specifies DirectNoVpn")
                        return@withContext false
                    }
                    is com.kiktor.v2whitelist.core.domain.personal.PersonalConnectDecision.UsePublicSubscriptions -> {
                        GeekModeLogger.log("SmartConnect", "PersonalServers: ${decision.reason}")
                        // Продолжаем к публичному пулу ниже
                    }
                }
            }

            // Проверяем состояние интернета до VIP-кэша, чтобы и Fast Path знал актуальный БС/ЧС контекст
            val internetStatus = NetworkManager.checkInternetStatus()
            val esapCtx = AndroidEsapManager.resolveNetworkContext(internetStatus)
            val esapMode = AndroidEsapManager.resolveCurrentMode()
            activeEsapCtx = esapCtx
            activeEsapMode = esapMode

            // ── Быстрый путь: кэш проверенных VIP-серверов ──────────────────────────────
            if (checkVipCacheAndConnect(context, isStartup = true, networkContext = esapCtx, internetStatus = internetStatus, scanToken = scanToken)) {
                NotificationManager.cancelFailoverNotification()
                return@withContext true
            }

            // ── Полный SmartConnect ────────────────────────────────────────────────
            when (internetStatus) {
                0 -> {
                    GeekModeLogger.log("SmartConnect", "SmartConnect: internet is available")
                    sendStatus(context, context.getString(R.string.status_testing_servers))
                }
                1 -> {
                    GeekModeLogger.log("SmartConnect", "SmartConnect: internet is jammed (only local resources available)")
                    sendStatus(context, context.getString(R.string.status_jamming_detected))
                }
                else -> {
                    GeekModeLogger.log("SmartConnect", "SmartConnect: no internet connection")
                    sendStatus(context, context.getString(R.string.status_no_internet))
                }
            }

            SubscriptionHelper.checkAndSetupSubscription(context)
            val allServers = MmkvManager.decodeServerList()
            AndroidEsapManager.startSmartConnectBatch()
            val filteredServers = AndroidEsapManager.rankCandidates(
                context = context,
                candidates = filterServers(allServers, overrideInternetStatus = internetStatus),
                networkContext = esapCtx,
                mode = esapMode
            )

            if (filteredServers.isEmpty()) {
                GeekModeLogger.log("SmartConnect", "No servers found in hardcoded subscription")
                sendStatus(context, context.getString(R.string.status_no_servers))
                return@withContext false
            }

            if (MmkvManager.isV2wCoreEnabled()) {
                val v2wSuccess = V2WScannerEngine.runV2WCoreScan(
                    context,
                    filteredServers,
                    isStartup = true,
                    internetStatus = internetStatus,
                    sendStatus = { status -> sendStatus(context, status) },
                    connectToBest = { candidate, startup -> connectToBest(context, candidate, startup, networkContext = esapCtx, scanToken = scanToken) }
                )
                if (v2wSuccess) {
                    return@withContext true
                }
                if (!MmkvManager.isV2wFallbackEnabled()) {
                    return@withContext false
                }
                GeekModeLogger.log("SmartConnect", "v2w-core found no working servers, falling back to classic scanner")
                sendStatus(context, context.getString(R.string.status_v2w_fallback_to_classic))
                delay(1000)
            }

            val chunkedServers = buildProportionalChunks(filteredServers)
            var best: Triple<String, ProfileItem, Long>? = null
            val profileCheckEnabled = MmkvManager.decodeSettingsBool(AppConfig.PREF_PROFILE_CHECK_ENABLED, true)

            for ((index, chunk) in chunkedServers.withIndex()) {
                GeekModeLogger.log("SmartConnect", "Starting Smart Connect for chunk ${index + 1}/${chunkedServers.size} (${chunk.size} servers)")
                // Обновляем статус "тестируем" только если интернет в норме.
                // При "глушат" (1) и "нет интернета" (2) строки уже говорят "ищём серверы" —
                // перезаписывать их бессмысленно, иначе пользователь не увидит важный контекст.
                if (internetStatus == 0) {
                    sendStatus(context, context.getString(R.string.status_testing_servers))
                }

                val results = NodeTesterManager.testServers(context, chunk)

                if (profileCheckEnabled) {
                    for (candidate in results.filter { it.third < Long.MAX_VALUE }) {
                        if (NodeTesterManager.verifyProfile(context, candidate.first, showStatus = (internetStatus == 0))) {
                            best = candidate
                            break
                        } else {
                            val outcome = AndroidEsapManager.consumeVerifyOutcome(candidate.first)
                            AndroidEsapManager.recordSmartConnectCandidate(
                                guid = candidate.first,
                                profile = candidate.second,
                                alive = outcome?.first ?: false,
                                latencyMs = outcome?.second ?: candidate.third.takeIf { it < Long.MAX_VALUE },
                                isExitNode = esapMode == com.kiktor.v2whitelist.core.domain.esap.EsapMode.EXIT_NODE
                            )
                            if (internetStatus == 0) {
                                sendStatus(context, context.getString(R.string.status_profile_check_failed))
                            }
                        }
                    }
                } else {
                    best = results.firstOrNull { it.third < Long.MAX_VALUE }
                }

                if (best != null) {
                    val leftovers = results.filter { it.first != best.first && it.third < Long.MAX_VALUE }
                    if (leftovers.isNotEmpty()) {
                        NodeTesterManager.verifyAndCacheLeftovers(context.applicationContext, leftovers)
                    }
                    break // Found a working server, stop testing other chunks
                }
                GeekModeLogger.log("SmartConnect", "No working server found in chunk ${index + 1}, moving to next chunk...")
            }

            if (best != null) {
                connectToBest(context, best, isStartup = true, networkContext = esapCtx, scanToken = scanToken)
                NotificationManager.cancelFailoverNotification()
                return@withContext true
            }

            val customEndpointEnabled = MmkvManager.decodeSettingsBool(AppConfig.PREF_CUSTOM_ENDPOINT_ENABLED, false)
            val endpointUrl = MmkvManager.decodeSettingsString(AppConfig.PREF_CUSTOM_ENDPOINT_URL)
            if (customEndpointEnabled && !endpointUrl.isNullOrBlank() && filteredServers.isNotEmpty()) {
                val testCandidate = filteredServers.first()
                val worksDirectly = NodeTesterManager.verifyProfile(context, testCandidate.first, showStatus = false, ignoreCustomEndpoint = true)
                if (worksDirectly) {
                    val endpointProfile = AngConfigManager.identifyConfigType(endpointUrl)
                    val endpointName = endpointProfile?.remarks?.takeIf { it.isNotBlank() } ?: "Конечный узел"
                    GeekModeLogger.log("SmartConnect", "⚠️ Servers work directly, but Custom Endpoint ($endpointName) is DOWN!")
                    sendStatus(context, "⚠️ Конечный узел ($endpointName) не отвечает")
                    return@withContext false
                }
            }

            GeekModeLogger.log("SmartConnect", "No working server found after checking all chunks")
            sendStatus(context, context.getString(R.string.status_no_servers))
            return@withContext false
        } finally {
            AndroidEsapManager.flushSmartConnectReport(context, activeEsapCtx, activeEsapMode)
            if (isScanning.releaseToken(scanToken)) {
                NotificationManager.cancelScanningNotification(context)
            }
        }
    }

    /**
     * Switches to the next best server.
     */
    suspend fun switchServer(
        context: Context,
        networkContext: com.kiktor.v2whitelist.core.domain.esap.EsapNetworkContext? = null,
        isFailover: Boolean = false
    ): Boolean = withContext(Dispatchers.IO) {
        val scanToken = isScanning.acquireToken()
        if (scanToken <= 0L) {
            GeekModeLogger.log("SmartConnect", "switchServer: already scanning, ignoring duplicate call")
            return@withContext false
        }
        val switchingMsg = context.getString(R.string.status_switching_server)
        var activeEsapCtx = AndroidEsapManager.resolveNetworkContext()
        var activeEsapMode = AndroidEsapManager.resolveCurrentMode()
        try {
            PersonalServersManager.sanitizeExitNode()
            val currentGuid = MmkvManager.getSelectServer()
            val currentProfile = currentGuid?.let { MmkvManager.decodeServerConfig(it) }
            val isCurrentPersonal = currentProfile != null && com.kiktor.v2whitelist.core.model.PersonalServersConfig.isPersonalServer(currentProfile.subscriptionId)

            if (!isCurrentPersonal && AndroidMultiTunnelManager.isActive()) {
                val instantSlot = AndroidMultiTunnelManager.tryInstantFailover(if (isFailover) "failover" else "manual_switch")
                if (instantSlot != null) {
                    GeekModeLogger.log("MultiTunnel", "Manual instant switch -> ${instantSlot.chainTag} (${instantSlot.serverRemarks})")
                    AndroidEsapManager.onSessionEnded(context, endedByFailure = isFailover)
                    sendStatus(context, context.getString(R.string.status_connecting_to, instantSlot.serverRemarks))
                    V2RayServiceManager.updateActiveServerForMultiTunnel(instantSlot.serverGuid)
                    NotificationManager.cancelFailoverNotification()
                    return@withContext true
                }
            } else if (!isCurrentPersonal && V2RayServiceManager.isRunning() && AndroidMultiTunnelManager.hasReadyStandbyCrossProcess()) {
                val switchedViaIpc = requestMultiTunnelSwitchViaIpc(context)
                if (switchedViaIpc) {
                    val newGuid = MmkvManager.getSelectServer()
                    val newRemarks = newGuid?.let { MmkvManager.decodeServerConfig(it)?.remarks }.orEmpty()
                    GeekModeLogger.log("MultiTunnel", "Manual IPC instant switch succeeded -> $newRemarks")
                    if (newRemarks.isNotBlank()) {
                        sendStatus(context, context.getString(R.string.status_connecting_to, newRemarks))
                    }
                    NotificationManager.cancelFailoverNotification()
                    return@withContext true
                }
            }

            if (!isCurrentPersonal && !currentGuid.isNullOrBlank()) {
                if (isFailover) {
                    markServerFailed(currentGuid)
                } else {
                    switchCooldown.markManualSwitch(currentGuid)
                }
            }

            NotificationManager.showScanningNotification(context, switchingMsg)
            sendStatus(context, switchingMsg)

            // В обычном режиме само приложение уже исключено через addDisallowedApplication(selfPackageName),
            // поэтому сканируем в фоне без остановки активного VPN (hot-swap после выбора нового узла).
            // Останавливаем VPN до сканирования только при Android Lockdown без Killswitch.
            val isLockdown = MmkvManager.decodeSettingsBool(AppConfig.PREF_VPN_LOCKDOWN_ACTIVE, false)
            val isKillswitch = MmkvManager.decodeSettingsBool(AppConfig.PREF_VPN_KILLSWITCH, false)
            if (isLockdown && !isKillswitch && V2RayServiceManager.isRunning()) {
                GeekModeLogger.log("SmartConnect", "switchServer: stopping Lockdown VPN before scanning")
                V2RayServiceManager.stopVService(context.applicationContext)
                delay(300L)
            }

            // ── Учет правил сети и приоритета серверов при смене сервера ────────────────
            val personalConfig = PersonalServersManager.getConfig()
            val isWifi = NetworkManager.isWifiActive(context)
            val currentRule = if (isWifi) personalConfig.wifiRule else personalConfig.cellularRule

            // Переключаемся среди личных серверов если:
            // 1) Личные сервера включены
            // 2) Текущий сервер является личным (пользователь хочет следующий личный узел!),
            //    ЛИБО правило сети разрешает/требует использовать личные серверы
            val shouldSwitchPersonal = personalConfig.enabled &&
                (isCurrentPersonal || (currentRule != NetworkBindingRule.USE_PUBLIC_SUBS &&
                    (currentRule == NetworkBindingRule.USE_PERSONAL_AUTO || currentRule == NetworkBindingRule.USE_PERSONAL_SELECTED)))

            if (shouldSwitchPersonal) {
                val personalCandidates = PersonalServersManager.getPersonalServers()
                val otherPersonalCandidates = personalCandidates.filter { it.first != currentGuid }

                if (otherPersonalCandidates.isNotEmpty()) {
                    GeekModeLogger.log("SmartConnect", "switchServer: Switching among ${otherPersonalCandidates.size} personal servers")
                    sendStatus(context, context.getString(R.string.status_personal_scanning))

                    val results = NodeTesterManager.testServers(
                        context,
                        otherPersonalCandidates,
                        totalTimeoutMs = 10000L,
                        perServerTimeoutMs = 4000L
                    )
                    val valid = results.filter { it.third < Long.MAX_VALUE }
                    val profileCheckEnabled = MmkvManager.decodeSettingsBool(AppConfig.PREF_PROFILE_CHECK_ENABLED, true)

                    var bestPersonal: Triple<String, ProfileItem, Long>? = null
                    if (profileCheckEnabled) {
                        for (candidate in valid) {
                            if (NodeTesterManager.verifyProfile(context, candidate.first)) {
                                bestPersonal = candidate
                                break
                            }
                        }
                    } else {
                        bestPersonal = valid.firstOrNull()
                    }

                    if (bestPersonal != null) {
                        GeekModeLogger.log("SmartConnect", "PersonalServers: Switched to next personal server: ${bestPersonal.second.remarks}")
                        PersonalServersManager.setSelectedServer(bestPersonal.first)
                        connectToBest(context, bestPersonal, isStartup = false, scanToken = scanToken)
                        NotificationManager.cancelFailoverNotification()
                        return@withContext true
                    }
                }

                // Если других доверенных серверов нет (или они не ответили), проверяем текущий доверенный сервер:
                // если он жив, НЕ переключаемся на публичные подписки!
                if (isCurrentPersonal && currentGuid != null && currentProfile != null) {
                    val currentAlive = NodeTesterManager.verifyProfile(context, currentGuid, showStatus = false)
                    if (currentAlive) {
                        GeekModeLogger.log("SmartConnect", "PersonalServers: Current personal server ${currentProfile.remarks} is alive and no other personal servers available; staying on it")
                        connectToBest(context, Triple(currentGuid, currentProfile, 0L), isStartup = false, scanToken = scanToken)
                        NotificationManager.cancelFailoverNotification()
                        return@withContext true
                    }
                }

                GeekModeLogger.log("SmartConnect", "PersonalServers: No working personal server found in switchServer")
                if (!personalConfig.fallbackToPublicOnFailure) {
                    sendStatus(context, context.getString(R.string.status_personal_all_failed))
                    return@withContext false
                }
                sendStatus(context, context.getString(R.string.status_personal_failed_fallback))
                // Продолжаем ниже к публичным серверам только если ВСЕ доверенные серверы реально недоступны
            }

            val allServers = MmkvManager.decodeServerList()
            val esapCtx = when {
                networkContext != null -> {
                    AndroidEsapManager.setNetworkContext(networkContext)
                    networkContext
                }
                V2RayServiceManager.isRunning() -> {
                    val physicalState = SmartFailoverManager.arbitratePhysicalNetwork(context)
                    AndroidEsapManager.resolveFromPhysicalState(physicalState)
                }
                else -> {
                    val switchInternetStatus = NetworkManager.checkInternetStatus()
                    AndroidEsapManager.resolveNetworkContext(switchInternetStatus)
                }
            }
            val switchInternetStatus = if (esapCtx == com.kiktor.v2whitelist.core.domain.esap.EsapNetworkContext.WHITELIST) 1 else 0
            val esapMode = AndroidEsapManager.resolveCurrentMode()
            activeEsapCtx = esapCtx
            activeEsapMode = esapMode
            AndroidEsapManager.startSmartConnectBatch()
            val filteredServers = AndroidEsapManager.rankCandidates(
                context = context,
                candidates = filterServers(allServers, excludeGuid = currentGuid, overrideInternetStatus = switchInternetStatus),
                networkContext = esapCtx,
                mode = esapMode
            )

            if (filteredServers.isEmpty()) {
                return@withContext false
            }

            val (freshCandidates, cooledCandidates) = switchCooldown.partitionWithFallback(
                candidates = filteredServers,
                guidSelector = { it.first },
                hardExcludeGuids = setOfNotNull(currentGuid)
            )
            val orderedPools = buildList {
                if (freshCandidates.isNotEmpty()) add(freshCandidates)
                if (cooledCandidates.isNotEmpty()) add(cooledCandidates)
            }

            // ── Быстрый путь: Топ-кэш (Auto Failover), сначала без серверов в cooldown ───
            if (checkVipCacheAndConnect(
                    context = context,
                    isStartup = false,
                    excludeGuid = currentGuid,
                    networkContext = esapCtx,
                    internetStatus = switchInternetStatus,
                    useSwitchCooldown = true,
                    allowCooledFallback = false,
                    scanToken = scanToken
                )
            ) {
                NotificationManager.cancelFailoverNotification()
                return@withContext true
            }

            for ((poolIdx, pool) in orderedPools.withIndex()) {
                if (poolIdx > 0) {
                    GeekModeLogger.log(
                        "SmartConnect",
                        "switchServer: свежие кандидаты не подошли, пробуем ${pool.size} охлаждённых серверов"
                    )
                }

                if (MmkvManager.isV2wCoreEnabled()) {
                    val v2wSuccess = V2WScannerEngine.runV2WCoreScan(
                        context,
                        pool,
                        isStartup = false,
                        internetStatus = switchInternetStatus,
                        sendStatus = { status -> sendStatus(context, status) },
                        connectToBest = { candidate, startup -> connectToBest(context, candidate, startup, networkContext = esapCtx, scanToken = scanToken) }
                    )
                    if (v2wSuccess) {
                        return@withContext true
                    }
                    if (!MmkvManager.isV2wFallbackEnabled()) {
                        continue
                    }
                    GeekModeLogger.log("SmartConnect", "v2w-core found no working servers in switchToNextServer, falling back to classic scanner")
                    sendStatus(context, context.getString(R.string.status_v2w_fallback_to_classic))
                    delay(1000)
                }

                sendStatus(context, context.getString(R.string.status_switching_server))

                val chunkedServers = buildProportionalChunks(pool)
                var nextBest: Triple<String, ProfileItem, Long>? = null
                val profileCheckEnabled = MmkvManager.decodeSettingsBool(AppConfig.PREF_PROFILE_CHECK_ENABLED, true)

                for ((index, chunk) in chunkedServers.withIndex()) {
                    GeekModeLogger.log("SmartConnect", "Switching server: testing chunk ${index + 1}/${chunkedServers.size} (${chunk.size} servers)")
                    sendStatus(context, context.getString(R.string.status_testing_servers))

                    val results = NodeTesterManager.testServers(context, chunk)

                    if (profileCheckEnabled) {
                        for (candidate in results.filter { it.third < Long.MAX_VALUE }) {
                            if (NodeTesterManager.verifyProfile(context, candidate.first)) {
                                nextBest = candidate
                                break
                            } else {
                                val outcome = AndroidEsapManager.consumeVerifyOutcome(candidate.first)
                                AndroidEsapManager.recordSmartConnectCandidate(
                                    guid = candidate.first,
                                    profile = candidate.second,
                                    alive = outcome?.first ?: false,
                                    latencyMs = outcome?.second ?: candidate.third.takeIf { it < Long.MAX_VALUE },
                                    isExitNode = esapMode == com.kiktor.v2whitelist.core.domain.esap.EsapMode.EXIT_NODE
                                )
                            }
                        }
                    } else {
                        nextBest = results.firstOrNull { it.third < Long.MAX_VALUE }
                    }

                    if (nextBest != null) {
                        val leftovers = results.filter { it.first != nextBest.first && it.third < Long.MAX_VALUE }
                        if (leftovers.isNotEmpty()) {
                            NodeTesterManager.verifyAndCacheLeftovers(context.applicationContext, leftovers)
                        }
                        break
                    }
                    GeekModeLogger.log("SmartConnect", "No working server found in chunk ${index + 1}, moving to next chunk...")
                }

                if (nextBest != null) {
                    connectToBest(context, nextBest, isStartup = false, networkContext = esapCtx, scanToken = scanToken)
                    NotificationManager.cancelFailoverNotification()
                    return@withContext true
                }
            }

            val customEndpointEnabled = MmkvManager.decodeSettingsBool(AppConfig.PREF_CUSTOM_ENDPOINT_ENABLED, false)
            val endpointUrl = MmkvManager.decodeSettingsString(AppConfig.PREF_CUSTOM_ENDPOINT_URL)
            if (customEndpointEnabled && !endpointUrl.isNullOrBlank() && filteredServers.isNotEmpty()) {
                val testCandidate = filteredServers.first()
                val worksDirectly = NodeTesterManager.verifyProfile(context, testCandidate.first, showStatus = false, ignoreCustomEndpoint = true)
                if (worksDirectly) {
                    val endpointProfile = AngConfigManager.identifyConfigType(endpointUrl)
                    val endpointName = endpointProfile?.remarks?.takeIf { it.isNotBlank() } ?: "Конечный узел"
                    GeekModeLogger.log("SmartConnect", "switchServer: ⚠️ Servers work directly, but Custom Endpoint ($endpointName) is DOWN!")
                    sendStatus(context, "⚠️ Конечный узел ($endpointName) не отвечает")
                    return@withContext false
                }
            }

            GeekModeLogger.log("SmartConnect", "switchServer: No working server found")
            sendStatus(context, context.getString(R.string.status_no_servers))
            return@withContext false
        } finally {
            AndroidEsapManager.flushSmartConnectReport(context, activeEsapCtx, activeEsapMode)
            if (isScanning.releaseToken(scanToken)) {
                NotificationManager.cancelScanningNotification(context)
            }
        }
    }

    private suspend fun requestMultiTunnelSwitchViaIpc(context: Context): Boolean {
        val appCtx = context.applicationContext
        val deferred = CompletableDeferred<Boolean>()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                when (intent?.getIntExtra("key", 0)) {
                    AppConfig.MSG_STATE_START_SUCCESS -> deferred.complete(true)
                    AppConfig.MSG_MULTI_TUNNEL_SWITCH_FAILED -> deferred.complete(false)
                }
            }
        }
        return try {
            ContextCompat.registerReceiver(
                appCtx,
                receiver,
                IntentFilter(AppConfig.BROADCAST_ACTION_ACTIVITY),
                Utils.receiverFlags()
            )
            MessageUtil.sendMsg2Service(appCtx, AppConfig.MSG_MULTI_TUNNEL_SWITCH, "")
            withTimeoutOrNull(2000L) { deferred.await() } ?: false
        } catch (e: Exception) {
            Log.w(AppConfig.TAG, "requestMultiTunnelSwitchViaIpc failed: ${e.message}")
            false
        } finally {
            runCatching { appCtx.unregisterReceiver(receiver) }
        }
    }

    /**
     * Надежно проверяет, работает ли прокси на локальном порту (межпроцессная проверка)
     */
    fun isProxyRunning(port: Int): Boolean {
        if (port <= 0) return false
        return try {
            java.net.Socket().use { socket ->
                socket.connect(java.net.InetSocketAddress("127.0.0.1", port), 500)
                true
            }
        } catch (e: Exception) {
            false
        }
    }

    /**
     * Splits filtered servers into chunks based on proportional logic.
     */
    private fun buildProportionalChunks(servers: List<Pair<String, ProfileItem>>): List<List<Pair<String, ProfileItem>>> {
        return ChunkingHelper.buildProportionalChunks(servers)
    }


}
