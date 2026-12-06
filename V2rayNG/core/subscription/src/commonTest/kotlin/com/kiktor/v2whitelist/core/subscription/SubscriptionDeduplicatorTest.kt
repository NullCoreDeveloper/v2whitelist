package com.kiktor.v2whitelist.core.subscription

import com.kiktor.v2whitelist.core.subscription.defaults.RemoteDefaultSubscriptionsSync
import com.kiktor.v2whitelist.core.subscription.defaults.SubscriptionDeduplicator
import com.kiktor.v2whitelist.core.subscription.model.CustomSubData
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SubscriptionDeduplicatorTest {

    @Test
    fun urlsOverlap_matchesSingleMirrorTrailingSlashAndCase() {
        assertTrue(
            SubscriptionDeduplicator.urlsOverlap(
                "https://Example.COM/sub/",
                "https://example.com/sub|https://backup.example.com/sub"
            )
        )
        assertFalse(
            SubscriptionDeduplicator.urlsOverlap(
                "https://example.com/sub?token=AbC",
                "https://example.com/sub?token=abc"
            )
        )
    }

    @Test
    fun mergeSubscriptionsFromBackup_preservesExistingAndSkipsDuplicateMirrorsAndIds() {
        val defaults = listOf(
            CustomSubData(
                id = "def_one",
                name = "Built-in One",
                url = "https://mirror1.example.com/wl|https://mirror2.example.com/wl",
                targetScenarios = listOf(CustomSubData.SCENARIO_WHITELIST)
            )
        )
        val deviceSubs = listOf(
            defaults.first().copy(enabled = true),
            CustomSubData(
                id = "1700001",
                name = "My Manual",
                url = "https://manual.example.net/config"
            )
        )
        val backupSubs = listOf(
            // Дубликат встроенной по ID (с отключённым статусом в бэкапе — не должен затирать или дублировать)
            CustomSubData(id = "def_one", name = "Old Default", url = "https://mirror1.example.com/wl", enabled = false),
            // Дубликат встроенной под другим ID, но с тем же зеркалом
            CustomSubData(id = "legacy_99", name = "Old Alias", url = "https://mirror2.example.com/wl/"),
            // Дубликат вручную добавленной подписки (отличается только завершающим `/`)
            CustomSubData(id = "1700999", name = "My Manual Backup", url = "https://manual.example.net/config/"),
            // Битая пустая подписка
            CustomSubData(id = "", name = "", url = ""),
            // Уникальная подписка из бэкапа — должна восстановиться
            CustomSubData(id = "custom_sub_1600005", name = "Restored Friend", url = "https://friend.example.org/sub")
        )

        val merged = SubscriptionDeduplicator.mergeSubscriptionsFromBackup(
            currentSubs = deviceSubs,
            backupSubs = backupSubs,
            defaults = defaults,
            removedSubIds = emptySet()
        )

        assertEquals(3, merged.size)
        assertEquals(listOf("def_one", "1700001", "1600005"), merged.map { it.id })
        assertTrue(merged[0].enabled)
        assertEquals("Restored Friend", merged[2].name)
    }

    @Test
    fun mergeSubscriptions_skipsBuiltinDefaultIfManualSubAlreadyCoversSameMirror() {
        val defaults = listOf(
            CustomSubData(
                id = "def_rkp_whitelist",
                name = "RKP",
                url = "https://mirror1.example.com/wl|https://mirror2.example.com/wl",
                targetScenarios = listOf(CustomSubData.SCENARIO_WHITELIST)
            )
        )
        val manualSubs = listOf(
            CustomSubData(
                id = "1700000000",
                name = "RKP Manual",
                url = "https://mirror1.example.com/wl/"
            )
        )

        val result = RemoteDefaultSubscriptionsSync.mergeSubscriptions(
            currentSubs = manualSubs,
            defaults = defaults
        )

        assertEquals(1, result.subscriptions.size)
        assertEquals("1700000000", result.subscriptions.first().id)
    }

    @Test
    fun mergeIntoExisting_unionsMirrorsAndScenariosWithoutDuplicates() {
        val existing = CustomSubData(
            id = "def_rkp_whitelist",
            name = "RKP",
            url = "https://mirror1.example.com/wl",
            enabled = false,
            targetScenarios = listOf(CustomSubData.SCENARIO_WHITELIST)
        )

        val merged = SubscriptionDeduplicator.mergeIntoExisting(
            existing = existing,
            incomingName = "RKP Duplicate",
            incomingUrl = "https://mirror1.example.com/wl/|https://mirror3.example.com/wl",
            incomingFilter = "RU|DE",
            incomingScenarios = listOf(CustomSubData.SCENARIO_WHITELIST, CustomSubData.SCENARIO_BLACKLIST)
        )

        assertEquals("RKP", merged.name)
        assertEquals("https://mirror1.example.com/wl|https://mirror3.example.com/wl", merged.url)
        assertEquals("RU|DE", merged.filter)
        assertTrue(merged.enabled)
        assertTrue(merged.userModified)
        assertEquals(
            listOf(CustomSubData.SCENARIO_WHITELIST, CustomSubData.SCENARIO_BLACKLIST),
            merged.targetScenarios
        )
    }
}
