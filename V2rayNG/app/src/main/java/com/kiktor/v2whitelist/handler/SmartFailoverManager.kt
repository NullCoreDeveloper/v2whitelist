package com.kiktor.v2whitelist.handler

import android.app.Service
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.util.Log
import com.kiktor.v2whitelist.AppConfig
import com.kiktor.v2whitelist.util.MessageUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Умный Auto-Failover с пассивным отслеживанием аномалий трафика.
 *
 * Режимы работы:
 * - Heartbeat: периодическая HTTP-проверка туннеля (каждые N секунд)
 * - Smart Stall Detection: пассивный мониторинг трафика раз в секунду через [onTrafficSample]
 *   Если есть исходящий трафик (> 1.5 KB/s) но входящий упал ниже порога → экспресс-проверка → failover
 *
 * Не использует квантинование — просто выбирает следующий сервер из VIP кэша или списка.
 */
object SmartFailoverManager {

    typealias PhysicalNetworkState = com.kiktor.v2whitelist.core.domain.failover.PhysicalNetworkState

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var monitorJob: Job? = null
    private var killswitchRecoveryJob: Job? = null

    private val isProbing = AtomicBoolean(false)
    private val isSwitching = AtomicBoolean(false)
    private var stallDetector: com.kiktor.v2whitelist.core.domain.failover.TrafficStallDetector? = null

    @Volatile
    private var isMonitoring = false

    @Volatile
    private var activeService: Service? = null

    internal const val WARMUP_DURATION_MS = 10_000L

    internal fun shouldIgnoreWakeupDuringWarmup(
        monitorStartedAtMs: Long,
        nowElapsedMs: Long,
        killswitchHold: Boolean,
        warmupDurationMs: Long = WARMUP_DURATION_MS
    ): Boolean {
        if (killswitchHold) return false
        if (monitorStartedAtMs <= 0L) return false
        val elapsed = nowElapsedMs - monitorStartedAtMs
        return elapsed in 0L until warmupDurationMs
    }

    internal fun shouldSuppressInitialNetworkAvailable(
        networkHandle: Long,
        initialHandle: Long?,
        skipInitial: Boolean
    ): Boolean {
        return skipInitial && initialHandle != null && networkHandle == initialHandle
    }

    @Volatile
    private var lastWakeupCheckMs = 0L

    @Volatile
    private var monitorStartedAtMs = 0L

    @Volatile
    private var initialPhysicalNetworkHandle: Long? = null

    @Volatile
    private var skipNextInitialAvailable = false

    private val _isPhysicalNetworkOffline = MutableStateFlow(false)
    val isPhysicalNetworkOffline: StateFlow<Boolean> = _isPhysicalNetworkOffline

    private var appContext: Context? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var networkCheckJob: Job? = null
    private var offlineRecoveryJob: Job? = null

    @Volatile
    private var lastRefreshTimeMs = 0L

    private fun updatePhysicalOfflineState(offline: Boolean) {
        if (_isPhysicalNetworkOffline.value != offline) {
            _isPhysicalNetworkOffline.value = offline
            NotificationManager.setNetworkOfflineState(offline)
        }
        if (offline) {
            startOfflineRecoveryPoller()
        } else {
            offlineRecoveryJob?.cancel()
            offlineRecoveryJob = null
        }
    }

    private fun startOfflineRecoveryPoller() {
        val policy = NetworkControlManager.getPolicy()
        if (!policy.networkArbitrationEnabled) return
        if (offlineRecoveryJob?.isActive == true) return
        val ctx = appContext ?: return
        offlineRecoveryJob = scope.launch {
            while (isActive && _isPhysicalNetworkOffline.value && V2RayServiceManager.isRunning()) {
                val intervalMs = NetworkControlManager.getPolicy().offlineRecoveryIntervalSec.coerceAtLeast(3) * 1000L
                delay(intervalMs)
                if (!isActive || !_isPhysicalNetworkOffline.value || !V2RayServiceManager.isRunning()) break
                val state = arbitratePhysicalNetwork(ctx)
                if (state != PhysicalNetworkState.NO_INTERNET) {
                    GeekModeLogger.log("Failover", "Offline recovery poller: physical network restored ($state)")
                    updatePhysicalOfflineState(false)
                    triggerWakeupCheck(activeService, "OFFLINE_RECOVERED")
                    break
                }
            }
        }
    }

    private fun schedulePhysicalNetworkCheck(context: Context, delayMs: Long = 600L, triggerWakeupOnOnline: Boolean = false) {
        networkCheckJob?.cancel()
        networkCheckJob = scope.launch {
            delay(delayMs)
            if (!isActive || (!V2RayServiceManager.isRunning() && !V2RayServiceManager.isKillswitchHoldActive())) return@launch
            val wasOffline = _isPhysicalNetworkOffline.value
            val state = arbitratePhysicalNetwork(context)
            val isOffline = state == PhysicalNetworkState.NO_INTERNET
            updatePhysicalOfflineState(isOffline)
            if (!isOffline && (wasOffline || triggerWakeupOnOnline)) {
                triggerWakeupCheck(activeService, "NETWORK_AVAILABLE")
            }
        }
    }

    private fun startPhysicalNetworkObserver(context: Context) {
        stopPhysicalNetworkObserver()
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        val activeNet = cm.activeNetwork
        val activeCaps = activeNet?.let { cm.getNetworkCapabilities(it) }
        val activePhysicalHandle = if (
            activeNet != null &&
            activeCaps != null &&
            activeCaps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            !activeCaps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
        ) {
            activeNet.networkHandle
        } else {
            null
        }
        initialPhysicalNetworkHandle = activePhysicalHandle
        skipNextInitialAvailable = activePhysicalHandle != null

        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                val caps = cm.getNetworkCapabilities(network)
                if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true) return
                if (shouldSuppressInitialNetworkAvailable(network.networkHandle, initialPhysicalNetworkHandle, skipNextInitialAvailable)) {
                    skipNextInitialAvailable = false
                    schedulePhysicalNetworkCheck(context, 600L, triggerWakeupOnOnline = false)
                    return
                }
                skipNextInitialAvailable = false
                schedulePhysicalNetworkCheck(context, 600L, triggerWakeupOnOnline = true)
            }

            override fun onLost(network: Network) {
                skipNextInitialAvailable = false
                schedulePhysicalNetworkCheck(context, 600L, triggerWakeupOnOnline = false)
            }
        }
        runCatching {
            cm.registerNetworkCallback(request, callback)
            networkCallback = callback
        }.onFailure { e ->
            Log.w(AppConfig.TAG, "Failed to register physical network callback: ${e.message}")
        }
    }

    private fun stopPhysicalNetworkObserver() {
        networkCheckJob?.cancel()
        networkCheckJob = null
        offlineRecoveryJob?.cancel()
        offlineRecoveryJob = null
        initialPhysicalNetworkHandle = null
        skipNextInitialAvailable = false
        val cb = networkCallback ?: return
        networkCallback = null
        val ctx = appContext ?: return
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        runCatching { cm.unregisterNetworkCallback(cb) }
    }

    suspend fun refreshPhysicalNetworkState(context: Context, force: Boolean = false) {
        if (!V2RayServiceManager.isRunning() ||
            !NetworkControlManager.getPolicy().networkArbitrationEnabled
        ) {
            updatePhysicalOfflineState(false)
            return
        }
        val now = System.currentTimeMillis()
        if (!force && now - lastRefreshTimeMs < 2_000L) return
        lastRefreshTimeMs = now
        val state = arbitratePhysicalNetwork(context)
        updatePhysicalOfflineState(state == PhysicalNetworkState.NO_INTERNET)
    }

    /**
     * Запускает фоновый мониторинг доступности сервера.
     */
    fun startFailoverMonitor(service: Service) {
        stopFailoverMonitor()
        activeService = service
        appContext = service.applicationContext
        updatePhysicalOfflineState(false)

        val policy = NetworkControlManager.getPolicy()
        monitorStartedAtMs = if (policy.heartbeatEnabled) android.os.SystemClock.elapsedRealtime() else 0L
        if (policy.networkArbitrationEnabled &&
            (!policy.networkCallbackOnlyWhenFailoverEnabled || policy.heartbeatEnabled)
        ) {
            startPhysicalNetworkObserver(service.applicationContext)
        }

        if (!policy.heartbeatEnabled) {
            Log.d(AppConfig.TAG, "Failover: disabled in NetworkControl policy")
            return
        }

        isMonitoring = true
        isProbing.set(false)

        val thresholdKbps = MmkvManager.decodeSettingsString(AppConfig.PREF_SMART_FAILOVER_THRESHOLD_KBPS, "3")?.toDoubleOrNull() ?: 3.0
        val stallSec = MmkvManager.decodeSettingsString(AppConfig.PREF_SMART_FAILOVER_STALL_SEC, "3")?.toIntOrNull() ?: 3
        stallDetector = com.kiktor.v2whitelist.core.domain.failover.TrafficStallDetector(
            minUplinkBytes = 1500.0,
            thresholdDownBytes = thresholdKbps * 1024.0,
            requiredStallSeconds = stallSec
        )

        monitorJob = scope.launch {
            Log.i(AppConfig.TAG, "Failover monitor started. Waiting ${WARMUP_DURATION_MS / 1000}s warmup...")
            delay(WARMUP_DURATION_MS) // Начальный прогрев туннеля

            while (isActive && isMonitoring && V2RayServiceManager.isRunning()) {
                val intervalSec = NetworkControlManager.getPolicy().heartbeatIntervalSec.toLong()
                val checkIntervalMs = (intervalSec.coerceAtLeast(5L)) * 1000L

                delay(checkIntervalMs)
                if (!isActive || !isMonitoring || !V2RayServiceManager.isRunning()) break

                // Периодический Heartbeat
                runHeartbeatCheck(service)
            }
        }
    }

    /**
     * Останавливает фоновый мониторинг.
     */
    fun stopFailoverMonitor() {
        isMonitoring = false
        monitorStartedAtMs = 0L
        activeService = null
        monitorJob?.cancel()
        monitorJob = null
        killswitchRecoveryJob?.cancel()
        killswitchRecoveryJob = null
        stallDetector?.reset()
        isProbing.set(false)
        stopPhysicalNetworkObserver()
        updatePhysicalOfflineState(false)
        Log.d(AppConfig.TAG, "Failover monitor stopped")
    }

    /**
     * Запускает быструю проверку туннеля (или восстановление Killswitch) при пробуждении экрана,
     * выходе из Doze или смене/восстановлении физической сети.
     */
    fun triggerWakeupCheck(service: Service?, source: String) {
        val svc = service ?: activeService ?: return
        val policy = NetworkControlManager.getPolicy()
        val killswitchHold = V2RayServiceManager.isKillswitchHoldActive()
        if (!killswitchHold && (!policy.heartbeatEnabled || !policy.wakeupProbeEnabled)) {
            return
        }
        val now = android.os.SystemClock.elapsedRealtime()
        if (shouldIgnoreWakeupDuringWarmup(monitorStartedAtMs, now, killswitchHold)) {
            GeekModeLogger.log("Failover", "Ignoring wakeup ($source) during ${WARMUP_DURATION_MS / 1000}s tunnel warmup")
            return
        }
        if (now - lastWakeupCheckMs < 5_000L) return
        lastWakeupCheckMs = now

        if (killswitchHold) {
            GeekModeLogger.log("Failover", "Wakeup ($source): Killswitch hold active, attempting recovery")
            scope.launch { attemptKillswitchRecovery(svc) }
            return
        }

        if (isMonitoring && V2RayServiceManager.isRunning() && !isProbing.get() && !isSwitching.get()) {
            scope.launch {
                delay(800L)
                if (shouldIgnoreWakeupDuringWarmup(monitorStartedAtMs, android.os.SystemClock.elapsedRealtime(), V2RayServiceManager.isKillswitchHoldActive())) {
                    return@launch
                }
                if (isMonitoring && V2RayServiceManager.isRunning() && !isProbing.get() && !isSwitching.get()) {
                    triggerExpressProbe(svc, "Wakeup ($source)")
                }
            }
        }
    }

    /**
     * Периодически проверяет физическую сеть и пытается переподключиться при активном Killswitch Hold.
     */
    fun startKillswitchRecoveryLoop(service: Service) {
        activeService = service
        appContext = service.applicationContext
        val policy = NetworkControlManager.getPolicy()
        if (policy.networkArbitrationEnabled) {
            startPhysicalNetworkObserver(service.applicationContext)
        }
        killswitchRecoveryJob?.cancel()
        killswitchRecoveryJob = scope.launch {
            while (isActive && V2RayServiceManager.isKillswitchHoldActive()) {
                val intervalMs = NetworkControlManager.getPolicy().killswitchRecoveryIntervalSec.coerceAtLeast(5) * 1000L
                delay(intervalMs)
                if (!isActive || !V2RayServiceManager.isKillswitchHoldActive()) break
                attemptKillswitchRecovery(service)
            }
        }
    }

    private suspend fun attemptKillswitchRecovery(service: Service) {
        if (!V2RayServiceManager.isKillswitchHoldActive()) return
        if (!isSwitching.compareAndSet(false, true)) return
        try {
            val state = arbitratePhysicalNetwork(service)
            if (!com.kiktor.v2whitelist.core.domain.failover.FailoverServerSelector.shouldProceedWithFailover(state)) {
                updatePhysicalOfflineState(true)
                return
            }
            updatePhysicalOfflineState(false)
            val recoveryEsapCtx = AndroidEsapManager.resolveFromPhysicalState(state)
            GeekModeLogger.log("Failover", "Killswitch recovery: physical network available ($state, esap=$recoveryEsapCtx), searching for server...")
            SmartConnectManager.switchServer(service.applicationContext, networkContext = recoveryEsapCtx)
        } finally {
            isSwitching.set(false)
        }
    }

    /**
     * Принимает сэмпл скорости трафика от коллектора (вызывается раз в секунду).
     * Используется для мгновенной детекции затыков:
     * если есть исходящий трафик но входящий упал — туннель заглушен.
     */
    fun onTrafficSample(service: Service?, proxyUpRate: Double, proxyDownRate: Double) {
        if (!isMonitoring || service == null || !V2RayServiceManager.isRunning()) return
        val smartEnabled = NetworkControlManager.getPolicy().trafficStallEnabled
        if (!smartEnabled) return
        if (isProbing.get()) return

        if (stallDetector?.onTrafficSample(proxyUpRate, proxyDownRate) == true) {
            triggerExpressProbe(
                service,
                "Traffic stall detected: Up ${"%.1f".format(proxyUpRate / 1024)} KB/s >= 1.5 KB/s but Down ${"%.1f".format(proxyDownRate / 1024)} KB/s"
            )
        }
    }

    /**
     * Выполняет экспресс-проверку текущего туннеля при подозрении на затык.
     */
    private fun triggerExpressProbe(service: Service, reason: String) {
        scope.launch {
            if (!isProbing.compareAndSet(false, true)) return@launch
            try {
                GeekModeLogger.log("Failover", "Triggering express probe. Reason: $reason")
                val delayMs = testTunnelDelay(service, 4000L)
                if (delayMs <= 0L || delayMs > 5000L) {
                    GeekModeLogger.log("Failover", "Express probe failed ($delayMs ms). Retrying in 1.5s...")
                    delay(1500L)
                    if (!V2RayServiceManager.isRunning()) return@launch
                    val retryDelay = testTunnelDelay(service, 4500L)
                    if (retryDelay <= 0L || retryDelay > 5500L) {
                        GeekModeLogger.log("Failover", "Express probe retry confirmed tunnel dead ($retryDelay ms). Initiating failover...")
                        handleServerFailure(service, reason)
                    } else {
                        stallDetector?.reset()
                        updatePhysicalOfflineState(false)
                        GeekModeLogger.log("Failover", "Express probe retry passed ($retryDelay ms). Tunnel is alive, false alarm.")
                    }
                } else {
                    stallDetector?.reset()
                    updatePhysicalOfflineState(false)
                    GeekModeLogger.log("Failover", "Express probe passed ($delayMs ms). Tunnel is alive, false alarm.")
                }
            } finally {
                isProbing.set(false)
            }
        }
    }

    /**
     * Выполняет плановую проверку туннеля (Heartbeat).
     */
    private suspend fun runHeartbeatCheck(service: Service) {
        if (!isProbing.compareAndSet(false, true)) return
        try {
            val delayMs = testTunnelDelay(service, 5000L)
            if (delayMs <= 0L || delayMs > 6000L) {
                GeekModeLogger.log("Failover", "Heartbeat probe failed ($delayMs ms). Retrying in 2.0s...")
                delay(2000L)
                val retryDelay = testTunnelDelay(service, 5000L)
                if (retryDelay <= 0L || retryDelay > 6000L) {
                    GeekModeLogger.log("Failover", "Heartbeat retry failed ($retryDelay ms). Initiating failover...")
                    handleServerFailure(service, "Heartbeat check failed twice")
                } else {
                    updatePhysicalOfflineState(false)
                    GeekModeLogger.log("Failover", "Heartbeat retry succeeded ($retryDelay ms)")
                }
            } else {
                updatePhysicalOfflineState(false)
            }
        } finally {
            isProbing.set(false)
        }
    }

    /**
     * Тестирует задержку через активный туннель: сначала через прерываемый локальный SOCKS5
     * (чтобы не зависать на 12с блокирующем JNI measureDelay), и через coreController только когда SOCKS5 недоступен.
     */
    private suspend fun testTunnelDelay(context: Context, timeoutMs: Long): Long = withContext(Dispatchers.IO) {
        val delayUrl = SettingsManager.getDelayTestUrl()
        val warmDouble = NetworkControlManager.getPolicy().heartbeatWarmDoubleProbe
        try {
            val result = withTimeoutOrNull(timeoutMs) {
                val socksPort = SettingsManager.getSocksPort()
                val canUseLocalSocks = socksPort > 0 &&
                    (!SettingsManager.isHideTunnelEnabled() || SettingsManager.isUsingHevTun())
                if (canUseLocalSocks) {
                    val (socksDelay, _) = SpeedtestManager.testConnection(
                        context = context,
                        port = socksPort,
                        timeoutMs = timeoutMs.toInt(),
                        allowWarmDoubleProbe = warmDouble
                    )
                    if (socksDelay > 0) return@withTimeoutOrNull socksDelay
                    return@withTimeoutOrNull -1L
                }
                val res = V2RayServiceManager.measureDelay(delayUrl)
                if (res > 0) return@withTimeoutOrNull res
                -1L
            } ?: -1L
            com.kiktor.v2whitelist.core.model.logger.ServiceNetworkAuditLog.record(
                module = com.kiktor.v2whitelist.core.model.logger.ServiceNetworkModule.HEARTBEAT,
                hostOrUrl = delayUrl,
                route = com.kiktor.v2whitelist.core.model.logger.NetworkAuditRoute.VPN,
                status = if (result > 0L) {
                    com.kiktor.v2whitelist.core.model.logger.NetworkAuditStatus.OK
                } else {
                    com.kiktor.v2whitelist.core.model.logger.NetworkAuditStatus.ERROR
                },
                detail = if (result > 0L) "${result}ms" else "timeout/fail"
            )
            result
        } catch (_: Exception) {
            com.kiktor.v2whitelist.core.model.logger.ServiceNetworkAuditLog.record(
                module = com.kiktor.v2whitelist.core.model.logger.ServiceNetworkModule.HEARTBEAT,
                hostOrUrl = delayUrl,
                route = com.kiktor.v2whitelist.core.model.logger.NetworkAuditRoute.VPN,
                status = com.kiktor.v2whitelist.core.model.logger.NetworkAuditStatus.ERROR,
                detail = "exception"
            )
            -1L
        }
    }

    /**
     * Обрабатывает подтверждённый сбой сервера.
     * Проводит арбитраж физической сети и переключает сервер если интернет есть.
     */
    private suspend fun handleServerFailure(service: Service, reason: String) {
        if (!isSwitching.compareAndSet(false, true)) {
            GeekModeLogger.log("Failover", "handleServerFailure: already switching, skipping ($reason)")
            return
        }
        try {
            val physicalState = arbitratePhysicalNetwork(service)
            GeekModeLogger.log("Failover", "Physical network arbitration result: $physicalState (Trigger: $reason)")

            if (!com.kiktor.v2whitelist.core.domain.failover.FailoverServerSelector.shouldProceedWithFailover(physicalState)) {
                updatePhysicalOfflineState(true)
                GeekModeLogger.log("Failover", "Physical network is down. Aborting failover, staying on current node.")
                return
            }
            updatePhysicalOfflineState(false)

            val personalCfg = PersonalServersManager.getConfig()
            if (personalCfg.enabled) {
                val currentGuid = MmkvManager.getSelectServer()
                val currentProfile = currentGuid?.let { MmkvManager.decodeServerConfig(it) }
                val isCurrentPersonal = currentProfile != null && com.kiktor.v2whitelist.core.model.PersonalServersConfig.isPersonalServer(currentProfile.subscriptionId)

                if (isCurrentPersonal && currentGuid != null) {
                    if (!personalCfg.selectedServerGuid.isNullOrBlank() && !personalCfg.fallbackToPublicOnFailure) {
                        GeekModeLogger.log("Failover", "Personal server statically selected and fallback to public is disabled. Aborting failover, staying on personal node.")
                        return
                    }
                    // Дополнительная проверка перед уходом с доверенного сервера (защита от ложных срабатываний)
                    val recheckDelay = testTunnelDelay(service, 5000L)
                    if (recheckDelay > 0L) {
                        stallDetector?.reset()
                        GeekModeLogger.log("Failover", "Personal server ${currentProfile?.remarks} responded on recheck (${recheckDelay}ms). Staying on personal node.")
                        return
                    }
                }
            }

            val failingGuid = MmkvManager.getSelectServer()
            AndroidEsapManager.onSessionEnded(service.applicationContext, endedByFailure = true)
            val failoverEsapCtx = AndroidEsapManager.resolveFromPhysicalState(physicalState)

            if (AndroidMultiTunnelManager.isActive()) {
                val instantSlot = AndroidMultiTunnelManager.tryInstantFailover(reason)
                if (instantSlot != null) {
                    V2RayServiceManager.updateActiveServerForMultiTunnel(
                        instantSlot.serverGuid,
                        networkContext = failoverEsapCtx
                    )
                    stallDetector?.reset()
                    GeekModeLogger.log(
                        "MultiTunnel",
                        "Instant failover succeeded -> ${instantSlot.chainTag} (${instantSlot.serverRemarks}) without Xray/TUN restart [esap=$failoverEsapCtx]"
                    )
                    return
                }
            }

            if (!failingGuid.isNullOrBlank()) {
                SmartConnectManager.markServerFailed(failingGuid)
            }

            GeekModeLogger.log("Failover", "Triggering SmartConnectManager.switchServer due to: $reason [esap=$failoverEsapCtx]")
            NotificationManager.showFailoverNotification()
            val switched = SmartConnectManager.switchServer(
                service.applicationContext,
                networkContext = failoverEsapCtx,
                isFailover = true
            )
            if (!switched) {
                val killswitchOn = SettingsManager.isVpnMode() &&
                    MmkvManager.decodeSettingsBool(AppConfig.PREF_VPN_KILLSWITCH, false)
                if (killswitchOn) {
                    GeekModeLogger.log("Failover", "switchServer failed and Killswitch is enabled — holding empty TUN")
                    V2RayServiceManager.enterKillswitchHold(service)
                } else {
                    GeekModeLogger.log("Failover", "switchServer failed, keeping failover monitor active for next retry")
                }
            }
        } finally {
            isSwitching.set(false)
        }
    }

    /**
     * Выбор следующего сервера:
     * 1. Приоритет VIP Cache (быстрый путь)
     * 2. Следующий по порядку в основном списке
     */
    fun selectNextServer(currentGuid: String?): String? {
        val allServers = MmkvManager.decodeServerList()
        if (allServers.size <= 1) return null

        val filteredPairs = SmartConnectManager.filterServers(allServers, excludeGuid = currentGuid)
        if (filteredPairs.isEmpty()) return null

        val vipGuids = MmkvManager.getVipCache()
        val next = com.kiktor.v2whitelist.core.domain.failover.FailoverServerSelector.selectNextServer(
            currentGuid = currentGuid,
            candidates = filteredPairs,
            vipGuids = vipGuids
        )
        return next?.first
    }

    /**
     * Физический арбитраж сети в обход VPN.
     * Проверяет ya.ru и google.com через реальные сетевые адаптеры устройства.
     */
    suspend fun arbitratePhysicalNetwork(context: Context): PhysicalNetworkState {
        val policy = NetworkControlManager.getPolicy()
        if (!policy.networkArbitrationEnabled) return PhysicalNetworkState.FULL_INTERNET

        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return PhysicalNetworkState.NO_INTERNET

        val active = cm.activeNetwork
        val activeCaps = active?.let { cm.getNetworkCapabilities(it) }
        var physicalNet: android.net.Network? = if (
            active != null &&
            activeCaps != null &&
            activeCaps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            !activeCaps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
            activeCaps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        ) {
            active
        } else {
            null
        }

        if (physicalNet == null) {
            var bestScore = -1
            for (net in cm.allNetworks) {
                val caps = cm.getNetworkCapabilities(net) ?: continue
                if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) ||
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                ) {
                    continue
                }
                val validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                val notSuspended = android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.P ||
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_SUSPENDED)
                val score = when {
                    validated && notSuspended -> 3
                    notSuspended -> 2
                    else -> 1
                }
                if (score > bestScore) {
                    bestScore = score
                    physicalNet = net
                    if (score == 3) break
                }
            }
        }

        if (physicalNet == null) return PhysicalNetworkState.NO_INTERNET

        var yaOk = false
        var googleOk = false
        val net = physicalNet

        var url1 = MmkvManager.decodeSettingsString(AppConfig.PREF_NETWORK_CHECK_URL_1, "google.com") ?: "google.com"
        var url2 = MmkvManager.decodeSettingsString(AppConfig.PREF_NETWORK_CHECK_URL_2, "ya.ru") ?: "ya.ru"
        if (url1.isBlank()) url1 = "google.com"
        if (url2.isBlank()) url2 = "ya.ru"
        
        // Add scheme if missing
        if (!url1.startsWith("http")) url1 = "https://$url1"
        if (!url2.startsWith("http")) url2 = "https://$url2"

        kotlinx.coroutines.withContext(Dispatchers.IO) {
            val yaDef = async { checkDirectUrl(net, url2, "HEAD", 1500) }
            val googleDef = async { checkDirectUrl(net, url1, "GET", 1500) }
            yaOk = yaDef.await()
            googleOk = googleDef.await()

            // Если ya.ru через системный стек не прошел (например, Private DNS / DoT заблокирован оператором на белых списках),
            // запускаем гибридный fallback: прямой UDP DNS к DNS оператора + проверенные IP Яндекса (AS13238)
            if (!yaOk) {
                yaOk = WhitelistDnsFallbackHelper.checkPhysicalNetworkWhitelistFallback(context, net, url2, 1500)
                if (yaOk) {
                    GeekModeLogger.log("Failover", "Physical network: $url2 accessible via Whitelist DNS/IP fallback (bypassed DoT/Private DNS)")
                }
            }
        }

        val state = when {
            yaOk && googleOk -> PhysicalNetworkState.FULL_INTERNET
            !yaOk && googleOk -> PhysicalNetworkState.FULL_INTERNET  // зарубежный Wi-Fi
            yaOk && !googleOk -> PhysicalNetworkState.WHITELIST_ONLY // оператор блокирует внешний интернет
            else -> PhysicalNetworkState.NO_INTERNET
        }
        com.kiktor.v2whitelist.core.model.logger.ServiceNetworkAuditLog.record(
            module = com.kiktor.v2whitelist.core.model.logger.ServiceNetworkModule.NETWORK_CHECK,
            hostOrUrl = "$url1, $url2",
            route = com.kiktor.v2whitelist.core.model.logger.NetworkAuditRoute.DIRECT,
            status = if (state == PhysicalNetworkState.NO_INTERNET) {
                com.kiktor.v2whitelist.core.model.logger.NetworkAuditStatus.ERROR
            } else {
                com.kiktor.v2whitelist.core.model.logger.NetworkAuditStatus.OK
            },
            detail = state.name
        )
        return state
    }

    private fun checkDirectUrl(network: android.net.Network, urlStr: String, method: String, timeoutMs: Int): Boolean {
        var conn: HttpURLConnection? = null
        return try {
            val url = URL(urlStr)
            conn = network.openConnection(url) as HttpURLConnection
            conn.requestMethod = method
            conn.connectTimeout = timeoutMs
            conn.readTimeout = timeoutMs
            conn.instanceFollowRedirects = false
            val code = conn.responseCode
            code in 200..399
        } catch (_: Exception) {
            false
        } finally {
            try { conn?.disconnect() } catch (_: Exception) {}
        }
    }
}
