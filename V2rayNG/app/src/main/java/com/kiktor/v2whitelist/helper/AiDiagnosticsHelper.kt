package com.kiktor.v2whitelist.helper

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.os.Build
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.kiktor.v2whitelist.AppConfig
import com.kiktor.v2whitelist.BuildConfig
import com.kiktor.v2whitelist.R
import com.kiktor.v2whitelist.core.domain.esap.EsapMode
import com.kiktor.v2whitelist.core.domain.esap.EsapNetworkContext
import com.kiktor.v2whitelist.core.domain.esap.EsapScorer
import com.kiktor.v2whitelist.core.model.AppScenario
import com.kiktor.v2whitelist.core.model.PersonalServersConfig
import com.kiktor.v2whitelist.core.model.diagnostics.AiDiagnosticsFormatter
import com.kiktor.v2whitelist.core.model.diagnostics.AiDiagnosticsSanitizer
import com.kiktor.v2whitelist.core.model.diagnostics.AiDiagnosticsSnapshot
import com.kiktor.v2whitelist.core.model.diagnostics.AiEsapSubSummary
import com.kiktor.v2whitelist.core.model.diagnostics.AiProvider
import com.kiktor.v2whitelist.core.model.diagnostics.AiSettingsPatch
import com.kiktor.v2whitelist.core.model.diagnostics.AiSettingsPatchParser
import com.kiktor.v2whitelist.core.model.diagnostics.AiStrategyDiagInfo
import com.kiktor.v2whitelist.core.model.diagnostics.AiStrategyMetricInfo
import com.kiktor.v2whitelist.core.model.diagnostics.AiSubDiagInfo
import com.kiktor.v2whitelist.core.model.logger.GeekModeLogger
import com.kiktor.v2whitelist.core.model.logger.NetworkAuditStatus
import com.kiktor.v2whitelist.core.model.logger.ServiceNetworkAuditLog
import com.kiktor.v2whitelist.core.model.network.NetworkActivityPreset
import com.kiktor.v2whitelist.core.model.network.ServiceRoutePolicy
import com.kiktor.v2whitelist.handler.AndroidEsapManager
import com.kiktor.v2whitelist.handler.AndroidMultiTunnelManager
import com.kiktor.v2whitelist.handler.MmkvManager
import com.kiktor.v2whitelist.handler.NetworkControlManager
import com.kiktor.v2whitelist.handler.NetworkManager
import com.kiktor.v2whitelist.handler.SettingsManager
import com.kiktor.v2whitelist.handler.SubscriptionHelper
import com.kiktor.v2whitelist.handler.V2RayServiceManager
import com.kiktor.v2whitelist.util.Utils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.roundToInt

/**
 * Одна строка отличия для Diff-диалога подтверждения AI-патча настроек на Android.
 */
data class AndroidAiPatchDiffItem(
    val label: String,
    val oldValue: String,
    val newValue: String
)

/**
 * Сборщик AI-диагностики, выбор установленных ИИ-клиентов/браузера и безопасное
 * применение патчей настроек PROBEL-PATCH-V1 для Android-приложения.
 */
object AiDiagnosticsHelper {
    private const val CLEANUP_MAX_AGE_MS = 3600_000L // 1 час

    fun currentEsapContext(internetStatus: Int): EsapNetworkContext {
        return if (SubscriptionHelper.getCurrentScenario() == AppScenario.WHITELIST) {
            EsapNetworkContext.WHITELIST
        } else {
            EsapNetworkContext.fromInternetStatus(internetStatus)
        }
    }

    suspend fun buildSnapshot(context: Context): AiDiagnosticsSnapshot = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val isoFmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US)
        val subTimeFmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)

        val internetStatus = NetworkManager.checkInternetStatus()
        val scenario = SubscriptionHelper.getCurrentScenario()
        val locMode = MmkvManager.decodeSettingsString(AppConfig.PREF_LOCATION_FILTER_MODE, "exclude") ?: "exclude"
        val locSet = MmkvManager.decodeSettingsStringSet(AppConfig.PREF_LOCATION_FILTER_SET).orEmpty()

        val runtimeState = linkedMapOf(
            "vpnRunning" to V2RayServiceManager.isRunning().toString(),
            "isVpnActive" to NetworkManager.isVpnActive(context).toString(),
            "hasTunInterface" to NetworkManager.hasTunInterface().toString(),
            "isSystemVpnTransport" to NetworkManager.isSystemVpnTransport(context).toString(),
            "checkInternetStatus" to internetStatus.toString(),
            "ports" to "socks=${SettingsManager.getSocksPort()}, http=${SettingsManager.getHttpPort()}",
            "scenario" to scenario.name,
            "locationFilter" to "$locMode [${locSet.joinToString(",")}]"
        )

        val allGuids = MmkvManager.decodeServerList()
        var personalCount = 0
        val countBySub = mutableMapOf<String, Int>()
        for (guid in allGuids) {
            val p = MmkvManager.decodeServerConfig(guid) ?: continue
            if (PersonalServersConfig.isPersonalServer(p.subscriptionId)) {
                personalCount++
            }
            if (p.subscriptionId.isNotBlank()) {
                countBySub[p.subscriptionId] = (countBySub[p.subscriptionId] ?: 0) + 1
            }
        }
        val regularCount = allGuids.size - personalCount
        val selectedGuid = MmkvManager.getSelectServer()
        val selectedConfig = selectedGuid?.let { MmkvManager.decodeServerConfig(it) }
        val selectedPing = selectedGuid?.let { MmkvManager.decodeServerAffiliationInfo(it)?.testDelayMillis }
        val selectedInfo = selectedConfig?.let { srv ->
            val isPersonal = PersonalServersConfig.isPersonalServer(srv.subscriptionId)
            val safeName = AiDiagnosticsSanitizer.redactPersonalName(srv.remarks, isPersonal)
            "remarks='$safeName', type=${srv.configType}, port=${srv.serverPort}, personal=$isPersonal, ping=${selectedPing ?: "unknown"}"
        }

        val subscriptions = MmkvManager.decodeSubscriptions().map { sub ->
            val isPersonal = PersonalServersConfig.isPersonalServer(sub.guid)
            val lastUpdated = sub.subscription.lastUpdated
            val updatedStr = if (lastUpdated > 0L) subTimeFmt.format(Date(lastUpdated)) else "never"
            val ageMin = if (lastUpdated > 0L) ((now - lastUpdated) / 60_000L).coerceAtLeast(0L) else null
            AiSubDiagInfo(
                id = sub.guid,
                name = sub.subscription.remarks,
                enabled = sub.subscription.enabled,
                personal = isPersonal,
                serverCount = countBySub[sub.guid] ?: 0,
                lastUpdatedStr = updatedStr,
                ageMinutes = ageMin,
                failed = sub.subscription.lastUpdateFailed
            )
        }

        val exitNodeOn = MmkvManager.decodeSettingsBool(AppConfig.PREF_CUSTOM_ENDPOINT_ENABLED, false) &&
            !MmkvManager.decodeSettingsString(AppConfig.PREF_CUSTOM_ENDPOINT_URL).isNullOrBlank()
        val settings = linkedMapOf(
            "mode" to (MmkvManager.decodeSettingsString(AppConfig.PREF_MODE, AppConfig.VPN) ?: AppConfig.VPN),
            "smartFailover" to MmkvManager.decodeSettingsBool(AppConfig.PREF_SMART_FAILOVER_ENABLED, true).toString(),
            "autoFailover" to MmkvManager.decodeSettingsBool(AppConfig.PREF_AUTO_FAILOVER, false).toString(),
            "exitNode" to exitNodeOn.toString(),
            "multiTunnelEnabled" to MmkvManager.decodeSettingsBool(AppConfig.PREF_MULTI_TUNNEL_ENABLED, false).toString(),
            "multiTunnelActive" to AndroidMultiTunnelManager.isActiveCrossProcess().toString(),
            "v2wCoreEnabled" to MmkvManager.decodeSettingsBool(AppConfig.PREF_V2W_CORE_ENABLED, true).toString(),
            "v2wCoreFallback" to MmkvManager.decodeSettingsBool(AppConfig.PREF_V2W_CORE_FALLBACK, true).toString(),
            "chunkSize" to (MmkvManager.decodeSettingsString(AppConfig.PREF_CHUNK_SIZE, "20") ?: "20"),
            "subAutoUpdate" to MmkvManager.decodeSettingsBool(AppConfig.SUBSCRIPTION_AUTO_UPDATE, true).toString(),
            "subIntervalMin" to (MmkvManager.decodeSettingsString(AppConfig.SUBSCRIPTION_AUTO_UPDATE_INTERVAL, AppConfig.SUBSCRIPTION_DEFAULT_UPDATE_INTERVAL) ?: AppConfig.SUBSCRIPTION_DEFAULT_UPDATE_INTERVAL),
            "subUpdateOnlyViaVpn" to MmkvManager.decodeSettingsBool(AppConfig.PREF_UPDATE_SUB_ONLY_VIA_VPN, false).toString(),
            "yandexBsUpdate" to MmkvManager.decodeSettingsBool(AppConfig.PREF_UPDATE_VIA_YANDEX_ON_BS, false).toString(),
            "fragmentEnabled" to MmkvManager.decodeSettingsBool(AppConfig.PREF_FRAGMENT_ENABLED, false).toString(),
            "perAppProxy" to MmkvManager.decodeSettingsBool(AppConfig.PREF_PER_APP_PROXY, false).toString(),
            "preferIpv6" to MmkvManager.decodeSettingsBool(AppConfig.PREF_PREFER_IPV6, false).toString(),
            "allowInsecure" to MmkvManager.decodeSettingsBool(AppConfig.PREF_ALLOW_INSECURE, false).toString(),
            "globalSniSet" to (!MmkvManager.decodeSettingsString(AppConfig.PREF_GLOBAL_SNI, "").isNullOrBlank()).toString(),
            "cloudflareIpSet" to (!MmkvManager.decodeSettingsString(AppConfig.PREF_CLOUDFLARE_IP, "").isNullOrBlank()).toString()
        )

        val auditEntries = ServiceNetworkAuditLog.snapshot()
            .filter { it.status == NetworkAuditStatus.BLOCKED_BY_POLICY || it.status == NetworkAuditStatus.ERROR }
            .take(AiDiagnosticsFormatter.MAX_AUDIT_ENTRIES)
            .map { entry ->
                val time = ServiceNetworkAuditLog.formatTime(entry.timestampMs)
                val suffix = if (entry.detail.isNotBlank()) " | ${entry.detail}" else ""
                "[$time] [${entry.module.label}] ${entry.route.label} ${entry.status.label} ${entry.host}$suffix"
            }

        val esapCtx = currentEsapContext(internetStatus)
        val (stratPrefs, stratSnap) = AndroidEsapManager.getStrategySettings(context, esapCtx)
        val bucket = AndroidEsapManager.state.value.bucketFor(esapCtx)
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
        val worstSubs = if (scoredSubs.size > 5) scoredSubs.takeLast(5).reversed() else emptyList()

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

        val osInfo = "${Build.MANUFACTURER} ${Build.MODEL} " +
            "(Android ${Build.VERSION.RELEASE}, SDK ${Build.VERSION.SDK_INT}, ABIs=${Build.SUPPORTED_ABIS.joinToString(",")})"

        AiDiagnosticsSnapshot(
            platform = "Android",
            generatedAt = isoFmt.format(Date(now)),
            timeZone = TimeZone.getDefault().id,
            appVersion = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}, ${BuildConfig.FLAVOR}/${BuildConfig.BUILD_TYPE})",
            osInfo = osInfo,
            runtimeState = runtimeState,
            totalServers = allGuids.size,
            regularServers = regularCount,
            personalServers = personalCount,
            vipCacheSize = MmkvManager.getVipCache().size,
            selectedServerInfo = selectedInfo,
            subscriptions = subscriptions,
            settings = settings,
            networkPolicy = NetworkControlManager.getPolicy(),
            networkAuditEntries = auditEntries,
            esapContext = esapCtx.name,
            esapTopSubs = topSubs,
            esapWorstSubs = worstSubs,
            strategyInfo = strategyInfo,
            recentLogs = GeekModeLogger.snapshot().takeLast(AiDiagnosticsFormatter.MAX_RECENT_LOGS)
        )
    }

    suspend fun exportAiDiagnosticsTxt(context: Context): Result<Pair<File, String>> = withContext(Dispatchers.IO) {
        runCatching {
            val reportText = AiDiagnosticsFormatter.format(buildSnapshot(context))
            val logsDir = File(context.cacheDir, "logs")
            if (!logsDir.exists()) logsDir.mkdirs()

            val cutoff = System.currentTimeMillis() - CLEANUP_MAX_AGE_MS
            logsDir.listFiles()
                ?.filter { it.isFile && it.name.startsWith("probel-ai-diag-") && it.name.endsWith(".txt") && it.lastModified() < cutoff }
                ?.forEach { runCatching { it.delete() } }

            val ts = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
            val txtFile = File(logsDir, "probel-ai-diag-$ts.txt")
            txtFile.writeText(reportText, Charsets.UTF_8)
            txtFile to reportText
        }
    }

    fun findInstalledAiProviders(context: Context): List<Pair<AiProvider, String>> {
        val pm = context.packageManager
        val result = mutableListOf<Pair<AiProvider, String>>()
        for (provider in AiProvider.entries) {
            val installedPkg = provider.androidPackages.firstOrNull { pkg ->
                runCatching { pm.getLaunchIntentForPackage(pkg) != null }.getOrDefault(false)
            }
            if (installedPkg != null) {
                result.add(provider to installedPkg)
            }
        }
        return result
    }

    fun shareTxtToPackage(context: Context, txtFile: File, packageName: String?, chooserTitle: String) {
        val uri = FileProvider.getUriForFile(
            context,
            BuildConfig.APPLICATION_ID + ".cache",
            txtFile
        )
        val baseIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        if (packageName != null) {
            val targeted = Intent(baseIntent).apply { setPackage(packageName) }
            try {
                context.startActivity(targeted)
                return
            } catch (_: ActivityNotFoundException) {
                // Фоллбек на системный chooser, если приложение не принимает ACTION_SEND напрямую
            }
        }
        context.startActivity(Intent.createChooser(baseIntent, chooserTitle))
    }

    fun computeDiff(context: Context, patch: AiSettingsPatch): List<AndroidAiPatchDiffItem> {
        val items = mutableListOf<AndroidAiPatchDiffItem>()
        val nc = NetworkControlManager.getPolicy()
        val scenario = SubscriptionHelper.getCurrentScenario()
        val ctx = currentEsapContext(NetworkManager.checkInternetStatus())
        val (stratPrefs, stratSnap) = AndroidEsapManager.getStrategySettings(context, ctx)

        fun addBool(label: String, oldVal: Boolean, newVal: Boolean?) {
            if (newVal != null && newVal != oldVal) {
                items.add(AndroidAiPatchDiffItem(label, boolText(oldVal), boolText(newVal)))
            }
        }

        patch.scenario?.let { raw ->
            val target = runCatching { AppScenario.valueOf(raw) }.getOrNull()
            if (target != null && target != scenario) {
                items.add(AndroidAiPatchDiffItem("scenario", scenario.name, target.name))
            }
        }
        addBool("smartFailover", MmkvManager.decodeSettingsBool(AppConfig.PREF_SMART_FAILOVER_ENABLED, true), patch.smartFailover)
        addBool("autoFailover", MmkvManager.decodeSettingsBool(AppConfig.PREF_AUTO_FAILOVER, false), patch.autoFailover)
        addBool("v2wCoreEnabled", MmkvManager.decodeSettingsBool(AppConfig.PREF_V2W_CORE_ENABLED, true), patch.v2wCoreEnabled)
        addBool("v2wCoreFallback", MmkvManager.decodeSettingsBool(AppConfig.PREF_V2W_CORE_FALLBACK, true), patch.v2wCoreFallback)
        addBool("fragmentEnabled", MmkvManager.decodeSettingsBool(AppConfig.PREF_FRAGMENT_ENABLED, false), patch.fragmentEnabled)
        addBool("subAutoUpdate", MmkvManager.decodeSettingsBool(AppConfig.SUBSCRIPTION_AUTO_UPDATE, true), patch.subAutoUpdate)
        addBool("subUpdateOnlyViaVpn", MmkvManager.decodeSettingsBool(AppConfig.PREF_UPDATE_SUB_ONLY_VIA_VPN, false), patch.subUpdateOnlyViaVpn)
        addBool("yandexBsUpdate", MmkvManager.decodeSettingsBool(AppConfig.PREF_UPDATE_VIA_YANDEX_ON_BS, false), patch.yandexBsUpdate)

        if (patch.resetLocationFilter == true) {
            val mode = MmkvManager.decodeSettingsString(AppConfig.PREF_LOCATION_FILTER_MODE, "exclude") ?: "exclude"
            val set = MmkvManager.decodeSettingsStringSet(AppConfig.PREF_LOCATION_FILTER_SET).orEmpty()
            if (mode != "exclude" || set.isNotEmpty()) {
                items.add(AndroidAiPatchDiffItem("locationFilter", "$mode [${set.joinToString(",")}]", "reset (default)"))
            }
        }

        patch.networkControlPreset?.let { raw ->
            val target = runCatching { NetworkActivityPreset.valueOf(raw) }.getOrNull()
            if (target != null && target != nc.preset) {
                items.add(AndroidAiPatchDiffItem("networkControlPreset", nc.preset.name, target.name))
            }
        }
        patch.ncSubRoutePolicy?.let { raw ->
            val target = runCatching { ServiceRoutePolicy.valueOf(raw) }.getOrNull()
            if (target != null && target != nc.subRoutePolicy) {
                items.add(AndroidAiPatchDiffItem("ncSubRoutePolicy", nc.subRoutePolicy.name, target.name))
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
                    AndroidAiPatchDiffItem(
                        "v2wPreferredStrategy (${ctx.name})",
                        oldNorm.ifBlank { "auto" },
                        target.ifBlank { "auto" }
                    )
                )
            }
        }
        patch.v2wDialStartsPerSec?.let { target ->
            if (target != stratPrefs.dialStartsPerSec) {
                items.add(AndroidAiPatchDiffItem("v2wDialStartsPerSec (${ctx.name})", stratPrefs.dialStartsPerSec.toString(), target.toString()))
            }
        }
        patch.v2wHedgeDelayMs?.let { target ->
            if (target != stratPrefs.hedgeDelayMs) {
                items.add(AndroidAiPatchDiffItem("v2wHedgeDelayMs (${ctx.name})", stratPrefs.hedgeDelayMs.toString(), target.toString()))
            }
        }
        if (patch.resetStrategyStats == true && stratSnap != null) {
            items.add(AndroidAiPatchDiffItem("resetStrategyStats (${ctx.name})", "best=${stratSnap.bestStrategy}", "reset"))
        }

        return items
    }

    fun applyPatch(context: Context, patch: AiSettingsPatch): Int {
        val diff = computeDiff(context, patch)
        if (diff.isEmpty()) return 0

        patch.scenario?.let { raw ->
            runCatching { AppScenario.valueOf(raw) }.getOrNull()?.let { sc ->
                MmkvManager.encodeSettings(AppConfig.PREF_CURRENT_APP_SCENARIO, sc.name)
            }
        }
        patch.smartFailover?.let { MmkvManager.encodeSettings(AppConfig.PREF_SMART_FAILOVER_ENABLED, it) }
        patch.autoFailover?.let { MmkvManager.encodeSettings(AppConfig.PREF_AUTO_FAILOVER, it) }
        patch.v2wCoreEnabled?.let { MmkvManager.encodeSettings(AppConfig.PREF_V2W_CORE_ENABLED, it) }
        patch.v2wCoreFallback?.let { MmkvManager.encodeSettings(AppConfig.PREF_V2W_CORE_FALLBACK, it) }
        patch.fragmentEnabled?.let { MmkvManager.encodeSettings(AppConfig.PREF_FRAGMENT_ENABLED, it) }
        patch.subAutoUpdate?.let { MmkvManager.encodeSettings(AppConfig.SUBSCRIPTION_AUTO_UPDATE, it) }
        patch.subUpdateOnlyViaVpn?.let { MmkvManager.encodeSettings(AppConfig.PREF_UPDATE_SUB_ONLY_VIA_VPN, it) }
        patch.yandexBsUpdate?.let { MmkvManager.encodeSettings(AppConfig.PREF_UPDATE_VIA_YANDEX_ON_BS, it) }

        if (patch.resetLocationFilter == true) {
            MmkvManager.encodeSettings(AppConfig.PREF_LOCATION_FILTER_MODE, "exclude")
            MmkvManager.encodeSettings(AppConfig.PREF_LOCATION_FILTER_SET, mutableSetOf<String>())
        }

        patch.networkControlPreset?.let { raw ->
            runCatching { NetworkActivityPreset.valueOf(raw) }.getOrNull()?.let { preset ->
                NetworkControlManager.applyPreset(context, preset)
            }
        }

        val hasNcEdits =
            patch.ncSubRoutePolicy != null ||
                patch.ncSubAutoUpdateEnabled != null ||
                patch.ncWhitelistDnsFallbackEnabled != null ||
                patch.ncHeartbeatEnabled != null ||
                patch.ncStartupNetworkCheckEnabled != null ||
                patch.subAutoUpdate != null ||
                patch.subUpdateOnlyViaVpn != null

        if (hasNcEdits) {
            NetworkControlManager.updatePolicy(context) { current ->
                var next = current
                patch.subAutoUpdate?.let { v -> next = next.copy(subAutoUpdateEnabled = v) }
                patch.subUpdateOnlyViaVpn?.let { v ->
                    val route = if (v) ServiceRoutePolicy.VPN_ONLY
                    else if (next.subRoutePolicy == ServiceRoutePolicy.VPN_ONLY) ServiceRoutePolicy.AUTO
                    else next.subRoutePolicy
                    next = next.copy(subRoutePolicy = route)
                }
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

        val ctx = currentEsapContext(NetworkManager.checkInternetStatus())
        val hasStratPrefEdits =
            patch.v2wPreferredStrategy != null ||
                patch.v2wDialStartsPerSec != null ||
                patch.v2wHedgeDelayMs != null

        if (hasStratPrefEdits) {
            val currentPrefs = AndroidEsapManager.getStrategySettings(context, ctx).first
            AndroidEsapManager.updateStrategyPreferences(
                context = context,
                networkContext = ctx,
                preferences = currentPrefs.copy(
                    preferredStrategy = patch.v2wPreferredStrategy ?: currentPrefs.preferredStrategy,
                    dialStartsPerSec = patch.v2wDialStartsPerSec ?: currentPrefs.dialStartsPerSec,
                    hedgeDelayMs = patch.v2wHedgeDelayMs ?: currentPrefs.hedgeDelayMs
                )
            )
        }

        if (patch.resetStrategyStats == true) {
            AndroidEsapManager.resetStrategySnapshot(context, ctx)
        }

        val summary = diff.joinToString("; ") { "${it.label}: ${it.oldValue} -> ${it.newValue}" }
        GeekModeLogger.log("AI-Patch", "Applied ${diff.size} setting(s): $summary")
        return diff.size
    }

    fun showAskAiDialog(activity: AppCompatActivity) {
        activity.lifecycleScope.launch {
            val res = exportAiDiagnosticsTxt(activity)
            res.onFailure { err ->
                Toast.makeText(
                    activity,
                    "${activity.getString(R.string.geek_mode_share_logs_error)}: ${err.message}",
                    Toast.LENGTH_SHORT
                ).show()
                return@launch
            }
            val (txtFile, reportText) = res.getOrThrow()
            val installed = findInstalledAiProviders(activity)

            val labels = mutableListOf<String>()
            val actions = mutableListOf<() -> Unit>()

            for ((provider, pkg) in installed) {
                val badge = if (provider.worksInRuWithoutVpn) " (RU)" else ""
                labels.add(activity.getString(R.string.ai_diag_send_to_app, "${provider.displayName}$badge"))
                actions.add {
                    Utils.setClipboard(activity, reportText)
                    shareTxtToPackage(activity, txtFile, pkg, activity.getString(R.string.ai_diag_chooser_title))
                }
            }

            labels.add(activity.getString(R.string.ai_diag_open_in_browser))
            actions.add {
                showBrowserProvidersDialog(activity, reportText)
            }

            labels.add(activity.getString(R.string.ai_diag_share_txt))
            actions.add {
                shareTxtToPackage(activity, txtFile, null, activity.getString(R.string.ai_diag_chooser_title))
            }

            labels.add(activity.getString(R.string.ai_diag_copy_text))
            actions.add {
                Utils.setClipboard(activity, reportText)
                Toast.makeText(activity, R.string.ai_diag_copied_msg, Toast.LENGTH_SHORT).show()
            }

            labels.add(activity.getString(R.string.ai_diag_preview_text))
            actions.add {
                showPreviewDialog(activity, reportText)
            }

            labels.add(activity.getString(R.string.ai_patch_apply_from_clipboard))
            actions.add {
                val clip = Utils.getClipboard(activity)
                showApplyPatchDialog(activity, clip)
            }

            MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.ai_diag_title)
                .setItems(labels.toTypedArray()) { _, which ->
                    actions.getOrNull(which)?.invoke()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }

    private fun showBrowserProvidersDialog(activity: Activity, reportText: String) {
        val providers = AiProvider.entries
        val items = providers.map { p ->
            if (p.worksInRuWithoutVpn) "${p.displayName} (RU)" else p.displayName
        }.toTypedArray()

        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.ai_diag_open_in_browser)
            .setItems(items) { _, which ->
                val provider = providers[which]
                Utils.setClipboard(activity, reportText)
                Toast.makeText(activity, R.string.ai_diag_copied_paste_hint, Toast.LENGTH_LONG).show()
                Utils.openUri(activity, provider.webUrl)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showPreviewDialog(activity: Activity, reportText: String) {
        val dp = activity.resources.displayMetrics.density
        val pad = (16 * dp).toInt()
        val tv = TextView(activity).apply {
            text = reportText
            typeface = Typeface.MONOSPACE
            textSize = 11f
            setTextIsSelectable(true)
            setPadding(pad, pad, pad, pad)
        }
        val scroll = ScrollView(activity).apply { addView(tv) }
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.ai_diag_preview_text)
            .setView(scroll)
            .setPositiveButton(R.string.ai_diag_copy_text) { _, _ ->
                Utils.setClipboard(activity, reportText)
                Toast.makeText(activity, R.string.ai_diag_copied_msg, Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(android.R.string.ok, null)
            .show()
    }

    fun showApplyPatchDialog(
        activity: Activity,
        rawText: String?,
        onApplied: ((Int) -> Unit)? = null
    ) {
        val parsed = AiSettingsPatchParser.parse(rawText)
        val result = parsed.getOrElse { err ->
            Toast.makeText(
                activity,
                "${activity.getString(R.string.ai_patch_parse_error)}: ${err.message}",
                Toast.LENGTH_LONG
            ).show()
            return
        }

        val diff = computeDiff(activity, result.patch)
        if (diff.isEmpty()) {
            Toast.makeText(activity, R.string.ai_patch_no_changes, Toast.LENGTH_SHORT).show()
            return
        }

        val msg = buildString {
            appendLine(activity.getString(R.string.ai_patch_confirm_subtitle))
            appendLine()
            diff.forEach { item ->
                appendLine("• ${item.label}: ${item.oldValue} → ${item.newValue}")
            }
            if (result.rejectedUnsafeKeys.isNotEmpty()) {
                appendLine()
                appendLine("${activity.getString(R.string.ai_patch_rejected_unsafe)}: ${result.rejectedUnsafeKeys.joinToString(", ")}")
            }
            if (result.ignoredUnknownKeys.isNotEmpty()) {
                appendLine("${activity.getString(R.string.ai_patch_ignored_unknown)}: ${result.ignoredUnknownKeys.joinToString(", ")}")
            }
            if (result.validationWarnings.isNotEmpty()) {
                appendLine(result.validationWarnings.joinToString("\n"))
            }
        }.trimEnd()

        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.ai_patch_confirm_title)
            .setMessage(msg)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton("${activity.getString(R.string.ai_patch_apply_btn)} (${diff.size})") { _, _ ->
                val applied = applyPatch(activity, result.patch)
                Toast.makeText(
                    activity,
                    "${activity.getString(R.string.ai_patch_applied)}: $applied",
                    Toast.LENGTH_SHORT
                ).show()
                onApplied?.invoke(applied)
            }
            .show()
    }

    private fun boolText(value: Boolean): String = if (value) "ON" else "OFF"
}
