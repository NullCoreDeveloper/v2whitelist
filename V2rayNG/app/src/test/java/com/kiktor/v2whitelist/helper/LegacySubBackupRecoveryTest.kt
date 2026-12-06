package com.kiktor.v2whitelist.helper

import com.kiktor.v2whitelist.core.subscription.defaults.DefaultSubscriptions
import com.kiktor.v2whitelist.core.subscription.model.CustomSubData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LegacySubBackupRecoveryTest {

    @Test
    fun `parseCustomSubArray recovers obfuscated R8 fields and drops broken blank entries`() {
        val sampleDefault = DefaultSubscriptions.PREPOPULATED_SUBS.first()
        val sampleMirror = sampleDefault.url.split("|").first()

        // Сымитированный JSON из старой R8-минифицированной release-сборки (поля a, b, c...)
        val obfuscatedJson = """
            [
              {
                "a": "${sampleDefault.id}",
                "b": "${sampleDefault.name}",
                "c": "$sampleMirror",
                "d": "",
                "e": "(?i)#([A-Za-z]+)",
                "f": false,
                "g": 1765000000000,
                "i": false,
                "j": ["WHITELIST"]
              },
              {
                "a": "1733556677889",
                "b": "Custom Friend",
                "c": "https://friend.example.org/sub",
                "f": true,
                "g": 1765111000000,
                "i": true,
                "j": ["BLACKLIST"]
              },
              {},
              {"id": "", "name": "", "url": ""}
            ]
        """.trimIndent()

        val result = LegacySubBackupRecovery.parseCustomSubArray(obfuscatedJson)

        assertTrue(result.modifiedOrSanitized)
        assertEquals(2, result.items.size)

        val recoveredDefault = result.items[0]
        assertEquals(sampleDefault.id, recoveredDefault.id)
        assertEquals(sampleDefault.name, recoveredDefault.name)
        assertEquals(sampleMirror, recoveredDefault.url)
        assertFalse(recoveredDefault.enabled)
        assertEquals(0L, recoveredDefault.lastUpdated)
        assertEquals(listOf(CustomSubData.SCENARIO_WHITELIST), recoveredDefault.targetScenarios)

        val recoveredManual = result.items[1]
        assertEquals("1733556677889", recoveredManual.id)
        assertEquals("Custom Friend", recoveredManual.name)
        assertEquals("https://friend.example.org/sub", recoveredManual.url)
        assertTrue(recoveredManual.enabled)
        assertEquals(1765111000000L, recoveredManual.lastUpdated)
        assertTrue(recoveredManual.lastUpdateFailed)
        assertEquals(listOf(CustomSubData.SCENARIO_BLACKLIST), recoveredManual.targetScenarios)
    }

    @Test
    fun `parseCustomSubArray deduplicates entries with overlapping mirror URLs`() {
        val json = """
            [
              {
                "id": "1700001",
                "name": "Primary",
                "url": "https://m1.example.com/wl|https://m2.example.com/wl",
                "enabled": true
              },
              {
                "id": "1700002",
                "name": "Duplicate Mirror",
                "url": "https://m1.example.com/wl/",
                "enabled": true
              }
            ]
        """.trimIndent()

        val result = LegacySubBackupRecovery.parseCustomSubArray(json)

        assertTrue(result.modifiedOrSanitized)
        assertEquals(1, result.items.size)
        assertEquals("1700001", result.items.first().id)
    }

    @Test
    fun `parseBackupDataFromJson recovers obfuscated customSubscriptions and SubscriptionCache`() {
        val rawBackupJson = """
            {
              "version": 2,
              "settings": {
                "pref_custom_sub_urls": "[{\"a\":\"1733000111\",\"b\":\"Old Backup Sub\",\"c\":\"https://old.example.net/sub\",\"f\":true,\"j\":[\"WHITELIST\"]}]"
              },
              "subscriptions": [
                {
                  "a": "custom_sub_1733000111",
                  "b": {
                    "remarks": "Old Backup Sub",
                    "url": "https://old.example.net/sub",
                    "enabled": true,
                    "lastUpdated": 1765000000000
                  }
                }
              ],
              "customSubscriptions": [
                {
                  "a": "1733000111",
                  "b": "Old Backup Sub",
                  "c": "https://old.example.net/sub",
                  "f": true,
                  "j": ["WHITELIST"]
                },
                {}
              ]
            }
        """.trimIndent()

        val backupData = LegacySubBackupRecovery.parseBackupDataFromJson(rawBackupJson)

        assertNotNull(backupData)
        val recoveredCustom = backupData!!.customSubscriptions
        assertNotNull(recoveredCustom)
        assertEquals(1, recoveredCustom!!.size)
        assertEquals("Old Backup Sub", recoveredCustom.first().name)
        assertEquals("https://old.example.net/sub", recoveredCustom.first().url)

        val recoveredSubs = backupData.subscriptions
        assertNotNull(recoveredSubs)
        assertEquals(1, recoveredSubs!!.size)
        assertEquals("custom_sub_1733000111", recoveredSubs.first().guid)
        assertEquals("https://old.example.net/sub", recoveredSubs.first().subscription.url)
    }
}
