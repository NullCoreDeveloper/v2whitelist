package com.kiktor.v2whitelist.desktop.engine

import com.kiktor.v2whitelist.core.config.UniversalConfigParser
import com.kiktor.v2whitelist.core.domain.esap.EsapJsonCodec
import com.kiktor.v2whitelist.core.domain.esap.V2WStrategyPreferences
import com.kiktor.v2whitelist.core.domain.esap.V2WStrategySnapshot
import com.kiktor.v2whitelist.core.model.ProfileItem
import com.kiktor.v2whitelist.core.model.inspection.FullScanNodeResultDto
import com.kiktor.v2whitelist.core.model.logger.GeekModeLogger
import com.kiktor.v2whitelist.core.model.servicecheck.ServiceCheckItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.concurrent.TimeUnit

data class V2WScanSummary(
    val totalSuccess: Int,
    val totalFailed: Int,
    val stoppedEarly: Boolean
)

/**
 * Кроссплатформенный контроллер запуска ядра глубокого сканирования v2w-core на Desktop.
 * Реализует streaming/stateless логику 1-в-1 как на Android:
 * по мере ответа нод мгновенно вызывает коллбек и позволяет мгновенно подключиться к первому ответившему узлу.
 */
object V2WCoreScanner {

    private val processLock = Any()
    private var activeProcess: Process? = null
    private val fullScanProcessLock = Any()
    private var activeFullScanProcess: Process? = null

    fun stop() {
        synchronized(processLock) {
            activeProcess?.let { proc ->
                try {
                    if (proc.isAlive) {
                        proc.destroyForcibly()
                        proc.waitFor(1, TimeUnit.SECONDS)
                    } else {
                        proc.waitFor()
                    }
                } catch (_: Exception) {}
            }
            activeProcess = null
        }
    }

    fun stopFullScan() {
        synchronized(fullScanProcessLock) {
            activeFullScanProcess?.let { proc ->
                try {
                    if (proc.isAlive) {
                        proc.destroyForcibly()
                        proc.waitFor(1, TimeUnit.SECONDS)
                    } else {
                        proc.waitFor()
                    }
                } catch (_: Exception) {}
            }
            activeFullScanProcess = null
        }
    }

    internal fun parseFullScanResultLine(line: String): FullScanNodeResultDto? {
        if (!line.startsWith("RESULT\t")) return null
        val jsonPart = line.removePrefix("RESULT\t").trim()
        return FullScanNodeResultDto.fromJson(jsonPart)
    }

    internal fun parseFullScanCompleteLine(line: String): Pair<Int, Int>? {
        if (!line.startsWith("COMPLETE\t")) return null
        val parts = line.split("\t")
        if (parts.size < 3) return null
        val ok = parts[1].toIntOrNull() ?: return null
        val fail = parts[2].toIntOrNull() ?: return null
        return ok to fail
    }

    internal fun parseStrategyStatsLine(line: String): V2WStrategySnapshot? {
        val idx = line.indexOf("STRATEGY_STATS\t")
        if (idx == -1) return null
        val jsonPart = line.substring(idx + "STRATEGY_STATS\t".length).trim()
        return EsapJsonCodec.decodeStrategySnapshot(jsonPart)
    }

    fun findV2WScanExecutable(customPath: String? = null): File? {
        return DesktopBinaryResolver.findBinary(DesktopBinaryResolver.v2wBinaryNames, customPath)
    }

    private fun escapeJsonString(raw: String): String {
        val sb = StringBuilder(raw.length)
        for (ch in raw) {
            when (ch) {
                '\\' -> sb.append("\\\\")
                '"' -> sb.append("\\\"")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    internal fun resolveGenerate204DestUrl(rawUrl: String?): String? {
        val trimmed = rawUrl?.trim().orEmpty()
        if (!trimmed.startsWith("http://", ignoreCase = true) &&
            !trimmed.startsWith("https://", ignoreCase = true)
        ) {
            return null
        }
        return trimmed.takeIf { it.contains("generate_204", ignoreCase = true) }
    }

    internal fun buildOptionsHeaderLine(
        tcpConcurrency: Int,
        verifyConcurrency: Int,
        timeoutSec: Int,
        endpointUrl: String?,
        endpointE2e: Boolean,
        serviceCheck: Boolean,
        services: List<ServiceCheckItem>,
        destUrl: String? = null,
        fragTimeoutSec: Int? = null,
        bindInterface: String? = null,
        strategyPreferences: V2WStrategyPreferences? = null,
        strategySnapshot: V2WStrategySnapshot? = null
    ): String {
        val svcJson = services.joinToString(",") { svc ->
            """{"id":"${escapeJsonString(svc.id)}","name":"${escapeJsonString(svc.name)}","url":"${escapeJsonString(svc.url)}","enabled":${svc.enabled},"isCustom":${svc.isCustom}}"""
        }
        val ep = endpointUrl?.trim().orEmpty()
        val destField = destUrl?.trim()?.takeIf { it.isNotEmpty() }?.let {
            ""","dest_url":"${escapeJsonString(it)}""""
        }.orEmpty()
        val fragField = fragTimeoutSec?.takeIf { it > 0 }?.let {
            ""","frag_timeout_sec":$it"""
        }.orEmpty()
        val bindField = bindInterface?.trim()?.takeIf { it.isNotEmpty() }?.let {
            ""","bind_interface":"${escapeJsonString(it)}""""
        }.orEmpty()
        val dialRateField = strategyPreferences?.dialStartsPerSec?.takeIf { it != 0 }?.let {
            ""","dial_starts_per_sec":$it"""
        }.orEmpty()
        val dialBurstField = strategyPreferences?.dialBurst?.takeIf { it > 0 }?.let {
            ""","dial_burst":$it"""
        }.orEmpty()
        val hedgeDelayField = strategyPreferences?.hedgeDelayMs?.takeIf { it != 0 }?.let {
            ""","hedge_delay_ms":$it"""
        }.orEmpty()
        val prefStratField = strategyPreferences?.preferredStrategy?.trim()?.takeIf { it.isNotEmpty() }?.let {
            ""","preferred_strategy":"${escapeJsonString(it)}""""
        }.orEmpty()
        val stratSnapField = strategySnapshot?.let { snap ->
            ""","strategy_snapshot":${EsapJsonCodec.encodeStrategySnapshot(snap)}"""
        }.orEmpty()
        return """#v2w-opts:{"tcp_concurrency":$tcpConcurrency,"verify_concurrency":$verifyConcurrency,"timeout_sec":$timeoutSec$fragField$destField$bindField$dialRateField$dialBurstField$hedgeDelayField$prefStratField$stratSnapField,"endpoint_url":"${escapeJsonString(ep)}","endpoint_e2e":$endpointE2e,"service_check":$serviceCheck,"services":[$svcJson]}"""
    }

    /**
     * Потоковое сканирование списка серверов через v2w-core.
     * @param servers список серверов (guid -> profile)
     * @param firstOnly если true, процесс v2w-core сам завершается после первого успешного узла
     * @param concurrency количество параллельных проверок профилей (по умолч. 35)
     * @param tcpConcurrency количество параллельных TCP pre-check (по умолч. 100)
     * @param onNodeSuccess коллбек, вызываемый мгновенно при успехе ноды.
     *                      Если возвращает true — сканирование немедленно прерывается (stateless connect).
     */
    suspend fun runStreamingScan(
        servers: List<Pair<String, ProfileItem>>,
        customBinaryPath: String? = null,
        firstOnly: Boolean = false,
        concurrency: Int = 35,
        tcpConcurrency: Int = 100,
        timeoutSec: Int = 10,
        fullVerifyMode: Boolean = false,
        destUrl: String? = null,
        endpointUrl: String? = null,
        endpointE2e: Boolean = false,
        serviceCheck: Boolean = false,
        services: List<ServiceCheckItem> = emptyList(),
        bindInterface: String? = null,
        strategyPreferences: V2WStrategyPreferences? = null,
        strategySnapshot: V2WStrategySnapshot? = null,
        onStrategySnapshot: ((V2WStrategySnapshot) -> Unit)? = null,
        onNodeHit: (suspend (guid: String, profile: ProfileItem, delayMs: Long, checkedByV2W: Boolean) -> Boolean)? = null,
        onNodeSuccess: suspend (guid: String, profile: ProfileItem, delayMs: Long) -> Boolean = { _, _, _ -> false }
    ): V2WScanSummary = withContext(Dispatchers.IO) {
        val validCustom = customBinaryPath?.takeIf { File(it).exists() }
        val binary = (validCustom?.let { findV2WScanExecutable(it) }) ?: findV2WScanExecutable(null)
        if (binary == null) {
            val allDirs = DesktopBinaryResolver.getCandidateDirectories().map { it.absolutePath }
            val checkedDirs = allDirs.take(8).joinToString(", ") + if (allDirs.size > 8) " … (+${allDirs.size - 8})" else ""
            val err = "Бинарник v2w-scan не найден ни по указанному пути, ни в каталогах приложения: [$checkedDirs]"
            GeekModeLogger.log("v2w-core", err)
            return@withContext V2WScanSummary(0, 0, stoppedEarly = false)
        }

        // Подготовка URL-ссылок и карты для обратного сопоставления
        val urlToNode = mutableMapOf<String, Pair<String, ProfileItem>>()
        val endpointToNode = mutableMapOf<String, Pair<String, ProfileItem>>()
        val linksList = mutableListOf<String>()

        for (server in servers) {
            val uri = UniversalConfigParser.toUri(server.second) ?: continue
            val cleanUri = uri.trim()
            if (cleanUri.isNotEmpty()) {
                linksList.add(cleanUri)
                urlToNode[cleanUri] = server
                // Добавляем также ключ без fragment (#remarks) для надежного матчинга
                val hashIdx = cleanUri.indexOf('#')
                if (hashIdx != -1) {
                    val baseUri = cleanUri.substring(0, hashIdx)
                    urlToNode[baseUri] = server
                }
                val host = server.second.server.orEmpty().trim().lowercase()
                val port = server.second.serverPort.orEmpty().trim()
                if (host.isNotEmpty() && port.isNotEmpty()) {
                    endpointToNode["$host:$port"] = server
                }
            }
        }

        if (linksList.isEmpty()) {
            GeekModeLogger.log("v2w-core", "Нет поддерживаемых ссылок для сканирования (VLESS/Trojan/Hysteria2/SS).")
            return@withContext V2WScanSummary(0, 0, stoppedEarly = false)
        }

        GeekModeLogger.log(
            "v2w-core",
            "Запуск ядра сканирования: ${binary.absolutePath} (узлов: ${linksList.size}, TCP pre-check: $tcpConcurrency, проверка: $concurrency, fullVerify: $fullVerifyMode)"
        )

        val cmd = mutableListOf(
            binary.absolutePath,
            "-stdin",
            "-stream",
            "-concurrency", concurrency.toString(),
            "-timeout", timeoutSec.toString()
        )
        if (firstOnly) {
            cmd.add("-first")
        }
        bindInterface?.trim()?.takeIf { it.isNotEmpty() }?.let { iface ->
            cmd.add("-bind-interface")
            cmd.add(iface)
        }

        stop() // Гарантированно глушим предыдущий процесс сканера перед новым запуском
        var stoppedEarly = false
        var successCount = 0
        var failCount = 0

        val pb = ProcessBuilder(cmd).redirectErrorStream(false)
        pb.environment().putIfAbsent("GOMEMLIMIT", "128MiB")
        pb.environment().putIfAbsent("GOGC", "50")
        binary.parentFile?.let { pDir ->
            if (pDir.exists()) {
                pb.directory(pDir)
            }
        }

        val process: Process
        try {
            process = pb.start()
        } catch (e: Exception) {
            val errMsg = "Ошибка запуска ядра сканирования (${binary.name}): ${e.message}"
            GeekModeLogger.log("v2w-core", errMsg)
            return@withContext V2WScanSummary(0, 0, stoppedEarly = false)
        }

        synchronized(processLock) {
            activeProcess = process
        }

        // Запись опций и ссылок в stdin процесса в отдельном потоке (исключает взаимоблокировку буферов pipe)
        val optionsHeader = if (fullVerifyMode || strategyPreferences != null || strategySnapshot != null) {
            buildOptionsHeaderLine(
                tcpConcurrency = tcpConcurrency,
                verifyConcurrency = concurrency,
                timeoutSec = timeoutSec,
                endpointUrl = if (fullVerifyMode) endpointUrl else "",
                endpointE2e = if (fullVerifyMode) endpointE2e else false,
                serviceCheck = if (fullVerifyMode) serviceCheck else false,
                services = if (fullVerifyMode) services else emptyList(),
                destUrl = destUrl,
                bindInterface = bindInterface,
                strategyPreferences = strategyPreferences,
                strategySnapshot = strategySnapshot
            )
        } else {
            null
        }
        val stdinWriter = Thread({
            try {
                OutputStreamWriter(process.outputStream, Charsets.UTF_8).use { writer ->
                    if (optionsHeader != null && process.isAlive) {
                        writer.write(optionsHeader)
                        writer.write("\n")
                    }
                    for (link in linksList) {
                        if (!process.isAlive) break
                        writer.write(link)
                        writer.write("\n")
                    }
                    writer.flush()
                }
            } catch (_: Exception) {}
        }, "v2w-scan-stdin-feeder").apply {
            isDaemon = true
            start()
        }

        // Асинхронное вычитывание stderr в фоне во избежание deadlock из-за переполнения OS pipe буфера
        val stderrReader = Thread({
            try {
                BufferedReader(InputStreamReader(process.errorStream, Charsets.UTF_8)).use { errReader ->
                    var errLine: String? = null
                    while (process.isAlive && errReader.readLine().also { errLine = it } != null) {
                        val el = errLine?.trim().orEmpty()
                        if (el.isNotEmpty()) {
                            GeekModeLogger.log("v2w-core-err", el)
                        }
                    }
                }
            } catch (_: Exception) {}
        }, "v2w-scan-stderr-drainer").apply {
            isDaemon = true
            start()
        }

        try {
            // Чтение потоковых результатов в реальном времени
            BufferedReader(InputStreamReader(process.inputStream, Charsets.UTF_8)).use { reader ->
                var line: String? = null
                while (isActive && reader.readLine().also { line = it } != null) {
                    val l = line?.trim().orEmpty()
                    val successIdx = l.indexOf("SUCCESS\t")
                    val completeIdx = l.indexOf("COMPLETE\t")
                    if (successIdx != -1) {
                        successCount++
                        val parts = l.substring(successIdx).split("\t")
                        if (parts.size >= 3) {
                            val delayMs = parts[1].toLongOrNull() ?: 0L
                            val configUrl = parts[2].trim()
                            val checkedTag = parts.getOrNull(3)?.trim().orEmpty()
                            val checkedByV2W = fullVerifyMode && checkedTag.startsWith("CHECKED=")

                            val isFragTcp = configUrl.contains("v2w_fragment=tcp") || configUrl.contains("⚡[FRAG:TCP]") || configUrl.contains("[FRAG:TCP]")
                            val isFragRecord = configUrl.contains("v2w_fragment=record") || configUrl.contains("⚡[FRAG:RECORD]") || configUrl.contains("[FRAG:RECORD]")

                            val baseWithoutFragParam = configUrl
                                .replace("&v2w_fragment=tcp", "")
                                .replace("&v2w_fragment=record", "")
                                .replace("?v2w_fragment=tcp&", "?")
                                .replace("?v2w_fragment=record&", "?")
                                .replace("?v2w_fragment=tcp", "")
                                .replace("?v2w_fragment=record", "")

                            val matched = urlToNode[configUrl]
                                ?: urlToNode[baseWithoutFragParam]
                                ?: urlToNode[baseWithoutFragParam.substringBefore('#')]
                                ?: urlToNode[configUrl.substringBefore('#')]
                                ?: run {
                                    runCatching {
                                        val u = java.net.URI(configUrl)
                                        val hp = "${u.host?.lowercase()}:${u.port}"
                                        endpointToNode[hp]
                                    }.getOrNull()
                                }

                            if (matched != null) {
                                if (isFragTcp) {
                                    matched.second.fragmentEnabled = true
                                    matched.second.fragmentPackets = "1-3"
                                    matched.second.fragmentLength = "50-100"
                                    matched.second.fragmentInterval = "10-20"
                                    if (!matched.second.remarks.contains("[FRAG:")) {
                                        matched.second.remarks = "${matched.second.remarks} ⚡[FRAG:TCP]"
                                    }
                                } else if (isFragRecord) {
                                    matched.second.fragmentEnabled = true
                                    matched.second.fragmentPackets = "tlshello"
                                    matched.second.fragmentLength = "50-100"
                                    matched.second.fragmentInterval = "10-20"
                                    if (!matched.second.remarks.contains("[FRAG:")) {
                                        matched.second.remarks = "${matched.second.remarks} ⚡[FRAG:RECORD]"
                                    }
                                }
                                GeekModeLogger.log("v2w-core", "Node responded: ${matched.second.remarks} (${delayMs}ms, v2wChecked=$checkedByV2W)")
                                val shouldAbort = onNodeHit?.invoke(matched.first, matched.second, delayMs, checkedByV2W)
                                    ?: onNodeSuccess(matched.first, matched.second, delayMs)
                                if (shouldAbort) {
                                    stoppedEarly = true
                                    GeekModeLogger.log("v2w-core", "Stateless fast-match triggered! Остановка сканера...")
                                    break
                                }
                            }
                        }
                    } else if (completeIdx != -1) {
                        val parts = l.substring(completeIdx).split("\t")
                        if (parts.size >= 3) {
                            val totalSuccess = parts[1].toIntOrNull() ?: successCount
                            val totalFailed = parts[2].toIntOrNull() ?: failCount
                            successCount = totalSuccess
                            failCount = totalFailed
                        }
                    } else if (l.isNotEmpty()) {
                        val stratSnap = parseStrategyStatsLine(l)
                        if (stratSnap != null) {
                            onStrategySnapshot?.invoke(stratSnap)
                        } else if (l.startsWith("FAILED\t")) {
                            failCount++
                        } else {
                            GeekModeLogger.log("v2w-core-out", l)
                        }
                    }
                }
                if (!isActive && !stoppedEarly) {
                    stoppedEarly = true
                }
            }
        } finally {
            stdinWriter.interrupt()
            stderrReader.interrupt()
            synchronized(processLock) {
                if (activeProcess == process) {
                    activeProcess = null
                }
            }
            try {
                if (process.isAlive) {
                    process.destroyForcibly()
                    process.waitFor(1, TimeUnit.SECONDS)
                } else {
                    process.waitFor()
                }
            } catch (_: Exception) {}
        }

        GeekModeLogger.log("v2w-core", "Сканирование завершено. Успешно: $successCount, Ошибок: $failCount, Прервано: $stoppedEarly")
        return@withContext V2WScanSummary(
            totalSuccess = successCount,
            totalFailed = failCount,
            stoppedEarly = stoppedEarly
        )
    }

    /**
     * Потоковое полное сканирование серверов с диагностикой (Exit IP, страна, фрагментация, сервисы)
     * через CLI-режим `v2w-scan -full-scan`.
     */
    suspend fun runFullScan(
        servers: List<Pair<String, ProfileItem>>,
        customBinaryPath: String? = null,
        concurrency: Int = 35,
        tcpConcurrency: Int = 100,
        timeoutSec: Int = 4,
        fragTimeoutSec: Int = 2,
        destUrl: String? = null,
        serviceCheck: Boolean = false,
        services: List<ServiceCheckItem> = emptyList(),
        bindInterface: String? = null,
        strategyPreferences: V2WStrategyPreferences? = null,
        strategySnapshot: V2WStrategySnapshot? = null,
        onStrategySnapshot: ((V2WStrategySnapshot) -> Unit)? = null,
        onResult: suspend (guid: String, profile: ProfileItem, dto: FullScanNodeResultDto) -> Boolean
    ): V2WScanSummary = withContext(Dispatchers.IO) {
        val validCustom = customBinaryPath?.takeIf { File(it).exists() }
        val binary = (validCustom?.let { findV2WScanExecutable(it) }) ?: findV2WScanExecutable(null)
        if (binary == null) {
            GeekModeLogger.log("FullScan", "Бинарник v2w-scan не найден ни по указанному пути, ни в каталогах приложения")
            return@withContext V2WScanSummary(0, 0, stoppedEarly = false)
        }

        val exactMap = LinkedHashMap<String, Pair<String, ProfileItem>>(servers.size)
        val noFragmentMap = LinkedHashMap<String, Pair<String, ProfileItem>>(servers.size)
        val endpointToNode = LinkedHashMap<String, Pair<String, ProfileItem>>(servers.size)
        val linksList = ArrayList<String>(servers.size)

        for (server in servers) {
            val cleanUri = UniversalConfigParser.toUri(server.second)?.trim().orEmpty()
            if (cleanUri.isEmpty()) continue
            linksList.add(cleanUri)
            exactMap.putIfAbsent(cleanUri, server)
            noFragmentMap.putIfAbsent(cleanUri.substringBefore('#'), server)
            val host = server.second.server.orEmpty().trim().lowercase()
            val port = server.second.serverPort.orEmpty().trim()
            if (host.isNotEmpty() && port.isNotEmpty()) {
                endpointToNode.putIfAbsent("$host:$port", server)
            }
        }

        if (linksList.isEmpty()) {
            return@withContext V2WScanSummary(0, 0, stoppedEarly = false)
        }

        val cmd = mutableListOf(
            binary.absolutePath,
            "-stdin",
            "-full-scan",
            "-concurrency", concurrency.coerceAtLeast(1).toString(),
            "-tcp-concurrency", tcpConcurrency.coerceAtLeast(1).toString(),
            "-timeout", timeoutSec.coerceAtLeast(1).toString(),
            "-frag-timeout", fragTimeoutSec.coerceAtLeast(1).toString()
        )
        bindInterface?.trim()?.takeIf { it.isNotEmpty() }?.let { iface ->
            cmd.add("-bind-interface")
            cmd.add(iface)
        }

        stopFullScan()
        var stoppedEarly = false
        var successCount = 0
        var failCount = 0

        val pb = ProcessBuilder(cmd).redirectErrorStream(false)
        pb.environment().putIfAbsent("GOMEMLIMIT", "128MiB")
        pb.environment().putIfAbsent("GOGC", "50")
        binary.parentFile?.let { pDir ->
            if (pDir.exists()) pb.directory(pDir)
        }

        val process: Process
        try {
            process = pb.start()
        } catch (e: Exception) {
            GeekModeLogger.log("FullScan", "Ошибка запуска v2w-scan --full-scan: ${e.message}")
            return@withContext V2WScanSummary(0, 0, stoppedEarly = false)
        }

        synchronized(fullScanProcessLock) {
            activeFullScanProcess = process
        }

        // Важно: endpoint E2E выполняется через реальный Xray после отбора в v2w-scan (как на Android)
        val optionsHeader = buildOptionsHeaderLine(
            tcpConcurrency = tcpConcurrency,
            verifyConcurrency = concurrency,
            timeoutSec = timeoutSec,
            endpointUrl = "",
            endpointE2e = false,
            serviceCheck = serviceCheck,
            services = if (serviceCheck) services else emptyList(),
            destUrl = destUrl,
            fragTimeoutSec = fragTimeoutSec,
            bindInterface = bindInterface,
            strategyPreferences = strategyPreferences,
            strategySnapshot = strategySnapshot
        )

        val stdinWriter = Thread({
            try {
                OutputStreamWriter(process.outputStream, Charsets.UTF_8).use { writer ->
                    if (process.isAlive) {
                        writer.write(optionsHeader)
                        writer.write("\n")
                    }
                    for (link in linksList) {
                        if (!process.isAlive) break
                        writer.write(link)
                        writer.write("\n")
                    }
                    writer.flush()
                }
            } catch (_: Exception) {}
        }, "v2w-fullscan-stdin-feeder").apply {
            isDaemon = true
            start()
        }

        val stderrReader = Thread({
            try {
                BufferedReader(InputStreamReader(process.errorStream, Charsets.UTF_8)).use { errReader ->
                    var errLine: String? = null
                    while (process.isAlive && errReader.readLine().also { errLine = it } != null) {
                        val el = errLine?.trim().orEmpty()
                        if (el.isNotEmpty()) {
                            GeekModeLogger.log("v2w-core-err", el)
                        }
                    }
                }
            } catch (_: Exception) {}
        }, "v2w-fullscan-stderr-drainer").apply {
            isDaemon = true
            start()
        }

        try {
            BufferedReader(InputStreamReader(process.inputStream, Charsets.UTF_8)).use { reader ->
                var line: String? = null
                while (isActive && reader.readLine().also { line = it } != null) {
                    val l = line?.trim().orEmpty()
                    if (l.isEmpty()) continue

                    val dto = parseFullScanResultLine(l)
                    if (dto != null) {
                        val trimmedLink = dto.link.trim()
                        val matched = exactMap[trimmedLink]
                            ?: noFragmentMap[trimmedLink.substringBefore('#')]
                            ?: runCatching {
                                val u = java.net.URI(trimmedLink)
                                val hp = "${u.host?.lowercase()}:${u.port}"
                                endpointToNode[hp]
                            }.getOrNull()

                        if (matched != null) {
                            if (dto.alive) successCount++ else failCount++
                            val shouldAbort = onResult(matched.first, matched.second, dto)
                            if (shouldAbort) {
                                stoppedEarly = true
                                break
                            }
                        }
                        continue
                    }

                    val stratSnap = parseStrategyStatsLine(l)
                    if (stratSnap != null) {
                        onStrategySnapshot?.invoke(stratSnap)
                        continue
                    }

                    val complete = parseFullScanCompleteLine(l)
                    if (complete != null) {
                        successCount = complete.first
                        failCount = complete.second
                    }
                }
                if (!isActive && !stoppedEarly) {
                    stoppedEarly = true
                }
            }
        } finally {
            stdinWriter.interrupt()
            stderrReader.interrupt()
            synchronized(fullScanProcessLock) {
                if (activeFullScanProcess == process) {
                    activeFullScanProcess = null
                }
            }
            try {
                if (process.isAlive) {
                    process.destroyForcibly()
                    process.waitFor(1, TimeUnit.SECONDS)
                } else {
                    process.waitFor()
                }
            } catch (_: Exception) {}
        }

        V2WScanSummary(
            totalSuccess = successCount,
            totalFailed = failCount,
            stoppedEarly = stoppedEarly
        )
    }
}
