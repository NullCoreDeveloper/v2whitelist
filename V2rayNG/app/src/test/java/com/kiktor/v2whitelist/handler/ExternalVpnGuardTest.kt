package com.kiktor.v2whitelist.handler

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExternalVpnGuardTest {

    @Test
    fun `same IP directly and via VPN is blocked`() {
        assertFalse(ExternalVpnGuard.evaluateDecision("1.2.3.4", "1.2.3.4"))
        assertFalse(ExternalVpnGuard.evaluateDecision(" 2001:DB8::1\n", "2001:db8::1"))
    }

    @Test
    fun `different IPs allow external VPN`() {
        assertTrue(ExternalVpnGuard.evaluateDecision("1.2.3.4", "5.6.7.8"))
        assertTrue(ExternalVpnGuard.evaluateDecision("2001:db8::1", "2001:db8::2"))
    }

    @Test
    fun `direct failure with valid VPN IP allows external VPN`() {
        assertTrue(ExternalVpnGuard.evaluateDecision(null, "5.6.7.8"))
        assertTrue(ExternalVpnGuard.evaluateDecision("", "5.6.7.8"))
        assertTrue(ExternalVpnGuard.evaluateDecision("error html", "5.6.7.8"))
    }

    @Test
    fun `missing or invalid VPN IP is always blocked`() {
        assertFalse(ExternalVpnGuard.evaluateDecision("1.2.3.4", null))
        assertFalse(ExternalVpnGuard.evaluateDecision(null, null))
        assertFalse(ExternalVpnGuard.evaluateDecision("1.2.3.4", "not-an-ip"))
    }

    @Test
    fun `normalizeIp strips whitespace and rejects non-IP text`() {
        assertEquals("8.8.8.8", ExternalVpnGuard.normalizeIp("  8.8.8.8\n"))
        assertEquals("2001:db8::a", ExternalVpnGuard.normalizeIp("2001:DB8::A"))
        assertNull(ExternalVpnGuard.normalizeIp("<html>blocked</html>"))
        assertNull(ExternalVpnGuard.normalizeIp(""))
    }
}
