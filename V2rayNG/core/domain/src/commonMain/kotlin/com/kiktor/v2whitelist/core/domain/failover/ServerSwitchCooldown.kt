package com.kiktor.v2whitelist.core.domain.failover

import com.kiktor.v2whitelist.core.model.currentTimeMillis
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Кроссплатформенный реестр временного охлаждения (cooldown) серверов при переключении,
 * исключающий пинг-понг `A <-> B` и возврат только что отказавших узлов.
 */
class ServerSwitchCooldown(
    private val clockMs: () -> Long = { currentTimeMillis() },
    private val readExternalSnapshot: (() -> Map<String, Long>)? = null,
    private val writeExternalSnapshot: ((Map<String, Long>) -> Unit)? = null
) {
    private val mutex = Mutex()

    @kotlin.concurrent.Volatile
    private var entries: Map<String, Long> = emptyMap()

    suspend fun markFailure(guid: String, ttlMs: Long = FAILURE_COOLDOWN_MS) {
        markUntil(guid, ttlMs)
    }

    suspend fun markManualSwitch(guid: String, ttlMs: Long = MANUAL_COOLDOWN_MS) {
        markUntil(guid, ttlMs)
    }

    suspend fun clear(guid: String) {
        if (guid.isBlank()) return
        mutex.withLock {
            val base = loadPrunedLocked(clockMs())
            if (guid in base) {
                val updated = base - guid
                entries = updated
                writeExternalSnapshot?.invoke(updated)
            }
        }
    }

    suspend fun clearAll() {
        mutex.withLock {
            entries = emptyMap()
            writeExternalSnapshot?.invoke(emptyMap())
        }
    }

    fun activeCooldownMap(nowMs: Long = clockMs()): Map<String, Long> {
        val source = readExternalSnapshot?.invoke() ?: entries
        if (source.isEmpty()) return emptyMap()
        val pruned = LinkedHashMap<String, Long>(source.size)
        for ((guid, until) in source) {
            if (guid.isNotBlank() && until > nowMs) {
                pruned[guid] = until
            }
        }
        return pruned
    }

    fun activeCooldownGuids(nowMs: Long = clockMs()): Set<String> = activeCooldownMap(nowMs).keys

    /**
     * Разделяет кандидатов на:
     * 1) свежих (не в cooldown и не в [hardExcludeGuids]),
     * 2) охлаждаемых (в cooldown, но не в [hardExcludeGuids]), отсортированных по самому раннему истечению cooldown.
     */
    fun <T> partitionWithFallback(
        candidates: List<T>,
        guidSelector: (T) -> String,
        hardExcludeGuids: Set<String> = emptySet(),
        nowMs: Long = clockMs()
    ): Pair<List<T>, List<T>> {
        val activeMap = activeCooldownMap(nowMs)
        val fresh = ArrayList<T>(candidates.size)
        val cooled = ArrayList<T>()
        for (item in candidates) {
            val guid = guidSelector(item)
            if (guid in hardExcludeGuids) continue
            if (guid in activeMap) {
                cooled.add(item)
            } else {
                fresh.add(item)
            }
        }
        if (cooled.size > 1) {
            cooled.sortBy { activeMap[guidSelector(it)] ?: Long.MAX_VALUE }
        }
        return fresh to cooled
    }

    private suspend fun markUntil(guid: String, ttlMs: Long) {
        if (guid.isBlank() || ttlMs <= 0L) return
        mutex.withLock {
            val now = clockMs()
            val base = loadPrunedLocked(now).toMutableMap()
            val targetUntil = now + ttlMs
            val prevUntil = base[guid] ?: 0L
            if (targetUntil > prevUntil) {
                base[guid] = targetUntil
            }
            while (base.size > MAX_ENTRIES) {
                val oldestKey = base.entries.minByOrNull { it.value }?.key ?: break
                base.remove(oldestKey)
            }
            entries = base
            writeExternalSnapshot?.invoke(base)
        }
    }

    private fun loadPrunedLocked(nowMs: Long): Map<String, Long> {
        val raw = readExternalSnapshot?.invoke() ?: entries
        if (raw.isEmpty()) return emptyMap()
        val pruned = LinkedHashMap<String, Long>(raw.size)
        for ((guid, until) in raw) {
            if (guid.isNotBlank() && until > nowMs) {
                pruned[guid] = until
            }
        }
        entries = pruned
        return pruned
    }

    companion object {
        const val FAILURE_COOLDOWN_MS = 3L * 60L * 1000L
        const val MANUAL_COOLDOWN_MS = 90L * 1000L
        const val MAX_ENTRIES = 64

        fun encodeSnapshot(map: Map<String, Long>): String {
            if (map.isEmpty()) return ""
            return map.entries.joinToString(";") { (k, v) -> "${k.replace(";", "").replace("=", "")}=$v" }
        }

        fun decodeSnapshot(raw: String?): Map<String, Long> {
            if (raw.isNullOrBlank()) return emptyMap()
            val out = LinkedHashMap<String, Long>()
            for (part in raw.split(';')) {
                val idx = part.indexOf('=')
                if (idx <= 0) continue
                val guid = part.substring(0, idx).trim()
                val until = part.substring(idx + 1).trim().toLongOrNull() ?: continue
                if (guid.isNotEmpty() && until > 0L) {
                    out[guid] = until
                }
            }
            return out
        }
    }
}
