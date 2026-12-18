package com.kiktor.v2whitelist.core.model

import java.util.Calendar

actual fun currentTimeMillis(): Long = System.currentTimeMillis()

actual fun formatLocalTime(millis: Long): String {
    val cal = Calendar.getInstance().apply { timeInMillis = millis }
    val hour = cal.get(Calendar.HOUR_OF_DAY).toString().padStart(2, '0')
    val min = cal.get(Calendar.MINUTE).toString().padStart(2, '0')
    val sec = cal.get(Calendar.SECOND).toString().padStart(2, '0')
    return "$hour:$min:$sec"
}
