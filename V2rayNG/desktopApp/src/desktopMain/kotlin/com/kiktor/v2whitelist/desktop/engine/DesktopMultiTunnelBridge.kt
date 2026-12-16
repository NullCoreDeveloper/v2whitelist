package com.kiktor.v2whitelist.desktop.engine

import com.kiktor.v2whitelist.core.config.xray.XrayConfigGenerator
import com.kiktor.v2whitelist.core.config.xray.XrayGeneratorOptions
import com.kiktor.v2whitelist.core.domain.multitunnel.MultiTunnelConstants
import com.kiktor.v2whitelist.core.domain.multitunnel.MultiTunnelRuntimeBridge
import com.kiktor.v2whitelist.core.domain.ping.rawTcpPing
import com.kiktor.v2whitelist.core.model.ProfileItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * Мост управления слотами мульти-туннеля для Desktop Xray-процесса.
 */
class DesktopMultiTunnelBridge(
    private val xrayRunner: XrayDesktopRunner,
    private val profileProvider: (String) -> ProfileItem?,
    private val optionsProvider: () -> XrayGeneratorOptions
) : MultiTunnelRuntimeBridge {

    private val slotEndpoints = ConcurrentHashMap<String, Pair<String, Int>>()

    fun clearTrackedSlots() {
        slotEndpoints.clear()
    }

    override suspend fun addSlotOutbounds(slotIndex: Int, transitGuid: String): Boolean =
        withContext(Dispatchers.IO) {
            if (!xrayRunner.isApiReady()) return@withContext false
            val profile = profileProvider(transitGuid) ?: return@withContext false
            val options = optionsProvider()
            val payload = XrayConfigGenerator.generateMultiTunnelSlotOutboundsJson(
                transitProfile = profile,
                slotIndex = slotIndex,
                options = options
            ) ?: return@withContext false

            val ok = xrayRunner.addOutboundsJson(payload)
            if (ok) {
                val host = profile.server.orEmpty()
                val port = profile.serverPort?.toIntOrNull() ?: 443
                if (host.isNotBlank()) {
                    slotEndpoints[MultiTunnelConstants.chainTag(slotIndex)] = host to port
                }
            }
            ok
        }

    override suspend fun removeSlotOutbounds(chainTag: String, transitTag: String): Boolean =
        withContext(Dispatchers.IO) {
            slotEndpoints.remove(chainTag)
            if (!xrayRunner.isApiReady()) return@withContext false
            val ok = xrayRunner.removeOutbounds(chainTag)
            if (transitTag.isNotBlank()) {
                xrayRunner.removeOutbounds(transitTag)
            }
            ok
        }

    override suspend fun overrideBalancerTarget(balancerTag: String, targetTag: String): Boolean =
        withContext(Dispatchers.IO) {
            if (!xrayRunner.isApiReady()) return@withContext false
            xrayRunner.overrideBalancerTarget(balancerTag, targetTag)
        }

    override suspend fun probeSlotDelay(chainTag: String): Long =
        withContext(Dispatchers.IO) {
            if (!xrayRunner.isApiReady()) return@withContext -1L
            val endpoint = slotEndpoints[chainTag] ?: return@withContext 100L
            val rtt = rawTcpPing(endpoint.first, endpoint.second, 1500L)
            com.kiktor.v2whitelist.core.model.logger.ServiceNetworkAuditLog.record(
                module = com.kiktor.v2whitelist.core.model.logger.ServiceNetworkModule.MULTI_TUNNEL,
                hostOrUrl = "${endpoint.first}:${endpoint.second}",
                route = com.kiktor.v2whitelist.core.model.logger.NetworkAuditRoute.DIRECT,
                status = if (rtt > 0L) {
                    com.kiktor.v2whitelist.core.model.logger.NetworkAuditStatus.OK
                } else {
                    com.kiktor.v2whitelist.core.model.logger.NetworkAuditStatus.ERROR
                },
                detail = "$chainTag TCP ${rtt}ms"
            )
            rtt
        }
}
