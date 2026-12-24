package com.kiktor.v2whitelist.core.subscription.network

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SubscriptionErrorClassifierTest {

    @Test
    fun classifiesHttpErrors() {
        val code403 = SubscriptionErrorClassifier.classify(IllegalStateException("HTTP error: 403 Forbidden"))
        val code502 = SubscriptionErrorClassifier.classify(IllegalStateException("HTTP error: 502"))
        val code429 = SubscriptionErrorClassifier.classify(IllegalStateException("HTTP error: 429 Too Many Requests"))

        assertEquals("http_403", code403)
        assertEquals("http_502", code502)
        assertEquals("http_429", code429)
        assertEquals(403, SubscriptionErrorClassifier.extractHttpCode(code403))

        assertFalse(SubscriptionErrorClassifier.isRetryableCode(code403))
        assertTrue(SubscriptionErrorClassifier.isRetryableCode(code502))
        assertTrue(SubscriptionErrorClassifier.isRetryableCode(code429))
    }

    @Test
    fun classifiesTimeoutAndNetworkErrors() {
        assertEquals(
            SubscriptionErrorClassifier.TIMEOUT,
            SubscriptionErrorClassifier.classify(IllegalStateException("Connect timeout has expired"))
        )
        assertEquals(
            SubscriptionErrorClassifier.NO_NETWORK,
            SubscriptionErrorClassifier.classify(IllegalStateException("UnresolvedAddressException: host"))
        )
        assertTrue(SubscriptionErrorClassifier.isRetryableCode(SubscriptionErrorClassifier.ZERO_NODES))
        assertTrue(SubscriptionErrorClassifier.isRetryableCode(SubscriptionErrorClassifier.TIMEOUT))
        assertTrue(SubscriptionErrorClassifier.isRetryableCode(SubscriptionErrorClassifier.NO_NETWORK))
    }

    @Test
    fun hwidAndSecurityErrorsAreNotRetryable() {
        assertEquals(
            SubscriptionErrorClassifier.HWID_MAX_DEVICES,
            SubscriptionErrorClassifier.classifyHwid(HwidResponseError.MAX_DEVICES_REACHED)
        )
        assertFalse(SubscriptionErrorClassifier.isRetryableCode(SubscriptionErrorClassifier.HWID_MAX_DEVICES))
        assertFalse(SubscriptionErrorClassifier.isRetryableCode(SubscriptionErrorClassifier.HWID_NOT_SUPPORTED))
        assertFalse(SubscriptionErrorClassifier.isRetryableCode(SubscriptionErrorClassifier.BLOCKED_URL))
        assertFalse(SubscriptionErrorClassifier.isRetryableCode(SubscriptionErrorClassifier.RESPONSE_TOO_LARGE))
    }
}
