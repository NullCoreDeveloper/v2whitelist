package com.kiktor.v2whitelist.core.model

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import platform.posix.gettimeofday
import platform.posix.localtime_r
import platform.posix.time_tVar
import platform.posix.timeval
import platform.posix.tm

@OptIn(ExperimentalForeignApi::class)
actual fun currentTimeMillis(): Long = memScoped {
    val tv = alloc<timeval>()
    gettimeofday(tv.ptr, null)
    (tv.tv_sec * 1000L) + (tv.tv_usec / 1000L)
}

@OptIn(ExperimentalForeignApi::class)
actual fun formatLocalTime(millis: Long): String = memScoped {
    val seconds = alloc<time_tVar>()
    seconds.value = millis / 1000L
    val localTm = alloc<tm>()
    val res = localtime_r(seconds.ptr, localTm.ptr)
    if (res != null) {
        val hour = localTm.tm_hour.toString().padStart(2, '0')
        val min = localTm.tm_min.toString().padStart(2, '0')
        val sec = localTm.tm_sec.toString().padStart(2, '0')
        "$hour:$min:$sec"
    } else {
        val totalSecs = millis / 1000L
        val hour = ((totalSecs / 3600L) % 24L).toString().padStart(2, '0')
        val min = ((totalSecs / 60L) % 60L).toString().padStart(2, '0')
        val sec = (totalSecs % 60L).toString().padStart(2, '0')
        "$hour:$min:$sec"
    }
}
