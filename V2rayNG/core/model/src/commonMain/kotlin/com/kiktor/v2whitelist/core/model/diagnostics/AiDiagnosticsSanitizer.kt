package com.kiktor.v2whitelist.core.model.diagnostics

import com.kiktor.v2whitelist.core.model.logger.GeekModeLogger

/**
 * Усиленный санитизатор строк для отправки диагностики во внешние ИИ-сервисы.
 * Помимо стандартной фильтрации GeekModeLogger скрывает учётные данные, UUID,
 * домашние каталоги ОС, публичные IPv4/IPv6 и названия личных подписок/серверов.
 */
object AiDiagnosticsSanitizer {

    private val credentialUriRegex = Regex(
        """\b(?:socks5?|https?)://[^\s"'<>]*@[^\s"'<>]+""",
        RegexOption.IGNORE_CASE
    )
    private val headerSecretRegex = Regex(
        """\b(Authorization|X-V2W-Token|Proxy-Authorization)(\s*:\s*)(?:Bearer\s+|Basic\s+)?([^\s,;'"}\]]+)""",
        RegexOption.IGNORE_CASE
    )
    private val paramSecretRegex = Regex(
        """\b(password|passwd|pass|token|secret|pbk|sid|privatekey|presharedkey)(\s*[:=]\s*)([^\s,;'"&}\]]+)""",
        RegexOption.IGNORE_CASE
    )
    private val uuidRegex = Regex(
        """\b[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\b""",
        RegexOption.IGNORE_CASE
    )
    private val unixHomeRegex = Regex(
        """/(?:home|Users)/[^/\s"'<>]+"""
    )
    private val windowsHomeRegex = Regex(
        """[A-Za-z]:\\Users\\[^\\\s"'<>]+""",
        RegexOption.IGNORE_CASE
    )
    private val ipv4Regex = Regex(
        """(?<![\d.])(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})(?![\d.])"""
    )
    private val ipv6Regex = Regex(
        """(?<![\w:])(?:(?:[0-9a-f]{1,4}:){3,7}[0-9a-f]{1,4}|(?:[0-9a-f]{1,4}:){1,7}:(?:[0-9a-f]{1,4}(?::[0-9a-f]{1,4}){0,5})?|:(?::[0-9a-f]{1,4}){1,7})(?![\w:])""",
        RegexOption.IGNORE_CASE
    )

    private val publicDnsAllowlist = setOf(
        "0.0.0.0",
        "1.1.1.1",
        "8.8.8.8",
        "8.8.4.4",
        "9.9.9.9"
    )

    fun sanitizeLine(line: String): String {
        if (line.isEmpty()) return line
        var out = GeekModeLogger.sanitizeLogLine(line)
        out = credentialUriRegex.replace(out, "<redacted-uri>")
        out = headerSecretRegex.replace(out) { mr ->
            "${mr.groupValues[1]}${mr.groupValues[2]}<redacted>"
        }
        out = paramSecretRegex.replace(out) { mr ->
            "${mr.groupValues[1]}${mr.groupValues[2]}<redacted>"
        }
        out = uuidRegex.replace(out, "<redacted-uuid>")
        out = unixHomeRegex.replace(out, "<HOME>")
        out = windowsHomeRegex.replace(out, "<HOME>")
        out = ipv6Regex.replace(out) { mr ->
            val candidate = mr.value
            if (isSafeIpv6(candidate)) candidate else "<redacted-ipv6>"
        }
        out = ipv4Regex.replace(out) { mr ->
            maskPublicIpv4(
                full = mr.value,
                o1 = mr.groupValues[1].toIntOrNull(),
                o2 = mr.groupValues[2].toIntOrNull(),
                o3 = mr.groupValues[3].toIntOrNull(),
                o4 = mr.groupValues[4].toIntOrNull()
            )
        }
        return out
    }

    /**
     * Скрывает имя личной подписки или личного сервера.
     */
    fun redactPersonalName(name: String, isPersonal: Boolean): String {
        return if (isPersonal) "<personal>" else sanitizeLine(name)
    }

    private fun maskPublicIpv4(full: String, o1: Int?, o2: Int?, o3: Int?, o4: Int?): String {
        if (o1 == null || o2 == null || o3 == null || o4 == null) return full
        if (o1 !in 0..255 || o2 !in 0..255 || o3 !in 0..255 || o4 !in 0..255) return full
        if (full in publicDnsAllowlist) return full
        val isPrivateOrLocal =
            o1 == 10 ||
                o1 == 127 ||
                (o1 == 192 && o2 == 168) ||
                (o1 == 169 && o2 == 254) ||
                (o1 == 172 && o2 in 16..31)
        return if (isPrivateOrLocal) full else "$o1.$o2.x.x"
    }

    private fun isSafeIpv6(candidate: String): Boolean {
        val lower = candidate.lowercase()
        if (lower == "::1" || lower == "::") return true
        if (lower.startsWith("fe80:")) return true
        // Отсекаем короткие строки времени вроде 12:34:56: они не содержат '::' и имеют только 2 двоеточия
        val colons = lower.count { it == ':' }
        if (!lower.contains("::") && colons < 3) return true
        return false
    }
}
