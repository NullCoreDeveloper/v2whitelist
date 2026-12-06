package com.kiktor.v2whitelist.core.subscription.defaults

import com.kiktor.v2whitelist.core.model.PersonalServersConfig
import com.kiktor.v2whitelist.core.subscription.model.CustomSubData

/**
 * Общая дедупликация и нормализация подписок по ID и зеркалам URL.
 * Предотвращает появление дублей при слиянии встроенных подписок, импорте бэкапов и ручном добавлении.
 */
object SubscriptionDeduplicator {

    /**
     * Нормализует одиночный URL зеркала (lower-case для схемы и хоста, удаление завершающего `/`
     * при отсутствии query/fragment).
     */
    fun normalizeMirrorUrl(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return ""

        val schemeIdx = trimmed.indexOf("://")
        val normalized = if (schemeIdx > 0) {
            val scheme = trimmed.substring(0, schemeIdx).lowercase()
            val afterScheme = trimmed.substring(schemeIdx + 3)
            val authorityEnd = afterScheme.indexOfFirst { it == '/' || it == '?' || it == '#' }
            if (authorityEnd < 0) {
                "$scheme://${afterScheme.lowercase()}"
            } else {
                val authority = afterScheme.substring(0, authorityEnd).lowercase()
                val rest = afterScheme.substring(authorityEnd)
                "$scheme://$authority$rest"
            }
        } else {
            trimmed
        }

        val hasQueryOrFragment = normalized.contains('?') || normalized.contains('#')
        return if (!hasQueryOrFragment) normalized.trimEnd('/') else normalized
    }

    /**
     * Возвращает множество нормализованных зеркал URL из строки с разделителем `|`.
     */
    fun extractCanonicalMirrors(rawUrl: String): Set<String> {
        if (rawUrl.isBlank()) return emptySet()
        return rawUrl.split("|")
            .map(::normalizeMirrorUrl)
            .filter { it.isNotEmpty() }
            .toSet()
    }

    /**
     * Проверяет, пересекаются ли два списка зеркал хотя бы по одному нормализованному URL.
     */
    fun urlsOverlap(firstUrl: String, secondUrl: String): Boolean {
        val firstMirrors = extractCanonicalMirrors(firstUrl)
        if (firstMirrors.isEmpty()) return false
        val secondMirrors = extractCanonicalMirrors(secondUrl)
        return firstMirrors.any { it in secondMirrors }
    }

    /**
     * Стрипит префикс `custom_sub_` при сравнении идентификаторов.
     */
    fun stripCustomSubPrefix(id: String): String {
        val trimmed = id.trim()
        return if (trimmed.startsWith("custom_sub_")) trimmed.removePrefix("custom_sub_") else trimmed
    }

    /**
     * Ищет дубликат подписки в [existing] по ID, пересечению URL-зеркал или через соответствие встроенному
     * дефолту из [defaults], который уже присутствует в [existing].
     */
    fun findDuplicate(
        candidateId: String,
        candidateUrl: String,
        existing: List<CustomSubData>,
        defaults: List<CustomSubData> = emptyList()
    ): CustomSubData? {
        val cleanId = stripCustomSubPrefix(candidateId)
        val directMatch = existing.firstOrNull { item ->
            (cleanId.isNotEmpty() && stripCustomSubPrefix(item.id) == cleanId) ||
                urlsOverlap(item.url, candidateUrl)
        }
        if (directMatch != null) return directMatch

        if (defaults.isNotEmpty()) {
            val matchingDefault = defaults.firstOrNull { def ->
                (cleanId.isNotEmpty() && def.id == cleanId) || urlsOverlap(def.url, candidateUrl)
            }
            if (matchingDefault != null) {
                return existing.firstOrNull { item ->
                    stripCustomSubPrefix(item.id) == matchingDefault.id ||
                        urlsOverlap(item.url, matchingDefault.url)
                }
            }
        }
        return null
    }

    /**
     * Удаляет дубликаты внутри одного списка подписок (по ID и пересечению зеркал URL), сохраняя порядок.
     */
    fun deduplicateList(
        subs: List<CustomSubData>,
        defaults: List<CustomSubData> = emptyList()
    ): Pair<List<CustomSubData>, Boolean> {
        val result = ArrayList<CustomSubData>(subs.size)
        var changed = false
        for (sub in subs) {
            if (sub.url.isBlank()) {
                changed = true
                continue
            }
            if (findDuplicate(sub.id, sub.url, result, defaults) != null) {
                changed = true
                continue
            }
            result.add(sub)
        }
        return result to changed
    }

    /**
     * Объединяет зеркала двух URL-строк (`|`), сохраняя существующий порядок и отбрасывая дубликаты.
     */
    fun mergeUrlMirrors(existingUrl: String, incomingUrl: String): String {
        val seen = HashSet<String>()
        val ordered = ArrayList<String>()
        for (raw in existingUrl.split("|") + incomingUrl.split("|")) {
            val trimmed = raw.trim()
            val canonical = normalizeMirrorUrl(trimmed)
            if (canonical.isNotEmpty() && seen.add(canonical)) {
                ordered.add(trimmed)
            }
        }
        return ordered.joinToString("|")
    }

    /**
     * Выполняет слияние новой/добавляемой подписки с уже существующей [existing], не создавая дубль.
     */
    fun mergeIntoExisting(
        existing: CustomSubData,
        incomingName: String,
        incomingUrl: String,
        incomingFilter: String = "",
        incomingGroupRegex: String = "",
        incomingSharePercent: Int? = null,
        incomingScenarios: List<String> = emptyList()
    ): CustomSubData {
        val mergedScenarios = CustomSubData.normalizeScenarios(
            existing.targetScenarios + incomingScenarios
        )
        return existing.copy(
            name = existing.name.ifBlank { incomingName.trim() },
            url = mergeUrlMirrors(existing.url, incomingUrl),
            filter = existing.filter.ifBlank { incomingFilter.trim() },
            groupRegex = existing.groupRegex.ifBlank { incomingGroupRegex.trim() },
            sharePercent = existing.sharePercent ?: incomingSharePercent,
            enabled = true,
            lastUpdateFailed = false,
            targetScenarios = mergedScenarios,
            userModified = existing.userModified || existing.id.startsWith(RemoteDefaultSubscriptionsSync.DEFAULT_SUB_PREFIX)
        )
    }

    /**
     * Слияние при восстановлении бэкапа:
     * сохраняет уже имеющиеся на устройстве подписки (встроенные и добавленные вручную)
     * и дозаливает из бэкапа только недостающие подписки без дублирования по ID или зеркалам URL.
     */
    fun mergeSubscriptionsFromBackup(
        currentSubs: List<CustomSubData>,
        backupSubs: List<CustomSubData>,
        defaults: List<CustomSubData> = emptyList(),
        removedSubIds: Set<String> = emptySet()
    ): List<CustomSubData> {
        val (baseList, _) = deduplicateList(currentSubs, defaults)
        val merged = baseList.toMutableList()

        for (candidate in backupSubs) {
            val cleanId = stripCustomSubPrefix(candidate.id)
            if (candidate.url.isBlank() || PersonalServersConfig.isPersonalServer(cleanId)) continue
            if (cleanId.startsWith(RemoteDefaultSubscriptionsSync.DEFAULT_SUB_PREFIX) && cleanId in removedSubIds) {
                continue
            }
            if (findDuplicate(cleanId, candidate.url, merged, defaults) != null) {
                continue
            }
            merged.add(if (cleanId != candidate.id) candidate.copy(id = cleanId) else candidate)
        }
        return merged
    }
}
