package com.kiktor.v2whitelist.core.domain.multitunnel

import com.kiktor.v2whitelist.core.domain.failover.ServerSwitchCooldown
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class MultiTunnelCoordinatorTest {

    private class FakeBridge : MultiTunnelRuntimeBridge {
        val addedSlots = mutableListOf<Pair<Int, String>>()
        val removedOutbounds = mutableListOf<Pair<String, String>>()
        val balancerOverrides = mutableListOf<Pair<String, String>>()
        val probeResults = mutableMapOf<String, Long>()
        var failOverrideForTarget: String? = null

        override suspend fun addSlotOutbounds(slotIndex: Int, transitGuid: String): Boolean {
            addedSlots.add(slotIndex to transitGuid)
            return true
        }

        override suspend fun removeSlotOutbounds(chainTag: String, transitTag: String): Boolean {
            removedOutbounds.add(chainTag to transitTag)
            return true
        }

        override suspend fun overrideBalancerTarget(balancerTag: String, targetTag: String): Boolean {
            if (failOverrideForTarget == targetTag) return false
            balancerOverrides.add(balancerTag to targetTag)
            return true
        }

        override suspend fun probeSlotDelay(chainTag: String): Long {
            return probeResults[chainTag] ?: 120L
        }
    }

    private fun makeCandidateFinder(pool: List<Pair<String, String>>): StandbyCandidateFinder {
        return StandbyCandidateFinder { exclude ->
            pool.firstOrNull { (guid, _) -> !exclude.contains(guid) }
        }
    }

    @Test
    fun startWithTwoTunnelsFindsOneStandbyAndThreeFindsTwo() = runTest {
        val bgScope = TestScope(StandardTestDispatcher(testScheduler))
        val bridge = FakeBridge()
        val pool = listOf("g1" to "Transit 1", "g2" to "Transit 2", "g3" to "Transit 3")

        val coordinator2 = MultiTunnelCoordinator(bgScope, bridge, makeCandidateFinder(pool))
        coordinator2.start(MultiTunnelConfig(enabled = true, tunnelCount = 2), "g0", "Primary")
        runCurrent()

        val snap2 = coordinator2.snapshot.value
        assertTrue(snap2.isActive)
        assertEquals("g0", snap2.primarySlot?.serverGuid)
        assertEquals(1, snap2.readyStandbyCount)
        assertEquals("g1", snap2.standbySlots.first().serverGuid)
        assertEquals("chain-1", snap2.standbySlots.first().chainTag)
        coordinator2.stop()

        val bridge3 = FakeBridge()
        val coordinator3 = MultiTunnelCoordinator(bgScope, bridge3, makeCandidateFinder(pool))
        coordinator3.start(MultiTunnelConfig(enabled = true, tunnelCount = 3), "g0", "Primary")
        runCurrent()

        val snap3 = coordinator3.snapshot.value
        assertEquals(2, snap3.readyStandbyCount)
        assertEquals(listOf("g1", "g2"), snap3.standbySlots.map { it.serverGuid })
        coordinator3.stop()
    }

    @Test
    fun failoverSwitchesBalancerRemovesOldAndReplenishesWhenEnabled() = runTest {
        val bgScope = TestScope(StandardTestDispatcher(testScheduler))
        val bridge = FakeBridge()
        val pool = listOf("g1" to "Transit 1", "g2" to "Transit 2", "g3" to "Transit 3")
        val coordinator = MultiTunnelCoordinator(bgScope, bridge, makeCandidateFinder(pool))

        coordinator.start(
            MultiTunnelConfig(enabled = true, tunnelCount = 2, autoReplenish = true),
            "g0",
            "Primary"
        )
        runCurrent()

        val switched = coordinator.failoverToStandby("stall")
        runCurrent()

        assertNotNull(switched)
        assertEquals("g1", switched.serverGuid)
        assertEquals("chain-1", switched.chainTag)
        assertEquals(TunnelSlotStatus.PRIMARY, switched.status)

        assertTrue(bridge.balancerOverrides.contains("multi-tunnel" to "chain-1"))
        assertTrue(bridge.removedOutbounds.contains("chain-0" to "transit-0"))

        val snap = coordinator.snapshot.value
        assertEquals(1, snap.failoverCount)
        assertEquals("g1", snap.primarySlot?.serverGuid)
        assertEquals(1, snap.readyStandbyCount)
        assertEquals("g2", snap.standbySlots.first().serverGuid)
        assertEquals("chain-2", snap.standbySlots.first().chainTag)

        coordinator.stop()
    }

    @Test
    fun failoverDoesNotReplenishWhenAutoReplenishDisabled() = runTest {
        val bgScope = TestScope(StandardTestDispatcher(testScheduler))
        val bridge = FakeBridge()
        val pool = listOf("g1" to "Transit 1", "g2" to "Transit 2")
        val coordinator = MultiTunnelCoordinator(bgScope, bridge, makeCandidateFinder(pool))

        coordinator.start(
            MultiTunnelConfig(enabled = true, tunnelCount = 2, autoReplenish = false),
            "g0",
            "Primary"
        )
        runCurrent()
        assertEquals(1, coordinator.snapshot.value.readyStandbyCount)

        val switched = coordinator.failoverToStandby("timeout")
        runCurrent()

        assertNotNull(switched)
        assertEquals("g1", switched.serverGuid)
        assertEquals(0, coordinator.snapshot.value.readyStandbyCount)

        // Второй failover без резервов должен вернуть null
        assertNull(coordinator.failoverToStandby("timeout2"))
        coordinator.stop()
    }

    @Test
    fun healthCheckRemovesDeadStandbyAndReplenishes() = runTest {
        val bgScope = TestScope(StandardTestDispatcher(testScheduler))
        val bridge = FakeBridge()
        val pool = listOf("g1" to "Transit 1", "g2" to "Transit 2")
        val coordinator = MultiTunnelCoordinator(
            scope = bgScope,
            bridge = bridge,
            candidateFinder = makeCandidateFinder(pool),
            healthCheckIntervalMs = 10_000L
        )

        coordinator.start(
            MultiTunnelConfig(enabled = true, tunnelCount = 2, autoReplenish = true),
            "g0",
            "Primary"
        )
        runCurrent()
        assertEquals("g1", coordinator.snapshot.value.standbySlots.first().serverGuid)

        // Помечаем chain-1 мёртвым
        bridge.probeResults["chain-1"] = -1L
        advanceTimeBy(10_500L)
        runCurrent()

        assertTrue(bridge.removedOutbounds.contains("chain-1" to "transit-1"))
        val snap = coordinator.snapshot.value
        assertEquals(1, snap.readyStandbyCount)
        assertEquals("g2", snap.standbySlots.first().serverGuid)
        assertEquals("chain-2", snap.standbySlots.first().chainTag)

        coordinator.stop()
        assertFalse(coordinator.snapshot.value.isActive)
    }

    @Test
    fun cooldownPersistsAcrossCoordinatorRestartAndPreventsLooping() = runTest {
        val bgScope = TestScope(StandardTestDispatcher(testScheduler))
        val bridge = FakeBridge()
        var now = 1_000_000L
        val cooldown = ServerSwitchCooldown(clockMs = { now })
        val failedCallbacks = mutableListOf<String>()
        val pool = listOf("g1" to "Transit 1", "g2" to "Transit 2", "g3" to "Transit 3")
        val coordinator = MultiTunnelCoordinator(
            scope = bgScope,
            bridge = bridge,
            candidateFinder = makeCandidateFinder(pool),
            switchCooldown = cooldown,
            onSlotRemovedOnFailure = { guid, _ -> failedCallbacks.add(guid) }
        )

        coordinator.start(MultiTunnelConfig(enabled = true, tunnelCount = 2), "g0", "Primary")
        runCurrent()
        assertEquals("g1", coordinator.snapshot.value.standbySlots.first().serverGuid)

        // Failover с g0 на g1: g0 должен попасть в failure cooldown и callback
        val switched = coordinator.failoverToStandby("stall")
        runCurrent()
        assertEquals("g1", switched?.serverGuid)
        assertEquals(listOf("g0"), failedCallbacks)
        assertTrue(cooldown.activeCooldownGuids(now).contains("g0"))

        // Перезапуск координатора (например после рестарта ядра) НЕ должен сбрасывать cooldown
        coordinator.start(MultiTunnelConfig(enabled = true, tunnelCount = 2), "g2", "Transit 2")
        runCurrent()
        assertFalse(coordinator.snapshot.value.standbySlots.any { it.serverGuid == "g0" })
        coordinator.stop()
    }
}
