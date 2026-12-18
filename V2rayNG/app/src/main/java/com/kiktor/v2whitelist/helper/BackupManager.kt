package com.kiktor.v2whitelist.helper

import android.content.Context
import android.net.Uri
import android.util.Log
import com.google.gson.Gson
import com.tencent.mmkv.MMKV
import com.kiktor.v2whitelist.AppConfig
import com.kiktor.v2whitelist.core.domain.security.BackupSecurityPolicy
import com.kiktor.v2whitelist.core.model.PersonalServersConfig
import com.kiktor.v2whitelist.core.subscription.defaults.DefaultSubscriptions
import com.kiktor.v2whitelist.core.subscription.defaults.SubscriptionDeduplicator
import com.kiktor.v2whitelist.core.subscription.model.CustomSubData
import com.kiktor.v2whitelist.dto.BackupData
import com.kiktor.v2whitelist.dto.ProfileItem
import com.kiktor.v2whitelist.dto.SubscriptionCache
import com.kiktor.v2whitelist.dto.SubscriptionItem
import com.kiktor.v2whitelist.handler.MmkvManager
import com.kiktor.v2whitelist.handler.PersonalServersManager
import com.kiktor.v2whitelist.handler.SettingsChangeManager
import com.kiktor.v2whitelist.handler.SettingsManager
import com.kiktor.v2whitelist.handler.SubscriptionHelper
import com.kiktor.v2whitelist.util.JsonUtil
import com.kiktor.v2whitelist.util.MessageUtil
import com.kiktor.v2whitelist.util.ZipUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileInputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets

object BackupManager {

    private val gson = Gson()

    private val EXCLUDED_SETTINGS_KEYS = setOf(
        "ANG_CONFIGS",
        "SUB_IDS",
        "SELECTED_SERVER",
        AppConfig.PREF_LAST_CONNECTED_SERVER,
        AppConfig.PREF_LAST_CONNECT_TIME,
        AppConfig.PREF_PAUSED_SERVER_GUID,
        AppConfig.PREF_IS_PAUSED,
        AppConfig.PREF_IS_BOOTED,
        AppConfig.CACHE_SUBSCRIPTION_ID,
        AppConfig.CACHE_KEYWORD_FILTER,
        AppConfig.PREF_VIP_CACHE,
        AppConfig.PREF_IS_SERVICE_RUNNING,
        AppConfig.PREF_WARP_COOLDOWN_UNTIL,
        AppConfig.PREF_WARP_COOLDOWN_STEP,
        MmkvManager.KEY_BATTERY_ASKED
    )

    /**
     * Exports all settings, subscriptions, and servers to the specified URI.
     */
    fun exportData(context: Context, uri: Uri): Boolean {
        return try {
            SettingsManager.sanitizeSpeedCheckSettings()
            val settings = MmkvManager.getAllSettings().filterKeys { key ->
                !EXCLUDED_SETTINGS_KEYS.contains(key)
            }
            val subscriptions = MmkvManager.decodeSubscriptions()
            val customSubscriptions = SubscriptionHelper.loadCustomSubs()

            // Get all server profiles
            val serverListGuids = MmkvManager.decodeServerList()
            val servers = mutableListOf<ProfileItem>()
            for (guid in serverListGuids) {
                MmkvManager.decodeServerConfig(guid)?.let { servers.add(it) }
            }

            val routing = MmkvManager.decodeRoutingRulesets()

            val backupData = BackupData(
                version = 2,
                settings = settings,
                subscriptions = subscriptions,
                customSubscriptions = customSubscriptions,
                servers = servers,
                routing = routing
            )

            val outputStream = context.contentResolver.openOutputStream(uri) ?: return false
            outputStream.use { stream ->
                OutputStreamWriter(stream, StandardCharsets.UTF_8).use { writer ->
                    gson.toJson(backupData, writer)
                    writer.flush()
                }
            }
            true
        } catch (e: Exception) {
            Log.e(AppConfig.TAG, "Failed to export data", e)
            false
        }
    }

    /**
     * Imports all settings, subscriptions, and servers from the specified URI.
     * Supports both .json and .zip backup archives.
     */
    fun importData(context: Context, uri: Uri): Boolean {
        val tempFile = File(context.cacheDir, "import_temp_${System.currentTimeMillis()}")
        return try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                tempFile.outputStream().use { output ->
                    val buffer = ByteArray(8192)
                    var total = 0L
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        total += read
                        if (total > BackupSecurityPolicy.MAX_BACKUP_BYTES) {
                            throw SecurityException("Backup file exceeds maximum allowed size")
                        }
                        output.write(buffer, 0, read)
                    }
                }
            } ?: return false

            restoreFromFile(context, tempFile)
        } catch (e: Exception) {
            Log.e(AppConfig.TAG, "Failed to import data from URI", e)
            false
        } finally {
            try {
                if (tempFile.exists()) tempFile.delete()
            } catch (_: Exception) {}
        }
    }

    /**
     * Restores backup from a file (can be a JSON backup or a ZIP archive).
     */
    fun restoreFromFile(context: Context, file: File): Boolean {
        if (!file.exists() || file.length() == 0L || file.length() > BackupSecurityPolicy.MAX_BACKUP_BYTES) return false

        return if (isZipFile(file)) {
            restoreFromZipFile(context, file)
        } else {
            try {
                val rawText = file.readText(StandardCharsets.UTF_8)
                if (!BackupSecurityPolicy.checkJsonDepth(rawText)) {
                    Log.w(AppConfig.TAG, "Rejected JSON backup due to excessive nesting or malformed structure")
                    return false
                }
                val backupData = LegacySubBackupRecovery.parseBackupDataFromJson(rawText)
                if (backupData != null) {
                    restoreFromJson(context, backupData)
                } else {
                    false
                }
            } catch (e: Exception) {
                Log.e(AppConfig.TAG, "Failed to parse JSON backup", e)
                false
            }
        }
    }

    /**
     * Checks if the given file starts with ZIP magic bytes.
     */
    private fun isZipFile(file: File): Boolean {
        if (file.length() < 4) return false
        return try {
            FileInputStream(file).use { stream ->
                val b0 = stream.read()
                val b1 = stream.read()
                val b2 = stream.read()
                val b3 = stream.read()
                b0 == 0x50 && b1 == 0x4B &&
                    ((b2 == 0x03 && b3 == 0x04) || (b2 == 0x05 && b3 == 0x06) || (b2 == 0x07 && b3 == 0x08))
            }
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Restores backup from a ZIP file containing either JSON backup or MMKV storage files.
     */
    fun restoreFromZipFile(context: Context, zipFile: File): Boolean {
        val unzipDir = File(context.cacheDir, "unzip_${System.currentTimeMillis()}")
        return try {
            if (!ZipUtil.unzipToFolder(zipFile, unzipDir.absolutePath)) {
                return false
            }

            // 1. Проверяем, есть ли внутри ZIP распакованный JSON бэкап
            val jsonFiles = unzipDir.walkTopDown().filter { it.isFile && it.extension.lowercase() == "json" }.toList()
            for (jFile in jsonFiles) {
                if (jFile.length() > BackupSecurityPolicy.MAX_BACKUP_BYTES) continue
                try {
                    val rawText = jFile.readText(StandardCharsets.UTF_8)
                    if (!BackupSecurityPolicy.checkJsonDepth(rawText)) continue
                    val parsed = LegacySubBackupRecovery.parseBackupDataFromJson(rawText)
                    if (parsed != null && (parsed.servers != null || parsed.settings != null || parsed.subscriptions != null || parsed.customSubscriptions != null)) {
                        return restoreFromJson(context, parsed)
                    }
                } catch (_: Exception) {}
            }

            // 2. Иначе это архив файлов MMKV: сохраняем текущие подписки устройства до перезаписи директории
            val existingSubCaches = MmkvManager.decodeSubscriptions()
            val existingDeviceSubs = collectCurrentDeviceSubscriptions(existingSubCaches)
            val existingRemovedIds = SubscriptionHelper.getRemovedSubIds()

            var count = MMKV.restoreAllFromDirectory(unzipDir.absolutePath)
            if (count <= 0) {
                // Возможно, файлы упакованы в поддиректорию
                unzipDir.listFiles()?.filter { it.isDirectory }?.forEach { subDir ->
                    if (count <= 0) {
                        count = MMKV.restoreAllFromDirectory(subDir.absolutePath)
                    }
                }
            }

            if (count > 0) {
                // Сбрасываем кэш MMKV в памяти
                MmkvManager.reloadAll()
                SettingsManager.sanitizeSpeedCheckSettings()

                // Синхронизируем подписки: сохраняем уже имеющиеся на устройстве и дозаливаем недостающие без дублей
                syncSubscriptionsAfterRestore(
                    existingDeviceSubs = existingDeviceSubs,
                    existingSubCaches = existingSubCaches.associateBy { it.guid },
                    existingRemovedIds = existingRemovedIds
                )

                // Оповещаем UI и перезапускаем сервисы
                SettingsChangeManager.makeSetupGroupTab()
                SettingsChangeManager.makeRestartService()
                MessageUtil.sendMsg2UI(context, AppConfig.MSG_STATE_RELOAD_SERVER_LIST, "")

                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        SubscriptionHelper.checkAndSetupSubscription(context)
                    } catch (e: Exception) {
                        Log.e(AppConfig.TAG, "Failed checkAndSetupSubscription after zip restore", e)
                    }
                }
                true
            } else {
                false
            }
        } catch (e: Exception) {
            Log.e(AppConfig.TAG, "Failed to restore from ZIP file", e)
            false
        } finally {
            try {
                unzipDir.deleteRecursively()
            } catch (_: Exception) {}
        }
    }

    /**
     * Restores backup from BackupData object.
     */
    fun restoreFromJson(context: Context, backupData: BackupData): Boolean {
        return try {
            if (backupData.version < 1) return false

            // Снимок текущих подписок и их серверов на устройстве до очистки: встроенные и вручную добавленные подписки
            // не должны затираться или дублироваться при восстановлении бэкапа.
            val existingSubCaches = MmkvManager.decodeSubscriptions().associateBy { it.guid }
            val existingPersonalSubs = existingSubCaches.filterKeys { it.startsWith(PersonalServersConfig.SUB_ID_PERSONAL_PREFIX) }
            val existingDeviceSubs = collectCurrentDeviceSubscriptions(existingSubCaches.values.toList())
            val existingRemovedIds = SubscriptionHelper.getRemovedSubIds()
            val preservedSubGuids = existingDeviceSubs.map { "custom_sub_${it.id}" }.toSet() + existingPersonalSubs.keys
            val preservedDeviceServers = MmkvManager.decodeServerList()
                .mapNotNull { MmkvManager.decodeServerConfig(it) }
                .filter { profile -> profile.subscriptionId in preservedSubGuids }
            val preservedServerSubIds = preservedDeviceServers.map { it.subscriptionId }.toSet()

            // Clear current servers and raw storage before applying backup settings
            MmkvManager.removeAllServer()
            existingSubCaches.keys.forEach { guid ->
                MmkvManager.removeSubscription(guid)
            }
            MmkvManager.removeSettings(AppConfig.PREF_CUSTOM_SUB_URLS)

            // Restore Settings
            backupData.settings?.let { MmkvManager.importSettings(it) }
            SettingsManager.sanitizeSpeedCheckSettings()

            val backupRemovedIds = SubscriptionHelper.getRemovedSubIds()
            val combinedRemovedIds = (existingRemovedIds + backupRemovedIds).toMutableSet()

            // Собираем все валидные кандидаты подписок из бэкапа (включая старые обфусцированные форматы)
            val backupCandidates = mutableListOf<CustomSubData>()
            backupData.customSubscriptions?.forEach { sub ->
                if (sub.url.isNotBlank() && !PersonalServersConfig.isPersonalServer(sub.id)) {
                    backupCandidates.add(sub)
                }
            }

            val settingsSubRaw = backupData.settings?.get(AppConfig.PREF_CUSTOM_SUB_URLS)
            if (settingsSubRaw is String && settingsSubRaw.isNotEmpty()) {
                try {
                    LegacySubBackupRecovery.parseCustomSubArray(settingsSubRaw).items.forEach { sub ->
                        if (sub.url.isNotBlank() && !PersonalServersConfig.isPersonalServer(sub.id)) {
                            backupCandidates.add(sub)
                        }
                    }
                } catch (_: Exception) {}
            }

            backupData.subscriptions?.forEach { subCache ->
                subCacheToCustomSub(subCache)?.let { backupCandidates.add(it) }
            }

            // Не восстанавливаем подписку из бэкапа, если она уже есть на устройстве (встроенная или вручную добавленная)
            val mergedCustomSubs = SubscriptionDeduplicator.mergeSubscriptionsFromBackup(
                currentSubs = existingDeviceSubs,
                backupSubs = backupCandidates,
                defaults = DefaultSubscriptions.PREPOPULATED_SUBS,
                removedSubIds = combinedRemovedIds
            )
            persistMergedRemovedIds(combinedRemovedIds, mergedCustomSubs)

            // Строим таблицу ремаппинга для legacy subscriptionId серверов -> канонический custom_sub_<id>
            val legacyGuidRemap = mutableMapOf<String, String>()
            backupData.subscriptions?.forEach { subCache ->
                val rawGuid = subCache.guid
                val url = subCache.subscription?.url
                if (!rawGuid.isNullOrBlank() && !url.isNullOrBlank()) {
                    val matched = SubscriptionDeduplicator.findDuplicate(
                        candidateId = rawGuid,
                        candidateUrl = url,
                        existing = mergedCustomSubs,
                        defaults = DefaultSubscriptions.PREPOPULATED_SUBS
                    )
                    if (matched != null) {
                        legacyGuidRemap[rawGuid] = "custom_sub_${matched.id}"
                    }
                }
            }

            persistCanonicalSubscriptions(mergedCustomSubs, existingDeviceSubs, existingSubCaches)

            // Восстанавливаем личные (доверенные) подписки (personal_sub_*): сначала из бэкапа, затем локальные, чтобы не терялись
            val backupPersonalSubs = backupData.subscriptions.orEmpty()
                .filter { subCache ->
                    !subCache.guid.isNullOrBlank() &&
                        subCache.subscription != null &&
                        subCache.guid.startsWith(PersonalServersConfig.SUB_ID_PERSONAL_PREFIX)
                }
            backupPersonalSubs.forEach { subCache ->
                if (subCache.guid !in existingPersonalSubs.keys) {
                    MmkvManager.encodeSubscription(subCache.guid, subCache.subscription)
                }
            }
            existingPersonalSubs.forEach { (guid, subCache) ->
                MmkvManager.encodeSubscription(guid, subCache.subscription)
            }

            // Restore Servers: сохраняем серверы существующих подписок устройства + дозаливаем серверы восстановленных подписок
            val serversToEncode = mutableListOf<ProfileItem>()
            serversToEncode.addAll(preservedDeviceServers)
            backupData.servers?.forEach { profile ->
                val remapped = legacyGuidRemap[profile.subscriptionId]
                if (remapped != null) {
                    profile.subscriptionId = remapped
                }
                if (profile.subscriptionId.isEmpty() || profile.subscriptionId !in preservedServerSubIds) {
                    serversToEncode.add(profile)
                }
            }
            if (serversToEncode.isNotEmpty()) {
                MmkvManager.encodeServerConfigs(serversToEncode)
            }
            PersonalServersManager.sanitizeExitNode()
            val restoredPersonalCfg = PersonalServersManager.getConfig()
            val selectedPersonalGuid = restoredPersonalCfg.selectedServerGuid
            if (!selectedPersonalGuid.isNullOrBlank() && MmkvManager.decodeServerConfig(selectedPersonalGuid) == null) {
                PersonalServersManager.saveConfig(restoredPersonalCfg.copy(selectedServerGuid = null))
            }

            // Restore Routing
            backupData.routing?.let {
                MmkvManager.encodeRoutingRulesets(it.toMutableList())
            }

            // Сбрасываем кэш MMKV
            MmkvManager.reloadAll()

            // Оповещаем UI и сервисы
            SettingsChangeManager.makeSetupGroupTab()
            SettingsChangeManager.makeRestartService()
            MessageUtil.sendMsg2UI(context, AppConfig.MSG_STATE_RELOAD_SERVER_LIST, "")

            CoroutineScope(Dispatchers.IO).launch {
                try {
                    SubscriptionHelper.checkAndSetupSubscription(context)
                } catch (e: Exception) {
                    Log.e(AppConfig.TAG, "Failed checkAndSetupSubscription after JSON restore", e)
                }
            }

            true
        } catch (e: Exception) {
            Log.e(AppConfig.TAG, "Failed to restore from JSON backup", e)
            false
        }
    }

    /**
     * Synchronizes subscriptions between subStorage and PREF_CUSTOM_SUB_URLS after MMKV ZIP restore,
     * preserving existing device subscriptions and removing duplicates/broken entries.
     */
    private fun syncSubscriptionsAfterRestore(
        existingDeviceSubs: List<CustomSubData>,
        existingSubCaches: Map<String, SubscriptionCache>,
        existingRemovedIds: Set<String>
    ) {
        try {
            val backupCustomSubs = LegacySubBackupRecovery.parseCustomSubArray(
                MmkvManager.decodeSettingsString(AppConfig.PREF_CUSTOM_SUB_URLS)
            ).items
            val restoredSubCaches = MmkvManager.decodeSubscriptions()
            val backupFromStorage = restoredSubCaches.mapNotNull(::subCacheToCustomSub)
            val backupCandidates = backupCustomSubs + backupFromStorage

            val combinedRemovedIds = (existingRemovedIds + SubscriptionHelper.getRemovedSubIds()).toMutableSet()
            val merged = SubscriptionDeduplicator.mergeSubscriptionsFromBackup(
                currentSubs = existingDeviceSubs,
                backupSubs = backupCandidates,
                defaults = DefaultSubscriptions.PREPOPULATED_SUBS,
                removedSubIds = combinedRemovedIds
            )
            persistMergedRemovedIds(combinedRemovedIds, merged)

            // Удаляем дубли и битые подписки из subStorage перед записью канонических записей
            restoredSubCaches.forEach { subCache ->
                if (!PersonalServersConfig.isPersonalServer(subCache.guid)) {
                    MmkvManager.removeSubscription(subCache.guid)
                }
            }
            val combinedCaches = restoredSubCaches.associateBy { it.guid } + existingSubCaches
            persistCanonicalSubscriptions(merged, existingDeviceSubs, combinedCaches)
        } catch (e: Exception) {
            Log.e(AppConfig.TAG, "Failed syncSubscriptionsAfterRestore", e)
        }
    }

    private fun collectCurrentDeviceSubscriptions(existingSubCaches: List<SubscriptionCache>): List<CustomSubData> {
        val current = SubscriptionHelper.loadCustomSubs().toMutableList()
        for (subCache in existingSubCaches) {
            val converted = subCacheToCustomSub(subCache) ?: continue
            if (SubscriptionDeduplicator.findDuplicate(converted.id, converted.url, current, DefaultSubscriptions.PREPOPULATED_SUBS) == null) {
                current.add(converted)
            }
        }
        return current
    }

    private fun subCacheToCustomSub(subCache: SubscriptionCache): CustomSubData? {
        val rawGuid = subCache.guid
        val subObj = subCache.subscription
        if (rawGuid.isNullOrBlank() || subObj == null || subObj.url.isNullOrBlank()) return null
        val cleanId = SubscriptionDeduplicator.stripCustomSubPrefix(rawGuid)
        if (PersonalServersConfig.isPersonalServer(rawGuid) || PersonalServersConfig.isPersonalServer(cleanId)) {
            return null
        }
        return CustomSubData(
            id = cleanId,
            name = subObj.remarks.ifEmpty { "Subscription" },
            url = subObj.url,
            filter = subObj.filter ?: "",
            groupRegex = "",
            enabled = subObj.enabled,
            lastUpdated = subObj.lastUpdated,
            sharePercent = subObj.sharePercent,
            lastUpdateFailed = subObj.lastUpdateFailed,
            targetScenarios = emptyList()
        )
    }

    private fun persistMergedRemovedIds(combinedRemovedIds: MutableSet<String>, mergedSubs: List<CustomSubData>) {
        val activeIds = mergedSubs.map { it.id }.toSet()
        combinedRemovedIds.removeAll(activeIds)
        if (combinedRemovedIds.isNotEmpty()) {
            MmkvManager.encodeSettings(
                AppConfig.PREF_REMOVED_CUSTOM_SUB_IDS,
                JsonUtil.toJson(combinedRemovedIds.toList())
            )
        }
    }

    private fun persistCanonicalSubscriptions(
        mergedSubs: List<CustomSubData>,
        existingDeviceSubs: List<CustomSubData>,
        preservedSubCaches: Map<String, SubscriptionCache>
    ) {
        if (mergedSubs.isNotEmpty()) {
            MmkvManager.encodeSettings(AppConfig.PREF_CUSTOM_SUB_URLS, JsonUtil.toJson(mergedSubs))
        } else {
            MmkvManager.removeSettings(AppConfig.PREF_CUSTOM_SUB_URLS)
        }

        val existingIds = existingDeviceSubs.map { it.id }.toSet()
        mergedSubs.forEach { sub ->
            val canonicalGuid = "custom_sub_${sub.id}"
            val preservedLocal = if (sub.id in existingIds) {
                preservedSubCaches[canonicalGuid]?.subscription ?: preservedSubCaches[sub.id]?.subscription
            } else {
                null
            }
            val subItem = preservedLocal ?: SubscriptionItem().apply {
                remarks = sub.name
                url = sub.url
                filter = sub.filter
                enabled = sub.enabled
                lastUpdated = sub.lastUpdated
                sharePercent = sub.sharePercent
                lastUpdateFailed = sub.lastUpdateFailed
            }
            MmkvManager.encodeSubscription(canonicalGuid, subItem)
        }
    }
}
