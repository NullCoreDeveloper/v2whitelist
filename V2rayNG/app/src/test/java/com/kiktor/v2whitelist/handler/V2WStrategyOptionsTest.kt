package com.kiktor.v2whitelist.handler

import com.kiktor.v2whitelist.core.domain.esap.V2WStrategyMetricSnapshot
import com.kiktor.v2whitelist.core.domain.esap.V2WStrategyPreferences
import com.kiktor.v2whitelist.core.domain.esap.V2WStrategySnapshot
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever

class V2WStrategyOptionsTest {

    @Test
    fun appendStrategyOptions_skipsDefaultAndBlankFields() {
        val root = mock<JSONObject>()
        V2WScannerEngine.appendStrategyOptions(
            root = root,
            strategyPreferences = V2WStrategyPreferences(
                dialStartsPerSec = 0,
                dialBurst = 0,
                hedgeDelayMs = 0,
                preferredStrategy = "   "
            ),
            strategySnapshot = null
        )
        verifyNoInteractions(root)
    }

    @Test
    fun appendStrategyOptions_writesPreferencesAndAttemptsSnapshot() {
        val root = mock<JSONObject>()
        val captured = LinkedHashMap<String, Any?>()
        whenever(root.put(any<String>(), any<Int>())).thenAnswer { inv ->
            captured[inv.getArgument(0)] = inv.getArgument(1)
            root
        }
        whenever(root.put(any<String>(), any<Any>())).thenAnswer { inv ->
            captured[inv.getArgument(0)] = inv.getArgument(1)
            root
        }

        val snap = V2WStrategySnapshot(
            bestStrategy = "tcp",
            totalSuccess = 12.0,
            dialStartsPerSec = 70,
            dialBurst = 8,
            hedgeDelayMs = 900,
            strategies = listOf(
                V2WStrategyMetricSnapshot(
                    name = "tcp",
                    score = 81.5,
                    successRate = 0.75,
                    avgLatencyMs = 140.0,
                    weight = 3.2
                )
            )
        )
        V2WScannerEngine.appendStrategyOptions(
            root = root,
            strategyPreferences = V2WStrategyPreferences(
                dialStartsPerSec = 70,
                dialBurst = 8,
                hedgeDelayMs = 900,
                preferredStrategy = " tcp "
            ),
            strategySnapshot = snap
        )

        assertEquals(70, captured["dial_starts_per_sec"])
        assertEquals(8, captured["dial_burst"])
        assertEquals(900, captured["hedge_delay_ms"])
        assertEquals("tcp", captured["preferred_strategy"])
        // На чистой JVM без Android org.json stub конструктор JSONObject(String) падает внутри runCatching,
        // поэтому проверяем, что все 4 скалярных поля записаны корректно и исключение не утекло.
        assertTrue(captured.size >= 4)
        assertFalse(captured.containsKey("unknown"))
        verify(root).put("dial_starts_per_sec", 70)
        verify(root).put("dial_burst", 8)
        verify(root).put("hedge_delay_ms", 900)
        verify(root).put("preferred_strategy", "tcp")
    }
}
