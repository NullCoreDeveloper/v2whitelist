package com.kiktor.v2whitelist.handler
import kotlinx.coroutines.launch
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.kiktor.v2whitelist.AppConfig
import com.kiktor.v2whitelist.R
import com.kiktor.v2whitelist.dto.IPAPIInfo
import com.kiktor.v2whitelist.handler.MmkvManager
import com.kiktor.v2whitelist.util.HttpUtil
import com.kiktor.v2whitelist.util.JsonUtil
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.URL
import java.net.UnknownHostException

object SpeedtestManager {

    private val tcpTestingSockets = ArrayList<Socket?>()

    /**
     * Measures the TCP connection time to a given URL and port.
     *
     * @param url The URL to connect to.
     * @param port The port to connect to.
     * @return The connection time in milliseconds, or -1 if the connection failed.
     */
    suspend fun tcping(url: String, port: Int): Long {
        var time = -1L
        for (k in 0 until 2) {
            val one = com.kiktor.v2whitelist.core.domain.ping.rawTcpPing(url, port, 3000)
            if (!currentCoroutineContext().isActive) {
                break
            }
            if (one != -1L && (time == -1L || one < time)) {
                time = one
            }
        }
        return time
    }

    /**
     * Measures the time taken to establish a TCP connection to a given URL and port.
     *
     * @param url The URL to connect to.
     * @param port The port to connect to.
     * @return The connection time in milliseconds, or -1 if the connection failed.
     */
    fun socketConnectTime(url: String, port: Int): Long {
        return kotlinx.coroutines.runBlocking {
            com.kiktor.v2whitelist.core.domain.ping.rawTcpPing(url, port, 3000)
        }
    }

    /**
     * Closes all TCP sockets that are currently being tested.
     */
    fun closeAllTcpSockets() {
        synchronized(this) {
            tcpTestingSockets.forEach {
                it?.close()
            }
            tcpTestingSockets.clear()
        }
    }

    /**
     * Замеряет скорость скачивания через локальный SOCKS-прокси ядра на [socksPort].
     * Скачивает [bytes] байт с Cloudflare и возвращает скорость в Мбит/с,
     * или null если соединение не прошло / таймаут / ошибка.
     *
     * @param socksPort  локальный порт SOCKS5 поднятого ядра
     * @param bytes      объём загрузки в байтах (default: 2 МБ)
     * @param timeoutMs  таймаут в мс (default: 8 сек)
     */
    suspend fun measureSpeedThroughProxy(
        socksPort: Int,
        bytes: Long = 2_000_000L,
        timeoutMs: Int = 5_000
    ): Double? = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        return@withContext try {
            val url = URL(AppConfig.SPEED_CHECK_URL + bytes)
            val socksUser = SettingsManager.getSocksUser()
            val socksPass = SettingsManager.getSocksPass()
            if (socksUser.isNotEmpty() && socksPass.isNotEmpty()) {
                com.kiktor.v2whitelist.core.domain.security.LoopbackProxyAuthenticator.install(
                    userProvider = { SettingsManager.getSocksUser() },
                    passProvider = { SettingsManager.getSocksPass() },
                    allowedPortsProvider = { setOf(socksPort) }
                )
            }

            val proxy = Proxy(Proxy.Type.SOCKS, InetSocketAddress(AppConfig.LOOPBACK, socksPort))
            val conn = url.openConnection(proxy) as java.net.HttpURLConnection
            conn.connectTimeout = timeoutMs
            conn.readTimeout = timeoutMs
            conn.requestMethod = "GET"

            val job = launch {
                try {
                    kotlinx.coroutines.awaitCancellation()
                } finally {
                    Thread { try { conn.disconnect() } catch (e: Exception) {} }.start()
                }
            }

            val start = SystemClock.elapsedRealtime()
            var totalRead = 0L
            var stream: InputStream? = null
            var firstByteTime = 0L
            var failureReason: String? = null

            try {
                conn.connect()
                val responseCode = conn.responseCode
                if (responseCode !in 200..299) {
                    failureReason = "HTTP $responseCode"
                } else {
                    stream = conn.inputStream
                    val buf = ByteArray(8192)
                    var n: Int
                    while (stream.read(buf).also { n = it } != -1) {
                        if (!isActive) break
                        if (firstByteTime == 0L) {
                            firstByteTime = SystemClock.elapsedRealtime()
                        }
                        totalRead += n
                        if (SystemClock.elapsedRealtime() - start > timeoutMs) break
                    }
                }
            } catch (e: IOException) {
                if (totalRead == 0L) {
                    failureReason = "${e.javaClass.simpleName}: ${e.message ?: "no details"}"
                }
                // Если данные уже успели частично прочитаться, считаем таймаут чтения нормой
            } finally {
                job.cancel()
                try { stream?.close() } catch (e: Exception) {}
                conn.disconnect()
            }

            val totalElapsedMs = SystemClock.elapsedRealtime() - start
            if (firstByteTime == 0L || totalRead == 0L) {
                val reason = failureReason ?: "empty response"
                GeekModeLogger.log("SpeedTest", "Замер скорости не удался за ${totalElapsedMs}мс ($reason)")
                return@withContext null
            }

            val elapsedSec = (SystemClock.elapsedRealtime() - firstByteTime) / 1000.0
            if (elapsedSec <= 0.05) {
                GeekModeLogger.log("SpeedTest", "Замер скорости отклонён: слишком короткий интервал (%.3f сек, %d байт)".format(elapsedSec, totalRead))
                return@withContext null
            }

            val mbps = (totalRead.toDouble() / elapsedSec) * 8.0 / 1_000_000.0
            GeekModeLogger.log("SpeedTest", "Чистый замер: скачано $totalRead байт за %.2f сек → %.2f Мбит/с".format(elapsedSec, mbps))
            mbps
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            Log.e(AppConfig.TAG, "measureSpeedThroughProxy error: ${e.message}")
            null
        }
    }

    /**
     * Tests the connection to a given URL and port.
     *
     * @param context The Context in which the test is running.
     * @param port The port to connect to.
     * @return A pair containing the elapsed time in milliseconds and the result message.
     */
    suspend fun testConnection(
        context: Context,
        port: Int,
        timeoutMs: Int = 15000,
        allowWarmDoubleProbe: Boolean = NetworkControlManager.getPolicy().heartbeatWarmDoubleProbe
    ): Pair<Long, String> = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val primaryUrl = SettingsManager.getDelayTestUrl()
        val urls = listOf(
            primaryUrl,
            "https://cp.cloudflare.com/generate_204",
            "https://www.google.com/generate_204"
        ).distinct()

        var lastErrorResult = ""
        for (url in urls) {
            if (!isActive) return@withContext Pair(-1L, "")
            val conn = HttpUtil.createProxyConnection(
                url,
                port,
                timeoutMs,
                timeoutMs,
                proxyType = Proxy.Type.SOCKS
            ) ?: continue

            val job = launch {
                try {
                    kotlinx.coroutines.awaitCancellation()
                } finally {
                    Thread { try { conn.disconnect() } catch (_: Exception) {} }.start()
                }
            }

            try {
                val start = SystemClock.elapsedRealtime()
                if (!isActive) return@withContext Pair(-1L, "")

                val code = conn.responseCode
                val measured = SystemClock.elapsedRealtime() - start

                if (!isActive) return@withContext Pair(-1L, "")

                when {
                    code == 204 || (code == 200 && conn.contentLengthLong == 0L) -> {
                        val warmed = if (allowWarmDoubleProbe) {
                            measureWarmConnectionOnce(url, port, minOf(timeoutMs, 3500))
                        } else {
                            -1L
                        }
                        val finalMs = if (warmed > 0L) warmed else measured
                        return@withContext Pair(finalMs, context.getString(R.string.connection_test_available, finalMs))
                    }
                    else -> {
                        lastErrorResult = context.getString(R.string.connection_test_error_status_code, code)
                    }
                }
            } catch (e: IOException) {
                Log.e(AppConfig.TAG, "Connection test IOException ($url)", e)
                lastErrorResult = context.getString(R.string.connection_test_error, e.message)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Log.e(AppConfig.TAG, "Connection test Exception ($url)", e)
                lastErrorResult = context.getString(R.string.connection_test_error, e.message)
            } finally {
                job.cancel()
                conn.disconnect()
            }
        }

        return@withContext Pair(-1L, lastErrorResult)
    }

    private suspend fun measureWarmConnectionOnce(url: String, port: Int, timeoutMs: Int): Long = kotlinx.coroutines.coroutineScope {
        val conn = HttpUtil.createProxyConnection(
            url,
            port,
            timeoutMs,
            timeoutMs,
            proxyType = Proxy.Type.SOCKS
        ) ?: return@coroutineScope -1L

        val job = launch {
            try {
                kotlinx.coroutines.awaitCancellation()
            } finally {
                Thread { try { conn.disconnect() } catch (_: Exception) {} }.start()
            }
        }

        return@coroutineScope try {
            val start = SystemClock.elapsedRealtime()
            val code = conn.responseCode
            val measured = SystemClock.elapsedRealtime() - start
            if (code == 204 || (code == 200 && conn.contentLengthLong == 0L)) measured else -1L
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            -1L
        } finally {
            job.cancel()
            conn.disconnect()
        }
    }

    fun getRemoteIPInfo(overrideSocksPort: Int? = null, isManual: Boolean = false): String? {
        val url = MmkvManager.decodeSettingsString(AppConfig.PREF_IP_API_URL)
            .takeIf { !it.isNullOrBlank() } ?: AppConfig.IP_API_URL

        val policy = NetworkControlManager.getPolicy()
        val isRunning = V2RayServiceManager.isRunning() == true
        val hasProxyOverride = overrideSocksPort != null && overrideSocksPort > 0
        when (policy.exitIpPolicy) {
            com.kiktor.v2whitelist.core.model.network.ExitIpPolicy.DISABLED -> {
                NetworkControlManager.recordBlocked(
                    com.kiktor.v2whitelist.core.model.logger.ServiceNetworkModule.EXIT_IP,
                    url,
                    "ExitIP disabled in policy"
                )
                return null
            }
            com.kiktor.v2whitelist.core.model.network.ExitIpPolicy.MANUAL_ONLY -> {
                if (!isManual) return null
            }
            com.kiktor.v2whitelist.core.model.network.ExitIpPolicy.ON_VPN_CONNECT -> {
                if (!isManual && !isRunning && !hasProxyOverride) return null
            }
            com.kiktor.v2whitelist.core.model.network.ExitIpPolicy.AUTO -> Unit
        }

        val candidateSocks = when {
            hasProxyOverride -> overrideSocksPort!!
            isRunning -> SettingsManager.getSocksPort()
            else -> 0
        }
        val effectiveHasProxy = hasProxyOverride || (isRunning && candidateSocks > 0)
        val (ports, usingExternalVpn) = kotlinx.coroutines.runBlocking {
            NetworkControlManager.resolvePortsWithExternalVpn(
                context = com.kiktor.v2whitelist.AngApplication.application,
                routePolicy = policy.exitIpRoutePolicy,
                proxyPort = candidateSocks,
                isVpnRunning = effectiveHasProxy,
                preferDirectInAuto = false
            )
        }
        if (ports.isEmpty()) {
            NetworkControlManager.recordBlocked(
                com.kiktor.v2whitelist.core.model.logger.ServiceNetworkModule.EXIT_IP,
                url,
                "Blocked by exitIpRoutePolicy=${policy.exitIpRoutePolicy}"
            )
            return null
        }

        var content: String? = null
        for (port in ports) {
            if (usingExternalVpn && !ExternalVpnGuard.isExternalVpnStillAlive(com.kiktor.v2whitelist.AngApplication.application)) {
                ExternalVpnGuard.invalidateCache()
                NetworkControlManager.recordBlocked(
                    com.kiktor.v2whitelist.core.model.logger.ServiceNetworkModule.EXIT_IP,
                    url,
                    "Aborted: external VPN TUN dropped"
                )
                return null
            }
            val res = if (port > 0) {
                try {
                    HttpUtil.getUrlContentViaSocks(url, null, 5000, port)
                } catch (_: Exception) {
                    null
                }
            } else {
                try {
                    HttpUtil.getUrlContent(url, 5000, 0)
                } catch (_: Exception) {
                    null
                }
            }
            NetworkControlManager.recordAttempt(
                com.kiktor.v2whitelist.core.model.logger.ServiceNetworkModule.EXIT_IP,
                url,
                port,
                !res.isNullOrBlank()
            )
            if (!res.isNullOrBlank()) {
                content = res
                break
            }
        }
        if (content.isNullOrBlank()) return null

        val ipInfo = JsonUtil.fromJson(content, IPAPIInfo::class.java) ?: return null

        val ip = listOf(
            ipInfo.ip,
            ipInfo.clientIp,
            ipInfo.ip_addr,
            ipInfo.query
        ).firstOrNull { !it.isNullOrBlank() }

        val country = listOf(
            ipInfo.country_code,
            ipInfo.country,
            ipInfo.countryCode,
            ipInfo.location?.country_code
        ).firstOrNull { !it.isNullOrBlank() }

        return "(${country ?: "unknown"}) ${ip ?: "unknown"}"
    }
}
