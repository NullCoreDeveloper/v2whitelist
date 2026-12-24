package com.kiktor.v2whitelist.core.model.network

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Пресеты управления сетевой активностью приложения.
 */
@Serializable
enum class NetworkActivityPreset {
    /** Стандартный режим: сбалансированная работа по умолчанию. */
    STANDARD,

    /** Сдержанный режим: редкие фоновые опросы без потери удобства. */
    RESTRAINED,

    /** Минимальный режим: критичные проверки сохранены, фоновый шум сведён к минимуму. */
    MINIMUM,

    /** Пользовательский режим: выставляется автоматически при ручном изменении любого параметра. */
    CUSTOM
}

/**
 * Политика маршрутизации для группы служебных запросов.
 */
@Serializable
enum class ServiceRoutePolicy {
    /** Умный выбор (прокси при активном VPN с fallback или прямой запрос). */
    AUTO,

    /** Строго через VPN-туннель; если VPN выключен или недоступен — запрос блокируется. */
    VPN_ONLY,

    /** Всегда напрямую (DIRECT), минуя VPN-туннель. */
    DIRECT_ONLY
}

/**
 * Режим автоматической проверки внешнего IP (Exit IP).
 */
@Serializable
enum class ExitIpPolicy {
    /** Автоматически при старте, подключении VPN и ручном пинге. */
    AUTO,

    /** Только после подключения к VPN (не запрашивается на старте без VPN). */
    ON_VPN_CONNECT,

    /** Только при явном нажатии кнопки пользователем (например, в GeekMode). */
    MANUAL_ONLY,

    /** Полностью отключено. */
    DISABLED
}

/**
 * Политика самопроверки TUN-интерфейса на Windows (v2w-service).
 */
@Serializable
enum class WinTunSelfTestPolicy {
    /** Полная проверка (пользовательский URL + встроенный fallback-список). */
    FULL,

    /** Только пользовательский URL самопроверки. */
    CUSTOM_URL_ONLY,

    /** Отключить самопроверку TUN при старте. */
    DISABLED
}

/**
 * Единая кроссплатформенная политика управления сетевыми запросами и фоновыми опросами.
 */
@Serializable
data class NetworkActivityPolicy(
    val preset: NetworkActivityPreset = NetworkActivityPreset.STANDARD,

    // Подписки и удалённый манифест
    val subAutoUpdateEnabled: Boolean = true,
    val subUpdateIntervalMinutes: Int = 30,
    val subBackgroundWhenAppClosed: Boolean = true,
    val subUpdateOnStartup: Boolean = true,
    val subUpdateOnVpnConnect: Boolean = true,
    val subRoutePolicy: ServiceRoutePolicy = ServiceRoutePolicy.AUTO,
    val allowExternalVpnForVpnOnly: Boolean = false,
    val remoteDefaultsSyncEnabled: Boolean = true,
    val remoteDefaultsSyncIntervalDays: Int = 1,

    // Обновления приложения и Geo-баз
    val appUpdateCheckEnabled: Boolean = true,
    val appUpdateCheckOnStartup: Boolean = true,
    val appUpdateCheckIntervalHours: Int = 6,
    val appUpdateRoutePolicy: ServiceRoutePolicy = ServiceRoutePolicy.AUTO,
    val geoAutoUpdateDays: Int = 7,
    val geoRoutePolicy: ServiceRoutePolicy = ServiceRoutePolicy.AUTO,

    // Heartbeat, Failover, Multi-Tunnel, Observatory
    val heartbeatEnabled: Boolean = true,
    val heartbeatIntervalSec: Int = 30,
    val heartbeatWarmDoubleProbe: Boolean = true,
    val wakeupProbeEnabled: Boolean = true,
    val trafficStallEnabled: Boolean = true,
    val multiTunnelStandbyIntervalSec: Int = 25,
    val multiTunnelAutoReplenish: Boolean = true,
    val xrayObservatoryIntervalSec: Int = 180,

    // Проверка сети, Арбитраж, Exit IP, Win TUN
    val startupNetworkCheckEnabled: Boolean = true,
    val networkArbitrationEnabled: Boolean = true,
    val networkCallbackOnlyWhenFailoverEnabled: Boolean = false,
    val offlineRecoveryIntervalSec: Int = 6,
    val killswitchRecoveryIntervalSec: Int = 15,
    val whitelistDnsFallbackEnabled: Boolean = true,
    val exitIpPolicy: ExitIpPolicy = ExitIpPolicy.AUTO,
    val exitIpRoutePolicy: ServiceRoutePolicy = ServiceRoutePolicy.AUTO,
    val winTunSelfTestPolicy: WinTunSelfTestPolicy = WinTunSelfTestPolicy.FULL,

    // Фоновая верификация и прочее
    val vipBackgroundCacheEnabled: Boolean = true,
    val vipBackgroundCacheMaxCount: Int = 3,
    val vipBackgroundCacheWithSpeedtest: Boolean = true,
    val otherServiceRoutePolicy: ServiceRoutePolicy = ServiceRoutePolicy.AUTO
) {
    /**
     * Сравнивает параметры политики с другой политикой без учёта поля [preset].
     */
    fun matchesValues(other: NetworkActivityPolicy): Boolean {
        return this.copy(preset = NetworkActivityPreset.CUSTOM) == other.copy(preset = NetworkActivityPreset.CUSTOM)
    }

    /**
     * Нормализует числовые пороги в допустимые границы.
     */
    fun normalized(): NetworkActivityPolicy {
        return copy(
            subUpdateIntervalMinutes = subUpdateIntervalMinutes.coerceIn(15, 10080),
            remoteDefaultsSyncIntervalDays = remoteDefaultsSyncIntervalDays.coerceIn(1, 90),
            appUpdateCheckIntervalHours = appUpdateCheckIntervalHours.coerceIn(0, 720),
            geoAutoUpdateDays = geoAutoUpdateDays.coerceIn(0, 90),
            heartbeatIntervalSec = heartbeatIntervalSec.coerceIn(5, 3600),
            multiTunnelStandbyIntervalSec = multiTunnelStandbyIntervalSec.coerceIn(10, 3600),
            xrayObservatoryIntervalSec = xrayObservatoryIntervalSec.coerceIn(30, 3600),
            offlineRecoveryIntervalSec = offlineRecoveryIntervalSec.coerceIn(3, 600),
            killswitchRecoveryIntervalSec = killswitchRecoveryIntervalSec.coerceIn(5, 600),
            vipBackgroundCacheMaxCount = vipBackgroundCacheMaxCount.coerceIn(1, 10)
        )
    }

    fun toJson(): String = jsonCodec.encodeToString(this)

    companion object {
        private val jsonCodec = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

        fun fromJsonOrNull(raw: String?): NetworkActivityPolicy? {
            if (raw.isNullOrBlank()) return null
            return runCatching { jsonCodec.decodeFromString<NetworkActivityPolicy>(raw).normalized() }.getOrNull()
        }

        /**
         * Возвращает эталонную политику для выбранного пресета.
         */
        fun forPreset(preset: NetworkActivityPreset): NetworkActivityPolicy {
            return when (preset) {
                NetworkActivityPreset.STANDARD, NetworkActivityPreset.CUSTOM -> NetworkActivityPolicy(
                    preset = preset,
                    subAutoUpdateEnabled = true,
                    subUpdateIntervalMinutes = 30,
                    subBackgroundWhenAppClosed = true,
                    subUpdateOnStartup = true,
                    subUpdateOnVpnConnect = true,
                    subRoutePolicy = ServiceRoutePolicy.AUTO,
                    remoteDefaultsSyncEnabled = true,
                    remoteDefaultsSyncIntervalDays = 1,
                    appUpdateCheckEnabled = true,
                    appUpdateCheckOnStartup = true,
                    appUpdateCheckIntervalHours = 6,
                    appUpdateRoutePolicy = ServiceRoutePolicy.AUTO,
                    geoAutoUpdateDays = 7,
                    geoRoutePolicy = ServiceRoutePolicy.AUTO,
                    heartbeatEnabled = true,
                    heartbeatIntervalSec = 30,
                    heartbeatWarmDoubleProbe = true,
                    wakeupProbeEnabled = true,
                    trafficStallEnabled = true,
                    multiTunnelStandbyIntervalSec = 25,
                    multiTunnelAutoReplenish = true,
                    xrayObservatoryIntervalSec = 180,
                    startupNetworkCheckEnabled = true,
                    networkArbitrationEnabled = true,
                    networkCallbackOnlyWhenFailoverEnabled = false,
                    offlineRecoveryIntervalSec = 6,
                    killswitchRecoveryIntervalSec = 15,
                    whitelistDnsFallbackEnabled = true,
                    exitIpPolicy = ExitIpPolicy.AUTO,
                    exitIpRoutePolicy = ServiceRoutePolicy.AUTO,
                    winTunSelfTestPolicy = WinTunSelfTestPolicy.FULL,
                    vipBackgroundCacheEnabled = true,
                    vipBackgroundCacheMaxCount = 3,
                    vipBackgroundCacheWithSpeedtest = true,
                    otherServiceRoutePolicy = ServiceRoutePolicy.AUTO
                )

                NetworkActivityPreset.RESTRAINED -> NetworkActivityPolicy(
                    preset = NetworkActivityPreset.RESTRAINED,
                    subAutoUpdateEnabled = true,
                    subUpdateIntervalMinutes = 360,
                    subBackgroundWhenAppClosed = false,
                    subUpdateOnStartup = true,
                    subUpdateOnVpnConnect = true,
                    subRoutePolicy = ServiceRoutePolicy.AUTO,
                    remoteDefaultsSyncEnabled = true,
                    remoteDefaultsSyncIntervalDays = 7,
                    appUpdateCheckEnabled = true,
                    appUpdateCheckOnStartup = true,
                    appUpdateCheckIntervalHours = 24,
                    appUpdateRoutePolicy = ServiceRoutePolicy.AUTO,
                    geoAutoUpdateDays = 30,
                    geoRoutePolicy = ServiceRoutePolicy.AUTO,
                    heartbeatEnabled = true,
                    heartbeatIntervalSec = 120,
                    heartbeatWarmDoubleProbe = false,
                    wakeupProbeEnabled = false,
                    trafficStallEnabled = true,
                    multiTunnelStandbyIntervalSec = 90,
                    multiTunnelAutoReplenish = true,
                    xrayObservatoryIntervalSec = 300,
                    startupNetworkCheckEnabled = true,
                    networkArbitrationEnabled = true,
                    networkCallbackOnlyWhenFailoverEnabled = true,
                    offlineRecoveryIntervalSec = 20,
                    killswitchRecoveryIntervalSec = 45,
                    whitelistDnsFallbackEnabled = true,
                    exitIpPolicy = ExitIpPolicy.ON_VPN_CONNECT,
                    exitIpRoutePolicy = ServiceRoutePolicy.AUTO,
                    winTunSelfTestPolicy = WinTunSelfTestPolicy.FULL,
                    vipBackgroundCacheEnabled = true,
                    vipBackgroundCacheMaxCount = 1,
                    vipBackgroundCacheWithSpeedtest = false,
                    otherServiceRoutePolicy = ServiceRoutePolicy.AUTO
                )

                NetworkActivityPreset.MINIMUM -> NetworkActivityPolicy(
                    preset = NetworkActivityPreset.MINIMUM,
                    subAutoUpdateEnabled = false,
                    subUpdateIntervalMinutes = 720,
                    subBackgroundWhenAppClosed = false,
                    subUpdateOnStartup = false,
                    subUpdateOnVpnConnect = false,
                    subRoutePolicy = ServiceRoutePolicy.VPN_ONLY,
                    remoteDefaultsSyncEnabled = false,
                    remoteDefaultsSyncIntervalDays = 30,
                    appUpdateCheckEnabled = true,
                    appUpdateCheckOnStartup = true,
                    appUpdateCheckIntervalHours = 0,
                    appUpdateRoutePolicy = ServiceRoutePolicy.AUTO,
                    geoAutoUpdateDays = 0,
                    geoRoutePolicy = ServiceRoutePolicy.VPN_ONLY,
                    heartbeatEnabled = true,
                    heartbeatIntervalSec = 300,
                    heartbeatWarmDoubleProbe = false,
                    wakeupProbeEnabled = false,
                    trafficStallEnabled = false,
                    multiTunnelStandbyIntervalSec = 180,
                    multiTunnelAutoReplenish = false,
                    xrayObservatoryIntervalSec = 600,
                    startupNetworkCheckEnabled = true,
                    networkArbitrationEnabled = true,
                    networkCallbackOnlyWhenFailoverEnabled = true,
                    offlineRecoveryIntervalSec = 60,
                    killswitchRecoveryIntervalSec = 120,
                    whitelistDnsFallbackEnabled = true,
                    exitIpPolicy = ExitIpPolicy.ON_VPN_CONNECT,
                    exitIpRoutePolicy = ServiceRoutePolicy.VPN_ONLY,
                    winTunSelfTestPolicy = WinTunSelfTestPolicy.CUSTOM_URL_ONLY,
                    vipBackgroundCacheEnabled = true,
                    vipBackgroundCacheMaxCount = 1,
                    vipBackgroundCacheWithSpeedtest = false,
                    otherServiceRoutePolicy = ServiceRoutePolicy.VPN_ONLY
                )
            }
        }

        /**
         * Определяет, какому пресету соответствует переданная политика, или возвращает [NetworkActivityPreset.CUSTOM].
         */
        fun detectPreset(policy: NetworkActivityPolicy): NetworkActivityPreset {
            val norm = policy.normalized()
            return when {
                norm.matchesValues(forPreset(NetworkActivityPreset.STANDARD)) -> NetworkActivityPreset.STANDARD
                norm.matchesValues(forPreset(NetworkActivityPreset.RESTRAINED)) -> NetworkActivityPreset.RESTRAINED
                norm.matchesValues(forPreset(NetworkActivityPreset.MINIMUM)) -> NetworkActivityPreset.MINIMUM
                else -> NetworkActivityPreset.CUSTOM
            }
        }
    }
}

/**
 * Применяет ручное изменение к политике и автоматически определяет пресет
 * (возвращает [NetworkActivityPreset.STANDARD]/[NetworkActivityPreset.RESTRAINED]/[NetworkActivityPreset.MINIMUM],
 * если значения совпадают с одним из встроенных пресетов, иначе [NetworkActivityPreset.CUSTOM]).
 */
fun NetworkActivityPolicy.withManualEdit(
    transform: (NetworkActivityPolicy) -> NetworkActivityPolicy
): NetworkActivityPolicy {
    val updated = transform(this).normalized()
    return updated.copy(preset = NetworkActivityPolicy.detectPreset(updated))
}
