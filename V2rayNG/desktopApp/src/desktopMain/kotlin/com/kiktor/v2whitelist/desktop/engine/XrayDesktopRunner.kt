package com.kiktor.v2whitelist.desktop.engine

import com.kiktor.v2whitelist.core.config.xray.XrayConfigGenerator
import com.kiktor.v2whitelist.core.config.xray.XrayGeneratorOptions
import com.kiktor.v2whitelist.core.model.AppScenario
import com.kiktor.v2whitelist.core.model.EConfigType
import com.kiktor.v2whitelist.core.model.ProfileItem
import com.kiktor.v2whitelist.core.model.logger.GeekModeLogger
import com.kiktor.v2whitelist.desktop.data.DesktopStorageManager
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit

enum class DesktopCoreState {
    STOPPED,
    STARTING,
    RUNNING,
    ERROR
}

/**
 * Управляет жизненным циклом процесса ядра Xray на десктопе.
 * Генерирует конфиг через XrayConfigGenerator, запускает процесс и перенаправляет логи в GeekModeLogger.
 */
class XrayDesktopRunner(
    private val scope: CoroutineScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
) {
    private val _coreState = MutableStateFlow(DesktopCoreState.STOPPED)
    val coreState: StateFlow<DesktopCoreState> = _coreState.asStateFlow()

    fun markStarting() {
        _coreState.value = DesktopCoreState.STARTING
    }

    fun setError(msg: String) {
        _lastError.value = msg
        _coreState.value = DesktopCoreState.ERROR
    }

    fun setStopped() {
        _coreState.value = DesktopCoreState.STOPPED
    }

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    private var process: Process? = null
    private var logJob: Job? = null
    private var currentSudoPassword: String? = null
    @Volatile
    private var activeApiPort: Int? = null
    @Volatile
    private var activeBinaryFile: File? = null
    var isLaunchedWithSudo: Boolean = false
        private set

    private val xrayPidFile: File
        get() = File(DesktopStorageManager.runtimeDir, "xray.pid")

    /**
     * Поиск исполняемого файла Xray через кроссплатформенный резолвер.
     */
    fun findXrayExecutable(customPath: String? = null): File? {
        return DesktopBinaryResolver.findBinary(DesktopBinaryResolver.xrayBinaryNames, customPath)
    }

    /**
     * Поиск каталога гео-баз (geosite.dat / geoip.dat) через кроссплатформенный резолвер.
     */
    fun findAssetLocation(xrayBinary: File? = null): File? {
        val bin = xrayBinary ?: findXrayExecutable()
        return DesktopBinaryResolver.findAssetDirectory(xrayBinary = bin)
    }

    /**
     * Запуск ядра с выбранным профилем и опциями.
     */
    @Synchronized
    fun start(
        profile: ProfileItem,
        scenario: AppScenario = AppScenario.AUTO,
        xrayBinaryPath: String? = null,
        httpPort: Int = 10809,
        socksPort: Int = 10808,
        listenAddress: String = "127.0.0.1",
        customDirectDomains: List<String> = emptyList(),
        customProxyDomains: List<String> = emptyList(),
        domainWhitelistMode: Boolean = false,
        upstreamProxyHost: String? = null,
        upstreamProxyPort: Int? = null,
        upstreamProxyType: String? = null,
        sudoPassword: String? = null,
        socksUsername: String? = null,
        socksPassword: String? = null,
        remoteDns: String? = null,
        internalDns: String? = null,
        dnsHosts: String? = null,
        allowInsecure: Boolean = false,
        sniffingEnabled: Boolean = true,
        routeOnly: Boolean = false,
        muxEnabled: Boolean = false,
        muxConcurrency: Int = 8,
        muxXudpConcurrency: Int = 8,
        customEndpointUrl: String? = null,
        bypassRussianServices: Boolean = true,
        bypassPrivateIps: Boolean = true,
        preferIpv6: Boolean = false,
        fragmentEnabled: Boolean = false,
        fragmentPackets: String = "tlshello",
        fragmentLength: String = "50-100",
        fragmentInterval: String = "10-20",
        bindInterface: String? = null,
        useFakeDns: Boolean = false,
        interceptDnsPort53: Boolean = false,
        multiTunnelEnabled: Boolean = false
    ): Boolean {
        if (_coreState.value == DesktopCoreState.RUNNING || _coreState.value == DesktopCoreState.STARTING) {
            stop()
        }

        killExistingZombieProcesses(sudoPassword)

        _coreState.value = DesktopCoreState.STARTING
        _lastError.value = null

        val binary = findXrayExecutable(xrayBinaryPath)
        if (binary == null) {
            val err = "Исполняемый файл Xray не найден. Установите xray или укажите путь в настройках."
            GeekModeLogger.log("DesktopRunner", err)
            _lastError.value = err
            _coreState.value = DesktopCoreState.ERROR
            return false
        }

        try {
            if (!customEndpointUrl.isNullOrBlank()) {
                GeekModeLogger.log("DesktopRunner", "Активирована цепочка прокси: конечный узел $customEndpointUrl")
            }

            val useMultiTunnel = multiTunnelEnabled
            val chosenApiPort = if (useMultiTunnel) allocateLoopbackPort() else null
            activeApiPort = chosenApiPort
            activeBinaryFile = binary

            // Генерация JSON конфига
            val options = XrayGeneratorOptions(
                socksPort = socksPort,
                httpPort = httpPort,
                listenAddress = listenAddress,
                enableHttpInbound = true,
                scenario = scenario,
                customDirectDomains = customDirectDomains,
                customProxyDomains = customProxyDomains,
                domainWhitelistMode = domainWhitelistMode,
                upstreamProxyHost = upstreamProxyHost,
                upstreamProxyPort = upstreamProxyPort,
                upstreamProxyType = upstreamProxyType,
                customEndpointUrl = customEndpointUrl,
                socksUsername = socksUsername,
                socksPassword = socksPassword,
                remoteDns = remoteDns,
                internalDns = internalDns,
                dnsHosts = dnsHosts,
                allowInsecureDefault = allowInsecure,
                sniffingEnabled = sniffingEnabled,
                routeOnly = routeOnly,
                muxEnabled = muxEnabled,
                muxConcurrency = muxConcurrency,
                muxXudpConcurrency = muxXudpConcurrency,
                bypassRussianServices = bypassRussianServices,
                bypassPrivateIps = bypassPrivateIps,
                preferIpv6 = preferIpv6,
                fragmentEnabled = fragmentEnabled,
                fragmentPackets = fragmentPackets,
                fragmentLength = fragmentLength,
                fragmentInterval = fragmentInterval,
                bindInterface = bindInterface,
                useFakeDns = useFakeDns,
                interceptDnsPort53 = interceptDnsPort53,
                multiTunnelEnabled = useMultiTunnel,
                apiPort = chosenApiPort
            )
            val jsonConfig = XrayConfigGenerator.generateJson(profile, options)

            GeekModeLogger.log("DesktopRunner", "Запуск ядра: ${binary.absolutePath} run -c stdin:")
            val pb = ProcessBuilder(binary.absolutePath, "run", "-c", "stdin:").redirectErrorStream(true)
            pb.environment().putIfAbsent("GOMEMLIMIT", "96MiB")
            pb.environment().putIfAbsent("GOGC", "50")
            pb.directory(binary.parentFile)

            // Настройка расположения геофайлов geosite.dat и geoip.dat
            val assetDir = findAssetLocation(binary) ?: binary.parentFile
            if (assetDir != null && assetDir.exists()) {
                pb.environment()["XRAY_LOCATION_ASSET"] = assetDir.absolutePath
                pb.environment()["V2RAY_LOCATION_ASSET"] = assetDir.absolutePath
                GeekModeLogger.log("DesktopRunner", "Каталог геофайлов XRAY_LOCATION_ASSET: ${assetDir.absolutePath}")
            }

            val proc = pb.start()
            process = proc
            runCatching {
                xrayPidFile.writeText(proc.pid().toString())
                DesktopStorageManager.applyPrivateFilePermissions(xrayPidFile)
            }
            proc.outputStream.bufferedWriter(Charsets.UTF_8).use { writer ->
                writer.write(jsonConfig)
                writer.flush()
            }

            val startupLogBuffer = java.util.concurrent.CopyOnWriteArrayList<String>()

            // Мониторинг логов
            logJob = scope.launch(Dispatchers.IO) {
                try {
                    BufferedReader(InputStreamReader(proc.inputStream)).use { reader ->
                        var line: String? = null
                        while (isActive && reader.readLine().also { line = it } != null) {
                            val l = line ?: continue
                            GeekModeLogger.log("XrayCore", l)
                            if (startupLogBuffer.size < 30) {
                                startupLogBuffer.add(l)
                            }
                        }
                    }
                } catch (e: Exception) {
                    if (isActive) {
                        GeekModeLogger.log("DesktopRunner", "Поток чтения логов завершился: ${e.message}")
                    }
                }
            }

            // Быстрая проверка, что процесс не завершился с ошибкой мгновенно
            try {
                proc.waitFor(350, java.util.concurrent.TimeUnit.MILLISECONDS)
            } catch (_: Exception) {}
            if (!proc.isAlive) {
                val exitCode = proc.exitValue()
                try {
                    Thread.sleep(150)
                } catch (_: Exception) {}
                try {
                    proc.inputStream.bufferedReader().useLines { lines ->
                        lines.take(20).forEach { line ->
                            startupLogBuffer.add(line)
                            GeekModeLogger.log("XrayCore", line)
                        }
                    }
                } catch (_: Exception) {}
                val relevantErrors = startupLogBuffer.filter { l ->
                    l.contains("fail", ignoreCase = true) ||
                    l.contains("error", ignoreCase = true) ||
                    l.contains("not found", ignoreCase = true) ||
                    l.contains("prohibited", ignoreCase = true) ||
                    l.contains("panic", ignoreCase = true) ||
                    l.contains("fatal", ignoreCase = true) ||
                    l.contains("invalid", ignoreCase = true) ||
                    l.contains("exception", ignoreCase = true)
                }
                val detail = if (relevantErrors.isNotEmpty()) {
                    relevantErrors.takeLast(2).joinToString(" | ")
                } else if (startupLogBuffer.isNotEmpty()) {
                    startupLogBuffer.takeLast(2).joinToString(" | ")
                } else {
                    ""
                }

                val err = when {
                    detail.isNotBlank() -> "Сбой Xray (код $exitCode): $detail"
                    else -> "Процесс Xray завершился сразу с кодом: $exitCode"
                }
                GeekModeLogger.log("DesktopRunner", err)
                _lastError.value = err
                _coreState.value = DesktopCoreState.ERROR
                cleanup()
                return false
            }

            _coreState.value = DesktopCoreState.RUNNING
            GeekModeLogger.log("DesktopRunner", "Ядро успешно запущено. HTTP: $httpPort, SOCKS: $socksPort (Listen: $listenAddress)")
            return true
        } catch (e: Exception) {
            val err = "Ошибка запуска Xray: ${e.message}"
            GeekModeLogger.log("DesktopRunner", err)
            _lastError.value = err
            _coreState.value = DesktopCoreState.ERROR
            cleanup()
            return false
        }
    }

    /**
     * Остановка ядра Xray.
     */
    @Synchronized
    fun stop() {
        GeekModeLogger.log("DesktopRunner", "Остановка ядра Xray...")
        _coreState.value = DesktopCoreState.STOPPED
        logJob?.cancel()
        logJob = null

        process?.let { proc ->
            if (proc.isAlive) {
                proc.destroy()
                val exited = proc.waitFor(1000, TimeUnit.MILLISECONDS)
                if (!exited && proc.isAlive) {
                    proc.destroyForcibly()
                    try { proc.waitFor(1, TimeUnit.SECONDS) } catch (_: Exception) {}
                }
            } else {
                try { proc.waitFor() } catch (_: Exception) {}
            }
        }

        killExistingZombieProcesses(if (isLaunchedWithSudo) currentSudoPassword else null)

        cleanup()
        GeekModeLogger.log("DesktopRunner", "Ядро Xray остановлено.")
    }

    private fun killExistingZombieProcesses(sudoPassword: String? = null) {
        try {
            val pidText = if (xrayPidFile.exists()) xrayPidFile.readText().trim() else ""
            val pid = pidText.toLongOrNull()
            if (pid != null && pid > 0L) {
                ProcessHandle.of(pid).ifPresent { handle ->
                    val cmd = handle.info().command().orElse("")
                    if (cmd.contains("xray", ignoreCase = true) || cmd.isBlank()) {
                        if (!handle.destroy()) {
                            handle.destroyForcibly()
                        }
                    }
                }
                if (!sudoPassword.isNullOrBlank()) {
                    try {
                        val killPb = ProcessBuilder("sudo", "-S", "kill", "-9", pid.toString())
                        val killProc = killPb.start()
                        killProc.outputStream.bufferedWriter().use { writer ->
                            writer.write("$sudoPassword\n")
                            writer.flush()
                        }
                        killProc.waitFor(500, TimeUnit.MILLISECONDS)
                    } catch (_: Exception) {}
                }
            }
        } catch (_: Exception) {}
    }

    fun isApiReady(): Boolean {
        return process?.isAlive == true && activeApiPort != null && activeBinaryFile != null
    }

    fun addOutboundsJson(json: String): Boolean {
        val port = activeApiPort ?: return false
        val bin = activeBinaryFile ?: return false
        if (process?.isAlive != true) return false
        val tmpFile = File(DesktopStorageManager.runtimeDir, "mt-add-${System.nanoTime()}.json")
        return try {
            tmpFile.writeText(json, Charsets.UTF_8)
            DesktopStorageManager.applyPrivateFilePermissions(tmpFile)
            runApiCommand(bin, listOf("api", "ado", "--server=127.0.0.1:$port", tmpFile.absolutePath))
        } catch (e: Exception) {
            GeekModeLogger.log("DesktopRunner", "MultiTunnel ado error: ${e.message}")
            false
        } finally {
            runCatching { if (tmpFile.exists()) tmpFile.delete() }
        }
    }

    fun removeOutbounds(vararg tags: String): Boolean {
        val cleanTags = tags.filter { it.isNotBlank() }
        if (cleanTags.isEmpty()) return true
        val port = activeApiPort ?: return false
        val bin = activeBinaryFile ?: return false
        if (process?.isAlive != true) return false
        return runApiCommand(bin, listOf("api", "rmo", "--server=127.0.0.1:$port") + cleanTags)
    }

    fun overrideBalancerTarget(balancerTag: String, targetTag: String): Boolean {
        val port = activeApiPort ?: return false
        val bin = activeBinaryFile ?: return false
        if (process?.isAlive != true) return false
        return runApiCommand(
            bin,
            listOf("api", "bo", "--server=127.0.0.1:$port", "-b", balancerTag, targetTag)
        )
    }

    private fun runApiCommand(bin: File, args: List<String>): Boolean {
        return try {
            val pb = ProcessBuilder(listOf(bin.absolutePath) + args).redirectErrorStream(true)
            pb.directory(bin.parentFile)
            val proc = pb.start()
            val finished = proc.waitFor(5, TimeUnit.SECONDS)
            if (!finished) {
                proc.destroyForcibly()
                GeekModeLogger.log("DesktopRunner", "Xray API command timed out: ${args.take(3).joinToString(" ")}")
                return false
            }
            val code = proc.exitValue()
            if (code != 0) {
                val out = runCatching { proc.inputStream.bufferedReader().readText().trim() }.getOrDefault("")
                GeekModeLogger.log("DesktopRunner", "Xray API command failed ($code): $out")
                false
            } else {
                true
            }
        } catch (e: Exception) {
            GeekModeLogger.log("DesktopRunner", "Xray API command exception: ${e.message}")
            false
        }
    }

    private fun allocateLoopbackPort(): Int? {
        return runCatching {
            java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")).use { it.localPort }
        }.getOrNull()
    }

    private fun cleanup() {
        process = null
        activeApiPort = null
        activeBinaryFile = null
        try {
            if (xrayPidFile.exists()) xrayPidFile.delete()
        } catch (_: Exception) {}
        isLaunchedWithSudo = false
    }
}
