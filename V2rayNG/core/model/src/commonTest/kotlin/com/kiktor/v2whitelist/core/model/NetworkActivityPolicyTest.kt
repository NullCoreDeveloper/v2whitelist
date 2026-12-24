package com.kiktor.v2whitelist.core.model

import com.kiktor.v2whitelist.core.model.logger.NetworkAuditRoute
import com.kiktor.v2whitelist.core.model.logger.NetworkAuditStatus
import com.kiktor.v2whitelist.core.model.logger.ServiceNetworkAuditLog
import com.kiktor.v2whitelist.core.model.logger.ServiceNetworkModule
import com.kiktor.v2whitelist.core.model.network.ExitIpPolicy
import com.kiktor.v2whitelist.core.model.network.NetworkActivityPolicy
import com.kiktor.v2whitelist.core.model.network.NetworkActivityPreset
import com.kiktor.v2whitelist.core.model.network.ServiceRoutePolicy
import com.kiktor.v2whitelist.core.model.network.WinTunSelfTestPolicy
import com.kiktor.v2whitelist.core.model.network.withManualEdit
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NetworkActivityPolicyTest {

    private val json = Json { ignoreUnknownKeys = true }

    @BeforeTest
    fun setup() {
        ServiceNetworkAuditLog.clear()
    }

    @Test
    fun testMinimumPresetKeepsCriticalFeaturesEnabled() {
        val min = NetworkActivityPolicy.forPreset(NetworkActivityPreset.MINIMUM)
        assertTrue(min.startupNetworkCheckEnabled, "Стартовая проверка БС/ЧС должна оставаться включённой в Минимуме")
        assertTrue(min.appUpdateCheckEnabled, "Проверка обновлений должна оставаться включённой в Минимуме")
        assertTrue(min.heartbeatEnabled, "Heartbeat Auto-Failover должен оставаться включённым в Минимуме")
        assertTrue(min.networkArbitrationEnabled, "Арбитраж физ. сети должен оставаться включённым в Минимуме")
        assertEquals(ExitIpPolicy.ON_VPN_CONNECT, min.exitIpPolicy)
        assertTrue(min.winTunSelfTestPolicy != WinTunSelfTestPolicy.DISABLED)
        assertTrue(min.vipBackgroundCacheEnabled)
        assertFalse(min.vipBackgroundCacheWithSpeedtest)
        assertFalse(min.subAutoUpdateEnabled)
        assertEquals(ServiceRoutePolicy.VPN_ONLY, min.subRoutePolicy)
    }

    @Test
    fun testRestrainedPresetValues() {
        val restrained = NetworkActivityPolicy.forPreset(NetworkActivityPreset.RESTRAINED)
        assertEquals(NetworkActivityPreset.RESTRAINED, restrained.preset)
        assertEquals(360, restrained.subUpdateIntervalMinutes)
        assertFalse(restrained.subBackgroundWhenAppClosed)
        assertEquals(120, restrained.heartbeatIntervalSec)
        assertFalse(restrained.heartbeatWarmDoubleProbe)
        assertFalse(restrained.wakeupProbeEnabled)
        assertEquals(ExitIpPolicy.ON_VPN_CONNECT, restrained.exitIpPolicy)
    }

    @Test
    fun testDetectPresetAndManualEditSwitchesToCustom() {
        val std = NetworkActivityPolicy.forPreset(NetworkActivityPreset.STANDARD)
        assertEquals(NetworkActivityPreset.STANDARD, NetworkActivityPolicy.detectPreset(std))

        val edited = std.withManualEdit { it.copy(heartbeatIntervalSec = 75) }
        assertEquals(NetworkActivityPreset.CUSTOM, edited.preset)
        assertEquals(NetworkActivityPreset.CUSTOM, NetworkActivityPolicy.detectPreset(edited))
        assertEquals(75, edited.heartbeatIntervalSec)
    }

    @Test
    fun testManualEditRevertsToPresetWhenValuesMatchStandard() {
        val std = NetworkActivityPolicy.forPreset(NetworkActivityPreset.STANDARD)

        val sameAsStd = std.withManualEdit {
            it.copy(subRoutePolicy = ServiceRoutePolicy.AUTO, subAutoUpdateEnabled = true)
        }
        assertEquals(NetworkActivityPreset.STANDARD, sameAsStd.preset)

        val custom = sameAsStd.withManualEdit {
            it.copy(subRoutePolicy = ServiceRoutePolicy.VPN_ONLY)
        }
        assertEquals(NetworkActivityPreset.CUSTOM, custom.preset)

        val reverted = custom.withManualEdit {
            it.copy(subRoutePolicy = ServiceRoutePolicy.AUTO)
        }
        assertEquals(NetworkActivityPreset.STANDARD, reverted.preset)
    }

    @Test
    fun testSerializationRoundTrip() {
        val original = NetworkActivityPolicy.forPreset(NetworkActivityPreset.RESTRAINED)
            .withManualEdit { it.copy(subRoutePolicy = ServiceRoutePolicy.DIRECT_ONLY, geoAutoUpdateDays = 14) }
        val encoded = json.encodeToString(original)
        val decoded = json.decodeFromString<NetworkActivityPolicy>(encoded)
        assertEquals(original, decoded)
    }

    @Test
    fun testAuditLogRingBufferAndSanitization() {
        for (i in 1..280) {
            ServiceNetworkAuditLog.record(
                module = ServiceNetworkModule.SUBSCRIPTION,
                hostOrUrl = "https://user:pass@sub.example.com/list?token=supersecret$i",
                route = NetworkAuditRoute.VPN,
                status = NetworkAuditStatus.OK,
                detail = "Authorization: Bearer my_secret_token_$i"
            )
        }
        val entries = ServiceNetworkAuditLog.snapshot()
        assertEquals(ServiceNetworkAuditLog.MAX_ENTRIES, entries.size)
        val latest = entries.first()
        assertEquals("sub.example.com", latest.host)
        assertFalse(latest.host.contains("supersecret"))
        assertFalse(latest.detail.contains("my_secret_token"))
        assertTrue(ServiceNetworkAuditLog.exportText().contains("[Subscription]"))

        ServiceNetworkAuditLog.clear()
        assertEquals(0, ServiceNetworkAuditLog.snapshot().size)
    }

    @Test
    fun testAuditLogExtractsCommaSeparatedUrls() {
        ServiceNetworkAuditLog.record(
            module = ServiceNetworkModule.NETWORK_CHECK,
            hostOrUrl = "https://google.com/generate_204, https://ya.ru/favicon.ico",
            route = NetworkAuditRoute.DIRECT,
            status = NetworkAuditStatus.OK,
            detail = "FULL_INTERNET"
        )
        val latest = ServiceNetworkAuditLog.snapshot().first()
        assertEquals("google.com, ya.ru", latest.host)
        ServiceNetworkAuditLog.clear()
    }
}
