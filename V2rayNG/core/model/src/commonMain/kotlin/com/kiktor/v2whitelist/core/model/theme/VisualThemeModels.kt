package com.kiktor.v2whitelist.core.model.theme

import kotlinx.serialization.Serializable

/**
 * Available visual themes for the application UI.
 * Shared across Android and Desktop targets.
 */
@Serializable
enum class AppVisualTheme(val id: String) {
    CLASSIC("classic"),
    NEW_YEAR("new_year"),
    MEDIEVAL("medieval"),
    NOTHING("nothing"),
    SOULS("souls"),
    CYBERPUNK("cyberpunk"),
    STALKER("stalker"),
    BUBBLE("bubble"),
    CASINO("casino"),
    SPACE("space");

    val isCustom: Boolean
        get() = this != CLASSIC

    companion object {
        val DEFAULT: AppVisualTheme = CLASSIC

        fun fromId(id: String?): AppVisualTheme {
            val normalized = id?.trim()
            if (normalized.isNullOrEmpty()) {
                return DEFAULT
            }
            return entries.firstOrNull { it.id.equals(normalized, ignoreCase = true) } ?: DEFAULT
        }
    }
}

/**
 * Unified connection state passed to visual theme renderers.
 */
@Serializable
enum class ConnectVisualState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    ERROR
}
