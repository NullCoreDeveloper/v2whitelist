package com.kiktor.v2whitelist.handler

import android.content.Context
import android.graphics.Bitmap
import android.text.TextUtils
import android.util.Log
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import com.kiktor.v2whitelist.AppConfig
import com.kiktor.v2whitelist.AppConfig.HY2
import com.kiktor.v2whitelist.R
import com.kiktor.v2whitelist.core.config.security.ParseGuard
import com.kiktor.v2whitelist.core.config.security.XrayConfigSanitizer
import com.kiktor.v2whitelist.core.model.logger.GeekModeLogger
import com.kiktor.v2whitelist.core.subscription.network.HwidException
import com.kiktor.v2whitelist.core.subscription.network.HwidResponseError
import com.kiktor.v2whitelist.core.subscription.network.HwidSupport
import com.kiktor.v2whitelist.enums.EConfigType
import com.kiktor.v2whitelist.dto.ProfileItem
import com.kiktor.v2whitelist.dto.SubscriptionCache
import com.kiktor.v2whitelist.dto.SubscriptionItem
import com.kiktor.v2whitelist.fmt.CustomFmt
import com.kiktor.v2whitelist.fmt.Hysteria2Fmt
import com.kiktor.v2whitelist.fmt.ShadowsocksFmt
import com.kiktor.v2whitelist.fmt.SocksFmt
import com.kiktor.v2whitelist.fmt.TrojanFmt
import com.kiktor.v2whitelist.fmt.VlessFmt
import com.kiktor.v2whitelist.fmt.VmessFmt
import com.kiktor.v2whitelist.fmt.WireguardFmt
import com.kiktor.v2whitelist.util.HttpUtil
import com.kiktor.v2whitelist.util.JsonUtil
import com.kiktor.v2whitelist.util.QRCodeDecoder
import com.kiktor.v2whitelist.util.Utils
import java.net.URI

object AngConfigManager {

    private val lastHwidErrors = java.util.concurrent.ConcurrentHashMap<String, HwidResponseError>()

    fun consumeLastHwidError(subGuidOrId: String): HwidResponseError? {
        return lastHwidErrors.remove(subGuidOrId) ?: lastHwidErrors.remove("custom_sub_$subGuidOrId")
    }

    fun consumeLastHwidErrorMessage(context: Context, subGuidOrId: String): String? {
        val err = consumeLastHwidError(subGuidOrId) ?: return null
        val msgRes = when (err) {
            HwidResponseError.MAX_DEVICES_REACHED -> R.string.hwid_error_max_devices
            HwidResponseError.NOT_SUPPORTED -> R.string.hwid_error_not_supported
        }
        return context.getString(msgRes)
    }

    fun peekLastHwidError(subGuidOrId: String): HwidResponseError? {
        return lastHwidErrors[subGuidOrId] ?: lastHwidErrors["custom_sub_$subGuidOrId"]
    }

    private suspend fun fetchMirrorContent(
        singleUrl: String,
        urlFixed: String,
        userAgent: String?,
        timeoutMs: Int,
        socksPort: Int,
        httpPort: Int,
        allowDirect: Boolean,
        onlyViaVpn: Boolean,
        allowYandexFallback: Boolean,
        extraHeaders: Map<String, String>
    ): String {
        var result = ""
        if (socksPort > 0) {
            try {
                result = HttpUtil.getUrlContentViaSocks(urlFixed, userAgent, timeoutMs, socksPort, extraHeaders)
                NetworkControlManager.recordAttempt(
                    com.kiktor.v2whitelist.core.model.logger.ServiceNetworkModule.SUBSCRIPTION,
                    singleUrl,
                    socksPort,
                    result.isNotEmpty(),
                    "SOCKS5"
                )
            } catch (e: HwidException) {
                NetworkControlManager.recordAttempt(
                    com.kiktor.v2whitelist.core.model.logger.ServiceNetworkModule.SUBSCRIPTION,
                    singleUrl,
                    socksPort,
                    false,
                    "HWID error"
                )
                throw e
            } catch (e: Exception) {
                NetworkControlManager.recordAttempt(
                    com.kiktor.v2whitelist.core.model.logger.ServiceNetworkModule.SUBSCRIPTION,
                    singleUrl,
                    socksPort,
                    false,
                    e.message ?: "SOCKS5 error"
                )
                val safeHost = singleUrl.substringAfter("://", singleUrl).substringBefore('/').substringBefore('?')
                Log.w(AppConfig.TAG, "SOCKS5 ($socksPort) failed for $safeHost: ${e.message}")
                GeekModeLogger.log("Subscriptions", "SOCKS5 error for $safeHost: ${e.javaClass.simpleName}: ${e.message}")
            }
        }
        if (result.isEmpty() && httpPort > 0) {
            try {
                result = HttpUtil.getUrlContentWithUserAgent(urlFixed, userAgent, timeoutMs, httpPort, extraHeaders)
                NetworkControlManager.recordAttempt(
                    com.kiktor.v2whitelist.core.model.logger.ServiceNetworkModule.SUBSCRIPTION,
                    singleUrl,
                    httpPort,
                    result.isNotEmpty(),
                    "HTTP proxy"
                )
            } catch (e: HwidException) {
                throw e
            } catch (e: Exception) {
                NetworkControlManager.recordAttempt(
                    com.kiktor.v2whitelist.core.model.logger.ServiceNetworkModule.SUBSCRIPTION,
                    singleUrl,
                    httpPort,
                    false,
                    e.message ?: "HTTP proxy error"
                )
                val safeHost = singleUrl.substringAfter("://", singleUrl).substringBefore('/').substringBefore('?')
                Log.w(AppConfig.TAG, "HTTP ($httpPort) failed for $safeHost: ${e.message}")
                GeekModeLogger.log("Subscriptions", "HTTP proxy error for $safeHost: ${e.javaClass.simpleName}: ${e.message}")
            }
        }
        if (result.isEmpty() && allowDirect) {
            if (onlyViaVpn && socksPort == 0 && httpPort == 0) {
                ExternalVpnGuard.ensureExternalVpnAliveOrThrow(
                    com.kiktor.v2whitelist.AngApplication.application,
                    com.kiktor.v2whitelist.core.model.logger.ServiceNetworkModule.SUBSCRIPTION,
                    singleUrl
                )
            }
            try {
                result = HttpUtil.getUrlContentWithUserAgent(urlFixed, userAgent, timeoutMs, extraHeaders = extraHeaders)
                NetworkControlManager.recordAttempt(
                    com.kiktor.v2whitelist.core.model.logger.ServiceNetworkModule.SUBSCRIPTION,
                    singleUrl,
                    0,
                    result.isNotEmpty(),
                    "DIRECT"
                )
            } catch (e: HwidException) {
                throw e
            } catch (e: ExternalVpnDroppedException) {
                throw e
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                NetworkControlManager.recordAttempt(
                    com.kiktor.v2whitelist.core.model.logger.ServiceNetworkModule.SUBSCRIPTION,
                    singleUrl,
                    0,
                    false,
                    e.message ?: "DIRECT error"
                )
                val safeHost = singleUrl.substringAfter("://", singleUrl).substringBefore('/').substringBefore('?')
                Log.w(AppConfig.TAG, "Direct failed for $safeHost: ${e.message}")
                GeekModeLogger.log("Subscriptions", "DIRECT error for $safeHost: ${e.javaClass.simpleName}: ${e.message}")
            }
            if (allowYandexFallback && result.isEmpty() && !onlyViaVpn && MmkvManager.decodeSettingsBool(AppConfig.PREF_UPDATE_VIA_YANDEX_ON_BS, false)) {
                try {
                    result = YandexTranslateUpdater.fetchContentViaYandex(singleUrl, 8000).orEmpty()
                    NetworkControlManager.recordAttempt(
                        com.kiktor.v2whitelist.core.model.logger.ServiceNetworkModule.SUBSCRIPTION,
                        "translate.yandex.ru",
                        0,
                        result.isNotEmpty(),
                        "Yandex proxy"
                    )
                } catch (_: Exception) {}
            }
        }
        return result
    }


    /**
     * Shares the configuration to the clipboard.
     *
     * @param context The context.
     * @param guid The GUID of the configuration.
     * @return The result code.
     */
    fun share2Clipboard(context: Context, guid: String): Int {
        try {
            val conf = shareConfig(guid)
            if (TextUtils.isEmpty(conf)) {
                return -1
            }

            Utils.setClipboard(context, conf)

        } catch (e: Exception) {
            Log.e(AppConfig.TAG, "Failed to share config to clipboard", e)
            return -1
        }
        return 0
    }

    /**
     * Shares non-custom configurations to the clipboard.
     *
     * @param context The context.
     * @param serverList The list of server GUIDs.
     * @return The number of configurations shared.
     */
    fun shareNonCustomConfigsToClipboard(context: Context, serverList: List<String>): Int {
        try {
            val sb = StringBuilder()
            for (guid in serverList) {
                val url = shareConfig(guid)
                if (TextUtils.isEmpty(url)) {
                    continue
                }
                sb.append(url)
                sb.appendLine()
            }
            if (sb.count() > 0) {
                Utils.setClipboard(context, sb.toString())
            }
            return sb.lines().count() - 1
        } catch (e: Exception) {
            Log.e(AppConfig.TAG, "Failed to share non-custom configs to clipboard", e)
            return -1
        }
    }

    /**
     * Shares the configuration as a QR code.
     *
     * @param guid The GUID of the configuration.
     * @return The QR code bitmap.
     */
    fun share2QRCode(guid: String): Bitmap? {
        val config = MmkvManager.decodeServerConfig(guid) ?: return null
        return share2QRCode(config)
    }

    /**
     * Generates QR code directly from ProfileItem.
     */
    fun share2QRCode(config: ProfileItem): Bitmap? {
        try {
            val conf = shareConfig(config)
            if (TextUtils.isEmpty(conf)) {
                return null
            }
            return QRCodeDecoder.createQRCode(conf)

        } catch (e: Exception) {
            Log.e(AppConfig.TAG, "Failed to share config as QR code", e)
            return null
        }
    }

    /**
     * Shares the full content of the configuration to the clipboard.
     *
     * @param context The context.
     * @param guid The GUID of the configuration.
     * @return The result code.
     */
    fun shareFullContent2Clipboard(context: Context, guid: String?): Int {
        try {
            if (guid == null) return -1
            val result = V2rayConfigManager.getV2rayConfig(context, guid)
            if (result.status) {
                Utils.setClipboard(context, result.content)
            } else {
                return -1
            }
        } catch (e: Exception) {
            Log.e(AppConfig.TAG, "Failed to share full content to clipboard", e)
            return -1
        }
        return 0
    }

    /**
     * Shares the configuration.
     *
     * @param guid The GUID of the configuration.
     * @return The configuration string.
     */
    fun shareConfig(guid: String): String {
        val config = MmkvManager.decodeServerConfig(guid) ?: return ""
        return shareConfig(config)
    }

    /**
     * Generates share URL directly from ProfileItem.
     */
    fun shareConfig(config: ProfileItem): String {
        try {
            return config.configType.protocolScheme + when (config.configType) {
                EConfigType.VMESS -> VmessFmt.toUri(config)
                EConfigType.CUSTOM -> ""
                EConfigType.SHADOWSOCKS -> ShadowsocksFmt.toUri(config)
                EConfigType.SOCKS -> SocksFmt.toUri(config)
                EConfigType.HTTP -> ""
                EConfigType.VLESS -> VlessFmt.toUri(config)
                EConfigType.TROJAN -> TrojanFmt.toUri(config)
                EConfigType.WIREGUARD -> WireguardFmt.toUri(config)
                EConfigType.HYSTERIA2 -> Hysteria2Fmt.toUri(config)
                EConfigType.POLICYGROUP -> ""
                else -> ""
            }
        } catch (e: Exception) {
            Log.e(AppConfig.TAG, "Failed to share config: ${config.remarks}", e)
            return ""
        }
    }

    /**
     * Imports a batch of configurations.
     *
     * @param server The server string.
     * @param subid The subscription ID.
     * @param append Whether to append the configurations.
     * @return A pair containing the number of configurations and subscriptions imported.
     */
    fun importBatchConfig(server: String?, subid: String, append: Boolean): Pair<Int, Int> {
        var count = parseBatchConfig(Utils.decode(server), subid, append)
        if (count <= 0) {
            count = parseBatchConfig(server, subid, append)
        }
        if (count <= 0) {
            count = parseCustomConfigServer(server, subid)
        }

        var countSub = parseBatchSubscription(server)
        if (countSub <= 0) {
            countSub = parseBatchSubscription(Utils.decode(server))
        }
        if (countSub > 0) {
            updateConfigViaSubAll()
        }

        return count to countSub
    }

    /**
     * Parses a batch of subscriptions.
     *
     * @param servers The servers string.
     * @return The number of subscriptions parsed.
     */
    private fun parseBatchSubscription(servers: String?): Int {
        try {
            if (servers == null) {
                return 0
            }

            var count = 0
            servers.lines()
                .distinct()
                .forEach { str ->
                    if (Utils.isValidSubUrl(str)) {
                        count += importUrlAsSubscription(str)
                    }
                }
            return count
        } catch (e: Exception) {
            Log.e(AppConfig.TAG, "Failed to parse batch subscription", e)
        }
        return 0
    }

    /**
     * Parses a batch of configurations.
     *
     * @param servers The servers string.
     * @param subid The subscription ID.
     * @param append Whether to append the configurations.
     * @return The number of configurations parsed.
     */
    private fun parseBatchLines(servers: String?, subid: String): List<ProfileItem> {
        if (servers == null) {
            return emptyList()
        }
        val subItem = MmkvManager.decodeSubscription(subid)
        val lines = servers.lines().distinct().reversed()
        val newConfigs = mutableListOf<ProfileItem>()
        val filterInsecure = MmkvManager.decodeSettingsBool(AppConfig.PREF_FILTER_INSECURE_PROFILES, true)

        for (line in lines) {
            val config = try {
                identifyConfigType(line) ?: continue
            } catch (_: Exception) {
                continue
            }
            if (filterInsecure && !config.isSecure()) {
                continue
            }
            if (subItem?.filter != null && subItem.filter?.isNotEmpty() == true && config.remarks.isNotEmpty()) {
                val matched = Regex(pattern = subItem.filter ?: "")
                    .containsMatchIn(input = config.remarks)
                if (!matched) continue
            }
            config.subscriptionId = subid
            config.description = generateDescription(config)
            newConfigs.add(config)
        }
        return newConfigs
    }

    private fun parseBatchConfig(servers: String?, subid: String, append: Boolean): Int {
        val processedConfigs = try {
            parseBatchLines(servers, subid)
        } catch (e: Exception) {
            Log.e(AppConfig.TAG, "Failed to parse batch config", e)
            return 0
        }
        if (processedConfigs.isEmpty() && !append) {
            Log.w(AppConfig.TAG, "No valid configs found in subscription update for $subid, keeping old configs.")
            return 0
        }
        return applyPreparedBatchConfigs(processedConfigs, subid, append)
    }

    private fun applyPreparedBatchConfigs(processedConfigs: List<ProfileItem>, subid: String, append: Boolean): Int {
        try {
            if (processedConfigs.isEmpty() && !append) {
                return 0
            }

            val removedSelectedServer =
                if (!TextUtils.isEmpty(subid) && !append) {
                    MmkvManager.decodeServerConfig(
                        MmkvManager.getSelectServer().orEmpty()
                    )?.let {
                        if (it.subscriptionId == subid) {
                            return@let it
                        }
                        return@let null
                    }
                } else {
                    null
                }

            val personalConfig = PersonalServersManager.getConfig()
            val removedPersonalSelectedServer =
                if (!TextUtils.isEmpty(subid) && !append) {
                    personalConfig.selectedServerGuid?.let { guid ->
                        MmkvManager.decodeServerConfig(guid)?.let {
                            if (it.subscriptionId == subid) it else null
                        }
                    }
                } else {
                    null
                }

            val removedExitNodeServer =
                if (!TextUtils.isEmpty(subid) && !append) {
                    personalConfig.exitNodeServerGuid?.let { guid ->
                        MmkvManager.decodeServerConfig(guid)?.let {
                            if (it.subscriptionId == subid) it else null
                        }
                    }
                } else {
                    null
                }
            val previousExitNodeUrl = MmkvManager.decodeSettingsString(AppConfig.PREF_CUSTOM_ENDPOINT_URL)
            val previousExitNodeName = MmkvManager.decodeSettingsString(AppConfig.PREF_CUSTOM_ENDPOINT_SELECTED_NAME)

            val guids = if (!append) {
                MmkvManager.replaceSubConfigs(subid, processedConfigs)
            } else {
                MmkvManager.encodeServerConfigs(processedConfigs)
            }
            var count = 0
            var restoredGuid: String? = null

            if (removedSelectedServer != null) {
                // 1. Точное совпадение (адрес, порт, remarks)
                for (i in processedConfigs.indices) {
                    val config = processedConfigs[i]
                    if (config.server == removedSelectedServer.server &&
                        config.serverPort == removedSelectedServer.serverPort &&
                        config.remarks == removedSelectedServer.remarks
                    ) {
                        restoredGuid = guids[i]
                        break
                    }
                }
                // 2. Если remarks обновились в динамической подписке, ищем по адресу и порту
                if (restoredGuid == null) {
                    for (i in processedConfigs.indices) {
                        val config = processedConfigs[i]
                        if (config.server == removedSelectedServer.server &&
                            config.serverPort == removedSelectedServer.serverPort
                        ) {
                            restoredGuid = guids[i]
                            break
                        }
                    }
                }
            }

            if (restoredGuid != null) {
                MmkvManager.setSelectServer(restoredGuid)
                if (V2RayServiceManager.isRunning()) {
                    val restoredConfig = processedConfigs[guids.indexOf(restoredGuid)]
                    MmkvManager.encodeRunningServerConfig(restoredConfig)
                }
            }

            // Восстановление выбранного личного сервера при обновлении доверенной подписки
            var restoredPersonalSelectedGuid: String? = null
            if (removedPersonalSelectedServer != null) {
                for (i in processedConfigs.indices) {
                    val config = processedConfigs[i]
                    if (config.server.equals(removedPersonalSelectedServer.server, ignoreCase = true) &&
                        config.serverPort == removedPersonalSelectedServer.serverPort &&
                        config.remarks == removedPersonalSelectedServer.remarks
                    ) {
                        restoredPersonalSelectedGuid = guids[i]
                        break
                    }
                }
                if (restoredPersonalSelectedGuid == null) {
                    for (i in processedConfigs.indices) {
                        val config = processedConfigs[i]
                        if (config.server.equals(removedPersonalSelectedServer.server, ignoreCase = true) &&
                            config.serverPort == removedPersonalSelectedServer.serverPort
                        ) {
                            restoredPersonalSelectedGuid = guids[i]
                            break
                        }
                    }
                }
            }

            // Восстановление конечного узла (Exit Node) при обновлении доверенной подписки
            var restoredExitNodeGuid: String? = null
            var restoredExitConfig: ProfileItem? = null
            if (removedExitNodeServer != null || (personalConfig.exitNodeEnabled && !previousExitNodeUrl.isNullOrBlank())) {
                val parsedPrevExit = if (!previousExitNodeUrl.isNullOrBlank()) identifyConfigType(previousExitNodeUrl) else null
                val targetServer = removedExitNodeServer?.server ?: parsedPrevExit?.server
                val targetPort = removedExitNodeServer?.serverPort ?: parsedPrevExit?.serverPort
                val targetRemarks = removedExitNodeServer?.remarks ?: previousExitNodeName

                if (!targetServer.isNullOrBlank() && targetPort != null) {
                    for (i in processedConfigs.indices) {
                        val config = processedConfigs[i]
                        if (config.server.equals(targetServer, ignoreCase = true) &&
                            config.serverPort == targetPort &&
                            !targetRemarks.isNullOrBlank() && config.remarks == targetRemarks
                        ) {
                            restoredExitNodeGuid = guids[i]
                            restoredExitConfig = config
                            break
                        }
                    }
                    if (restoredExitNodeGuid == null) {
                        for (i in processedConfigs.indices) {
                            val config = processedConfigs[i]
                            if (config.server.equals(targetServer, ignoreCase = true) &&
                                config.serverPort == targetPort
                            ) {
                                restoredExitNodeGuid = guids[i]
                                restoredExitConfig = config
                                break
                            }
                        }
                    }
                }
            }

            val shouldClearOrphanSelected = removedPersonalSelectedServer != null &&
                restoredPersonalSelectedGuid == null &&
                !personalConfig.selectedServerGuid.isNullOrBlank() &&
                MmkvManager.decodeServerConfig(personalConfig.selectedServerGuid!!) == null

            if (restoredPersonalSelectedGuid != null || restoredExitNodeGuid != null || shouldClearOrphanSelected) {
                val currentPersonal = PersonalServersManager.getConfig()
                val newSelectedGuid = when {
                    restoredPersonalSelectedGuid != null -> restoredPersonalSelectedGuid
                    shouldClearOrphanSelected -> null
                    else -> currentPersonal.selectedServerGuid
                }
                val updatedPersonal = currentPersonal.copy(
                    selectedServerGuid = newSelectedGuid,
                    exitNodeServerGuid = restoredExitNodeGuid ?: currentPersonal.exitNodeServerGuid
                )
                PersonalServersManager.saveConfig(updatedPersonal)

                if (restoredExitNodeGuid != null && restoredExitConfig != null) {
                    val newUri = shareConfig(restoredExitConfig)
                    if (newUri.isNotBlank()) {
                        MmkvManager.encodeSettings(AppConfig.PREF_CUSTOM_ENDPOINT_URL, newUri)
                    }
                    MmkvManager.encodeSettings(AppConfig.PREF_CUSTOM_ENDPOINT_SELECTED_NAME, restoredExitConfig.remarks)
                    Log.i(AppConfig.TAG, "parseBatchConfig: restored exit node ${restoredExitConfig.remarks} ($restoredExitNodeGuid)")
                }
            }
            count = processedConfigs.size
            return count
        } catch (e: Exception) {
            Log.e(AppConfig.TAG, "Failed to parse batch config", e)
        }
        return 0
    }

    fun identifyConfigType(str: String?): ProfileItem? {
        if (str.isNullOrBlank()) return null
        return com.kiktor.v2whitelist.core.config.UniversalConfigParser.parse(str)
            ?: if (str.startsWith(EConfigType.WIREGUARD.protocolScheme)) {
                WireguardFmt.parse(str)
            } else {
                null
            }
    }


    /**
     * Parses a custom configuration server.
     *
     * @param server The server string.
     * @param subid The subscription ID.
     * @return The number of configurations parsed.
     */
    private fun parseCustomConfigServer(server: String?, subid: String): Int {
        if (server == null || server.length > ParseGuard.MAX_SUBSCRIPTION_CHARS) {
            return 0
        }
        if (server.contains("inbounds")
            && server.contains("outbounds")
            && server.contains("routing")
        ) {
            if (!ParseGuard.checkJsonBudget(server)) {
                Log.w(AppConfig.TAG, "Rejected custom config server exceeding JSON parsing budget")
                return 0
            }
            val stripAllowInsecure = !MmkvManager.decodeSettingsBool(AppConfig.PREF_ALLOW_INSECURE, false)
            try {
                val serverList: Array<Any> =
                    JsonUtil.fromJson(server, Array<Any>::class.java) ?: arrayOf()

                if (serverList.isNotEmpty()) {
                    var count = 0
                    for (srv in serverList.reversed()) {
                        val rawItem = JsonUtil.toJson(srv)
                        val safeItem = XrayConfigSanitizer.sanitizeJson(rawItem, stripAllowInsecure) ?: continue
                        val config = CustomFmt.parse(safeItem) ?: continue
                        config.subscriptionId = subid
                        config.description = generateDescription(config)
                        val key = MmkvManager.encodeServerConfig("", config)
                        MmkvManager.encodeServerRaw(key, safeItem)
                        count += 1
                    }
                    return count
                }
            } catch (e: Exception) {
                Log.e(AppConfig.TAG, "Failed to parse custom config server JSON array", e)
            }

            try {
                // For compatibility
                val safeServer = XrayConfigSanitizer.sanitizeJson(server, stripAllowInsecure) ?: return 0
                val config = CustomFmt.parse(safeServer) ?: return 0
                config.subscriptionId = subid
                config.description = generateDescription(config)
                val key = MmkvManager.encodeServerConfig("", config)
                MmkvManager.encodeServerRaw(key, safeServer)
                return 1
            } catch (e: Exception) {
                Log.e(AppConfig.TAG, "Failed to parse custom config server as single config", e)
            }
            return 0
        } else if (server.startsWith("[Interface]") && server.contains("[Peer]")) {
            try {
                val config = WireguardFmt.parseWireguardConfFile(server) ?: return R.string.toast_incorrect_protocol
                config.description = generateDescription(config)
                val key = MmkvManager.encodeServerConfig("", config)
                MmkvManager.encodeServerRaw(key, server)
                return 1
            } catch (e: Exception) {
                Log.e(AppConfig.TAG, "Failed to parse WireGuard config file", e)
            }
            return 0
        } else {
            return 0
        }
    }

    /**
     * Parses the configuration from a QR code or string.
     *
     * @param str The configuration string.
     * @param subid The subscription ID.
     * @param subItem The subscription item.
     * @param removedSelectedServer The removed selected server.
     * @return The result code.
     */
    private fun parseConfig(
        str: String?,
        subid: String,
        subItem: SubscriptionItem?,
        removedSelectedServer: ProfileItem?
    ): Int {
        try {
            val config = identifyConfigType(str) ?: return R.string.toast_incorrect_protocol

            //filter
            if (subItem?.filter != null && subItem.filter?.isNotEmpty() == true && config.remarks.isNotEmpty()) {
                val matched = Regex(pattern = subItem.filter ?: "")
                    .containsMatchIn(input = config.remarks)
                if (!matched) return -1
            }

            config.subscriptionId = subid
            config.description = generateDescription(config)
            val guid = MmkvManager.encodeServerConfig("", config)
            if (removedSelectedServer != null &&
                config.server == removedSelectedServer.server &&
                config.serverPort == removedSelectedServer.serverPort &&
                config.remarks == removedSelectedServer.remarks
            ) {
                MmkvManager.setSelectServer(guid)
            }
        } catch (e: Exception) {
            Log.e(AppConfig.TAG, "Failed to parse config", e)
            return -1
        }
        return 0
    }

    /**
     * Updates the configuration via all subscriptions.
     *
     * @return The number of configurations updated.
     */
    fun updateConfigViaSubAll(): Int {
        var count = 0
        try {
            val subs = MmkvManager.decodeSubscriptions().filter {
                it.subscription.enabled &&
                    !com.kiktor.v2whitelist.core.model.PersonalServersConfig.isPersonalServer(it.guid)
            }
            val concurrency = MmkvManager.getSubConcurrency()
            val semaphore = kotlinx.coroutines.sync.Semaphore(concurrency)
            count = kotlinx.coroutines.runBlocking {
                subs.map { sub ->
                    async(Dispatchers.IO) {
                        semaphore.withPermit {
                            updateConfigViaSub(sub, deduplicate = false)
                        }
                    }
                }.awaitAll().sum()
            }
            if (count > 0) {
                synchronized(AngConfigManager::class.java) {
                    MmkvManager.removeDuplicateServer()
                }
            }
        } catch (e: Exception) {
            Log.e(AppConfig.TAG, "Failed to update config via all subscriptions", e)
            return 0
        }
        return count
    }

    /**
     * Updates the configuration via a subscription.
     *
     * @param it The subscription item.
     * @param socksPort SOCKS5 порт для загрузки через VPN (0 = не использовать).
     * @param sequential Если true — последовательный перебор зеркал (для фонового воркера).
     *                   Если false — параллельная гонка зеркал (для UI, когда пользователь ждёт).
     * @return The number of configurations updated.
     */
    fun updateConfigViaSub(
        it: SubscriptionCache,
        socksPort: Int = 0,
        sequential: Boolean = false,
        deduplicate: Boolean = true,
        httpPort: Int = if (socksPort > 0) SettingsManager.getHttpPort() else 0,
        allowDirectViaSystemVpn: Boolean = false
    ): Int {
        try {
            if (TextUtils.isEmpty(it.guid) || TextUtils.isEmpty(it.subscription.remarks) || TextUtils.isEmpty(it.subscription.url)) {
                return 0
            }
            if (!it.subscription.enabled) {
                return 0
            }
            
            lastHwidErrors.remove(it.guid)
            val urls = it.subscription.url.split("|").map { url -> url.trim() }.filter { url -> url.isNotEmpty() }
            if (urls.isEmpty()) return 0
            
            Log.i(AppConfig.TAG, "Updating sub '${it.subscription.remarks}' via ${urls.size} mirrors (sequential=$sequential)")
            val userAgent = it.subscription.userAgent
            val extraHeaders = if (it.subscription.sendHwid) {
                HwidSupport.buildHeaders(MmkvManager.getDeviceHwidInfo())
            } else {
                emptyMap()
            }
            var configText = ""
            val routePolicy = NetworkControlManager.getPolicy().subRoutePolicy
            val onlyViaVpn = routePolicy == com.kiktor.v2whitelist.core.model.network.ServiceRoutePolicy.VPN_ONLY
            val directOnly = routePolicy == com.kiktor.v2whitelist.core.model.network.ServiceRoutePolicy.DIRECT_ONLY
            val effectiveSocksPort = if (directOnly) 0 else socksPort
            val effectiveHttpPort = if (directOnly) 0 else httpPort
            val allowDirect = directOnly || SubscriptionHelper.shouldAllowDirect(onlyViaVpn, allowDirectViaSystemVpn)

            if (sequential) {
                // ── Последовательный режим (фоновый воркер) ──────────────────────────────
                // Перебираем зеркала по одному: нет GlobalScope, нет Channel, нет лишних потоков.
                // Первое успешное зеркало — останавливаемся. Дёшево по RAM и CPU.
                kotlinx.coroutines.runBlocking {
                    for (singleUrl in urls) {
                        if (Thread.currentThread().isInterrupted) return@runBlocking
                        try {
                            val urlFixed = HttpUtil.toIdnUrl(singleUrl)
                            if (!Utils.isValidUrl(urlFixed)) {
                                if (!it.subscription.allowInsecureUrl && !Utils.isValidSubUrl(urlFixed)) continue
                            }
                            val result = fetchMirrorContent(
                                singleUrl = singleUrl,
                                urlFixed = urlFixed,
                                userAgent = userAgent,
                                timeoutMs = 6000,
                                socksPort = effectiveSocksPort,
                                httpPort = effectiveHttpPort,
                                allowDirect = allowDirect,
                                onlyViaVpn = onlyViaVpn,
                                allowYandexFallback = false,
                                extraHeaders = extraHeaders
                            )
                            if (result.isNotEmpty()) {
                                Log.i(AppConfig.TAG, "Sequential mirror succeeded: $singleUrl")
                                configText = result
                                return@runBlocking // нашли — выходим сразу
                            }
                            Log.d(AppConfig.TAG, "Sequential mirror failed: $singleUrl")
                        } catch (e: HwidException) {
                            lastHwidErrors[it.guid] = e.error
                            GeekModeLogger.log("Subscriptions", "${it.subscription.remarks}: HWID error ${e.error}")
                            return@runBlocking
                        } catch (e: ExternalVpnDroppedException) {
                            throw e
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Log.d(AppConfig.TAG, "Sequential mirror error: $singleUrl — ${e.message}")
                        }
                    }
                }
            } else {
                // ── Параллельная гонка (UI, ручное обновление) ───────────────────────────
                // Все зеркала стартуют одновременно, побеждает первое успешное.
                // Быстро, но ресурсоёмко — не для фонового воркера.
                kotlinx.coroutines.runBlocking {
                    val channel = kotlinx.coroutines.channels.Channel<String>(urls.size)
                    val activeJobs = java.util.concurrent.atomic.AtomicInteger(urls.size)
                    
                    val jobs = urls.map { singleUrl ->
                        @OptIn(DelicateCoroutinesApi::class)
                        GlobalScope.launch(Dispatchers.IO) {
                            try {
                                val urlFixed = HttpUtil.toIdnUrl(singleUrl)
                                if (!Utils.isValidUrl(urlFixed)) {
                                    if (!it.subscription.allowInsecureUrl && !Utils.isValidSubUrl(urlFixed)) return@launch
                                }
                                val result = fetchMirrorContent(
                                    singleUrl = singleUrl,
                                    urlFixed = urlFixed,
                                    userAgent = userAgent,
                                    timeoutMs = 7000,
                                    socksPort = effectiveSocksPort,
                                    httpPort = effectiveHttpPort,
                                    allowDirect = allowDirect,
                                    onlyViaVpn = onlyViaVpn,
                                    allowYandexFallback = true,
                                    extraHeaders = extraHeaders
                                )

                                if (result.isNotEmpty()) {
                                    Log.i(AppConfig.TAG, "Mirror WON the race: $singleUrl")
                                    channel.trySend(result)
                                }
                            } catch (e: HwidException) {
                                lastHwidErrors[it.guid] = e.error
                                GeekModeLogger.log("Subscriptions", "${it.subscription.remarks}: HWID error ${e.error}")
                                channel.trySend("")
                            } catch (e: ExternalVpnDroppedException) {
                                channel.close(e)
                            } catch (e: kotlinx.coroutines.CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                val safeHost = singleUrl.substringAfter("://", singleUrl).substringBefore('/').substringBefore('?')
                                Log.w(AppConfig.TAG, "Mirror failed: $safeHost — ${e.javaClass.simpleName}: ${e.message}")
                            } finally {
                                if (activeJobs.decrementAndGet() == 0) {
                                    channel.trySend("")
                                }
                            }
                        }
                    }
                    
                    configText = kotlinx.coroutines.withTimeoutOrNull(18_000L) {
                        channel.receive()
                    } ?: ""
                    
                    // Отменяем все оставшиеся загрузки зеркал
                    jobs.forEach { job -> job.cancel() }
                }
            }

            if (configText.isEmpty()) {
                Log.w(AppConfig.TAG, "Update subscription: all mirrors failed for ${it.subscription.remarks}")
                it.subscription.lastUpdateFailed = NetworkManager.shouldReportSubscriptionFailure()
                MmkvManager.encodeSubscription(it.guid, it.subscription)
                return 0
            }
            
            // Предварительный парсинг и фильтрация выполняются параллельно без удержания блокировки записи
            val cleanServer = configText.lines().filter { !it.trimStart().startsWith("#") }.joinToString("\n")
            var parsedBatch = parseBatchLines(Utils.decode(cleanServer), it.guid)
            if (parsedBatch.isEmpty()) {
                parsedBatch = parseBatchLines(cleanServer, it.guid)
            }

            val count = synchronized(AngConfigManager::class.java) {
                val res = if (parsedBatch.isNotEmpty()) {
                    applyPreparedBatchConfigs(parsedBatch, it.guid, append = false)
                } else {
                    parseCustomConfigServer(cleanServer, it.guid)
                }
                if (res > 0) {
                    it.subscription.lastUpdated = System.currentTimeMillis()
                    it.subscription.lastUpdateFailed = false
                    MmkvManager.encodeSubscription(it.guid, it.subscription)
                    if (deduplicate) {
                        MmkvManager.removeDuplicateServer()
                    }
                    Log.i(AppConfig.TAG, "Subscription updated: ${it.subscription.remarks}, $res configs (dedup=$deduplicate)")
                } else {
                    Log.w(AppConfig.TAG, "Update subscription: parsed 0 configs for ${it.subscription.remarks}")
                    it.subscription.lastUpdateFailed = NetworkManager.shouldReportSubscriptionFailure()
                    MmkvManager.encodeSubscription(it.guid, it.subscription)
                }
                res
            }
            return count
        } catch (e: Exception) {
            Log.e(AppConfig.TAG, "Failed to update config via subscription", e)
            it.subscription.lastUpdateFailed = NetworkManager.shouldReportSubscriptionFailure()
            MmkvManager.encodeSubscription(it.guid, it.subscription)
            return 0
        }
    }

    /**
     * Parses the configuration via a subscription.
     *
     * @param server The server string.
     * @param subid The subscription ID.
     * @param append Whether to append the configurations.
     * @return The number of configurations parsed.
     */
    private fun parseConfigViaSub(server: String?, subid: String, append: Boolean): Int {
        val cleanServer = server?.lines()?.filter { !it.trimStart().startsWith("#") }?.joinToString("\n")
        var count = parseBatchConfig(Utils.decode(cleanServer), subid, append)
        if (count <= 0) {
            count = parseBatchConfig(cleanServer, subid, append)
        }
        if (count <= 0) {
            count = parseCustomConfigServer(cleanServer, subid)
        }
        return count
    }

    /**
     * Imports a URL as a subscription.
     *
     * @param url The URL.
     * @return The number of subscriptions imported.
     */
    private fun importUrlAsSubscription(url: String): Int {
        val subscriptions = MmkvManager.decodeSubscriptions()
        for (it in subscriptions) {
            if (it.subscription.url == url) {
                return 0
            }
        }
        val uri = URI(Utils.fixIllegalUrl(url))
        val subItem = SubscriptionItem()
        subItem.remarks = uri.fragment ?: "import sub"
        subItem.url = url
        MmkvManager.encodeSubscription("", subItem)
        return 1
    }

    /** Generates a description for the profile.
     *
     * @param profile The profile item.
     * @return The generated description.
     */
    fun generateDescription(profile: ProfileItem): String {
        // Hide xxx:xxx:***/xxx.xxx.xxx.***
        val server = profile.server
        val port = profile.serverPort
        if (server.isNullOrBlank() && port.isNullOrBlank()) return ""

        val addrPart = server?.let {
            if (it.contains(":"))
                it.split(":").take(2).joinToString(":", postfix = ":***")
            else
                it.split('.').dropLast(1).joinToString(".", postfix = ".***")
        } ?: ""

        return "$addrPart : ${port ?: ""}"
    }
}
