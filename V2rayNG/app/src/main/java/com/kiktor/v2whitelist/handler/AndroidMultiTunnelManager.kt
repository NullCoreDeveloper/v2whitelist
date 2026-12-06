package com.kiktor.v2whitelist.handler

import android.content.Context
import com.kiktor.v2whitelist.AppConfig
import com.kiktor.v2whitelist.core.domain.multitunnel.MultiTunnelConfig
import com.kiktor.v2whitelist.core.domain.multitunnel.MultiTunnelConstants
import com.kiktor.v2whitelist.core.domain.multitunnel.MultiTunnelCoordinator
import com.kiktor.v2whitelist.core.domain.multitunnel.MultiTunnelRuntimeBridge
import com.kiktor.v2whitelist.core.domain.multitunnel.MultiTunnelSnapshot
import com.kiktor.v2whitelist.core.domain.multitunnel.StandbyCandidateFinder
import com.kiktor.v2whitelist.core.domain.multitunnel.TunnelSlot
import com.kiktor.v2whitelist.core.model.PersonalServersConfig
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
                    ?: return@withContext false
                V2RayServiceManager.addOutboundsJson(json)
            }

        override suspend fun removeSlotOutbounds(chainTag: String, transitTag: String): Boolean =
            withContext(Dispatchers.IO) {
                val okChain = V2RayServiceManager.removeOutbound(chainTag)
                val okTransit = V2RayServiceManager.removeOutbound(transitTag)
                okChain && okTransit
            }

        override suspend fun overrideBalancerTarget(balancerTag: String, targetTag: String): Boolean =
            withContext(Dispatchers.IO) {
                V2RayServiceManager.overrideBalancerTarget(balancerTag, targetTag)
            }

        override suspend fun probeSlotDelay(chainTag: String): Long =
            withContext(Dispatchers.IO) {
                val delayUrl = SettingsManager.getDelayTestUrl()
                V2RayServiceManager.measureOutboundDelay(chainTag, delayUrl)
            }
    }

    private val coordinator = MultiTunnelCoordinator(
        scope = scope,
        bridge = bridge,
        candidateFinder = StandbyCandidateFinder { excludeGuids ->
            findStandbyCandidate(excludeGuids)
        }
    )

    val snapshot: StateFlow<MultiTunnelSnapshot> = coordinator.snapshot

    fun isActive(): Boolean = coordinator.snapshot.value.isActive

    fun activeChainTags(): Set<String> {
        val snap = coordinator.snapshot.value
        if (!snap.isActive) return emptySet()
        return snap.slots.mapTo(linkedSetOf()) { it.chainTag }
    }

    fun onConnected(context: Context, primaryGuid: String, primaryRemarks: String) {
        val ctx = context.applicationContext
        appContext = ctx

        val enabled = MmkvManager.decodeSettingsBool(AppConfig.PREF_MULTI_TUNNEL_ENABLED, false)
        val endpointOn = MmkvManager.decodeSettingsBool(AppConfig.PREF_CUSTOM_ENDPOINT_ENABLED, false) &&
            !MmkvManager.decodeSettingsString(AppConfig.PREF_CUSTOM_ENDPOINT_URL).isNullOrBlank()
        val personalCfg = PersonalServersManager.getConfig()
        val primaryProfile = MmkvManager.decodeServerConfig(primaryGuid)
        val isPersonalPrimary = primaryProfile != null &&
            PersonalServersConfig.isPersonalServer(primaryProfile.subscriptionId)

        if (!enabled || !endpointOn || !personalCfg.exitNodeEnabled ||
            (isPersonalPrimary && personalCfg.ignoreExitNodeForPersonal) ||
            !V2RayServiceManager.isMultiTunnelRuntimeSupported()
        ) {
            scope.launch { coordinator.stop() }
            return
        }

        val count = MmkvManager.decodeSettingsInt(
            AppConfig.PREF_MULTI_TUNNEL_COUNT,
            MultiTunnelConstants.MIN_TUNNEL_COUNT
        ).coerceIn(MultiTunnelConstants.MIN_TUNNEL_COUNT, MultiTunnelConstants.MAX_TUNNEL_COUNT)
        val autoReplenish = MmkvManager.decodeSettingsBool(AppConfig.PREF_MULTI_TUNNEL_AUTO_REPLENISH, true)

        scope.launch {
            coordinator.start(
                config = MultiTunnelConfig(
                    enabled = true,
                    tunnelCount = count,
                    autoReplenish = autoReplenish
                ),
                primaryGuid = primaryGuid,
                primaryRemarks = primaryRemarks
            )
        }
    }

    fun onDisconnected() {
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
        if (filtered.isEmpty()) return null

        val vipSet = MmkvManager.getVipCache().toSet()
        val ordered = buildList {
            addAll(filtered.filter { vipSet.contains(it.first) })
            addAll(filtered.filter { !vipSet.contains(it.first) }.shuffled().take(60))
        }

        val tcpReachable = precheckTcp(ordered)
        if (tcpReachable.isEmpty()) return null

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
                            guid to profile.remarks.ifBlank { profile.server.orEmpty() }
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
