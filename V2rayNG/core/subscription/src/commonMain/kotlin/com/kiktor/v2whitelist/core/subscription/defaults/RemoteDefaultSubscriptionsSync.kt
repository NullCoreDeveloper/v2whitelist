package com.kiktor.v2whitelist.core.subscription.defaults

import com.kiktor.v2whitelist.core.model.PersonalServersConfig
import com.kiktor.v2whitelist.core.subscription.model.CustomSubData
import com.kiktor.v2whitelist.core.subscription.network.NetworkSecurityGuard
import com.kiktor.v2whitelist.core.subscription.network.SubscriptionFetcher
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class RemoteSubscriptionEntry(
    val id: String = "",
    val name: String = "",
    val urls: List<String> = emptyList(),
    val url: String = "",
    val filter: String = "",
    val groupRegex: String = "",
    val enabled: Boolean = true,
    val targetScenarios: List<String> = emptyList()
)

@Serializable
data class RemoteSubscriptionsManifest(
    val schemaVersion: Int = 1,
    val updatedAt: String = "",
    val subscriptions: List<RemoteSubscriptionEntry> = emptyList()
)

data class ParsedSubscriptionsManifest(
    val schemaVersion: Int,
    val updatedAt: String,
    val subscriptions: List<CustomSubData>
)

data class FetchedSubscriptionsManifest(
    val rawJson: String,
    val manifest: ParsedSubscriptionsManifest,
    val mirrorUrl: String
)

enum class RemoteDefaultsSyncStatus {
    UPDATED,
    UP_TO_DATE,
    BLOCKED_BY_POLICY,
    ERROR
}

data class RemoteDefaultsSyncOutcome(
    val status: RemoteDefaultsSyncStatus,
    val addedCount: Int = 0,
    val updatedCount: Int = 0,
    val removedCount: Int = 0,
    val manifestUpdatedAt: String = "",
    val syncedAtMs: Long = 0L,
    val mirrorUsed: String = "",
    val errorMessage: String = ""
)

data class DefaultsMergeResult(
    val subscriptions: List<CustomSubData>,
    val deletedDefaultIds: List<String>,
    val changed: Boolean,
    val addedCount: Int = 0,
    val updatedCount: Int = 0
)

/**
 * Синхронизация и слияние предустановленных подписок (из удалённого `subscriptions.json` на GitHub
 * или локального кэша / `DefaultSubscriptions.PREPOPULATED_SUBS`).
 */
object RemoteDefaultSubscriptionsSync {

    const val SCHEMA_VERSION = 1
    const val SYNC_INTERVAL_MS = 24L * 60L * 60L * 1000L
    const val MAX_MANIFEST_BYTES = 1_048_576
    const val DEFAULT_SUB_PREFIX = "def_"

    val MANIFEST_MIRROR_URLS = listOf(
        "https://raw.githubusercontent.com/NullCoreDeveloper/v2whitelist/master/subscriptions.json",
        "https://fastly.jsdelivr.net/gh/NullCoreDeveloper/v2whitelist@master/subscriptions.json",
        "https://cdn.jsdelivr.net/gh/NullCoreDeveloper/v2whitelist@master/subscriptions.json"
    )

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    fun isSyncDue(lastSyncMs: Long, nowMs: Long): Boolean {
        if (lastSyncMs <= 0L) return true
        return (nowMs - lastSyncMs) >= SYNC_INTERVAL_MS
    }

    /**
     * Парсит и валидирует JSON-манифест подписок вместе с метаданными (`updatedAt`).
     * При ошибке формата, неподдерживаемой схеме или пустом списке возвращает null.
     */
    fun parseAndValidateManifestWithMeta(jsonText: String): ParsedSubscriptionsManifest? {
        if (jsonText.isBlank() || jsonText.length > MAX_MANIFEST_BYTES) return null
        val manifest = runCatching { json.decodeFromString<RemoteSubscriptionsManifest>(jsonText) }
            .getOrNull() ?: return null
        if (manifest.schemaVersion != SCHEMA_VERSION) return null
        if (manifest.subscriptions.isEmpty()) return null

        val seenIds = HashSet<String>()
        val result = ArrayList<CustomSubData>(manifest.subscriptions.size)
        for (entry in manifest.subscriptions) {
            val id = entry.id.trim()
            val name = entry.name.trim()
            if (id.isEmpty() || !id.startsWith(DEFAULT_SUB_PREFIX) || !seenIds.add(id)) continue
            if (name.isEmpty()) continue

            val rawMirrors = if (entry.urls.isNotEmpty()) {
                entry.urls
            } else {
                entry.url.split("|")
            }
            val validMirrors = rawMirrors
                .map { it.trim() }
                .filter { it.isNotEmpty() && NetworkSecurityGuard.validateExternalUrl(it, allowHttp = false) != null }
                .distinct()
            if (validMirrors.isEmpty()) continue

            val regex = entry.groupRegex.trim()
            if (regex.isNotEmpty()) {
                val regexValid = runCatching { Regex(regex) }.isSuccess
                if (!regexValid) continue
            }

            result.add(
                CustomSubData(
                    id = id,
                    name = name,
                    url = validMirrors.joinToString("|"),
                    filter = entry.filter.trim(),
                    groupRegex = regex,
                    enabled = entry.enabled,
                    targetScenarios = CustomSubData.normalizeScenarios(entry.targetScenarios),
                    userModified = false
                )
            )
        }
        if (result.isEmpty()) return null
        return ParsedSubscriptionsManifest(
            schemaVersion = manifest.schemaVersion,
            updatedAt = manifest.updatedAt.trim().take(32),
            subscriptions = result
        )
    }

    /**
     * Парсит и валидирует JSON-манифест подписок.
     * При ошибке формата, неподдерживаемой схеме или пустом списке возвращает null.
     */
    fun parseAndValidateManifest(jsonText: String): List<CustomSubData>? {
        return parseAndValidateManifestWithMeta(jsonText)?.subscriptions
    }

    /**
     * Безопасно извлекает поле `updatedAt` из JSON-манифеста.
     */
    fun extractManifestUpdatedAt(jsonText: String?): String {
        if (jsonText.isNullOrBlank()) return ""
        return runCatching {
            json.decodeFromString<RemoteSubscriptionsManifest>(jsonText).updatedAt.trim().take(32)
        }.getOrDefault("")
    }

    /**
     * Скачивает и валидирует удалённый `subscriptions.json` по списку зеркал с метаданными.
     */
    suspend fun fetchManifestWithMeta(
        httpProxyHost: String = "127.0.0.1",
        httpProxyPort: Int = 0,
        mirrorUrls: List<String> = MANIFEST_MIRROR_URLS,
        extraHeadersProvider: ((String) -> Map<String, String>)? = null
    ): FetchedSubscriptionsManifest? {
        val client = SubscriptionFetcher.createHttpClient(
            httpProxyHost = httpProxyHost,
            httpProxyPort = httpProxyPort,
            timeoutMs = 8_000L
        )
        return try {
            for (mirror in mirrorUrls) {
                val fetched = SubscriptionFetcher.fetchSingleWithMeta(
                    client = client,
                    url = mirror,
                    extraHeadersProvider = extraHeadersProvider
                ).getOrNull() ?: continue
                val parsed = parseAndValidateManifestWithMeta(fetched.content) ?: continue
                return FetchedSubscriptionsManifest(
                    rawJson = fetched.content,
                    manifest = parsed,
                    mirrorUrl = mirror
                )
            }
            null
        } finally {
            client.close()
        }
    }

    /**
     * Скачивает и валидирует удалённый `subscriptions.json` по списку зеркал.
     */
    suspend fun fetchManifest(
        httpProxyHost: String = "127.0.0.1",
        httpProxyPort: Int = 0,
        mirrorUrls: List<String> = MANIFEST_MIRROR_URLS,
        extraHeadersProvider: ((String) -> Map<String, String>)? = null
    ): Pair<String, List<CustomSubData>>? {
        return fetchManifestWithMeta(
            httpProxyHost = httpProxyHost,
            httpProxyPort = httpProxyPort,
            mirrorUrls = mirrorUrls,
            extraHeadersProvider = extraHeadersProvider
        )?.let { it.rawJson to it.manifest.subscriptions }
    }

    /**
     * Выполняет слияние локального списка подписок со списком дефолтов:
     * - Обновляет неизменённые дефолты (`userModified == false`) на месте, сохраняя `enabled`,
     *   `lastUpdated`, `lastUpdateFailed`, квоту и пользовательский порядок существующих подписок.
     * - Новые дефолты вставляет с сохранением их относительного порядка из [defaults]
     *   (после ближайшего предшествующего дефолта из [defaults]).
     * - Не трогает подписки, изменённые пользователем (`userModified == true`).
     * - При `isRemoteAuthoritative == true` удаляет у нетронутых пользователей дефолтные подписки (`def_*`),
     *   которые были удалены из [defaults].
     * - Всегда сохраняет пользовательские и личные подписки.
     */
    fun mergeSubscriptions(
        currentSubs: List<CustomSubData>,
        defaults: List<CustomSubData>,
        removedSubIds: Set<String> = emptySet(),
        isRemoteAuthoritative: Boolean = false
    ): DefaultsMergeResult {
        val defaultById = defaults.associateBy { it.id }
        val deletedDefaultIds = mutableListOf<String>()
        var addedCount = 0
        var updatedCount = 0

        // 1. Обновляем/фильтруем существующий список с сохранением порядка пользователя
        val updatedExisting = mutableListOf<CustomSubData>()
        for (sub in currentSubs) {
            if (!sub.id.startsWith(DEFAULT_SUB_PREFIX)) {
                val normalized = CustomSubData.normalizeScenarios(sub.targetScenarios)
                updatedExisting.add(
                    if (normalized != sub.targetScenarios) sub.copy(targetScenarios = normalized) else sub
                )
                continue
            }
            val defSub = defaultById[sub.id]
            if (defSub == null) {
                when {
                    sub.userModified -> {
                        val normalized = CustomSubData.normalizeScenarios(sub.targetScenarios)
                        updatedExisting.add(
                            if (normalized != sub.targetScenarios) sub.copy(targetScenarios = normalized) else sub
                        )
                    }
                    isRemoteAuthoritative -> deletedDefaultIds.add(sub.id)
                    else -> updatedExisting.add(sub)
                }
            } else if (sub.userModified) {
                val normalized = CustomSubData.normalizeScenarios(sub.targetScenarios)
                updatedExisting.add(
                    if (normalized != sub.targetScenarios) sub.copy(targetScenarios = normalized) else sub
                )
            } else {
                val updated = sub.copy(
                    name = defSub.name,
                    url = defSub.url,
                    filter = defSub.filter,
                    groupRegex = defSub.groupRegex,
                    targetScenarios = CustomSubData.normalizeScenarios(defSub.targetScenarios),
                    userModified = false
                )
                if (updated != sub) {
                    updatedCount++
                }
                updatedExisting.add(updated)
            }
        }

        // 1.5. Защита от дублей на уровне подписок (по ID и пересечению зеркал URL)
        val dedupResult = SubscriptionDeduplicator.deduplicateList(updatedExisting, defaults)
        if (dedupResult.second) {
            updatedExisting.clear()
            updatedExisting.addAll(dedupResult.first)
        }

        // 2. Вставляем новые дефолтные подписки в их порядке из манифеста (после ближайшего соседа из defaults)
        val presentIds = updatedExisting.map { it.id }.toHashSet()
        val firstPersonalIdx = updatedExisting.indexOfFirst { PersonalServersConfig.isPersonalServer(it.id) }
        var publicInsertBoundary = if (firstPersonalIdx >= 0) firstPersonalIdx else updatedExisting.size

        for (defIdx in defaults.indices) {
            val defSub = defaults[defIdx]
            if (defSub.id in removedSubIds || defSub.id in presentIds) continue
            // Если подписка с таким URL/зеркалом уже есть (например, добавлена вручную или мигрирована), не дублируем её
            if (SubscriptionDeduplicator.findDuplicate(defSub.id, defSub.url, updatedExisting) != null) continue

            // Ищем ближайший предшествующий дефолт из манифеста, уже присутствующий в списке
            var insertAt = -1
            for (prevIdx in (defIdx - 1) downTo 0) {
                val prevId = defaults[prevIdx].id
                val existingPos = updatedExisting.indexOfFirst { it.id == prevId }
                if (existingPos >= 0) {
                    insertAt = (existingPos + 1).coerceAtMost(publicInsertBoundary)
                    break
                }
            }
            if (insertAt < 0) {
                // Если до него в списке ещё нет дефолтов, ставим перед первым дефолтом или в начало публичных
                val firstDefIdx = updatedExisting.indexOfFirst { it.id.startsWith(DEFAULT_SUB_PREFIX) }
                insertAt = if (firstDefIdx >= 0) firstDefIdx else publicInsertBoundary
            }

            updatedExisting.add(insertAt, defSub.copy(userModified = false))
            presentIds.add(defSub.id)
            publicInsertBoundary++
            addedCount++
        }

        val changed = updatedExisting != currentSubs || deletedDefaultIds.isNotEmpty()
        return DefaultsMergeResult(
            subscriptions = updatedExisting,
            deletedDefaultIds = deletedDefaultIds,
            changed = changed,
            addedCount = addedCount,
            updatedCount = updatedCount
        )
    }
}
