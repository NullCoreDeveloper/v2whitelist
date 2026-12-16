package com.kiktor.v2whitelist.handler

import android.content.Context
import com.tencent.mmkv.MMKV
import com.kiktor.v2whitelist.AppConfig
import com.kiktor.v2whitelist.AppConfig.PREF_IS_BOOTED
import com.kiktor.v2whitelist.AppConfig.PREF_ROUTING_RULESET
import com.kiktor.v2whitelist.core.domain.inspection.ServerFingerprint
import com.kiktor.v2whitelist.core.domain.inspection.ServerInspectionCachePolicy
import com.kiktor.v2whitelist.core.model.inspection.ScanSessionMeta
import com.kiktor.v2whitelist.core.model.inspection.ServerInspectionInfo
import com.kiktor.v2whitelist.dto.AssetUrlCache
import com.kiktor.v2whitelist.dto.AssetUrlItem
import com.kiktor.v2whitelist.dto.ProfileItem
import com.kiktor.v2whitelist.dto.RulesetItem
import com.kiktor.v2whitelist.dto.ServerAffiliationInfo
import com.kiktor.v2whitelist.dto.SubscriptionCache
import com.kiktor.v2whitelist.dto.SubscriptionItem
import com.kiktor.v2whitelist.dto.WebDavConfig
import com.kiktor.v2whitelist.util.JsonUtil
import com.kiktor.v2whitelist.util.Utils

object MmkvManager {

    //region private

    //private const val ID_PROFILE_CONFIG = "PROFILE_CONFIG"
    private const val ID_MAIN = "MAIN"
    private const val ID_PROFILE_FULL_CONFIG = "PROFILE_FULL_CONFIG"
    private const val ID_SERVER_RAW = "SERVER_RAW"
    private const val ID_SERVER_AFF = "SERVER_AFF"
    private const val ID_SERVER_INSPECTION = "SERVER_INSPECTION"
    private const val ID_SUB = "SUB"
    private const val ID_ASSET = "ASSET"
    private const val ID_SETTING = "SETTING"
    private const val KEY_SELECTED_SERVER = "SELECTED_SERVER"
    private const val KEY_ANG_CONFIGS = "ANG_CONFIGS"
    private const val KEY_SUB_IDS = "SUB_IDS"
    private const val KEY_WEBDAV_CONFIG = "WEBDAV_CONFIG"
    private const val KEY_FULL_SCAN_META = "FULL_SCAN_META"
    private const val KEY_LAST_REMOVED_DUPLICATES = "LAST_REMOVED_DUPLICATES"
    const val KEY_BATTERY_ASKED = "BATTERY_ASKED"

    //private val profileStorage by lazy { MMKV.mmkvWithID(ID_PROFILE_CONFIG, MMKV.MULTI_PROCESS_MODE) }
    private val ALL_STORAGE_IDS = listOf(
        ID_MAIN,
        ID_PROFILE_FULL_CONFIG,
        ID_SERVER_RAW,
        ID_SERVER_AFF,
        ID_SERVER_INSPECTION,
        ID_SUB,
        ID_ASSET,
        ID_SETTING
    )

    @Volatile
    private var cryptKey: String? = null

    private val serverListLock = Any()

    fun initializeEncryption(context: Context) {
        val key = MmkvKeyManager.getOrCreateCryptKey(context)
        if (key != null) {
            MmkvKeyManager.migratePlainStoragesIfNeeded(context, key, ALL_STORAGE_IDS)
            cryptKey = key
        }
    }

    private fun openStorage(id: String): MMKV =
        MMKV.mmkvWithID(id, MMKV.MULTI_PROCESS_MODE, cryptKey)

    private val mainStorage by lazy { openStorage(ID_MAIN) }
    private val profileFullStorage by lazy { openStorage(ID_PROFILE_FULL_CONFIG) }
    private val serverRawStorage by lazy { openStorage(ID_SERVER_RAW) }
    private val serverAffStorage by lazy { openStorage(ID_SERVER_AFF) }
    private val serverInspectionStorage by lazy { openStorage(ID_SERVER_INSPECTION) }
    private val subStorage by lazy { openStorage(ID_SUB) }
    private val assetStorage by lazy { openStorage(ID_ASSET) }
    private val settingsStorage by lazy { openStorage(ID_SETTING) }

    //endregion

    //region Server

    /**
     * Gets the selected server GUID.
     *
     * @return The selected server GUID.
     */
    fun getSelectServer(): String? {
        return mainStorage.decodeString(KEY_SELECTED_SERVER)
    }

    private const val KEY_RUNNING_SERVER_CONFIG = "KEY_RUNNING_SERVER_CONFIG"

    /**
     * Stores the configuration of the currently running server so that UI and QR codes
     * remain accessible even during subscription updates.
     */
    fun encodeRunningServerConfig(config: ProfileItem?) {
        if (config == null) {
            mainStorage.remove(KEY_RUNNING_SERVER_CONFIG)
        } else {
            mainStorage.encode(KEY_RUNNING_SERVER_CONFIG, JsonUtil.toJson(config))
        }
    }

    /**
     * Retrieves the configuration of the currently running server.
     */
    fun decodeRunningServerConfig(): ProfileItem? {
        val json = mainStorage.decodeString(KEY_RUNNING_SERVER_CONFIG)
        if (json.isNullOrBlank()) {
            return null
        }
        return try {
            JsonUtil.fromJson(json, ProfileItem::class.java)
        } catch (_: Exception) {
            null
        }
    }

    private const val KEY_CORE_DELAY_MS = "KEY_CORE_DELAY_MS"
    private const val KEY_CORE_DELAY_TS = "KEY_CORE_DELAY_TS"

    /**
     * Сохраняет результат последнего замера задержки из процесса демона.
     */
    fun encodeCoreDelayResult(delayMs: Long) {
        mainStorage.encode(KEY_CORE_DELAY_MS, delayMs)
        mainStorage.encode(KEY_CORE_DELAY_TS, System.currentTimeMillis())
    }

    /**
     * Возвращает пару (delayMs, timestampMs) последнего замера задержки из процесса демона.
     */
    fun decodeCoreDelayResult(): Pair<Long, Long> {
        val delay = mainStorage.decodeLong(KEY_CORE_DELAY_MS, -1L)
        val ts = mainStorage.decodeLong(KEY_CORE_DELAY_TS, 0L)
        return delay to ts
    }

    /**
     * Sets the selected server GUID.
     *
     * @param guid The server GUID.
     */
    fun setSelectServer(guid: String) {
        mainStorage.encode(KEY_SELECTED_SERVER, guid)
    }

    /**
     * Encodes the server list.
     *
     * @param serverList The list of server GUIDs.
     */
    fun encodeServerList(serverList: MutableList<String>) {
        synchronized(serverListLock) {
            mainStorage.encode(KEY_ANG_CONFIGS, JsonUtil.toJson(serverList))
        }
    }

    /**
     * Decodes the server list.
     *
     * @return The list of server GUIDs.
     */
    fun decodeServerList(): MutableList<String> {
        synchronized(serverListLock) {
            val json = mainStorage.decodeString(KEY_ANG_CONFIGS)
            return if (json.isNullOrBlank()) {
                mutableListOf()
            } else {
                JsonUtil.fromJson(json, Array<String>::class.java)?.toMutableList() ?: mutableListOf()
            }
        }
    }

    /**
     * Атомарно изменяет список GUID серверов под единой блокировкой, исключая гонки записи.
     */
    fun updateServerListAtomic(transform: (MutableList<String>) -> Unit) {
        synchronized(serverListLock) {
            val list = decodeServerList()
            transform(list)
            encodeServerList(list)
        }
    }

    /**
     * Decodes the server configuration.
     * Returns null if the entry is missing OR if JSON is corrupted.
     * In both cases the server is NOT automatically removed — caller decides.
     *
     * @param guid The server GUID.
     * @return The server configuration, or null if missing/corrupted.
     */
    fun decodeServerConfig(guid: String): ProfileItem? {
        if (guid.isBlank()) {
            return null
        }
        val json = profileFullStorage.decodeString(guid)
        if (json.isNullOrBlank()) {
            return null
        }
        return JsonUtil.fromJson(json, ProfileItem::class.java)
    }

    /**
     * Проверяет, существует ли запись о сервере в MMKV (не важно, валидный JSON или нет).
     * Используется чтобы отличить "нет записи" от "запись есть, но JSON повреждён".
     *
     * @param guid The server GUID.
     * @return true если запись присутствует в хранилище (даже если JSON битый).
     */
    private fun serverRawJsonExists(guid: String): Boolean {
        if (guid.isBlank()) return false
        val json = profileFullStorage.decodeString(guid)
        return !json.isNullOrBlank()
    }

//    fun decodeProfileConfig(guid: String): ProfileLiteItem? {
//        if (guid.isBlank()) {
//            return null
//        }
//        val json = profileStorage.decodeString(guid)
//        if (json.isNullOrBlank()) {
//            return null
//        }
//        return JsonUtil.fromJson(json, ProfileLiteItem::class.java)
//    }

    /**
     * Encodes the server configuration.
     *
     * @param guid The server GUID.
     * @param config The server configuration.
     * @return The server GUID.
     */
    fun encodeServerConfig(guid: String, config: ProfileItem): String {
        val key = guid.ifBlank { Utils.getUuid() }
        synchronized(serverListLock) {
            profileFullStorage.encode(key, JsonUtil.toJson(config))
            val serverList = decodeServerList()
            if (!serverList.contains(key)) {
                serverList.add(0, key)
                encodeServerList(serverList)
                if (getSelectServer().isNullOrBlank()) {
                    mainStorage.encode(KEY_SELECTED_SERVER, key)
                }
            }
        }
        return key
    }

    /**
     * Encodes multiple server configurations efficiently.
     *
     * @param configs The list of server configurations.
     * @return The list of generated GUIDs.
     */
    fun encodeServerConfigs(configs: List<ProfileItem>): List<String> {
        synchronized(serverListLock) {
            val serverList = decodeServerList()
            var changed = false
            val guids = mutableListOf<String>()

            for (config in configs) {
                val key = Utils.getUuid()
                profileFullStorage.encode(key, JsonUtil.toJson(config))
                guids.add(key)
            }

            // Reverse because each add(0) prepends, preserving original list order
            for (key in guids.reversed()) {
                if (!serverList.contains(key)) {
                    serverList.add(0, key)
                    changed = true
                    if (getSelectServer().isNullOrBlank()) {
                        mainStorage.encode(KEY_SELECTED_SERVER, key)
                    }
                }
            }

            if (changed) {
                encodeServerList(serverList)
            }

            return guids
        }
    }

    /**
     * Removes the server configuration.
     *
     * @param guid The server GUID.
     */
    fun removeServer(guid: String) {
        if (guid.isBlank()) {
            return
        }
        synchronized(serverListLock) {
            if (getSelectServer() == guid) {
                mainStorage.remove(KEY_SELECTED_SERVER)
            }
            val serverList = decodeServerList()
            serverList.remove(guid)
            encodeServerList(serverList)
            profileFullStorage.remove(guid)
            //profileStorage.remove(guid)
            serverAffStorage.remove(guid)
            serverInspectionStorage.remove(guid)
            removeVipServer(guid)
        }
    }

    /**
     * Removes duplicate servers based on address, port and remarks.
     *
     * ВАЖНО: серверы с повреждённым JSON (profile == null, но запись есть в MMKV)
     * НЕ удаляются — они просто пропускаются. Это защищает от потери серверов
     * при обрыве интернета/записи (MalformedJsonException).
     * Удаляются только GUID-ы у которых запись реально отсутствует в MMKV.
     *
     * @return The number of removed servers.
     */
    fun removeDuplicateServer(): Int = synchronized(serverListLock) {
        val serverList = decodeServerList()
        val uniqueServers = mutableSetOf<String>() // key = address:port:password
        val toDelete = mutableListOf<String>()
        var duplicateCount = 0
        val newList = ArrayList<String>(serverList.size)
        val decodedPairs = ArrayList<Pair<String, ProfileItem?>>(serverList.size)

        // 1. Декодируем каждый профиль один раз и сразу регистрируем личные (доверенные) серверы.
        for (guid in serverList) {
            val profile = decodeServerConfig(guid)
            decodedPairs.add(guid to profile)
            if (profile != null && com.kiktor.v2whitelist.core.model.PersonalServersConfig.isPersonalServer(profile.subscriptionId)) {
                val sniOrHost = profile.sni.orEmpty().ifEmpty { profile.host.orEmpty() }
                val key = "${profile.server}:${profile.serverPort}:${profile.password}:$sniOrHost"
                uniqueServers.add(key)
                newList.add(guid)
            }
        }

        // 2. Дедуплицируем остальные серверы (из сторонних/публичных подписок) по уже декодированным объектам
        for ((guid, profile) in decodedPairs) {
            if (profile == null) {
                // Различаем: JSON отсутствует VS JSON повреждён
                if (serverRawJsonExists(guid)) {
                    // Запись в MMKV есть, но JSON битый — СОХРАНЯЕМ сервер, не трогаем
                    android.util.Log.w(
                        com.kiktor.v2whitelist.AppConfig.TAG,
                        "removeDuplicateServer: GUID $guid — JSON повреждён, пропускаем (сервер сохранён)"
                    )
                    newList.add(guid)
                } else {
                    // Записи нет вообще — сиротский GUID, удаляем
                    android.util.Log.w(
                        com.kiktor.v2whitelist.AppConfig.TAG,
                        "removeDuplicateServer: GUID $guid — запись отсутствует в MMKV, удаляем"
                    )
                    toDelete.add(guid)
                }
                continue
            }

            // Личные серверы уже добавлены, пропускаем
            if (com.kiktor.v2whitelist.core.model.PersonalServersConfig.isPersonalServer(profile.subscriptionId)) {
                continue
            }

            // Уникальность определяем по техническим параметрам: Адрес + Порт + Пароль (ключ) + SNI/Host
            val sniOrHost = profile.sni.orEmpty().ifEmpty { profile.host.orEmpty() }
            val key = "${profile.server}:${profile.serverPort}:${profile.password}:$sniOrHost"
            if (uniqueServers.contains(key)) {
                toDelete.add(guid)
                duplicateCount++
            } else {
                uniqueServers.add(key)
                newList.add(guid)
            }
        }

        for (guid in toDelete) {
            profileFullStorage.remove(guid)
            serverRawStorage.remove(guid)
            serverAffStorage.remove(guid)
            serverInspectionStorage.remove(guid)
            removeVipServer(guid)
        }

        if (toDelete.isNotEmpty()) {
            encodeServerList(newList)
        }
        encodeLastRemovedDuplicatesCount(duplicateCount)

        toDelete.size
    }

    /**
     * Removes the server configurations via subscription ID.
     *
     * @param subid The subscription ID.
     */
    private fun findKeysForSubid(subid: String): Set<String> {
        val keysToRemove = mutableSetOf<String>()
        val targetIds = mutableSetOf(subid)
        if (subid.startsWith("custom_sub_")) {
            targetIds.add(subid.removePrefix("custom_sub_"))
        } else {
            targetIds.add("custom_sub_$subid")
        }

        profileFullStorage.allKeys()?.forEach { key ->
            val raw = profileFullStorage.decodeString(key) ?: return@forEach
            // Быстрый строковый отсев без полного JSON-парсинга для чужих подписок
            var maybeMatches = false
            for (tid in targetIds) {
                if (raw.contains(tid)) {
                    maybeMatches = true
                    break
                }
            }
            if (!maybeMatches) return@forEach

            val config = try {
                JsonUtil.fromJson(raw, ProfileItem::class.java)
            } catch (_: Exception) {
                null
            }
            if (config != null && targetIds.contains(config.subscriptionId)) {
                keysToRemove.add(key)
            }
        }
        return keysToRemove
    }

    private fun buildProfileIdentity(profile: ProfileItem): String {
        val hostOrSni = (profile.sni?.takeIf { it.isNotBlank() } ?: profile.host).orEmpty().trim().lowercase()
        val srv = profile.server.orEmpty().trim().lowercase()
        val pwd = profile.password.orEmpty().trim()
        return "${profile.configType.name}:$srv:${profile.serverPort.orEmpty().trim()}:$pwd:$hostOrSni"
    }

    /**
     * Атомарно заменяет серверы указанной подписки за одно чтение и одну запись serverList,
     * сохраняя прежние GUID для неизменившихся серверов (чтобы не сбрасывались selectedServerGuid / exitNodeServerGuid).
     */
    fun replaceSubConfigs(subid: String, configs: List<ProfileItem>): List<String> = synchronized(serverListLock) {
        val serverList = decodeServerList()
        var listChanged = false

        val keysToRemove = if (subid.isNotBlank()) findKeysForSubid(subid) else emptySet()
        val oldIdentityToGuid = HashMap<String, ArrayDeque<String>>()
        for (key in keysToRemove) {
            val oldProfile = decodeServerConfig(key) ?: continue
            oldIdentityToGuid.getOrPut(buildProfileIdentity(oldProfile)) { ArrayDeque() }.addLast(key)
        }

        val reusedGuids = HashSet<String>()
        val guids = ArrayList<String>(configs.size)
        for (config in configs) {
            val reused = oldIdentityToGuid[buildProfileIdentity(config)]?.removeFirstOrNull()
            val key = reused ?: Utils.getUuid()
            if (reused != null) {
                reusedGuids.add(reused)
            }
            profileFullStorage.encode(key, JsonUtil.toJson(config))
            guids.add(key)
        }

        val actuallyRemovedKeys = keysToRemove - reusedGuids
        if (actuallyRemovedKeys.isNotEmpty()) {
            val currentSelected = getSelectServer()
            val isServiceRunning = V2RayServiceManager.isRunning()

            for (key in actuallyRemovedKeys) {
                if (currentSelected == key) {
                    if (!isServiceRunning) {
                        mainStorage.remove(KEY_SELECTED_SERVER)
                        profileFullStorage.remove(key)
                        serverAffStorage.remove(key)
                        serverInspectionStorage.remove(key)
                    }
                } else {
                    profileFullStorage.remove(key)
                    serverAffStorage.remove(key)
                    serverInspectionStorage.remove(key)
                }
                removeVipServer(key)
            }
            if (serverList.removeAll(actuallyRemovedKeys)) {
                listChanged = true
            }
        }

        if (guids.isNotEmpty()) {
            val existingSet = serverList.toHashSet()
            val toPrepend = ArrayList<String>(guids.size)
            for (key in guids) {
                if (existingSet.add(key)) {
                    toPrepend.add(key)
                }
            }
            if (toPrepend.isNotEmpty()) {
                serverList.addAll(0, toPrepend)
                listChanged = true
                if (getSelectServer().isNullOrBlank()) {
                    mainStorage.encode(KEY_SELECTED_SERVER, serverList.first())
                }
            }
        }

        if (listChanged) {
            encodeServerList(serverList)
        }
        guids
    }

    fun removeServerViaSubid(subid: String) {
        if (subid.isBlank()) {
            return
        }
        synchronized(serverListLock) {
            val serverList = decodeServerList()
            var changed = false
            val keysToRemove = findKeysForSubid(subid)

            val currentSelected = getSelectServer()
            val isServiceRunning = V2RayServiceManager.isRunning()

            keysToRemove.forEach { key ->
                if (currentSelected == key) {
                    // Если сервис сейчас запущен и работает на этом сервере, не стираем его сразу из mainStorage
                    // и profileFullStorage, чтобы не сломать UI, показ QR-кода и проверку статуса.
                    if (!isServiceRunning) {
                        mainStorage.remove(KEY_SELECTED_SERVER)
                        profileFullStorage.remove(key)
                        serverAffStorage.remove(key)
                    }
                } else {
                    profileFullStorage.remove(key)
                    serverAffStorage.remove(key)
                }
                removeVipServer(key)
            }

            if (keysToRemove.isNotEmpty()) {
                if (serverList.removeAll(keysToRemove)) changed = true
            }

            if (changed) {
                encodeServerList(serverList)
                if (getSelectServer().isNullOrBlank() && serverList.isNotEmpty()) {
                    mainStorage.encode(KEY_SELECTED_SERVER, serverList.first())
                }
            }
        }
    }

    /**
     * Decodes the server affiliation information.
     *
     * @param guid The server GUID.
     * @return The server affiliation information.
     */
    fun decodeServerAffiliationInfo(guid: String): ServerAffiliationInfo? {
        if (guid.isBlank()) {
            return null
        }
        val json = serverAffStorage.decodeString(guid)
        if (json.isNullOrBlank()) {
            return null
        }
        return JsonUtil.fromJson(json, ServerAffiliationInfo::class.java)
    }

    /**
     * Encodes the server test delay in milliseconds.
     *
     * @param guid The server GUID.
     * @param testResult The test delay in milliseconds.
     */
    fun encodeServerTestDelayMillis(guid: String, testResult: Long) {
        if (guid.isBlank()) {
            return
        }
        val aff = decodeServerAffiliationInfo(guid) ?: ServerAffiliationInfo()
        aff.testDelayMillis = testResult
        serverAffStorage.encode(guid, JsonUtil.toJson(aff))
    }

    /**
     * Clears all test delay results.
     *
     * @param keys The list of server GUIDs.
     */
    fun clearAllTestDelayResults(keys: List<String>?) {
        keys?.forEach { key ->
            decodeServerAffiliationInfo(key)?.let { aff ->
                aff.testDelayMillis = 0
                serverAffStorage.encode(key, JsonUtil.toJson(aff))
            }
        }
    }

    fun encodeServerInspectionByKey(cacheKey: String, info: ServerInspectionInfo) {
        if (cacheKey.isBlank()) return
        serverInspectionStorage.encode(cacheKey, ServerInspectionInfo.toJson(info))
    }

    fun encodeServerInspection(guid: String, info: ServerInspectionInfo) {
        if (guid.isBlank()) return
        val cacheKey = decodeServerConfig(guid)?.let { ServerFingerprint.compute(it) } ?: guid
        serverInspectionStorage.encode(cacheKey, ServerInspectionInfo.toJson(info))
    }

    fun decodeServerInspection(guid: String): ServerInspectionInfo? {
        if (guid.isBlank()) return null
        val nowMs = System.currentTimeMillis()
        val fpKey = decodeServerConfig(guid)?.let { ServerFingerprint.compute(it) }
        val info = (if (!fpKey.isNullOrBlank()) {
            ServerInspectionInfo.fromJson(serverInspectionStorage.decodeString(fpKey))
        } else null) ?: ServerInspectionInfo.fromJson(serverInspectionStorage.decodeString(guid))
        return info?.takeUnless { ServerInspectionCachePolicy.isExpired(it.testedAtMs, nowMs) }
    }

    fun decodeAllServerInspections(): Map<String, ServerInspectionInfo> {
        return decodeAllServerInspectionsPruned()
    }

    fun decodeAllServerInspectionsPruned(nowMs: Long = System.currentTimeMillis()): Map<String, ServerInspectionInfo> {
        val keys = serverInspectionStorage.allKeys() ?: return emptyMap()
        val result = LinkedHashMap<String, ServerInspectionInfo>(keys.size)
        for (key in keys) {
            val info = ServerInspectionInfo.fromJson(serverInspectionStorage.decodeString(key))
            if (info == null || ServerInspectionCachePolicy.isExpired(info.testedAtMs, nowMs)) {
                serverInspectionStorage.remove(key)
            } else {
                result[key] = info
            }
        }
        return result
    }

    fun removeServerInspection(guid: String) {
        if (guid.isBlank()) return
        decodeServerConfig(guid)?.let { serverInspectionStorage.remove(ServerFingerprint.compute(it)) }
        serverInspectionStorage.remove(guid)
    }

    fun removeServerInspectionByKeys(keys: Collection<String>) {
        for (key in keys) {
            if (key.isNotBlank()) {
                serverInspectionStorage.remove(key)
            }
        }
    }

    fun clearAllServerInspections() {
        serverInspectionStorage.clearAll()
    }

    fun encodeFullScanMeta(meta: ScanSessionMeta) {
        mainStorage.encode(KEY_FULL_SCAN_META, ScanSessionMeta.toJson(meta))
    }

    fun decodeFullScanMeta(): ScanSessionMeta? {
        return ScanSessionMeta.fromJson(mainStorage.decodeString(KEY_FULL_SCAN_META))
    }

    fun encodeLastRemovedDuplicatesCount(count: Int) {
        mainStorage.encode(KEY_LAST_REMOVED_DUPLICATES, count.coerceAtLeast(0))
    }

    fun decodeLastRemovedDuplicatesCount(): Int {
        return mainStorage.decodeInt(KEY_LAST_REMOVED_DUPLICATES, 0).coerceAtLeast(0)
    }

    /**
     * Removes all server configurations.
     *
     * @return The number of server configurations removed.
     */
    fun removeAllServer(): Int = synchronized(serverListLock) {
        val count = profileFullStorage.allKeys()?.count() ?: 0
        mainStorage.clearAll()
        profileFullStorage.clearAll()
        //profileStorage.clearAll()
        serverAffStorage.clearAll()
        serverInspectionStorage.clearAll()
        clearVipCache()
        count
    }

    /**
     * Removes invalid server configurations.
     *
     * @param guid The server GUID.
     * @return The number of server configurations removed.
     */
    fun removeInvalidServer(guid: String): Int = synchronized(serverListLock) {
        var count = 0
        if (guid.isNotEmpty()) {
            val profile = decodeServerConfig(guid)
            if (profile != null && com.kiktor.v2whitelist.core.model.PersonalServersConfig.isPersonalServer(profile.subscriptionId)) {
                return@synchronized 0 // Защита: личные/доверенные серверы пользователя никогда не удаляются как нерабочие!
            }
            decodeServerAffiliationInfo(guid)?.let { aff ->
                if (aff.testDelayMillis < 0L) {
                    removeServer(guid)
                    count++
                }
            }
        } else {
            serverAffStorage.allKeys()?.forEach { key ->
                val profile = decodeServerConfig(key)
                if (profile == null || !com.kiktor.v2whitelist.core.model.PersonalServersConfig.isPersonalServer(profile.subscriptionId)) {
                    decodeServerAffiliationInfo(key)?.let { aff ->
                        if (aff.testDelayMillis < 0L) {
                            removeServer(key)
                            count++
                        }
                    }
                }
            }
        }
        count
    }

    /**
     * Encodes the raw server configuration.
     *
     * @param guid The server GUID.
     * @param config The raw server configuration.
     */
    fun encodeServerRaw(guid: String, config: String) {
        serverRawStorage.encode(guid, config)
    }

    /**
     * Decodes the raw server configuration.
     *
     * @param guid The server GUID.
     * @return The raw server configuration.
     */
    fun decodeServerRaw(guid: String): String? {
        return serverRawStorage.decodeString(guid)
    }

    //endregion

    //region Subscriptions

    /**
     * Initializes the subscription list.
     */
    private fun initSubsList() {
        val subsList = decodeSubsList()
        if (subsList.isNotEmpty()) {
            return
        }
        subStorage.allKeys()?.forEach { key ->
            subsList.add(key)
        }
        encodeSubsList(subsList)
    }

    /**
     * Decodes the subscriptions.
     *
     * @return The list of subscriptions.
     */
    fun decodeSubscriptions(): List<SubscriptionCache> {
        initSubsList()

        val subscriptions = mutableListOf<SubscriptionCache>()
        decodeSubsList().forEach { key ->
            val json = subStorage.decodeString(key)
            if (!json.isNullOrBlank()) {
                val item = JsonUtil.fromJson(json, SubscriptionItem::class.java)?: SubscriptionItem()
                subscriptions.add(SubscriptionCache(key, item))
            }
        }
        return subscriptions
    }

    fun getSubConcurrency(): Int {
        return decodeSettingsString(AppConfig.PREF_SUB_CONCURRENCY, "15")?.toIntOrNull()?.coerceIn(1, 20) ?: 15
    }

    /**
     * Removes the subscription.
     *
     * @param subid The subscription ID.
     */
    fun removeSubscription(subid: String) {
        subStorage.remove(subid)
        val subsList = decodeSubsList()
        subsList.remove(subid)
        encodeSubsList(subsList)

        removeServerViaSubid(subid)
    }

    /**
     * Encodes the subscription.
     *
     * @param guid The subscription GUID.
     * @param subItem The subscription item.
     */
    fun encodeSubscription(guid: String, subItem: SubscriptionItem) {
        val key = guid.ifBlank { Utils.getUuid() }
        subStorage.encode(key, JsonUtil.toJson(subItem))

        val subsList = decodeSubsList()
        if (!subsList.contains(key)) {
            subsList.add(key)
            encodeSubsList(subsList)
        }
    }

    /**
     * Decodes the subscription.
     *
     * @param subscriptionId The subscription ID.
     * @return The subscription item.
     */
    fun decodeSubscription(subscriptionId: String): SubscriptionItem? {
        val json = subStorage.decodeString(subscriptionId) ?: return null
        return JsonUtil.fromJson(json, SubscriptionItem::class.java)
    }

    /**
     * Encodes the subscription list.
     *
     * @param subsList The list of subscription IDs.
     */
    fun encodeSubsList(subsList: MutableList<String>) {
        mainStorage.encode(KEY_SUB_IDS, JsonUtil.toJson(subsList))
    }

    /**
     * Decodes the subscription list.
     *
     * @return The list of subscription IDs.
     */
    fun decodeSubsList(): MutableList<String> {
        val json = mainStorage.decodeString(KEY_SUB_IDS)
        return if (json.isNullOrBlank()) {
            mutableListOf()
        } else {
            JsonUtil.fromJson(json, Array<String>::class.java)?.toMutableList()?: mutableListOf()
        }
    }

    //endregion

    //region Asset

    /**
     * Decodes the asset URLs.
     *
     * @return The list of asset URLs.
     */
    fun decodeAssetUrls(): List<AssetUrlCache> {
        val assetUrlItems = mutableListOf<AssetUrlCache>()
        assetStorage.allKeys()?.forEach { key ->
            val json = assetStorage.decodeString(key)
            if (!json.isNullOrBlank()) {
                val item = JsonUtil.fromJson(json, AssetUrlItem::class.java)?: AssetUrlItem()
                assetUrlItems.add(AssetUrlCache(key, item))
            }
        }
        return assetUrlItems.sortedBy { it.assetUrl.addedTime }
    }

    /**
     * Removes the asset URL.
     *
     * @param assetid The asset ID.
     */
    fun removeAssetUrl(assetid: String) {
        assetStorage.remove(assetid)
    }

    /**
     * Encodes the asset.
     *
     * @param assetid The asset ID.
     * @param assetItem The asset item.
     */
    fun encodeAsset(assetid: String, assetItem: AssetUrlItem) {
        val key = assetid.ifBlank { Utils.getUuid() }
        assetStorage.encode(key, JsonUtil.toJson(assetItem))
    }

    /**
     * Decodes the asset.
     *
     * @param assetid The asset ID.
     * @return The asset item.
     */
    fun decodeAsset(assetid: String): AssetUrlItem? {
        val json = assetStorage.decodeString(assetid) ?: return null
        return JsonUtil.fromJson(json, AssetUrlItem::class.java)
    }

    //endregion

    //region Routing

    /**
     * Decodes the routing rulesets.
     *
     * @return The list of routing rulesets.
     */
    fun decodeRoutingRulesets(): MutableList<RulesetItem>? {
        val ruleset = settingsStorage.decodeString(PREF_ROUTING_RULESET)
        if (ruleset.isNullOrEmpty()) return null
        return JsonUtil.fromJson(ruleset, Array<RulesetItem>::class.java)?.toMutableList()?: mutableListOf()
    }

    /**
     * Encodes the routing rulesets.
     *
     * @param rulesetList The list of routing rulesets.
     */
    fun encodeRoutingRulesets(rulesetList: MutableList<RulesetItem>?) {
        if (rulesetList.isNullOrEmpty())
            encodeSettings(PREF_ROUTING_RULESET, "")
        else
            encodeSettings(PREF_ROUTING_RULESET, JsonUtil.toJson(rulesetList))
    }

    //endregion

    //region settings
    /**
     * Encodes the settings.
     *
     * @param key The settings key.
     * @param value The settings value.
     * @return Whether the encoding was successful.
     */
    fun encodeSettings(key: String, value: String?): Boolean {
        return settingsStorage.encode(key, value)
    }

    fun containsSettings(key: String): Boolean {
        return settingsStorage.containsKey(key)
    }

    fun removeSettings(key: String) {
        settingsStorage.remove(key)
    }

    /**
     * Encodes the settings.
     *
     * @param key The settings key.
     * @param value The settings value.
     * @return Whether the encoding was successful.
     */
    fun encodeSettings(key: String, value: Int): Boolean {
        return settingsStorage.encode(key, value)
    }

    /**
     * Encodes the settings.
     *
     * @param key The settings key.
     * @param value The settings value.
     * @return Whether the encoding was successful.
     */
    fun encodeSettings(key: String, value: Long): Boolean {
        return settingsStorage.encode(key, value)
    }

    /**
     * Encodes the settings.
     *
     * @param key The settings key.
     * @param value The settings value.
     * @return Whether the encoding was successful.
     */
    fun encodeSettings(key: String, value: Float): Boolean {
        return settingsStorage.encode(key, value)
    }

    /**
     * Encodes the settings.
     *
     * @param key The settings key.
     * @param value The settings value.
     * @return Whether the encoding was successful.
     */
    fun encodeSettings(key: String, value: Boolean): Boolean {
        return settingsStorage.encode(key, value)
    }

    /**
     * Encodes the settings.
     *
     * @param key The settings key.
     * @param value The settings value.
     * @return Whether the encoding was successful.
     */
    fun encodeSettings(key: String, value: MutableSet<String>): Boolean {
        return settingsStorage.encode(key, value)
    }

    /**
     * Decodes the settings string.
     *
     * @param key The settings key.
     * @return The settings value.
     */
    fun decodeSettingsString(key: String): String? {
        val str = settingsStorage.decodeString(key)
        if (str != null) return str
        // Fallback / self-heal для ключей, которые могли быть ошибочно записаны как float/int
        val floatVal = settingsStorage.decodeFloat(key, Float.NaN)
        if (!floatVal.isNaN()) {
            val formatted = if (floatVal % 1.0f == 0.0f) floatVal.toLong().toString() else floatVal.toString()
            settingsStorage.encode(key, formatted)
            return formatted
        }
        val intVal = settingsStorage.decodeInt(key, Int.MIN_VALUE)
        if (intVal != Int.MIN_VALUE) {
            val formatted = intVal.toString()
            settingsStorage.encode(key, formatted)
            return formatted
        }
        return null
    }

    /**
     * Decodes the settings string.
     *
     * @param key The settings key.
     * @param defaultValue The default value.
     * @return The settings value.
     */
    fun decodeSettingsString(key: String, defaultValue: String?): String? {
        return decodeSettingsString(key) ?: defaultValue
    }

    /**
     * Decodes the settings integer.
     *
     * @param key The settings key.
     * @param defaultValue The default value.
     * @return The settings value.
     */
    fun decodeSettingsInt(key: String, defaultValue: Int): Int {
        return settingsStorage.decodeInt(key, defaultValue)
    }

    /**
     * Decodes the settings long.
     *
     * @param key The settings key.
     * @param defaultValue The default value.
     * @return The settings value.
     */
    fun decodeSettingsLong(key: String, defaultValue: Long): Long {
        return settingsStorage.decodeLong(key, defaultValue)
    }

    /**
     * Decodes the settings float.
     *
     * @param key The settings key.
     * @param defaultValue The default value.
     * @return The settings value.
     */
    fun decodeSettingsFloat(key: String, defaultValue: Float): Float {
        return settingsStorage.decodeFloat(key, defaultValue)
    }

    /**
     * Decodes the settings boolean.
     *
     * @param key The settings key.
     * @return The settings value.
     */
    fun decodeSettingsBool(key: String): Boolean {
        return settingsStorage.decodeBool(key, false)
    }

    /**
     * Decodes the settings boolean.
     *
     * @param key The settings key.
     * @param defaultValue The default value.
     * @return The settings value.
     */
    fun decodeSettingsBool(key: String, defaultValue: Boolean): Boolean {
        return settingsStorage.decodeBool(key, defaultValue)
    }

    /**
     * Decodes the settings string set.
     *
     * @param key The settings key.
     * @return The settings value.
     */
    fun decodeSettingsStringSet(key: String): MutableSet<String>? {
        return settingsStorage.decodeStringSet(key)
    }

    private val BOOLEAN_SETTINGS_KEYS: Set<String> = setOf(
        AppConfig.PREF_SNIFFING_ENABLED,
        AppConfig.PREF_ROUTE_ONLY_ENABLED,
        AppConfig.PREF_PER_APP_PROXY,
        AppConfig.PREF_BYPASS_RU_APPS,
        AppConfig.PREF_BYPASS_APPS,
        AppConfig.PREF_LOCAL_DNS_ENABLED,
        AppConfig.PREF_FAKE_DNS_ENABLED,
        AppConfig.PREF_APPEND_HTTP_PROXY,
        AppConfig.PREF_MUX_ENABLED,
        AppConfig.PREF_FRAGMENT_ENABLED,
        AppConfig.SUBSCRIPTION_AUTO_UPDATE,
        AppConfig.PREF_AUTO_FAILOVER,
        AppConfig.PREF_SPEED_ENABLED,
        AppConfig.PREF_CONFIRM_REMOVE,
        AppConfig.PREF_START_SCAN_IMMEDIATE,
        AppConfig.PREF_DOUBLE_COLUMN_DISPLAY,
        AppConfig.PREF_PREFER_IPV6,
        AppConfig.PREF_EXTERNAL_CONTROL_ENABLED,
        AppConfig.PREF_PROXY_SHARING,
        AppConfig.PREF_HIDE_TUNNEL,
        AppConfig.PREF_ALLOW_INSECURE,
        AppConfig.PREF_IS_BOOTED,
        AppConfig.PREF_AUTO_CHECK_UPDATE,
        AppConfig.PREF_CHECK_UPDATE_PRE_RELEASE,
        AppConfig.PREF_USE_HEV_TUNNEL,
        AppConfig.PREF_AUTO_REMOVE_INVALID_AFTER_TEST,
        AppConfig.PREF_AUTO_SORT_AFTER_TEST,
        AppConfig.PREF_PROFILE_CHECK_ENABLED,
        AppConfig.PREF_PROFILE_SPEED_CHECK_ENABLED,
        AppConfig.PREF_CUSTOM_ENDPOINT_ENABLED,
        AppConfig.PREF_ENDPOINT_E2E_CHECK_ENABLED,
        AppConfig.PREF_DOMAIN_SPLIT_TUNNELING_ENABLED,
        AppConfig.PREF_DOMAIN_WHITELIST_MODE,
        AppConfig.PREF_USE_BUILTIN_SUB,
        AppConfig.PREF_IS_PAUSED,
        AppConfig.PREF_V2W_CORE_ENABLED,
        AppConfig.PREF_V2W_FULL_VERIFY_MODE,
        AppConfig.PREF_V2W_CORE_FALLBACK,
        AppConfig.PREF_V2W_CORE_MIGRATION_V1,
        AppConfig.PREF_AMOLED_BLACK,
        AppConfig.PREF_PREMIUM_GRADIENTS,
        AppConfig.PREF_PREMIUM_GLASS,
        AppConfig.PREF_PREMIUM_ANIMATIONS,
        AppConfig.PREF_PREMIUM_PULSE,
        AppConfig.PREF_PREMIUM_HAPTIC,
        AppConfig.PREF_FILTER_INSECURE_PROFILES,
        AppConfig.PREF_SERVICE_CHECK_ENABLED,
        AppConfig.PREF_SMART_FAILOVER_ENABLED,
        AppConfig.PREF_NETWORK_CHECK_ENABLED,
        AppConfig.PREF_UPDATE_SUB_ONLY_VIA_VPN,
        AppConfig.PREF_UPDATE_VIA_YANDEX_ON_BS,
        "pref_defaults_added_v1",
        "hysteria2_pin_sha256_migrated",
        "speed_check_timeout_3s_migrated",
        KEY_BATTERY_ASKED
    )

    private val INT_SETTINGS_KEYS: Set<String> = setOf(
        AppConfig.PREF_WARP_COOLDOWN_STEP,
        AppConfig.PREF_WARP_AWG_JC,
        AppConfig.PREF_WARP_AWG_JMIN,
        AppConfig.PREF_WARP_AWG_JMAX
    )

    private val LONG_SETTINGS_KEYS: Set<String> = setOf(
        AppConfig.PREF_WARP_COOLDOWN_UNTIL,
        AppConfig.PREF_LAST_CONNECT_TIME
    )

    private val FLOAT_SETTINGS_KEYS: Set<String> = emptySet()

    private val STRING_SET_SETTINGS_KEYS: Set<String> = setOf(
        AppConfig.PREF_PER_APP_PROXY_SET,
        AppConfig.PREF_LOCATION_FILTER_SET
    )

    /**
     * Сбрасывает in-memory кэш всех MMKV хранилищ для повторного чтения с диска
     * после восстановления бэкапа из внешних файлов.
     */
    fun reloadAll() {
        mainStorage.clearMemoryCache()
        profileFullStorage.clearMemoryCache()
        serverRawStorage.clearMemoryCache()
        serverAffStorage.clearMemoryCache()
        serverInspectionStorage.clearMemoryCache()
        subStorage.clearMemoryCache()
        assetStorage.clearMemoryCache()
        settingsStorage.clearMemoryCache()
    }

    /**
     * Gets all settings as a map.
     */
    fun getAllSettings(): Map<String, Any> {
        val keys = settingsStorage.allKeys() ?: return emptyMap()
        val result = LinkedHashMap<String, Any>()
        for (key in keys) {
            when {
                STRING_SET_SETTINGS_KEYS.contains(key) -> {
                    settingsStorage.decodeStringSet(key)?.let {
                        result[key] = it
                    }
                }
                BOOLEAN_SETTINGS_KEYS.contains(key) -> {
                    result[key] = settingsStorage.decodeBool(key)
                }
                INT_SETTINGS_KEYS.contains(key) -> {
                    result[key] = settingsStorage.decodeInt(key)
                }
                LONG_SETTINGS_KEYS.contains(key) -> {
                    result[key] = settingsStorage.decodeLong(key)
                }
                FLOAT_SETTINGS_KEYS.contains(key) -> {
                    result[key] = settingsStorage.decodeFloat(key)
                }
                else -> {
                    val str = decodeSettingsString(key)
                    if (str != null) {
                        result[key] = str
                    } else {
                        // Попытка извлечь число или fallback на boolean
                        val intVal = settingsStorage.decodeInt(key, Int.MIN_VALUE)
                        if (intVal != Int.MIN_VALUE) {
                            result[key] = intVal
                        } else {
                            result[key] = settingsStorage.decodeBool(key)
                        }
                    }
                }
            }
        }
        return result
    }

    /**
     * Imports a map of settings.
     */
    fun importSettings(settings: Map<String, *>) {
        for ((key, value) in settings) {
            if (value == null) continue
            when {
                BOOLEAN_SETTINGS_KEYS.contains(key) -> {
                    val boolVal = when (value) {
                        is Boolean -> value
                        is String -> value.toBoolean()
                        is Number -> value.toInt() != 0
                        else -> false
                    }
                    encodeSettings(key, boolVal)
                }
                INT_SETTINGS_KEYS.contains(key) -> {
                    val intVal = when (value) {
                        is Number -> value.toInt()
                        is String -> value.toIntOrNull() ?: 0
                        else -> 0
                    }
                    encodeSettings(key, intVal)
                }
                LONG_SETTINGS_KEYS.contains(key) -> {
                    val longVal = when (value) {
                        is Number -> value.toLong()
                        is String -> value.toLongOrNull() ?: 0L
                        else -> 0L
                    }
                    encodeSettings(key, longVal)
                }
                FLOAT_SETTINGS_KEYS.contains(key) -> {
                    val floatVal = when (value) {
                        is Number -> value.toFloat()
                        is String -> value.toFloatOrNull() ?: 0f
                        else -> 0f
                    }
                    encodeSettings(key, floatVal)
                }
                STRING_SET_SETTINGS_KEYS.contains(key) -> {
                    if (value is Collection<*>) {
                        val set = value.mapNotNull { it?.toString() }.toMutableSet()
                        encodeSettings(key, set)
                    }
                }
                else -> {
                    // Все остальные параметры в MMKV сохраняются как String (в т.ч. EditTextPreference, ListPreference)
                    when (value) {
                        is String -> encodeSettings(key, value)
                        is Boolean -> {
                            val strVal = when (key) {
                                AppConfig.PREF_VPN_BYPASS_LAN -> if (value) "1" else "0"
                                AppConfig.PREF_MUX_XUDP_QUIC -> if (value) "allow" else "reject"
                                else -> value.toString()
                            }
                            encodeSettings(key, strVal)
                        }
                        is Double -> {
                            val strVal = if (value % 1.0 == 0.0) {
                                value.toLong().toString()
                            } else {
                                value.toString()
                            }
                            encodeSettings(key, strVal)
                        }
                        is Float -> {
                            val strVal = if (value % 1.0f == 0.0f) {
                                value.toLong().toString()
                            } else {
                                value.toString()
                            }
                            encodeSettings(key, strVal)
                        }
                        is Number -> encodeSettings(key, value.toLong().toString())
                        is Collection<*> -> {
                            val set = value.mapNotNull { it?.toString() }.toMutableSet()
                            encodeSettings(key, set)
                        }
                    }
                }
            }
        }
    }

    /**
     * Encodes the start on boot setting.
     *
     * @param startOnBoot Whether to start on boot.
     */
    fun encodeStartOnBoot(startOnBoot: Boolean) {
        encodeSettings(PREF_IS_BOOTED, startOnBoot)
    }

    /**
     * Decodes the start on boot setting.
     *
     * @return Whether to start on boot.
     */
    fun decodeStartOnBoot(): Boolean {
        return decodeSettingsBool(PREF_IS_BOOTED, false)
    }

    fun isV2wCoreEnabled(): Boolean {
        return decodeSettingsBool(AppConfig.PREF_V2W_CORE_ENABLED, true)
    }

    fun isV2wFallbackEnabled(): Boolean {
        return decodeSettingsBool(AppConfig.PREF_V2W_CORE_FALLBACK, true)
    }

    fun getV2wCoreConcurrency(): Int {
        val concStr = decodeSettingsString(AppConfig.PREF_V2W_CORE_CONCURRENCY, "35")
        return concStr?.toIntOrNull()?.coerceIn(1, 200) ?: 35
    }

    fun getV2wTcpConcurrency(): Int {
        val concStr = decodeSettingsString(AppConfig.PREF_V2W_TCP_CONCURRENCY, "100")
        return concStr?.toIntOrNull()?.coerceIn(1, 200) ?: 100
    }

    fun isV2wFullVerifyMode(): Boolean {
        return decodeSettingsBool(AppConfig.PREF_V2W_FULL_VERIFY_MODE, true)
    }

    //endregion

    //region Last Server Cache

    /**
     * Сохраняет GUID последнего успешно подключённого сервера
     * и текущий timestamp (момент включения VPN).
     */
    fun saveLastConnectedServer(guid: String) {
        settingsStorage.encode(com.kiktor.v2whitelist.AppConfig.PREF_LAST_CONNECTED_SERVER, guid)
        settingsStorage.encode(com.kiktor.v2whitelist.AppConfig.PREF_LAST_CONNECT_TIME, System.currentTimeMillis())
    }

    /**
     * Возвращает GUID кэшированного сервера, если он ещё валиден
     * (с момента последнего включения VPN прошло меньше LAST_SERVER_CACHE_TTL_MS),
     * И если этот сервер всё ещё существует в списке.
     * Иначе возвращает null — нужен полный SmartConnect.
     */
    fun getValidLastServer(): String? {
        val guid = settingsStorage.decodeString(com.kiktor.v2whitelist.AppConfig.PREF_LAST_CONNECTED_SERVER)
        if (guid.isNullOrBlank()) return null

        val savedTime = settingsStorage.decodeLong(com.kiktor.v2whitelist.AppConfig.PREF_LAST_CONNECT_TIME, 0L)
        val elapsed = System.currentTimeMillis() - savedTime
        if (elapsed > com.kiktor.v2whitelist.AppConfig.LAST_SERVER_CACHE_TTL_MS) {
            android.util.Log.i(
                com.kiktor.v2whitelist.AppConfig.TAG,
                "LastServerCache: кэш устарел (${elapsed / 1000 / 60} мин), нужен SmartConnect"
            )
            return null
        }

        // Проверяем, что сервер ещё существует
        val profile = decodeServerConfig(guid)
        if (profile == null) {
            android.util.Log.w(com.kiktor.v2whitelist.AppConfig.TAG, "LastServerCache: сервер $guid не найден, кэш невалиден")
            return null
        }

        android.util.Log.i(
            com.kiktor.v2whitelist.AppConfig.TAG,
            "LastServerCache: кэш валиден (${elapsed / 1000}с назад) → ${profile.remarks}"
        )
        return guid
    }

    /**
     * Сбрасывает кэш последнего сервера (например, при обновлении подписки).
     */
    fun clearLastConnectedServer() {
        settingsStorage.remove(com.kiktor.v2whitelist.AppConfig.PREF_LAST_CONNECTED_SERVER)
        settingsStorage.remove(com.kiktor.v2whitelist.AppConfig.PREF_LAST_CONNECT_TIME)
    }

    /**
     * Возвращает список VIP-серверов (кэш проверенных серверов, до 5 штук).
     */
    fun getVipCache(): MutableList<String> {
        val str = settingsStorage.decodeString(com.kiktor.v2whitelist.AppConfig.PREF_VIP_CACHE)
        if (str.isNullOrBlank()) return mutableListOf()
        
        // Backward compatibility for old JSON format
        val rawList = if (str.startsWith("[")) {
            try {
                val type = object : com.google.gson.reflect.TypeToken<MutableList<String>>() {}.type
                com.google.gson.Gson().fromJson<MutableList<String>>(str, type) ?: mutableListOf()
            } catch (e: Exception) {
                mutableListOf()
            }
        } else {
            str.split(",").filter { it.isNotBlank() }.toMutableList()
        }

        val validList = rawList.filter { decodeServerConfig(it) != null }.toMutableList()
        if (validList.size != rawList.size) {
            if (validList.isEmpty()) {
                clearVipCache()
            } else {
                settingsStorage.encode(com.kiktor.v2whitelist.AppConfig.PREF_VIP_CACHE, validList.joinToString(","))
            }
        }
        return validList
    }

    /**
     * Добавляет сервер в VIP-кэш (в начало, LRU).
     * Если превышает 5, удаляет самые старые.
     */
    fun getVipCacheLimit(): Int {
        val defaultLimit = 5
        val limitStr = decodeSettingsString("pref_vip_cache_limit")
        return limitStr?.toIntOrNull() ?: defaultLimit
    }

    fun addVipServer(guid: String) {
        if (guid.isBlank()) return
        val cache = getVipCache()
        // Удаляем если уже есть, чтобы переместить в начало
        cache.remove(guid)
        cache.add(0, guid)
        
        val limit = getVipCacheLimit()
        while (cache.size > limit) {
            cache.removeAt(cache.size - 1)
        }
        settingsStorage.encode(com.kiktor.v2whitelist.AppConfig.PREF_VIP_CACHE, cache.joinToString(","))
    }

    /**
     * Удаляет сервер из VIP-кэша.
     */
    fun removeVipServer(guid: String) {
        if (guid.isBlank()) return
        val cache = getVipCache()
        if (cache.remove(guid)) {
            settingsStorage.encode(com.kiktor.v2whitelist.AppConfig.PREF_VIP_CACHE, cache.joinToString(","))
        }
    }

    /**
     * Очищает весь VIP-кэш.
     */
    fun clearVipCache() {
        settingsStorage.remove(com.kiktor.v2whitelist.AppConfig.PREF_VIP_CACHE)
    }

    /**
     * Полностью заменяет VIP-кэш на новый список GUID-ов.
     * Используется для ремаппинга после обновления подписок,
     * когда старые GUID-ы умирают и заменяются новыми.
     */
    fun replaceVipCache(guids: List<String>) {
        if (guids.isEmpty()) {
            clearVipCache()
            return
        }
        val limit = getVipCacheLimit()
        val trimmed = guids.take(limit)
        settingsStorage.encode(com.kiktor.v2whitelist.AppConfig.PREF_VIP_CACHE, trimmed.joinToString(","))
    }

    /**
     * Обновляет GUID в LastServerCache БЕЗ сброса timestamp.
     * Нужно после обновления подписок: сервер тот же, но GUID новый.
     */
    fun remapLastConnectedServer(newGuid: String) {
        settingsStorage.encode(com.kiktor.v2whitelist.AppConfig.PREF_LAST_CONNECTED_SERVER, newGuid)
        // НЕ трогаем PREF_LAST_CONNECT_TIME — таймстамп от реального подключения
    }

    //endregion

    //region WebDAV

    /**
     * Encodes the WebDAV config as JSON into storage.
     */
    fun encodeWebDavConfig(config: WebDavConfig): Boolean {
        return mainStorage.encode(KEY_WEBDAV_CONFIG, JsonUtil.toJson(config))
    }

    /**
     * Decodes the WebDAV config from storage.
     */
    fun decodeWebDavConfig(): WebDavConfig? {
        val json = mainStorage.decodeString(KEY_WEBDAV_CONFIG) ?: return null
        return JsonUtil.fromJson(json, WebDavConfig::class.java)
    }

    //endregion

    fun setBatteryOptimizationAsked(asked: Boolean) {
        settingsStorage.encode(KEY_BATTERY_ASKED, asked)
    }

    fun getBatteryOptimizationAsked(): Boolean {
        return settingsStorage.decodeBool(KEY_BATTERY_ASKED, false)
    }

    fun getOrCreateDeviceHwid(): String {
        val existing = decodeSettingsString(AppConfig.PREF_DEVICE_HWID)
        if (com.kiktor.v2whitelist.core.subscription.network.HwidSupport.isValidHwid(existing)) {
            return existing!!.trim().lowercase()
        }
        return regenerateDeviceHwid()
    }

    fun regenerateDeviceHwid(): String {
        val bytes = ByteArray(16)
        java.security.SecureRandom().nextBytes(bytes)
        val generated = com.kiktor.v2whitelist.core.subscription.network.HwidSupport.generateHwid(bytes)
        encodeSettings(AppConfig.PREF_DEVICE_HWID, generated)
        return generated
    }

    fun getDeviceHwidInfo(): com.kiktor.v2whitelist.core.subscription.network.DeviceHwidInfo {
        val model = "${android.os.Build.MANUFACTURER.orEmpty()} ${android.os.Build.MODEL.orEmpty()}".trim()
        return com.kiktor.v2whitelist.core.subscription.network.DeviceHwidInfo(
            hwid = getOrCreateDeviceHwid(),
            deviceOs = "android",
            verOs = android.os.Build.VERSION.RELEASE.orEmpty(),
            deviceModel = model
        )
    }
}
