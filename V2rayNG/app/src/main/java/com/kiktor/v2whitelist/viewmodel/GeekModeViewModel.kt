package com.kiktor.v2whitelist.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.kiktor.v2whitelist.AppConfig
import com.kiktor.v2whitelist.handler.GeekModeLogger
import com.kiktor.v2whitelist.handler.MmkvManager
import com.kiktor.v2whitelist.handler.NodeTesterManager
import com.kiktor.v2whitelist.handler.NotificationManager
import com.kiktor.v2whitelist.handler.SettingsManager
import com.kiktor.v2whitelist.handler.SpeedtestManager
import com.kiktor.v2whitelist.handler.V2RayServiceManager
import com.kiktor.v2whitelist.handler.V2RayNativeManager
import com.kiktor.v2whitelist.handler.V2rayConfigManager
import libv2ray.CoreCallbackHandler
import libv2ray.CoreController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch


class GeekModeViewModel(application: Application) : AndroidViewModel(application) {

    private val _exitIp = MutableStateFlow<String?>(null)
    val exitIp: StateFlow<String?> = _exitIp.asStateFlow()

    private val _pingUpdated = MutableStateFlow<Long>(0L)
    val pingUpdated: StateFlow<Long> = _pingUpdated.asStateFlow()

    // Логи живут в синглтоне GeekModeLogger, переживают закрытие фрагмента
    val logs: StateFlow<List<String>> = GeekModeLogger.logs

    data class ServiceCheckState(
        val isChecking: Boolean = false,
        val results: List<com.kiktor.v2whitelist.core.model.servicecheck.ServiceCheckResult> = emptyList()
    )

    private val _serviceCheckState = MutableStateFlow(ServiceCheckState())
    val serviceCheckState: StateFlow<ServiceCheckState> = _serviceCheckState.asStateFlow()

    sealed class SpeedTestState {
        object Idle : SpeedTestState()
        object Testing : SpeedTestState()
        data class Success(val mbps: Double) : SpeedTestState()
        object Failed : SpeedTestState()
    }

    private val _speedTestState = MutableStateFlow<SpeedTestState>(SpeedTestState.Idle)
    val speedTestState: StateFlow<SpeedTestState> = _speedTestState.asStateFlow()

    fun checkServicesAvailability() {
        viewModelScope.launch(Dispatchers.IO) {
            val enabledServices = com.kiktor.v2whitelist.handler.ServiceCheckManager.loadServices().filter { it.enabled }
            if (enabledServices.isEmpty()) {
                GeekModeLogger.log("GeekMode", "Нет активных сервисов для проверки.")
                return@launch
            }

            _serviceCheckState.value = ServiceCheckState(isChecking = true)
            GeekModeLogger.log("GeekMode", "Проверка доступности сервисов (${enabledServices.size} шт.)...")

            val hideTunnel = SettingsManager.isVpnMode() && !SettingsManager.isUsingHevTun() && SettingsManager.isHideTunnelEnabled()
            val socksPort = if (V2RayServiceManager.isRunning() == true && !hideTunnel) {
                SettingsManager.getSocksPort()
            } else {
                null
            }

            val results = if (socksPort != null && socksPort > 0) {
                com.kiktor.v2whitelist.core.domain.servicecheck.ServiceAvailabilityChecker.checkServicesParallel(
                    services = enabledServices,
                    socksPort = socksPort,
                    timeoutMs = 6000L,
                    socksUser = SettingsManager.getSocksUser(),
                    socksPass = SettingsManager.getSocksPass()
                )
            } else {
                val serverGuid = MmkvManager.getSelectServer()
                if (!serverGuid.isNullOrEmpty()) {
                    var ephemeralPort = -1
                    var coreController: CoreController? = null
                    try {
                        ephemeralPort = java.net.ServerSocket(0).use { it.localPort }
                        val speedtestConfig = V2rayConfigManager.getV2rayConfig4Speedtest(
                            getApplication(),
                            serverGuid,
                            ephemeralPort,
                            ignoreCustomEndpoint = true
                        )
                        if (speedtestConfig.status) {
                            coreController = V2RayNativeManager.newCoreController(object : CoreCallbackHandler {
                                override fun startup(): Long = 0
                                override fun shutdown(): Long = 0
                                override fun onEmitStatus(p0: Long, p1: String?): Long = 0
                            })
                            coreController.startLoop(speedtestConfig.content, 0)
                            kotlinx.coroutines.delay(500L)
                        }
                    } catch (_: Exception) {}

                    val portToUse = if (ephemeralPort > 0 && coreController != null) ephemeralPort else null
                    try {
                        com.kiktor.v2whitelist.core.domain.servicecheck.ServiceAvailabilityChecker.checkServicesParallel(
                            services = enabledServices,
                            socksPort = portToUse,
                            timeoutMs = 6000L,
                            socksUser = SettingsManager.getSocksUser(),
                            socksPass = SettingsManager.getSocksPass()
                        )
                    } finally {
                        try { coreController?.stopLoop() } catch (_: Exception) {}
                    }
                } else {
                    com.kiktor.v2whitelist.core.domain.servicecheck.ServiceAvailabilityChecker.checkServicesParallel(
                        services = enabledServices,
                        socksPort = null,
                        timeoutMs = 6000L
                    )
                }
            }

            _serviceCheckState.value = ServiceCheckState(isChecking = false, results = results)
            val successfulCount = results.count { it.success }
            GeekModeLogger.log("GeekMode", "Результат проверки сервисов: доступно $successfulCount из ${results.size}")
            results.forEach {
                GeekModeLogger.log("GeekMode", "Сервис [${it.service.name}]: ${if (it.success) "Доступен (${it.latencyMs}ms)" else "Недоступен (${it.errorMessage ?: "Timeout"})"}")
            }
        }
    }

    fun fetchExitIp() {
        viewModelScope.launch(Dispatchers.IO) {
            GeekModeLogger.log("GeekMode", "Fetching exit IP...")
            val isRunning = V2RayServiceManager.isRunning()
            val hideTunnel = isRunning &&
                SettingsManager.isVpnMode() &&
                !SettingsManager.isUsingHevTun() &&
                SettingsManager.isHideTunnelEnabled()

            val ip = if (isRunning && hideTunnel) {
                val serverGuid = MmkvManager.getSelectServer()
                if (!serverGuid.isNullOrEmpty() && MmkvManager.decodeServerConfig(serverGuid) != null) {
                    var coreController: CoreController? = null
                    try {
                        val ephemeralPort = java.net.ServerSocket(0).use { it.localPort }
                        val speedtestConfig = V2rayConfigManager.getV2rayConfig4Speedtest(
                            getApplication(),
                            serverGuid,
                            ephemeralPort,
                            ignoreCustomEndpoint = false
                        )
                        if (speedtestConfig.status) {
                            coreController = V2RayNativeManager.newCoreController(object : CoreCallbackHandler {
                                override fun startup(): Long = 0
                                override fun shutdown(): Long = 0
                                override fun onEmitStatus(p0: Long, p1: String?): Long = 0
                            })
                            coreController.startLoop(speedtestConfig.content, 0)
                            kotlinx.coroutines.delay(500L)
                            SpeedtestManager.getRemoteIPInfo(overrideSocksPort = ephemeralPort, isManual = true)
                        } else {
                            null
                        }
                    } catch (_: Exception) {
                        null
                    } finally {
                        try { coreController?.stopLoop() } catch (_: Exception) {}
                    }
                } else {
                    null
                }
            } else {
                SpeedtestManager.getRemoteIPInfo(isManual = true)
            }

            if (ip != null) {
                _exitIp.value = ip
                GeekModeLogger.log("GeekMode", "Exit IP: $ip")
            } else if (isRunning) {
                _exitIp.value = "Нет ответа (таймаут)"
                GeekModeLogger.log("GeekMode", "Could not fetch exit IP (timeout or no response via tunnel)")
            } else {
                _exitIp.value = null
                GeekModeLogger.log("GeekMode", "Could not fetch exit IP (VPN is not running)")
            }
        }
    }

    fun forcePingTest() {
        viewModelScope.launch(Dispatchers.IO) {
            val serverGuid = MmkvManager.getSelectServer()
            val isRunning = V2RayServiceManager.isRunning()
            val runningConfig = if (isRunning) MmkvManager.decodeRunningServerConfig() else null

            if (serverGuid.isNullOrEmpty() && runningConfig == null) {
                GeekModeLogger.log("GeekMode", "No server selected")
                return@launch
            }

            val config = serverGuid?.let { MmkvManager.decodeServerConfig(it) } ?: runningConfig
            if (config != null) {
                val address = config.server ?: ""
                val port = config.serverPort?.toIntOrNull() ?: 0
                if (address.isNotEmpty() && port > 0) {
                    GeekModeLogger.log("GeekMode", "TCP ping to $address:$port...")
                    val delayStr = SpeedtestManager.tcping(address, port)
                    GeekModeLogger.log("GeekMode", "TCP Ping: $delayStr")
                }
            }

            if (isRunning) {
                GeekModeLogger.log("GeekMode", "Testing proxy latency via active core...")
                val delay = V2RayServiceManager.measureDelayCrossProcess(getApplication(), 6000L)

                if (delay > 0) {
                    GeekModeLogger.log("GeekMode", "Proxy latency: ${delay}ms")
                    if (!serverGuid.isNullOrEmpty()) {
                        MmkvManager.encodeServerTestDelayMillis(serverGuid, delay)
                    }
                } else {
                    GeekModeLogger.log("GeekMode", "Proxy latency test failed")
                    if (!serverGuid.isNullOrEmpty()) {
                        MmkvManager.encodeServerTestDelayMillis(serverGuid, -1L)
                    }
                }
            } else if (!serverGuid.isNullOrEmpty()) {
                GeekModeLogger.log("GeekMode", "VPN not running, testing via isolated core...")
                val speedtestConfig = V2rayConfigManager.getV2rayConfig4Speedtest(getApplication(), serverGuid, ignoreCustomEndpoint = true)
                var delay = -1L
                if (speedtestConfig.status) {
                    val testUrl = SettingsManager.getDelayTestUrl()
                    val realDelay = V2RayNativeManager.measureOutboundDelay(speedtestConfig.content, testUrl)
                    if (realDelay > 0) {
                        delay = realDelay
                    }
                }
                if (delay <= 0) {
                    val ok = NodeTesterManager.verifyProfile(getApplication(), serverGuid, showStatus = false, ignoreCustomEndpoint = true)
                    val testedDelay = MmkvManager.decodeServerAffiliationInfo(serverGuid)?.testDelayMillis ?: -1L
                    if (ok && testedDelay > 0) {
                        delay = testedDelay
                    }
                }

                if (delay > 0) {
                    GeekModeLogger.log("GeekMode", "Isolated core latency: ${delay}ms")
                    MmkvManager.encodeServerTestDelayMillis(serverGuid, delay)
                } else {
                    GeekModeLogger.log("GeekMode", "Isolated core test failed")
                    MmkvManager.encodeServerTestDelayMillis(serverGuid, -1L)
                }
            }

            _pingUpdated.value = System.currentTimeMillis()
            fetchExitIp()
        }
    }

    fun runSpeedTest() {
        if (_speedTestState.value is SpeedTestState.Testing) return
        val serverGuid = MmkvManager.getSelectServer()
        if (serverGuid.isNullOrEmpty()) {
            GeekModeLogger.log("GeekMode", "No server selected for speed test")
            return
        }
        _speedTestState.value = SpeedTestState.Testing
        GeekModeLogger.log("GeekMode", "Starting speed test for current server...")

        viewModelScope.launch(Dispatchers.IO) {
            val mbps: Double? = try {
                val isRunning = V2RayServiceManager.isRunning()
                val hideTunnel = SettingsManager.isVpnMode() &&
                    !SettingsManager.isUsingHevTun() &&
                    SettingsManager.isHideTunnelEnabled()
                if (isRunning && !hideTunnel) {
                    SpeedtestManager.measureSpeedThroughProxy(SettingsManager.getSocksPort())
                } else {
                    measureIsolatedSpeed(serverGuid)
                }
            } catch (e: Exception) {
                GeekModeLogger.log("GeekMode", "Speed test error: ${e.message}")
                null
            }

            if (mbps != null && mbps > 0.0) {
                val formatted = String.format(java.util.Locale.getDefault(), "%.2f", mbps)
                GeekModeLogger.log("GeekMode", "Speed test result: $formatted Mbps")
                _speedTestState.value = SpeedTestState.Success(mbps)
            } else {
                GeekModeLogger.log("GeekMode", "Speed test failed (timeout or no data)")
                _speedTestState.value = SpeedTestState.Failed
            }
        }
    }

    private suspend fun measureIsolatedSpeed(guid: String): Double? {
        var coreController: CoreController? = null
        return try {
            val ephemeralPort = java.net.ServerSocket(0).use { it.localPort }
            val speedtestConfig = V2rayConfigManager.getV2rayConfig4Speedtest(
                getApplication(),
                guid,
                ephemeralPort,
                ignoreCustomEndpoint = false
            )
            if (!speedtestConfig.status) return null

            coreController = V2RayNativeManager.newCoreController(object : CoreCallbackHandler {
                override fun startup(): Long = 0
                override fun shutdown(): Long = 0
                override fun onEmitStatus(p0: Long, p1: String?): Long = 0
            })
            coreController.startLoop(speedtestConfig.content, 0)
            kotlinx.coroutines.delay(500L)
            SpeedtestManager.measureSpeedThroughProxy(ephemeralPort)
        } finally {
            try {
                coreController?.stopLoop()
            } catch (_: Exception) {
            }
        }
    }
}
