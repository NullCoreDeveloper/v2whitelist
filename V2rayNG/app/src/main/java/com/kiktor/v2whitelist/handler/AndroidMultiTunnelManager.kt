package com.kiktor.v2whitelist.handler

import android.content.Context
import android.util.Log
import com.kiktor.v2whitelist.AppConfig
import com.kiktor.v2whitelist.core.domain.multitunnel.MultiTunnelConfig
import com.kiktor.v2whitelist.core.domain.multitunnel.MultiTunnelConstants
import com.kiktor.v2whitelist.core.domain.multitunnel.MultiTunnelCoordinator
import com.kiktor.v2whitelist.core.domain.multitunnel.MultiTunnelRuntimeBridge
import com.kiktor.v2whitelist.core.domain.multitunnel.MultiTunnelSnapshot
import com.kiktor.v2whitelist.core.domain.multitunnel.StandbyCandidateFinder
import com.kiktor.v2whitelist.core.domain.multitunnel.TunnelSlot
import com.kiktor.v2whitelist.core.model.PersonalServersConfig
import com.kiktor.v2whitelist.core.model.logger.GeekModeLogger
import com.kiktor.v2whitelist.dto.ProfileItem
import com.kiktor.v2whitelist.enums.EConfigType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Android-фасад над кроссплатформенным [MultiTunnelCoordinator].
 * Управляет горячими резервами (`transit-N` -> `chain-N`) при активном Конечном узле.
 */
object AndroidMultiTunnelManager {

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    @Volatile
    private var appContext: Context? = null

    private val bridge = object : MultiTunnelRuntimeBridge {
        override suspend fun addSlotOutbounds(slotIndex: Int, transitGuid: String): Boolean =
            withContext(Dispatchers.IO) {
                val json = V2rayConfigManager.generateMultiTunnelSlotJson(transitGuid, slotIndex)
                if (json == null) {
                    GeekModeLogger.log("MultiTunnel", "Failed to build slot-$slotIndex JSON for $transitGuid")
                    return@withContext false
                }
                val added = V2RayServiceManager.addOutboundsJson(json)
                if (!added) {
                    GeekModeLogger.log("MultiTunnel", "addOutboundsJson returned false for slot-$slotIndex ($transitGuid)")
                }
                added
            }

        override suspend fun removeSlotOutbounds(chainTag: String, transitTag: String): Boolean =
            withContext(Dispatchers.IO) {
                val okChain = V2RayServiceManager.removeOutbound(chainTag)
                if (transitTag.isNotBlank()) {
                    V2RayServiceManager.removeOutbound(transitTag)
                }
                okChain
            }

        override suspend fun overrideBalancerTarget(balancerTag: String, targetTag: String): Boolean =
            withContext(Dispatchers.IO) {
                V2RayServiceManager.overrideBalancerTarget(balancerTag, targetTag)
            }

        override suspend fun probeSlotDelay(chainTag: String): Long =
            withContext(Dispatchers.IO) {
                val delayUrl = SettingsManager.getDelayTestUrl()
                val res = V2RayServiceManager.measureOutboundDelay(chainTag, delayUrl)
                com.kiktor.v2whitelist.core.model.logger.ServiceNetworkAuditLog.record(
                    module = com.kiktor.v2whitelist.core.model.logger.ServiceNetworkModule.MULTI_TUNNEL,
                    hostOrUrl = delayUrl,
                    route = com.kiktor.v2whitelist.core.model.logger.NetworkAuditRoute.VPN,
                    status = if (res > 0) {
                        com.kiktor.v2whitelist.core.model.logger.NetworkAuditStatus.OK
                    } else {
                        com.kiktor.v2whitelist.core.model.logger.NetworkAuditStatus.ERROR
                    },
                    detail = "$chainTag ${res}ms"
                )
                res
            }
    }

    private val coordinator = MultiTunnelCoordinator(
        scope = scope,
        bridge = bridge,
        candidateFinder = StandbyCandidateFinder { excludeGuids ->
            findStandbyCandidate(excludeGuids)
        },
        switchCooldown = SmartConnectManager.switchCooldown,
        onSlotRemovedOnFailure = { guid, _ ->
            MmkvManager.removeVipServer(guid)
        }
    )

    val snapshot: StateFlow<MultiTunnelSnapshot> = coordinator.snapshot

    @Volatile
    private var stateSyncJob: kotlinx.coroutines.Job? = null

    private fun ensureStateSyncStarted() {
        if (stateSyncJob?.isActive == true) return
        stateSyncJob = scope.launch {
            var prevSummary = ""
            coordinator.snapshot.collect { snap ->
                val slotsSummary = snap.slots.joinToString(",") { "${it.chainTag}:${it.status}" }
                MmkvManager.encodeSettings(AppConfig.PREF_MULTI_TUNNEL_RUNTIME_ACTIVE, snap.isActive)
                MmkvManager.encodeSettings(AppConfig.PREF_MULTI_TUNNEL_RUNTIME_SLOTS, slotsSummary)
                MmkvManager.encodeSettings(AppConfig.PREF_MULTI_TUNNEL_RUNTIME_HAS_STANDBY, snap.readyStandbyCount > 0)
                val summary = "active=${snap.isActive}, searching=${snap.isSearchingStandby}, slots=[$slotsSummary], failovers=${snap.failoverCount}"
                if (summary != prevSummary) {
                    prevSummary = summary
                    Log.i("MultiTunnel", "Pool state: $summary")
                }
            }
        }
    }

    fun isActive(): Boolean = coordinator.snapshot.value.isActive

    fun isActiveCrossProcess(): Boolean =
        isActive() || MmkvManager.decodeSettingsBool(AppConfig.PREF_MULTI_TUNNEL_RUNTIME_ACTIVE, false)

    fun hasReadyStandbyCrossProcess(): Boolean =
        coordinator.snapshot.value.readyStandbyCount > 0 ||
            MmkvManager.decodeSettingsBool(AppConfig.PREF_MULTI_TUNNEL_RUNTIME_HAS_STANDBY, false)

    fun runtimeSlotsSummary(): String {
        val snap = coordinator.snapshot.value
        if (snap.isActive) {
            return snap.slots.joinToString(",") { "${it.chainTag}:${it.status}" }.ifBlank { "none" }
        }
        return MmkvManager.decodeSettingsString(AppConfig.PREF_MULTI_TUNNEL_RUNTIME_SLOTS)
            ?.takeIf { it.isNotBlank() } ?: "none"
    }

    fun activeChainTags(): Set<String> {
        val snap = coordinator.snapshot.value
        if (!snap.isActive) return emptySet()
        return snap.slots.mapTo(linkedSetOf()) { it.chainTag }
    }

    fun onConnected(context: Context, primaryGuid: String, primaryRemarks: String) {
        val ctx = context.applicationContext
        appContext = ctx
        ensureStateSyncStarted()

        val enabled = MmkvManager.decodeSettingsBool(AppConfig.PREF_MULTI_TUNNEL_ENABLED, false)
        if (!enabled) {
            scope.launch { coordinator.stop() }
            return
        }

        val primaryProfile = MmkvManager.decodeServerConfig(primaryGuid)
        val isPersonalPrimary = primaryProfile != null &&
            PersonalServersConfig.isPersonalServer(primaryProfile.subscriptionId)
        val runtimeSupported = V2RayServiceManager.isMultiTunnelRuntimeSupported()

        if (isPersonalPrimary || !runtimeSupported) {
            val reason = if (isPersonalPrimary) {
                "primary server is personal ($primaryRemarks)"
            } else {
                "native libv2ray does not support multi-tunnel API"
            }
            GeekModeLogger.log("MultiTunnel", "Multi-tunnel skipped on connect: $reason")
            Log.w(AppConfig.TAG, "Multi-tunnel skipped on connect: $reason")
            scope.launch { coordinator.stop() }
            return
        }

        val count = (MmkvManager.decodeSettingsString(AppConfig.PREF_MULTI_TUNNEL_COUNT)?.toIntOrNull()
            ?: MmkvManager.decodeSettingsInt(AppConfig.PREF_MULTI_TUNNEL_COUNT, MultiTunnelConstants.MIN_TUNNEL_COUNT))
            .coerceIn(MultiTunnelConstants.MIN_TUNNEL_COUNT, MultiTunnelConstants.MAX_TUNNEL_COUNT)
        val policy = NetworkControlManager.getPolicy()
        val autoReplenish = policy.multiTunnelAutoReplenish
        val intervalMs = policy.multiTunnelStandbyIntervalSec.coerceAtLeast(10) * 1000L

        scope.launch {
            coordinator.start(
                config = MultiTunnelConfig(
                    enabled = true,
                    tunnelCount = count,
                    autoReplenish = autoReplenish,
                    standbyCheckIntervalMs = intervalMs
                ),
                primaryGuid = primaryGuid,
                primaryRemarks = primaryRemarks
            )
        }
    }

    fun onDisconnected() {
        MmkvManager.encodeSettings(AppConfig.PREF_MULTI_TUNNEL_RUNTIME_ACTIVE, false)
        MmkvManager.encodeSettings(AppConfig.PREF_MULTI_TUNNEL_RUNTIME_SLOTS, "")
        MmkvManager.encodeSettings(AppConfig.PREF_MULTI_TUNNEL_RUNTIME_HAS_STANDBY, false)
        scope.launch {
            coordinator.stop()
        }
    }

    suspend fun tryInstantFailover(reason: String = ""): TunnelSlot? {
        if (!coordinator.snapshot.value.isActive) return null
        return coordinator.failoverToStandby(reason)
    }

    private suspend fun findStandbyCandidate(excludeGuids: Set<String>): Pair<String, String>? {
        val ctx = appContext ?: return null
        val allServers = MmkvManager.decodeServerList()
        if (allServers.isEmpty()) return null

        val filtered = SmartConnectManager.filterServers(allServers)
            .filter { (guid, profile) ->
                !excludeGuids.contains(guid) &&
                    !PersonalServersConfig.isPersonalServer(profile.subscriptionId)
            }
        if (filtered.isEmpty()) {
            GeekModeLogger.log("MultiTunnel", "Standby search: 0 candidates after filtering (excluded=${excludeGuids.size})")
            return null
        }

        val vipSet = MmkvManager.getVipCache().toSet()
        val vipCandidates = filtered.filter { vipSet.contains(it.first) }
        val regularCandidates = filtered.filter { !vipSet.contains(it.first) }
        val rankedRegular = runCatching {
            AndroidEsapManager.rankCandidates(
                context = ctx,
                candidates = regularCandidates,
                networkContext = AndroidEsapManager.resolveNetworkContext(),
                mode = AndroidEsapManager.resolveCurrentMode()
            )
        }.getOrElse { regularCandidates.shuffled() }

        if (MmkvManager.isV2wCoreEnabled()) {
            val parentCtx = currentCoroutineContext()
            if (vipCandidates.isNotEmpty()) {
                GeekModeLogger.log("MultiTunnel", "Standby search (v2w-core Top Cache): ${vipCandidates.size} candidates")
                val vipWinner = V2WScannerEngine.findFirstVerifiedStandby(
                    context = ctx,
                    servers = vipCandidates,
                    shouldContinue = { parentCtx.isActive && V2RayServiceManager.isRunning() }
                )
                if (vipWinner != null) {
                    val name = vipWinner.second.remarks.ifBlank { vipWinner.second.server.orEmpty() }
                    GeekModeLogger.log("MultiTunnel", "Standby candidate verified via v2w-core (Top Cache): $name")
                    return vipWinner.first to name
                }
            }

            val v2wPool = rankedRegular.take(200)
            if (v2wPool.isNotEmpty() && parentCtx.isActive && V2RayServiceManager.isRunning()) {
                GeekModeLogger.log("MultiTunnel", "Standby search (v2w-core ESAP): ${v2wPool.size} candidates")
                val v2wWinner = V2WScannerEngine.findFirstVerifiedStandby(
                    context = ctx,
                    servers = v2wPool,
                    shouldContinue = { parentCtx.isActive && V2RayServiceManager.isRunning() }
                )
                if (v2wWinner != null) {
                    val name = v2wWinner.second.remarks.ifBlank { v2wWinner.second.server.orEmpty() }
                    GeekModeLogger.log("MultiTunnel", "Standby candidate verified via v2w-core: $name")
                    return v2wWinner.first to name
                }
            }

            if (!MmkvManager.isV2wFallbackEnabled()) {
                return null
            }
            GeekModeLogger.log("MultiTunnel", "Standby search: v2w-core found nothing, falling back to Xray check")
        }

        val ordered = buildList {
            addAll(vipCandidates)
            addAll(rankedRegular.take(60))
        }

        GeekModeLogger.log("MultiTunnel", "Standby fallback search started: filtered=${filtered.size}, pool=${ordered.size}")
        val tcpReachable = precheckTcp(ordered)
        if (tcpReachable.isEmpty()) {
            GeekModeLogger.log("MultiTunnel", "Standby search: 0 TCP-reachable servers out of ${ordered.size}")
            return null
        }
        GeekModeLogger.log("MultiTunnel", "Standby search: TCP precheck passed ${tcpReachable.size}/${ordered.size}")

        val delayUrl = SettingsManager.getDelayTestUrl()
        val speedCheckEnabled = MmkvManager.decodeSettingsBool(AppConfig.PREF_PROFILE_SPEED_CHECK_ENABLED, true)
        val semaphore = Semaphore(3)

        for (chunk in tcpReachable.chunked(6)) {
            if (!currentCoroutineContext().isActive || !V2RayServiceManager.isRunning()) return null
            val winner = coroutineScope {
                chunk.map { (guid, profile) ->
                    async(Dispatchers.IO) {
                        semaphore.withPermit {
                            if (!currentCoroutineContext().isActive || !V2RayServiceManager.isRunning()) {
                                return@withPermit null
                            }
                            val cfg = V2rayConfigManager.getV2rayConfig4Speedtest(
                                context = ctx,
                                guid = guid,
                                port = 0,
                                ignoreCustomEndpoint = false
                            )
                            if (!cfg.status) return@withPermit null
                            val delay = withTimeoutOrNull(4500L) {
                                V2RayNativeManager.measureOutboundDelay(cfg.content, delayUrl)
                            } ?: -1L
                            if (delay <= 0L) return@withPermit null

                            if (speedCheckEnabled) {
                                val speedOk = NodeTesterManager.verifyProfile(
                                    context = ctx,
                                    guid = guid,
                                    showStatus = false,
                                    ignoreCustomEndpoint = false,
                                    preMeasuredLatencyMs = delay
                                )
                                if (!speedOk) return@withPermit null
                            }
                            val name = profile.remarks.ifBlank { profile.server.orEmpty() }
                            GeekModeLogger.log("MultiTunnel", "Standby candidate verified: $name (${delay}ms)")
                            guid to name
                        }
                    }
                }.awaitAll().firstOrNull { it != null }
            }
            if (winner != null) return winner
        }
        return null
    }

    private suspend fun precheckTcp(items: List<Pair<String, ProfileItem>>): List<Pair<String, ProfileItem>> =
        coroutineScope {
            val semaphore = Semaphore(24)
            items.map { pair ->
                async(Dispatchers.IO) {
                    semaphore.withPermit {
                        val (_, profile) = pair
                        val skipTcp = profile.configType == EConfigType.WIREGUARD ||
                            profile.configType == EConfigType.HYSTERIA2 ||
                            profile.configType == EConfigType.CUSTOM ||
                            profile.configType == EConfigType.POLICYGROUP
                        if (skipTcp) return@withPermit pair
                        val host = profile.server.orEmpty()
                        val port = profile.serverPort?.trim()?.toIntOrNull() ?: return@withPermit null
                        if (host.isBlank() || port !in 1..65535) return@withPermit null
                        val ok = runCatching {
                            withTimeoutOrNull(1200L) {
                                Socket().use { s ->
                                    s.tcpNoDelay = true
                                    s.connect(InetSocketAddress(host, port), 1200)
                                    true
                                }
                            } ?: false
                        }.getOrDefault(false)
                        if (ok) pair else null
                    }
                }
            }.awaitAll().filterNotNull()
        }
}
