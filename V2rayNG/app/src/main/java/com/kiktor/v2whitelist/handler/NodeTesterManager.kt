package com.kiktor.v2whitelist.handler

import android.content.Context
import android.util.Log
import com.kiktor.v2whitelist.handler.GeekModeLogger
import com.kiktor.v2whitelist.AppConfig
import com.kiktor.v2whitelist.R
import com.kiktor.v2whitelist.dto.ProfileItem
import com.kiktor.v2whitelist.util.MessageUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import libv2ray.CoreCallbackHandler
import libv2ray.CoreController
import java.net.ServerSocket
import java.net.Socket
import java.net.InetSocketAddress
import com.kiktor.v2whitelist.enums.EConfigType
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.random.Random

object NodeTesterManager {

    private val testSemaphore = Semaphore(48)

    /**
     * Тестирует серверы батча параллельно в 2 этапа и возвращает результаты, отсортированные по задержке.
     * Этап 1: Быстрый TCP пинг (1200 мс). Если ни один сервер не ответил, чанк сразу пропускается.
     * Этап 2: HTTP 204 проверка задержки через ядро только для живых серверов.
     */
    suspend fun testServers(
        context: Context,
        servers: List<Pair<String, ProfileItem>>,
        totalTimeoutMs: Long = 6000,
        perServerTimeoutMs: Long = 1500
    ): List<Triple<String, ProfileItem, Long>> {
        if (servers.isEmpty()) return emptyList()

        GeekModeLogger.log("NodeTester", "testServers: Phase 1: TCP ping pre-check (1200ms) for chunk of ${servers.size} servers")

        // ── Этап 1: Быстрый параллельный TCP pre-check (1200 мс) ──────────────────
        val tcpAliveServers = coroutineScope {
            servers.map { (guid, profile) ->
                async(Dispatchers.IO) {
                    if (!currentCoroutineContext().isActive) return@async null
                    val isUdpOrCustom = profile.configType == EConfigType.WIREGUARD ||
                                        profile.configType == EConfigType.HYSTERIA2 ||
                                        profile.configType == EConfigType.CUSTOM ||
                                        profile.configType == EConfigType.POLICYGROUP
                    if (isUdpOrCustom) {
                        // Для UDP/Custom протоколов TCP сокет может быть неприменим — пропускаем на этап 204
                        Pair(guid, profile)
                    } else {
                        val host = profile.server
                        val port = profile.serverPort?.trim()?.toIntOrNull()
                        if (host.isNullOrBlank() || port == null || port <= 0 || port > 65535) {
                            null
                        } else {
                            val ok = try {
                                kotlinx.coroutines.withTimeoutOrNull(1200L) {
                                    Socket().use { socket ->
                                        socket.tcpNoDelay = true
                                        socket.connect(InetSocketAddress(host, port), 1200)
                                        true
                                    }
                                } ?: false
                            } catch (e: Exception) {
                                false
                            }
                            if (ok) Pair(guid, profile) else null
                        }
                    }
                }
            }.awaitAll().filterNotNull()
        }

        // Если ни один сервер не прошёл TCP пинг — не тратим время на Xray и сразу переходим к следующему батчу!
        if (tcpAliveServers.isEmpty()) {
            GeekModeLogger.log("NodeTester", "testServers: 0/${servers.size} servers passed TCP pre-check (1200ms), skipping chunk")
            return emptyList()
        }

        GeekModeLogger.log("NodeTester", "testServers: Phase 2: ${tcpAliveServers.size}/${servers.size} servers alive by TCP, checking HTTP 204 delay")

        val testUrls = listOf(
            AppConfig.DELAY_TEST_URL,
            "https://www.google.com/generate_204",
            "https://www.cloudflare.com/cdn-cgi/trace",
            "https://connectivitycheck.gstatic.com/generate_204"
        )

        // AtomicBoolean вместо cancelChildren() — не ломает awaitAll() CancellationException-ом
        val foundFastServer = AtomicBoolean(false)
        val resultsList = mutableListOf<Triple<String, ProfileItem, Long>>()

        val hasHysteria = tcpAliveServers.any { it.second.configType == EConfigType.HYSTERIA2 }
        val effectiveTotalTimeout = if (hasHysteria) maxOf(totalTimeoutMs, 8000L) else totalTimeoutMs

        withTimeoutOrNull(effectiveTotalTimeout) {
            coroutineScope {
                val jobs = tcpAliveServers.map { (guid, profile) ->
                    async {
                        testSemaphore.withPermit {
                            // Ранний выход если уже нашли хороший сервер — не через cancelChildren!
                            if (foundFastServer.get()) return@withPermit null

                            try {
                                val randomUrl = testUrls[Random.nextInt(testUrls.size)]
                                val config = V2rayConfigManager.getV2rayConfig4Speedtest(context, guid)
                                val serverTimeout = if (profile.configType == EConfigType.HYSTERIA2) 3000L else perServerTimeoutMs
                                val delay = if (config.status) {
                                    withTimeoutOrNull(serverTimeout) {
                                        V2RayNativeManager.measureOutboundDelay(config.content, randomUrl)
                                    } ?: -1L
                                } else -1L

                                val finalDelay = if (delay <= 0) Long.MAX_VALUE else delay
                                val result = Triple(guid, profile, finalDelay)
                                
                                // Добавляем результат сразу, чтобы не потерять при таймауте чанка
                                synchronized(resultsList) {
                                    if (resultsList.none { it.first == guid }) {
                                        resultsList.add(result)
                                    }
                                }
                                
                                if (finalDelay < 500) {
                                    // Атомарно помечаем — остальные корутины пропустят тест
                                    foundFastServer.set(true)
                                }
                                result
                            } catch (e: kotlinx.coroutines.CancellationException) {
                                throw e // Прокидываем CancellationException дальше
                            } catch (e: Exception) {
                                GeekModeLogger.log("NodeTester", "testServers error for $guid" + ": " + e)
                                null
                            }
                        }
                    }
                }
                
                try {
                    jobs.awaitAll()
                } catch (e: kotlinx.coroutines.CancellationException) {
                    GeekModeLogger.log("NodeTester", "Chunk testing timed out: proceeding with partial results (${resultsList.size})")
                }
            }
        }
        if (!currentCoroutineContext().isActive) {
            throw kotlinx.coroutines.CancellationException("Scan cancelled")
        }

        return resultsList.sortedBy { it.third }
    }

    /**
     * Проверяет профиль: поднимает настоящий экземпляр V2Ray-ядра с локальным SOCKS-прокси
     * и делает реальный HTTP-запрос через него.
     */
    suspend fun verifyProfile(
        context: Context,
        guid: String,
        showStatus: Boolean = true,
        customMinMbps: Double? = null,
        customBytes: Long? = null,
        customTimeoutMs: Int? = null,
        ignoreCustomEndpoint: Boolean = true,
        speedOnlyMode: Boolean = false,
        preMeasuredLatencyMs: Long = 0L,
        allowSpeedCheck: Boolean = true
    ): Boolean {
        if (!currentCoroutineContext().isActive) return false
        AndroidEsapManager.recordVerifyOutcome(guid, false, null)

        val speedCheckEnabled = allowSpeedCheck &&
            (customMinMbps != null || MmkvManager.decodeSettingsBool(AppConfig.PREF_PROFILE_SPEED_CHECK_ENABLED, true))
        if (speedOnlyMode && !speedCheckEnabled) {
            if (preMeasuredLatencyMs > 0) {
                MmkvManager.encodeServerTestDelayMillis(guid, preMeasuredLatencyMs)
            }
            AndroidEsapManager.recordVerifyOutcome(guid, true, preMeasuredLatencyMs.takeIf { it > 0L })
            if (showStatus) {
                MessageUtil.sendMsg2UI(context, AppConfig.MSG_UI_STATUS_UPDATE, context.getString(R.string.status_profile_check_passed))
            }
            GeekModeLogger.log("NodeTester", "verifyProfile: v2w-core verified $guid, speedCheck disabled -> skipped Xray")
            return true
        }
        
        // Выделяем свободный локальный порт для SOCKS-прокси
        val port = try {
            ServerSocket(0).use { it.localPort }
        } catch (e: Exception) {
            GeekModeLogger.log("NodeTester", "verifyProfile: failed to allocate port for $guid")
            return false
        }
        com.kiktor.v2whitelist.core.domain.security.LoopbackProxyAuthenticator.allowPort(port)

        val customEndpointEnabled = MmkvManager.decodeSettingsBool(AppConfig.PREF_CUSTOM_ENDPOINT_ENABLED, false)
        val endpointUrl = MmkvManager.decodeSettingsString(AppConfig.PREF_CUSTOM_ENDPOINT_URL)
        val hasCustomEndpoint = customEndpointEnabled && !endpointUrl.isNullOrBlank()
        val endpointE2eCheckEnabled = MmkvManager.decodeSettingsBool(AppConfig.PREF_ENDPOINT_E2E_CHECK_ENABLED, true)
        val effectiveIgnoreCustomEndpoint = if (speedOnlyMode && hasCustomEndpoint) {
            false
        } else {
            ignoreCustomEndpoint
        }

        // Получаем конфиг с реальным SOCKS inbound на выделенном порту
        val configResult = V2rayConfigManager.getV2rayConfig4Speedtest(context, guid, port, effectiveIgnoreCustomEndpoint)
        if (!configResult.status) {
            com.kiktor.v2whitelist.core.domain.security.LoopbackProxyAuthenticator.disallowPort(port)
            GeekModeLogger.log("NodeTester", "verifyProfile: failed to create speedtest config for $guid")
            return false
        }

        if (showStatus && !speedOnlyMode) {
            MessageUtil.sendMsg2UI(context, AppConfig.MSG_UI_STATUS_UPDATE, context.getString(R.string.status_verifying_profile))
        }

        var coreController: CoreController? = null
        var chainedController: CoreController? = null
        var chainedPort = 0
        return try {
            // Запускаем отдельный экземпляр ядра V2Ray
            coreController = V2RayNativeManager.newCoreController(object : CoreCallbackHandler {
                override fun startup(): Long = 0
                override fun shutdown(): Long = 0
                override fun onEmitStatus(p0: Long, p1: String?): Long = 0
            })

            // fd=0: запуск без TUN (только SOCKS прокси на локальном порту)
            coreController.startLoop(configResult.content, 0)

            val profile = MmkvManager.decodeServerConfig(guid)
            val isHysteria = profile?.configType == EConfigType.HYSTERIA2

            // Ждём пока ядро поднимется и установит соединение с сервером
            delay(if (isHysteria) 800L else 500L)
            if (!currentCoroutineContext().isActive) return false

            val baseTimeout = customTimeoutMs ?: (MmkvManager.decodeSettingsString(AppConfig.PREF_PROFILE_SPEED_CHECK_TIMEOUT, "3000")
                               ?.toIntOrNull()?.takeIf { it > 0 } ?: 3_000)
            val timeout = if (isHysteria) maxOf(baseTimeout, 4000) else baseTimeout

            val serviceCheckEnabled = ServiceCheckManager.isServiceCheckEnabled()
            val services = ServiceCheckManager.loadServices().filter { it.enabled }
            val shouldCheckServices = serviceCheckEnabled && services.isNotEmpty()
            val effectiveTimeout = if (shouldCheckServices) maxOf(timeout, 5000) else timeout

            // В режиме speedOnlyMode (v2w-core уже проверил сервисы / E2E / 204) сразу переходим к скорости
            val (elapsed, isSuccess) = if (speedOnlyMode) {
                val measured = if (preMeasuredLatencyMs > 0) preMeasuredLatencyMs else 1L
                GeekModeLogger.log("NodeTester", "verifyProfile: v2w-core verified $guid (${measured}ms) -> Xray speed-only")
                measured to true
            } else if (shouldCheckServices && !(hasCustomEndpoint && effectiveIgnoreCustomEndpoint)) {
                if (showStatus) {
                    MessageUtil.sendMsg2UI(context, AppConfig.MSG_UI_STATUS_UPDATE, context.getString(R.string.status_verifying_services, services.size))
                }
                val results = com.kiktor.v2whitelist.core.domain.servicecheck.ServiceAvailabilityChecker.checkServicesParallel(
                    services = services,
                    socksPort = port,
                    timeoutMs = effectiveTimeout.toLong(),
                    socksUser = SettingsManager.getSocksUser(),
                    socksPass = SettingsManager.getSocksPass()
                )
                val allOk = results.all { it.success }
                val avgLatency = if (allOk && results.isNotEmpty()) results.map { it.latencyMs }.average().toLong() else -1L
                avgLatency to allOk
            } else {
                val (t, _) = SpeedtestManager.testConnection(context, port, timeout)
                t to (t > 0)
            }
            
            if (!currentCoroutineContext().isActive) return false

            if (!isSuccess || elapsed <= 0) {
                GeekModeLogger.log("NodeTester", "verifyProfile: check failed for $guid (elapsed=$elapsed, success=$isSuccess)")
                false
            } else {
                GeekModeLogger.log("NodeTester", "verifyProfile: server $guid is working, latency = ${elapsed}ms")
                MmkvManager.encodeServerTestDelayMillis(guid, elapsed)
                AndroidEsapManager.recordVerifyOutcome(guid, true, elapsed)

                // --- Предпоследний этап: цепочка к конечному узлу (для e2e-проверки и замера скорости) ---
                var testPortForSpeed = port

                if (!speedOnlyMode && effectiveIgnoreCustomEndpoint && hasCustomEndpoint) {
                    if (showStatus) {
                        MessageUtil.sendMsg2UI(context, AppConfig.MSG_UI_STATUS_UPDATE,
                            context.getString(R.string.status_verifying_endpoint))
                    }

                    chainedPort = try {
                        ServerSocket(0).use { it.localPort }
                    } catch (e: Exception) {
                        GeekModeLogger.log("NodeTester", "verifyProfile: failed to allocate chained port for $guid")
                        return false
                    }
                    com.kiktor.v2whitelist.core.domain.security.LoopbackProxyAuthenticator.allowPort(chainedPort)

                    val chainedConfig = V2rayConfigManager.getV2rayConfig4Speedtest(context, guid, chainedPort, ignoreCustomEndpoint = false)
                    if (!chainedConfig.status) {
                        GeekModeLogger.log("NodeTester", "verifyProfile: failed to create chained config for $guid")
                        return false
                    }

                    try {
                        chainedController = V2RayNativeManager.newCoreController(object : CoreCallbackHandler {
                            override fun startup(): Long = 0
                            override fun shutdown(): Long = 0
                            override fun onEmitStatus(p0: Long, p1: String?): Long = 0
                        })
                        chainedController.startLoop(chainedConfig.content, 0)
                        delay(if (isHysteria) 800L else 500L)
                        if (!currentCoroutineContext().isActive) {
                            chainedController?.stopLoop()
                            return false
                        }

                        if (endpointE2eCheckEnabled) {
                            val (chainedElapsed, _) = SpeedtestManager.testConnection(context, chainedPort, maxOf(timeout, 6000))
                            if (chainedElapsed <= 0) {
                                GeekModeLogger.log("NodeTester", "verifyProfile: ⚠️ e2e check through custom endpoint FAILED for server $guid")
                                AndroidEsapManager.recordVerifyOutcome(guid, false, null)
                                chainedController?.stopLoop()
                                return false
                            }

                            MmkvManager.encodeServerTestDelayMillis(guid, chainedElapsed)
                            AndroidEsapManager.recordVerifyOutcome(guid, true, chainedElapsed)
                            GeekModeLogger.log("NodeTester", "verifyProfile: e2e custom endpoint check PASSED (${chainedElapsed}ms)")
                        }
                        testPortForSpeed = chainedPort
                    } catch (e: Exception) {
                        GeekModeLogger.log("NodeTester", "verifyProfile: exception during custom endpoint e2e check: ${e.message}")
                        chainedController?.stopLoop()
                        return false
                    }
                }

                // --- Тест скорости (если включён) ---
                val speedCheckEnabled = allowSpeedCheck &&
                    (customMinMbps != null || MmkvManager.decodeSettingsBool(AppConfig.PREF_PROFILE_SPEED_CHECK_ENABLED, true))
                if (speedCheckEnabled) {
                    val bytes = customBytes ?: (MmkvManager.decodeSettingsString(AppConfig.PREF_PROFILE_SPEED_CHECK_BYTES, "2000000")
                                       ?.toLongOrNull()?.takeIf { it > 0 } ?: 2_000_000L)
                    val minMbps = customMinMbps ?: (MmkvManager.decodeSettingsString(AppConfig.PREF_PROFILE_MIN_SPEED_MBPS, "1.0")
                        ?.trim()?.replace(',', '.')?.toDoubleOrNull() ?: 1.0)

                    if (showStatus) {
                        MessageUtil.sendMsg2UI(context, AppConfig.MSG_UI_STATUS_UPDATE,
                            context.getString(R.string.status_speed_check_running))
                    }

                    val mbps = SpeedtestManager.measureSpeedThroughProxy(testPortForSpeed, bytes, timeout)
                    if (mbps != null) {
                        AndroidEsapManager.recordMeasuredSpeed(guid, mbps)
                    }
                    
                    if (!currentCoroutineContext().isActive) return false
                    
                    if (mbps != null) {
                        val mbpsStr = "%.1f".format(mbps)
                        if (minMbps > 0 && mbps < minMbps) {
                            GeekModeLogger.log("NodeTester", "verifyProfile: speed for $guid = ${mbpsStr} Mbps is below minimum threshold ${minMbps} Mbps, rejecting server")
                            if (showStatus) {
                                MessageUtil.sendMsg2UI(context, AppConfig.MSG_UI_STATUS_UPDATE,
                                    context.getString(R.string.status_profile_speed_too_low, mbpsStr, "%.1f".format(minMbps)))
                            }
                            return false
                        }
                        GeekModeLogger.log("NodeTester", "verifyProfile: speed for $guid = ${mbpsStr} Мбит/с")
                        if (showStatus) {
                            MessageUtil.sendMsg2UI(context, AppConfig.MSG_UI_STATUS_UPDATE,
                                context.getString(R.string.status_profile_check_passed_speed, mbpsStr))
                        }
                    } else {
                        GeekModeLogger.log("NodeTester", "verifyProfile: speed test failed for $guid (see [SpeedTest] log for exact reason)")
                        if (minMbps > 0) {
                            GeekModeLogger.log("NodeTester", "verifyProfile: speed check failed and minMbps > 0, rejecting server $guid")
                            return false
                        }
                        if (hasCustomEndpoint && (speedOnlyMode || !endpointE2eCheckEnabled)) {
                            val (fallbackChainElapsed, _) = SpeedtestManager.testConnection(context, testPortForSpeed, maxOf(timeout, 6000))
                            if (fallbackChainElapsed <= 0) {
                                GeekModeLogger.log("NodeTester", "verifyProfile: speed test and fallback e2e check through custom endpoint failed for $guid -> rejecting")
                                return false
                            }
                        }
                        if (showStatus) {
                            MessageUtil.sendMsg2UI(context, AppConfig.MSG_UI_STATUS_UPDATE,
                                context.getString(R.string.status_profile_check_passed))
                        }
                    }
                } else {
                    if (showStatus) {
                        MessageUtil.sendMsg2UI(context, AppConfig.MSG_UI_STATUS_UPDATE,
                            context.getString(R.string.status_profile_check_passed))
                    }
                }

                true
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            GeekModeLogger.log("NodeTester", "verifyProfile: exception for $guid: ${e.message}")
            false
        } finally {
            com.kiktor.v2whitelist.core.domain.security.LoopbackProxyAuthenticator.disallowPort(port)
            if (chainedPort > 0) {
                com.kiktor.v2whitelist.core.domain.security.LoopbackProxyAuthenticator.disallowPort(chainedPort)
            }
            // Обязательно останавливаем ядро чтобы освободить порт и ресурсы
            try {
                coreController?.stopLoop()
            } catch (_: Exception) {}
            try {
                chainedController?.stopLoop()
            } catch (_: Exception) {}
        }
    }

    fun verifyAndCacheLeftovers(
        context: Context,
        candidates: List<Triple<String, ProfileItem, Long>>,
        speedOnlyMode: Boolean = false
    ) {
        val policy = NetworkControlManager.getPolicy()
        if (!policy.vipBackgroundCacheEnabled) {
            NetworkControlManager.recordBlocked(
                com.kiktor.v2whitelist.core.model.logger.ServiceNetworkModule.VIP_CACHE,
                "vip-background-cache",
                "Disabled by NetworkControl policy"
            )
            return
        }
        val limitedCandidates = candidates.take(policy.vipBackgroundCacheMaxCount.coerceIn(1, 10))
        val withSpeedtest = policy.vipBackgroundCacheWithSpeedtest
        CoroutineScope(Dispatchers.IO).launch {
            kotlinx.coroutines.withTimeoutOrNull(30_000L) {
                val profileCheckEnabled = MmkvManager.decodeSettingsBool(AppConfig.PREF_PROFILE_CHECK_ENABLED, true)
                for (candidate in limitedCandidates) {
                    if (!isActive) break
                    if (MmkvManager.getVipCache().size >= MmkvManager.getVipCacheLimit()) break
                    if (profileCheckEnabled) {
                        val passed = verifyProfile(
                            context = context,
                            guid = candidate.first,
                            showStatus = false,
                            speedOnlyMode = speedOnlyMode,
                            preMeasuredLatencyMs = candidate.third,
                            allowSpeedCheck = withSpeedtest
                        )
                        com.kiktor.v2whitelist.core.model.logger.ServiceNetworkAuditLog.record(
                            module = com.kiktor.v2whitelist.core.model.logger.ServiceNetworkModule.VIP_CACHE,
                            hostOrUrl = candidate.second.server ?: candidate.second.remarks,
                            route = com.kiktor.v2whitelist.core.model.logger.NetworkAuditRoute.VPN,
                            status = if (passed) {
                                com.kiktor.v2whitelist.core.model.logger.NetworkAuditStatus.OK
                            } else {
                                com.kiktor.v2whitelist.core.model.logger.NetworkAuditStatus.ERROR
                            },
                            detail = if (withSpeedtest) "verify+speed" else "verify-lite"
                        )
                        if (passed) {
                            GeekModeLogger.log("NodeTester", "Background: added ${candidate.second.remarks} to Top cache")
                            MmkvManager.addVipServer(candidate.first)
                        }
                    } else {
                        GeekModeLogger.log("NodeTester", "Background: added ${candidate.second.remarks} to Top cache (no deep check)")
                        MmkvManager.addVipServer(candidate.first)
                    }
                }
            }
        }
    }

    fun buildProportionalChunks(servers: List<Pair<String, ProfileItem>>): List<List<Pair<String, ProfileItem>>> {
        return ChunkingHelper.buildProportionalChunks(servers)
    }
}
