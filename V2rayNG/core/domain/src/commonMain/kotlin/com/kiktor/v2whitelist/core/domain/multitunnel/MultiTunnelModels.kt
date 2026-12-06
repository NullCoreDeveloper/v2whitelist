package com.kiktor.v2whitelist.core.domain.multitunnel

/**
 * Состояние отдельного слота в пуле мульти-туннелирования.
 */
enum class TunnelSlotStatus {
    PRIMARY,
    STANDBY,
    SEARCHING,
    FAILED
}

/**
 * Слот туннельной цепочки (`transit-N` -> `chain-N`).
 */
data class TunnelSlot(
    val slotIndex: Int,
    val serverGuid: String,
    val serverRemarks: String,
    val chainTag: String,
    val transitTag: String,
    val status: TunnelSlotStatus,
    val lastDelayMs: Long = -1L
)

/**
 * Снимок текущего состояния координатора мульти-туннелей.
 */
data class MultiTunnelSnapshot(
    val isActive: Boolean = false,
    val config: MultiTunnelConfig = MultiTunnelConfig(),
    val slots: List<TunnelSlot> = emptyList(),
    val isSearchingStandby: Boolean = false,
    val failoverCount: Int = 0
) {
    val primarySlot: TunnelSlot?
        get() = slots.firstOrNull { it.status == TunnelSlotStatus.PRIMARY }

    val standbySlots: List<TunnelSlot>
        get() = slots.filter { it.status == TunnelSlotStatus.STANDBY }

    val readyStandbyCount: Int
        get() = standbySlots.size
}

/**
 * Платформенный мост управления живым экземпляром Xray.
 */
interface MultiTunnelRuntimeBridge {
    /**
     * Добавляет пару outbound-ов (`transit-<slotIndex>`, `chain-<slotIndex>`) в работающий Xray.
     */
    suspend fun addSlotOutbounds(slotIndex: Int, transitGuid: String): Boolean

    /**
     * Удаляет пару outbound-ов слота из работающего Xray.
     */
    suspend fun removeSlotOutbounds(chainTag: String, transitTag: String): Boolean

    /**
     * Мгновенно переключает активную цель балансера.
     */
    suspend fun overrideBalancerTarget(balancerTag: String, targetTag: String): Boolean

    /**
     * Проверяет живость резервного слота (возвращает > 0 при успехе, <= 0 при отказе).
     */
    suspend fun probeSlotDelay(chainTag: String): Long
}

/**
 * Поставщик резервных транзитных серверов по текущим фильтрам пользователя.
 */
fun interface StandbyCandidateFinder {
    /**
     * Возвращает пару `(guid, remarks)` подходящего рабочего транзитного сервера или `null`.
     */
    suspend fun findStandbyServer(excludeGuids: Set<String>): Pair<String, String>?
}
