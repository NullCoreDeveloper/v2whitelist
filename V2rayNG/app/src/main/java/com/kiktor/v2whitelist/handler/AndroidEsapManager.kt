package com.kiktor.v2whitelist.handler

import android.content.Context
import com.kiktor.v2whitelist.AppConfig
import com.kiktor.v2whitelist.core.domain.esap.EsapAggregator
import com.kiktor.v2whitelist.core.domain.esap.EsapGradientRanker
import com.kiktor.v2whitelist.core.domain.esap.EsapJsonCodec
import com.kiktor.v2whitelist.core.domain.esap.EsapMode
import com.kiktor.v2whitelist.core.domain.esap.EsapNetworkContext
import com.kiktor.v2whitelist.core.domain.esap.EsapPrecomputedWeights
import com.kiktor.v2whitelist.core.domain.esap.EsapReport
import com.kiktor.v2whitelist.core.domain.esap.EsapReportSource
import com.kiktor.v2whitelist.core.domain.esap.EsapServerSample
import com.kiktor.v2whitelist.core.domain.esap.EsapSessionStabilityEvent
import com.kiktor.v2whitelist.core.domain.esap.EsapStoreState
import com.kiktor.v2whitelist.core.model.PersonalServersConfig
import com.kiktor.v2whitelist.core.model.ProfileItem
import com.kiktor.v2whitelist.core.model.inspection.ServerInspectionInfo
import com.kiktor.v2whitelist.core.subscription.model.CustomSubData
import com.kiktor.v2whitelist.core.subscription.tag.ServerTagResolver
import com.kiktor.v2whitelist.util.JsonUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Android-менеджер ЭСАП / ASAP:
 * персистентность в `filesDir/esap_state.json`, фоновый предрасчёт весов,
 * градиентная выборка и учёт стабильности живых сессий.
 */
object AndroidEsapManager {

    private const val FILE_NAME = "esap_state.json"

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    @Volatile
    private var lastKnownContext: EsapNetworkContext? = null

    private val stateLock = Any()
    private val _state = MutableStateFlow(EsapStoreState())
    val state: StateFlow<EsapStoreState> = _state.asStateFlow()

    @Volatile
    private var loadedFromDisk = false

    @Volatile
    private var appFilesDir: File? = null

    private val precomputedCache = ConcurrentHashMap<Pair<EsapNetworkContext, EsapMode>, EsapPrecomputedWeights>()
    private val recentSpeedByGuid = ConcurrentHashMap<String, Double>()
    private val lastVerifyOutcomeByGuid = ConcurrentHashMap<String, Pair<Boolean, Long?>>()
    private val smartConnectSamples = ConcurrentHashMap<String, EsapServerSample>()

    private data class ActiveSession(
        val guid: String,
        val subscriptionId: String,
        val subscriptionName: String,
        val tag: String,
        val sni: String,
        val networkContext: EsapNetworkContext,
        val mode: EsapMode,
        val startedAtMs: Long
    )

    @Volatile
    private var activeSession: ActiveSession? = null

    fun ensureLoaded(context: Context) {
        val dir = context.applicationContext.filesDir
        appFilesDir = dir
        if (loadedFromDisk) return
        synchronized(stateLock) {
            if (loadedFromDisk) return
            val file = File(dir, FILE_NAME)
            _state.value = runCatching {
                if (!file.exists()) EsapStoreState()
                else EsapJsonCodec.decodeState(file.readText(Charsets.UTF_8))
            }.getOrElse { EsapStoreState() }
            loadedFromDisk = true
        }
    }

    fun buildGroupRegexMap(): Map<String, String> {
        val map = mutableMapOf<String, String>()
        val raw = MmkvManager.decodeSettingsString(AppConfig.PREF_CUSTOM_SUB_URLS)
        if (!raw.isNullOrEmpty()) {
            val subs = runCatching {
                JsonUtil.fromJson(raw, Array<CustomSubData>::class.java)?.toList().orEmpty()
            }.getOrDefault(emptyList())
            for (sub in subs) {
                if (sub.groupRegex.isNotBlank()) {
                    map[sub.id] = sub.groupRegex
                    map[sub.name] = sub.groupRegex
                    map["custom_sub_${sub.id}"] = sub.groupRegex
                }
            }
        }
        return map
    }

    fun resolveNetworkContext(internetStatus: Int? = null): EsapNetworkContext {
        if (internetStatus != null) {
            if (internetStatus == 2) {
                return lastKnownContext ?: EsapNetworkContext.BLACKLIST
            }
            val resolved = EsapNetworkContext.fromInternetStatus(internetStatus)
            lastKnownContext = resolved
            return resolved
        }
        return lastKnownContext ?: EsapNetworkContext.BLACKLIST
    }

    fun resolveCurrentMode(
        isEndpointActive: Boolean? = null,
        isServiceCheckEnabled: Boolean? = null
    ): EsapMode {
        val ep = isEndpointActive ?: (
            MmkvManager.decodeSettingsBool(AppConfig.PREF_CUSTOM_ENDPOINT_ENABLED, false) &&
                !MmkvManager.decodeSettingsString(AppConfig.PREF_CUSTOM_ENDPOINT_URL).isNullOrBlank() &&
                PersonalServersManager.getConfig().exitNodeEnabled
            )
        if (ep) return EsapMode.EXIT_NODE
        val svc = isServiceCheckEnabled ?: ServiceCheckManager.isServiceCheckEnabled()
        return if (svc) EsapMode.SERVICES else EsapMode.STANDARD
    }

    fun precomputeAllAsync(context: Context) {
        ensureLoaded(context)
        scope.launch(Dispatchers.Default) {
            val guids = MmkvManager.decodeServerList()
            if (guids.isEmpty()) {
                precomputedCache.clear()
                return@launch
            }
            val pairs = guids.mapNotNull { g ->
                MmkvManager.decodeServerConfig(g)?.let { g to it }
            }
            precomputeAllSync(pairs, buildGroupRegexMap())
        }
    }

    private fun precomputeAllSync(
        servers: List<Pair<String, ProfileItem>>,
        regexMap: Map<String, String>
    ) {
        if (servers.isEmpty()) {
            precomputedCache.clear()
            return
        }
        val snapshot = _state.value
        val metas = servers.map { (guid, profile) ->
            EsapGradientRanker.extractMeta(guid, profile, regexMap)
        }
        for (ctx in EsapNetworkContext.entries) {
            for (mode in EsapMode.entries) {
                precomputedCache[ctx to mode] = EsapGradientRanker.precomputeWeights(
                    state = snapshot,
                    servers = metas,
                    networkContext = ctx,
                    mode = mode
                )
            }
        }
    }

    fun rankCandidates(
        context: Context,
        candidates: List<Pair<String, ProfileItem>>,
        networkContext: EsapNetworkContext,
        mode: EsapMode,
        regexMap: Map<String, String> = buildGroupRegexMap()
    ): List<Pair<String, ProfileItem>> {
        ensureLoaded(context)
        if (candidates.size <= 1) return candidates
        val precomputed = precomputedCache[networkContext to mode]
            ?: run {
                val metas = candidates.map { (guid, profile) ->
                    EsapGradientRanker.extractMeta(guid, profile, regexMap)
                }
                EsapGradientRanker.precomputeWeights(_state.value, metas, networkContext, mode).also {
                    precomputedCache[networkContext to mode] = it
                }
            }
        return EsapGradientRanker.rankGradient(candidates, { it.first }, precomputed)
    }

    fun buildSampleFromInspection(
        profile: ProfileItem,
        info: ServerInspectionInfo,
        regexMap: Map<String, String>
    ): EsapServerSample {
        val sid = profile.subscriptionId.ifBlank { EsapAggregator.MANUAL_SUB_ID }
        val subName = SubscriptionHelper.getSubscriptionName(profile.subscriptionId) ?: sid
        val tag = ServerTagResolver.resolveServerTag(profile.remarks, regexMap[profile.subscriptionId])
        val sni = EsapGradientRanker.extractNormalizedSni(profile)
        return EsapServerSample(
            subscriptionId = sid,
            subscriptionName = subName,
            tag = tag,
            sni = sni,
            alive = info.alive,
            servicesChecked = info.totalServicesCount,
            servicesPassed = info.okServicesCount,
            exitNodeChecked = info.endpointPassed != null,
            exitNodeOk = info.endpointPassed == true,
            speedMbps = null,
            latencyMs = info.delayMs.takeIf { it > 0L }
        )
    }

    fun recordFullScanReport(
        context: Context,
        samples: List<EsapServerSample>,
        networkContext: EsapNetworkContext,
        mode: EsapMode,
        interrupted: Boolean
    ): EsapReport? {
        if (samples.isEmpty()) return null
        ensureLoaded(context)
        lastKnownContext = networkContext
        val source = if (interrupted) EsapReportSource.FULL_SCAN_INTERRUPTED else EsapReportSource.FULL_SCAN
        val report = synchronized(stateLock) {
            val (nextState, created) = EsapAggregator.recordSamples(
                state = _state.value,
                networkContext = networkContext,
                mode = mode,
                source = source,
                samples = samples
            )
            _state.value = nextState
            persistAsync(nextState)
            created
        }
        precomputeAllAsync(context)
        GeekModeLogger.log(
            "ESAP",
            "Отчёт (${source.name}, $networkContext, $mode): checked=${report.totalChecked}, alive=${report.totalAlive}"
        )
        return report
    }

    fun startSmartConnectBatch() {
        smartConnectSamples.clear()
        lastVerifyOutcomeByGuid.clear()
    }

    fun recordVerifyOutcome(guid: String, alive: Boolean, latencyMs: Long?) {
        if (!alive && latencyMs == null) {
            recentSpeedByGuid.remove(guid)
        }
        lastVerifyOutcomeByGuid[guid] = alive to latencyMs?.takeIf { it > 0L && it < Long.MAX_VALUE }
    }

    fun consumeVerifyOutcome(guid: String): Pair<Boolean, Long?>? {
        return lastVerifyOutcomeByGuid.remove(guid)
    }

    fun recordMeasuredSpeed(guid: String, mbps: Double) {
        if (mbps >= 0.0 && mbps.isFinite()) {
            recentSpeedByGuid[guid] = mbps
        }
    }

    fun recordSmartConnectCandidateIfAbsent(
        guid: String,
        profile: ProfileItem,
        alive: Boolean,
        latencyMs: Long?,
        isExitNode: Boolean,
        serviceCount: Int = 0,
        regexMap: Map<String, String> = buildGroupRegexMap()
    ) {
        if (smartConnectSamples.containsKey(guid)) return
        recordSmartConnectCandidate(
            guid = guid,
            profile = profile,
            alive = alive,
            latencyMs = latencyMs,
            isExitNode = isExitNode,
            serviceCount = serviceCount,
            regexMap = regexMap,
            includeRecentSpeed = false
        )
    }

    fun recordSmartConnectCandidate(
        guid: String,
        profile: ProfileItem,
        alive: Boolean,
        latencyMs: Long?,
        isExitNode: Boolean,
        serviceCount: Int = 0,
        regexMap: Map<String, String> = buildGroupRegexMap(),
        includeRecentSpeed: Boolean = true
    ) {
        if (PersonalServersConfig.isPersonalServer(profile.subscriptionId)) return
        val sid = profile.subscriptionId.ifBlank { EsapAggregator.MANUAL_SUB_ID }
        val subName = SubscriptionHelper.getSubscriptionName(profile.subscriptionId) ?: sid
        val tag = ServerTagResolver.resolveServerTag(profile.remarks, regexMap[profile.subscriptionId])
        val sni = EsapGradientRanker.extractNormalizedSni(profile)
        smartConnectSamples[guid] = EsapServerSample(
            subscriptionId = sid,
            subscriptionName = subName,
            tag = tag,
            sni = sni,
            alive = alive,
            servicesChecked = serviceCount,
            servicesPassed = if (alive) serviceCount else 0,
            exitNodeChecked = isExitNode,
            exitNodeOk = isExitNode && alive,
            speedMbps = if (includeRecentSpeed) recentSpeedByGuid[guid] else null,
            latencyMs = latencyMs?.takeIf { it > 0L && it < Long.MAX_VALUE }
        )
    }

    fun flushSmartConnectReport(
        context: Context,
        networkContext: EsapNetworkContext,
        mode: EsapMode
    ) {
        val batch = smartConnectSamples.values.toList()
        smartConnectSamples.clear()
        if (batch.isEmpty()) return
        ensureLoaded(context)
        val report = synchronized(stateLock) {
            val (nextState, created) = EsapAggregator.recordSamples(
                state = _state.value,
                networkContext = networkContext,
                mode = mode,
                source = EsapReportSource.SMART_CONNECT,
                samples = batch
            )
            _state.value = nextState
            persistAsync(nextState)
            created
        }
        precomputeAllAsync(context)
        GeekModeLogger.log(
            "ESAP",
            "Отчёт (SMART_CONNECT, $networkContext, $mode): checked=${report.totalChecked}, alive=${report.totalAlive}, speedTested=${report.speedTestedCount}"
        )
    }

    fun onSessionStarted(
        context: Context,
        guid: String,
        profile: ProfileItem,
        networkContext: EsapNetworkContext = resolveNetworkContext(),
        mode: EsapMode = resolveCurrentMode()
    ) {
        ensureLoaded(context)
        if (PersonalServersConfig.isPersonalServer(profile.subscriptionId)) {
            activeSession = null
            return
        }
        val regexMap = buildGroupRegexMap()
        val subName = SubscriptionHelper.getSubscriptionName(profile.subscriptionId)
            ?: profile.subscriptionId.ifBlank { "Manual" }
        val tag = ServerTagResolver.resolveServerTag(profile.remarks, regexMap[profile.subscriptionId])
        val sni = EsapGradientRanker.extractNormalizedSni(profile)
        activeSession = ActiveSession(
            guid = guid,
            subscriptionId = profile.subscriptionId.ifBlank { EsapAggregator.MANUAL_SUB_ID },
            subscriptionName = subName,
            tag = tag,
            sni = sni,
            networkContext = networkContext,
            mode = mode,
            startedAtMs = System.currentTimeMillis()
        )
    }

    fun onSessionEnded(context: Context, endedByFailure: Boolean) {
        val session = activeSession ?: return
        activeSession = null
        ensureLoaded(context)
        val uptimeSec = ((System.currentTimeMillis() - session.startedAtMs) / 1000L).coerceAtLeast(1L)
        val event = EsapSessionStabilityEvent(
            subscriptionId = session.subscriptionId,
            subscriptionName = session.subscriptionName,
            tag = session.tag,
            sni = session.sni,
            networkContext = session.networkContext,
            mode = session.mode,
            uptimeSeconds = uptimeSec,
            endedByFailure = endedByFailure
        )
        synchronized(stateLock) {
            val nextState = EsapAggregator.recordStabilityEvent(_state.value, event)
            _state.value = nextState
            persistAsync(nextState)
        }
        precomputeAllAsync(context)
        GeekModeLogger.log(
            "ESAP",
            "Сессия ${session.subscriptionName} (${session.tag}): ${uptimeSec}с, failure=$endedByFailure"
        )
    }

    fun clearAll(context: Context) {
        ensureLoaded(context)
        synchronized(stateLock) {
            _state.value = EsapStoreState()
            precomputedCache.clear()
            recentSpeedByGuid.clear()
            smartConnectSamples.clear()
            persistAsync(_state.value)
        }
        precomputeAllAsync(context)
    }

    private fun persistAsync(snapshot: EsapStoreState) {
        val dir = appFilesDir ?: return
        scope.launch(Dispatchers.IO) {
            runCatching {
                val target = File(dir, FILE_NAME)
                val tmp = File(dir, "$FILE_NAME.tmp")
                tmp.writeText(EsapJsonCodec.encodeState(snapshot), Charsets.UTF_8)
                if (target.exists()) target.delete()
                tmp.renameTo(target)
            }.onFailure { e ->
                GeekModeLogger.log("ESAP", "Failed to save $FILE_NAME: ${e.message}")
            }
        }
    }
}
