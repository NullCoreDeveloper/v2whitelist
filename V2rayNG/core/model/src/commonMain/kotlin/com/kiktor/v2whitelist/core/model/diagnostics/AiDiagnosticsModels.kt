package com.kiktor.v2whitelist.core.model.diagnostics

import com.kiktor.v2whitelist.core.model.network.NetworkActivityPolicy

/**
 * Поддерживаемые ИИ-ассистенты для быстрого анализа диагностического лога.
 */
enum class AiProvider(
    val id: String,
    val displayName: String,
    val webUrl: String,
    val androidPackages: List<String>,
    val worksInRuWithoutVpn: Boolean
) {
    CHATGPT(
        id = "chatgpt",
        displayName = "ChatGPT",
        webUrl = "https://chatgpt.com/",
        androidPackages = listOf("com.openai.chatgpt"),
        worksInRuWithoutVpn = false
    ),
    DEEPSEEK(
        id = "deepseek",
        displayName = "DeepSeek",
        webUrl = "https://chat.deepseek.com/",
        androidPackages = listOf("com.deepseek.chat"),
        worksInRuWithoutVpn = true
    ),
    GEMINI(
        id = "gemini",
        displayName = "Gemini",
        webUrl = "https://gemini.google.com/app",
        androidPackages = listOf("com.google.android.apps.bard"),
        worksInRuWithoutVpn = false
    ),
    CLAUDE(
        id = "claude",
        displayName = "Claude",
        webUrl = "https://claude.ai/new",
        androidPackages = listOf("com.anthropic.claude"),
        worksInRuWithoutVpn = false
    ),
    GROK(
        id = "grok",
        displayName = "Grok",
        webUrl = "https://grok.com/",
        androidPackages = listOf("ai.x.grok"),
        worksInRuWithoutVpn = false
    ),
    PERPLEXITY(
        id = "perplexity",
        displayName = "Perplexity",
        webUrl = "https://www.perplexity.ai/",
        androidPackages = listOf("ai.perplexity.app.android"),
        worksInRuWithoutVpn = false
    ),
    QWEN(
        id = "qwen",
        displayName = "Qwen",
        webUrl = "https://chat.qwen.ai/",
        androidPackages = listOf("ai.qwenlm.chat.android"),
        worksInRuWithoutVpn = true
    )
}

/**
 * Краткая диагностическая информация об одной подписке (без URL).
 */
data class AiSubDiagInfo(
    val id: String,
    val name: String,
    val enabled: Boolean,
    val personal: Boolean,
    val serverCount: Int,
    val lastUpdatedStr: String,
    val ageMinutes: Long? = null,
    val failed: Boolean = false
)

/**
 * Сводка рейтинга подписки по данным ЭСАП.
 */
data class AiEsapSubSummary(
    val name: String,
    val score: Double,
    val aliveRatePercent: Int,
    val samples: Int
)

/**
 * Метрики одной стратегии подключения v2w-core.
 */
data class AiStrategyMetricInfo(
    val name: String,
    val score: Double,
    val successRatePercent: Int,
    val avgLatencyMs: Int,
    val attempts: Int
)

/**
 * Снимок анализатора стратегий подключения v2w-core для AI-отчёта.
 */
data class AiStrategyDiagInfo(
    val networkContext: String,
    val bestStrategy: String,
    val preferredStrategy: String,
    val dialStartsPerSec: Int,
    val dialBurst: Int,
    val hedgeDelayMs: Int,
    val totalSuccess: Double,
    val metrics: List<AiStrategyMetricInfo> = emptyList()
)

/**
 * Единый кроссплатформенный снимок состояния приложения для формирования AI-диагностики.
 */
data class AiDiagnosticsSnapshot(
    val platform: String,
    val generatedAt: String,
    val timeZone: String,
    val appVersion: String,
    val osInfo: String,
    val portableMode: Boolean? = null,
    val runtimeState: Map<String, String> = emptyMap(),
    val totalServers: Int = 0,
    val regularServers: Int = 0,
    val personalServers: Int = 0,
    val vipCacheSize: Int = 0,
    val selectedServerInfo: String? = null,
    val subscriptions: List<AiSubDiagInfo> = emptyList(),
    val settings: Map<String, String> = emptyMap(),
    val networkPolicy: NetworkActivityPolicy = NetworkActivityPolicy(),
    val networkAuditEntries: List<String> = emptyList(),
    val esapContext: String? = null,
    val esapTopSubs: List<AiEsapSubSummary> = emptyList(),
    val esapWorstSubs: List<AiEsapSubSummary> = emptyList(),
    val strategyInfo: AiStrategyDiagInfo? = null,
    val recentLogs: List<String> = emptyList(),
    val extraNotes: List<String> = emptyList()
)
