package com.kiktor.v2whitelist.core.domain.multitunnel

/**
 * Константы конфигурации и тегов маршрутизации для мульти-туннелирования (Hot-Standby).
 */
object MultiTunnelConstants {
    const val BALANCER_TAG = "multi-tunnel"
    const val CHAIN_TAG_PREFIX = "chain-"
    const val TRANSIT_TAG_PREFIX = "transit-"

    const val PREF_ENABLED = "pref_multi_tunnel_enabled"
    const val PREF_TUNNEL_COUNT = "pref_multi_tunnel_count"
    const val PREF_AUTO_REPLENISH = "pref_multi_tunnel_auto_replenish"

    const val MIN_TUNNEL_COUNT = 2
    const val MAX_TUNNEL_COUNT = 3
    const val DEFAULT_STANDBY_CHECK_INTERVAL_MS = 25_000L

    fun chainTag(index: Int): String = "$CHAIN_TAG_PREFIX$index"
    fun transitTag(index: Int): String = "$TRANSIT_TAG_PREFIX$index"
}

/**
 * Настройки режима мульти-туннелирования.
 */
data class MultiTunnelConfig(
    val enabled: Boolean = false,
    val tunnelCount: Int = MultiTunnelConstants.MIN_TUNNEL_COUNT,
    val autoReplenish: Boolean = true,
    val standbyCheckIntervalMs: Long? = null
) {
    val effectiveTunnelCount: Int
        get() = tunnelCount.coerceIn(
            MultiTunnelConstants.MIN_TUNNEL_COUNT,
            MultiTunnelConstants.MAX_TUNNEL_COUNT
        )

    val standbyTargetCount: Int
        get() = (effectiveTunnelCount - 1).coerceAtLeast(1)
}
