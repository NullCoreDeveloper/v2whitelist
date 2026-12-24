package com.kiktor.v2whitelist.handler

import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.core.content.ContextCompat
import com.kiktor.v2whitelist.AppConfig
import com.kiktor.v2whitelist.R
import com.kiktor.v2whitelist.enums.EConfigType
import com.kiktor.v2whitelist.dto.ProfileItem
import com.kiktor.v2whitelist.extension.toast
import com.kiktor.v2whitelist.contracts.ServiceControl
import com.kiktor.v2whitelist.service.V2RayProxyOnlyService
import com.kiktor.v2whitelist.service.V2RayVpnService
import com.kiktor.v2whitelist.util.MessageUtil
import com.kiktor.v2whitelist.util.Utils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import libv2ray.CoreCallbackHandler
import libv2ray.CoreController
import java.lang.ref.SoftReference

object V2RayServiceManager {

    private val coreController: CoreController = V2RayNativeManager.newCoreController(CoreCallback())
    private val mMsgReceive = ReceiveMessageHandler()
    private var currentConfig: ProfileItem? = null
    private val lifecycleEpoch = java.util.concurrent.atomic.AtomicLong(0L)
    private val watchdogHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var stopWatchdogRunnable: Runnable? = null
    private var restartRunnable: Runnable? = null

    @Volatile
    private var isHotSwapping = false

    private fun cancelPendingLifecycleCallbacks() {
        stopWatchdogRunnable?.let { watchdogHandler.removeCallbacks(it) }
        stopWatchdogRunnable = null
        restartRunnable?.let { watchdogHandler.removeCallbacks(it) }
        restartRunnable = null
    }

    fun isKillswitchHoldActive(): Boolean =
        MmkvManager.decodeSettingsBool(AppConfig.PREF_VPN_KILLSWITCH_HOLD, false)

    private fun stopCoreLoopForHotSwap() {
        AndroidMultiTunnelManager.onDisconnected()
        if (!coreController.isRunning) return
        isHotSwapping = true
        try {
            coreController.stopLoop()
        } catch (e: Exception) {
            Log.e(AppConfig.TAG, "stopCoreLoopForHotSwap: failed to stop core", e)
        } finally {
            isHotSwapping = false
        }
    }

    var serviceControl: SoftReference<ServiceControl>? = null
        set(value) {
            field = value
            V2RayNativeManager.initCoreEnv(value?.get()?.getService())
        }

    /**
     * Starts the V2Ray service from a toggle action.
     * @param context The context from which the service is started.
     * @return True if the service was started successfully, false otherwise.
     */
    fun startVServiceFromToggle(context: Context): Boolean {
        if (MmkvManager.getSelectServer().isNullOrEmpty()) {
            context.toast(R.string.app_tile_first_use)
            return false
        }
        startContextService(context)
        return true
    }

    /**
     * Starts the V2Ray service.
     * @param context The context from which the service is started.
     * @param guid The GUID of the server configuration to use (optional).
     */
    fun startVService(context: Context, guid: String? = null) {
        if (guid != null) {
            MmkvManager.setSelectServer(guid)
        }
        startContextService(context)
    }

    /**
     * Stops the V2Ray service.
     * @param context The context from which the service is stopped.
     * @param scheduleWatchdog Whether to schedule a delayed cleanup watchdog if TUN lingers.
     */
    fun stopVService(context: Context, scheduleWatchdog: Boolean = true) {
        val appContext = context.applicationContext
        val epoch = lifecycleEpoch.incrementAndGet()
        cancelPendingLifecycleCallbacks()
        Log.i(AppConfig.TAG, "stopVService called (epoch=$epoch, scheduleWatchdog=$scheduleWatchdog)")
        MessageUtil.sendMsg2Service(appContext, AppConfig.MSG_STATE_STOP, "")

        // Надежный fallback: явно просим систему остановить сервисы через Context
        try {
            appContext.stopService(Intent(appContext, V2RayVpnService::class.java))
            appContext.stopService(Intent(appContext, V2RayProxyOnlyService::class.java))
        } catch (e: Exception) {
            Log.e(AppConfig.TAG, "stopVService fallback stopService failed", e)
        }

        // Немедленно синхронизируем состояние в MMKV, скрываем уведомления и оповещаем UI,
        // чтобы кнопка "Стоп" гарантированно сработала даже если сервис в фоне уже был убит ОС
        MmkvManager.encodeSettings(AppConfig.PREF_IS_SERVICE_RUNNING, false)
        MmkvManager.encodeSettings(AppConfig.PREF_VPN_KILLSWITCH_HOLD, false)
        MmkvManager.encodeRunningServerConfig(null)
        MmkvManager.encodeCoreDelayResult(-1L)
        NotificationManager.setKillswitchHoldState(false)
        NotificationManager.cancelNotification()
        MessageUtil.sendMsg2UI(appContext, AppConfig.MSG_STATE_STOP_SUCCESS, "")

        if (scheduleWatchdog) {
            // Сторожевой таймер: если через 500 мс интерфейс tun всё еще висит в системе
            // и новый старт за это время не запрашивался, принудительно подчищаем подпроцесс демона.
            val runnable = Runnable {
                stopWatchdogRunnable = null
                if (lifecycleEpoch.get() != epoch) {
                    Log.d(AppConfig.TAG, "stopVService watchdog cancelled: superseded epoch (expected=$epoch, current=${lifecycleEpoch.get()})")
                    return@Runnable
                }
                if (MmkvManager.decodeSettingsBool(AppConfig.PREF_IS_SERVICE_RUNNING, false)) {
                    Log.d(AppConfig.TAG, "stopVService watchdog skipped: service is running again")
                    return@Runnable
                }
                if (NetworkManager.hasTunInterface()) {
                    Log.w(AppConfig.TAG, "stopVService watchdog: detected lingering TUN interface after stop, killing daemon process")
                    killDaemonProcess(appContext)
                }
            }
            stopWatchdogRunnable = runnable
            watchdogHandler.postDelayed(runnable, 500L)
        }
    }

    /**
     * Корректно перезапускает сервис без гонки со сторожевым таймером остановки.
     */
    fun restartVService(context: Context) {
        val appContext = context.applicationContext
        val epoch = lifecycleEpoch.incrementAndGet()
        cancelPendingLifecycleCallbacks()
        if (isRunning()) {
            Log.i(AppConfig.TAG, "restartVService: requesting MSG_STATE_RESTART (epoch=$epoch)")
            MessageUtil.sendMsg2Service(appContext, AppConfig.MSG_STATE_RESTART, "")
            // Fallback на случай, если сервис не получил IPC-сообщение: если через 900 мс не работает, стартуем заново
            val fallback = Runnable {
                restartRunnable = null
                if (lifecycleEpoch.get() != epoch) return@Runnable
                if (!MmkvManager.decodeSettingsBool(AppConfig.PREF_IS_SERVICE_RUNNING, false)) {
                    Log.w(AppConfig.TAG, "restartVService fallback: service did not restart, starting directly")
                    startVService(appContext)
                }
            }
            restartRunnable = fallback
            watchdogHandler.postDelayed(fallback, 1500L)
        } else {
            Log.i(AppConfig.TAG, "restartVService: service is not running, starting directly")
            startVService(appContext)
        }
    }

    /**
     * Проверяет, жив ли отдельный процесс демона :RunSoLibV2RayDaemon.
     */
    fun isDaemonProcessAlive(context: Context): Boolean {
        return try {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
            val daemonProcName = "${context.packageName}:RunSoLibV2RayDaemon"
            am?.runningAppProcesses?.any { it.processName == daemonProcName } == true
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Завершает процесс демона :RunSoLibV2RayDaemon, если он завис или удерживает мертвый tun.
     * Поскольку процессы имеют одинаковый UID приложения, killProcess легален и не требует root.
     */
    fun killDaemonProcess(context: Context) {
        try {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
            val daemonProcName = "${context.packageName}:RunSoLibV2RayDaemon"
            am?.runningAppProcesses?.forEach { proc ->
                if (proc.processName == daemonProcName && proc.pid != android.os.Process.myPid()) {
                    Log.i(AppConfig.TAG, "Killing daemon process: ${proc.processName} (pid=${proc.pid})")
                    android.os.Process.killProcess(proc.pid)
                }
            }
        } catch (e: Exception) {
            Log.e(AppConfig.TAG, "Failed to kill daemon process", e)
        }
    }

    /**
     * Принудительно очищает зависший VPN (зомби tun-интерфейс).
     * Если процесс :RunSoLibV2RayDaemon уже не запущен (например, активен сторонний VPN),
     * не вызывает stopService/broadcast, чтобы не будить пустой процесс демона.
     */
    fun forceCleanupZombieVpn(context: Context) {
        val appContext = context.applicationContext
        if (isDaemonProcessAlive(appContext)) {
            Log.w(AppConfig.TAG, "forceCleanupZombieVpn: Cleaning up dead/zombie VPN daemon process")
            stopVService(appContext, scheduleWatchdog = false)
            killDaemonProcess(appContext)
        } else {
            Log.w(AppConfig.TAG, "forceCleanupZombieVpn: No daemon process running (possible external VPN tun), clearing stale state without waking daemon")
            lifecycleEpoch.incrementAndGet()
            cancelPendingLifecycleCallbacks()
            MmkvManager.encodeSettings(AppConfig.PREF_IS_SERVICE_RUNNING, false)
            MmkvManager.encodeSettings(AppConfig.PREF_VPN_KILLSWITCH_HOLD, false)
            MmkvManager.encodeRunningServerConfig(null)
            MmkvManager.encodeCoreDelayResult(-1L)
            NotificationManager.setKillswitchHoldState(false)
            NotificationManager.cancelNotification()
        }
    }

    /**
     * Checks if the V2Ray service is running.
     * Supports both daemon process and main/UI process via MMKV and OS/VPN checks.
     * @return True if the service is running, false otherwise.
     */
    fun isRunning(): Boolean {
        if (coreController.isRunning) return true
        if (!MmkvManager.decodeSettingsBool(AppConfig.PREF_IS_SERVICE_RUNNING, false)) {
            return false
        }
        val isAlive = isRealServiceAlive()
        if (!isAlive) {
            Log.w(AppConfig.TAG, "isRunning: PREF_IS_SERVICE_RUNNING is true, but real service is dead. Self-healing...")
            MmkvManager.encodeSettings(AppConfig.PREF_IS_SERVICE_RUNNING, false)
            NotificationManager.cancelNotification()
        }
        return isAlive
    }

    /**
     * Асинхронная проверка состояния сервиса на IO-диспетчере (включая TCP-пробу порта в Proxy only).
     */
    suspend fun isRunningAsync(): Boolean = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        isRunning()
    }

    private fun isRealServiceAlive(): Boolean {
        return try {
            val app = com.kiktor.v2whitelist.AngApplication.application
            if (!isDaemonProcessAlive(app)) {
                return false
            }

            if (SettingsManager.isVpnMode()) {
                if (NetworkManager.hasTunInterface()) {
                    return true
                }
                val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
                val isVpnActive = cm?.allNetworks?.any { net ->
                    cm.getNetworkCapabilities(net)?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN) == true
                } == true
                isVpnActive
            } else {
                // Socket.connect() на главном потоке бросает NetworkOnMainThreadException;
                // при живом процессе :RunSoLibV2RayDaemon точную TCP-проверку выполняем только вне UI-потока.
                if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
                    true
                } else {
                    val socksPort = SettingsManager.getSocksPort()
                    SmartConnectManager.isProxyRunning(socksPort)
                }
            }
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Gets the name of the currently running server.
     * @return The name of the running server.
     */
    fun getRunningServerName() = currentConfig?.remarks.orEmpty()

    fun getCurrentConfig(): ProfileItem? = currentConfig

    fun measureDelay(url: String = SettingsManager.getDelayTestUrl()): Long {
        if (!coreController.isRunning) return -1L
        return try {
            coreController.measureDelay(url)
        } catch (e: Exception) {
            -1L
        }
    }

    /**
     * Измеряет задержку через активный туннель Xray даже из UI-процесса (через IPC к :RunSoLibV2RayDaemon).
     * Если [hideTunnel] выключен и IPC не ответил, откатывается на проверку через локальный SOCKS5.
     */
    suspend fun measureDelayCrossProcess(context: Context, timeoutMs: Long = 5000L): Long {
        if (coreController.isRunning) {
            val urls = listOf(
                SettingsManager.getDelayTestUrl(),
                SettingsManager.getDelayTestUrl(true),
                "https://cp.cloudflare.com/generate_204",
                "https://www.google.com/generate_204"
            ).distinct()
            for (u in urls) {
                val res = measureDelay(u)
                if (res > 0) return res
            }
            return -1L
        }

        if (!isRunning()) return -1L

        val (_, beforeTs) = MmkvManager.decodeCoreDelayResult()
        MessageUtil.sendMsg2Service(context, AppConfig.MSG_MEASURE_DELAY, "silent")

        val deadline = android.os.SystemClock.elapsedRealtime() + timeoutMs.coerceAtLeast(1500L)
        while (android.os.SystemClock.elapsedRealtime() < deadline) {
            delay(100L)
            val (delayMs, ts) = MmkvManager.decodeCoreDelayResult()
            if (ts > beforeTs) {
                if (delayMs > 0) return delayMs
                break
            }
        }

        val hideTunnel = SettingsManager.isVpnMode() && !SettingsManager.isUsingHevTun() && SettingsManager.isHideTunnelEnabled()
        if (!hideTunnel) {
            val socksPort = SettingsManager.getSocksPort()
            if (socksPort > 0) {
                val (socksDelay, _) = SpeedtestManager.testConnection(context, socksPort, timeoutMs.toInt())
                if (socksDelay > 0) return socksDelay
            }
        }
        return -1L
    }

    @Volatile
    private var lastLanToastTime = 0L

    /**
     * Показывает предупреждающий toast на 3.5 секунды, если включена раздача прокси в LAN.
     */
    fun notifyLanSharingIfEnabled(context: Context?, force: Boolean = false) {
        val ctx = context ?: return
        if (!MmkvManager.decodeSettingsBool(AppConfig.PREF_PROXY_SHARING, false)) return
        val now = System.currentTimeMillis()
        if (!force && now - lastLanToastTime < 2500L) return
        lastLanToastTime = now
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            try {
                val msg = ctx.getString(R.string.toast_lan_sharing_warning)
                es.dmoral.toasty.Toasty.warning(ctx, msg, android.widget.Toast.LENGTH_LONG, true).show()
            } catch (_: Exception) {
                try {
                    val msg = ctx.getString(R.string.toast_lan_sharing_warning)
                    android.widget.Toast.makeText(ctx, msg, android.widget.Toast.LENGTH_LONG).show()
                } catch (_: Exception) { }
            }
        }
    }

    /**
     * Starts the context service for V2Ray.
     * Chooses between VPN service or Proxy-only service based on user settings.
     * @param context The context from which the service is started.
     */
    private fun startContextService(context: Context) {
        lifecycleEpoch.incrementAndGet()
        cancelPendingLifecycleCallbacks()
        // Не делаем ранний выход при coreController.isRunning — startCoreLoop сам разберётся.
        // Ранний выход здесь был причиной бага: сервис стартовал, но startCoreLoop видел
        // isRunning==true и возвращал false, что вызывало мгновенную остановку VPN.
        Log.d(AppConfig.TAG, "startContextService: coreController.isRunning=${coreController.isRunning}")
        val guid = MmkvManager.getSelectServer() ?: run {
            Log.w(AppConfig.TAG, "startContextService: no selected server, aborting")
            return
        }
        val config = MmkvManager.decodeServerConfig(guid) ?: run {
            Log.w(AppConfig.TAG, "startContextService: failed to decode server config for guid=$guid")
            return
        }
        if (config.configType != EConfigType.CUSTOM
            && config.configType != EConfigType.POLICYGROUP
            && !Utils.isValidUrl(config.server)
            && !Utils.isPureIpAddress(config.server.orEmpty())
        ) {
            Log.w(AppConfig.TAG, "startContextService: invalid server address '${config.server}', aborting")
            return
        }

        GlobalScope.launch(Dispatchers.Main) {
            if (MmkvManager.decodeSettingsBool(AppConfig.PREF_PROXY_SHARING, false)) {
                notifyLanSharingIfEnabled(context, force = true)
            }
        }
        val intent = if (SettingsManager.isVpnMode()) {
            Intent(context.applicationContext, V2RayVpnService::class.java)
        } else {
            Intent(context.applicationContext, V2RayProxyOnlyService::class.java)
        }
        Log.i(AppConfig.TAG, "startContextService: launching foreground service for guid=$guid")
        ContextCompat.startForegroundService(context, intent)
    }

    /**
     * Refer to the official documentation for [registerReceiver](https://developer.android.com/reference/androidx/core/content/ContextCompat#registerReceiver(android.content.Context,android.content.BroadcastReceiver,android.content.IntentFilter,int):
     * `registerReceiver(Context, BroadcastReceiver, IntentFilter, int)`.
     * Starts the V2Ray core service.
     */
    fun startCoreLoop(vpnInterface: ParcelFileDescriptor?): Boolean {
        Log.i(AppConfig.TAG, "startCoreLoop: called, coreController.isRunning=${coreController.isRunning}")

        // Исправление бага: если ядро считает себя запущенным — принудительно останавливаем его
        // перед новым стартом. Раньше здесь был `return false`, что вызывало мгновенную остановку
        // VPN т.к. startService() → stopAllService() при false.
        if (coreController.isRunning) {
            Log.w(AppConfig.TAG, "startCoreLoop: core is already running, stopping it first...")
            stopCoreLoopForHotSwap()
            Thread.sleep(200L)
            Log.i(AppConfig.TAG, "startCoreLoop: old core stopped successfully")
        }

        val service = getService() ?: run {
            Log.e(AppConfig.TAG, "startCoreLoop: service is null, aborting")
            MmkvManager.encodeSettings(AppConfig.PREF_IS_SERVICE_RUNNING, false)
            NotificationManager.cancelNotification()
            return false
        }
        val guid = MmkvManager.getSelectServer() ?: run {
            Log.e(AppConfig.TAG, "startCoreLoop: no selected server, aborting")
            MmkvManager.encodeSettings(AppConfig.PREF_IS_SERVICE_RUNNING, false)
            MessageUtil.sendMsg2UI(service, AppConfig.MSG_STATE_START_FAILURE, "")
            NotificationManager.cancelNotification()
            return false
        }
        val config = MmkvManager.decodeServerConfig(guid) ?: run {
            Log.e(AppConfig.TAG, "startCoreLoop: failed to decode config for guid=$guid")
            MmkvManager.encodeSettings(AppConfig.PREF_IS_SERVICE_RUNNING, false)
            MessageUtil.sendMsg2UI(service, AppConfig.MSG_STATE_START_FAILURE, "")
            NotificationManager.cancelNotification()
            return false
        }
        Log.d(AppConfig.TAG, "startCoreLoop: building config for '${config.remarks}' (guid=$guid)")
        val result = V2rayConfigManager.getV2rayConfig(service, guid)
        if (!result.status) {
            Log.e(AppConfig.TAG, "startCoreLoop: V2rayConfigManager returned invalid config for guid=$guid")
            MmkvManager.encodeSettings(AppConfig.PREF_IS_SERVICE_RUNNING, false)
            MessageUtil.sendMsg2UI(service, AppConfig.MSG_STATE_START_FAILURE, "")
            NotificationManager.cancelNotification()
            return false
        }

        try {
            val mFilter = IntentFilter(AppConfig.BROADCAST_ACTION_SERVICE)
            mFilter.addAction(Intent.ACTION_SCREEN_ON)
            mFilter.addAction(Intent.ACTION_SCREEN_OFF)
            mFilter.addAction(Intent.ACTION_USER_PRESENT)
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M) {
                mFilter.addAction(android.os.PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED)
            }
            ContextCompat.registerReceiver(service, mMsgReceive, mFilter, Utils.receiverFlags())
        } catch (e: Exception) {
            Log.d(AppConfig.TAG, "startCoreLoop: Failed to register broadcast receiver (may already be registered)", e)
            // Не возвращаем false — ресивер мог уже быть зарегистрирован (при switch server)
        }

        currentConfig = config
        MmkvManager.encodeRunningServerConfig(config)
        var tunFd = vpnInterface?.fd ?: 0
        Log.d(AppConfig.TAG, "startCoreLoop: tunFd=$tunFd, isUsingHevTun=${SettingsManager.isUsingHevTun()}")
        if (SettingsManager.isUsingHevTun()) {
            tunFd = 0
        }

        try {
            Log.i(AppConfig.TAG, "startCoreLoop: calling coreController.startLoop()")
            NotificationManager.showNotification(currentConfig)
            coreController.startLoop(result.content, tunFd)
        } catch (e: Exception) {
            Log.e(AppConfig.TAG, "startCoreLoop: Failed to start Core loop", e)
            MmkvManager.encodeSettings(AppConfig.PREF_IS_SERVICE_RUNNING, false)
            MessageUtil.sendMsg2UI(service, AppConfig.MSG_STATE_START_FAILURE, "")
            NotificationManager.cancelNotification()
            return false
        }

        if (coreController.isRunning == false) {
            Log.e(AppConfig.TAG, "startCoreLoop: core did not start (isRunning=false after startLoop)")
            MmkvManager.encodeSettings(AppConfig.PREF_IS_SERVICE_RUNNING, false)
            MessageUtil.sendMsg2UI(service, AppConfig.MSG_STATE_START_FAILURE, "")
            NotificationManager.cancelNotification()
            return false
        }

        MmkvManager.encodeSettings(AppConfig.PREF_VPN_KILLSWITCH_HOLD, false)
        NotificationManager.setKillswitchHoldState(false)
        MmkvManager.encodeSettings(AppConfig.PREF_IS_SERVICE_RUNNING, true)
        Log.i(AppConfig.TAG, "startCoreLoop: core started successfully for '${config.remarks}'")
        try {
            MessageUtil.sendMsg2UI(service, AppConfig.MSG_STATE_START_SUCCESS, "")
            NotificationManager.startSpeedNotification(currentConfig)
            startFailoverMonitor()
            AndroidMultiTunnelManager.onConnected(service.applicationContext, guid, config.remarks)
            AndroidEsapManager.onSessionStarted(service.applicationContext, guid, config)
            notifyLanSharingIfEnabled(service)
        } catch (e: Exception) {
            Log.e(AppConfig.TAG, "startCoreLoop: Failed to send startup notifications", e)
            return false
        }
        return true
    }

    /**
     * Stops the V2Ray core service.
     * Unregisters broadcast receivers, stops notifications, and shuts down plugins.
     * @return True if the core was stopped successfully, false otherwise.
     */
    /**
     * Переводит VPN в режим удержания пустого TUN (Killswitch):
     * останавливает только Xray-ядро, не закрывая mInterface и сервис,
     * чтобы трафик не утекал напрямую до восстановления рабочего сервера.
     */
    fun enterKillswitchHold(service: Service) {
        Log.w(AppConfig.TAG, "enterKillswitchHold: holding TUN interface without active core")
        MmkvManager.encodeSettings(AppConfig.PREF_VPN_KILLSWITCH_HOLD, true)
        MmkvManager.encodeSettings(AppConfig.PREF_IS_SERVICE_RUNNING, true)
        stopCoreLoopForHotSwap()
        NotificationManager.setKillswitchHoldState(true)
        SmartFailoverManager.startKillswitchRecoveryLoop(service)
    }

    fun stopCoreLoop(): Boolean {
        Log.i(AppConfig.TAG, "stopCoreLoop: called, coreController.isRunning=${coreController.isRunning}")
        MmkvManager.encodeSettings(AppConfig.PREF_IS_SERVICE_RUNNING, false)
        MmkvManager.encodeSettings(AppConfig.PREF_VPN_KILLSWITCH_HOLD, false)
        MmkvManager.encodeRunningServerConfig(null)
        MmkvManager.encodeCoreDelayResult(-1L)
        currentConfig = null
        NotificationManager.setKillswitchHoldState(false)
        
        SmartFailoverManager.stopFailoverMonitor()
        AndroidMultiTunnelManager.onDisconnected()
        getService()?.applicationContext?.let { ctx ->
            AndroidEsapManager.onSessionEnded(ctx, endedByFailure = false)
        }

        if (coreController.isRunning) {
            Log.i(AppConfig.TAG, "stopCoreLoop: stopping V2Ray core loop synchronously...")
            try {
                coreController.stopLoop()
                Log.i(AppConfig.TAG, "stopCoreLoop: core stopped successfully")
            } catch (e: Exception) {
                Log.e(AppConfig.TAG, "stopCoreLoop: Failed to stop V2Ray loop", e)
            }
        } else {
            Log.d(AppConfig.TAG, "stopCoreLoop: core was not running, skipping stopLoop")
        }

        val service = getService()
        if (service != null) {
            MessageUtil.sendMsg2UI(service, AppConfig.MSG_STATE_STOP_SUCCESS, "")
            NotificationManager.cancelNotification()
            try {
                service.unregisterReceiver(mMsgReceive)
            } catch (e: Exception) {
                Log.d(AppConfig.TAG, "stopCoreLoop: Failed to unregister broadcast receiver (may already be unregistered)", e)
            }
        } else {
            val app = com.kiktor.v2whitelist.AngApplication.application
            MessageUtil.sendMsg2UI(app, AppConfig.MSG_STATE_STOP_SUCCESS, "")
            NotificationManager.cancelNotification()
        }

        return true
    }

    private val queryAllStatsMethod: java.lang.reflect.Method? by lazy {
        runCatching { coreController.javaClass.getMethod("queryAllOutboundTrafficStats") }.getOrNull()
    }

    private val addOutboundsJsonMethod: java.lang.reflect.Method? by lazy {
        runCatching { coreController.javaClass.getMethod("addOutboundsJson", String::class.java) }.getOrNull()
    }

    private val removeOutboundMethod: java.lang.reflect.Method? by lazy {
        runCatching { coreController.javaClass.getMethod("removeOutbound", String::class.java) }.getOrNull()
    }

    private val overrideBalancerTargetMethod: java.lang.reflect.Method? by lazy {
        runCatching {
            coreController.javaClass.getMethod("overrideBalancerTarget", String::class.java, String::class.java)
        }.getOrNull()
    }

    private val measureOutboundDelayMethod: java.lang.reflect.Method? by lazy {
        runCatching {
            coreController.javaClass.getMethod("measureOutboundDelay", String::class.java, String::class.java)
        }.getOrNull()
    }

    fun isMultiTunnelRuntimeSupported(): Boolean {
        return addOutboundsJsonMethod != null &&
            removeOutboundMethod != null &&
            overrideBalancerTargetMethod != null &&
            measureOutboundDelayMethod != null
    }

    fun addOutboundsJson(json: String): Boolean {
        val method = addOutboundsJsonMethod ?: return false
        if (!coreController.isRunning) return false
        return runCatching {
            method.invoke(coreController, json)
            true
        }.onFailure { e ->
            Log.w(AppConfig.TAG, "addOutboundsJson failed: ${e.cause?.message ?: e.message}")
        }.getOrDefault(false)
    }

    fun removeOutbound(tag: String): Boolean {
        val method = removeOutboundMethod ?: return false
        if (!coreController.isRunning) return false
        return runCatching {
            method.invoke(coreController, tag)
            true
        }.onFailure { e ->
            Log.w(AppConfig.TAG, "removeOutbound($tag) failed: ${e.cause?.message ?: e.message}")
        }.getOrDefault(false)
    }

    fun overrideBalancerTarget(balancerTag: String, targetTag: String): Boolean {
        val method = overrideBalancerTargetMethod ?: return false
        if (!coreController.isRunning) return false
        return runCatching {
            method.invoke(coreController, balancerTag, targetTag)
            true
        }.onFailure { e ->
            Log.w(AppConfig.TAG, "overrideBalancerTarget($balancerTag -> $targetTag) failed: ${e.cause?.message ?: e.message}")
        }.getOrDefault(false)
    }

    fun measureOutboundDelay(tag: String, url: String): Long {
        val method = measureOutboundDelayMethod ?: return -1L
        if (!coreController.isRunning) return -1L
        return runCatching {
            (method.invoke(coreController, tag, url) as? Number)?.toLong() ?: -1L
        }.getOrDefault(-1L)
    }

    fun updateActiveServerForMultiTunnel(
        guid: String,
        networkContext: com.kiktor.v2whitelist.core.domain.esap.EsapNetworkContext = AndroidEsapManager.resolveNetworkContext()
    ) {
        val profile = MmkvManager.decodeServerConfig(guid) ?: return
        currentConfig = profile
        MmkvManager.setSelectServer(guid)
        MmkvManager.encodeRunningServerConfig(profile)
        NotificationManager.showNotification(profile)
        getService()?.let { svc ->
            AndroidEsapManager.onSessionStarted(svc.applicationContext, guid, profile, networkContext = networkContext)
            MessageUtil.sendMsg2UI(svc, AppConfig.MSG_STATE_START_SUCCESS, "")
        }
    }

    private val legacyQueryStatsMethod: java.lang.reflect.Method? by lazy {
        runCatching {
            coreController.javaClass.getMethod("queryStats", String::class.java, String::class.java)
        }.getOrNull()
    }

    /**
     * Queries and resets uplink/downlink traffic statistics for outbound tags in one call
     * when supported by the native core, falling back to legacy per-tag queries otherwise.
     */
    fun queryOutboundTrafficStats(tags: Collection<String>): Map<Pair<String, String>, Long> {
        queryAllStatsMethod?.let { method ->
            val raw = runCatching { method.invoke(coreController) as? String }.getOrNull().orEmpty()
            if (raw.isEmpty()) return emptyMap()
            val result = HashMap<Pair<String, String>, Long>()
            for (entry in raw.split(';')) {
                if (entry.isEmpty()) continue
                val parts = entry.split(',')
                if (parts.size != 3) continue
                val value = parts[2].toLongOrNull() ?: continue
                result[parts[0] to parts[1]] = value
            }
            return result
        }

        val legacy = legacyQueryStatsMethod ?: return emptyMap()
        val result = HashMap<Pair<String, String>, Long>(tags.size * 2)
        for (tag in tags) {
            val up = runCatching { (legacy.invoke(coreController, tag, AppConfig.UPLINK) as? Number)?.toLong() }.getOrNull() ?: 0L
            val down = runCatching { (legacy.invoke(coreController, tag, AppConfig.DOWNLINK) as? Number)?.toLong() }.getOrNull() ?: 0L
            result[tag to AppConfig.UPLINK] = up
            result[tag to AppConfig.DOWNLINK] = down
        }
        return result
    }

    /**
     * Queries the statistics for a given tag and link.
     * @param tag The tag to query.
     * @param link The link to query.
     * @return The statistics value.
     */
    fun queryStats(tag: String, link: String): Long {
        legacyQueryStatsMethod?.let { legacy ->
            return runCatching { (legacy.invoke(coreController, tag, link) as? Number)?.toLong() }.getOrNull() ?: 0L
        }
        return queryOutboundTrafficStats(listOf(tag))[tag to link] ?: 0L
    }

    /**
     * Measures the connection delay for the current V2Ray configuration.
     * Tests with primary URL first, then falls back to alternative URL if needed.
     * Also fetches remote IP information if the delay test was successful.
     */
    private fun measureV2rayDelay(silent: Boolean = false) {
        if (coreController.isRunning == false) {
            MmkvManager.encodeCoreDelayResult(-1L)
            return
        }

        CoroutineScope(Dispatchers.IO).launch {
            val service = getService() ?: run {
                MmkvManager.encodeCoreDelayResult(-1L)
                return@launch
            }
            var time = -1L
            var errorStr = ""

            val urls = listOf(
                SettingsManager.getDelayTestUrl(),
                SettingsManager.getDelayTestUrl(true),
                "https://cp.cloudflare.com/generate_204",
                "https://www.google.com/generate_204"
            ).distinct()

            for (url in urls) {
                try {
                    val res = coreController.measureDelay(url)
                    if (res > 0) {
                        time = res
                        break
                    }
                } catch (e: Exception) {
                    Log.v(AppConfig.TAG, "Failed to measure delay with URL $url: ${e.message}")
                    errorStr = e.message?.substringAfter("\":") ?: "empty message"
                }
            }

            MmkvManager.encodeCoreDelayResult(time)
            if (silent) return@launch

            val result = if (time >= 0) {
                service.getString(R.string.connection_test_available, time)
            } else {
                service.getString(R.string.connection_test_error, errorStr)
            }
            MessageUtil.sendMsg2UI(service, AppConfig.MSG_MEASURE_DELAY_SUCCESS, result)

            val hideTunnel = SettingsManager.isVpnMode() && !SettingsManager.isUsingHevTun() && SettingsManager.isHideTunnelEnabled()
            // Only fetch IP info if the delay test was successful and local SOCKS is exposed
            if (time >= 0 && !hideTunnel) {
                SpeedtestManager.getRemoteIPInfo(isManual = !silent)?.let { ip ->
                    MessageUtil.sendMsg2UI(service, AppConfig.MSG_MEASURE_DELAY_SUCCESS, "$result\n$ip")
                }
            }
        }
    }

    /**
     * Starts a background job that monitors server connectivity and triggers failover.
     * Delegated to SmartFailoverManager.
     */
    private fun startFailoverMonitor() {
        val service = getService() ?: return
        SmartFailoverManager.startFailoverMonitor(service)
    }

    /**
     * Gets the current service instance.
     * @return The current service instance, or null if not available.
     */
    private fun getService(): Service? {
        return serviceControl?.get()?.getService()
    }

    /**
     * Core callback handler implementation for handling V2Ray core events.
     * Handles startup, shutdown, socket protection, and status emission.
     */
    private class CoreCallback : CoreCallbackHandler {
        /**
         * Called when V2Ray core starts up.
         * @return 0 for success, any other value for failure.
         */
        override fun startup(): Long {
            return 0
        }

        /**
         * Called when V2Ray core shuts down.
         * @return 0 for success, any other value for failure.
         */
        override fun shutdown(): Long {
            if (isHotSwapping) {
                Log.i(AppConfig.TAG, "CoreCallback: shutdown ignored during hot-swap / killswitch hold")
                return 0
            }
            Log.i(AppConfig.TAG, "CoreCallback: shutdown invoked")
            val serviceControl = serviceControl?.get()
            if (serviceControl == null) {
                Log.w(AppConfig.TAG, "CoreCallback: serviceControl is null, stopping services via application context fallback")
                try {
                    val app = com.kiktor.v2whitelist.AngApplication.application
                    app.stopService(Intent(app, V2RayVpnService::class.java))
                    app.stopService(Intent(app, V2RayProxyOnlyService::class.java))
                } catch (e: Exception) {
                    Log.e(AppConfig.TAG, "CoreCallback fallback stop failed", e)
                }
                return 0
            }
            return try {
                serviceControl.stopService()
                0
            } catch (e: Exception) {
                Log.e(AppConfig.TAG, "Failed to stop service in callback", e)
                -1
            }
        }

        /**
         * Called when V2Ray core emits status information.
         * @param l Status code.
         * @param s Status message.
         * @return Always returns 0.
         */
        override fun onEmitStatus(l: Long, s: String?): Long {
            return 0
        }
    }

    /**
     * Broadcast receiver for handling messages sent to the service.
     * Handles registration, service control, and screen events.
     */
    private class ReceiveMessageHandler : BroadcastReceiver() {
        /**
         * Handles received broadcast messages.
         * Processes service control messages and screen state changes.
         * @param ctx The context in which the receiver is running.
         * @param intent The intent being received.
         */
        override fun onReceive(ctx: Context?, intent: Intent?) {
            val serviceControl = serviceControl?.get()
            val key = intent?.getIntExtra("key", 0) ?: 0
            if (serviceControl == null) {
                if (key == AppConfig.MSG_STATE_STOP) {
                    Log.w(AppConfig.TAG, "onReceive: serviceControl is null on MSG_STATE_STOP, forcing fallback stopContextService")
                    ctx?.let { c ->
                        try {
                            val app = c.applicationContext
                            app.stopService(Intent(app, V2RayVpnService::class.java))
                            app.stopService(Intent(app, V2RayProxyOnlyService::class.java))
                        } catch (_: Exception) {}
                    }
                }
                return
            }
            when (key) {
                AppConfig.MSG_REGISTER_CLIENT -> {
                    if (coreController.isRunning) {
                        MessageUtil.sendMsg2UI(serviceControl.getService(), AppConfig.MSG_STATE_RUNNING, "")
                    } else {
                        MessageUtil.sendMsg2UI(serviceControl.getService(), AppConfig.MSG_STATE_NOT_RUNNING, "")
                    }
                }

                AppConfig.MSG_UNREGISTER_CLIENT -> {
                    // nothing to do
                }

                AppConfig.MSG_STATE_START -> {
                    // nothing to do
                }

                AppConfig.MSG_STATE_STOP -> {
                    Log.i(AppConfig.TAG, "Stop Service")
                    serviceControl.stopService()
                }

                AppConfig.MSG_STATE_PAUSE -> {
                    Log.i(AppConfig.TAG, "Pause Service")
                    val currentGuid = MmkvManager.getSelectServer()
                    if (!currentGuid.isNullOrBlank()) {
                        MmkvManager.encodeSettings(AppConfig.PREF_PAUSED_SERVER_GUID, currentGuid)
                    }
                    MmkvManager.encodeSettings(AppConfig.PREF_IS_PAUSED, true)
                    val remarks = currentConfig?.remarks
                    val serviceContext = serviceControl.getService().applicationContext
                    serviceControl.stopService()
                    android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                        NotificationManager.showPausedNotification(serviceContext, remarks)
                    }, 300L)
                }

                AppConfig.MSG_STATE_RESTART -> {
                    Log.i(AppConfig.TAG, "Restart Service")
                    val appCtx = serviceControl.getService().applicationContext
                    val restartEpoch = lifecycleEpoch.incrementAndGet()
                    cancelPendingLifecycleCallbacks()
                    serviceControl.stopService()
                    val runnable = Runnable {
                        restartRunnable = null
                        if (lifecycleEpoch.get() != restartEpoch) {
                            Log.d(AppConfig.TAG, "MSG_STATE_RESTART cancelled: superseded epoch")
                            return@Runnable
                        }
                        startVService(appCtx)
                    }
                    restartRunnable = runnable
                    watchdogHandler.postDelayed(runnable, 500L)
                }

                AppConfig.MSG_STATE_SWITCH_SERVER -> {
                    Log.i(AppConfig.TAG, "MSG_STATE_SWITCH_SERVER: switching server, coreRunning=${coreController.isRunning}")
                    val vpnInterface = serviceControl.getVpnInterface()
                    Log.d(AppConfig.TAG, "MSG_STATE_SWITCH_SERVER: vpnInterface=${vpnInterface?.fd}")
                    val guid = MmkvManager.getSelectServer()
                    Log.i(AppConfig.TAG, "MSG_STATE_SWITCH_SERVER: target guid=$guid")
                    SmartFailoverManager.stopFailoverMonitor()
        AndroidMultiTunnelManager.onDisconnected()
        getService()?.applicationContext?.let { ctx ->
            AndroidEsapManager.onSessionEnded(ctx, endedByFailure = false)
        }
                    if (coreController.isRunning) {
                        stopCoreLoopForHotSwap()
                        Log.i(AppConfig.TAG, "MSG_STATE_SWITCH_SERVER: old core stopped")
                    }
                    android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                        val currentControl = V2RayServiceManager.serviceControl?.get()
                        if (currentControl == null) {
                            Log.w(AppConfig.TAG, "MSG_STATE_SWITCH_SERVER: serviceControl became null before restart")
                            return@postDelayed
                        }
                        val activeVpnInterface = currentControl.getVpnInterface() ?: vpnInterface
                        Log.i(AppConfig.TAG, "MSG_STATE_SWITCH_SERVER: starting core loop after switch")
                        val success = startCoreLoop(activeVpnInterface)
                        Log.i(AppConfig.TAG, "MSG_STATE_SWITCH_SERVER: startCoreLoop result=$success")
                        if (!success) {
                            val killswitchOn = SettingsManager.isVpnMode() &&
                                activeVpnInterface != null &&
                                MmkvManager.decodeSettingsBool(AppConfig.PREF_VPN_KILLSWITCH, false)
                            if (killswitchOn) {
                                Log.w(AppConfig.TAG, "MSG_STATE_SWITCH_SERVER: startCoreLoop failed with Killswitch enabled, entering hold mode")
                                enterKillswitchHold(currentControl.getService())
                            } else {
                                Log.e(AppConfig.TAG, "MSG_STATE_SWITCH_SERVER: startCoreLoop failed, stopping service to prevent dead TUN interface")
                                currentControl.stopService()
                            }
                        } else {
                            notifyLanSharingIfEnabled(currentControl.getService(), force = true)
                        }
                    }, 300L) // Wait for core to fully release resources
                }

                AppConfig.MSG_MEASURE_DELAY -> {
                    val silent = intent?.getStringExtra("content") == "silent"
                    measureV2rayDelay(silent = silent)
                }

                AppConfig.MSG_MULTI_TUNNEL_SWITCH -> {
                    CoroutineScope(Dispatchers.IO).launch {
                        val svc = getService()
                        val instantSlot = AndroidMultiTunnelManager.tryInstantFailover("manual_switch")
                        if (instantSlot != null) {
                            Log.i("MultiTunnel", "IPC manual instant switch -> ${instantSlot.chainTag} (${instantSlot.serverRemarks})")
                            svc?.let { AndroidEsapManager.onSessionEnded(it.applicationContext, endedByFailure = false) }
                            updateActiveServerForMultiTunnel(instantSlot.serverGuid)
                            NotificationManager.cancelFailoverNotification()
                        } else {
                            Log.w("MultiTunnel", "IPC manual instant switch unavailable (no standby slots)")
                            svc?.let { MessageUtil.sendMsg2UI(it, AppConfig.MSG_MULTI_TUNNEL_SWITCH_FAILED, "") }
                        }
                    }
                }
            }

            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    Log.i(AppConfig.TAG, "SCREEN_OFF, stop querying stats")
                    NotificationManager.stopSpeedNotification(currentConfig)
                }

                Intent.ACTION_SCREEN_ON -> {
                    Log.i(AppConfig.TAG, "SCREEN_ON, start querying stats")
                    NotificationManager.startSpeedNotification(currentConfig)
                    SmartFailoverManager.triggerWakeupCheck(serviceControl.getService(), "SCREEN_ON")
                }

                Intent.ACTION_USER_PRESENT -> {
                    Log.i(AppConfig.TAG, "USER_PRESENT, triggering wakeup check")
                    SmartFailoverManager.triggerWakeupCheck(serviceControl.getService(), "USER_PRESENT")
                }

                else -> {
                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M &&
                        intent?.action == android.os.PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED
                    ) {
                        val pm = serviceControl.getService().getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
                        if (pm != null && !pm.isDeviceIdleMode) {
                            Log.i(AppConfig.TAG, "DOZE_EXIT, triggering wakeup check")
                            SmartFailoverManager.triggerWakeupCheck(serviceControl.getService(), "DOZE_EXIT")
                        }
                    }
                }
            }
        }
    }
}