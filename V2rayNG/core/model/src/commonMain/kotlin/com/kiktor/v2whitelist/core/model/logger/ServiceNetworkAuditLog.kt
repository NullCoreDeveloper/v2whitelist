package com.kiktor.v2whitelist.core.model.logger

import com.kiktor.v2whitelist.core.model.currentTimeMillis
import com.kiktor.v2whitelist.core.model.formatLocalTime
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Модуль-источник служебного сетевого запроса.
 */
enum class ServiceNetworkModule(val label: String) {
    HEARTBEAT("Heartbeat"),
    NETWORK_CHECK("NetworkCheck"),
    SUBSCRIPTION("Subscription"),
    REMOTE_DEFAULTS("DefaultsSync"),
    APP_UPDATE("AppUpdate"),
    GEO_ASSETS("GeoAssets"),
    EXIT_IP("ExitIP"),
    MULTI_TUNNEL("MultiTunnel"),
    VIP_CACHE("VipCache"),
    TUN_SELF_TEST("TunSelfTest"),
    WARP("WARP"),
    OTHER("Other")
}

/**
 * Маршрут выполнения служебного запроса.
 */
enum class NetworkAuditRoute(val label: String) {
    DIRECT("DIRECT"),
    VPN("VPN"),
    BLOCKED("BLOCKED")
}

/**
 * Результат выполнения служебного запроса.
 */
enum class NetworkAuditStatus(val label: String) {
    OK("OK"),
    ERROR("ERROR"),
    BLOCKED_BY_POLICY("BLOCKED_BY_POLICY")
}

/**
 * Запись локального журнала служебных сетевых обращений.
 */
data class NetworkAuditEntry(
    val id: Long,
    val timestampMs: Long,
    val module: ServiceNetworkModule,
    val host: String,
    val route: NetworkAuditRoute,
    val status: NetworkAuditStatus,
    val detail: String = ""
)

/**
 * Кольцевой буфер служебных сетевых запросов строго в RAM (без записи на диск).
 * Позволяет пользователю видеть все внешние обращения приложения, их маршрут и срабатывания политики.
 */
object ServiceNetworkAuditLog {
    const val MAX_ENTRIES = 250

    private val _entries = MutableStateFlow<List<NetworkAuditEntry>>(emptyList())
    val entries: StateFlow<List<NetworkAuditEntry>> = _entries.asStateFlow()

    /**
     * Опциональный форвардер для пересылки событий из фонового процесса (например, Android :RunSoLibV2RayDaemon)
     * в главный процесс UI.
     */
    var forwardHandler: ((NetworkAuditEntry) -> Unit)? = null

    /**
     * Фиксирует попытку или факт служебного сетевого запроса.
     */
    fun record(
        module: ServiceNetworkModule,
        hostOrUrl: String,
        route: NetworkAuditRoute,
        status: NetworkAuditStatus,
        detail: String = "",
        forward: Boolean = true
    ) {
        val now = currentTimeMillis()
        val safeHost = extractSafeHost(hostOrUrl)
        val safeDetail = GeekModeLogger.sanitizeLogLine(detail).take(160)
        var createdEntry: NetworkAuditEntry? = null

        _entries.update { current ->
            val nextId = (current.firstOrNull()?.id ?: 0L) + 1L
            val entry = NetworkAuditEntry(
                id = nextId,
                timestampMs = now,
                module = module,
                host = safeHost,
                route = route,
                status = status,
                detail = safeDetail
            )
            createdEntry = entry
            val updated = ArrayList<NetworkAuditEntry>(minOf(current.size + 1, MAX_ENTRIES))
            updated.add(entry)
            val limit = MAX_ENTRIES - 1
            for (i in 0 until minOf(current.size, limit)) {
                updated.add(current[i])
            }
            updated
        }
        if (forward) {
            createdEntry?.let { entry -> forwardHandler?.invoke(entry) }
        }
    }

    fun snapshot(): List<NetworkAuditEntry> = _entries.value

    fun clear() {
        _entries.value = emptyList()
    }

    fun exportText(): String {
        val list = _entries.value
        if (list.isEmpty()) return ""
        return list.joinToString("\n") { entry ->
            val time = formatTime(entry.timestampMs)
            val suffix = if (entry.detail.isNotBlank()) " | ${entry.detail}" else ""
            "[$time] [${entry.module.label}] ${entry.route.label} ${entry.status.label} ${entry.host}$suffix"
        }
    }

    fun formatTime(millis: Long): String = formatLocalTime(millis)

    private fun extractSafeHost(raw: String): String {
        val sanitized = GeekModeLogger.sanitizeLogLine(raw.trim())
        if (sanitized.isEmpty()) return "unknown"
        // Поддерживаем списки вида "https://google.com/..., https://ya.ru/..." —
        // извлекаем безопасный хост из каждого элемента, чтобы второй URL не обрезался до "https:".
        val parts = sanitized.split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { extractSingleHost(it) }
        return if (parts.isEmpty()) sanitized.take(64) else parts.joinToString(", ")
    }

    private fun extractSingleHost(item: String): String {
        val afterScheme = item.substringAfter("://", item)
        val authority = afterScheme.substringBefore('/').substringBefore('?').substringBefore('#')
        val withoutUserInfo = authority.substringAfterLast('@', authority)
        return withoutUserInfo.ifBlank { item.take(64) }
    }
}
