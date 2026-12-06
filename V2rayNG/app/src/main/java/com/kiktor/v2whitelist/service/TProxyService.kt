package com.kiktor.v2whitelist.service

import android.content.Context
import android.os.ParcelFileDescriptor
import android.util.Log
import com.kiktor.v2whitelist.AppConfig
import com.kiktor.v2whitelist.contracts.Tun2SocksControl
import com.kiktor.v2whitelist.handler.MmkvManager
import com.kiktor.v2whitelist.handler.SettingsManager
import java.io.File

/**
 * Manages the tun2socks process that handles VPN traffic
 */
class TProxyService(
    private val context: Context,
    private val vpnInterface: ParcelFileDescriptor,
    private val isRunningProvider: () -> Boolean,
    private val restartCallback: () -> Unit,
    // Вызывается, если hev-socks5-tunnel не запустился или неожиданно завершился при работающем VPN
    private val onFailure: (() -> Unit)? = null
) : Tun2SocksControl {
    companion object {
        private const val MAX_RESTARTS = 3
        private const val STABLE_RUN_RESET_MS = 30_000L
        private val RESTART_BACKOFF_MS = longArrayOf(500L, 1500L, 3000L)

        @JvmStatic
        @Suppress("FunctionName")
        private external fun TProxyStartService(configPath: String, fd: Int)
        @JvmStatic
        @Suppress("FunctionName")
        private external fun TProxyStartServiceFromStr(configContent: String, fd: Int)
        @JvmStatic
        @Suppress("FunctionName")
        private external fun TProxyStopService()
        @JvmStatic
        @Suppress("FunctionName")
        private external fun TProxyGetStats(): LongArray?

        init {
            System.loadLibrary("hev-socks5-tunnel")
        }
    }

    @Volatile
    private var stopped = false

    /**
     * Starts the tun2socks process with the appropriate parameters.
     */
    override fun startTun2Socks() {
        stopped = false
        // Удаляем устаревший файл конфига, если остался от прошлых версий
        runCatching {
            val legacyFile = File(context.filesDir, "hev-socks5-tunnel.yaml")
            if (legacyFile.exists()) legacyFile.delete()
        }

        Thread {
            var attempt = 0
            while (!stopped && isRunningProvider()) {
                val startedAt = android.os.SystemClock.elapsedRealtime()
                try {
                    // Конфигурация (включая временные SOCKS5-учётные данные) передаётся только в память
                    TProxyStartServiceFromStr(buildConfig(), vpnInterface.fd)
                } catch (err: Error) {
                    // UnsatisfiedLinkError и прочие фатальные Error не повторяем
                    Log.e(AppConfig.TAG, "HevSocks5Tunnel fatal error: ${err.message}", err)
                    onFailure?.invoke()
                    return@Thread
                } catch (e: Exception) {
                    Log.e(AppConfig.TAG, "HevSocks5Tunnel exception: ${e.message}", e)
                }

                if (stopped || !isRunningProvider()) {
                    return@Thread
                }

                val elapsed = android.os.SystemClock.elapsedRealtime() - startedAt
                if (elapsed >= STABLE_RUN_RESET_MS) {
                    attempt = 0
                }

                if (attempt >= MAX_RESTARTS) {
                    Log.e(AppConfig.TAG, "HevSocks5Tunnel неожиданно завершился после $MAX_RESTARTS попыток перезапуска")
                    onFailure?.invoke()
                    return@Thread
                }

                val backoffMs = RESTART_BACKOFF_MS[attempt.coerceAtMost(RESTART_BACKOFF_MS.lastIndex)]
                attempt++
                Log.w(AppConfig.TAG, "HevSocks5Tunnel завершился при работающем VPN, перезапуск #$attempt через ${backoffMs}мс...")
                try {
                    Thread.sleep(backoffMs)
                } catch (_: InterruptedException) {
                    return@Thread
                }
            }
        }.start()
    }

    private fun buildConfig(): String {
        val socksPort = SettingsManager.getSocksPort()
        val vpnConfig = SettingsManager.getCurrentVpnInterfaceAddressConfig()
        return buildString {
            appendLine("tunnel:")
            appendLine("  mtu: ${SettingsManager.getVpnMtu()}")
            appendLine("  ipv4: ${vpnConfig.ipv4Client}")

            if (MmkvManager.decodeSettingsBool(AppConfig.PREF_PREFER_IPV6)) {
                appendLine("  ipv6: '${vpnConfig.ipv6Client}'")
            }

            appendLine("socks5:")
            appendLine("  port: ${socksPort}")
            appendLine("  address: ${AppConfig.LOOPBACK}")
            appendLine("  udp: 'udp'")
            val socksUser = SettingsManager.getSocksUser()
            val socksPass = SettingsManager.getSocksPass()
            if (socksUser.isNotEmpty() && socksPass.isNotEmpty()) {
                appendLine("  username: '${socksUser}'")
                appendLine("  password: '${socksPass}'")
            }

            // Read-write timeout settings
            val timeoutSetting = MmkvManager.decodeSettingsString(AppConfig.PREF_HEV_TUNNEL_RW_TIMEOUT) ?: AppConfig.HEVTUN_RW_TIMEOUT
            val parts = timeoutSetting.split(",")
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            val tcpTimeout = parts.getOrNull(0)?.toIntOrNull() ?: 300
            val udpTimeout = parts.getOrNull(1)?.toIntOrNull() ?: 60

            appendLine("misc:")
            appendLine("  tcp-read-write-timeout: ${tcpTimeout * 1000}")
            appendLine("  udp-read-write-timeout: ${udpTimeout * 1000}")
            appendLine("  log-level: ${MmkvManager.decodeSettingsString(AppConfig.PREF_HEV_TUNNEL_LOGLEVEL) ?: "warn"}")
        }
    }

    /**
     * Stops the tun2socks process
     */
    override fun stopTun2Socks() {
        stopped = true
        try {
            Log.i(AppConfig.TAG, "TProxyStopService...")
            TProxyStopService()
        } catch (e: Exception) {
            Log.e(AppConfig.TAG, "Failed to stop hev-socks5-tunnel", e)
        }
    }
}
