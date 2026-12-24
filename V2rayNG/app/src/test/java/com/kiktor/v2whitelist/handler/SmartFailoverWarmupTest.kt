package com.kiktor.v2whitelist.handler

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartFailoverWarmupTest {

    @Test
    fun ignoresWakeupDuringWarmupWhenNotKillswitch() {
        assertTrue(
            SmartFailoverManager.shouldIgnoreWakeupDuringWarmup(
                monitorStartedAtMs = 1_000L,
                nowElapsedMs = 2_900L,
                killswitchHold = false
            )
        )
        assertTrue(
            SmartFailoverManager.shouldIgnoreWakeupDuringWarmup(
                monitorStartedAtMs = 1_000L,
                nowElapsedMs = 10_999L,
                killswitchHold = false
            )
        )
    }

    @Test
    fun allowsWakeupAfterWarmupExpires() {
        assertFalse(
            SmartFailoverManager.shouldIgnoreWakeupDuringWarmup(
                monitorStartedAtMs = 1_000L,
                nowElapsedMs = 11_000L,
                killswitchHold = false
            )
        )
        assertFalse(
            SmartFailoverManager.shouldIgnoreWakeupDuringWarmup(
                monitorStartedAtMs = 1_000L,
                nowElapsedMs = 25_000L,
                killswitchHold = false
            )
        )
    }

    @Test
    fun allowsWakeupDuringKillswitchOrWhenMonitorNotStarted() {
        assertFalse(
            SmartFailoverManager.shouldIgnoreWakeupDuringWarmup(
                monitorStartedAtMs = 1_000L,
                nowElapsedMs = 1_500L,
                killswitchHold = true
            )
        )
        assertFalse(
            SmartFailoverManager.shouldIgnoreWakeupDuringWarmup(
                monitorStartedAtMs = 0L,
                nowElapsedMs = 1_500L,
                killswitchHold = false
            )
        )
    }

    @Test
    fun suppressesOnlyInitialCallbackForExistingPhysicalNetwork() {
        assertTrue(
            SmartFailoverManager.shouldSuppressInitialNetworkAvailable(
                networkHandle = 42L,
                initialHandle = 42L,
                skipInitial = true
            )
        )
        assertFalse(
            SmartFailoverManager.shouldSuppressInitialNetworkAvailable(
                networkHandle = 99L,
                initialHandle = 42L,
                skipInitial = true
            )
        )
        assertFalse(
            SmartFailoverManager.shouldSuppressInitialNetworkAvailable(
                networkHandle = 42L,
                initialHandle = 42L,
                skipInitial = false
            )
        )
        assertFalse(
            SmartFailoverManager.shouldSuppressInitialNetworkAvailable(
                networkHandle = 42L,
                initialHandle = null,
                skipInitial = true
            )
        )
    }
}
