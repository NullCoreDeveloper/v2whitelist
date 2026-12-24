package com.kiktor.v2whitelist.core.model.diagnostics

import kotlin.math.roundToInt

/**
 * Форматировщик текстового AI-отчёта со встроенной шпаргалкой по «ПроБел»
 * и схемой безопасного патча настроек PROBEL-PATCH-V1.
 */
object AiDiagnosticsFormatter {
    const val MAX_RECENT_LOGS = 120
    const val MAX_AUDIT_ENTRIES = 25
    private const val STALE_SUB_MINUTES = 24L * 60L

    fun format(snapshot: AiDiagnosticsSnapshot): String {
        val sb = StringBuilder()

        appendAiInstructions(sb)
        sb.appendLine()
        sb.appendLine("================ DIAGNOSTICS SNAPSHOT ================")
        sb.appendLine()

        appendDeviceSection(sb, snapshot)
        appendRuntimeSection(sb, snapshot)
        appendServersSection(sb, snapshot)
        appendSubscriptionsSection(sb, snapshot)
        appendSettingsSection(sb, snapshot)
        appendNetworkControlSection(sb, snapshot)
        appendEsapSection(sb, snapshot)
        appendStrategySection(sb, snapshot)
        appendRecentLogsSection(sb, snapshot)

        return sb.toString().trimEnd()
    }

    private fun appendAiInstructions(sb: StringBuilder) {
        sb.appendLine("=== ИНСТРУКЦИЯ ДЛЯ ИИ-АССИСТЕНТА ===")
        sb.appendLine("Ты помогаешь пользователю VPN-клиента «ПроБел» (v2whitelist) разобрать диагностический снимок и дать конкретные шаги решения на русском языке.")
        sb.appendLine()
        sb.appendLine("Словарь терминов ПроБел:")
        sb.appendLine("- БС (WHITELIST) — режим белых списков РФ (глушилки/шатдаун); ЧС (VPN_BLACKLIST) — обычный обход блокировок; AUTO — автовыбор.")
        sb.appendLine("- checkInternetStatus: 0 = online, 1 = БС/ограниченный доступ, -1 = offline.")
        sb.appendLine("- ЭСАП — эвристическо-статистический анализатор подписок (оценка источников по прошлым сканам).")
        sb.appendLine("- v2w-core — быстрый сканер узлов со стратегиями подключения direct (без фрагментации), tcp (фрагментация TCP), record (TLS-фрагментация).")
        sb.appendLine("- dialStartsPerSec — лимит стартов новых соединений в секунду (0 = без лимита); hedgeDelayMs — задержка запуска параллельной стратегии (0 = выкл).")
        sb.appendLine("- Контроль сети (NetworkActivityPolicy) — политики служебных запросов (AUTO / VPN_ONLY / DIRECT_ONLY). Если там стоит VPN_ONLY или выключено обновление/DNS fallback, запросы блокируются (BLOCKED_BY_POLICY в журнале).")
        sb.appendLine()
        sb.appendLine("Чеклист диагностики (проверь по порядку):")
        sb.appendLine("1. Подписки: возраст (age), failed=true, 0 серверов, включён ли subUpdateOnlyViaVpn / ncSubRoutePolicy=VPN_ONLY при выключенном VPN.")
        sb.appendLine("2. Контроль сети: нет ли жёстких ограничений или записей BLOCKED_BY_POLICY / ERROR в журнале.")
        sb.appendLine("3. Фильтры и сценарий: не включён ли пустой/узкий locationFilter, корректно ли выбран сценарий (БС/ЧС/AUTO).")
        sb.appendLine("4. Перегрузка серверов vs DPI: по статистике стратегий v2w-core (работает ли tcp/record лучше direct), пингу, времени суток и хвосту логов.")
        sb.appendLine("5. Окружение: на Desktop — наличие бинарников (xray, v2w-core, tun2socks, v2w-service); на Android — VPN/TUN, ошибки сервиса.")
        sb.appendLine()
        sb.appendLine("Если нужно изменить настройки приложения, в конце ответа выдай ОДИН блок строго такого формата (не выдавай блок, если менять ничего не требуется):")
        sb.appendLine(PROBEL_PATCH_MARKER)
        sb.appendLine("""{"subUpdateOnlyViaVpn": false, "networkControlPreset": "STANDARD"}""")
        sb.appendLine()
        sb.appendLine("Разрешённые ключи для $PROBEL_PATCH_MARKER (используй ТОЛЬКО нужные):")
        sb.appendLine("- scenario: \"AUTO\" | \"VPN_BLACKLIST\" | \"WHITELIST\" | \"YOUTUBE\" | \"KEEP_CURRENT\"")
        sb.appendLine("- smartFailover, autoFailover, v2wCoreEnabled, v2wCoreFallback, fragmentEnabled: true/false")
        sb.appendLine("- subAutoUpdate, subUpdateOnlyViaVpn, yandexBsUpdate, resetLocationFilter: true/false")
        sb.appendLine("- networkControlPreset: \"STANDARD\" | \"RESTRAINED\" | \"MINIMUM\"")
        sb.appendLine("- ncSubRoutePolicy: \"AUTO\" | \"VPN_ONLY\" | \"DIRECT_ONLY\"")
        sb.appendLine("- ncSubAutoUpdateEnabled, ncWhitelistDnsFallbackEnabled, ncHeartbeatEnabled, ncStartupNetworkCheckEnabled: true/false")
        sb.appendLine("- v2wPreferredStrategy: \"auto\" | \"direct\" | \"tcp\" | \"record\"")
        sb.appendLine("- v2wDialStartsPerSec: 0 или 10..200; v2wHedgeDelayMs: 0 или 200..3000; resetStrategyStats: true/false")
        sb.appendLine("Обязательно напомни пользователю: скопировать блок $PROBEL_PATCH_MARKER и применить его в GeekMode через кнопку «Применить AI-патч из буфера» (на Android также можно зажать кнопку сканера QR).")
        sb.appendLine("Не придумывай несуществующие ключи, URL или конфиги. Всю личную информацию клиент уже скрыл.")
    }

    private fun appendDeviceSection(sb: StringBuilder, snapshot: AiDiagnosticsSnapshot) {
        sb.appendLine("[DEVICE & APP]")
        sb.appendLine("platform=${sanitize(snapshot.platform)}")
        sb.appendLine("appVersion=${sanitize(snapshot.appVersion)}")
        sb.appendLine("os=${sanitize(snapshot.osInfo)}")
        sb.appendLine("generatedAt=${sanitize(snapshot.generatedAt)}")
        sb.appendLine("timeZone=${sanitize(snapshot.timeZone)}")
        snapshot.portableMode?.let { sb.appendLine("portableMode=$it") }
        sb.appendLine()
    }

    private fun appendRuntimeSection(sb: StringBuilder, snapshot: AiDiagnosticsSnapshot) {
        sb.appendLine("[RUNTIME & NETWORK]")
        if (snapshot.runtimeState.isEmpty() && snapshot.extraNotes.isEmpty()) {
            sb.appendLine("(empty)")
        } else {
            snapshot.runtimeState.forEach { (k, v) ->
                sb.appendLine("${sanitize(k)}=${sanitize(v)}")
            }
            snapshot.extraNotes.forEach { note ->
                sb.appendLine("note=${sanitize(note)}")
            }
        }
        sb.appendLine()
    }

    private fun appendServersSection(sb: StringBuilder, snapshot: AiDiagnosticsSnapshot) {
        sb.appendLine("[SERVERS]")
        sb.appendLine(
            "total=${snapshot.totalServers}, regular=${snapshot.regularServers}, " +
                "personal=${snapshot.personalServers}, vipCache=${snapshot.vipCacheSize}"
        )
        sb.appendLine("selected=${snapshot.selectedServerInfo?.let { sanitize(it) } ?: "(none)"}")
        sb.appendLine()
    }

    private fun appendSubscriptionsSection(sb: StringBuilder, snapshot: AiDiagnosticsSnapshot) {
        val subs = snapshot.subscriptions
        val enabledCount = subs.count { it.enabled }
        val failedCount = subs.count { it.failed }
        val staleCount = subs.count { it.enabled && !it.personal && (it.ageMinutes == null || it.ageMinutes >= STALE_SUB_MINUTES) }

        sb.appendLine("[SUBSCRIPTIONS]")
        sb.appendLine("count=${subs.size}, enabled=$enabledCount, failed=$failedCount, staleOver24h=$staleCount")
        if (subs.isEmpty()) {
            sb.appendLine("(none)")
        } else {
            subs.forEach { sub ->
                val displayName = AiDiagnosticsSanitizer.redactPersonalName(sub.name, sub.personal)
                val agePart = formatAge(sub.ageMinutes)
                sb.appendLine(
                    "- name='$displayName', enabled=${sub.enabled}, personal=${sub.personal}, " +
                        "servers=${sub.serverCount}, lastUpdated=${sanitize(sub.lastUpdatedStr)}, " +
                        "age=$agePart, failed=${sub.failed}"
                )
            }
        }
        sb.appendLine()
    }

    private fun appendSettingsSection(sb: StringBuilder, snapshot: AiDiagnosticsSnapshot) {
        sb.appendLine("[SETTINGS]")
        if (snapshot.settings.isEmpty()) {
            sb.appendLine("(empty)")
        } else {
            snapshot.settings.forEach { (k, v) ->
                sb.appendLine("${sanitize(k)}=${sanitize(v)}")
            }
        }
        sb.appendLine()
    }

    private fun appendNetworkControlSection(sb: StringBuilder, snapshot: AiDiagnosticsSnapshot) {
        val p = snapshot.networkPolicy
        sb.appendLine("[NETWORK CONTROL POLICY]")
        sb.appendLine("preset=${p.preset}")
        sb.appendLine("subAutoUpdateEnabled=${p.subAutoUpdateEnabled}, subUpdateIntervalMinutes=${p.subUpdateIntervalMinutes}, subRoutePolicy=${p.subRoutePolicy}")
        sb.appendLine("allowExternalVpnForVpnOnly=${p.allowExternalVpnForVpnOnly}")
        sb.appendLine("appUpdateRoutePolicy=${p.appUpdateRoutePolicy}, geoRoutePolicy=${p.geoRoutePolicy}")
        sb.appendLine("heartbeatEnabled=${p.heartbeatEnabled}, heartbeatIntervalSec=${p.heartbeatIntervalSec}")
        sb.appendLine("startupNetworkCheckEnabled=${p.startupNetworkCheckEnabled}, networkArbitrationEnabled=${p.networkArbitrationEnabled}")
        sb.appendLine("whitelistDnsFallbackEnabled=${p.whitelistDnsFallbackEnabled}")
        sb.appendLine("exitIpPolicy=${p.exitIpPolicy}, exitIpRoutePolicy=${p.exitIpRoutePolicy}")
        sb.appendLine("winTunSelfTestPolicy=${p.winTunSelfTestPolicy}, otherServiceRoutePolicy=${p.otherServiceRoutePolicy}")
        sb.appendLine()

        sb.appendLine("[NETWORK CONTROL AUDIT]")
        val audit = snapshot.networkAuditEntries.take(MAX_AUDIT_ENTRIES)
        if (audit.isEmpty()) {
            sb.appendLine("(no recent blocked/error entries)")
        } else {
            audit.forEach { entry -> sb.appendLine(sanitize(entry)) }
        }
        sb.appendLine()
    }

    private fun appendEsapSection(sb: StringBuilder, snapshot: AiDiagnosticsSnapshot) {
        sb.appendLine("[ESAP]")
        sb.appendLine("context=${snapshot.esapContext?.let { sanitize(it) } ?: "(none)"}")
        if (snapshot.esapTopSubs.isEmpty() && snapshot.esapWorstSubs.isEmpty()) {
            sb.appendLine("(no esap stats)")
        } else {
            if (snapshot.esapTopSubs.isNotEmpty()) {
                sb.appendLine("top:")
                snapshot.esapTopSubs.forEach { s ->
                    sb.appendLine("- '${sanitize(s.name)}' score=${formatOneDecimal(s.score)}, alive=${s.aliveRatePercent}%, samples=${s.samples}")
                }
            }
            if (snapshot.esapWorstSubs.isNotEmpty()) {
                sb.appendLine("worst:")
                snapshot.esapWorstSubs.forEach { s ->
                    sb.appendLine("- '${sanitize(s.name)}' score=${formatOneDecimal(s.score)}, alive=${s.aliveRatePercent}%, samples=${s.samples}")
                }
            }
        }
        sb.appendLine()
    }

    private fun appendStrategySection(sb: StringBuilder, snapshot: AiDiagnosticsSnapshot) {
        sb.appendLine("[V2W-CORE STRATEGY ANALYZER]")
        val st = snapshot.strategyInfo
        if (st == null) {
            sb.appendLine("(no strategy snapshot)")
        } else {
            sb.appendLine(
                "context=${sanitize(st.networkContext)}, best=${sanitize(st.bestStrategy)}, " +
                    "preferred=${st.preferredStrategy.ifBlank { "auto" }}, " +
                    "dialStartsPerSec=${st.dialStartsPerSec}, dialBurst=${st.dialBurst}, " +
                    "hedgeDelayMs=${st.hedgeDelayMs}, totalSuccess=${formatOneDecimal(st.totalSuccess)}"
            )
            st.metrics.forEach { m ->
                sb.appendLine(
                    "- ${sanitize(m.name)}: score=${formatOneDecimal(m.score)}, " +
                        "success=${m.successRatePercent}%, avgLatency=${m.avgLatencyMs}ms, attempts=${m.attempts}"
                )
            }
        }
        sb.appendLine()
    }

    private fun appendRecentLogsSection(sb: StringBuilder, snapshot: AiDiagnosticsSnapshot) {
        sb.appendLine("[RECENT LOGS]")
        val logs = snapshot.recentLogs.takeLast(MAX_RECENT_LOGS)
        if (logs.isEmpty()) {
            sb.appendLine("(empty)")
        } else {
            logs.forEach { line -> sb.appendLine(sanitize(line)) }
        }
    }

    private fun sanitize(text: String): String = AiDiagnosticsSanitizer.sanitizeLine(text)

    private fun formatAge(ageMinutes: Long?): String {
        if (ageMinutes == null || ageMinutes < 0) return "unknown"
        if (ageMinutes < 60) return "${ageMinutes}m"
        val hours = ageMinutes / 60
        if (hours < 24) {
            val mins = ageMinutes % 60
            return if (mins == 0L) "${hours}h" else "${hours}h${mins}m"
        }
        val days = hours / 24
        val remHours = hours % 24
        return if (remHours == 0L) "${days}d" else "${days}d${remHours}h"
    }

    private fun formatOneDecimal(value: Double): String {
        val scaled = (value * 10.0).roundToInt()
        val sign = if (scaled < 0) "-" else ""
        val absScaled = kotlin.math.abs(scaled)
        return "$sign${absScaled / 10}.${absScaled % 10}"
    }
}
