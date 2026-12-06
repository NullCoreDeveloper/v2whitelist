package com.kiktor.v2whitelist.core.domain.esap

import com.kiktor.v2whitelist.core.domain.network.NetworkStatusChecker
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Сетевой контекст анализа ЭСАП (строго разделяет метрики БС и ЧС).
 */
@Serializable
enum class EsapNetworkContext {
    WHITELIST,
    BLACKLIST;

    companion object {
        fun fromInternetStatus(status: Int): EsapNetworkContext {
            return if (status == NetworkStatusChecker.STATUS_WHITELIST_ONLY) {
                WHITELIST
            } else {
                BLACKLIST
            }
        }
    }
}

/**
 * Режим оценки и ранжирования ЭСАП.
 */
@Serializable
enum class EsapMode {
    STANDARD,
    SERVICES,
    EXIT_NODE
}

/**
 * Поддерживаемые языки текстовых объяснений ЭСАП.
 */
enum class EsapLocale {
    RU,
    EN,
    FA,
    ZH;

    companion object {
        fun fromLanguageTag(tag: String?): EsapLocale {
            val norm = tag?.trim()?.lowercase().orEmpty()
            return when {
                norm.startsWith("ru") -> RU
                norm.startsWith("fa") -> FA
                norm.startsWith("zh") -> ZH
                else -> EN
            }
        }
    }
}

/**
 * Источник формирования отчёта ЭСАП.
 */
@Serializable
enum class EsapReportSource {
    FULL_SCAN,
    FULL_SCAN_INTERRUPTED,
    SMART_CONNECT,
    SESSION_END
}

/**
 * Единичный замер сервера из полного скана или быстрого подключения.
 */
data class EsapServerSample(
    val subscriptionId: String,
    val subscriptionName: String,
    val tag: String,
    val sni: String,
    val alive: Boolean,
    val servicesChecked: Int = 0,
    val servicesPassed: Int = 0,
    val exitNodeChecked: Boolean = false,
    val exitNodeOk: Boolean = false,
    val speedMbps: Double? = null,
    val latencyMs: Long? = null
)

/**
 * Событие длительности и результата живой VPN-сессии.
 * Ручное отключение (`endedByFailure = false`) не штрафует стабильность.
 */
data class EsapSessionStabilityEvent(
    val subscriptionId: String,
    val subscriptionName: String,
    val tag: String,
    val sni: String,
    val networkContext: EsapNetworkContext,
    val mode: EsapMode,
    val uptimeSeconds: Long,
    val endedByFailure: Boolean
)

/**
 * Накопительная статистика сущности (подписки, тега/локации или SNI) с EMA/time-decay.
 */
@Serializable
data class EsapEntityStats(
    val id: String,
    val displayName: String,
    val subscriptionId: String = "",
    val lastUpdatedMs: Long = 0L,
    val weightedChecked: Double = 0.0,
    val weightedAlive: Double = 0.0,
    val weightedServiceChecked: Double = 0.0,
    val weightedServiceMajorityOk: Double = 0.0,
    val weightedServiceRatioSum: Double = 0.0,
    val weightedExitChecked: Double = 0.0,
    val weightedExitOk: Double = 0.0,
    val weightedSpeedCount: Double = 0.0,
    val weightedSpeedSumMbps: Double = 0.0,
    val weightedLatencyCount: Double = 0.0,
    val weightedLatencySumMs: Double = 0.0,
    val weightedSessions: Double = 0.0,
    val weightedUptimeSec: Double = 0.0,
    val weightedFailures: Double = 0.0,
    val weightedSmartHits: Double = 0.0,
    val totalSamplesSeen: Int = 0
)

/**
 * Детализированный расчёт рейтинга сущности в диапазоне 0..100.
 */
data class EsapScoreBreakdown(
    val totalScore: Double,
    val aliveRate: Double?,
    val serviceRate: Double?,
    val exitNodeRate: Double?,
    val avgSpeedMbps: Double?,
    val avgLatencyMs: Double?,
    val stabilityScore: Double,
    val confidence: Double
)

/**
 * Дельта изменения рейтинга подписки по итогам отчёта.
 */
@Serializable
data class EsapAdjustmentDelta(
    val entityName: String,
    val scoreBefore: Double,
    val scoreAfter: Double
)

/**
 * Отчёт анализа ЭСАП, сохраняемый в истории.
 */
@Serializable
data class EsapReport(
    val id: String,
    val timestampMs: Long,
    val source: EsapReportSource,
    val networkContext: EsapNetworkContext,
    val mode: EsapMode,
    val totalChecked: Int,
    val totalAlive: Int,
    val serviceCheckedCount: Int = 0,
    val serviceMajorityOkCount: Int = 0,
    val exitNodeCheckedCount: Int = 0,
    val exitNodeOkCount: Int = 0,
    val speedTestedCount: Int = 0,
    val avgSpeedMbps: Double? = null,
    val topSubscriptionName: String? = null,
    val adjustments: List<EsapAdjustmentDelta> = emptyList(),
    val uptimeSeconds: Long? = null,
    val endedByFailure: Boolean? = null
)

/**
 * Бакет статистики под конкретный сетевой контекст (БС или ЧС).
 */
@Serializable
data class EsapContextBucket(
    val subscriptions: Map<String, EsapEntityStats> = emptyMap(),
    val subscriptionTags: Map<String, EsapEntityStats> = emptyMap(),
    val globalTags: Map<String, EsapEntityStats> = emptyMap(),
    val snis: Map<String, EsapEntityStats> = emptyMap()
)

/**
 * Полное сериализуемое состояние ЭСАП.
 */
@Serializable
data class EsapStoreState(
    val version: Int = 1,
    val buckets: Map<String, EsapContextBucket> = emptyMap(),
    val reports: List<EsapReport> = emptyList()
) {
    fun bucketFor(context: EsapNetworkContext): EsapContextBucket {
        return buckets[context.name] ?: EsapContextBucket()
    }
}

/**
 * Общий сериализатор состояния ЭСАП для Desktop и Android без дублирования JSON-настроек.
 */
object EsapJsonCodec {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        encodeDefaults = false
        prettyPrint = false
    }

    fun encodeState(state: EsapStoreState): String {
        return json.encodeToString(EsapStoreState.serializer(), state)
    }

    fun decodeState(raw: String): EsapStoreState {
        if (raw.isBlank()) return EsapStoreState()
        return runCatching {
            json.decodeFromString(EsapStoreState.serializer(), raw)
        }.getOrElse { EsapStoreState() }
    }
}
