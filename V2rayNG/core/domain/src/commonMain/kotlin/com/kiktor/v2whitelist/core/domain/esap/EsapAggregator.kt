package com.kiktor.v2whitelist.core.domain.esap

import com.kiktor.v2whitelist.core.model.currentTimeMillis
import kotlin.math.abs
import kotlin.math.pow

/**
 * Накопительный агрегатор метрик ЭСАП с экспоненциальным затуханием (time-decay)
 * и раздельным хранением статистики для БС и ЧС.
 */
object EsapAggregator {

    const val HALF_LIFE_MS = 5L * 24L * 60L * 60L * 1000L // 5 дней
    const val MAX_REPORTS = 60

    /**
     * Записывает пакет замеров серверов (полный скан, прерванный скан или быстрое подключение)
     * и формирует новый отчёт ЭСАП.
     */
    fun recordSamples(
        state: EsapStoreState,
        networkContext: EsapNetworkContext,
        mode: EsapMode,
        source: EsapReportSource,
        samples: List<EsapServerSample>,
        nowMs: Long = currentTimeMillis()
    ): Pair<EsapStoreState, EsapReport> {
        val currentBucket = state.bucketFor(networkContext)

        // Считаем рейтинги подписок до обновления для фиксации дельт корректировки
        val touchedSubIds = samples.map { it.subscriptionId.ifBlank { MANUAL_SUB_ID } }.toSet()
        val scoresBefore = touchedSubIds.associateWith { sid ->
            currentBucket.subscriptions[sid]?.let { EsapScorer.score(it, mode).totalScore } ?: 50.0
        }

        val subs = currentBucket.subscriptions.toMutableMap()
        val subTags = currentBucket.subscriptionTags.toMutableMap()
        val globalTags = currentBucket.globalTags.toMutableMap()
        val snis = currentBucket.snis.toMutableMap()

        var serviceCheckedCount = 0
        var serviceMajorityOkCount = 0
        var exitCheckedCount = 0
        var exitOkCount = 0
        var speedCount = 0
        var speedSum = 0.0
        var aliveCount = 0

        for (sample in samples) {
            val sid = sample.subscriptionId.ifBlank { MANUAL_SUB_ID }
            val subName = sample.subscriptionName.ifBlank { sid }
            val tag = sample.tag.ifBlank { "🌐" }
            val sni = sample.sni.trim().lowercase()

            if (sample.alive) aliveCount++
            if (source != EsapReportSource.SMART_CONNECT) {
                if (sample.servicesChecked > 0) {
                    serviceCheckedCount++
                    if (isServiceMajorityOk(sample.servicesPassed, sample.servicesChecked)) {
                        serviceMajorityOkCount++
                    }
                }
                if (sample.exitNodeChecked) {
                    exitCheckedCount++
                    if (sample.exitNodeOk) exitOkCount++
                }
            }
            val spd = sample.speedMbps
            if (spd != null && spd >= 0.0 && spd.isFinite()) {
                speedCount++
                speedSum += spd
            }

            subs[sid] = updateEntityWithSample(
                existing = subs[sid],
                id = sid,
                displayName = subName,
                subscriptionId = sid,
                sample = sample,
                source = source,
                nowMs = nowMs
            )

            val subTagKey = "$sid::$tag"
            subTags[subTagKey] = updateEntityWithSample(
                existing = subTags[subTagKey],
                id = subTagKey,
                displayName = tag,
                subscriptionId = sid,
                sample = sample,
                source = source,
                nowMs = nowMs
            )

            globalTags[tag] = updateEntityWithSample(
                existing = globalTags[tag],
                id = tag,
                displayName = tag,
                subscriptionId = "",
                sample = sample,
                source = source,
                nowMs = nowMs
            )

            if (sni.isNotBlank()) {
                snis[sni] = updateEntityWithSample(
                    existing = snis[sni],
                    id = sni,
                    displayName = sni,
                    subscriptionId = "",
                    sample = sample,
                    source = source,
                    nowMs = nowMs
                )
            }
        }

        val updatedBucket = EsapContextBucket(
            subscriptions = subs,
            subscriptionTags = subTags,
            globalTags = globalTags,
            snis = snis
        )

        val deltas = touchedSubIds.mapNotNull { sid ->
            val entity = subs[sid] ?: return@mapNotNull null
            val before = scoresBefore[sid] ?: 50.0
            val after = EsapScorer.score(entity, mode).totalScore
            if (abs(after - before) < 0.05) return@mapNotNull null
            EsapAdjustmentDelta(
                entityName = entity.displayName,
                scoreBefore = before,
                scoreAfter = after
            )
        }.sortedByDescending { abs(it.scoreAfter - it.scoreBefore) }.take(5)

        val topSubName = subs.values
            .filter { it.weightedChecked >= 1.0 || it.weightedSmartHits >= 1.0 }
            .maxByOrNull { EsapScorer.score(it, mode).totalScore }
            ?.displayName

        val report = EsapReport(
            id = "esap-${nowMs}-${samples.size}",
            timestampMs = nowMs,
            source = source,
            networkContext = networkContext,
            mode = mode,
            totalChecked = samples.size,
            totalAlive = aliveCount,
            serviceCheckedCount = serviceCheckedCount,
            serviceMajorityOkCount = serviceMajorityOkCount,
            exitNodeCheckedCount = exitCheckedCount,
            exitNodeOkCount = exitOkCount,
            speedTestedCount = speedCount,
            avgSpeedMbps = if (speedCount > 0) speedSum / speedCount else null,
            topSubscriptionName = topSubName,
            adjustments = deltas
        )

        val newBuckets = state.buckets.toMutableMap()
        newBuckets[networkContext.name] = updatedBucket
        val newReports = (listOf(report) + state.reports).take(MAX_REPORTS)

        return state.copy(buckets = newBuckets, reports = newReports) to report
    }

    /**
     * Записывает событие стабильности живой сессии (длительность до отказа или до ручного отключения).
     * Ручное отключение (`endedByFailure = false`) НЕ считается отказом.
     */
    fun recordStabilityEvent(
        state: EsapStoreState,
        event: EsapSessionStabilityEvent,
        nowMs: Long = currentTimeMillis()
    ): EsapStoreState {
        val currentBucket = state.bucketFor(event.networkContext)
        val sid = event.subscriptionId.ifBlank { MANUAL_SUB_ID }
        val subName = event.subscriptionName.ifBlank { sid }
        val tag = event.tag.ifBlank { "🌐" }
        val sni = event.sni.trim().lowercase()

        val subs = currentBucket.subscriptions.toMutableMap()
        val subTags = currentBucket.subscriptionTags.toMutableMap()
        val globalTags = currentBucket.globalTags.toMutableMap()
        val snis = currentBucket.snis.toMutableMap()

        val beforeScore = subs[sid]?.let { EsapScorer.score(it, event.mode).totalScore } ?: 50.0

        subs[sid] = updateEntityWithStability(subs[sid], sid, subName, sid, event, nowMs)
        val subTagKey = "$sid::$tag"
        subTags[subTagKey] = updateEntityWithStability(subTags[subTagKey], subTagKey, tag, sid, event, nowMs)
        globalTags[tag] = updateEntityWithStability(globalTags[tag], tag, tag, "", event, nowMs)
        if (sni.isNotBlank()) {
            snis[sni] = updateEntityWithStability(snis[sni], sni, sni, "", event, nowMs)
        }

        val updatedBucket = EsapContextBucket(
            subscriptions = subs,
            subscriptionTags = subTags,
            globalTags = globalTags,
            snis = snis
        )
        val newBuckets = state.buckets.toMutableMap()
        newBuckets[event.networkContext.name] = updatedBucket

        val afterScore = subs[sid]?.let { EsapScorer.score(it, event.mode).totalScore } ?: 50.0
        val shouldRecordReport = event.endedByFailure || event.uptimeSeconds >= 300L
        val updatedReports = if (shouldRecordReport) {
            val delta = EsapAdjustmentDelta(subName, beforeScore, afterScore)
            val report = EsapReport(
                id = "esap-sess-${nowMs}",
                timestampMs = nowMs,
                source = EsapReportSource.SESSION_END,
                networkContext = event.networkContext,
                mode = event.mode,
                totalChecked = 1,
                totalAlive = if (event.endedByFailure) 0 else 1,
                topSubscriptionName = subs.values.maxByOrNull {
                    EsapScorer.score(it, event.mode).totalScore
                }?.displayName,
                adjustments = listOf(delta),
                uptimeSeconds = event.uptimeSeconds,
                endedByFailure = event.endedByFailure
            )
            (listOf(report) + state.reports).take(MAX_REPORTS)
        } else {
            state.reports
        }

        return state.copy(buckets = newBuckets, reports = updatedReports)
    }

    private fun updateEntityWithSample(
        existing: EsapEntityStats?,
        id: String,
        displayName: String,
        subscriptionId: String,
        sample: EsapServerSample,
        source: EsapReportSource,
        nowMs: Long
    ): EsapEntityStats {
        val decayed = applyDecay(existing, id, displayName, subscriptionId, nowMs)
        val spd = sample.speedMbps?.takeIf { it >= 0.0 && it.isFinite() }
        val lat = sample.latencyMs?.takeIf { it > 0L }
        if (source == EsapReportSource.SMART_CONNECT) {
            return decayed.copy(
                displayName = displayName,
                lastUpdatedMs = nowMs,
                weightedSmartHits = decayed.weightedSmartHits + if (sample.alive) 1.0 else 0.0,
                weightedSpeedCount = decayed.weightedSpeedCount + if (spd != null) 1.0 else 0.0,
                weightedSpeedSumMbps = decayed.weightedSpeedSumMbps + (spd ?: 0.0),
                weightedLatencyCount = decayed.weightedLatencyCount + if (lat != null) 1.0 else 0.0,
                weightedLatencySumMs = decayed.weightedLatencySumMs + (lat?.toDouble() ?: 0.0),
                totalSamplesSeen = decayed.totalSamplesSeen + 1
            )
        }
        val hasSvc = sample.servicesChecked > 0
        val svcMajority = hasSvc && isServiceMajorityOk(sample.servicesPassed, sample.servicesChecked)
        val svcRatio = if (hasSvc) {
            (sample.servicesPassed.toDouble() / sample.servicesChecked.toDouble()).coerceIn(0.0, 1.0)
        } else 0.0

        return decayed.copy(
            displayName = displayName,
            lastUpdatedMs = nowMs,
            weightedChecked = decayed.weightedChecked + 1.0,
            weightedAlive = decayed.weightedAlive + if (sample.alive) 1.0 else 0.0,
            weightedServiceChecked = decayed.weightedServiceChecked + if (hasSvc) 1.0 else 0.0,
            weightedServiceMajorityOk = decayed.weightedServiceMajorityOk + if (svcMajority) 1.0 else 0.0,
            weightedServiceRatioSum = decayed.weightedServiceRatioSum + svcRatio,
            weightedExitChecked = decayed.weightedExitChecked + if (sample.exitNodeChecked) 1.0 else 0.0,
            weightedExitOk = decayed.weightedExitOk + if (sample.exitNodeChecked && sample.exitNodeOk) 1.0 else 0.0,
            weightedSpeedCount = decayed.weightedSpeedCount + if (spd != null) 1.0 else 0.0,
            weightedSpeedSumMbps = decayed.weightedSpeedSumMbps + (spd ?: 0.0),
            weightedLatencyCount = decayed.weightedLatencyCount + if (lat != null) 1.0 else 0.0,
            weightedLatencySumMs = decayed.weightedLatencySumMs + (lat?.toDouble() ?: 0.0),
            totalSamplesSeen = decayed.totalSamplesSeen + 1
        )
    }

    private fun updateEntityWithStability(
        existing: EsapEntityStats?,
        id: String,
        displayName: String,
        subscriptionId: String,
        event: EsapSessionStabilityEvent,
        nowMs: Long
    ): EsapEntityStats {
        val decayed = applyDecay(existing, id, displayName, subscriptionId, nowMs)
        val clampedUptime = event.uptimeSeconds.coerceIn(0L, 86_400L).toDouble()
        return decayed.copy(
            displayName = displayName,
            lastUpdatedMs = nowMs,
            weightedSessions = decayed.weightedSessions + 1.0,
            weightedUptimeSec = decayed.weightedUptimeSec + clampedUptime,
            weightedFailures = decayed.weightedFailures + if (event.endedByFailure) 1.0 else 0.0
        )
    }

    private fun applyDecay(
        existing: EsapEntityStats?,
        id: String,
        displayName: String,
        subscriptionId: String,
        nowMs: Long
    ): EsapEntityStats {
        if (existing == null) {
            return EsapEntityStats(
                id = id,
                displayName = displayName,
                subscriptionId = subscriptionId,
                lastUpdatedMs = nowMs
            )
        }
        val dt = (nowMs - existing.lastUpdatedMs).coerceAtLeast(0L)
        if (dt <= 60_000L) return existing
        val factor = 0.5.pow(dt.toDouble() / HALF_LIFE_MS.toDouble())
        return existing.copy(
            weightedChecked = existing.weightedChecked * factor,
            weightedAlive = existing.weightedAlive * factor,
            weightedServiceChecked = existing.weightedServiceChecked * factor,
            weightedServiceMajorityOk = existing.weightedServiceMajorityOk * factor,
            weightedServiceRatioSum = existing.weightedServiceRatioSum * factor,
            weightedExitChecked = existing.weightedExitChecked * factor,
            weightedExitOk = existing.weightedExitOk * factor,
            weightedSpeedCount = existing.weightedSpeedCount * factor,
            weightedSpeedSumMbps = existing.weightedSpeedSumMbps * factor,
            weightedLatencyCount = existing.weightedLatencyCount * factor,
            weightedLatencySumMs = existing.weightedLatencySumMs * factor,
            weightedSessions = existing.weightedSessions * factor,
            weightedUptimeSec = existing.weightedUptimeSec * factor,
            weightedFailures = existing.weightedFailures * factor,
            weightedSmartHits = existing.weightedSmartHits * factor
        )
    }

    fun recordStrategySnapshot(
        state: EsapStoreState,
        networkContext: EsapNetworkContext,
        snapshot: V2WStrategySnapshot
    ): EsapStoreState {
        val currentBucket = state.bucketFor(networkContext)
        val updatedBuckets = state.buckets.toMutableMap()
        updatedBuckets[networkContext.name] = currentBucket.copy(strategySnapshot = snapshot)
        return state.copy(buckets = updatedBuckets)
    }

    fun updateStrategyPreferences(
        state: EsapStoreState,
        networkContext: EsapNetworkContext,
        preferences: V2WStrategyPreferences
    ): EsapStoreState {
        val currentBucket = state.bucketFor(networkContext)
        val updatedBuckets = state.buckets.toMutableMap()
        updatedBuckets[networkContext.name] = currentBucket.copy(strategyPreferences = preferences)
        return state.copy(buckets = updatedBuckets)
    }

    fun resetStrategySnapshot(
        state: EsapStoreState,
        networkContext: EsapNetworkContext
    ): EsapStoreState {
        val currentBucket = state.bucketFor(networkContext)
        val updatedBuckets = state.buckets.toMutableMap()
        updatedBuckets[networkContext.name] = currentBucket.copy(strategySnapshot = null)
        return state.copy(buckets = updatedBuckets)
    }

    fun isServiceMajorityOk(passed: Int, total: Int): Boolean {
        if (total <= 0) return false
        return passed * 2 > total || (total == 1 && passed == 1)
    }

    const val MANUAL_SUB_ID = "__manual__"
}
