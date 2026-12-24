package com.kiktor.v2whitelist.core.subscription.network

/**
 * Классификатор ошибок обновления подписок для хранения короткого кода причины
 * и принятия решения об автоматическом повторе запроса.
 */
object SubscriptionErrorClassifier {
    const val ZERO_NODES = "zero_nodes"
    const val TIMEOUT = "timeout"
    const val NO_NETWORK = "no_network"
    const val HWID_MAX_DEVICES = "hwid_max_devices"
    const val HWID_NOT_SUPPORTED = "hwid_not_supported"
    const val BLOCKED_URL = "blocked_url"
    const val RESPONSE_TOO_LARGE = "response_too_large"
    const val HTTP_PREFIX = "http_"
    const val UNKNOWN = "unknown"

    private val HTTP_CODE_REGEX = Regex("""HTTP error:\s*(\d{3})\b""", RegexOption.IGNORE_CASE)

    fun classifyHwid(error: HwidResponseError): String = when (error) {
        HwidResponseError.MAX_DEVICES_REACHED -> HWID_MAX_DEVICES
        HwidResponseError.NOT_SUPPORTED -> HWID_NOT_SUPPORTED
    }

    fun extractHttpCode(codeOrMessage: String?): Int? {
        if (codeOrMessage.isNullOrBlank()) return null
        if (codeOrMessage.startsWith(HTTP_PREFIX)) {
            return codeOrMessage.removePrefix(HTTP_PREFIX).toIntOrNull()
        }
        return HTTP_CODE_REGEX.find(codeOrMessage)?.groupValues?.getOrNull(1)?.toIntOrNull()
    }

    fun classifyMessage(message: String?): String {
        val raw = message?.trim().orEmpty()
        if (raw.isEmpty()) return UNKNOWN

        extractHttpCode(raw)?.let { code -> return "$HTTP_PREFIX$code" }

        val lower = raw.lowercase()
        return when {
            lower.contains("timeout") || lower.contains("timed out") -> TIMEOUT
            lower.contains("blocked or invalid") || lower.contains("too many redirects") -> BLOCKED_URL
            lower.contains("exceeds size limit") -> RESPONSE_TOO_LARGE
            lower.contains("unknownhost") ||
                lower.contains("unresolvedaddress") ||
                lower.contains("nodename nor servname") ||
                lower.contains("network is unreachable") ||
                lower.contains("no route to host") ||
                lower.contains("failed to connect") ||
                lower.contains("connection refused") ||
                lower.contains("connection reset") ||
                lower.contains("broken pipe") ||
                lower.contains("eof") ||
                lower.contains("socket") ||
                lower.contains("connectexception") ||
                lower.contains("dns") -> NO_NETWORK
            else -> UNKNOWN
        }
    }

    fun classify(throwable: Throwable?): String {
        if (throwable == null) return UNKNOWN
        var current: Throwable? = throwable
        var depth = 0
        while (current != null && depth < 5) {
            val className = current::class.simpleName.orEmpty().lowercase()
            when {
                className.contains("timeout") -> return TIMEOUT
                className.contains("unknownhost") ||
                    className.contains("unresolvedaddress") ||
                    className.contains("connectexception") ||
                    className.contains("noroutetohost") ||
                    className.contains("socketexception") -> {
                    val fromMsg = classifyMessage(current.message)
                    return if (fromMsg != UNKNOWN) fromMsg else NO_NETWORK
                }
            }
            val fromMsg = classifyMessage(current.message)
            if (fromMsg != UNKNOWN) return fromMsg
            current = current.cause
            depth++
        }
        return UNKNOWN
    }

    /**
     * Возвращает true, если ошибку стоит автоматически повторить с паузой.
     */
    fun isRetryableCode(code: String?): Boolean {
        if (code.isNullOrBlank()) return false
        if (code == ZERO_NODES || code == TIMEOUT || code == NO_NETWORK || code == UNKNOWN) {
            return true
        }
        if (code.startsWith(HTTP_PREFIX)) {
            val httpCode = code.removePrefix(HTTP_PREFIX).toIntOrNull() ?: return false
            return httpCode == 408 || httpCode == 429 || httpCode in 500..599
        }
        return false
    }

    fun isRetryable(throwable: Throwable?): Boolean = isRetryableCode(classify(throwable))
}
