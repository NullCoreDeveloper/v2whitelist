package com.kiktor.v2whitelist.core.domain.esap

import com.kiktor.v2whitelist.core.model.ProfileItem
import com.kiktor.v2whitelist.core.model.currentTimeMillis
import com.kiktor.v2whitelist.core.subscription.tag.ServerTagResolver
import kotlin.math.exp
import kotlin.math.pow
import kotlin.random.Random

/**
 * Предрасчитанный профиль сервера для быстрого ранжирования без задержек при подключении.
 */
data class EsapServerMeta(
    val guid: String,
    val subscriptionId: String,
    val tag: String,
    val sni: String
)

/**
 * Готовая карта весов для мгновенного градиентного перемешивания под заданный контекст и режим.
 */
data class EsapPrecomputedWeights(
    val networkContext: EsapNetworkContext,
    val mode: EsapMode,
    val weightsByGuid: Map<String, Double>,
    val scoresByGuid: Map<String, Double>,
    val generatedAtMs: Long
)

/**
 * Предрасчёт весов (в фоне после обновления подписок / сканирования)
 * и градиентное вероятностное перемешивание (Efraimidis–Spirakis).
 */
object EsapGradientRanker {

    fun extractMeta(
        guid: String,
        profile: ProfileItem,
        groupRegexMap: Map<String, String> = emptyMap()
    ): EsapServerMeta {
        val regexStr = groupRegexMap[profile.subscriptionId]
        val tag = ServerTagResolver.resolveServerTag(profile.remarks, regexStr)
        val sni = extractNormalizedSni(profile)
        return EsapServerMeta(
            guid = guid,
            subscriptionId = profile.subscriptionId.ifBlank { EsapAggregator.MANUAL_SUB_ID },
            tag = tag,
            sni = sni
        )
    }

    fun extractNormalizedSni(profile: ProfileItem): String {
        val raw = profile.sni?.trim()?.takeIf { it.isNotEmpty() }
            ?: profile.host?.trim()?.takeIf { it.isNotEmpty() }
            ?: return ""
        val cleaned = raw.substringBefore(',').substringBefore(':').trim().lowercase()
        if (cleaned.isBlank() || cleaned == "null" || cleaned == "none") return ""
        return cleaned
    }

    /**
     * Предрассчитывает веса всех серверов под конкретный контекст (БС/ЧС) и режим.
     */
    fun precomputeWeights(
        state: EsapStoreState,
        servers: List<EsapServerMeta>,
        networkContext: EsapNetworkContext,
        mode: EsapMode,
        nowMs: Long = currentTimeMillis()
    ): EsapPrecomputedWeights {
        val bucket = state.bucketFor(networkContext)
        val weights = HashMap<String, Double>(servers.size)
        val scores = HashMap<String, Double>(servers.size)

        val subScoreCache = HashMap<String, Double>()
        val subTagScoreCache = HashMap<String, Double>()
        val globalTagScoreCache = HashMap<String, Double>()
        val sniScoreCache = HashMap<String, Double>()

        fun getSubScore(sid: String): Double {
            return subScoreCache.getOrPut(sid) {
                bucket.subscriptions[sid]?.let { EsapScorer.score(it, mode).totalScore } ?: 50.0
            }
        }

        fun getTagScore(sid: String, tag: String): Double? {
            val subTagKey = "$sid::$tag"
            if (bucket.subscriptionTags.containsKey(subTagKey)) {
                return subTagScoreCache.getOrPut(subTagKey) {
                    EsapScorer.score(bucket.subscriptionTags.getValue(subTagKey), mode).totalScore
                }
            }
            if (bucket.globalTags.containsKey(tag)) {
                return globalTagScoreCache.getOrPut(tag) {
                    EsapScorer.score(bucket.globalTags.getValue(tag), mode).totalScore
                }
            }
            return null
        }

        fun getSniScore(sni: String): Double? {
            if (sni.isBlank() || !bucket.snis.containsKey(sni)) return null
            return sniScoreCache.getOrPut(sni) {
                EsapScorer.score(bucket.snis.getValue(sni), mode).totalScore
            }
        }

        for (meta in servers) {
            val subScore = getSubScore(meta.subscriptionId)
            val tagScore = getTagScore(meta.subscriptionId, meta.tag) ?: subScore
            val sniScore = getSniScore(meta.sni)

            // Подписка задаёт основной вектор, локация и SNI дополнительно двигают лучшие узлы вверх
            val combinedScore = if (sniScore != null) {
                0.65 * subScore + 0.20 * tagScore + 0.15 * sniScore
            } else {
                0.75 * subScore + 0.25 * tagScore
            }.coerceIn(0.0, 100.0)

            val weight = exp((combinedScore - 50.0) / 14.0).coerceIn(0.05, 50.0)
            weights[meta.guid] = weight
            scores[meta.guid] = combinedScore
        }

        return EsapPrecomputedWeights(
            networkContext = networkContext,
            mode = mode,
            weightsByGuid = weights,
            scoresByGuid = scores,
            generatedAtMs = nowMs
        )
    }

    /**
     * Выполняет градиентное взвешенное перемешивание (Efraimidis–Spirakis).
     * Топовые подписки, локации и SNI оказываются вверху вперемешку,
     * а слабые уходят к концу списка с небольшим шансом на перепроверку.
     */
    fun <T> rankGradient(
        items: List<T>,
        guidSelector: (T) -> String,
        precomputed: EsapPrecomputedWeights?,
        random: Random = Random.Default
    ): List<T> {
        if (items.size <= 1) return items
        if (precomputed == null || precomputed.weightsByGuid.isEmpty()) {
            return items.shuffled(random)
        }
        return items.asSequence()
            .map { item ->
                val guid = guidSelector(item)
                val w = (precomputed.weightsByGuid[guid] ?: 1.0).coerceIn(0.05, 50.0)
                val u = random.nextDouble().coerceIn(1e-9, 1.0)
                val key = u.pow(1.0 / w)
                item to key
            }
            .sortedByDescending { it.second }
            .map { it.first }
            .toList()
    }
}
