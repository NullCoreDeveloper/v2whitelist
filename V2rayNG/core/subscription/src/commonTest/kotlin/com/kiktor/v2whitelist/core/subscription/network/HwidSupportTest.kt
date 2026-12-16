package com.kiktor.v2whitelist.core.subscription.network

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HwidSupportTest {

    @Test
    fun `generateHwid produces 32 lowercase hex chars and validates properly`() {
        val bytes = ByteArray(16) { it.toByte() }
        val hwid = HwidSupport.generateHwid(bytes)
        assertEquals("000102030405060708090a0b0c0d0e0f", hwid)
        assertTrue(HwidSupport.isValidHwid(hwid))
        assertTrue(HwidSupport.isValidHwid(hwid.uppercase()))
        assertFalse(HwidSupport.isValidHwid("short"))
        assertFalse(HwidSupport.isValidHwid("zzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzz"))
    }

    @Test
    fun `buildHeaders builds all x-hwid headers`() {
        val headers = HwidSupport.buildHeaders(
            DeviceHwidInfo(
                hwid = "00112233445566778899AABBCCDDEEFF",
                deviceOs = "android",
                verOs = "14",
                deviceModel = "Pixel 8"
            )
        )
        assertEquals(
            mapOf(
                "x-hwid" to "00112233445566778899aabbccddeeff",
                "x-device-os" to "android",
                "x-ver-os" to "14",
                "x-device-model" to "Pixel 8"
            ),
            headers
        )
    }

    @Test
    fun `detectResponseError handles case-insensitive headers and ignores false`() {
        assertEquals(
            HwidResponseError.MAX_DEVICES_REACHED,
            HwidSupport.detectResponseError(mapOf("X-HWID-Max-Devices-Reached" to "true"))
        )
        assertEquals(
            HwidResponseError.MAX_DEVICES_REACHED,
            HwidSupport.detectResponseError(mapOf("x-hwid-max-devices-reached" to ""))
        )
        assertEquals(
            HwidResponseError.NOT_SUPPORTED,
            HwidSupport.detectResponseError(mapOf("X-Hwid-Not-Supported" to "1"))
        )
        assertNull(
            HwidSupport.detectResponseError(mapOf("x-hwid-max-devices-reached" to "false"))
        )
        assertNull(
            HwidSupport.detectResponseError(
                mapOf(
                    HwidSupport.HEADER_RESP_MAX_DEVICES to null,
                    HwidSupport.HEADER_RESP_NOT_SUPPORTED to null
                )
            )
        )
        assertNull(
            HwidSupport.detectResponseError(mapOf("content-type" to "text/plain"))
        )
    }
}
