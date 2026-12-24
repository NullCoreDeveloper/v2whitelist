package com.kiktor.v2whitelist.handler

import android.content.Context
import android.content.res.AssetManager
import android.text.TextUtils
import android.util.Log
import androidx.appcompat.app.AppCompatDelegate
import com.kiktor.v2whitelist.AppConfig
import com.kiktor.v2whitelist.AppConfig.ANG_PACKAGE
import com.kiktor.v2whitelist.AppConfig.GEOIP_PRIVATE
import com.kiktor.v2whitelist.AppConfig.GEOSITE_PRIVATE
import com.kiktor.v2whitelist.AppConfig.TAG_DIRECT
import com.kiktor.v2whitelist.AppConfig.VPN
import com.kiktor.v2whitelist.core.model.theme.AppVisualTheme
import com.kiktor.v2whitelist.enums.EConfigType
import com.kiktor.v2whitelist.enums.Language
import com.kiktor.v2whitelist.dto.ProfileItem
import com.kiktor.v2whitelist.enums.RoutingType
import com.kiktor.v2whitelist.dto.RulesetItem
import com.kiktor.v2whitelist.dto.ServersCache
import com.kiktor.v2whitelist.dto.V2rayConfig
import com.kiktor.v2whitelist.enums.VpnInterfaceAddressConfig
import com.kiktor.v2whitelist.handler.MmkvManager.decodeServerConfig
import com.kiktor.v2whitelist.handler.MmkvManager.decodeServerList
import com.kiktor.v2whitelist.ui.theme.ThemeRegistry
import com.kiktor.v2whitelist.util.JsonUtil
import com.kiktor.v2whitelist.util.Utils
import java.io.File
import java.io.FileOutputStream
import java.util.Collections
import java.util.Locale

object SettingsManager {

    /**
     * Initialize routing rulesets.
     * @param context The application context.
     */
    fun initRoutingRulesets(context: Context) {
        val exist = MmkvManager.decodeRoutingRulesets()
        if (exist.isNullOrEmpty()) {
            val rulesetList = getPresetRoutingRulesets(context)
            MmkvManager.encodeRoutingRulesets(rulesetList)
        }
    }

    /**
     * Get preset routing rulesets.
     * @param context The application context.
     * @param index The index of the routing type.
     * @return A mutable list of RulesetItem.
     */
    private fun getPresetRoutingRulesets(context: Context, index: Int = 4): MutableList<RulesetItem>? {
        val fileName = RoutingType.fromIndex(index).fileName
        val assets = Utils.readTextFromAssets(context, fileName)
        if (TextUtils.isEmpty(assets)) {
            return null
        }

        return JsonUtil.fromJson(assets, Array<RulesetItem>::class.java)?.toMutableList()
    }

    /**
     * Reset routing rulesets from presets.
     * @param context The application context.
     * @param index The index of the routing type.
     */
    fun resetRoutingRulesetsFromPresets(context: Context, index: Int) {
        val rulesetList = getPresetRoutingRulesets(context, index) ?: return
        resetRoutingRulesetsCommon(rulesetList)
    }

    /**
     * Reset routing rulesets.
     * @param content The content of the rulesets.
     * @return True if successful, false otherwise.
     */
    fun resetRoutingRulesets(content: String?): Boolean {
        if (content.isNullOrEmpty()) {
            return false
        }

        try {
            val rulesetList = JsonUtil.fromJson(content, Array<RulesetItem>::class.java)?.toMutableList()
            if (rulesetList.isNullOrEmpty()) {
                return false
            }

            resetRoutingRulesetsCommon(rulesetList)
            return true
        } catch (e: Exception) {
            Log.e(ANG_PACKAGE, "Failed to reset routing rulesets", e)
            return false
        }
    }

    /**
     * Common method to reset routing rulesets.
     * @param rulesetList The list of rulesets.
     */
    private fun resetRoutingRulesetsCommon(rulesetList: MutableList<RulesetItem>) {
        val rulesetNew: MutableList<RulesetItem> = mutableListOf()
        MmkvManager.decodeRoutingRulesets()?.forEach { key ->
            if (key.locked == true) {
                rulesetNew.add(key)
            }
        }

        rulesetNew.addAll(rulesetList)
        MmkvManager.encodeRoutingRulesets(rulesetNew)
    }

    /**
     * Get a routing ruleset by index.
     * @param index The index of the ruleset.
     * @return The RulesetItem.
     */
    fun getRoutingRuleset(index: Int): RulesetItem? {
        if (index < 0) return null

        val rulesetList = MmkvManager.decodeRoutingRulesets()
        if (rulesetList.isNullOrEmpty()) return null

        return rulesetList[index]
    }

    /**
     * Save a routing ruleset.
     * @param index The index of the ruleset.
     * @param ruleset The RulesetItem to save.
     */
    fun saveRoutingRuleset(index: Int, ruleset: RulesetItem?) {
        if (ruleset == null) return

        var rulesetList = MmkvManager.decodeRoutingRulesets()
        if (rulesetList.isNullOrEmpty()) {
            rulesetList = mutableListOf()
        }

        if (index < 0 || index >= rulesetList.count()) {
            rulesetList.add(0, ruleset)
        } else {
            rulesetList[index] = ruleset
        }
        MmkvManager.encodeRoutingRulesets(rulesetList)
    }

    /**
     * Remove a routing ruleset by index.
     * @param index The index of the ruleset.
     */
    fun removeRoutingRuleset(index: Int) {
        if (index < 0) return

        val rulesetList = MmkvManager.decodeRoutingRulesets()
        if (rulesetList.isNullOrEmpty()) return

        rulesetList.removeAt(index)
        MmkvManager.encodeRoutingRulesets(rulesetList)
    }

    /**
     * Check if routing rulesets bypass LAN.
     * @return True if bypassing LAN, false otherwise.
     */
    fun routingRulesetsBypassLan(): Boolean {
        val vpnBypassLan = MmkvManager.decodeSettingsString(AppConfig.PREF_VPN_BYPASS_LAN) ?: "1"
        if (vpnBypassLan == "1") {
            return true
        } else if (vpnBypassLan == "2") {
            return false
        }

        val guid = MmkvManager.getSelectServer() ?: return false
        val config = decodeServerConfig(guid) ?: return false
        if (config.configType == EConfigType.CUSTOM) {
            val raw = MmkvManager.decodeServerRaw(guid) ?: return false
            val v2rayConfig = JsonUtil.fromJson(raw, V2rayConfig::class.java)
            val exist = v2rayConfig?.routing?.rules?.filter { it.outboundTag == TAG_DIRECT }?.any {
                it.domain?.contains(GEOSITE_PRIVATE) == true || it.ip?.contains(GEOIP_PRIVATE) == true
            }
            return exist == true
        }

        val rulesetItems = MmkvManager.decodeRoutingRulesets()
        val exist = rulesetItems?.filter { it.enabled && it.outboundTag == TAG_DIRECT }?.any {
            it.domain?.contains(GEOSITE_PRIVATE) == true || it.ip?.contains(GEOIP_PRIVATE) == true
        }
        return exist == true
    }

    /**
     * Swap routing rulesets.
     * @param fromPosition The position to swap from.
     * @param toPosition The position to swap to.
     */
    fun swapRoutingRuleset(fromPosition: Int, toPosition: Int) {
        val rulesetList = MmkvManager.decodeRoutingRulesets()
        if (rulesetList.isNullOrEmpty()) return

        Collections.swap(rulesetList, fromPosition, toPosition)
        MmkvManager.encodeRoutingRulesets(rulesetList)
    }

    /**
     * Swap subscriptions.
     * @param fromPosition The position to swap from.
     * @param toPosition The position to swap to.
     */
    fun swapSubscriptions(fromPosition: Int, toPosition: Int) {
        val subsList = MmkvManager.decodeSubsList()
        if (subsList.isEmpty()) return

        Collections.swap(subsList, fromPosition, toPosition)
        MmkvManager.encodeSubsList(subsList)
    }

    /**
     * Get server via remarks.
     * @param remarks The remarks of the server.
     * @return The ProfileItem.
     */
    fun getServerViaRemarks(remarks: String?): ProfileItem? {
        if (remarks.isNullOrEmpty()) {
            return null
        }
        val serverList = decodeServerList()
        for (guid in serverList) {
            val profile = decodeServerConfig(guid)
            if (profile != null && profile.remarks == remarks) {
                return profile
            }
        }
        return null
    }

    /**
     * Get the SOCKS port.
     * @return The SOCKS port.
     */
    fun getSocksPort(): Int {
        return Utils.parseInt(MmkvManager.decodeSettingsString(AppConfig.PREF_SOCKS_PORT), AppConfig.PORT_SOCKS.toInt())
    }

    private val secureRandom = java.security.SecureRandom()
    private const val TOKEN_ALPHABET = "abcdefghijkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789"

    private fun generateRandomToken(length: Int): String = buildString(length) {
        repeat(length) { append(TOKEN_ALPHABET[secureRandom.nextInt(TOKEN_ALPHABET.length)]) }
    }

    /**
     * Get the SOCKS username. Generates a random one if not set.
     */
    fun getSocksUser(): String {
        var user = MmkvManager.decodeSettingsString(AppConfig.PREF_SOCKS_USER)
        if (user.isNullOrEmpty()) {
            user = "v2w_" + generateRandomToken(10)
            MmkvManager.encodeSettings(AppConfig.PREF_SOCKS_USER, user)
        }
        return user
    }

    /**
     * Get the SOCKS password. Generates a random one if not set.
     */
    fun getSocksPass(): String {
        var pass = MmkvManager.decodeSettingsString(AppConfig.PREF_SOCKS_PASS)
        if (pass.isNullOrEmpty()) {
            pass = generateRandomToken(24)
            MmkvManager.encodeSettings(AppConfig.PREF_SOCKS_PASS, pass)
        }
        return pass
    }

    /**
     * Get the HTTP port.
     * @return The HTTP port.
     */
    fun getHttpPort(): Int {
        return getSocksPort() + 1
    }

    /**
     * Initialize assets.
     * @param context The application context.
     * @param assets The AssetManager.
     */
    fun initAssets(context: Context, assets: AssetManager) {
        val extFolder = Utils.userAssetPath(context)

        try {
            val geo = arrayOf("geosite.dat", "geoip.dat")
            assets.list("")
                ?.filter { geo.contains(it) }
                ?.filter { !File(extFolder, it).exists() }
                ?.forEach {
                    val target = File(extFolder, it)
                    assets.open(it).use { input ->
                        FileOutputStream(target).use { output ->
                            input.copyTo(output)
                        }
                    }
                    Log.v(AppConfig.TAG, "Copied from apk assets folder to ${target.absolutePath}")
                }
        } catch (e: Exception) {
            Log.e(ANG_PACKAGE, "asset copy failed", e)
        }
    }

    /**
     * Get domestic DNS servers from preference.
     * @return A list of domestic DNS servers.
     */
    fun getDomesticDnsServers(): List<String> {
        val domesticDns =
            MmkvManager.decodeSettingsString(AppConfig.PREF_DOMESTIC_DNS) ?: AppConfig.DNS_DIRECT
        val ret = domesticDns.split(",").filter { Utils.isPureIpAddress(it) || Utils.isCoreDNSAddress(it) }
        if (ret.isEmpty()) {
            return listOf(AppConfig.DNS_DIRECT)
        }
        return ret
    }

    /**
     * Checks whether DoH (DNS over HTTPS) should be active for the current network.
     * By default DoH is disabled ("off") because it is often blocked on Russian networks.
     */
    fun isDohActive(context: Context): Boolean {
        val mode = MmkvManager.decodeSettingsString(AppConfig.PREF_DOH_MODE, AppConfig.DOH_MODE_OFF)
            ?: AppConfig.DOH_MODE_OFF
        return when (mode) {
            AppConfig.DOH_MODE_ALWAYS -> true
            AppConfig.DOH_MODE_WIFI_ONLY -> {
                val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
                    ?: return false
                val network = cm.activeNetwork ?: return false
                val caps = cm.getNetworkCapabilities(network) ?: return false
                caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)
            }
            else -> false
        }
    }

    /**
     * Get remote DNS servers from preference.
     * @return A list of remote DNS servers.
     */
    fun getRemoteDnsServers(context: Context? = null): List<String> {
        if (context != null && isDohActive(context)) {
            val dohUrl = MmkvManager.decodeSettingsString(AppConfig.PREF_DOH_URL, AppConfig.DNS_DOH_DEFAULT)
                ?.trim()
                ?.takeIf { it.isNotEmpty() && Utils.isCoreDNSAddress(it) }
                ?: AppConfig.DNS_DOH_DEFAULT
            return listOf(dohUrl)
        }
        val remoteDns =
            MmkvManager.decodeSettingsString(AppConfig.PREF_REMOTE_DNS) ?: AppConfig.DNS_PROXY
        val ret = remoteDns.split(",").filter { Utils.isPureIpAddress(it) || Utils.isCoreDNSAddress(it) }
        if (ret.isEmpty()) {
            return listOf(AppConfig.DNS_PROXY)
        }
        return ret
    }

    /**
     * Get VPN DNS servers from preference.
     * @return A list of VPN DNS servers.
     */
    fun getVpnDnsServers(): List<String> {
        val vpnDns = MmkvManager.decodeSettingsString(AppConfig.PREF_VPN_DNS) ?: AppConfig.DNS_VPN
        return vpnDns.split(",").filter { Utils.isPureIpAddress(it) }
    }

    /**
     * Get delay test URL.
     * @param second Whether to use the second URL.
     * @return The delay test URL.
     */
    fun getDelayTestUrl(second: Boolean = false): String {
        return if (second) {
            AppConfig.DELAY_TEST_URL2
        } else {
            MmkvManager.decodeSettingsString(AppConfig.PREF_DELAY_TEST_URL)
                ?: AppConfig.DELAY_TEST_URL
        }
    }

    /**
     * Get the locale.
     * @return The locale.
     */
    fun getLocale(): Locale {
        val langCode =
            MmkvManager.decodeSettingsString(AppConfig.PREF_LANGUAGE) ?: Language.AUTO.code
        val language = Language.fromCode(langCode)

        return when (language) {
            Language.AUTO -> Utils.getSysLocale()
            Language.ENGLISH -> Locale.ENGLISH
            Language.CHINA -> Locale.CHINA
            Language.TRADITIONAL_CHINESE -> Locale.TRADITIONAL_CHINESE
            Language.VIETNAMESE -> Locale.forLanguageTag("vi")
            Language.RUSSIAN -> Locale.forLanguageTag("ru")
            Language.PERSIAN -> Locale.forLanguageTag("fa")
            Language.ARABIC -> Locale.forLanguageTag("ar")
            Language.BANGLA -> Locale.forLanguageTag("bn")
            Language.BAKHTIARI -> Locale.forLanguageTag("bqi-IR")
        }
    }

    /**
     * Set night mode.
     */
    fun setNightMode() {
        val prefersDark = ThemeRegistry.get(getVisualTheme()).prefersDarkSystemBars
        if (prefersDark != null) {
            AppCompatDelegate.setDefaultNightMode(
                if (prefersDark) AppCompatDelegate.MODE_NIGHT_YES else AppCompatDelegate.MODE_NIGHT_NO
            )
            return
        }
        when (MmkvManager.decodeSettingsString(AppConfig.PREF_UI_MODE_NIGHT, "0")) {
            "0" -> AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
            "1" -> AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_NO)
            "2" -> AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_YES)
        }
    }

    /**
     * Checks if dynamic colors (Material You) should be applied.
     * True by default if available on the device, unless the user switched to classic theme.
     */
    fun isDynamicColorEnabled(): Boolean {
        if (getVisualTheme().isCustom) {
            return false
        }
        if (!com.google.android.material.color.DynamicColors.isDynamicColorAvailable()) {
            return false
        }
        val palette = MmkvManager.decodeSettingsString(AppConfig.PREF_THEME_PALETTE, AppConfig.THEME_PALETTE_MATERIAL_YOU)
        if (palette == AppConfig.THEME_PALETTE_CLASSIC) {
            return false
        }
        return MmkvManager.decodeSettingsBool(AppConfig.PREF_DYNAMIC_COLOR, true)
    }

    /**
     * Checks if pure black AMOLED theme is enabled.
     */
    fun isAmoledBlackEnabled(): Boolean {
        if (getVisualTheme().isCustom) {
            return false
        }
        return MmkvManager.decodeSettingsBool(AppConfig.PREF_AMOLED_BLACK, false)
    }

    /**
     * Returns the selected visual theme (defaults to [AppVisualTheme.CLASSIC]).
     */
    fun getVisualTheme(): AppVisualTheme {
        val id = MmkvManager.decodeSettingsString(AppConfig.PREF_VISUAL_THEME, AppVisualTheme.DEFAULT.id)
        return AppVisualTheme.fromId(id)
    }

    /**
     * Saves the selected visual theme.
     */
    fun setVisualTheme(theme: AppVisualTheme) {
        MmkvManager.encodeSettings(AppConfig.PREF_VISUAL_THEME, theme.id)
    }

    /**
     * Retrieves the currently selected VPN interface address configuration.
     * This method reads the user's preference for VPN interface addressing and returns
     * the corresponding configuration containing IPv4 and IPv6 addresses.
     *
     * @return The selected VpnInterfaceAddressConfig instance, or the default configuration
     *         if no valid selection is found or if the stored index is invalid.
     */
    fun getCurrentVpnInterfaceAddressConfig(): VpnInterfaceAddressConfig {
        val selectedIndex = MmkvManager.decodeSettingsString(AppConfig.PREF_VPN_INTERFACE_ADDRESS_CONFIG_INDEX, "0")?.toInt()
        return VpnInterfaceAddressConfig.getConfigByIndex(selectedIndex ?: 0)
    }

    /**
     * Get the VPN MTU from settings, defaulting to AppConfig.VPN_MTU.
     */
    fun getVpnMtu(): Int {
        return Utils.parseInt(MmkvManager.decodeSettingsString(AppConfig.PREF_VPN_MTU), AppConfig.VPN_MTU)
    }

    /**
     * Check if HEV TUN is being used.
     * Default: false — используем встроенный Xray/V2Ray tun вместо hev-socks5-tunnel.
     * hev-socks5-tunnel — нативная JNI библиотека, которая может вызывать SIGSEGV
     * и убивать процесс VPN сервиса.
     * @return True if HEV TUN is used, false otherwise.
     */
    fun isUsingHevTun(): Boolean {
        return false // Форсированно отключаем из-за крашей SIGSEGV на Android 10 и ниже
    }

    /**
     * Скрывать локальные SOCKS/HTTP порты от приложений вне VPN (в режиме встроенного TUN без LAN sharing).
     */
    fun isHideTunnelEnabled(): Boolean {
        return MmkvManager.decodeSettingsBool(AppConfig.PREF_HIDE_TUNNEL, true) &&
            MmkvManager.decodeSettingsBool(AppConfig.PREF_PROXY_SHARING, false) != true
    }

    /**
     * Check if VPN mode is enabled.
     * @return True if VPN mode is enabled, false otherwise.
     */
    fun isVpnMode(): Boolean {
        val mode = MmkvManager.decodeSettingsString(AppConfig.PREF_MODE)
        return mode == null || mode == VPN
    }

    /**
     * Ensure default settings are present in MMKV.
     */
    fun ensureDefaultSettings() {
        // Write defaults in the exact order requested by the user
        ensureDefaultValue(AppConfig.PREF_MODE, AppConfig.VPN)
        ensureDefaultValue(AppConfig.PREF_VPN_DNS, AppConfig.DNS_VPN)
        ensureDefaultValue(AppConfig.PREF_VPN_MTU, AppConfig.VPN_MTU.toString())
        // ВАЖНО: раньше тут была "миграция String -> Boolean": decodeSettingsString() для bool-ключа
        // через fallback decodeInt() возвращал "1" и перезаписывал ключ как false при КАЖДОМ запуске,
        // из-за чего автообновление подписок молча выключалось. Миграция удалена.
        // Разовая починка: возвращаем значения по умолчанию (автообновление ВКЛ, 30 мин, failover ВКЛ).
        if (!MmkvManager.decodeSettingsBool("pref_defaults_migration_v2", false)) {
            MmkvManager.encodeSettings(AppConfig.SUBSCRIPTION_AUTO_UPDATE, true)
            MmkvManager.encodeSettings(AppConfig.SUBSCRIPTION_AUTO_UPDATE_INTERVAL, AppConfig.SUBSCRIPTION_DEFAULT_UPDATE_INTERVAL)
            MmkvManager.encodeSettings(AppConfig.PREF_AUTO_FAILOVER, true)
            MmkvManager.encodeSettings(AppConfig.PREF_SMART_FAILOVER_ENABLED, true)
            MmkvManager.encodeSettings("pref_defaults_migration_v2", true)
        }
        ensureDefaultValue(AppConfig.SUBSCRIPTION_AUTO_UPDATE, true)
        ensureDefaultValue(AppConfig.PREF_AUTO_FAILOVER, true)
        ensureDefaultValue(AppConfig.PREF_SMART_FAILOVER_ENABLED, true)
        ensureDefaultValue(AppConfig.SUBSCRIPTION_AUTO_UPDATE_INTERVAL, AppConfig.SUBSCRIPTION_DEFAULT_UPDATE_INTERVAL)
        
        // Randomize SOCKS port once per installation/update to protect against local proxy scanning
        val currentSocksPort = MmkvManager.decodeSettingsString(AppConfig.PREF_SOCKS_PORT)
        if (currentSocksPort.isNullOrEmpty() || currentSocksPort == AppConfig.PORT_SOCKS) {
            val randomPort = kotlin.random.Random.nextInt(20000, 60000)
            MmkvManager.encodeSettings(AppConfig.PREF_SOCKS_PORT, randomPort.toString())
        }
        
        ensureDefaultValue(AppConfig.PREF_REMOTE_DNS, AppConfig.DNS_PROXY)
        ensureDefaultValue(AppConfig.PREF_DOMESTIC_DNS, AppConfig.DNS_DIRECT)
        ensureDefaultValue(AppConfig.PREF_DELAY_TEST_URL, AppConfig.DELAY_TEST_URL)
        ensureDefaultValue(AppConfig.PREF_IP_API_URL, AppConfig.IP_API_URL)
        ensureDefaultValue(AppConfig.PREF_HEV_TUNNEL_RW_TIMEOUT, AppConfig.HEVTUN_RW_TIMEOUT)
        ensureDefaultValue(AppConfig.PREF_MUX_CONCURRENCY, "8")
        ensureDefaultValue(AppConfig.PREF_MUX_XUDP_CONCURRENCY, "8")
        ensureDefaultValue(AppConfig.PREF_FRAGMENT_LENGTH, "50-100")
        ensureDefaultValue(AppConfig.PREF_FRAGMENT_INTERVAL, "10-20")
        ensureDefaultValue(AppConfig.PREF_V2W_CORE_ENABLED, true)
        ensureDefaultValue(AppConfig.PREF_V2W_FULL_VERIFY_MODE, true)
        ensureDefaultValue(AppConfig.PREF_V2W_CORE_FALLBACK, true)
        ensureDefaultValue(AppConfig.PREF_V2W_TCP_CONCURRENCY, "100")
        ensureDefaultValue(AppConfig.PREF_FILTER_INSECURE_PROFILES, true)
        ensureDefaultValue(AppConfig.PREF_HIDE_TUNNEL, true)
        ensureDefaultValue(AppConfig.PREF_LOCAL_DNS_ENABLED, true)
        sanitizeSpeedCheckSettings()
    }

    /**
     * Проверяет и нормализует настройки проверки профилей и серверов,
     * устраняя возможные искажения числовых значений (например, 7 байт, 4 мс, 0 Мбит/с),
     * возникшие из-за ошибок старых бэкапов или десериализации.
     */
    fun sanitizeSpeedCheckSettings() {
        // 1. Объем замера скорости (дефолт: 2 000 000 байт)
        val bytesVal = MmkvManager.decodeSettingsString(AppConfig.PREF_PROFILE_SPEED_CHECK_BYTES)?.toLongOrNull()
        if (bytesVal == null || bytesVal < 10_000L) {
            MmkvManager.encodeSettings(AppConfig.PREF_PROFILE_SPEED_CHECK_BYTES, "2000000")
        }

        // 2. Таймаут замера скорости (дефолт: 3000 мс)
        val timeoutVal = MmkvManager.decodeSettingsString(AppConfig.PREF_PROFILE_SPEED_CHECK_TIMEOUT)?.toLongOrNull()
        if (timeoutVal == null || timeoutVal < 500L) {
            MmkvManager.encodeSettings(AppConfig.PREF_PROFILE_SPEED_CHECK_TIMEOUT, "3000")
        }

        // 3. Минимальный порог скорости (дефолт: 1.0 Мбит/с; 0 допустимо, если замер скорости отключён)
        val minSpeedStr = MmkvManager.decodeSettingsString(AppConfig.PREF_PROFILE_MIN_SPEED_MBPS)
        val minSpeedVal = minSpeedStr?.toDoubleOrNull()
        val speedCheckEnabled = MmkvManager.decodeSettingsBool(AppConfig.PREF_PROFILE_SPEED_CHECK_ENABLED, true)
        if (minSpeedVal == null || minSpeedVal < 0.0 || (minSpeedVal == 0.0 && speedCheckEnabled)) {
            MmkvManager.encodeSettings(AppConfig.PREF_PROFILE_MIN_SPEED_MBPS, "1.0")
        }

        // 4. Лимит VIP-кэша (дефолт: 5)
        val vipLimit = MmkvManager.decodeSettingsString(AppConfig.PREF_VIP_CACHE_LIMIT)?.toIntOrNull()
        if (vipLimit == null || vipLimit <= 0 || vipLimit > 100) {
            MmkvManager.encodeSettings(AppConfig.PREF_VIP_CACHE_LIMIT, "5")
        }

        // 5. Потоки TCP pre-check (дефолт: 100, если не задано или некорректно)
        val tcpConc = MmkvManager.decodeSettingsString(AppConfig.PREF_V2W_TCP_CONCURRENCY)?.toIntOrNull()
        if (tcpConc == null || tcpConc <= 0 || tcpConc > 200) {
            MmkvManager.encodeSettings(AppConfig.PREF_V2W_TCP_CONCURRENCY, "100")
        }
    }

    private fun ensureDefaultValue(key: String, default: String) {
        if (!MmkvManager.containsSettings(key)) {
            MmkvManager.encodeSettings(key, default)
        }
    }

    private fun ensureDefaultValue(key: String, default: Boolean) {
        if (!MmkvManager.containsSettings(key)) {
            MmkvManager.encodeSettings(key, default)
        }
    }

    fun migrateV2wCoreDefaults() {
        val migrationKey = AppConfig.PREF_V2W_CORE_MIGRATION_V1
        if (!MmkvManager.decodeSettingsBool(migrationKey, false)) {
            MmkvManager.encodeSettings(AppConfig.PREF_V2W_CORE_ENABLED, true)
            MmkvManager.encodeSettings(AppConfig.PREF_V2W_CORE_FALLBACK, true)
            MmkvManager.encodeSettings(migrationKey, true)
        }
    }

    fun migrateV2wTcpConcurrencyDefault() {
        val migrationKey = "v2w_tcp_concurrency_100_migrated"
        if (!MmkvManager.decodeSettingsBool(migrationKey, false)) {
            val currentVal = MmkvManager.decodeSettingsString(AppConfig.PREF_V2W_TCP_CONCURRENCY)
            if (currentVal.isNullOrBlank() || currentVal == "50") {
                MmkvManager.encodeSettings(AppConfig.PREF_V2W_TCP_CONCURRENCY, "100")
            }
            MmkvManager.encodeSettings(migrationKey, true)
        }
    }

    fun migrateFilterInsecureProfilesDefault() {
        val migrationKey = "filter_insecure_profiles_default_true_migrated"
        if (!MmkvManager.decodeSettingsBool(migrationKey, false)) {
            MmkvManager.encodeSettings(AppConfig.PREF_FILTER_INSECURE_PROFILES, true)
            MmkvManager.encodeSettings(migrationKey, true)
        }
    }

    fun migrateSpeedCheckTimeoutDefaults() {
        val migrationKey = "speed_check_timeout_3s_migrated"
        if (!MmkvManager.decodeSettingsBool(migrationKey, false)) {
            val currentVal = MmkvManager.decodeSettingsString(AppConfig.PREF_PROFILE_SPEED_CHECK_TIMEOUT)
            if (currentVal == null || currentVal == "5000" || currentVal == "5") {
                MmkvManager.encodeSettings(AppConfig.PREF_PROFILE_SPEED_CHECK_TIMEOUT, "3000")
            }
            MmkvManager.encodeSettings(migrationKey, true)
        }
    }

    fun migrateHysteria2PinSHA256() {
        // Check if migration has already been done
        val migrationKey = "hysteria2_pin_sha256_migrated"
        if (MmkvManager.decodeSettingsBool(migrationKey, false)) {
            return
        }

        val serverList = decodeServerList()

        for (guid in serverList) {
            val profile = decodeServerConfig(guid) ?: continue
            if (profile.configType != EConfigType.HYSTERIA2) {
                continue
            }
            if (profile.pinSHA256.isNullOrEmpty() || !profile.pinnedCA256.isNullOrEmpty()) {
                continue
            }
            profile.pinnedCA256 = profile.pinSHA256
            profile.pinSHA256 = null
            MmkvManager.encodeServerConfig(guid, profile)
        }

        MmkvManager.encodeSettings(migrationKey, true)
    }

}
