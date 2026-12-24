package com.kiktor.v2whitelist.core.subscription

import com.kiktor.v2whitelist.core.subscription.defaults.RemoteDefaultSubscriptionsSync
import com.kiktor.v2whitelist.core.subscription.model.CustomSubData
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RemoteDefaultSubscriptionsSyncTest {

    @Test
    fun parseAndValidateManifest_rejectsUnsupportedSchemaOrEmptyOrInsecure() {
        assertNull(RemoteDefaultSubscriptionsSync.parseAndValidateManifest(""))
        assertNull(RemoteDefaultSubscriptionsSync.parseAndValidateManifest("not json"))
        assertNull(
            RemoteDefaultSubscriptionsSync.parseAndValidateManifest(
                """{"schemaVersion":99,"subscriptions":[{"id":"def_a","name":"A","urls":["https://example.com/a"]}]}"""
            )
        )
        assertNull(
            RemoteDefaultSubscriptionsSync.parseAndValidateManifest(
                """{"schemaVersion":1,"subscriptions":[]}"""
            )
        )
        // Не-def_ ID, http:// и приватный хост должны быть отклонены
        assertNull(
            RemoteDefaultSubscriptionsSync.parseAndValidateManifest(
                """
                {
                  "schemaVersion": 1,
                  "subscriptions": [
                    {"id": "custom_1", "name": "BadPrefix", "urls": ["https://example.com/a"]},
                    {"id": "def_http", "name": "HttpOnly", "urls": ["http://example.com/a"]},
                    {"id": "def_local", "name": "Local", "urls": ["https://127.0.0.1/a"]},
                    {"id": "def_bad_rx", "name": "BadRegex", "urls": ["https://example.com/a"], "groupRegex": "[unclosed"}
                  ]
                }
                """.trimIndent()
            )
        )
    }

    @Test
    fun mergeSubscriptions_updatesUnmodifiedAndSkipsUserModifiedAndPreservesEnabled() {
        val current = listOf(
            CustomSubData(
                id = "def_1",
                name = "Old Name 1",
                url = "https://old.example/1",
                groupRegex = "old",
                enabled = false, // пользователь выключил — должно сохраниться и НЕ помечаться как userModified
                targetScenarios = listOf(CustomSubData.SCENARIO_BLACKLIST),
                userModified = false
            ),
            CustomSubData(
                id = "def_2",
                name = "Custom Edited Name",
                url = "https://user.example/2",
                groupRegex = "custom_rx",
                enabled = true,
                targetScenarios = listOf(CustomSubData.SCENARIO_WHITELIST),
                userModified = true
            ),
            CustomSubData(
                id = "1700000001",
                name = "User Own Sub",
                url = "https://my.example/sub",
                enabled = true
            )
        )

        val remote = listOf(
            CustomSubData(
                id = "def_1",
                name = "New Name 1",
                url = "https://new.example/1",
                groupRegex = "new_rx",
                enabled = true,
                targetScenarios = listOf(CustomSubData.SCENARIO_WHITELIST)
            ),
            CustomSubData(
                id = "def_new",
                name = "Added Default",
                url = "https://new.example/added",
                enabled = true,
                targetScenarios = listOf(CustomSubData.SCENARIO_BLACKLIST)
            ),
            CustomSubData(
                id = "def_2",
                name = "Server Name 2",
                url = "https://server.example/2",
                groupRegex = "server_rx",
                enabled = false,
                targetScenarios = listOf(CustomSubData.SCENARIO_BLACKLIST)
            )
        )

        val res = RemoteDefaultSubscriptionsSync.mergeSubscriptions(
            currentSubs = current,
            defaults = remote,
            isRemoteAuthoritative = true
        )

        assertTrue(res.changed)
        assertTrue(res.deletedDefaultIds.isEmpty())
        assertEquals(1, res.addedCount)
        assertEquals(1, res.updatedCount)
        assertEquals(listOf("def_1", "def_new", "def_2", "1700000001"), res.subscriptions.map { it.id })

        val d1 = res.subscriptions.first { it.id == "def_1" }
        assertEquals("New Name 1", d1.name)
        assertEquals("https://new.example/1", d1.url)
        assertEquals("new_rx", d1.groupRegex)
        assertEquals(listOf(CustomSubData.SCENARIO_WHITELIST), d1.targetScenarios)
        assertFalse(d1.enabled) // переключение вкл/выкл сохраняется

        val d2 = res.subscriptions.first { it.id == "def_2" }
        assertEquals("Custom Edited Name", d2.name)
        assertEquals("https://user.example/2", d2.url)
        assertEquals("custom_rx", d2.groupRegex)
        assertTrue(d2.userModified)
    }

    @Test
    fun mergeSubscriptions_deletesRemovedDefaultsOnlyWhenNotUserModified() {
        val current = listOf(
            CustomSubData(id = "def_dead", name = "Dead", url = "https://a.com", userModified = false),
            CustomSubData(id = "def_dead_edited", name = "Dead Edited", url = "https://b.com", userModified = true),
            CustomSubData(id = "def_alive", name = "Alive", url = "https://c.com", userModified = false)
        )
        val remote = listOf(
            CustomSubData(id = "def_alive", name = "Alive", url = "https://c.com")
        )

        val res = RemoteDefaultSubscriptionsSync.mergeSubscriptions(
            currentSubs = current,
            defaults = remote,
            isRemoteAuthoritative = true
        )

        assertEquals(listOf("def_dead"), res.deletedDefaultIds)
        assertEquals(listOf("def_dead_edited", "def_alive"), res.subscriptions.map { it.id })
    }

    @Test
    fun hasEditableChangesComparedTo_ignoresEnabledToggleAndStats() {
        val base = CustomSubData(
            id = "def_1",
            name = "Name",
            url = "https://a.com",
            filter = "",
            groupRegex = "(?i)(DE)",
            enabled = true,
            lastUpdated = 100L,
            targetScenarios = listOf(CustomSubData.SCENARIO_WHITELIST)
        )
        val toggledOnly = base.copy(enabled = false, lastUpdated = 999L, lastUpdateFailed = true)
        assertFalse(base.hasEditableChangesComparedTo(toggledOnly))

        val editedUrl = base.copy(url = "https://b.com")
        assertTrue(base.hasEditableChangesComparedTo(editedUrl))
        assertNotNull(RemoteDefaultSubscriptionsSync.parseAndValidateManifest(
            """{"schemaVersion":1,"subscriptions":[{"id":"def_1","name":"Name","urls":["https://a.com"]}]}"""
        ))
    }

    @Test
    fun parseAndValidateManifestWithMeta_extractsUpdatedAtAndAllowsMissing() {
        val withDate = """
            {
              "schemaVersion": 1,
              "updatedAt": "2026-12-24",
              "subscriptions": [
                {"id": "def_1", "name": "Name", "urls": ["https://a.com"]}
              ]
            }
        """.trimIndent()
        val parsedWithDate = RemoteDefaultSubscriptionsSync.parseAndValidateManifestWithMeta(withDate)
        assertNotNull(parsedWithDate)
        assertEquals("2026-12-24", parsedWithDate.updatedAt)
        assertEquals("2026-12-24", RemoteDefaultSubscriptionsSync.extractManifestUpdatedAt(withDate))

        val withoutDate = """{"schemaVersion":1,"subscriptions":[{"id":"def_1","name":"Name","urls":["https://a.com"]}]}"""
        val parsedWithoutDate = RemoteDefaultSubscriptionsSync.parseAndValidateManifestWithMeta(withoutDate)
        assertNotNull(parsedWithoutDate)
        assertEquals("", parsedWithoutDate.updatedAt)

        assertEquals("", RemoteDefaultSubscriptionsSync.extractManifestUpdatedAt(null))
        assertEquals("", RemoteDefaultSubscriptionsSync.extractManifestUpdatedAt("bad json"))
    }
}
