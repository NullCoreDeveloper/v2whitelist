package com.kiktor.v2whitelist.helper

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.kiktor.v2whitelist.core.model.PersonalServersConfig
import com.kiktor.v2whitelist.core.subscription.defaults.DefaultSubscriptions
import com.kiktor.v2whitelist.core.subscription.defaults.SubscriptionDeduplicator
import com.kiktor.v2whitelist.core.subscription.model.CustomSubData
import com.kiktor.v2whitelist.dto.BackupData
import com.kiktor.v2whitelist.dto.SubscriptionCache
import com.kiktor.v2whitelist.dto.SubscriptionItem

/**
 * Восстанавливает подписки из бэкапов и MMKV-сохранений, созданных в старых release-сборках
 * с R8-обфускацией имён полей (a, b, c...), а также отфильтровывает пустые/битые записи без URL.
 */
object LegacySubBackupRecovery {

    private val gson = Gson()
    private val NUMERIC_ID_REGEX = Regex("^\\d{10,}$")
    private val SCENARIO_NAMES = setOf(
        CustomSubData.SCENARIO_WHITELIST,
        CustomSubData.SCENARIO_BLACKLIST,
        CustomSubData.SCENARIO_YOUTUBE
    )

    data class ParseCustomSubsResult(
        val items: List<CustomSubData>,
        val modifiedOrSanitized: Boolean
    )

    /**
     * Разбирает JSON-массив подписок `PREF_CUSTOM_SUB_URLS` / `customSubscriptions`.
     * Восстанавливает обфусцированные объекты и удаляет битые записи с пустым URL.
     */
    fun parseCustomSubArray(rawJson: String?): ParseCustomSubsResult {
        if (rawJson.isNullOrBlank()) return ParseCustomSubsResult(emptyList(), false)
        val arr = runCatching {
            val el = JsonParser.parseString(rawJson)
            if (el.isJsonArray) el.asJsonArray else null
        }.getOrNull() ?: return ParseCustomSubsResult(emptyList(), false)

        return parseCustomSubJsonArray(arr)
    }

    fun parseCustomSubJsonArray(arr: JsonArray): ParseCustomSubsResult {
        val result = ArrayList<CustomSubData>(arr.size())
        var modified = false

        for (el in arr) {
            if (!el.isJsonObject) {
                modified = true
                continue
            }
            val obj = el.asJsonObject
            val hasStandardKeys = obj.has("url") || obj.has("id")
            val parsed: CustomSubData? = if (hasStandardKeys) {
                runCatching { gson.fromJson(obj, CustomSubData::class.java) }.getOrNull()
            } else {
                modified = true
                recoverObfuscatedCustomSub(obj)
            }

            if (parsed == null || parsed.url.isBlank()) {
                modified = true
                continue
            }
            if (PersonalServersConfig.isPersonalServer(parsed.id)) {
                continue
            }

            val normalizedUrl = parsed.url.trim()
            var resolvedId = SubscriptionDeduplicator.stripCustomSubPrefix(parsed.id)
            if (resolvedId.isEmpty()) {
                resolvedId = findDefaultByMirrorUrl(normalizedUrl)?.id
                    ?: "migrated_${normalizedUrl.hashCode().toUInt()}"
                modified = true
            }
            val defaultMatch = DefaultSubscriptions.PREPOPULATED_SUBS.find { it.id == resolvedId }
            val resolvedName = parsed.name.trim().ifEmpty {
                defaultMatch?.name ?: "Subscription"
            }
            val resolvedScenarios = CustomSubData.normalizeScenarios(
                parsed.targetScenarios.ifEmpty { defaultMatch?.targetScenarios ?: emptyList() }
            )
            val resolvedRegex = parsed.groupRegex.ifEmpty { defaultMatch?.groupRegex ?: "" }

            if (SubscriptionDeduplicator.findDuplicate(resolvedId, normalizedUrl, result, DefaultSubscriptions.PREPOPULATED_SUBS) != null) {
                modified = true
                continue
            }

            result.add(
                parsed.copy(
                    id = resolvedId,
                    name = resolvedName,
                    url = normalizedUrl,
                    groupRegex = resolvedRegex,
                    lastUpdated = if (parsed.enabled) parsed.lastUpdated else 0L,
                    lastUpdateFailed = if (parsed.enabled) parsed.lastUpdateFailed else false,
                    targetScenarios = resolvedScenarios
                )
            )
        }
        return ParseCustomSubsResult(result, modified)
    }

    /**
     * Восстанавливает отдельный обфусцированный JSON-объект `CustomSubData` / `CustomSubItem`.
     */
    fun recoverObfuscatedCustomSub(obj: JsonObject): CustomSubData? {
        val entries = obj.entrySet().sortedBy { it.key }
        val stringEntries = entries.mapNotNull { (k, v) ->
            if (v.isJsonPrimitive && v.asJsonPrimitive.isString) k to v.asString.trim() else null
        }

        val url = stringEntries.firstOrNull { (_, s) ->
            s.contains("https://", ignoreCase = true) || s.contains("http://", ignoreCase = true)
        }?.second ?: return null

        val explicitId = stringEntries.firstOrNull { (_, s) ->
            s.startsWith("def_") || s.startsWith("custom_sub_") || NUMERIC_ID_REGEX.matches(s)
        }?.second
        val defaultMatch = if (explicitId != null) {
            DefaultSubscriptions.PREPOPULATED_SUBS.find { it.id == explicitId }
        } else {
            findDefaultByMirrorUrl(url)
        }
        val id = explicitId ?: defaultMatch?.id ?: "migrated_${url.hashCode().toUInt()}"

        val remainingStrings = stringEntries
            .map { it.second }
            .filter { it.isNotEmpty() && it != url && it != id }

        val groupRegex = remainingStrings.firstOrNull { s ->
            looksLikeRegex(s) && runCatching { Regex(s) }.isSuccess
        } ?: defaultMatch?.groupRegex ?: ""

        val name = remainingStrings.firstOrNull { s -> s != groupRegex }
            ?: defaultMatch?.name
            ?: "Subscription"

        var scenarios: List<String> = emptyList()
        for ((_, v) in entries) {
            if (v.isJsonArray) {
                val arrStrings = v.asJsonArray.mapNotNull { item ->
                    if (item.isJsonPrimitive && item.asJsonPrimitive.isString) item.asString.trim() else null
                }
                if (arrStrings.isNotEmpty() && arrStrings.all { it in SCENARIO_NAMES }) {
                    scenarios = CustomSubData.normalizeScenarios(arrStrings)
                    break
                }
            }
        }
        if (scenarios.isEmpty() && defaultMatch != null) {
            scenarios = defaultMatch.targetScenarios
        }

        val booleans = entries.mapNotNull { (_, v) ->
            if (v.isJsonPrimitive && v.asJsonPrimitive.isBoolean) v.asBoolean else null
        }
        val enabled = booleans.getOrNull(0) ?: true
        val lastUpdateFailed = if (enabled) (booleans.getOrNull(1) ?: false) else false

        val lastUpdated = entries.mapNotNull { (_, v) ->
            if (v.isJsonPrimitive && v.asJsonPrimitive.isNumber) runCatching { v.asLong }.getOrNull() else null
        }.firstOrNull { it in 1_500_000_000_000L..4_000_000_000_000L } ?: 0L

        return CustomSubData(
            id = id,
            name = name,
            url = url,
            groupRegex = groupRegex,
            enabled = enabled,
            lastUpdated = if (enabled) lastUpdated else 0L,
            lastUpdateFailed = lastUpdateFailed,
            targetScenarios = scenarios
        )
    }

    /**
     * Разбирает JSON-файл `BackupData` с поддержкой восстановления обфусцированных
     * `customSubscriptions` и `subscriptions` (`SubscriptionCache`) из старых release-сборок.
     */
    fun parseBackupDataFromJson(rawText: String): BackupData? {
        val rootEl = runCatching { JsonParser.parseString(rawText) }.getOrNull() ?: return null
        if (!rootEl.isJsonObject) return null
        val root = rootEl.asJsonObject

        val base = runCatching { gson.fromJson(root, BackupData::class.java) }.getOrNull() ?: return null

        val recoveredCustomSubs = root.get("customSubscriptions")?.takeIf { it.isJsonArray }?.let { el ->
            parseCustomSubJsonArray(el.asJsonArray).items
        } ?: base.customSubscriptions

        val recoveredSubCaches = root.get("subscriptions")?.takeIf { it.isJsonArray }?.let { el ->
            parseSubscriptionCacheArray(el.asJsonArray)
        } ?: base.subscriptions

        return base.copy(
            subscriptions = recoveredSubCaches,
            customSubscriptions = recoveredCustomSubs
        )
    }

    private fun parseSubscriptionCacheArray(arr: JsonArray): List<SubscriptionCache> {
        val out = ArrayList<SubscriptionCache>(arr.size())
        for (el in arr) {
            if (!el.isJsonObject) continue
            val obj = el.asJsonObject
            if (obj.has("guid") && obj.has("subscription")) {
                val parsed = runCatching { gson.fromJson(obj, SubscriptionCache::class.java) }.getOrNull()
                if (parsed != null && !parsed.guid.isNullOrBlank()) {
                    out.add(parsed)
                }
                continue
            }
            // Обфусцированный SubscriptionCache: одно поле String (guid), второе JsonObject (SubscriptionItem)
            var guid: String? = null
            var subObj: JsonObject? = null
            for ((_, v) in obj.entrySet()) {
                when {
                    guid == null && v.isJsonPrimitive && v.asJsonPrimitive.isString -> guid = v.asString.trim()
                    subObj == null && v.isJsonObject -> subObj = v.asJsonObject
                }
            }
            if (!guid.isNullOrBlank() && subObj != null) {
                val subItem = runCatching { gson.fromJson(subObj, SubscriptionItem::class.java) }.getOrNull()
                if (subItem != null) {
                    out.add(SubscriptionCache(guid, subItem))
                }
            }
        }
        return out
    }

    private fun findDefaultByMirrorUrl(url: String): CustomSubData? {
        if (SubscriptionDeduplicator.extractCanonicalMirrors(url).isEmpty()) return null
        return DefaultSubscriptions.PREPOPULATED_SUBS.firstOrNull { def ->
            SubscriptionDeduplicator.urlsOverlap(def.url, url)
        }
    }

    private val REGEX_CHAR_CLASS = Regex("""\[[^\]@\s]*[a-zA-Z0-9]-[a-zA-Z0-9][^\]\s]*\]""")

    private fun looksLikeRegex(value: String): Boolean {
        if (value.contains("[@")) return false
        return value.startsWith("(?") ||
            value.contains("\\b") ||
            value.contains("\\s") ||
            value.contains("\\d") ||
            value.contains("\\[") ||
            value.contains("(.*") ||
            REGEX_CHAR_CLASS.containsMatchIn(value)
    }
}
