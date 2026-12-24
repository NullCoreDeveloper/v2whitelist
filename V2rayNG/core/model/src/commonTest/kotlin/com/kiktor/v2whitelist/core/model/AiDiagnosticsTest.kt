package com.kiktor.v2whitelist.core.model

import com.kiktor.v2whitelist.core.model.diagnostics.AiDiagnosticsFormatter
import com.kiktor.v2whitelist.core.model.diagnostics.AiDiagnosticsSanitizer
import com.kiktor.v2whitelist.core.model.diagnostics.AiDiagnosticsSnapshot
import com.kiktor.v2whitelist.core.model.diagnostics.AiEsapSubSummary
import com.kiktor.v2whitelist.core.model.diagnostics.AiSettingsPatchParser
import com.kiktor.v2whitelist.core.model.diagnostics.AiStrategyDiagInfo
import com.kiktor.v2whitelist.core.model.diagnostics.AiStrategyMetricInfo
import com.kiktor.v2whitelist.core.model.diagnostics.AiSubDiagInfo
import com.kiktor.v2whitelist.core.model.diagnostics.PROBEL_PATCH_MARKER
import com.kiktor.v2whitelist.core.model.network.NetworkActivityPolicy
import com.kiktor.v2whitelist.core.model.network.NetworkActivityPreset
import com.kiktor.v2whitelist.core.model.network.ServiceRoutePolicy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AiDiagnosticsTest {

    @Test
    fun sanitizerMasksSecretsPathsAndPublicIpsWhileKeepingLocalAndDns() {
        val raw = buildString {
            append("uri=vless://abc@example.com:443?pbk=secretPbk&sid=1234#node ")
            append("proxy=http://user:pass@1.2.3.4:8080 ")
            append("Authorization: Bearer my-super-token ")
            append("password=topsecret ")
            append("uuid=123e4567-e89b-12d3-a456-426614174000 ")
            append("linux=/home/alice/.config/probel ")
            append("mac=/Users/bob/Library ")
            append("win=C:\\Users\\Charlie\\AppData\\Local ")
            append("pub=95.165.44.77 priv=192.168.1.5 lan=10.0.0.2 dns=1.1.1.1 dns2=8.8.8.8 ")
            append("v6pub=2001:0db8:85a3::8a2e:0370:7334 v6ll=fe80::1 v6lo=::1 time=12:34:56")
        }

        val sanitized = AiDiagnosticsSanitizer.sanitizeLine(raw)

        assertFalse(sanitized.contains("vless://"))
        assertFalse(sanitized.contains("user:pass"))
        assertFalse(sanitized.contains("my-super-token"))
        assertFalse(sanitized.contains("topsecret"))
        assertFalse(sanitized.contains("123e4567-e89b-12d3-a456-426614174000"))
        assertFalse(sanitized.contains("alice"))
        assertFalse(sanitized.contains("bob"))
        assertFalse(sanitized.contains("Charlie"))
        assertFalse(sanitized.contains("95.165.44.77"))
        assertTrue(sanitized.contains("95.165.x.x"))
        assertTrue(sanitized.contains("192.168.1.5"))
        assertTrue(sanitized.contains("10.0.0.2"))
        assertTrue(sanitized.contains("1.1.1.1"))
        assertTrue(sanitized.contains("8.8.8.8"))
        assertFalse(sanitized.contains("2001:0db8:85a3::8a2e:0370:7334"))
        assertFalse(sanitized.contains("8a2e:0370:7334"))
        assertTrue(sanitized.contains("<redacted-ipv6>"))
        assertTrue(sanitized.contains("fe80::1"))
        assertTrue(sanitized.contains("::1"))
        assertTrue(sanitized.contains("12:34:56"))
    }

    @Test
    fun formatterIncludesAllSectionsAndRedactsPersonalSubscription() {
        val snapshot = AiDiagnosticsSnapshot(
            platform = "Desktop",
            generatedAt = "2026-12-24 10:00:00 +0500",
            timeZone = "Asia/Yekaterinburg",
            appVersion = "1.2.3",
            osInfo = "Linux 6.x",
            portableMode = false,
            runtimeState = mapOf("coreState" to "STOPPED", "exitIp" to "95.165.44.77"),
            totalServers = 120,
            regularServers = 115,
            personalServers = 5,
            vipCacheSize = 3,
            selectedServerInfo = "DE-01 (VLESS)",
            subscriptions = listOf(
                AiSubDiagInfo("s1", "PublicFeed", enabled = true, personal = false, serverCount = 115, lastUpdatedStr = "2026-12-23 08:00", ageMinutes = 1560, failed = true),
                AiSubDiagInfo("s2", "MySecretVpsSub", enabled = true, personal = true, serverCount = 5, lastUpdatedStr = "2026-12-24 09:00", ageMinutes = 60, failed = false)
            ),
            settings = mapOf("scenario" to "WHITELIST", "subUpdateOnlyViaVpn" to "true"),
            networkPolicy = NetworkActivityPolicy(
                preset = NetworkActivityPreset.CUSTOM,
                subRoutePolicy = ServiceRoutePolicy.VPN_ONLY,
                whitelistDnsFallbackEnabled = false
            ),
            networkAuditEntries = listOf("[10:00:01] [Subscription] BLOCKED BLOCKED_BY_POLICY example.com"),
            esapContext = "WHITELIST",
            esapTopSubs = listOf(AiEsapSubSummary("PublicFeed", 64.5, 42, 100)),
            strategyInfo = AiStrategyDiagInfo(
                networkContext = "WHITELIST",
                bestStrategy = "tcp",
                preferredStrategy = "",
                dialStartsPerSec = 40,
                dialBurst = 8,
                hedgeDelayMs = 900,
                totalSuccess = 25.4,
                metrics = listOf(AiStrategyMetricInfo("tcp", 72.3, 60, 180, 30))
            ),
            recentLogs = listOf("[10:00:02] [Scanner] connect failed via 95.165.44.77")
        )

        val report = AiDiagnosticsFormatter.format(snapshot)

        assertTrue(report.contains(PROBEL_PATCH_MARKER))
        assertTrue(report.contains("[DEVICE & APP]"))
        assertTrue(report.contains("[RUNTIME & NETWORK]"))
        assertTrue(report.contains("[SERVERS]"))
        assertTrue(report.contains("[SUBSCRIPTIONS]"))
        assertTrue(report.contains("staleOver24h=1"))
        assertFalse(report.contains("MySecretVpsSub"))
        assertTrue(report.contains("name='<personal>'"))
        assertTrue(report.contains("age=1d2h"))
        assertTrue(report.contains("[NETWORK CONTROL POLICY]"))
        assertTrue(report.contains("subRoutePolicy=VPN_ONLY"))
        assertTrue(report.contains("whitelistDnsFallbackEnabled=false"))
        assertTrue(report.contains("[NETWORK CONTROL AUDIT]"))
        assertTrue(report.contains("BLOCKED_BY_POLICY"))
        assertTrue(report.contains("[ESAP]"))
        assertTrue(report.contains("[V2W-CORE STRATEGY ANALYZER]"))
        assertTrue(report.contains("best=tcp"))
        assertTrue(report.contains("[RECENT LOGS]"))
        assertFalse(report.contains("95.165.44.77"))
        assertTrue(report.contains("95.165.x.x"))
    }

    @Test
    fun parserHandlesCleanPatchBlock() {
        val text = """
            $PROBEL_PATCH_MARKER
            {"subUpdateOnlyViaVpn": false, "networkControlPreset": "STANDARD", "v2wDialStartsPerSec": 45}
        """.trimIndent()

        val result = AiSettingsPatchParser.parse(text).getOrThrow()
        assertEquals(false, result.patch.subUpdateOnlyViaVpn)
        assertEquals("STANDARD", result.patch.networkControlPreset)
        assertEquals(45, result.patch.v2wDialStartsPerSec)
        assertEquals(3, result.patch.changeCount())
        assertTrue(result.ignoredUnknownKeys.isEmpty())
        assertTrue(result.rejectedUnsafeKeys.isEmpty())
    }

    @Test
    fun parserExtractsPatchFromMarkdownResponseWithBracesAround() {
        val text = """
            Проблема в том, что включено обновление {только через VPN}.
            Примени этот патч:
            ```json
            PROBEL-PATCH-V1
            {
              "scenario": "auto",
              "v2wPreferredStrategy": "auto",
              "ncSubRoutePolicy": "auto",
              "resetLocationFilter": true
            }
            ```
            Затем проверь подключение {снова}.
        """.trimIndent()

        assertTrue(AiSettingsPatchParser.containsPatch(text))
        val result = AiSettingsPatchParser.parse(text).getOrThrow()
        assertEquals("AUTO", result.patch.scenario)
        assertEquals("", result.patch.v2wPreferredStrategy)
        assertEquals("AUTO", result.patch.ncSubRoutePolicy)
        assertEquals(true, result.patch.resetLocationFilter)
    }

    @Test
    fun parserRejectsUnsafeKeysIgnoresUnknownAndValidatesRanges() {
        val text = """
            $PROBEL_PATCH_MARKER
            {
              "subAutoUpdate": true,
              "allowInsecure": true,
              "globalSni": "evil.example",
              "magicTurboMode": true,
              "v2wDialStartsPerSec": 999,
              "v2wHedgeDelayMs": 100
            }
        """.trimIndent()

        val result = AiSettingsPatchParser.parse(text).getOrThrow()
        assertEquals(true, result.patch.subAutoUpdate)
        assertNull(result.patch.v2wDialStartsPerSec)
        assertNull(result.patch.v2wHedgeDelayMs)
        assertEquals(listOf("allowInsecure", "globalSni"), result.rejectedUnsafeKeys)
        assertEquals(listOf("magicTurboMode"), result.ignoredUnknownKeys)
        assertEquals(2, result.validationWarnings.size)
    }

    @Test
    fun parserFailsWhenMissingMarkerOrNoValidChanges() {
        assertFalse(AiSettingsPatchParser.containsPatch("just text"))
        assertTrue(AiSettingsPatchParser.parse("just text").isFailure)
        assertTrue(
            AiSettingsPatchParser.parse(
                """$PROBEL_PATCH_MARKER {"allowInsecure": true, "unknown": 1}"""
            ).isFailure
        )
    }
}
