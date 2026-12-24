package com.kiktor.v2whitelist.core.model.diagnostics

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull

const val PROBEL_PATCH_MARKER = "PROBEL-PATCH-V1"

/**
 * Безопасный набор изменяемых настроек, который ИИ может предложить пользователю
 * через блок PROBEL-PATCH-V1. Применяется только после подтверждения в Diff-диалоге.
 */
@Serializable
data class AiSettingsPatch(
    val scenario: String? = null,
    val smartFailover: Boolean? = null,
    val autoFailover: Boolean? = null,
    val v2wCoreEnabled: Boolean? = null,
    val v2wCoreFallback: Boolean? = null,
    val fragmentEnabled: Boolean? = null,
    val subAutoUpdate: Boolean? = null,
    val subUpdateOnlyViaVpn: Boolean? = null,
    val yandexBsUpdate: Boolean? = null,
    val resetLocationFilter: Boolean? = null,
    val networkControlPreset: String? = null,
    val ncSubRoutePolicy: String? = null,
    val ncSubAutoUpdateEnabled: Boolean? = null,
    val ncWhitelistDnsFallbackEnabled: Boolean? = null,
    val ncHeartbeatEnabled: Boolean? = null,
    val ncStartupNetworkCheckEnabled: Boolean? = null,
    val v2wPreferredStrategy: String? = null,
    val v2wDialStartsPerSec: Int? = null,
    val v2wHedgeDelayMs: Int? = null,
    val resetStrategyStats: Boolean? = null
) {
    fun changeCount(): Int {
        var count = 0
        if (scenario != null) count++
        if (smartFailover != null) count++
        if (autoFailover != null) count++
        if (v2wCoreEnabled != null) count++
        if (v2wCoreFallback != null) count++
        if (fragmentEnabled != null) count++
        if (subAutoUpdate != null) count++
        if (subUpdateOnlyViaVpn != null) count++
        if (yandexBsUpdate != null) count++
        if (resetLocationFilter != null) count++
        if (networkControlPreset != null) count++
        if (ncSubRoutePolicy != null) count++
        if (ncSubAutoUpdateEnabled != null) count++
        if (ncWhitelistDnsFallbackEnabled != null) count++
        if (ncHeartbeatEnabled != null) count++
        if (ncStartupNetworkCheckEnabled != null) count++
        if (v2wPreferredStrategy != null) count++
        if (v2wDialStartsPerSec != null) count++
        if (v2wHedgeDelayMs != null) count++
        if (resetStrategyStats != null) count++
        return count
    }
}

/**
 * Результат разбора блока PROBEL-PATCH-V1 с отчётом об отброшенных и подозрительных полях.
 */
data class AiPatchParseResult(
    val patch: AiSettingsPatch,
    val ignoredUnknownKeys: List<String> = emptyList(),
    val rejectedUnsafeKeys: List<String> = emptyList(),
    val validationWarnings: List<String> = emptyList()
)

/**
 * Парсер безопасных AI-патчей настроек со строгим белым списком ключей и валидацией значений.
 */
object AiSettingsPatchParser {
    private val jsonParser = Json { ignoreUnknownKeys = true }

    private val allowedScenarios = setOf(
        "AUTO", "VPN_BLACKLIST", "WHITELIST", "YOUTUBE", "KEEP_CURRENT"
    )
    private val allowedNcPresets = setOf("STANDARD", "RESTRAINED", "MINIMUM")
    private val allowedRoutePolicies = setOf("AUTO", "VPN_ONLY", "DIRECT_ONLY")
    private val allowedStrategies = setOf("", "direct", "tcp", "record")

    private val unsafeKeys = setOf(
        "allowInsecure",
        "globalSni",
        "cloudflareIp",
        "subscriptions",
        "servers",
        "customSubs",
        "exitNode",
        "customEndpointUrl",
        "webdav",
        "password",
        "backupPassword",
        "killSwitch",
        "perAppProxy"
    )

    private val unsafeKeysLower = unsafeKeys.map { it.lowercase() }.toSet()

    fun containsPatch(rawText: String?): Boolean {
        if (rawText.isNullOrBlank()) return false
        return rawText.indexOf(PROBEL_PATCH_MARKER, ignoreCase = true) >= 0
    }

    fun parse(rawText: String?): Result<AiPatchParseResult> {
        if (rawText.isNullOrBlank()) {
            return Result.failure(IllegalArgumentException("Буфер обмена пуст"))
        }
        val markerIdx = rawText.indexOf(PROBEL_PATCH_MARKER, ignoreCase = true)
        if (markerIdx < 0) {
            return Result.failure(IllegalArgumentException("Блок $PROBEL_PATCH_MARKER не найден"))
        }
        val jsonSlice = extractFirstJsonObject(rawText, markerIdx + PROBEL_PATCH_MARKER.length)
            ?: return Result.failure(IllegalArgumentException("После $PROBEL_PATCH_MARKER не найден JSON-объект"))

        val root = runCatching { jsonParser.parseToJsonElement(jsonSlice) as? JsonObject }
            .getOrElse { e ->
                return Result.failure(IllegalArgumentException("Некорректный JSON в патче: ${e.message}"))
            }
            ?: return Result.failure(IllegalArgumentException("Ожидался JSON-объект в блоке $PROBEL_PATCH_MARKER"))

        var scenario: String? = null
        var smartFailover: Boolean? = null
        var autoFailover: Boolean? = null
        var v2wCoreEnabled: Boolean? = null
        var v2wCoreFallback: Boolean? = null
        var fragmentEnabled: Boolean? = null
        var subAutoUpdate: Boolean? = null
        var subUpdateOnlyViaVpn: Boolean? = null
        var yandexBsUpdate: Boolean? = null
        var resetLocationFilter: Boolean? = null
        var networkControlPreset: String? = null
        var ncSubRoutePolicy: String? = null
        var ncSubAutoUpdateEnabled: Boolean? = null
        var ncWhitelistDnsFallbackEnabled: Boolean? = null
        var ncHeartbeatEnabled: Boolean? = null
        var ncStartupNetworkCheckEnabled: Boolean? = null
        var v2wPreferredStrategy: String? = null
        var v2wDialStartsPerSec: Int? = null
        var v2wHedgeDelayMs: Int? = null
        var resetStrategyStats: Boolean? = null

        val ignoredUnknownKeys = mutableListOf<String>()
        val rejectedUnsafeKeys = mutableListOf<String>()
        val warnings = mutableListOf<String>()

        for ((key, value) in root.entries) {
            if (key.lowercase() in unsafeKeysLower) {
                rejectedUnsafeKeys.add(key)
                continue
            }
            when (key) {
                "scenario" -> {
                    val v = readStrictString(value)?.trim()?.uppercase()
                    if (v != null && v in allowedScenarios) {
                        scenario = v
                    } else {
                        warnings.add("Недопустимое значение scenario")
                    }
                }
                "smartFailover" -> smartFailover = readStrictBoolean(value, key, warnings)
                "autoFailover" -> autoFailover = readStrictBoolean(value, key, warnings)
                "v2wCoreEnabled" -> v2wCoreEnabled = readStrictBoolean(value, key, warnings)
                "v2wCoreFallback" -> v2wCoreFallback = readStrictBoolean(value, key, warnings)
                "fragmentEnabled" -> fragmentEnabled = readStrictBoolean(value, key, warnings)
                "subAutoUpdate" -> subAutoUpdate = readStrictBoolean(value, key, warnings)
                "subUpdateOnlyViaVpn" -> subUpdateOnlyViaVpn = readStrictBoolean(value, key, warnings)
                "yandexBsUpdate" -> yandexBsUpdate = readStrictBoolean(value, key, warnings)
                "resetLocationFilter" -> resetLocationFilter = readStrictBoolean(value, key, warnings)
                "networkControlPreset" -> {
                    val v = readStrictString(value)?.trim()?.uppercase()
                    if (v != null && v in allowedNcPresets) {
                        networkControlPreset = v
                    } else {
                        warnings.add("Недопустимое значение networkControlPreset")
                    }
                }
                "ncSubRoutePolicy" -> {
                    val v = readStrictString(value)?.trim()?.uppercase()
                    if (v != null && v in allowedRoutePolicies) {
                        ncSubRoutePolicy = v
                    } else {
                        warnings.add("Недопустимое значение ncSubRoutePolicy")
                    }
                }
                "ncSubAutoUpdateEnabled" -> ncSubAutoUpdateEnabled = readStrictBoolean(value, key, warnings)
                "ncWhitelistDnsFallbackEnabled" -> ncWhitelistDnsFallbackEnabled = readStrictBoolean(value, key, warnings)
                "ncHeartbeatEnabled" -> ncHeartbeatEnabled = readStrictBoolean(value, key, warnings)
                "ncStartupNetworkCheckEnabled" -> ncStartupNetworkCheckEnabled = readStrictBoolean(value, key, warnings)
                "v2wPreferredStrategy" -> {
                    val raw = readStrictString(value)?.trim()?.lowercase()
                    val normalized = if (raw == "auto") "" else raw
                    if (normalized != null && normalized in allowedStrategies) {
                        v2wPreferredStrategy = normalized
                    } else {
                        warnings.add("Недопустимое значение v2wPreferredStrategy")
                    }
                }
                "v2wDialStartsPerSec" -> {
                    val v = readStrictInt(value)
                    if (v != null && (v == 0 || v in 10..200)) {
                        v2wDialStartsPerSec = v
                    } else {
                        warnings.add("v2wDialStartsPerSec должен быть 0 или в диапазоне 10..200")
                    }
                }
                "v2wHedgeDelayMs" -> {
                    val v = readStrictInt(value)
                    if (v != null && (v == 0 || v in 200..3000)) {
                        v2wHedgeDelayMs = v
                    } else {
                        warnings.add("v2wHedgeDelayMs должен быть 0 или в диапазоне 200..3000")
                    }
                }
                "resetStrategyStats" -> resetStrategyStats = readStrictBoolean(value, key, warnings)
                else -> ignoredUnknownKeys.add(key)
            }
        }

        val patch = AiSettingsPatch(
            scenario = scenario,
            smartFailover = smartFailover,
            autoFailover = autoFailover,
            v2wCoreEnabled = v2wCoreEnabled,
            v2wCoreFallback = v2wCoreFallback,
            fragmentEnabled = fragmentEnabled,
            subAutoUpdate = subAutoUpdate,
            subUpdateOnlyViaVpn = subUpdateOnlyViaVpn,
            yandexBsUpdate = yandexBsUpdate,
            resetLocationFilter = resetLocationFilter,
            networkControlPreset = networkControlPreset,
            ncSubRoutePolicy = ncSubRoutePolicy,
            ncSubAutoUpdateEnabled = ncSubAutoUpdateEnabled,
            ncWhitelistDnsFallbackEnabled = ncWhitelistDnsFallbackEnabled,
            ncHeartbeatEnabled = ncHeartbeatEnabled,
            ncStartupNetworkCheckEnabled = ncStartupNetworkCheckEnabled,
            v2wPreferredStrategy = v2wPreferredStrategy,
            v2wDialStartsPerSec = v2wDialStartsPerSec,
            v2wHedgeDelayMs = v2wHedgeDelayMs,
            resetStrategyStats = resetStrategyStats
        )

        if (patch.changeCount() == 0) {
            return Result.failure(IllegalArgumentException("В блоке $PROBEL_PATCH_MARKER нет допустимых изменений"))
        }

        return Result.success(
            AiPatchParseResult(
                patch = patch,
                ignoredUnknownKeys = ignoredUnknownKeys,
                rejectedUnsafeKeys = rejectedUnsafeKeys,
                validationWarnings = warnings
            )
        )
    }

    private fun readStrictBoolean(element: JsonElement, key: String, warnings: MutableList<String>): Boolean? {
        val prim = element as? JsonPrimitive
        val boolVal = if (prim != null && !prim.isString) prim.booleanOrNull else null
        if (boolVal == null) {
            warnings.add("Ожидалось true/false для $key")
        }
        return boolVal
    }

    private fun readStrictString(element: JsonElement): String? {
        val prim = element as? JsonPrimitive
        return if (prim != null && prim.isString) prim.content else null
    }

    private fun readStrictInt(element: JsonElement): Int? {
        val prim = element as? JsonPrimitive
        if (prim == null || prim.isString) return null
        val text = prim.content
        if (text.contains('.') || text.contains('e', ignoreCase = true)) return null
        return prim.intOrNull
    }

    /**
     * Извлекает первый сбалансированный JSON-объект `{...}` после маркера,
     * корректно пропуская скобки внутри строковых литералов.
     */
    private fun extractFirstJsonObject(text: String, startOffset: Int): String? {
        val openIdx = text.indexOf('{', startIndex = startOffset.coerceAtLeast(0))
        if (openIdx < 0) return null

        var depth = 0
        var inString = false
        var escaped = false
        for (i in openIdx until text.length) {
            val ch = text[i]
            if (escaped) {
                escaped = false
                continue
            }
            if (inString) {
                if (ch == '\\') {
                    escaped = true
                } else if (ch == '"') {
                    inString = false
                }
                continue
            }
            when (ch) {
                '"' -> inString = true
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) {
                        return text.substring(openIdx, i + 1)
                    }
                }
            }
        }
        return null
    }
}
