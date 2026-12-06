package com.kiktor.v2whitelist.desktop

import com.kiktor.v2whitelist.core.domain.esap.EsapMode
import com.kiktor.v2whitelist.core.domain.esap.EsapNetworkContext
import com.kiktor.v2whitelist.core.domain.esap.EsapReportSource
import com.kiktor.v2whitelist.core.model.EConfigType
import com.kiktor.v2whitelist.core.model.ProfileItem
import com.kiktor.v2whitelist.desktop.engine.DesktopEsapManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DesktopEsapFailoverTest {

    @Test
    fun `session stability events are isolated across БС and ЧС contexts on failover`() {
        val tempDir = Files.createTempDirectory("esap-failover-test").toFile()
        val scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
        try {
            val esapFile = tempDir.resolve("esap_state.json")
            val manager = DesktopEsapManager(scope = scope, storageFile = esapFile)

            val profileWl = ProfileItem(
                configType = EConfigType.VLESS,
                remarks = "DE Node 1",
                server = "1.2.3.4",
                serverPort = "443",
                subscriptionId = "def_rkp_whitelist"
            )
            val profileBl = ProfileItem(
                configType = EConfigType.VLESS,
                remarks = "NL Node 2",
                server = "5.6.7.8",
                serverPort = "443",
                subscriptionId = "def_rkp_blacklist"
            )

            // Сессия 1 стартовала в БС и упала (failover)
            manager.onSessionStarted(
                guid = "g1",
                profile = profileWl,
                subscriptionName = "RKP WL",
                groupRegexMap = emptyMap(),
                networkContext = EsapNetworkContext.WHITELIST,
                mode = EsapMode.STANDARD
            )
            manager.onSessionEnded(
                endedByFailure = true,
                serversForPrecompute = listOf("g1" to profileWl, "g2" to profileBl),
                groupRegexMap = emptyMap()
            )

            // Сессия 2 после переключения сети стартовала в ЧС и завершилась вручную
            manager.onSessionStarted(
                guid = "g2",
                profile = profileBl,
                subscriptionName = "RKP BL",
                groupRegexMap = emptyMap(),
                networkContext = EsapNetworkContext.BLACKLIST,
                mode = EsapMode.STANDARD
            )
            manager.onSessionEnded(
                endedByFailure = false,
                serversForPrecompute = listOf("g1" to profileWl, "g2" to profileBl),
                groupRegexMap = emptyMap()
            )

            val state = manager.state.value
            val wlSub = state.bucketFor(EsapNetworkContext.WHITELIST).subscriptions["def_rkp_whitelist"]
            val blSub = state.bucketFor(EsapNetworkContext.BLACKLIST).subscriptions["def_rkp_blacklist"]

            assertEquals(1.0, wlSub?.weightedFailures)
            assertEquals(null, state.bucketFor(EsapNetworkContext.BLACKLIST).subscriptions["def_rkp_whitelist"])
            assertEquals(0.0, blSub?.weightedFailures)

            val failureReports = state.reports.filter {
                it.source == EsapReportSource.SESSION_END && it.endedByFailure == true
            }
            assertEquals(1, failureReports.size)
            assertTrue(failureReports.first().networkContext == EsapNetworkContext.WHITELIST)
        } finally {
            scope.cancel()
            tempDir.deleteRecursively()
        }
    }
}
