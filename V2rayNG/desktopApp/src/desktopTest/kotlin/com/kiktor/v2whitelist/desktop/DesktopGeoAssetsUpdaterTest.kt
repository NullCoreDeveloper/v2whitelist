package com.kiktor.v2whitelist.desktop

import com.kiktor.v2whitelist.desktop.engine.DesktopGeoAssetsUpdater
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DesktopGeoAssetsUpdaterTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun testIsUpdateDueRespectsIntervalAndDisabled() {
        val dayMs = 24L * 60L * 60L * 1000L
        val now = 1_750_000_000_000L

        assertFalse(DesktopGeoAssetsUpdater.isUpdateDue(intervalDays = 0, lastUpdatedMs = 0L, nowMs = now))
        assertTrue(DesktopGeoAssetsUpdater.isUpdateDue(intervalDays = 7, lastUpdatedMs = 0L, nowMs = now))
        assertFalse(DesktopGeoAssetsUpdater.isUpdateDue(intervalDays = 7, lastUpdatedMs = now - 3 * dayMs, nowMs = now))
        assertTrue(DesktopGeoAssetsUpdater.isUpdateDue(intervalDays = 7, lastUpdatedMs = now - 8 * dayMs, nowMs = now))
    }

    @Test
    fun testIsValidGeoFileRejectsHtmlAndSmallFiles() {
        val smallFile = tempFolder.newFile("small.dat")
        smallFile.writeBytes(ByteArray(1024))
        assertFalse(DesktopGeoAssetsUpdater.isValidGeoFile(smallFile))

        val htmlFile = tempFolder.newFile("blocked.dat")
        val html = "<!DOCTYPE html><html><body>Access denied</body></html>" + " ".repeat(120_000)
        htmlFile.writeText(html)
        assertFalse(DesktopGeoAssetsUpdater.isValidGeoFile(htmlFile))

        val validFile = tempFolder.newFile("valid.dat")
        validFile.writeBytes(ByteArray(120_000) { 0x0A })
        assertTrue(DesktopGeoAssetsUpdater.isValidGeoFile(validFile))
    }

    @Test
    fun testMaxSizeLimitAndSourceNormalization() {
        assertEquals(256L * 1024 * 1024, DesktopGeoAssetsUpdater.MAX_GEO_FILE_BYTES)
        assertEquals("runetfreedom/russia-v2ray-rules-dat", DesktopGeoAssetsUpdater.DEFAULT_GEO_SOURCE)
        assertEquals(
            "runetfreedom/russia-v2ray-rules-dat",
            DesktopGeoAssetsUpdater.normalizeSource("unknown/repo")
        )
        assertEquals(
            "runetfreedom/russia-v2ray-rules-dat",
            DesktopGeoAssetsUpdater.normalizeSource("   ")
        )
        assertEquals(
            "Loyalsoldier/v2ray-rules-dat",
            DesktopGeoAssetsUpdater.normalizeSource("  Loyalsoldier/v2ray-rules-dat  ")
        )
        assertEquals(
            "https://github.com/Loyalsoldier/v2ray-rules-dat/releases/latest/download/geosite.dat",
            DesktopGeoAssetsUpdater.buildDownloadUrl("Loyalsoldier/v2ray-rules-dat", "geosite.dat")
        )
        assertEquals(
            "https://github.com/runetfreedom/russia-v2ray-rules-dat/releases/latest/download/geoip.dat",
            DesktopGeoAssetsUpdater.buildDownloadUrl(null, "geoip.dat")
        )
    }
}
