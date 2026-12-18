package com.kiktor.v2whitelist.handler

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.SystemClock
import android.util.Log
import com.kiktor.v2whitelist.AppConfig
import com.kiktor.v2whitelist.core.model.logger.NetworkAuditRoute
import com.kiktor.v2whitelist.core.model.logger.NetworkAuditStatus
import com.kiktor.v2whitelist.core.model.logger.ServiceNetworkAuditLog
import com.kiktor.v2whitelist.core.model.logger.ServiceNetworkModule
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Исключение немедленной отмены операции VPN_ONLY при падении стороннего TUN/VPN-интерфейса.
 */
class ExternalVpnDroppedException(
    message: String = "External VPN TUN dropped during VPN_ONLY operation"
) : CancellationException(message)

/**
 * Проверяет, действительно ли включённый сторонний VPN пропускает трафик ПроБела через себя
 * (защита от split-tunneling), и отслеживает падение TUN во время операций `VPN_ONLY`.
 */
object ExternalVpnGuard {

    private const val CACHE_TTL_MS = 30_000L
    private const val PROBE_TIMEOUT_MS = 3_500

    private val IP_ENDPOINTS = listOf(
        "https://api.ipify.org",
        "https://ifconfig.me/ip",
        "https://checkip.amazonaws.com"
    )

    private val IPV4_REGEX = Regex("""^\d{1,3}(?:\.\d{1,3}){3}$""")
    private val IPV6_REGEX = Regex("""^[0-9a-fA-F:]+$""")

    private val isProbing = object : ThreadLocal<Boolean>() {
        override fun initialValue(): Boolean = false
    }

    @Volatile
    private var cachedNetworkKey: String? = null

    @Volatile
    private var cachedAllowed: Boolean = false

    @Volatile
    private var cachedAtMs: Long = 0L

    private val cacheLock = Any()

    /**
     * Чистая логика решения по результатам сравнения внешнего IP напрямую и через дефолтный маршрут (VPN):
     * - если через VPN IP получить не удалось -> false;
     * - если напрямую не удалось, а через VPN удалось -> true;
     * - если оба IP получены и совпадают -> трафик идёт мимо VPN -> false;
     * - если IP различаются -> трафик идёт через VPN -> true.
     */
    internal fun evaluateDecision(directIp: String?, vpnIp: String?): Boolean {
        val cleanVpn = normalizeIp(vpnIp) ?: return false
        val cleanDirect = normalizeIp(directIp) ?: return true
        return !cleanDirect.equals(cleanVpn, ignoreCase = true)
    }

    internal fun normalizeIp(raw: String?): String? {
        val candidate = raw?.trim()?.lineSequence()?.firstOrNull()?.trim() ?: return null
        if (candidate.isEmpty()) return null
        if (IPV4_REGEX.matches(candidate)) return candidate
        if (candidate.contains(':') && IPV6_REGEX.matches(candidate)) return candidate.lowercase()
        return null
    }

    fun invalidateCache() {
        synchronized(cacheLock) {
            cachedNetworkKey = null
            cachedAllowed = false
            cachedAtMs = 0L
        }
    }

    fun isExternalVpnStillAlive(context: Context): Boolean {
        return NetworkManager.isSystemVpnTransport(context) && NetworkManager.hasTunInterface()
    }

    fun ensureExternalVpnAliveOrThrow(
        context: Context,
        module: ServiceNetworkModule,
        target: String
    ) {
        if (!isExternalVpnStillAlive(context)) {
            invalidateCache()
            NetworkControlManager.recordBlocked(
                module,
                target,
                "Aborted: external VPN/TUN dropped during VPN_ONLY operation"
            )
            Log.w(AppConfig.TAG, "ExternalVpnGuard: TUN dropped during $module operation for $target — aborting")
            GeekModeLogger.log("NetworkControl", "Aborted $module: external VPN TUN dropped")
            throw ExternalVpnDroppedException()
        }
    }

    fun findActiveExternalVpnNetwork(context: Context): Network? {
        if (V2RayServiceManager.isRunning()) return null
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return null
            val active = cm.activeNetwork
            if (active != null && cm.getNetworkCapabilities(active)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true) {
                return active
            }
            cm.allNetworks.firstOrNull { net ->
                cm.getNetworkCapabilities(net)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
            }
        } catch (_: Exception) {
            null
        }
    }

    fun findPhysicalNetwork(context: Context): Network? {
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return null
            val candidates = cm.allNetworks.filter { net ->
                val caps = cm.getNetworkCapabilities(net) ?: return@filter false
                !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                    (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ||
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
            }
            candidates.firstOrNull { net ->
                cm.getNetworkCapabilities(net)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
            } ?: candidates.firstOrNull()
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Проверяет, разрешено ли выполнять операцию `VPN_ONLY` через включённый сторонний VPN.
     * Сравнивает внешний IP через физическую сеть и через системный маршрут (VPN).
     */
    suspend fun isExternalVpnCarryingOurTraffic(
        context: Context,
        forceRefresh: Boolean = false
    ): Boolean = withContext(Dispatchers.IO) {
        if (V2RayServiceManager.isRunning()) return@withContext false
        if (!NetworkControlManager.getPolicy().allowExternalVpnForVpnOnly) return@withContext false
        if (isProbing.get() == true) return@withContext false

        val vpnNet = findActiveExternalVpnNetwork(context) ?: run {
            invalidateCache()
            return@withContext false
        }
        val netKey = vpnNet.toString()
        val now = SystemClock.elapsedRealtime()

        if (!forceRefresh) {
            synchronized(cacheLock) {
                if (cachedNetworkKey == netKey && (now - cachedAtMs) in 0..CACHE_TTL_MS) {
                    return@withContext cachedAllowed
                }
            }
        }

        val physicalNet = findPhysicalNetwork(context)
        isProbing.set(true)
        val (directIp, vpnIp) = try {
            coroutineScope {
                val directDef = async(Dispatchers.IO) {
                    if (physicalNet != null) fetchExternalIp(physicalNet) else null
                }
                val vpnDef = async(Dispatchers.IO) {
                    fetchExternalIp(null)
                }
                directDef.await() to vpnDef.await()
            }
        } finally {
            isProbing.set(false)
        }

        // Если за время проверки TUN уже упал — немедленно запрещаем.
        if (!isExternalVpnStillAlive(context)) {
            invalidateCache()
            GeekModeLogger.log("NetworkControl", "External VPN check aborted: TUN dropped during probe")
            return@withContext false
        }

        val allowed = evaluateDecision(directIp, vpnIp)
        synchronized(cacheLock) {
            cachedNetworkKey = netKey
            cachedAllowed = allowed
            cachedAtMs = SystemClock.elapsedRealtime()
        }

        val summary = "direct=${directIp ?: "fail"}, vpn=${vpnIp ?: "fail"} -> allowed=$allowed"
        Log.i(AppConfig.TAG, "ExternalVpnGuard: $summary")
        GeekModeLogger.log("NetworkControl", "External VPN check: $summary")
        ServiceNetworkAuditLog.record(
            module = ServiceNetworkModule.NETWORK_CHECK,
            hostOrUrl = "external-vpn-ip-check",
            route = if (allowed) NetworkAuditRoute.VPN else NetworkAuditRoute.BLOCKED,
            status = if (allowed) NetworkAuditStatus.OK else NetworkAuditStatus.BLOCKED_BY_POLICY,
            detail = summary
        )
        allowed
    }

    /**
     * Выполняет [block], отслеживая падение стороннего TUN/VPN-интерфейса.
     * Как только VPN-транспорт пропадает, немедленно сбрасывает кэш и отменяет [block] через [ExternalVpnDroppedException].
     */
    suspend fun <T> withExternalVpnDropGuard(
        context: Context,
        active: Boolean,
        module: ServiceNetworkModule,
        target: String,
        block: suspend () -> T
    ): T {
        if (!active) return block()
        ensureExternalVpnAliveOrThrow(context, module, target)

        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val initialVpnNet = findActiveExternalVpnNetwork(context)
        val dropped = AtomicBoolean(false)

        return coroutineScope {
            val scopeJob = coroutineContext[kotlinx.coroutines.Job]
            val callback = if (cm != null) {
                object : ConnectivityManager.NetworkCallback() {
                    override fun onLost(network: Network) {
                        if (initialVpnNet == null || network == initialVpnNet || !isExternalVpnStillAlive(context)) {
                            if (dropped.compareAndSet(false, true)) {
                                invalidateCache()
                                NetworkControlManager.recordBlocked(
                                    module,
                                    target,
                                    "Aborted mid-flight: external VPN TUN lost"
                                )
                                Log.w(AppConfig.TAG, "ExternalVpnGuard: onLost($network) during $module — cancelling job")
                                GeekModeLogger.log("NetworkControl", "Aborted $module: external VPN TUN lost")
                                scopeJob?.cancel(ExternalVpnDroppedException())
                            }
                        }
                    }
                }
            } else null

            if (cm != null && callback != null) {
                try {
                    val req = NetworkRequest.Builder()
                        .addTransportType(NetworkCapabilities.TRANSPORT_VPN)
                        .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                        .build()
                    cm.registerNetworkCallback(req, callback)
                } catch (e: Exception) {
                    Log.w(AppConfig.TAG, "ExternalVpnGuard: failed to register NetworkCallback: ${e.message}")
                }
            }

            try {
                val result = block()
                if (dropped.get()) throw ExternalVpnDroppedException()
                result
            } finally {
                if (cm != null && callback != null) {
                    try {
                        cm.unregisterNetworkCallback(callback)
                    } catch (_: Exception) {
                    }
                }
            }
        }
    }

    private fun fetchExternalIp(bindNetwork: Network?): String? {
        for (endpoint in IP_ENDPOINTS) {
            var conn: HttpURLConnection? = null
            try {
                val url = URL(endpoint)
                conn = if (bindNetwork != null) {
                    bindNetwork.openConnection(url) as HttpURLConnection
                } else {
                    url.openConnection() as HttpURLConnection
                }
                conn.connectTimeout = PROBE_TIMEOUT_MS
                conn.readTimeout = PROBE_TIMEOUT_MS
                conn.instanceFollowRedirects = true
                conn.requestMethod = "GET"
                conn.setRequestProperty("User-Agent", "curl/8.0")
                if (conn.responseCode in 200..299) {
                    val body = conn.inputStream.bufferedReader().use { reader ->
                        val buf = CharArray(128)
                        val n = reader.read(buf)
                        if (n > 0) String(buf, 0, n) else ""
                    }
                    val ip = normalizeIp(body)
                    if (ip != null) return ip
                }
            } catch (_: IOException) {
                // пробуем следующий эндпоинт
            } catch (_: Exception) {
                // пробуем следующий эндпоинт
            } finally {
                try {
                    conn?.disconnect()
                } catch (_: Exception) {
                }
            }
        }
        return null
    }
}
