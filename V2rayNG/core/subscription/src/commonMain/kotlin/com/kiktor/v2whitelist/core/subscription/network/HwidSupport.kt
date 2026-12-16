package com.kiktor.v2whitelist.core.subscription.network

enum class HwidResponseError {
    MAX_DEVICES_REACHED,
    NOT_SUPPORTED
}

data class DeviceHwidInfo(
    val hwid: String,
    val deviceOs: String,
    val verOs: String,
    val deviceModel: String
)

class HwidException(
    val error: HwidResponseError,
    message: String
) : Exception(message)

/**
 * Помощник для HWID-подписок (Remnawave, Marzban и др., issue #58):
 * заголовки x-hwid / x-device-os / x-ver-os / x-device-model и разбор ошибок ответа панели.
 */
object HwidSupport {

    const val HEADER_HWID = "x-hwid"
    const val HEADER_DEVICE_OS = "x-device-os"
    const val HEADER_VER_OS = "x-ver-os"
    const val HEADER_DEVICE_MODEL = "x-device-model"

    const val HEADER_RESP_MAX_DEVICES = "x-hwid-max-devices-reached"
    const val HEADER_RESP_NOT_SUPPORTED = "x-hwid-not-supported"

    private val HEX_32_REGEX = Regex("^[0-9a-fA-F]{32}$")
    private const val HEX_DIGITS = "0123456789abcdef"

    fun isValidHwid(value: String?): Boolean {
        val clean = value?.trim() ?: return false
        return HEX_32_REGEX.matches(clean)
    }

    /**
     * Формирует 32-символьный lowercase hex-идентификатор из первых 16 байт.
     */
    fun generateHwid(randomBytes: ByteArray): String {
        require(randomBytes.size >= 16) { "At least 16 random bytes are required for 32-char hex HWID" }
        val sb = StringBuilder(32)
        for (i in 0 until 16) {
            val b = randomBytes[i].toInt() and 0xFF
            sb.append(HEX_DIGITS[b ushr 4])
            sb.append(HEX_DIGITS[b and 0x0F])
        }
        return sb.toString()
    }

    fun buildHeaders(info: DeviceHwidInfo): Map<String, String> {
        val hwid = info.hwid.trim().lowercase()
        if (!isValidHwid(hwid)) return emptyMap()
        val result = linkedMapOf(HEADER_HWID to hwid)
        info.deviceOs.trim().takeIf { it.isNotEmpty() }?.let { result[HEADER_DEVICE_OS] = it }
        info.verOs.trim().takeIf { it.isNotEmpty() }?.let { result[HEADER_VER_OS] = it }
        info.deviceModel.trim().takeIf { it.isNotEmpty() }?.let { result[HEADER_DEVICE_MODEL] = it }
        return result
    }

    fun detectResponseError(headers: Map<String, String?>): HwidResponseError? {
        if (headers.isEmpty()) return null
        for ((rawKey, rawVal) in headers) {
            if (rawVal == null) continue
            val key = rawKey.trim().lowercase()
            if (key != HEADER_RESP_MAX_DEVICES && key != HEADER_RESP_NOT_SUPPORTED) continue
            val value = rawVal.trim().lowercase()
            if (value == "false" || value == "0" || value == "no") continue
            return if (key == HEADER_RESP_MAX_DEVICES) {
                HwidResponseError.MAX_DEVICES_REACHED
            } else {
                HwidResponseError.NOT_SUPPORTED
            }
        }
        return null
    }
}
