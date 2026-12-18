package com.kiktor.v2whitelist.core.model

expect fun currentTimeMillis(): Long

/**
 * Форматирует Unix timestamp (мс) в локальном часовом поясе устройства в виде `HH:mm:ss`.
 */
expect fun formatLocalTime(millis: Long): String
