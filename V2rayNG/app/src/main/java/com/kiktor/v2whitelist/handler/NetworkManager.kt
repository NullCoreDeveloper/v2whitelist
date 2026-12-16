package com.kiktor.v2whitelist.handler

import android.content.Context
import android.util.Log
import com.kiktor.v2whitelist.handler.GeekModeLogger
import com.kiktor.v2whitelist.AppConfig
import com.kiktor.v2whitelist.R
import com.kiktor.v2whitelist.util.MessageUtil
import kotlinx.coroutines.delay
import java.net.InetSocketAddress
import java.net.Socket

object NetworkManager {

    /**
     * Ожидает появления реального доступа в интернет с таймаутом (не более maxWaitMs).
     * Защищает кэш серверов от удаления при выключенном WiFi или отсутствии сети.
     */
    suspend fun waitForInternet(context: Context, maxWaitMs: Long = 5000L) {
        val checkEnabled = NetworkControlManager.getPolicy().startupNetworkCheckEnabled
        if (!checkEnabled) return

        val startTime = System.currentTimeMillis()
        var isWaiting = false
        while (System.currentTimeMillis() - startTime < maxWaitMs) {
            val hasInternet = checkInternetStatus() != 2

            if (hasInternet) {
                if (isWaiting) {
                    GeekModeLogger.log("Network", "waitForInternet: Интернет появился")
                }
                return
            }

            if (!isWaiting) {
                GeekModeLogger.log("Network", "waitForInternet: Нет прямого доступа в интернет. Ожидание сети...")
                isWaiting = true
            }
            MessageUtil.sendMsg2UI(context, AppConfig.MSG_UI_STATUS_UPDATE, context.getString(R.string.status_waiting_for_network))
            
            delay(1500)
        }
        GeekModeLogger.log("Network", "waitForInternet: таймаут ожидания сети (${maxWaitMs}ms), продолжаем работу")
    }

    /**
     * Проверяет состояние интернета.
     * @return 0 - OK (всё доступно), 1 - JAMMED (только Яндекс), 2 - NO_INTERNET (ничего не доступно)
     */
    fun checkInternetStatus(): Int {
        val checkEnabled = NetworkControlManager.getPolicy().startupNetworkCheckEnabled
        if (!checkEnabled) {
            if (!V2RayServiceManager.isRunning()) {
                AndroidEsapManager.resolveNetworkContext(0)
            }
            return 0 // OK
        }

        var url1 = com.kiktor.v2whitelist.handler.MmkvManager.decodeSettingsString(AppConfig.PREF_NETWORK_CHECK_URL_1, "google.com") ?: "google.com"
        var url2 = com.kiktor.v2whitelist.handler.MmkvManager.decodeSettingsString(AppConfig.PREF_NETWORK_CHECK_URL_2, "ya.ru") ?: "ya.ru"
        if (url1.isBlank()) url1 = "google.com"
        if (url2.isBlank()) url2 = "ya.ru"

        val status = kotlinx.coroutines.runBlocking {
            com.kiktor.v2whitelist.core.domain.network.NetworkStatusChecker.checkTcpInternetStatus(url1, url2, 800L)
        }
        if (status == 2) {
            // Если быстрый TCP-пинг показал NO_INTERNET из-за заблокированного DoT/DNS на белых списках,
            // запускаем резервную проверку белого списка (UDP DNS оператора + hardcoded IP Яндекса)
            val host2 = WhitelistDnsFallbackHelper.extractHost(url2)
            if (host2.equals("ya.ru", ignoreCase = true) || host2.equals("yandex.ru", ignoreCase = true)) {
                if (WhitelistDnsFallbackHelper.checkWhitelistHttpFallback(url2, 1500)) {
                    GeekModeLogger.log("Network", "checkInternetStatus: ya.ru accessible via Whitelist fallback -> STATUS_WHITELIST_ONLY")
                    if (!V2RayServiceManager.isRunning()) {
                        AndroidEsapManager.resolveNetworkContext(1)
                    }
                    return 1 // JAMMED (STATUS_WHITELIST_ONLY)
                }
            }
        }
        if (status != 2 && !V2RayServiceManager.isRunning()) {
            AndroidEsapManager.resolveNetworkContext(status)
        }
        com.kiktor.v2whitelist.core.model.logger.ServiceNetworkAuditLog.record(
            module = com.kiktor.v2whitelist.core.model.logger.ServiceNetworkModule.NETWORK_CHECK,
            hostOrUrl = "$url1, $url2",
            route = com.kiktor.v2whitelist.core.model.logger.NetworkAuditRoute.DIRECT,
            status = if (status == 2) {
                com.kiktor.v2whitelist.core.model.logger.NetworkAuditStatus.ERROR
            } else {
                com.kiktor.v2whitelist.core.model.logger.NetworkAuditStatus.OK
            },
            detail = when (status) {
                0 -> "FULL_INTERNET"
                1 -> "WHITELIST_ONLY"
                else -> "NO_INTERNET"
            }
        )
        return status
    }

    /**
     * Проверяет доступность заданного HTTP/HTTPS URL (возвращает true, если код 200..399).
     */
    fun checkHttpAccess(urlString: String, timeoutMs: Int = 3500): Boolean {
        var conn: java.net.HttpURLConnection? = null
        return try {
            val url = java.net.URL(urlString)
            conn = (url.openConnection() as java.net.HttpURLConnection).apply {
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                instanceFollowRedirects = true
                requestMethod = "GET"
                setRequestProperty("User-Agent", "v2whitelist/${com.kiktor.v2whitelist.BuildConfig.VERSION_NAME}")
            }
            val responseCode = conn.responseCode
            responseCode in 200..399
        } catch (_: Exception) {
            val host = WhitelistDnsFallbackHelper.extractHost(urlString)
            if (host.equals("ya.ru", ignoreCase = true) || host.equals("yandex.ru", ignoreCase = true)) {
                WhitelistDnsFallbackHelper.checkWhitelistHttpFallback(urlString, timeoutMs)
            } else {
                false
            }
        } finally {
            try { conn?.disconnect() } catch (_: Exception) {}
        }
    }

    @Volatile
    private var lastFailureReportCheckTime = 0L
    @Volatile
    private var lastFailureReportCheckResult = false

    /**
     * Проверяет, следует ли фиксировать и отображать ошибку обновления подписки.
     * 
     * Логика:
     * - Проверяем доступность ya.ru и google.com.
     * - Если ОБА доступны (ya.ru && google.com) -> интернет полноценный, ошибка в самой подписке -> true (выводим ошибку).
     * - Если доступен только ya.ru (а google.com нет) -> белые списки / глушат зарубежный трафик -> false (игнорируем).
     * - Если оба не прошли -> интернета нет -> false (игнорируем).
     */
    fun shouldReportSubscriptionFailure(forceRefresh: Boolean = false): Boolean {
        val checkEnabled = NetworkControlManager.getPolicy().startupNetworkCheckEnabled
        if (!checkEnabled) return true // Assume failure is real if check is disabled

        val now = System.currentTimeMillis()
        if (!forceRefresh && (now - lastFailureReportCheckTime < 10_000L)) {
            return lastFailureReportCheckResult
        }

        var url1 = com.kiktor.v2whitelist.handler.MmkvManager.decodeSettingsString(AppConfig.PREF_NETWORK_CHECK_URL_1, "google.com") ?: "google.com"
        var url2 = com.kiktor.v2whitelist.handler.MmkvManager.decodeSettingsString(AppConfig.PREF_NETWORK_CHECK_URL_2, "ya.ru") ?: "ya.ru"
        if (url1.isBlank()) url1 = "google.com"
        if (url2.isBlank()) url2 = "ya.ru"

        val yaOk = checkHttpAccess("https://$url2")
        val result = if (!yaOk) {
            // ya.ru не доступен -> условие "оба доступны" уже не выполнено
            false
        } else {
            // ya.ru доступен, теперь проверяем google.com
            checkHttpAccess("https://$url1")
        }

        lastFailureReportCheckTime = now
        lastFailureReportCheckResult = result
        GeekModeLogger.log("Network", "shouldReportSubscriptionFailure: yaOk=$yaOk, bothOk=$result")
        return result
    }

    /**
     * Проверяет наличие активного сетевого интерфейса TUN (VPN интерфейса).
     */
    fun hasTunInterface(): Boolean {
        return try {
            val interfaces = java.net.NetworkInterface.getNetworkInterfaces() ?: return false
            interfaces.asSequence().any { it.isUp && it.name.startsWith("tun") }
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Проверяет, активен ли системный транспорт TRANSPORT_VPN (через ConnectivityManager).
     */
    fun isSystemVpnTransport(context: Context): Boolean {
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager ?: return false
            val activeCaps = cm.getNetworkCapabilities(cm.activeNetwork)
            if (activeCaps?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN) == true) {
                return true
            }
            cm.allNetworks.any { net ->
                cm.getNetworkCapabilities(net)?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN) == true
            }
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Проверяет, активно ли Wi-Fi подключение.
     */
    fun isWifiActive(context: Context): Boolean {
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager ?: return false
            val activeCaps = cm.getNetworkCapabilities(cm.activeNetwork)
            activeCaps?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) == true
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Проверяет, активно ли подключение по сотовой сети (Cellular/Mobile).
     */
    fun isCellularActive(context: Context): Boolean {
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager ?: return false
            val activeCaps = cm.getNetworkCapabilities(cm.activeNetwork)
            activeCaps?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) == true
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Проверяет, активно ли любое реальное VPN-соединение:
     * 1. Внутренний сервис V2RayServiceManager (ядро живо и работает)
     * 2. Системный транспорт TRANSPORT_VPN в ConnectivityManager (активное соединение в ОС)
     * 3. Локальный SOCKS5-прокси в ядре
     *
     * Примечание: hasTunInterface() намеренно не используется здесь вслепую,
     * так как висящий в ОС tun-интерфейс без работающего сервиса/процесса
     * является "зомби" и приводит к ложным срабатываниям и утечкам IP.
     */
    fun isVpnActive(context: Context): Boolean {
        if (V2RayServiceManager.isRunning()) return true
        if (isSystemVpnTransport(context)) return true
        if (SmartConnectManager.isProxyRunning(SettingsManager.getSocksPort())) return true
        return false
    }
}
