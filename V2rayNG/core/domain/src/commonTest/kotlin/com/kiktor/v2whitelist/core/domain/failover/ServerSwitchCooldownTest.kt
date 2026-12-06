package com.kiktor.v2whitelist.core.domain.failover

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ServerSwitchCooldownTest {

    @Test
    fun partitionWithFallback_excludesCooledAndOrdersFallbackByOldestExpiry() = runTest {
        var now = 1_000_000L
        val cooldown = ServerSwitchCooldown(clockMs = { now })

        // g1 упал раньше (истечёт раньше), g2 ушёл в ручную смену позже
        cooldown.markFailure("g1", ttlMs = 180_000L) // until 1_180_000
        now += 10_000L
        cooldown.markManualSwitch("g2", ttlMs = 90_000L) // until 1_100_000 (истечёт раньше g1)

        val candidates = listOf("g1", "g2", "g3", "g4")
        val (fresh, cooled) = cooldown.partitionWithFallback(
            candidates = candidates,
            guidSelector = { it },
            hardExcludeGuids = setOf("g4")
        )

        assertEquals(listOf("g3"), fresh)
        // g2 истекает в 1_100_000, g1 в 1_180_000 -> g2 должен идти раньше g1 в fallback
        assertEquals(listOf("g2", "g1"), cooled)

        // После истечения manual cooldown (now > 1_100_000), g2 снова становится fresh
        now = 1_105_000L
        val (freshAfter, cooledAfter) = cooldown.partitionWithFallback(
            candidates = candidates,
            guidSelector = { it },
            hardExcludeGuids = setOf("g4")
        )
        assertEquals(listOf("g2", "g3"), freshAfter)
        assertEquals(listOf("g1"), cooledAfter)
    }

    @Test
    fun markManualSwitch_doesNotShortenActiveFailureCooldown() = runTest {
        var now = 500_000L
        val cooldown = ServerSwitchCooldown(clockMs = { now })

        cooldown.markFailure("g1", ttlMs = 180_000L)
        cooldown.markManualSwitch("g1", ttlMs = 90_000L)

        now += 100_000L
        assertTrue(cooldown.activeCooldownGuids().contains("g1"))
    }

    @Test
    fun snapshotEncodeDecodeRoundTrip() {
        val original = mapOf("guid-a" to 123456L, "guid-b" to 789012L)
        val encoded = ServerSwitchCooldown.encodeSnapshot(original)
        val decoded = ServerSwitchCooldown.decodeSnapshot(encoded)
        assertEquals(original, decoded)
    }
}
