package com.kiktor.v2whitelist.service

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.ProxyInfo
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.StrictMode
import android.util.Log
import androidx.annotation.RequiresApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.cancel
import com.kiktor.v2whitelist.AppConfig
import com.kiktor.v2whitelist.AppConfig.LOOPBACK
import com.kiktor.v2whitelist.BuildConfig
import com.kiktor.v2whitelist.contracts.ServiceControl
import com.kiktor.v2whitelist.contracts.Tun2SocksControl
import com.kiktor.v2whitelist.handler.MmkvManager
import com.kiktor.v2whitelist.handler.NotificationManager
import com.kiktor.v2whitelist.handler.SettingsManager
import com.kiktor.v2whitelist.handler.V2RayServiceManager
import com.kiktor.v2whitelist.util.MessageUtil
import com.kiktor.v2whitelist.util.MyContextWrapper
import com.kiktor.v2whitelist.util.Utils
import java.lang.ref.SoftReference

class V2RayVpnService : VpnService(), ServiceControl {
    private var mInterface: ParcelFileDescriptor? = null
    private var isRunning = false
    private var tun2SocksService: Tun2SocksControl? = null
    private val serviceScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    /**destroy
     * Unfortunately registerDefaultNetworkCallback is going to return our VPN interface: https://android.googlesource.com/platform/frameworks/base/+/dda156ab0c5d66ad82bdcf76cda07cbc0a9c8a2e
     *
     * This makes doing a requestNetwork with REQUEST necessary so that we don't get ALL possible networks that
     * satisfies default network capabilities but only THE default network. Unfortunately we need to have
     * android.permission.CHANGE_NETWORK_STATE to be able to call requestNetwork.
     *
     * Source: https://android.googlesource.com/platform/frameworks/base/+/2df4c7d/services/core/java/com/android/server/ConnectivityService.java#887
     */
    @delegate:RequiresApi(Build.VERSION_CODES.P)
    private val defaultNetworkRequest by lazy {
        NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED)
            .build()
    }

    private val connectivity by lazy { getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager }

    private var lastIsWifi: Boolean? = null

    @delegate:RequiresApi(Build.VERSION_CODES.P)
    private val defaultNetworkCallback by lazy {
        object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                setUnderlyingNetworks(arrayOf(network))
            }

            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                // it's a good idea to refresh capabilities
                setUnderlyingNetworks(arrayOf(network))

                val isWifi = networkCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                if (lastIsWifi != null && lastIsWifi != isWifi) {
                    lastIsWifi = isWifi
                    checkNetworkRuleSwitch(isWifi)
                } else if (lastIsWifi == null) {
                    lastIsWifi = isWifi
                }
            }

            override fun onLost(network: Network) {
                setUnderlyingNetworks(null)
            }
        }
    }

    private fun checkNetworkRuleSwitch(isWifi: Boolean) {
        val config = com.kiktor.v2whitelist.handler.PersonalServersManager.getConfig()
        if (!config.enabled) return
        val currentGuid = MmkvManager.getSelectServer() ?: return
        val currentProfile = MmkvManager.decodeServerConfig(currentGuid)
        val isCurrentPersonal = com.kiktor.v2whitelist.core.model.PersonalServersConfig.isPersonalServer(currentProfile?.subscriptionId)

        val targetRule = if (isWifi) config.wifiRule else config.cellularRule
        val needsSwitch = when (targetRule) {
            com.kiktor.v2whitelist.core.model.NetworkBindingRule.USE_PUBLIC_SUBS -> isCurrentPersonal
            com.kiktor.v2whitelist.core.model.NetworkBindingRule.USE_PERSONAL_SELECTED,
            com.kiktor.v2whitelist.core.model.NetworkBindingRule.USE_PERSONAL_AUTO -> !isCurrentPersonal
            else -> false
        }

        if (needsSwitch && !com.kiktor.v2whitelist.handler.SmartConnectManager.isScanning.get()) {
            Log.i(AppConfig.TAG, "V2RayVpnService: Network switched (isWifi=$isWifi), rotating server based on rule: $targetRule")
            serviceScope.launch(Dispatchers.IO) {
                com.kiktor.v2whitelist.handler.SmartConnectManager.smartConnect(this@V2RayVpnService)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        val policy = StrictMode.ThreadPolicy.Builder().permitAll().build()
        StrictMode.setThreadPolicy(policy)
        V2RayServiceManager.serviceControl = SoftReference(this)
    }

    override fun onRevoke() {
        Log.w(AppConfig.TAG, "V2RayVpnService: onRevoke() called by Android system")
        stopAllService(true)
    }

    override fun getVpnInterface(): ParcelFileDescriptor? {
        return mInterface
    }

//    override fun onLowMemory() {
//        stopV2Ray()
//        super.onLowMemory()
//    }

    override fun onDestroy() {
        super.onDestroy()
        Log.i(AppConfig.TAG, "V2RayVpnService: onDestroy() called")
        MmkvManager.encodeSettings(AppConfig.PREF_IS_SERVICE_RUNNING, false)
        serviceScope.cancel()
        NotificationManager.cancelNotification()

        try {
            tun2SocksService?.stopTun2Socks()
        } catch (e: Exception) {
            Log.e(AppConfig.TAG, "onDestroy: Failed to stop tun2socks", e)
        }
        tun2SocksService = null

        try {
            mInterface?.close()
            Log.i(AppConfig.TAG, "V2RayVpnService: mInterface closed in onDestroy")
        } catch (e: Exception) {
            Log.e(AppConfig.TAG, "onDestroy: Failed to close VPN interface", e)
        } finally {
            mInterface = null
        }

        try {
            V2RayServiceManager.stopCoreLoop()
        } catch (e: Exception) {
            Log.e(AppConfig.TAG, "onDestroy: Failed to stop core loop", e)
        }

        if (V2RayServiceManager.serviceControl?.get() == this) {
            V2RayServiceManager.serviceControl = null
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Log.i(AppConfig.TAG, "onStartCommand: VPN service starting (pid=${android.os.Process.myPid()})")
        NotificationManager.showNotification(null, this)

        serviceScope.launch {
            if (!setupVpnService()) {
                Log.e(AppConfig.TAG, "onStartCommand: setupVpnService failed, stopping service")
                MessageUtil.sendMsg2UI(this@V2RayVpnService, AppConfig.MSG_STATE_START_FAILURE, "")
                stopAllService(true)
                return@launch
            }

            try {
                startService()
            } catch (t: Throwable) {
                Log.e(AppConfig.TAG, "onStartCommand: startService() threw exception", t)
                MessageUtil.sendMsg2UI(this@V2RayVpnService, AppConfig.MSG_STATE_START_FAILURE, "")
                stopAllService(true)
            }
        }
        return START_NOT_STICKY
    }

    override fun getService(): Service {
        return this
    }

    override fun startService() {
        Log.i(AppConfig.TAG, "startService: entering method (pid=${android.os.Process.myPid()})")
        try {
            val vpnInterface = mInterface
            if (vpnInterface == null) {
                Log.e(AppConfig.TAG, "startService: VPN interface is null — VPN not established, stopping service")
                stopAllService()
                return
            }
            Log.i(AppConfig.TAG, "startService: mInterface is not null, about to access fd...")
            val fd = try { vpnInterface.fd } catch (e: Exception) {
                Log.e(AppConfig.TAG, "startService: vpnInterface.fd threw exception (fd already closed?)", e)
                stopAllService()
                return
            }
            Log.i(AppConfig.TAG, "startService: VPN interface OK (fd=$fd), calling startCoreLoop...")
            val result = V2RayServiceManager.startCoreLoop(vpnInterface)
            Log.i(AppConfig.TAG, "startService: startCoreLoop returned $result")
            if (!result) {
                Log.e(AppConfig.TAG, "startService: startCoreLoop returned false, stopping service")
                stopAllService()
                return
            }
            Log.i(AppConfig.TAG, "startService: core loop started, now starting tun2socks...")

            // tun2socks запускается DOPO старта V2Ray core, чтобы SOCKS5 порт уже слушал
            try {
                runTun2socks()
                Log.i(AppConfig.TAG, "startService: tun2socks started successfully")
            } catch (t: Throwable) {
                Log.e(AppConfig.TAG, "startService: runTun2socks() crashed", t)
                // При hev-tun без tun2socks трафик не идёт: нельзя показывать «подключено»
                if (SettingsManager.isUsingHevTun()) {
                    MessageUtil.sendMsg2UI(this, AppConfig.MSG_STATE_START_FAILURE, "")
                    stopAllService()
                    return
                }
            }

            Log.i(AppConfig.TAG, "startService: fully started")
        } catch (t: Throwable) {
            Log.e(AppConfig.TAG, "startService: FATAL exception", t)
            stopAllService()
        }
    }

    override fun stopService() {
        stopAllService(true)
    }

    override fun vpnProtect(socket: Int): Boolean {
        return protect(socket)
    }

    override fun attachBaseContext(newBase: Context?) {
        val context = newBase?.let {
            MyContextWrapper.wrap(newBase, SettingsManager.getLocale())
        }
        super.attachBaseContext(context)
    }

    /**
     * Sets up the VPN service.
     * Prepares the VPN and configures it if preparation is successful.
     * @return True if setup was successful, false otherwise.
     */
    private fun setupVpnService(): Boolean {
        val prepare = prepare(this)
        if (prepare != null) {
            Log.e(AppConfig.TAG, "setupVpnService: VPN prepare() returned non-null (permission not granted), stopping")
            return false
        }
        Log.i(AppConfig.TAG, "setupVpnService: VPN permission OK, configuring interface...")

        if (configureVpnService() != true) {
            Log.e(AppConfig.TAG, "setupVpnService: configureVpnService failed, stopping")
            return false
        }
        Log.i(AppConfig.TAG, "setupVpnService: VPN interface configured, mInterface=${mInterface?.fd}")

        // ВАЖНО: runTun2socks() теперь вызывается в startService() ПОСЛЕ startCoreLoop,
        // чтобы V2Ray core был запущен и SOCKS5 порт слушал к моменту старта tun2socks.
        return true
    }

    /**
     * Configures the VPN service.
     * @return True if the VPN service was configured successfully, false otherwise.
     */
    private fun configureVpnService(): Boolean {
        val builder = Builder()

        // Configure network settings (addresses, routing and DNS)
        configureNetworkSettings(builder)

        // Configure app-specific settings (session name and per-app proxy)
        configurePerAppProxy(builder)

        // Close the old interface since the parameters have been changed
        try {
            mInterface?.close()
        } catch (ignored: Exception) {
            // ignored
        }

        // Configure platform-specific features
        configurePlatformFeatures(builder)

        // Create a new interface using the builder and save the parameters
        try {
            val vpnInterface = builder.establish()
            if (vpnInterface == null) {
                Log.e(AppConfig.TAG, "configureVpnService: builder.establish() returned null (VPN revoked?)")
                return false
            }
            mInterface = vpnInterface
            isRunning = true
            val isLockdown = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) isLockdownEnabled else false
            MmkvManager.encodeSettings(AppConfig.PREF_VPN_LOCKDOWN_ACTIVE, isLockdown)
            Log.i(AppConfig.TAG, "configureVpnService: VPN interface established, fd=${vpnInterface.fd}, lockdown=$isLockdown")
            return true
        } catch (e: Exception) {
            Log.e(AppConfig.TAG, "configureVpnService: Failed to establish VPN interface", e)
            stopAllService()
        }
        return false
    }

    /**
     * Configures the basic network settings for the VPN.
     * This includes IP addresses, routing rules, and DNS servers.
     *
     * @param builder The VPN Builder to configure
     */
    private fun configureNetworkSettings(builder: Builder) {
        val vpnConfig = SettingsManager.getCurrentVpnInterfaceAddressConfig()
        val bypassLan = SettingsManager.routingRulesetsBypassLan()

        // Configure IPv4 settings
        builder.setMtu(SettingsManager.getVpnMtu())
        builder.addAddress(vpnConfig.ipv4Client, 30)

        // Configure routing rules
        if (bypassLan) {
            AppConfig.ROUTED_IP_LIST.forEach {
                val addr = it.split('/')
                builder.addRoute(addr[0], addr[1].toInt())
            }
        } else {
            builder.addRoute("0.0.0.0", 0)
        }

        // Configure IPv6 if enabled
        if (MmkvManager.decodeSettingsBool(AppConfig.PREF_PREFER_IPV6) == true) {
            builder.addAddress(vpnConfig.ipv6Client, 126)
            if (bypassLan) {
                builder.addRoute("2000::", 3) // Currently only 1/8 of total IPv6 is in use
                builder.addRoute("fc00::", 18) // Xray-core default FakeIPv6 Pool
            } else {
                builder.addRoute("::", 0)
            }
        }

        // Configure DNS servers
        //if (MmkvManager.decodeSettingsBool(AppConfig.PREF_LOCAL_DNS_ENABLED) == true) {
        //  builder.addDnsServer(PRIVATE_VLAN4_ROUTER)
        //} else {
        SettingsManager.getVpnDnsServers().forEach {
            if (Utils.isPureIpAddress(it)) {
                builder.addDnsServer(it)
            }
        }

        builder.setSession(V2RayServiceManager.getRunningServerName())
    }

    /**
     * Configures platform-specific VPN features for different Android versions.
     *
     * @param builder The VPN Builder to configure
     */
    private fun configurePlatformFeatures(builder: Builder) {
        // Android P (API 28) and above: Configure network callbacks
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                connectivity.requestNetwork(defaultNetworkRequest, defaultNetworkCallback)
            } catch (e: Exception) {
                Log.e(AppConfig.TAG, "Failed to request default network", e)
            }
        }

        // Android Q (API 29) and above: Configure metering and HTTP proxy
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            builder.setMetered(false)
            val httpProxyHidden = SettingsManager.isVpnMode() && !SettingsManager.isUsingHevTun() && SettingsManager.isHideTunnelEnabled()
            if (!httpProxyHidden && MmkvManager.decodeSettingsBool(AppConfig.PREF_APPEND_HTTP_PROXY)) {
                builder.setHttpProxy(ProxyInfo.buildDirectProxy(LOOPBACK, SettingsManager.getHttpPort()))
            }
        }
    }

    /**
     * Configures per-app proxy rules for the VPN builder.
     *
     * - If per-app proxy is not enabled, disallow the VPN service's own package.
     * - If no apps are selected, disallow the VPN service's own package.
     * - If bypass mode is enabled, disallow all selected apps (including self).
     * - If proxy mode is enabled, only allow the selected apps (excluding self).
     *
     * @param builder The VPN Builder to configure.
     */
    private fun configurePerAppProxy(builder: Builder) {
        val selfPackageName = BuildConfig.APPLICATION_ID

        // If per-app proxy is not enabled, or no apps are selected, we just disallow the self package
        // We DO NOT return here, because we still need to apply the bypassRuApps logic below!
        var skipCustomPerApp = false
        if (MmkvManager.decodeSettingsBool(AppConfig.PREF_PER_APP_PROXY) == false) {
            builder.addDisallowedApplication(selfPackageName)
            skipCustomPerApp = true
        }

        val apps = MmkvManager.decodeSettingsStringSet(AppConfig.PREF_PER_APP_PROXY_SET)?.toMutableSet()
        if (!skipCustomPerApp && apps.isNullOrEmpty()) {
            builder.addDisallowedApplication(selfPackageName)
            skipCustomPerApp = true
        }

        val bypassApps = MmkvManager.decodeSettingsBool(AppConfig.PREF_BYPASS_APPS)
        
        if (!skipCustomPerApp) {
            // Handle the VPN service's own package according to the mode
            if (bypassApps) apps?.add(selfPackageName) else apps?.remove(selfPackageName)

            if (!bypassApps && apps.isNullOrEmpty()) {
                builder.addDisallowedApplication(selfPackageName)
            } else {
                apps?.forEach {
                    try {
                        if (bypassApps) {
                            // In bypass mode, disallow the selected apps
                            builder.addDisallowedApplication(it)
                        } else {
                            // In proxy mode, only allow the selected apps
                            builder.addAllowedApplication(it)
                        }
                    } catch (e: PackageManager.NameNotFoundException) {
                        Log.e(AppConfig.TAG, "Failed to configure app in VPN: ${e.localizedMessage}", e)
                    }
                }
            }
        }

        // Apply RU apps bypass if enabled (and if we are in Bypass mode or Per-App Proxy is entirely disabled)
        // If Per-App Proxy is in Proxy mode (bypassApps = false), all non-selected apps are already bypassed,
        // so we don't need to explicitly disallow them (and Android doesn't allow mixing allowed/disallowed).
        val bypassRuApps = MmkvManager.decodeSettingsBool("pref_bypass_ru_apps", true)
        val isPerAppProxyEnabled = MmkvManager.decodeSettingsBool(AppConfig.PREF_PER_APP_PROXY) == true
        val isProxyMode = isPerAppProxyEnabled && !bypassApps
        
        if (bypassRuApps && !isProxyMode) {
            try {
                if (cachedInstalledPackages == null) {
                    val pm = packageManager
                    val packages = pm.getInstalledPackages(0)
                    cachedInstalledPackages = packages.map { it.packageName }
                }
                
                cachedInstalledPackages?.forEach { pkgName ->
                    val pName = pkgName.lowercase()
                    val isBroadRuRule = if (isPerAppProxyEnabled) false else pName.startsWith("ru.")

                    if (isBroadRuRule || 
                        (pName.contains("yandex") && !pName.contains("browser")) || 
                        pName.contains("tinkoff") || 
                        pName.contains("sberbank") || 
                        pName.contains("vkontakte") || 
                        pName.contains("vk.store") || 
                        pName.contains("ozon") || 
                        pName.contains("wildberries") || 
                        pName.contains("avito") || 
                        pName.contains("alfabank") || 
                        pName.contains("mail.ru") || 
                        pName.contains("kinopoisk") || 
                        pName.contains("rostel") || 
                        pName.contains("vtb")
                    ) {
                        try {
                            builder.addDisallowedApplication(pkgName)
                        } catch (e: PackageManager.NameNotFoundException) {
                        } catch (e: IllegalArgumentException) {
                        }
                    }
                }

            } catch (e: Exception) {
                Log.e(AppConfig.TAG, "Failed to scan packages for RU bypass", e)
            }
        }
    }

    /**
     * Runs the tun2socks process.
     * Starts the tun2socks process with the appropriate parameters.
     */
    private fun runTun2socks() {
        if (SettingsManager.isUsingHevTun()) {
            val vpnInterface = mInterface
            if (vpnInterface != null) {
                tun2SocksService = TProxyService(
                    context = applicationContext,
                    vpnInterface = vpnInterface,
                    isRunningProvider = { isRunning },
                    restartCallback = { runTun2socks() },
                    onFailure = {
                        if (isRunning) {
                            Log.e(AppConfig.TAG, "tun2socks failed — stopping VPN service")
                            MessageUtil.sendMsg2UI(this@V2RayVpnService, AppConfig.MSG_STATE_START_FAILURE, "")
                            stopAllService()
                        }
                    }
                )
            } else {
                Log.v(AppConfig.TAG, "VPN interface is null, cannot start tun2socks")
                tun2SocksService = null
            }
        } else {
            tun2SocksService = null
        }

        tun2SocksService?.startTun2Socks()
    }

    private fun stopAllService(isForced: Boolean = true) {
        Log.i(AppConfig.TAG, "V2RayVpnService: stopAllService(isForced=$isForced)")
        isRunning = false
        MmkvManager.encodeSettings(AppConfig.PREF_VPN_LOCKDOWN_ACTIVE, false)
        MmkvManager.encodeSettings(AppConfig.PREF_VPN_KILLSWITCH_HOLD, false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                connectivity.unregisterNetworkCallback(defaultNetworkCallback)
            } catch (ignored: Exception) {
                // ignored
            }
        }

        try {
            tun2SocksService?.stopTun2Socks()
        } catch (e: Exception) {
            Log.e(AppConfig.TAG, "Failed to stop tun2socks", e)
        }
        tun2SocksService = null

        try {
            V2RayServiceManager.stopCoreLoop()
        } catch (e: Exception) {
            Log.e(AppConfig.TAG, "Failed to stop core loop", e)
        }

        // ВАЖНО: дескриптор mInterface ОБЯЗАН быть закрыт БЕЗОГОВОРОЧНО!
        // Иначе tun-интерфейс в ядре Linux остаётся жить и полностью блокирует интернет на телефоне.
        try {
            mInterface?.close()
            Log.i(AppConfig.TAG, "V2RayVpnService: mInterface successfully closed")
        } catch (e: Exception) {
            Log.e(AppConfig.TAG, "Failed to close VPN interface", e)
        } finally {
            mInterface = null
        }

        if (isForced) {
            stopSelf()
        }
        cachedInstalledPackages = null
    }

    companion object {
        var cachedInstalledPackages: List<String>? = null
    }
}
