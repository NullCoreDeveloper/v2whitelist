package com.kiktor.v2whitelist.desktop.engine

import com.kiktor.v2whitelist.core.domain.esap.EsapAggregator
import com.kiktor.v2whitelist.core.domain.esap.EsapGradientRanker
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
import com.kiktor.v2whitelist.core.model.ProfileItem
import com.kiktor.v2whitelist.core.model.logger.GeekModeLogger
import com.kiktor.v2whitelist.core.subscription.tag.ServerTagResolver
import com.kiktor.v2whitelist.desktop.data.DesktopStorageManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Менеджер ЭСАП / ASAP на Desktop:
 * персистентное хранение, фоновый предрасчёт весов и отслеживание стабильности сессий.
 */
class DesktopEsapManager(
    private val scope: CoroutineScope,
    private val storageFile: File = File(DesktopStorageManager.baseDir, "esap_state.json")
) {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        encodeDefaults = false
        prettyPrint = false
    }

    private val stateLock = Any()
    private val _state = MutableStateFlow(loadFromDisk())
    val state: StateFlow<EsapStoreState> = _state.asStateFlow()

    private val precomputedCache = ConcurrentHashMap<Pair<EsapNetworkContext, EsapMode>, EsapPrecomputedWeights>()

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

    fun precomputeAllAsync(
        servers: List<Pair<String, ProfileItem>>,
        groupRegexMap: Map<String, String>
    ) {
        scope.launch(Dispatchers.Default) {
            precomputeAllSync(servers, groupRegexMap)
        }
    }

    fun precomputeAllSync(
        servers: List<Pair<String, ProfileItem>>,
        groupRegexMap: Map<String, String>
    ) {
        if (servers.isEmpty()) {
            precomputedCache.clear()
            return
        }
        val snapshot = _state.value
        val metas = servers.map { (guid, profile) ->
            EsapGradientRanker.extractMeta(guid, profile, groupRegexMap)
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

    /**
     * Мгновенно возвращает градиентно отсортированных кандидатов из предрасчитанного кэша.
     */
    fun rankCandidates(
        candidates: List<Pair<String, ProfileItem>>,
        networkContext: EsapNetworkContext,
        mode: EsapMode,
        groupRegexMap: Map<String, String>
    ): List<Pair<String, ProfileItem>> {
        if (candidates.size <= 1) return candidates
        val precomputed = precomputedCache[networkContext to mode]
            ?: run {
                val metas = candidates.map { (guid, profile) ->
                    EsapGradientRanker.extractMeta(guid, profile, groupRegexMap)
                }
                EsapGradientRanker.precomputeWeights(_state.value, metas, networkContext, mode).also {
                    precomputedCache[networkContext to mode] = it
                }
            }
        return EsapGradientRanker.rankGradient(candidates, { it.first }, precomputed)
    }

    fun recordFullScanReport(
        samples: List<EsapServerSample>,
        networkContext: EsapNetworkContext,
        mode: EsapMode,
        interrupted: Boolean,
        serversForPrecompute: List<Pair<String, ProfileItem>>,
        groupRegexMap: Map<String, String>
    ): EsapReport? {
        if (samples.isEmpty()) return null
        val source = if (interrupted) EsapReportSource.FULL_SCAN_INTERRUPTED else EsapReportSource.FULL_SCAN
        val report = synchronized(stateLock) {
            val (nextState, createdReport) = EsapAggregator.recordSamples(
                state = _state.value,
                networkContext = networkContext,
                mode = mode,
                source = source,
                samples = samples
            )
            _state.value = nextState
            persistAsync(nextState)
            createdReport
        }
        precomputeAllAsync(serversForPrecompute, groupRegexMap)
        GeekModeLogger.log(
            "ESAP",
            "Отчёт (${source.name}, $networkContext, $mode): checked=${report.totalChecked}, alive=${report.totalAlive}, top=${report.topSubscriptionName ?: "—"}"
        )
        return report
    }

    fun recordSmartConnectReport(
        samples: List<EsapServerSample>,
        networkContext: EsapNetworkContext,
        mode: EsapMode,
        serversForPrecompute: List<Pair<String, ProfileItem>>,
        groupRegexMap: Map<String, String>
    ): EsapReport? {
        if (samples.isEmpty()) return null
        val report = synchronized(stateLock) {
            val (nextState, createdReport) = EsapAggregator.recordSamples(
                state = _state.value,
                networkContext = networkContext,
                mode = mode,
                source = EsapReportSource.SMART_CONNECT,
                samples = samples
            )
            _state.value = nextState
            persistAsync(nextState)
            createdReport
        }
        precomputeAllAsync(serversForPrecompute, groupRegexMap)
        return report
    }

    fun onSessionStarted(
        guid: String,
        profile: ProfileItem,
        subscriptionName: String,
        groupRegexMap: Map<String, String>,
        networkContext: EsapNetworkContext,
        mode: EsapMode
    ) {
        val tag = ServerTagResolver.resolveServerTag(profile.remarks, groupRegexMap[profile.subscriptionId])
        val sni = EsapGradientRanker.extractNormalizedSni(profile)
        activeSession = ActiveSession(
            guid = guid,
            subscriptionId = profile.subscriptionId.ifBlank { EsapAggregator.MANUAL_SUB_ID },
            subscriptionName = subscriptionName.ifBlank { profile.subscriptionId.ifBlank { "Manual" } },
            tag = tag,
            sni = sni,
            networkContext = networkContext,
            mode = mode,
            startedAtMs = System.currentTimeMillis()
        )
    }

    fun onSessionEnded(
        endedByFailure: Boolean,
        serversForPrecompute: List<Pair<String, ProfileItem>>,
        groupRegexMap: Map<String, String>
    ) {
        val session = activeSession ?: return
        activeSession = null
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
        precomputeAllAsync(serversForPrecompute, groupRegexMap)
        GeekModeLogger.log(
            "ESAP",
            "Сессия ${session.subscriptionName} (${session.tag}): ${uptimeSec}с, failure=$endedByFailure"
        )
    }

    fun getStrategyBucket(networkContext: EsapNetworkContext): Pair<V2WStrategyPreferences, V2WStrategySnapshot?> {
        val bucket = _state.value.bucketFor(networkContext)
        return bucket.strategyPreferences to bucket.strategySnapshot
    }

    fun recordStrategySnapshot(
        networkContext: EsapNetworkContext,
        snapshot: V2WStrategySnapshot
    ) {
        synchronized(stateLock) {
            val nextState = EsapAggregator.recordStrategySnapshot(_state.value, networkContext, snapshot)
            _state.value = nextState
            persistAsync(nextState)
        }
    }

    fun updateStrategyPreferences(
        networkContext: EsapNetworkContext,
        preferences: V2WStrategyPreferences
    ) {
        synchronized(stateLock) {
            val nextState = EsapAggregator.updateStrategyPreferences(_state.value, networkContext, preferences)
            _state.value = nextState
            persistAsync(nextState)
        }
    }

    fun resetStrategySnapshot(networkContext: EsapNetworkContext) {
        synchronized(stateLock) {
            val nextState = EsapAggregator.resetStrategySnapshot(_state.value, networkContext)
            _state.value = nextState
            persistAsync(nextState)
        }
    }

    fun clearAll(
        serversForPrecompute: List<Pair<String, ProfileItem>>,
        groupRegexMap: Map<String, String>
    ) {
        synchronized(stateLock) {
            _state.value = EsapStoreState()
            precomputedCache.clear()
            persistAsync(_state.value)
        }
        precomputeAllAsync(serversForPrecompute, groupRegexMap)
    }

    private fun loadFromDisk(): EsapStoreState {
        return runCatching {
            if (!storageFile.exists()) return EsapStoreState()
            val raw = storageFile.readText(Charsets.UTF_8)
            if (raw.isBlank()) return EsapStoreState()
            json.decodeFromString(EsapStoreState.serializer(), raw)
        }.getOrElse {
            GeekModeLogger.log("ESAP", "Не удалось прочитать esap_state.json, начинаем с пустого состояния")
            EsapStoreState()
        }
    }

    private fun persistAsync(snapshot: EsapStoreState) {
        scope.launch(Dispatchers.IO) {
            runCatching {
                storageFile.parentFile?.mkdirs()
                val tmp = File(storageFile.parentFile, "${storageFile.name}.tmp")
                tmp.writeText(json.encodeToString(EsapStoreState.serializer(), snapshot), Charsets.UTF_8)
                DesktopStorageManager.applyPrivateFilePermissions(tmp)
                if (storageFile.exists()) storageFile.delete()
                tmp.renameTo(storageFile)
                DesktopStorageManager.applyPrivateFilePermissions(storageFile)
            }.onFailure { e ->
                GeekModeLogger.log("ESAP", "Ошибка сохранения esap_state.json: ${e.message}")
            }
        }
    }
}
