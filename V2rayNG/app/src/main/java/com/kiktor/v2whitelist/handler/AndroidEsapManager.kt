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
import com.kiktor.v2whitelist.core.domain.esap.V2WStrategyPreferences
import com.kiktor.v2whitelist.core.domain.esap.V2WStrategySnapshot
import com.kiktor.v2whitelist.core.domain.failover.PhysicalNetworkState
import com.kiktor.v2whitelist.core.model.PersonalServersConfig
import com.kiktor.v2whitelist.core.model.ProfileItem
import com.kiktor.v2whitelist.core.model.inspection.ServerInspectionInfo
import com.kiktor.v2whitelist.core.subscription.model.CustomSubData
import com.kiktor.v2whitelist.core.subscription.tag.ServerTagResolver
import com.kiktor.v2whitelist.util.JsonUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.ConcurrentHashMap

/**
 * Android-менеджер ЭСАП / ASAP:
 * персистентность в `filesDir/esap_state.json`, фоновый предрасчёт весов,
 * градиентная выборка и учёт стабильности живых сессий.
 */
object AndroidEsapManager {

    private const val FILE_NAME = "esap_state.json"
    private const val LOCK_FILE_NAME = "esap_state.json.lock"
    private const val KEY_LAST_NETWORK_CONTEXT = "pref_esap_last_network_context"

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    @OptIn(ExperimentalCoroutinesApi::class)
    private val persistScope = CoroutineScope(Dispatchers.IO.limitedParallelism(1) + SupervisorJob())

    @Volatile
    private var lastKnownContext: EsapNetworkContext? = null

    private val stateLock = Any()
    private val _state = MutableStateFlow(EsapStoreState())
    val state: StateFlow<EsapStoreState> = _state.asStateFlow()

    @Volatile
    private var loadedFromDisk = false

    @Volatile
    private var lastLoadedModifiedMs = -1L

    @Volatile
    private var lastLoadedLength = -1L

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
            val loaded = withFileLock(dir) { readStateFromDiskLocked(dir) }
            _state.value = loaded
            loadedFromDisk = true
        }
    }

    /**
     * Перечитывает esap_state.json с диска, если файл был обновлён другим процессом
     * (например, процессом VPN-сервиса при авто-переключении).
     */
    fun refreshFromDiskIfNeeded(context: Context) {
        val dir = context.applicationContext.filesDir
        appFilesDir = dir
        if (!loadedFromDisk) {
            ensureLoaded(context)
            return
        }
        val target = File(dir, FILE_NAME)
        val mod = if (target.exists()) target.lastModified() else 0L
        val len = if (target.exists()) target.length() else 0L
        if (mod == lastLoadedModifiedMs && len == lastLoadedLength) return
        scope.launch(Dispatchers.IO) {
            var reloaded = false
            synchronized(stateLock) {
                val curMod = if (target.exists()) target.lastModified() else 0L
                val curLen = if (target.exists()) target.length() else 0L
                if (curMod != lastLoadedModifiedMs || curLen != lastLoadedLength) {
                    _state.value = withFileLock(dir) { readStateFromDiskLocked(dir) }
                    reloaded = true
                }
            }
            if (reloaded) {
                precomputeAllAsync(context)
            }
        }
    }

    private fun readStateFromDiskLocked(dir: File): EsapStoreState {
        val file = File(dir, FILE_NAME)
        val decoded = runCatching {
            if (!file.exists()) EsapStoreState()
            else EsapJsonCodec.decodeState(file.readText(Charsets.UTF_8))
        }.getOrElse { EsapStoreState() }
        lastLoadedModifiedMs = if (file.exists()) file.lastModified() else 0L
        lastLoadedLength = if (file.exists()) file.length() else 0L
        return decoded
    }

    private fun writeStateToDiskLocked(dir: File, snapshot: EsapStoreState) {
        runCatching {
            val target = File(dir, FILE_NAME)
            val tmp = File(dir, "$FILE_NAME.tmp")
            tmp.writeText(EsapJsonCodec.encodeState(snapshot), Charsets.UTF_8)
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                target.writeText(EsapJsonCodec.encodeState(snapshot), Charsets.UTF_8)
                tmp.delete()
            }
            lastLoadedModifiedMs = target.lastModified()
            lastLoadedLength = target.length()
        }.onFailure { e ->
            GeekModeLogger.log("ESAP", "Failed to save $FILE_NAME: ${e.message}")
        }
    }

    private inline fun <T> withFileLock(dir: File, block: () -> T): T {
        val lockFile = File(dir, LOCK_FILE_NAME)
        return runCatching {
            RandomAccessFile(lockFile, "rw").use { raf ->
                val fileLock = raf.channel.lock()
                try {
                    block()
                } finally {
                    runCatching { fileLock.release() }
                }
            }
        }.getOrElse { block() }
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

    private fun readContextFromMmkv(): EsapNetworkContext? {
        val raw = runCatching { MmkvManager.decodeSettingsString(KEY_LAST_NETWORK_CONTEXT) }.getOrNull()
        return raw?.let { name -> EsapNetworkContext.entries.firstOrNull { it.name == name } }
    }

    fun setNetworkContext(context: EsapNetworkContext) {
        lastKnownContext = context
        runCatching { MmkvManager.encodeSettings(KEY_LAST_NETWORK_CONTEXT, context.name) }
    }

    fun resolveFromPhysicalState(physicalState: PhysicalNetworkState): EsapNetworkContext {
        return when (physicalState) {
            PhysicalNetworkState.WHITELIST_ONLY -> EsapNetworkContext.WHITELIST.also(::setNetworkContext)
            PhysicalNetworkState.FULL_INTERNET -> EsapNetworkContext.BLACKLIST.also(::setNetworkContext)
            PhysicalNetworkState.NO_INTERNET -> resolveNetworkContext()
        }
    }

    fun resolveNetworkContext(internetStatus: Int? = null): EsapNetworkContext {
        if (internetStatus != null && internetStatus != 2) {
            val resolved = EsapNetworkContext.fromInternetStatus(internetStatus)
            setNetworkContext(resolved)
            return resolved
        }
        val persisted = readContextFromMmkv()
        if (persisted != null) {
            lastKnownContext = persisted
            return persisted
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
        refreshFromDiskIfNeeded(context)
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
        setNetworkContext(networkContext)
        val source = if (interrupted) EsapReportSource.FULL_SCAN_INTERRUPTED else EsapReportSource.FULL_SCAN
        val nowMs = System.currentTimeMillis()
        val report = synchronized(stateLock) {
            val (nextState, created) = EsapAggregator.recordSamples(
                state = _state.value,
                networkContext = networkContext,
                mode = mode,
                source = source,
                samples = samples,
                nowMs = nowMs
            )
            _state.value = nextState
            created
        }
        mutateAndPersistAsync(context) { diskState ->
            EsapAggregator.recordSamples(
                state = diskState,
                networkContext = networkContext,
                mode = mode,
                source = source,
                samples = samples,
                nowMs = nowMs
            ).first
        }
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
            servicesChecked = 0,
            servicesPassed = 0,
            exitNodeChecked = false,
            exitNodeOk = false,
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
        setNetworkContext(networkContext)
        val nowMs = System.currentTimeMillis()
        val report = synchronized(stateLock) {
            val (nextState, created) = EsapAggregator.recordSamples(
                state = _state.value,
                networkContext = networkContext,
                mode = mode,
                source = EsapReportSource.SMART_CONNECT,
                samples = batch,
                nowMs = nowMs
            )
            _state.value = nextState
            created
        }
        mutateAndPersistAsync(context) { diskState ->
            EsapAggregator.recordSamples(
                state = diskState,
                networkContext = networkContext,
                mode = mode,
                source = EsapReportSource.SMART_CONNECT,
                samples = batch,
                nowMs = nowMs
            ).first
        }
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
        val nowMs = System.currentTimeMillis()
        val uptimeSec = ((nowMs - session.startedAtMs) / 1000L).coerceAtLeast(1L)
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
            val nextState = EsapAggregator.recordStabilityEvent(_state.value, event, nowMs)
            _state.value = nextState
        }
        mutateAndPersistAsync(context) { diskState ->
            EsapAggregator.recordStabilityEvent(diskState, event, nowMs)
        }
        GeekModeLogger.log(
            "ESAP",
            "Сессия ${session.subscriptionName} (${session.tag}, ${session.networkContext}): ${uptimeSec}с, failure=$endedByFailure"
        )
    }

    fun getStrategySettings(
        context: Context,
        networkContext: EsapNetworkContext = resolveNetworkContext()
    ): Pair<V2WStrategyPreferences, V2WStrategySnapshot?> {
        ensureLoaded(context)
        val bucket = _state.value.bucketFor(networkContext)
        return bucket.strategyPreferences to bucket.strategySnapshot
    }

    fun recordStrategySnapshot(
        context: Context,
        networkContext: EsapNetworkContext,
        snapshot: V2WStrategySnapshot
    ) {
        ensureLoaded(context)
        synchronized(stateLock) {
            _state.value = EsapAggregator.recordStrategySnapshot(_state.value, networkContext, snapshot)
        }
        mutateAndPersistAsync(context) { diskState ->
            EsapAggregator.recordStrategySnapshot(diskState, networkContext, snapshot)
        }
    }

    fun updateStrategyPreferences(
        context: Context,
        networkContext: EsapNetworkContext,
        preferences: V2WStrategyPreferences
    ) {
        ensureLoaded(context)
        synchronized(stateLock) {
            _state.value = EsapAggregator.updateStrategyPreferences(_state.value, networkContext, preferences)
        }
        mutateAndPersistAsync(context) { diskState ->
            EsapAggregator.updateStrategyPreferences(diskState, networkContext, preferences)
        }
    }

    fun resetStrategySnapshot(
        context: Context,
        networkContext: EsapNetworkContext
    ) {
        ensureLoaded(context)
        synchronized(stateLock) {
            _state.value = EsapAggregator.resetStrategySnapshot(_state.value, networkContext)
        }
        mutateAndPersistAsync(context) { diskState ->
            EsapAggregator.resetStrategySnapshot(diskState, networkContext)
        }
    }

    fun clearAll(context: Context) {
        ensureLoaded(context)
        synchronized(stateLock) {
            _state.value = EsapStoreState()
            precomputedCache.clear()
            recentSpeedByGuid.clear()
            smartConnectSamples.clear()
        }
        mutateAndPersistAsync(context) { EsapStoreState() }
    }

    private fun mutateAndPersistAsync(
        context: Context,
        transform: (EsapStoreState) -> EsapStoreState
    ) {
        val dir = appFilesDir ?: context.applicationContext.filesDir.also { appFilesDir = it }
        val appCtx = context.applicationContext
        persistScope.launch {
            val updated = withFileLock(dir) {
                synchronized(stateLock) {
                    val file = File(dir, FILE_NAME)
                    val diskChanged = !loadedFromDisk ||
                        (if (file.exists()) file.lastModified() else 0L) != lastLoadedModifiedMs ||
                        (if (file.exists()) file.length() else 0L) != lastLoadedLength
                    val base = if (diskChanged) readStateFromDiskLocked(dir) else _state.value
                    val next = transform(base)
                    _state.value = next
                    loadedFromDisk = true
                    writeStateToDiskLocked(dir, next)
                    next
                }
            }
            if (updated.buckets.isEmpty() && updated.reports.isEmpty()) {
                precomputedCache.clear()
            } else {
                precomputeAllAsync(appCtx)
            }
        }
    }
}
