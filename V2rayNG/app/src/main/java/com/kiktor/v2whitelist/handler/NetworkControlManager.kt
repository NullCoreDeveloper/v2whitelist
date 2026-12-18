package com.kiktor.v2whitelist.handler

import android.content.Context
import com.kiktor.v2whitelist.AppConfig
import com.kiktor.v2whitelist.core.model.logger.NetworkAuditRoute
import com.kiktor.v2whitelist.core.model.logger.NetworkAuditStatus
import com.kiktor.v2whitelist.core.model.logger.ServiceNetworkAuditLog
import com.kiktor.v2whitelist.core.model.logger.ServiceNetworkModule
import com.kiktor.v2whitelist.core.model.network.NetworkActivityPolicy
import com.kiktor.v2whitelist.core.model.network.NetworkActivityPreset
import com.kiktor.v2whitelist.core.model.network.ServiceRoutePolicy
import com.kiktor.v2whitelist.core.model.network.withManualEdit
import com.kiktor.v2whitelist.service.SubscriptionUpdaterWorker

/**
 * Централизованный менеджер политик сетевой активности на Android.
 * Хранит [NetworkActivityPolicy] в MMKV (доступен обоим процессам),
 * синхронизирует legacy-ключи и разрешает маршруты для служебных запросов.
 */
object NetworkControlManager {

    @Volatile
    private var cachedRawJson: String? = null

    @Volatile
    private var cachedPolicy: NetworkActivityPolicy? = null

    fun getPolicy(): NetworkActivityPolicy {
        val raw = MmkvManager.decodeSettingsString(AppConfig.PREF_NETWORK_ACTIVITY_POLICY_JSON)
        if (!raw.isNullOrBlank()) {
            if (raw == cachedRawJson && cachedPolicy != null) {
                return cachedPolicy!!
            }
            val parsed = NetworkActivityPolicy.fromJsonOrNull(raw)
            if (parsed != null) {
                cachedRawJson = raw
                cachedPolicy = parsed
                return parsed
            }
        }
        val migrated = migrateFromLegacySettings()
        persistWithoutReschedule(migrated)
        return migrated
    }

    fun savePolicy(context: Context?, policy: NetworkActivityPolicy) {
        val normalized = policy.normalized()
        val finalPolicy = if (normalized.preset == NetworkActivityPreset.CUSTOM) {
            normalized
        } else {
            val detected = NetworkActivityPolicy.detectPreset(normalized)
            if (detected == normalized.preset) normalized else normalized.copy(preset = NetworkActivityPreset.CUSTOM)
        }
        persistWithoutReschedule(finalPolicy)
        syncLegacyKeys(finalPolicy)
        if (context != null) {
            SubscriptionUpdaterWorker.reschedule(context.applicationContext)
        }
    }

    fun applyPreset(context: Context?, preset: NetworkActivityPreset): NetworkActivityPolicy {
        val policy = NetworkActivityPolicy.forPreset(preset)
        savePolicy(context, policy)
        return policy
    }

    fun updatePolicy(
        context: Context?,
        transform: (NetworkActivityPolicy) -> NetworkActivityPolicy
    ): NetworkActivityPolicy {
        val updated = getPolicy().withManualEdit(transform)
        savePolicy(context, updated)
        return updated
    }

    fun isDisclaimerAccepted(): Boolean {
        return MmkvManager.decodeSettingsBool(AppConfig.PREF_NETWORK_CONTROL_DISCLAIMER_ACCEPTED, false)
    }

    fun setDisclaimerAccepted() {
        MmkvManager.encodeSettings(AppConfig.PREF_NETWORK_CONTROL_DISCLAIMER_ACCEPTED, true)
    }

    /**
     * Вычисляет список локальных портов (0 = DIRECT) с учётом политики маршрутизации.
     * Пустой список означает, что запрос заблокирован политикой (например, VPN_ONLY без VPN).
     */
    fun resolvePorts(
        routePolicy: ServiceRoutePolicy,
        proxyPort: Int,
        isVpnRunning: Boolean,
        preferDirectInAuto: Boolean = false,
        allowDirectViaExternalVpn: Boolean = false
    ): List<Int> {
        return when (routePolicy) {
            ServiceRoutePolicy.VPN_ONLY -> {
                when {
                    isVpnRunning && proxyPort > 0 -> listOf(proxyPort)
                    allowDirectViaExternalVpn -> listOf(0)
                    else -> emptyList()
                }
            }
            ServiceRoutePolicy.DIRECT_ONLY -> listOf(0)
            ServiceRoutePolicy.AUTO -> {
                if (!isVpnRunning || proxyPort <= 0) {
                    listOf(0)
                } else if (preferDirectInAuto) {
                    listOf(0, proxyPort).distinct()
                } else {
                    listOf(proxyPort, 0).distinct()
                }
            }
        }
    }

    /**
     * Разрешает список портов для служебного запроса с учётом глобальной политики `allowExternalVpnForVpnOnly`.
     * Возвращает пару `(ports, usingExternalVpn)`.
     */
    suspend fun resolvePortsWithExternalVpn(
        context: Context,
        routePolicy: ServiceRoutePolicy,
        proxyPort: Int,
        isVpnRunning: Boolean,
        preferDirectInAuto: Boolean = false
    ): Pair<List<Int>, Boolean> {
        val usingExternalVpn = routePolicy == ServiceRoutePolicy.VPN_ONLY &&
            !(isVpnRunning && proxyPort > 0) &&
            ExternalVpnGuard.isExternalVpnCarryingOurTraffic(context)
        val ports = resolvePorts(
            routePolicy = routePolicy,
            proxyPort = proxyPort,
            isVpnRunning = isVpnRunning,
            preferDirectInAuto = preferDirectInAuto,
            allowDirectViaExternalVpn = usingExternalVpn
        )
        return ports to usingExternalVpn
    }

    fun recordBlocked(module: ServiceNetworkModule, hostOrUrl: String, detail: String = "VPN_ONLY without active proxy") {
        ServiceNetworkAuditLog.record(
            module = module,
            hostOrUrl = hostOrUrl,
            route = NetworkAuditRoute.BLOCKED,
            status = NetworkAuditStatus.BLOCKED_BY_POLICY,
            detail = detail
        )
    }

    fun recordAttempt(
        module: ServiceNetworkModule,
        hostOrUrl: String,
        portUsed: Int,
        success: Boolean,
        detail: String = ""
    ) {
        val route = if (portUsed > 0) NetworkAuditRoute.VPN else NetworkAuditRoute.DIRECT
        val status = if (success) NetworkAuditStatus.OK else NetworkAuditStatus.ERROR
        ServiceNetworkAuditLog.record(module, hostOrUrl, route, status, detail)
    }

    private fun persistWithoutReschedule(policy: NetworkActivityPolicy) {
        val json = policy.toJson()
        cachedRawJson = json
        cachedPolicy = policy
        MmkvManager.encodeSettings(AppConfig.PREF_NETWORK_ACTIVITY_POLICY_JSON, json)
    }

    private fun syncLegacyKeys(policy: NetworkActivityPolicy) {
        MmkvManager.encodeSettings(AppConfig.SUBSCRIPTION_AUTO_UPDATE, policy.subAutoUpdateEnabled)
        MmkvManager.encodeSettings(AppConfig.SUBSCRIPTION_AUTO_UPDATE_INTERVAL, policy.subUpdateIntervalMinutes.toString())
        MmkvManager.encodeSettings(
            AppConfig.PREF_UPDATE_SUB_ONLY_VIA_VPN,
            policy.subRoutePolicy == ServiceRoutePolicy.VPN_ONLY
        )
        MmkvManager.encodeSettings(AppConfig.PREF_AUTO_CHECK_UPDATE, policy.appUpdateCheckEnabled)
        MmkvManager.encodeSettings(AppConfig.PREF_GEO_AUTO_UPDATE_DAYS, policy.geoAutoUpdateDays.toString())
        MmkvManager.encodeSettings(AppConfig.PREF_AUTO_FAILOVER, policy.heartbeatEnabled)
        MmkvManager.encodeSettings(AppConfig.PREF_AUTO_FAILOVER_INTERVAL_SEC, policy.heartbeatIntervalSec.toString())
        MmkvManager.encodeSettings(AppConfig.PREF_SMART_FAILOVER_ENABLED, policy.trafficStallEnabled)
        MmkvManager.encodeSettings(AppConfig.PREF_NETWORK_CHECK_ENABLED, policy.startupNetworkCheckEnabled)
        MmkvManager.encodeSettings(AppConfig.PREF_MULTI_TUNNEL_AUTO_REPLENISH, policy.multiTunnelAutoReplenish)
    }

    private fun migrateFromLegacySettings(): NetworkActivityPolicy {
        val base = NetworkActivityPolicy.forPreset(NetworkActivityPreset.STANDARD)
        val subAutoUpdate = MmkvManager.decodeSettingsBool(AppConfig.SUBSCRIPTION_AUTO_UPDATE, base.subAutoUpdateEnabled)
        val subInterval = MmkvManager.decodeSettingsString(AppConfig.SUBSCRIPTION_AUTO_UPDATE_INTERVAL)
            ?.toIntOrNull()?.coerceIn(15, 10080) ?: base.subUpdateIntervalMinutes
        val onlyViaVpn = MmkvManager.decodeSettingsBool(AppConfig.PREF_UPDATE_SUB_ONLY_VIA_VPN, false)
        val appAutoCheck = MmkvManager.decodeSettingsBool(AppConfig.PREF_AUTO_CHECK_UPDATE, base.appUpdateCheckEnabled)
        val geoDays = MmkvManager.decodeSettingsString(AppConfig.PREF_GEO_AUTO_UPDATE_DAYS)
            ?.toIntOrNull()?.coerceIn(0, 90) ?: base.geoAutoUpdateDays
        val failoverEnabled = MmkvManager.decodeSettingsBool(AppConfig.PREF_AUTO_FAILOVER, base.heartbeatEnabled)
        val heartbeatSec = MmkvManager.decodeSettingsString(AppConfig.PREF_AUTO_FAILOVER_INTERVAL_SEC)
            ?.toIntOrNull()?.coerceIn(5, 3600) ?: base.heartbeatIntervalSec
        val stallEnabled = MmkvManager.decodeSettingsBool(AppConfig.PREF_SMART_FAILOVER_ENABLED, base.trafficStallEnabled)
        val netCheckEnabled = MmkvManager.decodeSettingsBool(AppConfig.PREF_NETWORK_CHECK_ENABLED, base.startupNetworkCheckEnabled)
        val multiAutoReplenish = MmkvManager.decodeSettingsBool(AppConfig.PREF_MULTI_TUNNEL_AUTO_REPLENISH, base.multiTunnelAutoReplenish)

        val candidate = base.copy(
            subAutoUpdateEnabled = subAutoUpdate,
            subUpdateIntervalMinutes = subInterval,
            subRoutePolicy = if (onlyViaVpn) ServiceRoutePolicy.VPN_ONLY else ServiceRoutePolicy.AUTO,
            appUpdateCheckEnabled = appAutoCheck,
            geoAutoUpdateDays = geoDays,
            heartbeatEnabled = failoverEnabled,
            heartbeatIntervalSec = heartbeatSec,
            trafficStallEnabled = stallEnabled,
            startupNetworkCheckEnabled = netCheckEnabled,
            networkArbitrationEnabled = netCheckEnabled,
            multiTunnelAutoReplenish = multiAutoReplenish
        ).normalized()

        val detected = NetworkActivityPolicy.detectPreset(candidate)
        return candidate.copy(preset = detected)
    }
}
