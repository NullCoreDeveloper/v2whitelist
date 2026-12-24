package com.kiktor.v2whitelist.handler

import android.app.Activity
import android.content.Context
import android.util.Log
import android.view.View
import android.widget.Toast
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.kiktor.v2whitelist.AppConfig
import com.kiktor.v2whitelist.R
import com.kiktor.v2whitelist.dto.SubscriptionCache
import com.kiktor.v2whitelist.dto.SubscriptionItem
import com.kiktor.v2whitelist.util.MessageUtil
import com.kiktor.v2whitelist.util.Utils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import libv2ray.CoreCallbackHandler
import libv2ray.CoreController
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger
import com.kiktor.v2whitelist.core.model.ProfileItem
import com.kiktor.v2whitelist.core.subscription.defaults.SubscriptionDeduplicator
import com.kiktor.v2whitelist.helper.LegacySubBackupRecovery

typealias CustomSubData = com.kiktor.v2whitelist.core.subscription.model.CustomSubData

data class SubscriptionProxySession(
    val socksPort: Int,
    val httpPort: Int,
    val allowDirectViaSystemVpn: Boolean,
    val ephemeralActive: Boolean = false
)

object SubscriptionHelper {

    const val SUBSCRIPTION_ID = "v2whitelist_hardcoded_sub"

    const val SCENARIO_WHITELIST = com.kiktor.v2whitelist.core.subscription.model.CustomSubData.SCENARIO_WHITELIST
    const val SCENARIO_BLACKLIST = com.kiktor.v2whitelist.core.subscription.model.CustomSubData.SCENARIO_BLACKLIST
    const val SCENARIO_YOUTUBE = com.kiktor.v2whitelist.core.subscription.model.CustomSubData.SCENARIO_YOUTUBE

    private const val PREF_REMOTE_DEFAULTS_CACHE = "pref_remote_defaults_cache_json"
    private const val PREF_REMOTE_DEFAULTS_LAST_SYNC = "pref_remote_defaults_last_sync_ms"

    private val updateMutex = Mutex()
    private val isSyncingRemoteDefaults = java.util.concurrent.atomic.AtomicBoolean(false)

    internal fun shouldAllowDirect(onlyViaVpn: Boolean, allowDirectViaSystemVpn: Boolean): Boolean =
        !onlyViaVpn || allowDirectViaSystemVpn

    internal fun canProceedOnlyViaVpn(
        isVpnActive: Boolean,
        socksPort: Int,
        allowDirectViaSystemVpn: Boolean
    ): Boolean = isVpnActive && (socksPort > 0 || allowDirectViaSystemVpn)

    internal fun shouldUseEphemeralProxy(
        isVpnRunning: Boolean,
        isVpnMode: Boolean,
        isUsingHevTun: Boolean,
        isHideTunnelEnabled: Boolean
    ): Boolean = isVpnRunning && isVpnMode && !isUsingHevTun && isHideTunnelEnabled

    /**
     * Подготавливает прокси-сессию для загрузки подписок.
     * Если активен встроенный VPN в режиме hideTunnel (локальные порты отключены),
     * поднимает временный Xray-инстанс на эфемерном SOCKS-порту и гасит его в finally.
     */
    suspend fun <T> withSubscriptionProxy(
        context: Context,
        isStartup: Boolean = false,
        block: suspend (SubscriptionProxySession) -> T
    ): T {
        val isVpnRunning = V2RayServiceManager.isRunning()
        val useEphemeral = shouldUseEphemeralProxy(
            isVpnRunning = isVpnRunning,
            isVpnMode = SettingsManager.isVpnMode(),
            isUsingHevTun = SettingsManager.isUsingHevTun(),
            isHideTunnelEnabled = SettingsManager.isHideTunnelEnabled()
        )

        if (useEphemeral) {
            val serverGuid = MmkvManager.getSelectServer()
            if (!serverGuid.isNullOrEmpty() && MmkvManager.decodeServerConfig(serverGuid) != null) {
                val ephemeralPort = try {
                    ServerSocket(0).use { it.localPort }
                } catch (e: Exception) {
                    Log.w(AppConfig.TAG, "withSubscriptionProxy: failed to allocate ephemeral port: ${e.message}")
                    0
                }
                if (ephemeralPort > 0) {
                    val config = V2rayConfigManager.getV2rayConfig4Speedtest(
                        context,
                        serverGuid,
                        ephemeralPort,
                        ignoreCustomEndpoint = false
                    )
                    if (config.status) {
                        var coreController: CoreController? = null
                        return try {
                            coreController = V2RayNativeManager.newCoreController(object : CoreCallbackHandler {
                                override fun startup(): Long = 0
                                override fun shutdown(): Long = 0
                                override fun onEmitStatus(p0: Long, p1: String?): Long = 0
                            })
                            coreController.startLoop(config.content, 0)

                            var ready = false
                            for (i in 0 until 15) {
                                if (SmartConnectManager.isProxyRunning(ephemeralPort)) {
                                    ready = true
                                    break
                                }
                                delay(100L)
                            }
                            if (ready) {
                                Log.i(AppConfig.TAG, "withSubscriptionProxy: started ephemeral SOCKS proxy on port $ephemeralPort")
                                block(
                                    SubscriptionProxySession(
                                        socksPort = ephemeralPort,
                                        httpPort = 0,
                                        allowDirectViaSystemVpn = false,
                                        ephemeralActive = true
                                    )
                                )
                            } else {
                                Log.w(AppConfig.TAG, "withSubscriptionProxy: ephemeral SOCKS proxy failed to start on port $ephemeralPort")
                                block(SubscriptionProxySession(0, 0, allowDirectViaSystemVpn = false))
                            }
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Log.w(AppConfig.TAG, "withSubscriptionProxy: ephemeral proxy error: ${e.message}")
                            block(SubscriptionProxySession(0, 0, allowDirectViaSystemVpn = false))
                        } finally {
                            withContext(NonCancellable) {
                                try {
                                    coreController?.stopLoop()
                                } catch (_: Exception) {
                                }
                            }
                        }
                    } else {
                        Log.w(AppConfig.TAG, "withSubscriptionProxy: failed to build speedtest config for $serverGuid")
                        return block(SubscriptionProxySession(0, 0, allowDirectViaSystemVpn = false))
                    }
                }
            }
            Log.w(AppConfig.TAG, "withSubscriptionProxy: no valid selected server for ephemeral proxy")
            return block(SubscriptionProxySession(0, 0, allowDirectViaSystemVpn = false))
        }

        val candidateSocksPort = SettingsManager.getSocksPort()
        var socksPort = 0
        val waitLoops = if (isStartup) 8 else 2
        for (i in 0 until waitLoops) {
            if (SmartConnectManager.isProxyRunning(candidateSocksPort)) {
                socksPort = candidateSocksPort
                break
            }
            if (i < waitLoops - 1) delay(500)
        }
        if (socksPort == 0 && V2RayServiceManager.isRunning()) {
            socksPort = candidateSocksPort
        }
        val httpPort = if (socksPort > 0) SettingsManager.getHttpPort() else 0
        val policy = NetworkControlManager.getPolicy()
        val shouldCheckExternalVpn = socksPort == 0 &&
            policy.subRoutePolicy == com.kiktor.v2whitelist.core.model.network.ServiceRoutePolicy.VPN_ONLY &&
            policy.allowExternalVpnForVpnOnly &&
            !V2RayServiceManager.isRunning() &&
            NetworkManager.isSystemVpnTransport(context)
        val allowDirectViaSystemVpn = shouldCheckExternalVpn && ExternalVpnGuard.isExternalVpnCarryingOurTraffic(context)
        return ExternalVpnGuard.withExternalVpnDropGuard(
            context = context,
            active = allowDirectViaSystemVpn,
            module = com.kiktor.v2whitelist.core.model.logger.ServiceNetworkModule.SUBSCRIPTION,
            target = "subscriptions"
        ) {
            block(SubscriptionProxySession(socksPort, httpPort, allowDirectViaSystemVpn))
        }
    }

    /**
     * Pre-populates the zieng2/wl subscription with mirrors on first launch,
     * and sets up all custom subscriptions.
     */
    suspend fun checkAndSetupSubscription(context: Context) = withContext(Dispatchers.IO) {
        // Мигрируем серверы из старой хардкод-подписки (матрешки), чтобы не оставить пользователя без связи
        val subscriptions = MmkvManager.decodeSubscriptions()
        if (subscriptions.any { it.guid == SUBSCRIPTION_ID }) {
            Log.d(AppConfig.TAG, "Migrating old hardcoded subscription servers to the new custom sub")
            val newSubId = "custom_sub_def_zieng2"
            val serverList = MmkvManager.decodeServerList()
            var migratedCount = 0
            for (guid in serverList) {
                val profile = MmkvManager.decodeServerConfig(guid)
                if (profile != null && profile.subscriptionId == SUBSCRIPTION_ID) {
                    profile.subscriptionId = newSubId
                    MmkvManager.encodeServerConfig(guid, profile)
                    migratedCount++
                }
            }
            Log.d(AppConfig.TAG, "Migrated $migratedCount servers. Removing old subscription object.")
            
            MmkvManager.removeSubscription(SUBSCRIPTION_ID)
            MessageUtil.sendMsg2UI(context, AppConfig.MSG_STATE_RELOAD_SERVER_LIST, "")
        }

        val customSubs = loadCustomSubs().toMutableList()
        val removedSubIds = getRemovedSubIds()
        var changed = false

        // Версионированная миграция предустановленных подписок:
        // Полное очищение устаревших def_* подписок и серверов при 100% сохранении пользовательских кастомных подписок
        val CURRENT_DEFAULTS_VERSION = 4
        val currentDefaultsVersion = MmkvManager.decodeSettingsInt("pref_defaults_version_v2", 1)

        if (currentDefaultsVersion < CURRENT_DEFAULTS_VERSION) {
            val newDefaultIds = DefaultSubscriptions.PREPOPULATED_SUBS.map { it.id }.toSet()
            val obsoleteDefIds = customSubs.filter { it.id.startsWith("def_") && !newDefaultIds.contains(it.id) }.map { it.id }.toSet()
            val allDeprecated = obsoleteDefIds + setOf(
                "def_cid_white", "def_bywarm_rser", "def_vsevj_obwl",
                "def_zieng2", "def_kizyak_white", "def_kizyak_white_v6", "def_kizyak_black",
                "def_kizyak_v7", "def_kizyak_v6", "def_kizyak_v6_bl", "def_kizyak_v8",
                "def_hiztin_gribi", "def_cyberportal_cp002", "def_cyberportal_cp035",
                "def_cyberportal_cp006", "def_cyberportal_cp008", "def_airlink_whitelist",
                "def_etoneya_gemini", "def_etoneya_ytm", "def_mifa_bobrik", "def_igareck_white"
            )

            val removedDeprecatedFromList = customSubs.removeAll { allDeprecated.contains(it.id) }
            if (removedDeprecatedFromList) {
                changed = true
                Log.i(AppConfig.TAG, "Purged deprecated subscriptions from customSubs: $allDeprecated")
            }
            for (depId in allDeprecated) {
                val subGuid = "custom_sub_$depId"
                MmkvManager.removeSubscription(subGuid)
                MmkvManager.removeServerViaSubid(subGuid)
                MmkvManager.removeServerViaSubid(depId)
            }
            MmkvManager.encodeSettings("pref_defaults_version_v2", CURRENT_DEFAULTS_VERSION)
        }

        val cachedManifest = MmkvManager.decodeSettingsString(PREF_REMOTE_DEFAULTS_CACHE)
            ?.let { com.kiktor.v2whitelist.core.subscription.defaults.RemoteDefaultSubscriptionsSync.parseAndValidateManifest(it) }
        val defaultsToMerge = cachedManifest ?: DefaultSubscriptions.PREPOPULATED_SUBS
        val mergeResult = com.kiktor.v2whitelist.core.subscription.defaults.RemoteDefaultSubscriptionsSync.mergeSubscriptions(
            currentSubs = customSubs,
            defaults = defaultsToMerge,
            removedSubIds = removedSubIds,
            isRemoteAuthoritative = (cachedManifest != null)
        )
        if (mergeResult.changed) {
            customSubs.clear()
            customSubs.addAll(mergeResult.subscriptions)
            changed = true
        }
        for (deletedId in mergeResult.deletedDefaultIds) {
            val subGuid = "custom_sub_$deletedId"
            MmkvManager.removeSubscription(subGuid)
            MmkvManager.removeServerViaSubid(subGuid)
            MmkvManager.removeServerViaSubid(deletedId)
        }
        if (changed) {
            MmkvManager.encodeSettings(AppConfig.PREF_CUSTOM_SUB_URLS, com.kiktor.v2whitelist.util.JsonUtil.toJson(customSubs))
            MessageUtil.sendMsg2UI(context, AppConfig.MSG_STATE_RELOAD_SERVER_LIST, "")
        }
        MmkvManager.encodeSettings("pref_defaults_added_v1", true)

        // Санитизация: для всех отключенных подписок сбрасываем lastUpdated и удаляем остаточные серверы,
        // а также удаляем осиротевшие custom_sub_* записи, которых нет в списке кастомных подписок
        val validCustomGuids = customSubs.map { "custom_sub_${it.id}" }.toSet()
        for (subCache in MmkvManager.decodeSubscriptions()) {
            if (subCache.guid.startsWith("custom_sub_") && subCache.guid !in validCustomGuids) {
                MmkvManager.removeServerViaSubid(subCache.guid)
                MmkvManager.removeSubscription(subCache.guid)
            }
        }
        val allSubsInStorage = MmkvManager.decodeSubscriptions()
        for (sub in customSubs.filter { !it.enabled }) {
            sub.lastUpdated = 0L
            sub.lastUpdateFailed = false
            val guid = "custom_sub_${sub.id}"
            MmkvManager.removeServerViaSubid(guid)
            MmkvManager.removeServerViaSubid(sub.id)
            val realSub = MmkvManager.decodeSubscription(guid)
            if (realSub != null && (realSub.lastUpdated > 0L || realSub.enabled)) {
                realSub.lastUpdated = 0L
                realSub.enabled = false
                realSub.lastUpdateFailed = false
                MmkvManager.encodeSubscription(guid, realSub)
            }
        }
        for (subCache in allSubsInStorage.filter { !it.subscription.enabled }) {
            if (subCache.subscription.lastUpdated > 0L) {
                subCache.subscription.lastUpdated = 0L
                subCache.subscription.lastUpdateFailed = false
                MmkvManager.encodeSubscription(subCache.guid, subCache.subscription)
            }
            MmkvManager.removeServerViaSubid(subCache.guid)
        }

        // Обработка кастомных подписок (zieng2/wl теперь обычная кастомная подписка)
        setupCustomSubscriptions(context, allowNetworkFetch = true)
    }

    fun getRemoteDefaultsLastSyncMs(): Long {
        return MmkvManager.decodeSettingsString(PREF_REMOTE_DEFAULTS_LAST_SYNC)?.toLongOrNull() ?: 0L
    }

    fun getRemoteDefaultsManifestUpdatedAt(): String {
        return com.kiktor.v2whitelist.core.subscription.defaults.RemoteDefaultSubscriptionsSync
            .extractManifestUpdatedAt(MmkvManager.decodeSettingsString(PREF_REMOTE_DEFAULTS_CACHE))
    }

    /**
     * Раз в 24 часа фоново скачивает `subscriptions.json` с GitHub (или зеркал)
     * и применяет изменения для дефолтных подписок, не затронутых пользователем вручную.
     */
    suspend fun syncRemoteDefaultsIfDue(
        context: Context,
        force: Boolean = false
    ): Boolean {
        val outcome = syncRemoteDefaultsWithOutcome(context, force)
        return outcome.syncedAtMs > 0L && (
            outcome.status == com.kiktor.v2whitelist.core.subscription.defaults.RemoteDefaultsSyncStatus.UPDATED ||
                outcome.status == com.kiktor.v2whitelist.core.subscription.defaults.RemoteDefaultsSyncStatus.UP_TO_DATE
            )
    }

    /**
     * Скачивает `subscriptions.json` с GitHub (или зеркал), применяет изменения
     * и возвращает подробный результат для UI.
     */
    suspend fun syncRemoteDefaultsWithOutcome(
        context: Context,
        force: Boolean = false
    ): com.kiktor.v2whitelist.core.subscription.defaults.RemoteDefaultsSyncOutcome = withContext(Dispatchers.IO) {
        val policy = NetworkControlManager.getPolicy()
        if (!force && !policy.remoteDefaultsSyncEnabled) {
            return@withContext com.kiktor.v2whitelist.core.subscription.defaults.RemoteDefaultsSyncOutcome(
                status = com.kiktor.v2whitelist.core.subscription.defaults.RemoteDefaultsSyncStatus.UP_TO_DATE,
                manifestUpdatedAt = getRemoteDefaultsManifestUpdatedAt(),
                syncedAtMs = 0L
            )
        }
        val nowMs = System.currentTimeMillis()
        val lastSyncMs = getRemoteDefaultsLastSyncMs()
        val intervalMs = policy.remoteDefaultsSyncIntervalDays.coerceAtLeast(1) * 24L * 60L * 60L * 1000L
        if (!force && lastSyncMs > 0L && (nowMs - lastSyncMs) < intervalMs) {
            return@withContext com.kiktor.v2whitelist.core.subscription.defaults.RemoteDefaultsSyncOutcome(
                status = com.kiktor.v2whitelist.core.subscription.defaults.RemoteDefaultsSyncStatus.UP_TO_DATE,
                manifestUpdatedAt = getRemoteDefaultsManifestUpdatedAt(),
                syncedAtMs = 0L
            )
        }
        if (!isSyncingRemoteDefaults.compareAndSet(false, true)) {
            return@withContext com.kiktor.v2whitelist.core.subscription.defaults.RemoteDefaultsSyncOutcome(
                status = com.kiktor.v2whitelist.core.subscription.defaults.RemoteDefaultsSyncStatus.UP_TO_DATE,
                manifestUpdatedAt = getRemoteDefaultsManifestUpdatedAt(),
                syncedAtMs = 0L
            )
        }
        try {
            val appCtx = context.applicationContext
            val routePolicy = policy.subRoutePolicy
            var blockedByPolicy = false
            val fetched = if (routePolicy == com.kiktor.v2whitelist.core.model.network.ServiceRoutePolicy.DIRECT_ONLY) {
                var found: com.kiktor.v2whitelist.core.subscription.defaults.FetchedSubscriptionsManifest? = null
                for (mirror in com.kiktor.v2whitelist.core.subscription.defaults.RemoteDefaultSubscriptionsSync.MANIFEST_MIRROR_URLS) {
                    val raw = runCatching {
                        com.kiktor.v2whitelist.util.HttpUtil.getUrlContentWithUserAgent(mirror, null, 8000, 0)
                    }.getOrNull().orEmpty()
                    val parsed = com.kiktor.v2whitelist.core.subscription.defaults.RemoteDefaultSubscriptionsSync
                        .parseAndValidateManifestWithMeta(raw)
                    NetworkControlManager.recordAttempt(
                        com.kiktor.v2whitelist.core.model.logger.ServiceNetworkModule.REMOTE_DEFAULTS,
                        mirror,
                        0,
                        parsed != null
                    )
                    if (parsed != null) {
                        found = com.kiktor.v2whitelist.core.subscription.defaults.FetchedSubscriptionsManifest(
                            rawJson = raw,
                            manifest = parsed,
                            mirrorUrl = mirror
                        )
                        break
                    }
                }
                found
            } else {
                withSubscriptionProxy(appCtx, isStartup = true) { proxy ->
                    val isVpnActive = NetworkManager.isVpnActive(appCtx)
                    if (routePolicy == com.kiktor.v2whitelist.core.model.network.ServiceRoutePolicy.VPN_ONLY &&
                        !canProceedOnlyViaVpn(isVpnActive, proxy.socksPort, proxy.allowDirectViaSystemVpn)
                    ) {
                        blockedByPolicy = true
                        NetworkControlManager.recordBlocked(
                            com.kiktor.v2whitelist.core.model.logger.ServiceNetworkModule.REMOTE_DEFAULTS,
                            com.kiktor.v2whitelist.core.subscription.defaults.RemoteDefaultSubscriptionsSync.MANIFEST_MIRROR_URLS.first(),
                            "VPN_ONLY without active VPN"
                        )
                        return@withSubscriptionProxy null
                    }
                    var found: com.kiktor.v2whitelist.core.subscription.defaults.FetchedSubscriptionsManifest? = null
                    for (mirror in com.kiktor.v2whitelist.core.subscription.defaults.RemoteDefaultSubscriptionsSync.MANIFEST_MIRROR_URLS) {
                        val usePort = if (proxy.socksPort > 0) proxy.socksPort else proxy.httpPort
                        val raw = runCatching {
                            if (proxy.socksPort > 0) {
                                com.kiktor.v2whitelist.util.HttpUtil.getUrlContentViaSocks(mirror, null, 8000, proxy.socksPort)
                            } else {
                                com.kiktor.v2whitelist.util.HttpUtil.getUrlContentWithUserAgent(mirror, null, 8000, proxy.httpPort)
                            }
                        }.getOrNull().orEmpty()
                        val parsed = com.kiktor.v2whitelist.core.subscription.defaults.RemoteDefaultSubscriptionsSync
                            .parseAndValidateManifestWithMeta(raw)
                        NetworkControlManager.recordAttempt(
                            com.kiktor.v2whitelist.core.model.logger.ServiceNetworkModule.REMOTE_DEFAULTS,
                            mirror,
                            if (proxy.allowDirectViaSystemVpn && usePort == 0) 1 else usePort,
                            parsed != null
                        )
                        if (parsed != null) {
                            found = com.kiktor.v2whitelist.core.subscription.defaults.FetchedSubscriptionsManifest(
                                rawJson = raw,
                                manifest = parsed,
                                mirrorUrl = mirror
                            )
                            break
                        }
                    }
                    found
                }
            }
            if (fetched == null) {
                return@withContext com.kiktor.v2whitelist.core.subscription.defaults.RemoteDefaultsSyncOutcome(
                    status = if (blockedByPolicy) {
                        com.kiktor.v2whitelist.core.subscription.defaults.RemoteDefaultsSyncStatus.BLOCKED_BY_POLICY
                    } else {
                        com.kiktor.v2whitelist.core.subscription.defaults.RemoteDefaultsSyncStatus.ERROR
                    }
                )
            }

            val rawManifest = fetched.rawJson
            val remoteDefaults = fetched.manifest.subscriptions
            MmkvManager.encodeSettings(PREF_REMOTE_DEFAULTS_CACHE, rawManifest)
            MmkvManager.encodeSettings(PREF_REMOTE_DEFAULTS_LAST_SYNC, nowMs.toString())

            val customSubs = loadCustomSubs()
            val removedSubIds = getRemovedSubIds()
            val mergeResult = com.kiktor.v2whitelist.core.subscription.defaults.RemoteDefaultSubscriptionsSync.mergeSubscriptions(
                currentSubs = customSubs,
                defaults = remoteDefaults,
                removedSubIds = removedSubIds,
                isRemoteAuthoritative = true
            )

            if (mergeResult.changed) {
                MmkvManager.encodeSettings(
                    AppConfig.PREF_CUSTOM_SUB_URLS,
                    com.kiktor.v2whitelist.util.JsonUtil.toJson(mergeResult.subscriptions)
                )
                for (deletedId in mergeResult.deletedDefaultIds) {
                    val subGuid = "custom_sub_$deletedId"
                    MmkvManager.removeSubscription(subGuid)
                    MmkvManager.removeServerViaSubid(subGuid)
                    MmkvManager.removeServerViaSubid(deletedId)
                }
                setupCustomSubscriptions(appCtx)
                MessageUtil.sendMsg2UI(appCtx, AppConfig.MSG_STATE_RELOAD_SERVER_LIST, "")
                GeekModeLogger.log(
                    "Subscriptions",
                    "Синхронизация subscriptions.json: всего=${mergeResult.subscriptions.size}, удалено=${mergeResult.deletedDefaultIds.size}"
                )
            }
            com.kiktor.v2whitelist.core.subscription.defaults.RemoteDefaultsSyncOutcome(
                status = if (mergeResult.changed) {
                    com.kiktor.v2whitelist.core.subscription.defaults.RemoteDefaultsSyncStatus.UPDATED
                } else {
                    com.kiktor.v2whitelist.core.subscription.defaults.RemoteDefaultsSyncStatus.UP_TO_DATE
                },
                addedCount = mergeResult.addedCount,
                updatedCount = mergeResult.updatedCount,
                removedCount = mergeResult.deletedDefaultIds.size,
                manifestUpdatedAt = fetched.manifest.updatedAt,
                syncedAtMs = nowMs,
                mirrorUsed = fetched.mirrorUrl
            )
        } catch (e: Exception) {
            GeekModeLogger.log("Subscriptions", "Не удалось синхронизировать subscriptions.json: ${e.message}")
            com.kiktor.v2whitelist.core.subscription.defaults.RemoteDefaultsSyncOutcome(
                status = com.kiktor.v2whitelist.core.subscription.defaults.RemoteDefaultsSyncStatus.ERROR,
                errorMessage = e.message.orEmpty()
            )
        } finally {
            isSyncingRemoteDefaults.set(false)
        }
    }

    /**
     * Настраивает кастомные подписки из MMKV.
     */
    private suspend fun setupCustomSubscriptions(context: Context, allowNetworkFetch: Boolean = false) {
        val policy = NetworkControlManager.getPolicy()
        val customSubs = loadCustomSubs()
        for (sub in customSubs.filter { it.enabled }) {
            val subId = "custom_sub_${sub.id}"
            val subscriptions = MmkvManager.decodeSubscriptions()
            val existing = subscriptions.find { it.guid == subId }

            if (existing == null) {
                val subItem = SubscriptionItem().apply {
                    remarks = sub.name
                    url = sub.url
                    filter = sub.filter
                    enabled = true
                    sharePercent = sub.sharePercent
                    sendHwid = sub.sendHwid
                }
                MmkvManager.encodeSubscription(subId, subItem)
                if (allowNetworkFetch && policy.subUpdateOnStartup) {
                    AngConfigManager.updateConfigViaSub(SubscriptionCache(subId, subItem))
                }
            } else {
                val subItem = existing.subscription
                if (subItem.url != sub.url || subItem.filter != sub.filter || subItem.remarks != sub.name || subItem.sharePercent != sub.sharePercent || subItem.sendHwid != sub.sendHwid) {
                    subItem.url = sub.url
                    subItem.remarks = sub.name
                    subItem.filter = sub.filter
                    subItem.sharePercent = sub.sharePercent
                    subItem.sendHwid = sub.sendHwid
                    MmkvManager.encodeSubscription(subId, subItem)
                    if (allowNetworkFetch && policy.subUpdateOnStartup) {
                        // URL или фильтр изменились — перезагружаем серверы немедленно
                        AngConfigManager.updateConfigViaSub(SubscriptionCache(subId, subItem))
                    }
                }
            }
        }
    }

    /**
     * Загружает кастомные подписки из MMKV.
     */
    fun loadCustomSubs(): List<CustomSubData> {
        val json = MmkvManager.decodeSettingsString(AppConfig.PREF_CUSTOM_SUB_URLS)
        if (json.isNullOrEmpty()) return emptyList()
        return try {
            val parsed = LegacySubBackupRecovery.parseCustomSubArray(json)
            val subs = parsed.items
            var needsPersist = parsed.modifiedOrSanitized

            // Подтягиваем дефолтные сценарии для подписок, где сценарии еще не были назначены, и сбрасываем время у отключенных
            subs.forEach { sub ->
                if (!sub.enabled && (sub.lastUpdated != 0L || sub.lastUpdateFailed)) {
                    sub.lastUpdated = 0L
                    sub.lastUpdateFailed = false
                    needsPersist = true
                }
                if (sub.targetScenarios.isEmpty()) {
                    val defaultMatch = DefaultSubscriptions.PREPOPULATED_SUBS.find { it.id == sub.id }
                    if (defaultMatch != null && defaultMatch.targetScenarios.isNotEmpty()) {
                        sub.targetScenarios = defaultMatch.targetScenarios
                        needsPersist = true
                    }
                }
                val normalized = CustomSubData.normalizeScenarios(sub.targetScenarios)
                if (normalized != sub.targetScenarios) {
                    sub.targetScenarios = normalized
                    needsPersist = true
                }
            }

            if (needsPersist) {
                if (subs.isNotEmpty()) {
                    MmkvManager.encodeSettings(
                        AppConfig.PREF_CUSTOM_SUB_URLS,
                        com.kiktor.v2whitelist.util.JsonUtil.toJson(subs)
                    )
                } else {
                    MmkvManager.removeSettings(AppConfig.PREF_CUSTOM_SUB_URLS)
                }
            }
            subs
        } catch (e: Exception) {
            emptyList()
        }
    }

    /**
     * Возвращает карту привязки подписок к целевым сценариям.
     * Ключи включают как "custom_sub_${id}", так и "${id}".
     */
    fun getSubScenariosMap(): Map<String, Set<String>> {
        val map = mutableMapOf<String, Set<String>>()

        // 1. Дефолтные сценарии из DefaultSubscriptions.PREPOPULATED_SUBS
        for (sub in DefaultSubscriptions.PREPOPULATED_SUBS) {
            val scenarios = sub.targetScenarios.toSet()
            if (scenarios.isNotEmpty()) {
                map["custom_sub_${sub.id}"] = scenarios
                map[sub.id] = scenarios
            }
        }

        // 2. Настройки кастомных подписок из MMKV (пользовательские настройки)
        val customSubs = loadCustomSubs()
        for (sub in customSubs) {
            val scenarios = if (sub.targetScenarios.isNotEmpty()) {
                sub.targetScenarios.toSet()
            } else {
                val defaultMatch = DefaultSubscriptions.PREPOPULATED_SUBS.find { it.id == sub.id }
                defaultMatch?.targetScenarios?.toSet() ?: emptySet()
            }
            if (scenarios.isNotEmpty()) {
                map["custom_sub_${sub.id}"] = scenarios
                map[sub.id] = scenarios
            }
        }

        return map
    }

    /**
     * Возвращает набор ID подписок, которые пользователь намеренно удалил.
     */
    fun getRemovedSubIds(): Set<String> {
        val json = MmkvManager.decodeSettingsString(AppConfig.PREF_REMOVED_CUSTOM_SUB_IDS)
        if (json.isNullOrEmpty()) return emptySet()
        return try {
            com.kiktor.v2whitelist.util.JsonUtil.fromJson(json, Array<String>::class.java)?.toSet() ?: emptySet()
        } catch (e: Exception) {
            emptySet()
        }
    }

    /**
     * Помечает ID подписки как удалённый пользователем, чтобы она никогда не воскрешалась при авто-обновлениях.
     */
    fun markSubRemoved(subId: String) {
        val current = getRemovedSubIds().toMutableSet()
        current.add(subId)
        MmkvManager.encodeSettings(AppConfig.PREF_REMOVED_CUSTOM_SUB_IDS, com.kiktor.v2whitelist.util.JsonUtil.toJson(current.toList()))
    }

    typealias AppScenario = com.kiktor.v2whitelist.core.model.AppScenario

    /**
     * Нормализует устаревшие сценарии (YOUTUBE -> VPN_BLACKLIST, KEEP_CURRENT -> AUTO).
     */
    fun normalizeScenario(scenario: AppScenario): AppScenario {
        return when (scenario) {
            AppScenario.YOUTUBE -> AppScenario.VPN_BLACKLIST
            AppScenario.KEEP_CURRENT -> AppScenario.AUTO
            else -> scenario
        }
    }

    /**
     * Возвращает текущий активный сценарий с учётом нормализации устаревших значений.
     */
    fun getCurrentScenario(): AppScenario {
        val raw = MmkvManager.decodeSettingsString(
            AppConfig.PREF_CURRENT_APP_SCENARIO,
            AppScenario.AUTO.name
        ) ?: AppScenario.AUTO.name
        val parsed = try {
            AppScenario.valueOf(raw)
        } catch (_: Exception) {
            AppScenario.AUTO
        }
        return normalizeScenario(parsed)
    }

    /**
     * Сохраняет выбранный режим работы (Авто / БС / ЧС) без изменения статуса подписок.
     */
    fun setScenario(scenario: AppScenario) {
        val normalized = normalizeScenario(scenario)
        MmkvManager.encodeSettings(AppConfig.PREF_CURRENT_APP_SCENARIO, normalized.name)
        MmkvManager.encodeSettings(AppConfig.PREF_ONBOARDING_PURPOSE_SHOWN, true)
    }

    /**
     * Одноразовая миграция для пользователей со старым визардом и сценарием YouTube:
     * - YOUTUBE -> VPN_BLACKLIST (ЧС) + скорость 10 Мбит/с (Баланс)
     * - KEEP_CURRENT -> AUTO
     * - Все предустановленные подписки (кроме удалённых пользователем) включаются по умолчанию.
     */
    fun migrateLegacyModeIfNeeded() {
        val rawScenario = MmkvManager.decodeSettingsString(
            AppConfig.PREF_CURRENT_APP_SCENARIO,
            null
        )
        if (rawScenario == AppScenario.YOUTUBE.name) {
            MmkvManager.encodeSettings(AppConfig.PREF_CURRENT_APP_SCENARIO, AppScenario.VPN_BLACKLIST.name)
            MmkvManager.encodeSettings(AppConfig.PREF_PROFILE_MIN_SPEED_MBPS, "10.0")
            MmkvManager.encodeSettings(AppConfig.PREF_PROFILE_SPEED_CHECK_ENABLED, true)
        } else if (rawScenario == AppScenario.KEEP_CURRENT.name) {
            MmkvManager.encodeSettings(AppConfig.PREF_CURRENT_APP_SCENARIO, AppScenario.AUTO.name)
        }

        val migrationKey = "pref_mode_redesign_v1_migrated"
        val ytSubsMigrationKey = "pref_subs_youtube_migrated_v1"
        val needRedesignMigration = !MmkvManager.decodeSettingsBool(migrationKey, false)
        val needYtSubsMigration = !MmkvManager.decodeSettingsBool(ytSubsMigrationKey, false)
        if (!needRedesignMigration && !needYtSubsMigration) {
            return
        }

        MmkvManager.encodeSettings(AppConfig.PREF_ONBOARDING_PURPOSE_SHOWN, true)

        val removedIds = getRemovedSubIds()
        val customSubs = loadCustomSubs().toMutableList()
        var customSubsChanged = false

        if (needRedesignMigration) {
            for (defaultSub in DefaultSubscriptions.PREPOPULATED_SUBS) {
                if (removedIds.contains(defaultSub.id)) continue
                val existing = SubscriptionDeduplicator.findDuplicate(
                    candidateId = defaultSub.id,
                    candidateUrl = defaultSub.url,
                    existing = customSubs,
                    defaults = DefaultSubscriptions.PREPOPULATED_SUBS
                )
                if (existing == null) {
                    customSubs.add(defaultSub.copy(enabled = true))
                    customSubsChanged = true
                } else if (!existing.enabled) {
                    existing.enabled = true
                    customSubsChanged = true
                }

                val guid = "custom_sub_${existing?.id ?: defaultSub.id}"
                val storedSub = MmkvManager.decodeSubscription(guid)
                if (storedSub != null && !storedSub.enabled) {
                    storedSub.enabled = true
                    MmkvManager.encodeSubscription(guid, storedSub)
                }
            }
        }

        if (customSubsChanged) {
            MmkvManager.encodeSettings(
                AppConfig.PREF_CUSTOM_SUB_URLS,
                com.kiktor.v2whitelist.util.JsonUtil.toJson(customSubs)
            )
        }

        if (needRedesignMigration) {
            MmkvManager.encodeSettings(migrationKey, true)
        }
        if (needYtSubsMigration) {
            MmkvManager.encodeSettings(ytSubsMigrationKey, true)
        }
    }

    /**
     * Применяет выбранный сценарий подписок.
     * Не отключает подписки — режим влияет только на выбор узлов в SmartConnect.
     */
    suspend fun applyScenario(context: Context, scenario: AppScenario) = withContext(Dispatchers.IO) {
        setScenario(scenario)
    }

    /**
     * Force updates all active subscriptions.
     * Сбрасывает кэш последнего сервера — после обновления старый GUID может не существовать.
     * @param sequential если true — последовательная подкачка (фоновый воркер),
     *                    false — параллельная гонка зеркал (UI).
     */
    suspend fun updateSubscription(
        context: Context,
        isStartup: Boolean = false,
        sequential: Boolean = false,
        silent: Boolean = false
    ) = withContext(Dispatchers.IO) {
        if (silent) {
            if (!updateMutex.tryLock()) {
                Log.i(AppConfig.TAG, "updateSubscription: skipped (another update already in progress)")
                return@withContext
            }
        } else {
            updateMutex.lock()
        }
        try {
            // ══════════════════════════════════════════════════════════════════════
            // СНИМОК КЭШЕЙ ПЕРЕД ОБНОВЛЕНИЕМ
            // parseBatchConfig() удаляет ВСЕ старые серверы и создаёт НОВЫЕ GUID-ы.
            // Поэтому нужно запомнить identity серверов (server+port+remarks),
            // чтобы потом найти их новые GUID-ы и ремаппить кэши.
            // ══════════════════════════════════════════════════════════════════════
            data class ServerIdentity(val server: String?, val port: String?, val remarks: String)

            val lastServerGuid = MmkvManager.getValidLastServer()
            val lastServerIdentity = lastServerGuid?.let { guid ->
                MmkvManager.decodeServerConfig(guid)?.let { p ->
                    ServerIdentity(p.server, p.serverPort, p.remarks)
                }
            }

            val vipGuids = MmkvManager.getVipCache()
            val vipRecords = vipGuids.mapNotNull { guid ->
                MmkvManager.decodeServerConfig(guid)?.let { p ->
                    val netKey = "${p.configType.name}:${p.server.orEmpty().trim().lowercase()}:${p.serverPort.orEmpty().trim()}:${p.password.orEmpty().trim()}"
                    Triple(guid, "${p.server}|${p.serverPort}|${p.remarks}", netKey)
                }
            }

            val selectedServerRecord = MmkvManager.getSelectServer()?.let { guid ->
                MmkvManager.decodeServerConfig(guid)?.let { p ->
                    val netKey = "${p.configType.name}:${p.server.orEmpty().trim().lowercase()}:${p.serverPort.orEmpty().trim()}:${p.password.orEmpty().trim()}"
                    Triple(guid, "${p.server}|${p.serverPort}|${p.remarks}", netKey)
                }
            }

            if (vipRecords.isNotEmpty()) {
                Log.i(AppConfig.TAG, "updateSubscription: снимок кэша топ-серверов: ${vipRecords.size} серверов")
            }

            val policy = NetworkControlManager.getPolicy()
            val routePolicy = policy.subRoutePolicy
            val onlyViaVpn = routePolicy == com.kiktor.v2whitelist.core.model.network.ServiceRoutePolicy.VPN_ONLY
            val directOnly = routePolicy == com.kiktor.v2whitelist.core.model.network.ServiceRoutePolicy.DIRECT_ONLY

            // Если обнаружен висящий tun-интерфейс от нашего демона, но сервис не работает и системного VPN нет — это зомби!
            if (NetworkManager.hasTunInterface() &&
                !V2RayServiceManager.isRunning() &&
                !NetworkManager.isSystemVpnTransport(context) &&
                !V2RayServiceManager.isKillswitchHoldActive() &&
                V2RayServiceManager.isDaemonProcessAlive(context)
            ) {
                Log.w(AppConfig.TAG, "updateSubscription: Detected lingering zombie TUN interface before update, cleaning up...")
                V2RayServiceManager.forceCleanupZombieVpn(context)
            }

            val updated = try {
                withSubscriptionProxy(context, isStartup) { rawProxy ->
                val proxy = if (directOnly) {
                    SubscriptionProxySession(0, 0, allowDirectViaSystemVpn = false)
                } else {
                    rawProxy
                }
                val isVpnActive = NetworkManager.isVpnActive(context)
                Log.i(
                    AppConfig.TAG,
                    "updateSubscription: isVpnActive=$isVpnActive, socksPort=${proxy.socksPort}, httpPort=${proxy.httpPort}, ephemeral=${proxy.ephemeralActive}, allowDirectViaSystemVpn=${proxy.allowDirectViaSystemVpn}, sequential=$sequential, routePolicy=$routePolicy"
                )

                if (onlyViaVpn && !canProceedOnlyViaVpn(isVpnActive, proxy.socksPort, proxy.allowDirectViaSystemVpn)) {
                    NetworkControlManager.recordBlocked(
                        com.kiktor.v2whitelist.core.model.logger.ServiceNetworkModule.SUBSCRIPTION,
                        "all-subscriptions",
                        "VPN_ONLY without active VPN"
                    )
                    Log.w(
                        AppConfig.TAG,
                        "updateSubscription aborted: VPN_ONLY is enabled but no active VPN route available (isVpnActive=$isVpnActive, socksPort=${proxy.socksPort}, allowDirectViaSystemVpn=${proxy.allowDirectViaSystemVpn}, ephemeral=${proxy.ephemeralActive})"
                    )
                    if (!sequential) {
                        withContext(Dispatchers.Main) {
                            Toast.makeText(context, "Обновление прервано: требуется активное VPN-соединение", Toast.LENGTH_LONG).show()
                        }
                    }
                    return@withSubscriptionProxy false
                }

                val updateViaYandexOnBs = !onlyViaVpn && MmkvManager.decodeSettingsBool(AppConfig.PREF_UPDATE_VIA_YANDEX_ON_BS, false)
                val isBs = NetworkManager.checkInternetStatus() == 1

                // Яндекс-обход работает ТОЛЬКО если:
                // 1. Включен в настройках (updateViaYandexOnBs == true)
                // 2. Пользователь под БС (isBs == true)
                // 3. VPN ВЫКЛЮЧЕН (нет ни tun интерфейса, ни запущенного ядра/VPN транспорта: !isVpnActive)
                // Если же VPN включен (или есть tun) — обновление всегда идет стандартно через VPN!
                if (updateViaYandexOnBs && isBs && !isVpnActive) {
                    Log.i(AppConfig.TAG, "updateSubscription: Whitelist (БС) mode active and VPN is off, updating via Yandex Translate proxy (sequential=$sequential)")
                    val count = YandexTranslateUpdater.updateAllViaYandex(context, isDebug = false, sequential = sequential)
                    Log.i(AppConfig.TAG, "updateSubscription: Yandex Translate update finished, total configs: $count")
                    return@withSubscriptionProxy false
                }

                // Ensure base subscriptions are initialized if this is the first launch
                checkAndSetupSubscription(context)

                // Обновляем кастомные подписки
                val customSubs = loadCustomSubs()
                val enabledCustomSubs = customSubs.filter { it.enabled }
                val allSubscriptions = MmkvManager.decodeSubscriptions()
                val regularSubs = allSubscriptions.filter {
                    !it.guid.startsWith("custom_sub_") &&
                        !com.kiktor.v2whitelist.core.model.PersonalServersConfig.isPersonalServer(it.guid) &&
                        it.subscription.enabled
                }
                val totalSubs = enabledCustomSubs.size + regularSubs.size
                val concurrency = if (sequential) 1 else MmkvManager.getSubConcurrency().coerceIn(1, 20)
                val semaphore = Semaphore(concurrency)
                val startedCount = AtomicInteger(0)
                val finishedCount = AtomicInteger(0)

                data class SubTask(val name: String, val updateAction: suspend () -> Int)
                val taskList = mutableListOf<SubTask>()

                for (sub in enabledCustomSubs) {
                    val subId = "custom_sub_${sub.id}"
                    val existing = allSubscriptions.find { it.guid == subId }
                    taskList.add(SubTask(sub.name) {
                        val cache = if (existing != null) {
                            existing.subscription.enabled = true
                            existing.subscription.filter = sub.filter
                            existing.subscription.sharePercent = sub.sharePercent
                            existing.subscription.sendHwid = sub.sendHwid
                            MmkvManager.encodeSubscription(subId, existing.subscription)
                            Log.d(AppConfig.TAG, "Updating custom subscription: ${sub.name}")
                            existing
                        } else {
                            val subItem = SubscriptionItem().apply {
                                remarks = sub.name
                                url = sub.url
                                filter = sub.filter
                                sharePercent = sub.sharePercent
                                sendHwid = sub.sendHwid
                                enabled = true
                            }
                            MmkvManager.encodeSubscription(subId, subItem)
                            SubscriptionCache(subId, subItem)
                        }
                        AngConfigManager.updateConfigViaSub(
                            cache,
                            socksPort = proxy.socksPort,
                            sequential = sequential,
                            deduplicate = false,
                            httpPort = proxy.httpPort,
                            allowDirectViaSystemVpn = proxy.allowDirectViaSystemVpn
                        )
                    })
                }

                // Обновляем обычные подписки (добавленные пользователем вручную)
                for (sub in regularSubs) {
                    taskList.add(SubTask(sub.subscription.remarks) {
                        Log.d(AppConfig.TAG, "Updating regular subscription: ${sub.subscription.remarks}")
                        AngConfigManager.updateConfigViaSub(
                            sub,
                            socksPort = proxy.socksPort,
                            sequential = sequential,
                            deduplicate = false,
                            httpPort = proxy.httpPort,
                            allowDirectViaSystemVpn = proxy.allowDirectViaSystemVpn
                        )
                    })
                }

                coroutineScope {
                    taskList.map { task ->
                        async(Dispatchers.IO) {
                            semaphore.withPermit {
                                val currentStarted = startedCount.incrementAndGet()
                                val prefix = "[$currentStarted/$totalSubs]"
                                if (!silent && !SmartConnectManager.isScanning.get()) {
                                    MessageUtil.sendMsg2UI(context, AppConfig.MSG_UI_STATUS_UPDATE, "$prefix: ${task.name}")
                                }
                                val count = task.updateAction()
                                val done = finishedCount.incrementAndGet()
                                if (count > 0 && !silent && !SmartConnectManager.isScanning.get()) {
                                    MessageUtil.sendMsg2UI(context, AppConfig.MSG_UI_STATUS_UPDATE, "[$done/$totalSubs] ${task.name}: +$count")
                                }
                            }
                        }
                    }.awaitAll()
                }
                true
            }
            } catch (e: ExternalVpnDroppedException) {
                Log.w(AppConfig.TAG, "updateSubscription aborted: external VPN TUN dropped (${e.message})")
                if (!sequential) {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(context, "Обновление прервано: сторонний VPN отключился", Toast.LENGTH_LONG).show()
                    }
                }
                false
            }

            if (!updated) {
                return@withContext
            }

            // Один проход дедупликации по итогам обновления всех подписок (вместо прохода после каждой подписки)
            synchronized(AngConfigManager::class.java) {
                MmkvManager.removeDuplicateServer()
            }

            // ══════════════════════════════════════════════════════════════════════
            // РЕМАППИНГ КЭШЕЙ ПОСЛЕ ОБНОВЛЕНИЯ
            // Строим индекс identity → newGuid для быстрого поиска.
            // MMKV — memory-mapped, декодинг 300+ профилей занимает ~20мс.
            // ══════════════════════════════════════════════════════════════════════
            if (lastServerIdentity != null || vipRecords.isNotEmpty() || selectedServerRecord != null) {
                val updatedServers = MmkvManager.decodeServerList()
                val updatedSet = updatedServers.toSet()
                val identityIndex = mutableMapOf<String, String>() // "server|port|remarks" → newGuid
                val networkIndex = mutableMapOf<String, String>()  // "type:server:port:password" → newGuid
                for (guid in updatedServers) {
                    val profile = MmkvManager.decodeServerConfig(guid) ?: continue
                    val key = "${profile.server}|${profile.serverPort}|${profile.remarks}"
                    val netKey = "${profile.configType.name}:${profile.server.orEmpty().trim().lowercase()}:${profile.serverPort.orEmpty().trim()}:${profile.password.orEmpty().trim()}"
                    identityIndex.putIfAbsent(key, guid)
                    networkIndex.putIfAbsent(netKey, guid)
                }

                // ── Ремаппим LastServerCache ──
                if (lastServerIdentity != null) {
                    val key = "${lastServerIdentity.server}|${lastServerIdentity.port}|${lastServerIdentity.remarks}"
                    val newGuid = identityIndex[key]
                    if (newGuid != null) {
                        MmkvManager.remapLastConnectedServer(newGuid)
                        Log.i(AppConfig.TAG, "updateSubscription: LastServerCache ремаппирован → ${lastServerIdentity.remarks}")
                    } else {
                        MmkvManager.clearLastConnectedServer()
                        Log.w(AppConfig.TAG, "updateSubscription: LastServerCache сервер исчез после обновления, кэш сброшен")
                    }
                }

                // ── Ремаппим выбранный сервер (selectedServer) ──
                if (selectedServerRecord != null) {
                    val (oldGuid, exactKey, netKey) = selectedServerRecord
                    if (!updatedSet.contains(oldGuid)) {
                        val newGuid = identityIndex[exactKey] ?: networkIndex[netKey]
                        if (newGuid != null) {
                            MmkvManager.setSelectServer(newGuid)
                            Log.i(AppConfig.TAG, "updateSubscription: selectedServer ремаппирован → $newGuid")
                        }
                    }
                }

                // ── Ремаппим VIP-кэш ──
                if (vipRecords.isNotEmpty()) {
                    val remapped = mutableListOf<String>()
                    for ((oldGuid, exactKey, netKey) in vipRecords) {
                        if (updatedSet.contains(oldGuid)) {
                            remapped.add(oldGuid)
                            continue
                        }
                        val byExact = identityIndex[exactKey]
                        if (byExact != null) {
                            remapped.add(byExact)
                            continue
                        }
                        val byNet = networkIndex[netKey]
                        if (byNet != null) {
                            remapped.add(byNet)
                        }
                    }
                    if (remapped.isNotEmpty()) {
                        MmkvManager.replaceVipCache(remapped.distinct())
                        Log.i(AppConfig.TAG, "updateSubscription: кэш топ-серверов ремаппирован: ${remapped.size}/${vipRecords.size} серверов сохранено")
                    }
                }
            }

            // ── Контрольная проверка ошибок обновления подписок ──
            // Если какие-то подписки помечены как ошибочные, но интернет ограничен
            // (нет доступа одновременно к ya.ru и google.com), подавляем ошибки,
            // чтобы не тревожить пользователя ложными алертами при изоляции сети.
            val allSubs = MmkvManager.decodeSubscriptions()
            val failedSubs = allSubs.filter {
                it.subscription.enabled &&
                    !com.kiktor.v2whitelist.core.model.PersonalServersConfig.isPersonalServer(it.guid) &&
                    it.subscription.lastUpdateFailed
            }
            if (failedSubs.isNotEmpty()) {
                for (sub in failedSubs) {
                    val hwidErr = AngConfigManager.consumeLastHwidError(sub.guid)
                    if (hwidErr != null && !silent) {
                        val errMsg = when (hwidErr) {
                            com.kiktor.v2whitelist.core.subscription.network.HwidResponseError.MAX_DEVICES_REACHED ->
                                "${sub.subscription.remarks}: ${context.getString(com.kiktor.v2whitelist.R.string.hwid_error_max_devices)}"
                            com.kiktor.v2whitelist.core.subscription.network.HwidResponseError.NOT_SUPPORTED ->
                                "${sub.subscription.remarks}: ${context.getString(com.kiktor.v2whitelist.R.string.hwid_error_not_supported)}"
                        }
                        withContext(Dispatchers.Main) {
                            Toast.makeText(context, errMsg, Toast.LENGTH_LONG).show()
                        }
                    }
                }
                val shouldReport = NetworkManager.shouldReportSubscriptionFailure()
                if (!shouldReport) {
                    Log.i(AppConfig.TAG, "updateSubscription: suppression of failure alert (only local or no internet access)")
                    for (sub in failedSubs) {
                        sub.subscription.lastUpdateFailed = false
                        MmkvManager.encodeSubscription(sub.guid, sub.subscription)
                    }
                }
            }

            MessageUtil.sendMsg2UI(context, AppConfig.MSG_STATE_RELOAD_SERVER_LIST, "")
            AndroidEsapManager.precomputeAllAsync(context)
        } finally {
            updateMutex.unlock()
        }
    }

    fun getSubscriptionName(subId: String?): String? {
        if (subId.isNullOrBlank()) return null
        // 1. subStorage
        MmkvManager.decodeSubscription(subId)?.remarks?.takeIf { it.isNotBlank() }?.let { return it }
        val altId = if (subId.startsWith("custom_sub_")) subId.removePrefix("custom_sub_") else "custom_sub_$subId"
        MmkvManager.decodeSubscription(altId)?.remarks?.takeIf { it.isNotBlank() }?.let { return it }
        // 2. loadCustomSubs
        loadCustomSubs().find { it.id == subId || it.id == altId || "custom_sub_${it.id}" == subId }?.name?.takeIf { it.isNotBlank() }?.let { return it }
        // 3. decodeSubscriptions
        MmkvManager.decodeSubscriptions().find { it.guid == subId || it.guid == altId }?.subscription?.remarks?.takeIf { it.isNotBlank() }?.let { return it }
        // 4. DefaultSubscriptions
        DefaultSubscriptions.PREPOPULATED_SUBS.find { it.id == subId || it.id == altId || "custom_sub_${it.id}" == subId }?.name?.takeIf { it.isNotBlank() }?.let { return it }
        return null
    }

    fun getSubscriptionName(config: ProfileItem?): String? {
        if (config == null) return null
        val direct = getSubscriptionName(config.subscriptionId)
        if (!direct.isNullOrBlank()) return direct

        // Fallback: match by server address + port + remarks against all stored profiles
        try {
            val allGuids = MmkvManager.decodeServerList()
            for (guid in allGuids) {
                val p = MmkvManager.decodeServerConfig(guid) ?: continue
                if (p.remarks == config.remarks && p.server == config.server && p.serverPort == config.serverPort && p.subscriptionId.isNotBlank()) {
                    val fallbackName = getSubscriptionName(p.subscriptionId)
                    if (!fallbackName.isNullOrBlank()) return fallbackName
                }
            }
        } catch (_: Exception) {}
        return null
    }
}
