package com.kiktor.v2whitelist.core.domain.esap

import com.kiktor.v2whitelist.core.model.EConfigType
import com.kiktor.v2whitelist.core.model.ProfileItem
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class EsapCoreTest {

    @Test
    fun bayesianSmoothingPreventsSingleLuckyNodeFromBeatingStrongSubscription() {
        val now = 1_000_000L
        var state = EsapStoreState()

        // Подписка A: 1 из 1 (100% на 1 замере)
        val samplesA = listOf(
            EsapServerSample("subA", "LuckyOne", "🇩🇪", "cdn.example.com", alive = true)
        )
        state = EsapAggregator.recordSamples(
            state, EsapNetworkContext.WHITELIST, EsapMode.STANDARD, EsapReportSource.FULL_SCAN, samplesA, now
        ).first

        // Подписка B: 45 из 50 (90% на большой выборке)
        val samplesB = (1..50).map { i ->
            EsapServerSample("subB", "SolidSub", "🇩🇪", "good.sni.net", alive = i <= 45)
        }
        state = EsapAggregator.recordSamples(
            state, EsapNetworkContext.WHITELIST, EsapMode.STANDARD, EsapReportSource.FULL_SCAN, samplesB, now
        ).first

        val bucket = state.bucketFor(EsapNetworkContext.WHITELIST)
        val scoreA = EsapScorer.score(bucket.subscriptions.getValue("subA"), EsapMode.STANDARD).totalScore
        val scoreB = EsapScorer.score(bucket.subscriptions.getValue("subB"), EsapMode.STANDARD).totalScore

        assertTrue(scoreB > scoreA, "SolidSub 45/50 ($scoreB) must outscore LuckyOne 1/1 ($scoreA)")
    }

    @Test
    fun whitelistAndBlacklistStatsAreStrictlyIsolated() {
        val now = 2_000_000L
        var state = EsapStoreState()

        // В ЧС подписка отличная
        val blSamples = (1..10).map {
            EsapServerSample("sub1", "SubOne", "🇺🇸", "a.com", alive = true)
        }
        state = EsapAggregator.recordSamples(
            state, EsapNetworkContext.BLACKLIST, EsapMode.STANDARD, EsapReportSource.FULL_SCAN, blSamples, now
        ).first

        // В БС эта же подписка мертвая
        val wlSamples = (1..10).map {
            EsapServerSample("sub1", "SubOne", "🇺🇸", "a.com", alive = false)
        }
        state = EsapAggregator.recordSamples(
            state, EsapNetworkContext.WHITELIST, EsapMode.STANDARD, EsapReportSource.FULL_SCAN, wlSamples, now
        ).first

        val blScore = EsapScorer.score(state.bucketFor(EsapNetworkContext.BLACKLIST).subscriptions.getValue("sub1"), EsapMode.STANDARD).totalScore
        val wlScore = EsapScorer.score(state.bucketFor(EsapNetworkContext.WHITELIST).subscriptions.getValue("sub1"), EsapMode.STANDARD).totalScore

        assertTrue(blScore > 60.0)
        assertTrue(wlScore < 40.0)
        assertNotEquals(blScore, wlScore)
    }

    @Test
    fun servicesAndExitNodeModesUseRespectiveMetrics() {
        val now = 3_000_000L
        var state = EsapStoreState()

        // SubServices: все живы, сервисы проходят, но exit node падает
        val svcSamples = (1..10).map {
            EsapServerSample(
                subscriptionId = "subSvc",
                subscriptionName = "SvcSub",
                tag = "🇳🇱",
                sni = "svc.io",
                alive = true,
                servicesChecked = 5,
                servicesPassed = 5,
                exitNodeChecked = true,
                exitNodeOk = false
            )
        }
        // SubExit: все живы, сервисы плохие, но exit node работает 10/10
        val exitSamples = (1..10).map {
            EsapServerSample(
                subscriptionId = "subExit",
                subscriptionName = "ExitSub",
                tag = "🇫🇮",
                sni = "exit.io",
                alive = true,
                servicesChecked = 5,
                servicesPassed = 0,
                exitNodeChecked = true,
                exitNodeOk = true
            )
        }

        state = EsapAggregator.recordSamples(
            state, EsapNetworkContext.WHITELIST, EsapMode.SERVICES, EsapReportSource.FULL_SCAN, svcSamples + exitSamples, now
        ).first

        val bucket = state.bucketFor(EsapNetworkContext.WHITELIST)
        val svcInSvcMode = EsapScorer.score(bucket.subscriptions.getValue("subSvc"), EsapMode.SERVICES).totalScore
        val exitInSvcMode = EsapScorer.score(bucket.subscriptions.getValue("subExit"), EsapMode.SERVICES).totalScore
        assertTrue(svcInSvcMode > exitInSvcMode)

        val svcInExitMode = EsapScorer.score(bucket.subscriptions.getValue("subSvc"), EsapMode.EXIT_NODE).totalScore
        val exitInExitMode = EsapScorer.score(bucket.subscriptions.getValue("subExit"), EsapMode.EXIT_NODE).totalScore
        assertTrue(exitInExitMode > svcInExitMode)
    }

    @Test
    fun manualDisconnectDoesNotPenalizeStability() {
        val now = 4_000_000L
        var state = EsapStoreState()

        state = EsapAggregator.recordStabilityEvent(
            state,
            EsapSessionStabilityEvent("s1", "S1", "🇩🇪", "good.sni", EsapNetworkContext.WHITELIST, EsapMode.STANDARD, 1500L, endedByFailure = false),
            now
        )
        state = EsapAggregator.recordStabilityEvent(
            state,
            EsapSessionStabilityEvent("s2", "S2", "🇩🇪", "bad.sni", EsapNetworkContext.WHITELIST, EsapMode.STANDARD, 60L, endedByFailure = true),
            now
        )

        val bucket = state.bucketFor(EsapNetworkContext.WHITELIST)
        assertEquals(0.0, bucket.subscriptions.getValue("s1").weightedFailures)
        assertEquals(1.0, bucket.subscriptions.getValue("s2").weightedFailures)

        val b1 = EsapScorer.score(bucket.subscriptions.getValue("s1"), EsapMode.STANDARD)
        val b2 = EsapScorer.score(bucket.subscriptions.getValue("s2"), EsapMode.STANDARD)
        assertTrue(b1.stabilityScore > b2.stabilityScore)
    }

    @Test
    fun gradientRankerPrioritizesTopSubscriptionsLocationsAndSniWithMixing() {
        val now = 5_000_000L
        var state = EsapStoreState()

        val good = (1..20).map {
            EsapServerSample("topSub", "TopSub", "🇫🇮", "best.sni.org", alive = true, speedMbps = 25.0, latencyMs = 150L)
        }
        val bad = (1..20).map {
            EsapServerSample("badSub", "BadSub", "🇹🇷", "bad.sni.org", alive = false)
        }
        state = EsapAggregator.recordSamples(
            state, EsapNetworkContext.WHITELIST, EsapMode.STANDARD, EsapReportSource.FULL_SCAN, good + bad, now
        ).first

        val profiles = listOf(
            "bad-1" to ProfileItem(configType = EConfigType.VLESS, subscriptionId = "badSub", remarks = "🇹🇷 Bad 1", sni = "bad.sni.org"),
            "bad-2" to ProfileItem(configType = EConfigType.VLESS, subscriptionId = "badSub", remarks = "🇹🇷 Bad 2", sni = "bad.sni.org"),
            "top-1" to ProfileItem(configType = EConfigType.VLESS, subscriptionId = "topSub", remarks = "🇫🇮 Top 1", sni = "best.sni.org"),
            "top-2" to ProfileItem(configType = EConfigType.VLESS, subscriptionId = "topSub", remarks = "🇫🇮 Top 2", sni = "best.sni.org")
        )
        val metas = profiles.map { (g, p) -> EsapGradientRanker.extractMeta(g, p) }
        val precomputed = EsapGradientRanker.precomputeWeights(state, metas, EsapNetworkContext.WHITELIST, EsapMode.STANDARD, now)

        val rng = Random(42)
        var topFirstCount = 0
        repeat(40) {
            val ranked = EsapGradientRanker.rankGradient(profiles, { it.first }, precomputed, rng)
            if (ranked.first().first.startsWith("top-")) topFirstCount++
        }
        assertTrue(topFirstCount >= 35, "Top subscription+location+SNI must dominate top positions ($topFirstCount/40)")
    }

    @Test
    fun explainerProducesNonEmptyStringsForAllFourLocales() {
        val now = 6_000_000L
        val samples = listOf(
            EsapServerSample("s1", "AlphaSub", "🇩🇪", "dl.google.com", alive = true, servicesChecked = 4, servicesPassed = 3, speedMbps = 15.2, latencyMs = 210L)
        )
        val (state, report) = EsapAggregator.recordSamples(
            EsapStoreState(), EsapNetworkContext.WHITELIST, EsapMode.SERVICES, EsapReportSource.FULL_SCAN, samples, now
        )
        val stats = state.bucketFor(EsapNetworkContext.WHITELIST).subscriptions.getValue("s1")
        val breakdown = EsapScorer.score(stats, EsapMode.SERVICES)

        for (locale in EsapLocale.entries) {
            val entityText = EsapExplainer.explainEntity(stats, breakdown, EsapMode.SERVICES, locale)
            val reportText = EsapExplainer.explainReport(report, locale)
            assertFalse(entityText.isBlank(), "Entity explanation blank for $locale")
            assertFalse(reportText.isBlank(), "Report explanation blank for $locale")
        }
    }

    @Test
    fun smartConnectSamplesDoNotProduceFakeHundredPercentAliveOrExit() {
        val now = 7_000_000L
        val samples = (1..5).map { idx ->
            EsapServerSample(
                subscriptionId = "smartSub",
                subscriptionName = "SmartSub",
                tag = "🇩🇪",
                sni = "smart.example.org",
                alive = true,
                servicesChecked = 5,
                servicesPassed = 5,
                exitNodeChecked = true,
                exitNodeOk = true,
                speedMbps = if (idx == 1) 20.0 else null,
                latencyMs = 200L
            )
        }
        val (state, report) = EsapAggregator.recordSamples(
            EsapStoreState(),
            EsapNetworkContext.BLACKLIST,
            EsapMode.EXIT_NODE,
            EsapReportSource.SMART_CONNECT,
            samples,
            now
        )
        val stats = state.bucketFor(EsapNetworkContext.BLACKLIST).subscriptions.getValue("smartSub")
        val breakdownExit = EsapScorer.score(stats, EsapMode.EXIT_NODE)
        val breakdownSvc = EsapScorer.score(stats, EsapMode.SERVICES)

        assertEquals(null, breakdownExit.aliveRate, "SmartConnect must not produce fake aliveRate 100%")
        assertEquals(null, breakdownExit.exitNodeRate, "SmartConnect must not produce fake exitNodeRate 100%")
        assertEquals(null, breakdownSvc.serviceRate, "SmartConnect must not produce fake serviceRate 100%")
        assertEquals(0, report.serviceCheckedCount, "SmartConnect report must not record survivor-only service checks")
        assertEquals(0, report.exitNodeCheckedCount, "SmartConnect report must not record survivor-only exit checks")
        assertEquals(0.0, stats.weightedChecked)
        assertTrue(stats.weightedSmartHits >= 5.0)
        assertTrue(breakdownExit.totalScore > 50.0, "Speed and SmartConnect hits should raise score above 50")

        for (locale in EsapLocale.entries) {
            val entityText = EsapExplainer.explainEntity(stats, breakdownExit, EsapMode.EXIT_NODE, locale)
            val reportText = EsapExplainer.explainReport(report, locale)
            assertFalse(entityText.contains("100%"), "Entity text must not claim 100% on SmartConnect only ($locale): $entityText")
            assertFalse(reportText.contains("100%"), "Report text must not claim 100% on SmartConnect ($locale): $reportText")
        }
    }

    @Test
    fun strategySnapshotAndPreferencesPersistSeparatelyPerContext() {
        val rawFromGo = """{"schema_version":1,"best_strategy":"tcp","preferred_strategy":"","total_success":12.0,"dial_starts_per_sec":70,"dial_burst":8,"hedge_delay_ms":900,"strategies":[{"name":"direct","score":32.4,"success_rate":0.1,"avg_latency_ms":0,"weighted_attempts":10,"weighted_success":1,"weighted_latency_ms":0,"weighted_latency_count":0,"weight":0.285},{"name":"tcp","score":78.9,"success_rate":0.85,"avg_latency_ms":145.2,"weighted_attempts":14,"weighted_success":11.9,"weighted_latency_ms":1728.0,"weighted_latency_count":11.9,"weight":7.879},{"name":"record","score":51.0,"success_rate":0.5,"avg_latency_ms":210.0,"weighted_attempts":4,"weighted_success":2,"weighted_latency_ms":420.0,"weighted_latency_count":2,"weight":1.074}]}"""
        val decoded = EsapJsonCodec.decodeStrategySnapshot(rawFromGo)
        assertTrue(decoded != null, "Expected valid strategy snapshot decoding")
        assertEquals("tcp", decoded.bestStrategy)
        assertEquals(3, decoded.strategies.size)
        assertEquals(70, decoded.dialStartsPerSec)
        assertEquals(900, decoded.hedgeDelayMs)

        val prefsWl = V2WStrategyPreferences(
            preferredStrategy = "tcp",
            dialStartsPerSec = 80,
            dialBurst = 6,
            hedgeDelayMs = 700
        )
        var state = EsapStoreState()
        state = EsapAggregator.recordStrategySnapshot(state, EsapNetworkContext.WHITELIST, decoded)
        state = EsapAggregator.updateStrategyPreferences(state, EsapNetworkContext.WHITELIST, prefsWl)

        val encoded = EsapJsonCodec.encodeState(state)
        val restored = EsapJsonCodec.decodeState(encoded)
        assertEquals("tcp", restored.bucketFor(EsapNetworkContext.WHITELIST).strategySnapshot?.bestStrategy)
        assertEquals(prefsWl, restored.bucketFor(EsapNetworkContext.WHITELIST).strategyPreferences)
        assertEquals(null, restored.bucketFor(EsapNetworkContext.BLACKLIST).strategySnapshot)

        val reencodedSnap = EsapJsonCodec.encodeStrategySnapshot(decoded)
        assertTrue(reencodedSnap.contains("\"schema_version\":1"))
        assertTrue(reencodedSnap.contains("\"best_strategy\":\"tcp\""))
        assertTrue(reencodedSnap.contains("\"strategies\":["))

        val afterReset = EsapAggregator.resetStrategySnapshot(restored, EsapNetworkContext.WHITELIST)
        assertEquals(null, afterReset.bucketFor(EsapNetworkContext.WHITELIST).strategySnapshot)
        assertEquals(prefsWl, afterReset.bucketFor(EsapNetworkContext.WHITELIST).strategyPreferences)
    }
}
