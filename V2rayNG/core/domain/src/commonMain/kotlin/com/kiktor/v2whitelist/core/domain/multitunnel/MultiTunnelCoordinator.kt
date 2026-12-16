package com.kiktor.v2whitelist.core.domain.multitunnel

import com.kiktor.v2whitelist.core.domain.failover.ServerSwitchCooldown
import com.kiktor.v2whitelist.core.model.logger.GeekModeLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Кроссплатформенный координатор Hot-Standby мульти-туннелирования.
 *
 * Держит 1 активный и 1–2 горячих резервных слота (`chain-0..N`),
 * мгновенно переключает балансер при сбое и опционально добирает новый резерв в фоне.
 */
class MultiTunnelCoordinator(
    private val scope: CoroutineScope,
    private val bridge: MultiTunnelRuntimeBridge,
    private val candidateFinder: StandbyCandidateFinder,
    private val healthCheckIntervalMs: Long = MultiTunnelConstants.DEFAULT_STANDBY_CHECK_INTERVAL_MS,
    private val switchCooldown: ServerSwitchCooldown = ServerSwitchCooldown(),
    private val onSlotRemovedOnFailure: ((guid: String, remarks: String) -> Unit)? = null
) {
    private val mutex = Mutex()
    private val _snapshot = MutableStateFlow(MultiTunnelSnapshot())
    val snapshot: StateFlow<MultiTunnelSnapshot> = _snapshot.asStateFlow()

    private var replenishJob: Job? = null
    private var healthJob: Job? = null
    private var sessionGeneration: Long = 0L
    private var nextSlotIndex: Int = 1

    /**
     * Запускает мульти-туннельный пул поверх уже подключённого слота `0`.
     */
    suspend fun start(
        config: MultiTunnelConfig,
        primaryGuid: String,
        primaryRemarks: String
    ) {
        if (!config.enabled) {
            stop()
            return
        }

        val generation = mutex.withLock {
            cancelBackgroundJobsLocked()
            sessionGeneration += 1L
            nextSlotIndex = 1

            val primarySlot = TunnelSlot(
                slotIndex = 0,
                serverGuid = primaryGuid,
                serverRemarks = primaryRemarks,
                chainTag = MultiTunnelConstants.chainTag(0),
                transitTag = MultiTunnelConstants.transitTag(0),
                status = TunnelSlotStatus.PRIMARY
            )
            _snapshot.value = MultiTunnelSnapshot(
                isActive = true,
                config = config,
                slots = listOf(primarySlot),
                isSearchingStandby = false,
                failoverCount = 0
            )
            sessionGeneration
        }

        val pinned = bridge.overrideBalancerTarget(
            MultiTunnelConstants.BALANCER_TAG,
            MultiTunnelConstants.chainTag(0)
        )
        if (!pinned) {
            GeekModeLogger.log("MultiTunnel", "Failed to pin balancer to chain-0, aborting pool start")
            stop()
            return
        }
        GeekModeLogger.log(
            "MultiTunnel",
            "Started hot-standby pool: target=${config.effectiveTunnelCount}, autoReplenish=${config.autoReplenish}, primary=$primaryRemarks"
        )

        triggerReplenish(generation)
        startStandbyHealthLoop(generation)
    }

    /**
     * Атомарно переключает балансер на лучший доступный резервный слот.
     * Возвращает новый активный слот или `null`, если живых резервов нет.
     */
    suspend fun failoverToStandby(reason: String = ""): TunnelSlot? {
        while (true) {
            var emptyStandbySearching: Boolean? = null
            val selection = mutex.withLock {
                val snap = _snapshot.value
                if (!snap.isActive) return@withLock null
                val primary = snap.primarySlot
                val candidate = snap.standbySlots
                    .sortedWith(compareBy<TunnelSlot> {
                        if (it.lastDelayMs > 0L) 0 else 1
                    }.thenBy { it.lastDelayMs }.thenBy { it.slotIndex })
                    .firstOrNull()
                if (candidate == null) {
                    emptyStandbySearching = snap.isSearchingStandby
                    return@withLock null
                }
                Triple(sessionGeneration, primary, candidate)
            }
            if (selection == null) {
                emptyStandbySearching?.let { searching ->
                    GeekModeLogger.log(
                        "MultiTunnel",
                        "Instant failover unavailable (${reason.ifBlank { "auto" }}): no ready standby slots (searching=$searching)"
                    )
                }
                return null
            }

            val (generation, oldPrimary, candidate) = selection
            val switched = bridge.overrideBalancerTarget(
                MultiTunnelConstants.BALANCER_TAG,
                candidate.chainTag
            )

            if (!switched) {
                mutex.withLock {
                    if (sessionGeneration != generation || !_snapshot.value.isActive) return null
                    val updatedSlots = _snapshot.value.slots.map { slot ->
                        if (slot.slotIndex == candidate.slotIndex) {
                            slot.copy(status = TunnelSlotStatus.FAILED)
                        } else {
                            slot
                        }
                    }
                    _snapshot.value = _snapshot.value.copy(slots = updatedSlots)
                }
                switchCooldown.markFailure(candidate.serverGuid)
                onSlotRemovedOnFailure?.invoke(candidate.serverGuid, candidate.serverRemarks)
                continue
            }

            val isManualSwitch = reason.equals("manual_switch", ignoreCase = true) ||
                reason.equals("switch", ignoreCase = true)
            if (oldPrimary != null) {
                if (isManualSwitch) {
                    switchCooldown.markManualSwitch(oldPrimary.serverGuid)
                } else {
                    switchCooldown.markFailure(oldPrimary.serverGuid)
                    onSlotRemovedOnFailure?.invoke(oldPrimary.serverGuid, oldPrimary.serverRemarks)
                }
            }

            val newPrimary = candidate.copy(status = TunnelSlotStatus.PRIMARY)
            var shouldReplenish = false
            mutex.withLock {
                if (sessionGeneration != generation || !_snapshot.value.isActive) return null
                val snap = _snapshot.value
                val remaining = snap.slots
                    .filter { it.slotIndex != oldPrimary?.slotIndex && it.status != TunnelSlotStatus.FAILED }
                    .map { slot ->
                        if (slot.slotIndex == candidate.slotIndex) newPrimary else slot
                    }
                _snapshot.value = snap.copy(
                    slots = remaining,
                    failoverCount = snap.failoverCount + 1
                )
                shouldReplenish = snap.config.autoReplenish
            }

            GeekModeLogger.log(
                "MultiTunnel",
                "Instant failover (${reason.ifBlank { "auto" }}): ${oldPrimary?.chainTag ?: "none"} -> ${newPrimary.chainTag} (${newPrimary.serverRemarks})"
            )

            if (oldPrimary != null) {
                scope.launch {
                    runCatching {
                        bridge.removeSlotOutbounds(oldPrimary.chainTag, oldPrimary.transitTag)
                    }
                }
            }

            if (shouldReplenish) {
                triggerReplenish(generation)
            }
            return newPrimary
        }
    }

    /**
     * Принудительно запускает добор резервных туннелей, если их меньше целевого количества.
     */
    suspend fun replenishStandbySlots() {
        val generation = mutex.withLock {
            if (!_snapshot.value.isActive) return
            sessionGeneration
        }
        runReplenishInternal(generation)
    }

    /**
     * Останавливает координатор и сбрасывает состояние слотов.
     */
    suspend fun stop() {
        mutex.withLock {
            cancelBackgroundJobsLocked()
            sessionGeneration += 1L
            _snapshot.value = MultiTunnelSnapshot()
        }
    }

    private fun cancelBackgroundJobsLocked() {
        replenishJob?.cancel()
        replenishJob = null
        healthJob?.cancel()
        healthJob = null
    }

    private fun triggerReplenish(generation: Long) {
        val existingActive = replenishJob?.isActive == true
        if (existingActive) return
        replenishJob = scope.launch {
            runReplenishInternal(generation)
        }
    }

    private suspend fun runReplenishInternal(generation: Long) {
        mutex.withLock {
            if (sessionGeneration != generation || !_snapshot.value.isActive) return
            _snapshot.value = _snapshot.value.copy(isSearchingStandby = true)
        }

        try {
            while (true) {
                val (targetNeeded, currentStandby, excludeGuids) = mutex.withLock {
                    val snap = _snapshot.value
                    if (sessionGeneration != generation || !snap.isActive) {
                        return
                    }
                    val excludes = buildSet {
                        snap.slots.forEach { add(it.serverGuid) }
                        addAll(switchCooldown.activeCooldownGuids())
                    }
                    Triple(snap.config.standbyTargetCount, snap.readyStandbyCount, excludes)
                }

                if (currentStandby >= targetNeeded) break

                val candidate = runCatching {
                    candidateFinder.findStandbyServer(excludeGuids)
                }.getOrNull()
                if (candidate == null) {
                    GeekModeLogger.log("MultiTunnel", "Standby search finished: no working candidate found, will retry later")
                    break
                }

                val (guid, remarks) = candidate
                val slotIndex = mutex.withLock {
                    if (sessionGeneration != generation || !_snapshot.value.isActive) return
                    nextSlotIndex++
                }

                val added = runCatching {
                    bridge.addSlotOutbounds(slotIndex, guid)
                }.getOrDefault(false)

                if (!added) {
                    switchCooldown.markFailure(guid)
                    onSlotRemovedOnFailure?.invoke(guid, remarks)
                    GeekModeLogger.log("MultiTunnel", "Failed to add standby slot-$slotIndex for $remarks")
                    continue
                }

                val stillValid = mutex.withLock {
                    val snap = _snapshot.value
                    if (sessionGeneration != generation || !snap.isActive) {
                        false
                    } else {
                        val newSlot = TunnelSlot(
                            slotIndex = slotIndex,
                            serverGuid = guid,
                            serverRemarks = remarks,
                            chainTag = MultiTunnelConstants.chainTag(slotIndex),
                            transitTag = MultiTunnelConstants.transitTag(slotIndex),
                            status = TunnelSlotStatus.STANDBY
                        )
                        _snapshot.value = snap.copy(slots = snap.slots + newSlot)
                        true
                    }
                }

                if (!stillValid) {
                    runCatching {
                        bridge.removeSlotOutbounds(
                            MultiTunnelConstants.chainTag(slotIndex),
                            MultiTunnelConstants.transitTag(slotIndex)
                        )
                    }
                    return
                }

                GeekModeLogger.log(
                    "MultiTunnel",
                    "Standby slot ready: ${MultiTunnelConstants.chainTag(slotIndex)} ($remarks)"
                )
            }
        } finally {
            mutex.withLock {
                if (sessionGeneration == generation && _snapshot.value.isActive) {
                    _snapshot.value = _snapshot.value.copy(isSearchingStandby = false)
                }
            }
        }
    }

    private fun startStandbyHealthLoop(generation: Long) {
        healthJob?.cancel()
        healthJob = scope.launch {
            while (isActive) {
                val intervalMs = (_snapshot.value.config.standbyCheckIntervalMs
                    ?.takeIf { it > 0L } ?: healthCheckIntervalMs).coerceAtLeast(1_000L)
                delay(intervalMs)
                val standbys = mutex.withLock {
                    val snap = _snapshot.value
                    if (sessionGeneration != generation || !snap.isActive) return@launch
                    snap.standbySlots
                }

                var removedAny = false
                for (slot in standbys) {
                    if (!isActive) return@launch
                    val delayMs = runCatching { bridge.probeSlotDelay(slot.chainTag) }.getOrDefault(-1L)
                    if (delayMs > 0L) {
                        mutex.withLock {
                            if (sessionGeneration != generation || !_snapshot.value.isActive) return@launch
                            val updated = _snapshot.value.slots.map {
                                if (it.slotIndex == slot.slotIndex) it.copy(lastDelayMs = delayMs) else it
                            }
                            _snapshot.value = _snapshot.value.copy(slots = updated)
                        }
                    } else {
                        GeekModeLogger.log(
                            "MultiTunnel",
                            "Standby health check failed for ${slot.chainTag} (${slot.serverRemarks}), removing"
                        )
                        runCatching { bridge.removeSlotOutbounds(slot.chainTag, slot.transitTag) }
                        switchCooldown.markFailure(slot.serverGuid)
                        onSlotRemovedOnFailure?.invoke(slot.serverGuid, slot.serverRemarks)
                        mutex.withLock {
                            if (sessionGeneration != generation || !_snapshot.value.isActive) return@launch
                            val updated = _snapshot.value.slots.filterNot { it.slotIndex == slot.slotIndex }
                            _snapshot.value = _snapshot.value.copy(slots = updated)
                        }
                        removedAny = true
                    }
                }

                val shouldReplenish = mutex.withLock {
                    val snap = _snapshot.value
                    sessionGeneration == generation &&
                        snap.isActive &&
                        snap.config.autoReplenish &&
                        (removedAny || snap.readyStandbyCount < snap.config.standbyTargetCount)
                }
                if (shouldReplenish) {
                    triggerReplenish(generation)
                }
            }
        }
    }
}
