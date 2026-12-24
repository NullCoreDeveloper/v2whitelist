package com.kiktor.v2whitelist.handler

import android.content.Context
import com.kiktor.v2whitelist.AppConfig
import com.kiktor.v2whitelist.R
import com.kiktor.v2whitelist.core.domain.esap.EsapJsonCodec
import com.kiktor.v2whitelist.core.domain.esap.EsapNetworkContext
import com.kiktor.v2whitelist.core.domain.esap.V2WStrategyPreferences
import com.kiktor.v2whitelist.core.domain.esap.V2WStrategySnapshot
import com.kiktor.v2whitelist.dto.ProfileItem
import libv2ray.Libv2ray
import libv2ray.V2WScanCallback
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.isActive
import org.json.JSONArray
import org.json.JSONObject
import kotlin.coroutines.resumeWithException

object V2WScannerEngine {

    internal data class V2WScanCandidate(
        val guid: String,
        val profile: ProfileItem,
        val delay: Long,
        val checkedByV2W: Boolean
    )

    private fun stripQueryParam(url: String, key: String): String {
        return url.replace(Regex("""([?&])${Regex.escape(key)}=[^&#]+(&?)""")) { match ->
            val prefix = match.groupValues[1]
            val suffix = match.groupValues[2]
            when {
                prefix == "?" && suffix == "&" -> "?"
                prefix == "&" && suffix == "&" -> "&"
                else -> ""
            }
        }
    }

    internal fun appendStrategyOptions(
        root: JSONObject,
        strategyPreferences: V2WStrategyPreferences?,
        strategySnapshot: V2WStrategySnapshot?
    ) {
        strategyPreferences?.dialStartsPerSec?.takeIf { it != 0 }?.let {
            root.put("dial_starts_per_sec", it)
        }
        strategyPreferences?.dialBurst?.takeIf { it > 0 }?.let {
            root.put("dial_burst", it)
        }
        strategyPreferences?.hedgeDelayMs?.takeIf { it != 0 }?.let {
            root.put("hedge_delay_ms", it)
        }
        strategyPreferences?.preferredStrategy?.trim()?.takeIf { it.isNotEmpty() }?.let {
            root.put("preferred_strategy", it)
        }
        strategySnapshot?.let { snap ->
            runCatching {
                root.put("strategy_snapshot", JSONObject(EsapJsonCodec.encodeStrategySnapshot(snap)))
            }
        }
    }

    internal fun fetchLastStrategySnapshot(): V2WStrategySnapshot? {
        val raw = runCatching {
            Libv2ray::class.java.getMethod("getLastV2WStrategySnapshotJSON").invoke(null) as? String
        }.getOrNull()?.trim()
        if (raw.isNullOrEmpty()) return null
        return EsapJsonCodec.decodeStrategySnapshot(raw)
    }

    internal fun captureAndSaveStrategySnapshot(
        context: Context,
        networkContext: EsapNetworkContext
    ) {
        fetchLastStrategySnapshot()?.let { snapshot ->
            AndroidEsapManager.recordStrategySnapshot(context, networkContext, snapshot)
        }
    }

    internal fun buildV2wOptionsHeader(
        tcpConcurrency: Int,
        verifyConcurrency: Int,
        strategyPreferences: V2WStrategyPreferences? = null,
        strategySnapshot: V2WStrategySnapshot? = null
    ): String {
        val customEpEnabled = MmkvManager.decodeSettingsBool(AppConfig.PREF_CUSTOM_ENDPOINT_ENABLED, false)
        val endpointUrl = if (customEpEnabled) {
            MmkvManager.decodeSettingsString(AppConfig.PREF_CUSTOM_ENDPOINT_URL).orEmpty()
        } else {
            ""
        }
        val endpointE2e = MmkvManager.decodeSettingsBool(AppConfig.PREF_ENDPOINT_E2E_CHECK_ENABLED, true)
        val serviceCheckEnabled = ServiceCheckManager.isServiceCheckEnabled()
        val services = ServiceCheckManager.loadServices()
        val destUrl = MmkvManager.decodeSettingsString(AppConfig.PREF_DELAY_TEST_URL)
            ?.trim()
            ?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
            ?: AppConfig.DELAY_TEST_URL

        val servicesArray = JSONArray()
        for (svc in services) {
            servicesArray.put(
                JSONObject().apply {
                    put("id", svc.id)
                    put("name", svc.name)
                    put("url", svc.url)
                    put("enabled", svc.enabled)
                    put("isCustom", svc.isCustom)
                }
            )
        }

        val root = JSONObject().apply {
            put("tcp_concurrency", tcpConcurrency)
            put("verify_concurrency", verifyConcurrency)
            put("timeout_sec", 6)
            put("dest_url", destUrl)
            put("endpoint_url", endpointUrl)
            put("endpoint_e2e", endpointE2e)
            put("service_check", serviceCheckEnabled && endpointUrl.isBlank())
            put("services", servicesArray)
            appendStrategyOptions(this, strategyPreferences, strategySnapshot)
        }
        return "#v2w-opts:${root}"
    }

    internal fun buildScanPayloadAndMap(
        servers: List<Pair<String, ProfileItem>>,
        fullVerifyMode: Boolean,
        tcpConcurrency: Int,
        verifyConcurrency: Int,
        strategyPreferences: V2WStrategyPreferences? = null,
        strategySnapshot: V2WStrategySnapshot? = null
    ): Pair<String, Map<String, Pair<String, ProfileItem>>> {
        val sb = java.lang.StringBuilder()
        if (fullVerifyMode) {
            sb.append(
                buildV2wOptionsHeader(
                    tcpConcurrency = tcpConcurrency,
                    verifyConcurrency = verifyConcurrency,
                    strategyPreferences = strategyPreferences,
                    strategySnapshot = strategySnapshot
                )
            ).append("\n")
        }
        val urlToGuid = mutableMapOf<String, Pair<String, ProfileItem>>()
        for (server in servers) {
            val cachedProfile = ServerListStore.getCachedProfile(server.first)
            val url = if (cachedProfile != null) {
                AngConfigManager.shareConfig(cachedProfile)
            } else {
                AngConfigManager.shareConfig(server.first)
            }
            if (url.isNotEmpty()) {
                sb.append(url).append("\n")
                urlToGuid[url] = server
            }
        }
        return sb.toString() to urlToGuid
    }

    internal fun resolveAndTagScanResult(
        configUrl: String,
        delay: Long,
        fullVerifyMode: Boolean,
        urlToGuid: Map<String, Pair<String, ProfileItem>>,
        servers: List<Pair<String, ProfileItem>>
    ): V2WScanCandidate? {
        val cleanUrl = configUrl.trim()
        if (cleanUrl.isEmpty()) return null
        val checkedByV2W = fullVerifyMode && Regex("""[?&]v2w_checked=[^&#]+""").containsMatchIn(cleanUrl)
        val cleanWithoutChecked = stripQueryParam(cleanUrl, "v2w_checked")
        val isFragTcp = cleanWithoutChecked.contains("v2w_fragment=tcp") || cleanWithoutChecked.contains("⚡[FRAG:TCP]") || cleanWithoutChecked.contains("[FRAG:TCP]")
        val isFragRecord = cleanWithoutChecked.contains("v2w_fragment=record") || cleanWithoutChecked.contains("⚡[FRAG:RECORD]") || cleanWithoutChecked.contains("[FRAG:RECORD]")

        // Ищем сопоставление: точное, без параметров v2w_checked/v2w_fragment и без хэша remarks
        var item = urlToGuid[cleanWithoutChecked]
        if (item == null) {
            val baseWithoutFragParam = stripQueryParam(cleanWithoutChecked, "v2w_fragment")
            item = urlToGuid[baseWithoutFragParam]
                ?: urlToGuid[baseWithoutFragParam.substringBefore('#')]
                ?: urlToGuid[cleanWithoutChecked.substringBefore('#')]
        }
        if (item == null) {
            try {
                val uri = android.net.Uri.parse(cleanWithoutChecked)
                val host = uri.host?.lowercase()
                val port = uri.port.toString()
                if (!host.isNullOrEmpty() && port != "-1") {
                    item = servers.find {
                        it.second.server?.lowercase() == host && it.second.serverPort == port
                    }
                }
            } catch (_: Exception) {}
        }

        if (item == null) return null

        val profile = item.second
        if (isFragTcp) {
            profile.fragmentEnabled = true
            profile.fragmentPackets = "1-3"
            profile.fragmentLength = "50-100"
            profile.fragmentInterval = "10-20"
            if (!profile.remarks.contains("[FRAG:")) {
                profile.remarks = "${profile.remarks} ⚡[FRAG:TCP]"
            }
            MmkvManager.encodeServerConfig(item.first, profile)
            ServerListStore.updateProfileInMemory(item.first, profile)
        } else if (isFragRecord) {
            profile.fragmentEnabled = true
            profile.fragmentPackets = "tlshello"
            profile.fragmentLength = "50-100"
            profile.fragmentInterval = "10-20"
            if (!profile.remarks.contains("[FRAG:")) {
                profile.remarks = "${profile.remarks} ⚡[FRAG:RECORD]"
            }
            MmkvManager.encodeServerConfig(item.first, profile)
            ServerListStore.updateProfileInMemory(item.first, profile)
        }

        return V2WScanCandidate(item.first, profile, delay, checkedByV2W)
    }

    suspend fun runV2WCoreScan(
        context: Context,
        servers: List<Pair<String, ProfileItem>>,
        isStartup: Boolean,
        internetStatus: Int = 0,
        sendStatus: (String) -> Unit,
        connectToBest: suspend (Triple<String, ProfileItem, Long>, Boolean) -> Unit,
        showInitStatus: Boolean = true,
        showNoServersStatus: Boolean = true,
        cacheLeftovers: Boolean = true,
        onCandidateRejected: ((String, ProfileItem) -> Unit)? = null,
        onCandidateConnected: ((String, ProfileItem) -> Unit)? = null
    ): Boolean = coroutineScope {
        
        val concurrency = MmkvManager.getV2wCoreConcurrency()
        val tcpConcurrency = MmkvManager.getV2wTcpConcurrency()
        val fullVerifyMode = MmkvManager.isV2wFullVerifyMode()
        val profileCheckEnabled = MmkvManager.decodeSettingsBool(AppConfig.PREF_PROFILE_CHECK_ENABLED, true)
        val esapMode = AndroidEsapManager.resolveCurrentMode()
        val esapContext = AndroidEsapManager.resolveNetworkContext(internetStatus)
        val (strategyPrefs, strategySnap) = AndroidEsapManager.getStrategySettings(context, esapContext)
        val isExitNodeMode = (esapMode == com.kiktor.v2whitelist.core.domain.esap.EsapMode.EXIT_NODE)
        val esapRegexMap = AndroidEsapManager.buildGroupRegexMap()

        if (showInitStatus && internetStatus == 0) {
            sendStatus(context.getString(R.string.v2w_core_init))
        }

        val (payload, urlToGuid) = buildScanPayloadAndMap(
            servers = servers,
            fullVerifyMode = fullVerifyMode,
            tcpConcurrency = tcpConcurrency,
            verifyConcurrency = concurrency,
            strategyPreferences = strategyPrefs,
            strategySnapshot = strategySnap
        )

        if (urlToGuid.isEmpty()) return@coroutineScope false

        val channel = Channel<V2WScanCandidate>(Channel.UNLIMITED)
        val scanContinuation = java.util.concurrent.atomic.AtomicReference<kotlinx.coroutines.CancellableContinuation<Unit>?>(null)
        val seenGuids = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        val callback = object : V2WScanCallback {
            override fun onServerSuccess(configUrl: String?, delay: Long) {
                val cont = scanContinuation.get()
                if (cont?.isActive != true) return // Жесткий игнор после отмены
                
                if (configUrl != null) {
                    val candidate = resolveAndTagScanResult(
                        configUrl = configUrl,
                        delay = delay,
                        fullVerifyMode = fullVerifyMode,
                        urlToGuid = urlToGuid,
                        servers = servers
                    )
                    if (candidate != null && seenGuids.add(candidate.guid)) {
                        GeekModeLogger.log("v2w-core", "Node responded: ${candidate.profile.remarks} (${delay}ms, v2wChecked=${candidate.checkedByV2W})")
                        AndroidEsapManager.recordSmartConnectCandidateIfAbsent(
                            guid = candidate.guid,
                            profile = candidate.profile,
                            alive = true,
                            latencyMs = candidate.delay.takeIf { it > 0L },
                            isExitNode = isExitNodeMode,
                            serviceCount = 0,
                            regexMap = esapRegexMap
                        )
                        channel.trySend(candidate)
                    }
                }
            }

            override fun onScanComplete(totalSuccess: Long, totalFailed: Long) {
                val cont = scanContinuation.get()
                if (cont?.isActive != true) return // Жесткий игнор после отмены
                
                GeekModeLogger.log("v2w-core", "Scan complete. Success: $totalSuccess, Failed: $totalFailed")
                if (cont.isActive) {
                    cont.resume(Unit) { }
                }
            }
        }

        var connected = false
        val stoppedAfterMatch = java.util.concurrent.atomic.AtomicBoolean(false)
        
        try {
            coroutineScope {
                val scannerJob = launch(Dispatchers.IO) {
                    try {
                        kotlinx.coroutines.suspendCancellableCoroutine<Unit> { cont ->
                            scanContinuation.set(cont)
                            cont.invokeOnCancellation {
                                if (stoppedAfterMatch.get()) {
                                    GeekModeLogger.log("v2w-core", "Scan stopped after finding a working node")
                                } else {
                                    GeekModeLogger.log("v2w-core", "Scan cancelled, forcing stop...")
                                }
                                Libv2ray.stopV2WScanner()
                            }
                            
                            kotlin.concurrent.thread {
                                try {
                                    Libv2ray.runV2WScanner(payload, concurrency.toLong(), callback)
                                } catch (e: Exception) {
                                    if (cont.isActive) {
                                        cont.resumeWithException(e)
                                    }
                                }
                            }
                        }
                    } catch (e: Exception) {
                        if (e is kotlinx.coroutines.CancellationException) throw e
                        GeekModeLogger.log("v2w-core", "error: ${e.message}")
                    } finally {
                        channel.close()
                    }
                }

                for (candidate in channel) {
                    if (!isActive) break
                    val candidateTriple = Triple(candidate.guid, candidate.profile, candidate.delay)
                    
                    if (profileCheckEnabled) {
                        if (
                            NodeTesterManager.verifyProfile(
                                context = context,
                                guid = candidate.guid,
                                showStatus = (showInitStatus && internetStatus == 0),
                                speedOnlyMode = candidate.checkedByV2W,
                                preMeasuredLatencyMs = candidate.delay
                            )
                        ) {
                            GeekModeLogger.log("v2w-core", "Connecting to verified node: ${candidate.profile.remarks}")
                            onCandidateConnected?.invoke(candidate.guid, candidate.profile)
                            stoppedAfterMatch.set(true)
                            scannerJob.cancel()
                            connectToBest(candidateTriple, isStartup)
                            connected = true
                            break
                        } else {
                            val outcome = AndroidEsapManager.consumeVerifyOutcome(candidate.guid)
                            val isAlive = outcome?.first ?: candidate.checkedByV2W
                            val resolvedLatency = outcome?.second ?: candidate.delay.takeIf { it > 0L }
                            AndroidEsapManager.recordSmartConnectCandidate(
                                guid = candidate.guid,
                                profile = candidate.profile,
                                alive = isAlive,
                                latencyMs = resolvedLatency,
                                isExitNode = isExitNodeMode,
                                serviceCount = 0,
                                regexMap = esapRegexMap
                            )
                            onCandidateRejected?.invoke(candidate.guid, candidate.profile)
                            if (showInitStatus && internetStatus == 0) {
                                sendStatus(context.getString(R.string.status_profile_check_failed))
                            }
                        }
                    } else {
                        GeekModeLogger.log("v2w-core", "Connecting to node (no profile check): ${candidate.profile.remarks}")
                        onCandidateConnected?.invoke(candidate.guid, candidate.profile)
                        stoppedAfterMatch.set(true)
                        scannerJob.cancel()
                        connectToBest(candidateTriple, isStartup)
                        connected = true
                        break
                    }
                }
            }
        } finally {
            Libv2ray.stopV2WScanner()
            captureAndSaveStrategySnapshot(context, esapContext)
        }

        if (connected) {
            if (cacheLeftovers) {
                // Drain the channel for any extra servers that succeeded before we stopped the scanner
                val leftovers = mutableListOf<Triple<String, ProfileItem, Long>>()
                var leftoverSpeedOnly = false
                while (true) {
                    val item = channel.tryReceive().getOrNull() ?: break
                    leftovers.add(Triple(item.guid, item.profile, item.delay))
                    if (item.checkedByV2W) {
                        leftoverSpeedOnly = true
                    }
                }
                if (leftovers.isNotEmpty()) {
                    GeekModeLogger.log("SmartConnect", "v2w-core: found ${leftovers.size} leftover servers, sending to Top cache verification")
                    NodeTesterManager.verifyAndCacheLeftovers(
                        context = context.applicationContext,
                        candidates = leftovers,
                        speedOnlyMode = leftoverSpeedOnly
                    )
                }
            }
            return@coroutineScope true
        }

        // If no working server was found across all servers, report status if fallback is disabled
        if (showNoServersStatus && !MmkvManager.isV2wFallbackEnabled()) {
            sendStatus(context.getString(R.string.status_no_servers))
        }
        return@coroutineScope false
    }

    /**
     * Фоновый поиск одного рабочего резервного узла для мульти-туннеля (Hot-Standby) через v2w-core.
     * Использует щадящую конкурентность и останавливает скан сразу после первого прошедшего верификацию узла.
     */
    suspend fun findFirstVerifiedStandby(
        context: Context,
        servers: List<Pair<String, ProfileItem>>,
        shouldContinue: () -> Boolean
    ): Pair<String, ProfileItem>? = coroutineScope {
        if (servers.isEmpty() || !shouldContinue()) return@coroutineScope null

        val verifyConcurrency = MmkvManager.getV2wCoreConcurrency().coerceIn(8, 20)
        val tcpConcurrency = MmkvManager.getV2wTcpConcurrency().coerceIn(24, 60)
        val fullVerifyMode = MmkvManager.isV2wFullVerifyMode()
        val profileCheckEnabled = MmkvManager.decodeSettingsBool(AppConfig.PREF_PROFILE_CHECK_ENABLED, true)
        val esapContext = AndroidEsapManager.resolveNetworkContext()
        val (strategyPrefs, strategySnap) = AndroidEsapManager.getStrategySettings(context, esapContext)

        val (payload, urlToGuid) = buildScanPayloadAndMap(
            servers = servers,
            fullVerifyMode = fullVerifyMode,
            tcpConcurrency = tcpConcurrency,
            verifyConcurrency = verifyConcurrency,
            strategyPreferences = strategyPrefs,
            strategySnapshot = strategySnap
        )
        if (urlToGuid.isEmpty()) return@coroutineScope null

        val channel = Channel<V2WScanCandidate>(Channel.UNLIMITED)
        val scanContinuation = java.util.concurrent.atomic.AtomicReference<kotlinx.coroutines.CancellableContinuation<Unit>?>(null)
        val seenGuids = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

        val callback = object : V2WScanCallback {
            override fun onServerSuccess(configUrl: String?, delay: Long) {
                val cont = scanContinuation.get()
                if (cont?.isActive != true || !shouldContinue()) return
                if (configUrl != null) {
                    val candidate = resolveAndTagScanResult(
                        configUrl = configUrl,
                        delay = delay,
                        fullVerifyMode = fullVerifyMode,
                        urlToGuid = urlToGuid,
                        servers = servers
                    )
                    if (candidate != null && seenGuids.add(candidate.guid)) {
                        GeekModeLogger.log("MultiTunnel", "v2w-core standby hit: ${candidate.profile.remarks} (${delay}ms, v2wChecked=${candidate.checkedByV2W})")
                        channel.trySend(candidate)
                    }
                }
            }

            override fun onScanComplete(totalSuccess: Long, totalFailed: Long) {
                val cont = scanContinuation.get()
                if (cont?.isActive != true) return
                GeekModeLogger.log("MultiTunnel", "v2w-core standby scan complete: success=$totalSuccess, failed=$totalFailed")
                if (cont.isActive) {
                    cont.resume(Unit) { }
                }
            }
        }

        var winner: Pair<String, ProfileItem>? = null
        try {
            coroutineScope {
                val scannerJob = launch(Dispatchers.IO) {
                    try {
                        kotlinx.coroutines.suspendCancellableCoroutine<Unit> { cont ->
                            scanContinuation.set(cont)
                            cont.invokeOnCancellation {
                                Libv2ray.stopV2WScanner()
                            }
                            kotlin.concurrent.thread {
                                try {
                                    Libv2ray.runV2WScanner(payload, verifyConcurrency.toLong(), callback)
                                } catch (e: Exception) {
                                    if (cont.isActive) {
                                        cont.resumeWithException(e)
                                    }
                                }
                            }
                        }
                    } catch (e: Exception) {
                        if (e is kotlinx.coroutines.CancellationException) throw e
                        GeekModeLogger.log("MultiTunnel", "v2w-core standby error: ${e.message}")
                    } finally {
                        channel.close()
                    }
                }

                for (candidate in channel) {
                    if (!isActive || !shouldContinue()) break
                    val ok = if (profileCheckEnabled) {
                        NodeTesterManager.verifyProfile(
                            context = context,
                            guid = candidate.guid,
                            showStatus = false,
                            speedOnlyMode = candidate.checkedByV2W,
                            preMeasuredLatencyMs = candidate.delay
                        )
                    } else {
                        true
                    }
                    if (ok) {
                        winner = candidate.guid to candidate.profile
                        scannerJob.cancel()
                        break
                    }
                }
                if (scannerJob.isActive) {
                    scannerJob.cancel()
                }
            }
        } finally {
            Libv2ray.stopV2WScanner()
            captureAndSaveStrategySnapshot(context, esapContext)
        }

        winner
    }
}
