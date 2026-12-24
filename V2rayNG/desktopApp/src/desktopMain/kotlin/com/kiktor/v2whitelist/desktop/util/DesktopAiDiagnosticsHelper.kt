package com.kiktor.v2whitelist.desktop.util

import com.kiktor.v2whitelist.core.domain.esap.EsapMode
import com.kiktor.v2whitelist.core.domain.esap.EsapNetworkContext
import com.kiktor.v2whitelist.core.domain.esap.EsapScorer
import com.kiktor.v2whitelist.core.model.AppScenario
import com.kiktor.v2whitelist.core.model.PersonalServersConfig
import com.kiktor.v2whitelist.core.model.diagnostics.AiDiagnosticsFormatter
import com.kiktor.v2whitelist.core.model.diagnostics.AiDiagnosticsSanitizer
import com.kiktor.v2whitelist.core.model.diagnostics.AiDiagnosticsSnapshot
import com.kiktor.v2whitelist.core.model.diagnostics.AiEsapSubSummary
import com.kiktor.v2whitelist.core.model.diagnostics.AiSettingsPatch
import com.kiktor.v2whitelist.core.model.diagnostics.AiStrategyDiagInfo
import com.kiktor.v2whitelist.core.model.diagnostics.AiStrategyMetricInfo
import com.kiktor.v2whitelist.core.model.diagnostics.AiSubDiagInfo
import com.kiktor.v2whitelist.core.model.logger.GeekModeLogger
import com.kiktor.v2whitelist.core.model.logger.NetworkAuditStatus
import com.kiktor.v2whitelist.core.model.logger.ServiceNetworkAuditLog
import com.kiktor.v2whitelist.core.model.network.NetworkActivityPreset
import com.kiktor.v2whitelist.core.model.network.ServiceRoutePolicy
import com.kiktor.v2whitelist.desktop.data.DesktopStorageManager
import com.kiktor.v2whitelist.desktop.engine.DesktopBinaryResolver
import com.kiktor.v2whitelist.desktop.engine.DesktopTunManager
import com.kiktor.v2whitelist.desktop.state.DesktopAppState
import com.kiktor.v2whitelist.core.domain.selector.LocationFilterMode
import java.awt.Desktop
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import java.io.File
import java.net.URI
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.roundToInt

/**
 * Одна строка отличия для Diff-диалога подтверждения AI-патча настроек.
 */
data class AiPatchDiffItem(
    val label: String,
    val oldValue: String,
    val newValue: String
)

/**
 * Помощник сборки AI-диагностики, взаимодействия с буфером/браузером и применения
 * безопасных патчей настроек PROBEL-PATCH-V1 для Desktop-версии.
 */
object DesktopAiDiagnosticsHelper {
    private const val CLEANUP_MAX_AGE_MS = 24L * 3600_000L // 24 часа

    fun currentEsapContext(state: DesktopAppState): EsapNetworkContext {
        return if (state.scenario.value == AppScenario.WHITELIST) {
            EsapNetworkContext.WHITELIST
        } else {
            EsapNetworkContext.fromInternetStatus(state.networkStatus.value)
        }
    }

    fun buildSnapshot(state: DesktopAppState): AiDiagnosticsSnapshot {
        val now = System.currentTimeMillis()
        val isoFmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US)
        val subTimeFmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)

        val xray = DesktopBinaryResolver.findBinary(DesktopBinaryResolver.xrayBinaryNames)
        val v2w = DesktopBinaryResolver.findBinary(DesktopBinaryResolver.v2wBinaryNames)
        val tun2socks = DesktopBinaryResolver.findBinary(DesktopBinaryResolver.tun2socksBinaryNames)
        val serviceBin = DesktopBinaryResolver.findBinary(DesktopBinaryResolver.serviceBinaryNames)
        val binsSummary = "xray=${if (xray != null) "OK" else "NOT_FOUND"}, " +
            "v2w-core=${if (v2w != null) "OK" else "NOT_FOUND"}, " +
            "tun2socks=${if (tun2socks != null) "OK" else "NOT_FOUND"}, " +
            "v2w-service=${if (serviceBin != null) "OK" else "NOT_FOUND"}"

        val runtimeState = linkedMapOf(
            "coreState" to state.coreState.value.name,
            "routingMode" to state.routingMode.value,
            "tunActive" to DesktopTunManager.isTunActive.toString(),
            "systemProxyActive" to state.isSystemProxyActive.value.toString(),
            "ports" to "socks=${state.socksPort.value}, http=${state.httpPort.value}",
            "scenario" to state.scenario.value.name,
            "checkInternetStatus" to state.networkStatus.value.toString(),
            "locationFilter" to "${state.locationFilterMode.value} [${state.locationFilterSet.value.joinToString(",")}]",
            "exitIp" to (state.exitIp.value ?: "(not fetched)"),
            "smartConnectStatus" to (state.smartConnectStatus.value ?: "(idle)"),
            "binaries" to binsSummary
        )

        val allServers = state.servers.value
        val personalCount = allServers.count { PersonalServersConfig.isPersonalServer(it.second.subscriptionId) }
        val regularCount = allServers.size - personalCount
        val selectedGuid = state.selectedGuid.value
        val selectedServer = allServers.firstOrNull { it.first == selectedGuid }?.second
        val selectedPing = selectedGuid?.let { state.pingMap.value[it] }
        val selectedInfo = selectedServer?.let { srv ->
            val isPersonal = PersonalServersConfig.isPersonalServer(srv.subscriptionId)
            val safeName = AiDiagnosticsSanitizer.redactPersonalName(srv.remarks, isPersonal)
            "remarks='$safeName', type=${srv.configType}, port=${srv.serverPort}, personal=$isPersonal, ping=${selectedPing ?: "unknown"}"
        }

        val subscriptions = state.subscriptions.value.map { sub ->
            val isPersonal = PersonalServersConfig.isPersonalServer(sub.id)
            val serverCount = allServers.count { it.second.subscriptionId == sub.id || it.second.subscriptionId == sub.name }
            val updatedStr = if (sub.lastUpdated > 0L) subTimeFmt.format(Date(sub.lastUpdated)) else "never"
            val ageMin = if (sub.lastUpdated > 0L) ((now - sub.lastUpdated) / 60_000L).coerceAtLeast(0L) else null
            AiSubDiagInfo(
                id = sub.id,
                name = sub.name,
                enabled = sub.enabled,
                personal = isPersonal,
                serverCount = serverCount,
                lastUpdatedStr = updatedStr,
                ageMinutes = ageMin,
                failed = sub.lastUpdateFailed
            )
        }

        val mtSnap = state.multiTunnelSnapshot.value
        val settings = linkedMapOf(
            "smartFailover" to state.smartFailover.value.toString(),
            "autoFailover" to state.autoFailover.value.toString(),
            "multiTunnelEnabled" to state.multiTunnelEnabled.value.toString(),
            "multiTunnelActive" to mtSnap.isActive.toString(),
            "v2wCoreEnabled" to state.useV2WCore.value.toString(),
            "v2wCoreFallback" to state.useFallbackScanner.value.toString(),
            "batchSize" to state.smartConnectBatchSize.value.toString(),
            "sockets" to state.v2wCoreSockets.value.toString(),
            "subAutoUpdate" to state.subscriptionAutoUpdate.value.toString(),
            "subUpdateIntervalMin" to state.subscriptionUpdateIntervalMinutes.value.toString(),
            "subUpdateOnStartup" to state.subscriptionUpdateOnStartup.value.toString(),
            "subUpdateOnlyViaProxy" to state.subscriptionUpdateOnlyViaProxy.value.toString(),
            "yandexBsUpdate" to state.yandexTranslateUpdateEnabled.value.toString(),
            "allowInsecure" to state.allowInsecure.value.toString(),
            "fragmentEnabled" to state.fragmentEnabled.value.toString(),
            "domainSplit" to state.domainSplitTunnelingEnabled.value.toString(),
            "domainWhitelist" to state.domainWhitelistMode.value.toString(),
            "globalSniSet" to state.globalSni.value.isNotBlank().toString(),
            "cloudflareIpSet" to state.cloudflareIp.value.isNotBlank().toString()
        )

        val auditEntries = ServiceNetworkAuditLog.snapshot()
            .filter { it.status == NetworkAuditStatus.BLOCKED_BY_POLICY || it.status == NetworkAuditStatus.ERROR }
            .take(AiDiagnosticsFormatter.MAX_AUDIT_ENTRIES)
            .map { entry ->
                val time = ServiceNetworkAuditLog.formatTime(entry.timestampMs)
                val suffix = if (entry.detail.isNotBlank()) " | ${entry.detail}" else ""
                "[$time] [${entry.module.label}] ${entry.route.label} ${entry.status.label} ${entry.host}$suffix"
            }

        val esapCtx = currentEsapContext(state)
        val bucket = state.esapState.value.bucketFor(esapCtx)
        val scoredSubs = bucket.subscriptions.values
            .filter { it.totalSamplesSeen > 0 }
            .map { stats ->
                val bd = EsapScorer.score(stats, EsapMode.STANDARD)
                val alivePct = ((bd.aliveRate ?: 0.0) * 100.0).roundToInt().coerceIn(0, 100)
                AiEsapSubSummary(
                    name = stats.displayName,
                    score = bd.totalScore,
                    aliveRatePercent = alivePct,
                    samples = stats.totalSamplesSeen
                )
            }
            .sortedByDescending { it.score }

        val topSubs = scoredSubs.take(5)
        val worstSubs = if (scoredSubs.size > 5) {
            scoredSubs.takeLast(5).reversed()
        } else {
            emptyList()
        }

        val stratPrefs = bucket.strategyPreferences
        val stratSnap = bucket.strategySnapshot
        val strategyInfo = if (stratSnap != null) {
            AiStrategyDiagInfo(
                networkContext = esapCtx.name,
                bestStrategy = stratSnap.bestStrategy,
                preferredStrategy = stratPrefs.preferredStrategy,
                dialStartsPerSec = stratPrefs.dialStartsPerSec,
                dialBurst = stratPrefs.dialBurst,
                hedgeDelayMs = stratPrefs.hedgeDelayMs,
                totalSuccess = stratSnap.totalSuccess,
                metrics = stratSnap.strategies.map { m ->
                    AiStrategyMetricInfo(
                        name = m.name,
                        score = m.score,
                        successRatePercent = (m.successRate * 100.0).roundToInt().coerceIn(0, 100),
                        avgLatencyMs = m.avgLatencyMs.roundToInt(),
                        attempts = m.weightedAttempts.roundToInt()
                    )
                }
            )
        } else {
            null
        }

        val osInfo = "${System.getProperty("os.name")} ${System.getProperty("os.version")} " +
            "(${System.getProperty("os.arch")}), Java ${System.getProperty("java.version")}"

        return AiDiagnosticsSnapshot(
            platform = "Desktop",
            generatedAt = isoFmt.format(Date(now)),
            timeZone = TimeZone.getDefault().id,
            appVersion = DesktopAppState.APP_VERSION,
            osInfo = osInfo,
            portableMode = DesktopStorageManager.isPortableMode,
            runtimeState = runtimeState,
            totalServers = allServers.size,
            regularServers = regularCount,
            personalServers = personalCount,
            vipCacheSize = state.vipGuids.value.size,
            selectedServerInfo = selectedInfo,
            subscriptions = subscriptions,
            settings = settings,
            networkPolicy = state.networkPolicy.value,
            networkAuditEntries = auditEntries,
            esapContext = esapCtx.name,
            esapTopSubs = topSubs,
            esapWorstSubs = worstSubs,
            strategyInfo = strategyInfo,
            recentLogs = GeekModeLogger.snapshot().takeLast(AiDiagnosticsFormatter.MAX_RECENT_LOGS)
        )
    }

    fun buildReportText(state: DesktopAppState): String {
        return AiDiagnosticsFormatter.format(buildSnapshot(state))
    }

    fun defaultAiFileName(): String {
        val ts = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        return "probel-ai-diag-$ts.txt"
    }

    fun saveReportToLogsDir(reportText: String): Result<File> = runCatching {
        val logsDir = File(DesktopStorageManager.baseDir, "logs")
        if (!logsDir.exists()) logsDir.mkdirs()
        DesktopStorageManager.applyPrivateDirPermissions(logsDir)

        val cutoff = System.currentTimeMillis() - CLEANUP_MAX_AGE_MS
        logsDir.listFiles()
            ?.filter { it.isFile && it.name.startsWith("probel-ai-diag-") && it.name.endsWith(".txt") && it.lastModified() < cutoff }
            ?.forEach { runCatching { it.delete() } }

        val target = File(logsDir, defaultAiFileName())
        target.writeText(reportText, Charsets.UTF_8)
        DesktopStorageManager.applyPrivateFilePermissions(target)
        target
    }

    fun copyToClipboard(text: String): Boolean {
        return runCatching {
            val clipboard = Toolkit.getDefaultToolkit().systemClipboard
            clipboard.setContents(StringSelection(text), null)
            true
        }.getOrDefault(false)
    }

    fun readClipboardText(): String? {
        return runCatching {
            val clipboard = Toolkit.getDefaultToolkit().systemClipboard
            if (clipboard.isDataFlavorAvailable(DataFlavor.stringFlavor)) {
                clipboard.getData(DataFlavor.stringFlavor) as? String
            } else {
                null
            }
        }.getOrNull()
    }

    fun openUrlInBrowser(url: String): Boolean {
        val opened = runCatching {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                Desktop.getDesktop().browse(URI(url))
                true
            } else {
                false
            }
        }.getOrDefault(false)
        if (opened) return true

        if (DesktopBinaryResolver.isLinux) {
            return runCatching {
                ProcessBuilder("xdg-open", url).start()
                true
            }.getOrDefault(false)
        }
        return false
    }

    fun openContainingFolder(file: File) {
        val dir = file.parentFile ?: return
        val opened = runCatching {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.OPEN)) {
                Desktop.getDesktop().open(dir)
                true
            } else {
                false
            }
        }.getOrDefault(false)
        if (!opened && DesktopBinaryResolver.isLinux) {
            runCatching { ProcessBuilder("xdg-open", dir.absolutePath).start() }
        }
    }

    fun computeDiff(state: DesktopAppState, patch: AiSettingsPatch): List<AiPatchDiffItem> {
        val items = mutableListOf<AiPatchDiffItem>()
        val nc = state.networkPolicy.value
        val ctx = currentEsapContext(state)
        val (stratPrefs, stratSnap) = state.esapManager.getStrategyBucket(ctx)

        fun addBool(label: String, oldVal: Boolean, newVal: Boolean?) {
            if (newVal != null && newVal != oldVal) {
                items.add(AiPatchDiffItem(label, boolText(oldVal), boolText(newVal)))
            }
        }

        patch.scenario?.let { raw ->
            val target = runCatching { AppScenario.valueOf(raw) }.getOrNull()
            if (target != null && target != state.scenario.value) {
                items.add(AiPatchDiffItem("scenario", state.scenario.value.name, target.name))
            }
        }
        addBool("smartFailover", state.smartFailover.value, patch.smartFailover)
        addBool("autoFailover", state.autoFailover.value, patch.autoFailover)
        addBool("v2wCoreEnabled", state.useV2WCore.value, patch.v2wCoreEnabled)
        addBool("v2wCoreFallback", state.useFallbackScanner.value, patch.v2wCoreFallback)
        addBool("fragmentEnabled", state.fragmentEnabled.value, patch.fragmentEnabled)
        addBool("subAutoUpdate", state.subscriptionAutoUpdate.value, patch.subAutoUpdate)
        addBool("subUpdateOnlyViaVpn", state.subscriptionUpdateOnlyViaProxy.value, patch.subUpdateOnlyViaVpn)
        addBool("yandexBsUpdate", state.yandexTranslateUpdateEnabled.value, patch.yandexBsUpdate)

        if (patch.resetLocationFilter == true) {
            val currentFilter = "${state.locationFilterMode.value} [${state.locationFilterSet.value.joinToString(",")}]"
            if (state.locationFilterMode.value != LocationFilterMode.EXCLUDE || state.locationFilterSet.value.isNotEmpty()) {
                items.add(AiPatchDiffItem("locationFilter", currentFilter, "reset (default)"))
            }
        }

        patch.networkControlPreset?.let { raw ->
            val target = runCatching { NetworkActivityPreset.valueOf(raw) }.getOrNull()
            if (target != null && target != nc.preset) {
                items.add(AiPatchDiffItem("networkControlPreset", nc.preset.name, target.name))
            }
        }
        patch.ncSubRoutePolicy?.let { raw ->
            val target = runCatching { ServiceRoutePolicy.valueOf(raw) }.getOrNull()
            if (target != null && target != nc.subRoutePolicy) {
                items.add(AiPatchDiffItem("ncSubRoutePolicy", nc.subRoutePolicy.name, target.name))
            }
        }
        addBool("ncSubAutoUpdateEnabled", nc.subAutoUpdateEnabled, patch.ncSubAutoUpdateEnabled)
        addBool("ncWhitelistDnsFallbackEnabled", nc.whitelistDnsFallbackEnabled, patch.ncWhitelistDnsFallbackEnabled)
        addBool("ncHeartbeatEnabled", nc.heartbeatEnabled, patch.ncHeartbeatEnabled)
        addBool("ncStartupNetworkCheckEnabled", nc.startupNetworkCheckEnabled, patch.ncStartupNetworkCheckEnabled)

        patch.v2wPreferredStrategy?.let { target ->
            val oldNorm = stratPrefs.preferredStrategy.trim().lowercase()
            if (target != oldNorm) {
                items.add(
                    AiPatchDiffItem(
                        "v2wPreferredStrategy (${ctx.name})",
                        oldNorm.ifBlank { "auto" },
                        target.ifBlank { "auto" }
                    )
                )
            }
        }
        patch.v2wDialStartsPerSec?.let { target ->
            if (target != stratPrefs.dialStartsPerSec) {
                items.add(AiPatchDiffItem("v2wDialStartsPerSec (${ctx.name})", stratPrefs.dialStartsPerSec.toString(), target.toString()))
            }
        }
        patch.v2wHedgeDelayMs?.let { target ->
            if (target != stratPrefs.hedgeDelayMs) {
                items.add(AiPatchDiffItem("v2wHedgeDelayMs (${ctx.name})", stratPrefs.hedgeDelayMs.toString(), target.toString()))
            }
        }
        if (patch.resetStrategyStats == true && stratSnap != null) {
            items.add(AiPatchDiffItem("resetStrategyStats (${ctx.name})", "best=${stratSnap.bestStrategy}", "reset"))
        }

        return items
    }

    fun applyPatch(state: DesktopAppState, patch: AiSettingsPatch): Int {
        val diff = computeDiff(state, patch)
        if (diff.isEmpty()) return 0

        val needsSaveSettings =
            patch.smartFailover != null ||
                patch.autoFailover != null ||
                patch.v2wCoreEnabled != null ||
                patch.v2wCoreFallback != null ||
                patch.fragmentEnabled != null ||
                patch.yandexBsUpdate != null ||
                patch.subAutoUpdate != null ||
                patch.subUpdateOnlyViaVpn != null

        // Сначала saveSettings, чтобы он не перезаписал более специфичные настройки NetworkActivityPolicy ниже
        if (needsSaveSettings) {
            state.saveSettings(
                subUrl = state.subscriptionUrl.value,
                xrayPath = state.xrayBinaryPath.value,
                v2wPath = state.v2wScanPath.value,
                httpP = state.httpPort.value,
                socksP = state.socksPort.value,
                subAutoUpdate = patch.subAutoUpdate ?: state.subscriptionAutoUpdate.value,
                subOnlyViaProxy = patch.subUpdateOnlyViaVpn ?: state.subscriptionUpdateOnlyViaProxy.value,
                v2wCore = patch.v2wCoreEnabled ?: state.useV2WCore.value,
                fallbackScanner = patch.v2wCoreFallback ?: state.useFallbackScanner.value,
                autoFailoverEnabled = patch.autoFailover ?: state.autoFailover.value,
                smartFailoverEnabled = patch.smartFailover ?: state.smartFailover.value,
                fragmentVal = patch.fragmentEnabled ?: state.fragmentEnabled.value,
                yandexUpdateVal = patch.yandexBsUpdate ?: state.yandexTranslateUpdateEnabled.value
            )
        }

        patch.networkControlPreset?.let { raw ->
            runCatching { NetworkActivityPreset.valueOf(raw) }.getOrNull()?.let { preset ->
                state.applyNetworkPreset(preset)
            }
        }

        val hasNcEdits =
            patch.ncSubRoutePolicy != null ||
                patch.ncSubAutoUpdateEnabled != null ||
                patch.ncWhitelistDnsFallbackEnabled != null ||
                patch.ncHeartbeatEnabled != null ||
                patch.ncStartupNetworkCheckEnabled != null

        if (hasNcEdits) {
            state.updateNetworkPolicy { current ->
                var next = current
                patch.ncSubRoutePolicy?.let { raw ->
                    runCatching { ServiceRoutePolicy.valueOf(raw) }.getOrNull()?.let { rp ->
                        next = next.copy(subRoutePolicy = rp)
                    }
                }
                patch.ncSubAutoUpdateEnabled?.let { v -> next = next.copy(subAutoUpdateEnabled = v) }
                patch.ncWhitelistDnsFallbackEnabled?.let { v -> next = next.copy(whitelistDnsFallbackEnabled = v) }
                patch.ncHeartbeatEnabled?.let { v -> next = next.copy(heartbeatEnabled = v) }
                patch.ncStartupNetworkCheckEnabled?.let { v -> next = next.copy(startupNetworkCheckEnabled = v) }
                next
            }
        }

        patch.scenario?.let { raw ->
            runCatching { AppScenario.valueOf(raw) }.getOrNull()?.let { sc ->
                state.setScenario(sc)
            }
        }

        if (patch.resetLocationFilter == true) {
            state.resetLocationFilterToDefault()
        }

        val ctx = currentEsapContext(state)
        val hasStratPrefEdits =
            patch.v2wPreferredStrategy != null ||
                patch.v2wDialStartsPerSec != null ||
                patch.v2wHedgeDelayMs != null

        if (hasStratPrefEdits) {
            val currentPrefs = state.esapManager.getStrategyBucket(ctx).first
            state.updateEsapStrategyPreferences(
                context = ctx,
                prefs = currentPrefs.copy(
                    preferredStrategy = patch.v2wPreferredStrategy ?: currentPrefs.preferredStrategy,
                    dialStartsPerSec = patch.v2wDialStartsPerSec ?: currentPrefs.dialStartsPerSec,
                    hedgeDelayMs = patch.v2wHedgeDelayMs ?: currentPrefs.hedgeDelayMs
                )
            )
        }

        if (patch.resetStrategyStats == true) {
            state.resetEsapStrategySnapshot(ctx)
        }

        val summary = diff.joinToString("; ") { "${it.label}: ${it.oldValue} -> ${it.newValue}" }
        GeekModeLogger.log("AI-Patch", "Applied ${diff.size} setting(s): $summary")
        return diff.size
    }

    private fun boolText(value: Boolean): String = if (value) "ON" else "OFF"
}
