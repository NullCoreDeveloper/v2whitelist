package com.kiktor.v2whitelist.core.domain.esap

import kotlin.math.max
import kotlin.math.min

/**
 * Математическое ядро оценки качества подписок, тегов и SNI (0..100).
 */
object EsapScorer {

    private const val PRIOR_ALIVE = 1.0
    private const val PRIOR_TOTAL = 2.5
    private const val PRIOR_SERVICE_OK = 0.6
    private const val PRIOR_SERVICE_TOTAL = 1.5
    private const val PRIOR_EXIT_OK = 0.6
    private const val PRIOR_EXIT_TOTAL = 1.5
    private const val SPEED_SATURATION_MBPS = 25.0
    private const val UPTIME_SATURATION_SEC = 1800.0

    /**
     * Вычисляет комплексный рейтинг сущности под выбранный режим работы.
     */
    fun score(stats: EsapEntityStats, mode: EsapMode): EsapScoreBreakdown {
        val rawAliveRate: Double? = if (stats.weightedChecked > 0.01) {
            (stats.weightedAlive / stats.weightedChecked).coerceIn(0.0, 1.0)
        } else {
            null
        }
        // Байесовское сглаживание: подписка 45/50 обгоняет подписку 1/1.
        // Если были только быстрые отклики SmartConnect (без Full Scan), плавно поощряем частоту откликов без ложных 100%.
        val smoothedAlive = if (stats.weightedChecked > 0.01) {
            (stats.weightedAlive + PRIOR_ALIVE) / (stats.weightedChecked + PRIOR_TOTAL)
        } else {
            0.5 + 0.28 * (stats.weightedSmartHits / (stats.weightedSmartHits + 8.0))
        }
        // Лёгкий бонус за статистическую уверенность выборки
        val evidence = stats.weightedChecked + 0.5 * stats.weightedSmartHits + stats.weightedSpeedCount * 1.5 + stats.weightedSessions * 2.0
        val confidence = (evidence / (evidence + 12.0)).coerceIn(0.0, 1.0)

        val hasServices = stats.weightedServiceChecked > 0.05
        val rawServiceMajorityRate = if (hasServices) {
            (stats.weightedServiceMajorityOk / stats.weightedServiceChecked).coerceIn(0.0, 1.0)
        } else null
        val smoothedServiceFactor = if (hasServices) {
            val majoritySmooth = (stats.weightedServiceMajorityOk + PRIOR_SERVICE_OK) /
                (stats.weightedServiceChecked + PRIOR_SERVICE_TOTAL)
            val avgRatio = (stats.weightedServiceRatioSum / stats.weightedServiceChecked).coerceIn(0.0, 1.0)
            // Учёт охвата проверенных на сервисы относительно живых серверов подписки
            val aliveBase = max(1.0, stats.weightedAlive)
            val coverage = min(1.0, stats.weightedServiceChecked / aliveBase)
            val combined = 0.65 * majoritySmooth + 0.35 * avgRatio
            combined * (0.75 + 0.25 * coverage)
        } else {
            0.5
        }

        val hasExit = stats.weightedExitChecked > 0.05
        val rawExitRate = if (hasExit) {
            (stats.weightedExitOk / stats.weightedExitChecked).coerceIn(0.0, 1.0)
        } else null
        val smoothedExitFactor = if (hasExit) {
            (stats.weightedExitOk + PRIOR_EXIT_OK) / (stats.weightedExitChecked + PRIOR_EXIT_TOTAL)
        } else {
            0.5
        }

        val avgSpeedMbps = if (stats.weightedSpeedCount > 0.05) {
            (stats.weightedSpeedSumMbps / stats.weightedSpeedCount).coerceAtLeast(0.0)
        } else null
        val speedFactor = if (avgSpeedMbps != null) {
            min(1.0, avgSpeedMbps / SPEED_SATURATION_MBPS)
        } else {
            0.5
        }

        val avgLatencyMs = if (stats.weightedLatencyCount > 0.05) {
            (stats.weightedLatencySumMs / stats.weightedLatencyCount).coerceAtLeast(1.0)
        } else null
        // Минимальный вес пинга + мягкая шкала, чтобы не штрафовать каскады и конечный узел
        val latencyFactor = when {
            avgLatencyMs == null -> 0.75
            avgLatencyMs <= 900.0 -> 1.0 - (avgLatencyMs / 900.0) * 0.25
            else -> (0.75 - ((avgLatencyMs - 900.0) / 2500.0) * 0.65).coerceIn(0.1, 0.75)
        }

        val stabilityFactor = computeStabilityFactor(stats)

        val weightedSum = when (mode) {
            EsapMode.STANDARD -> {
                0.45 * smoothedAlive +
                    0.25 * speedFactor +
                    0.25 * stabilityFactor +
                    0.05 * latencyFactor
            }
            EsapMode.SERVICES -> {
                0.30 * smoothedAlive +
                    0.35 * smoothedServiceFactor +
                    0.15 * speedFactor +
                    0.15 * stabilityFactor +
                    0.05 * latencyFactor
            }
            EsapMode.EXIT_NODE -> {
                0.25 * smoothedAlive +
                    0.40 * smoothedExitFactor +
                    0.15 * speedFactor +
                    0.15 * stabilityFactor +
                    0.05 * latencyFactor
            }
        }

        // При очень малой выборке мягко подтягиваем к нейтральному 50
        val effectiveScore = ((weightedSum * 100.0) * (0.4 + 0.6 * confidence) + 50.0 * (0.6 * (1.0 - confidence)))
            .coerceIn(0.0, 100.0)

        return EsapScoreBreakdown(
            totalScore = effectiveScore,
            aliveRate = rawAliveRate,
            serviceRate = rawServiceMajorityRate,
            exitNodeRate = rawExitRate,
            avgSpeedMbps = avgSpeedMbps,
            avgLatencyMs = avgLatencyMs,
            stabilityScore = stabilityFactor,
            confidence = confidence
        )
    }

    private fun computeStabilityFactor(stats: EsapEntityStats): Double {
        if (stats.weightedSessions <= 0.05) return 0.55
        val avgUptime = (stats.weightedUptimeSec / stats.weightedSessions).coerceAtLeast(0.0)
        val uptimeComponent = min(1.0, avgUptime / UPTIME_SATURATION_SEC)
        val failureRate = (stats.weightedFailures / max(1.0, stats.weightedSessions)).coerceIn(0.0, 1.0)
        val reliabilityComponent = 1.0 - failureRate
        return (0.45 * uptimeComponent + 0.55 * reliabilityComponent).coerceIn(0.05, 1.0)
    }
}
