package com.kiktor.v2whitelist.handler

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import com.kiktor.v2whitelist.AppConfig
import com.kiktor.v2whitelist.R
import com.kiktor.v2whitelist.dto.ProfileItem
import com.kiktor.v2whitelist.extension.toSpeedString
import com.kiktor.v2whitelist.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.min

object NotificationManager {
    private const val NOTIFICATION_ID = 1
    private const val NOTIFICATION_ID_PAUSED = 2
    private const val NOTIFICATION_PENDING_INTENT_CONTENT = 0
    private const val NOTIFICATION_PENDING_INTENT_STOP_V2RAY = 1
    private const val NOTIFICATION_PENDING_INTENT_RESTART_V2RAY = 2
    private const val NOTIFICATION_PENDING_INTENT_PAUSE_V2RAY = 3
    private const val NOTIFICATION_PENDING_INTENT_RESUME_V2RAY = 4
    private const val NOTIFICATION_PENDING_INTENT_NEXT = 5
    private const val NOTIFICATION_ICON_THRESHOLD = 3000

    private var lastQueryTime = 0L
    private var mBuilder: NotificationCompat.Builder? = null
    private var speedNotificationJob: Job? = null
    private var mNotificationManager: NotificationManager? = null

    @Volatile
    private var currentServerRemarks: String = ""

    @Volatile
    private var isNetworkOffline: Boolean = false

    @Volatile
    private var isKillswitchHold: Boolean = false

    /** Live speed in bytes/sec: Pair(rx, tx). Collected by GeekModeViewModel. */
    val speedFlow = kotlinx.coroutines.flow.MutableSharedFlow<Pair<Double, Double>>(replay = 1, extraBufferCapacity = 8)

    /**
     * Starts the speed notification.
     * @param currentConfig The current profile configuration.
     */
    fun startSpeedNotification(currentConfig: ProfileItem?) {
        if (MmkvManager.decodeSettingsBool(AppConfig.PREF_SPEED_ENABLED) != true) {
            // Если уведомление скорости выключено, но Smart Failover активен — всё равно запускаем сборщик
            val smartFailoverActive = MmkvManager.decodeSettingsBool(AppConfig.PREF_AUTO_FAILOVER, true) &&
                    MmkvManager.decodeSettingsBool(AppConfig.PREF_SMART_FAILOVER_ENABLED, true)
            if (!smartFailoverActive) return
        }
        if (speedNotificationJob != null || V2RayServiceManager.isRunning() == false) return

        val showSpeedNotification = MmkvManager.decodeSettingsBool(AppConfig.PREF_SPEED_ENABLED, false)
        val smartFailoverActive = MmkvManager.decodeSettingsBool(AppConfig.PREF_AUTO_FAILOVER, true) &&
                MmkvManager.decodeSettingsBool(AppConfig.PREF_SMART_FAILOVER_ENABLED, true)
        val loopIntervalMs = if (smartFailoverActive) 1000L else 3000L

        lastQueryTime = System.currentTimeMillis()
        var lastZeroSpeed = false
        val outboundTags = currentConfig?.getAllOutboundTags()
        outboundTags?.remove(AppConfig.TAG_DIRECT)
        var tickCount = 0

        speedNotificationJob = CoroutineScope(Dispatchers.IO).launch {
            while (isActive) {
                val queryTime = System.currentTimeMillis()
                val sinceLastQueryInSeconds = ((queryTime - lastQueryTime) / 1000.0).coerceAtLeast(0.1)
                var proxyTotal = 0L
                var proxyUpSum = 0L
                var proxyDownSum = 0L
                val text = StringBuilder()
                val activeTags = LinkedHashSet<String>()
                outboundTags?.let { activeTags.addAll(it) }
                activeTags.addAll(AndroidMultiTunnelManager.activeChainTags())
                val allStatsTags = buildList {
                    addAll(activeTags)
                    add(AppConfig.TAG_DIRECT)
                }
                val stats = V2RayServiceManager.queryOutboundTrafficStats(allStatsTags)
                for ((pair, _) in stats) {
                    val tag = pair.first
                    if (tag.startsWith(com.kiktor.v2whitelist.core.domain.multitunnel.MultiTunnelConstants.CHAIN_TAG_PREFIX)) {
                        activeTags.add(tag)
                    }
                }
                activeTags.forEach {
                    val up = stats[it to AppConfig.UPLINK] ?: 0L
                    val down = stats[it to AppConfig.DOWNLINK] ?: 0L
                    if (up + down > 0) {
                        if (showSpeedNotification) {
                            appendSpeedString(text, it, up / sinceLastQueryInSeconds, down / sinceLastQueryInSeconds)
                        }
                        proxyTotal += up + down
                    }
                    proxyUpSum += up
                    proxyDownSum += down
                }
                val directUplink = stats[AppConfig.TAG_DIRECT to AppConfig.UPLINK] ?: 0L
                val directDownlink = stats[AppConfig.TAG_DIRECT to AppConfig.DOWNLINK] ?: 0L
                val zeroSpeed = proxyTotal == 0L && directUplink == 0L && directDownlink == 0L

                val proxyUpRate = proxyUpSum / sinceLastQueryInSeconds
                val proxyDownRate = proxyDownSum / sinceLastQueryInSeconds

                // Live traffic sampling for Smart Failover stall detection
                SmartFailoverManager.onTrafficSample(getService(), proxyUpRate, proxyDownRate)

                // Emit live speed for Geek Mode (every 1s if smart failover is active)
                val rxSpeed = (proxyTotal + directDownlink) / sinceLastQueryInSeconds
                val txSpeed = (directUplink + proxyUpSum) / sinceLastQueryInSeconds
                speedFlow.tryEmit(Pair(rxSpeed, txSpeed))

                tickCount++
                if (showSpeedNotification && !isNetworkOffline && (tickCount % 3 == 0 || !smartFailoverActive)) {
                    if (!zeroSpeed || !lastZeroSpeed) {
                        if (proxyTotal == 0L) {
                            appendSpeedString(text, outboundTags?.firstOrNull(), 0.0, 0.0)
                        }
                        appendSpeedString(
                            text, AppConfig.TAG_DIRECT, directUplink / sinceLastQueryInSeconds,
                            directDownlink / sinceLastQueryInSeconds
                        )
                        updateNotification(text.toString(), proxyTotal, directDownlink + directUplink)
                    }
                }
                lastZeroSpeed = zeroSpeed
                lastQueryTime = queryTime
                delay(loopIntervalMs)
            }
        }
    }

    /**
     * Shows the notification.
     * @param currentConfig The current profile configuration.
     */
    fun showNotification(currentConfig: ProfileItem?, providedService: Service? = null) {
        val service = providedService ?: getService() ?: return
        cancelPausedNotification(service.applicationContext)

        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT

        val startMainIntent = Intent(service, MainActivity::class.java)
        val contentPendingIntent = PendingIntent.getActivity(service, NOTIFICATION_PENDING_INTENT_CONTENT, startMainIntent, flags)

        val stopV2RayIntent = Intent(service, com.kiktor.v2whitelist.receiver.NotificationReceiver::class.java).apply {
            action = com.kiktor.v2whitelist.receiver.NotificationReceiver.ACTION_STOP
        }
        val stopV2RayPendingIntent = PendingIntent.getBroadcast(service, NOTIFICATION_PENDING_INTENT_STOP_V2RAY, stopV2RayIntent, flags)

        val restartV2RayIntent = Intent(service, com.kiktor.v2whitelist.receiver.NotificationReceiver::class.java).apply {
            action = com.kiktor.v2whitelist.receiver.NotificationReceiver.ACTION_RESTART
        }
        val restartV2RayPendingIntent = PendingIntent.getBroadcast(service, NOTIFICATION_PENDING_INTENT_RESTART_V2RAY, restartV2RayIntent, flags)

        val nextIntent = Intent(service, com.kiktor.v2whitelist.receiver.NotificationReceiver::class.java).apply {
            action = com.kiktor.v2whitelist.receiver.NotificationReceiver.ACTION_NEXT
        }
        val nextPendingIntent = PendingIntent.getBroadcast(service, NOTIFICATION_PENDING_INTENT_NEXT, nextIntent, flags)

        val channelId =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                createNotificationChannel(service)
            } else {
                ""
            }

        val remarks = currentConfig?.remarks ?: service.getString(R.string.notification_content_connecting)
        currentServerRemarks = remarks
        isNetworkOffline = SmartFailoverManager.isPhysicalNetworkOffline.value

        mBuilder = NotificationCompat.Builder(service, channelId)
            .setSmallIcon(R.drawable.ic_stat_name)
            .setContentTitle(remarks)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setOngoing(true)
            .setShowWhen(false)
            .setOnlyAlertOnce(true)
            .setContentIntent(contentPendingIntent)
            .addAction(
                R.drawable.ic_qu_switch_24dp,
                service.getString(R.string.notification_action_switch_server),
                nextPendingIntent
            )
            .addAction(
                R.drawable.ic_stop_24dp,
                service.getString(R.string.notification_action_stop_v2ray),
                stopV2RayPendingIntent
            )
            .addAction(
                R.drawable.ic_restore_24dp,
                service.getString(R.string.notification_action_restart_v2ray),
                restartV2RayPendingIntent
            )

        if (isNetworkOffline) {
            mBuilder?.let { applyOfflineStyleToBuilder(service, it) }
        }

        service.startForeground(NOTIFICATION_ID, mBuilder?.build())
    }

    /**
     * Shows a standalone notification when VPN is paused.
     */
    fun showPausedNotification(context: Context, serverRemarks: String?) {
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT

        val startMainIntent = Intent(context, MainActivity::class.java)
        val contentPendingIntent = PendingIntent.getActivity(context, NOTIFICATION_PENDING_INTENT_CONTENT, startMainIntent, flags)

        val resumeIntent = Intent(context, com.kiktor.v2whitelist.receiver.NotificationReceiver::class.java).apply {
            action = com.kiktor.v2whitelist.receiver.NotificationReceiver.ACTION_RESUME
        }
        val resumePendingIntent = PendingIntent.getBroadcast(context, NOTIFICATION_PENDING_INTENT_RESUME_V2RAY, resumeIntent, flags)

        val stopIntent = Intent(context, com.kiktor.v2whitelist.receiver.NotificationReceiver::class.java).apply {
            action = com.kiktor.v2whitelist.receiver.NotificationReceiver.ACTION_STOP
        }
        val stopPendingIntent = PendingIntent.getBroadcast(context, NOTIFICATION_PENDING_INTENT_STOP_V2RAY, stopIntent, flags)

        val channelId = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            createNotificationChannel(context)
        } else {
            ""
        }

        val title = serverRemarks ?: context.getString(R.string.app_display_name)
        val text = context.getString(R.string.notification_content_paused)

        val pausedBuilder = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(R.drawable.ic_stat_name)
            .setContentTitle(title)
            .setContentText(text)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setOngoing(true)
            .setAutoCancel(false)
            .setShowWhen(false)
            .setOnlyAlertOnce(true)
            .setContentIntent(contentPendingIntent)
            .addAction(
                R.drawable.ic_play_24dp,
                context.getString(R.string.notification_action_resume),
                resumePendingIntent
            )
            .addAction(
                R.drawable.ic_stop_24dp,
                context.getString(R.string.notification_action_stop_v2ray),
                stopPendingIntent
            )

        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? android.app.NotificationManager
        nm?.notify(NOTIFICATION_ID_PAUSED, pausedBuilder.build())
    }

    /**
     * Cancels the paused notification.
     */
    fun cancelPausedNotification(context: Context) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? android.app.NotificationManager
        nm?.cancel(NOTIFICATION_ID_PAUSED)
    }

    /**
     * Cancels the notification.
     */
    fun cancelNotification() {
        val service = getService()
        if (service != null) {
            service.stopForeground(Service.STOP_FOREGROUND_REMOVE)
        } else {
            runCatching {
                val nm = com.kiktor.v2whitelist.AngApplication.application
                    .getSystemService(Context.NOTIFICATION_SERVICE) as? android.app.NotificationManager
                nm?.cancel(NOTIFICATION_ID)
            }
        }

        mBuilder = null
        speedNotificationJob?.cancel()
        speedNotificationJob = null
        mNotificationManager = null
        isNetworkOffline = false
        isKillswitchHold = false
        currentServerRemarks = ""
    }

    /**
     * Обновляет постоянное уведомление VPN при активном Killswitch (удержание пустого TUN).
     */
    fun setKillswitchHoldState(active: Boolean) {
        isKillswitchHold = active
        if (!active) return
        val service = getService() ?: return
        speedNotificationJob?.cancel()
        speedNotificationJob = null
        if (mBuilder == null) {
            showNotification(null, service)
        }
        val builder = mBuilder ?: return
        val title = service.getString(R.string.notification_killswitch_title)
        val content = service.getString(R.string.notification_killswitch_content)
        builder.setContentTitle(title)
        builder.setContentText(content)
        builder.setStyle(NotificationCompat.BigTextStyle().bigText(content))
        getNotificationManager(service)?.notify(NOTIFICATION_ID, builder.build())
    }

    private fun applyOfflineStyleToBuilder(service: Service, builder: NotificationCompat.Builder) {
        val detail = if (currentServerRemarks.isNotBlank()) {
            service.getString(R.string.notification_no_internet_content_with_server, currentServerRemarks)
        } else {
            service.getString(R.string.notification_no_internet_content)
        }
        builder.setSmallIcon(R.drawable.ic_stat_name)
        builder.setContentTitle(service.getString(R.string.notification_no_internet_title))
        builder.setContentText(detail)
        builder.setStyle(NotificationCompat.BigTextStyle().bigText(detail))
    }

    /**
     * Обновляет постоянное уведомление VPN при потере или восстановлении физического интернета.
     */
    fun setNetworkOfflineState(offline: Boolean) {
        isNetworkOffline = offline
        val service = getService() ?: return
        val builder = mBuilder ?: return
        if (!V2RayServiceManager.isRunning()) return

        if (isKillswitchHold) {
            setKillswitchHoldState(true)
            return
        }
        if (offline) {
            applyOfflineStyleToBuilder(service, builder)
        } else {
            builder.setContentTitle(currentServerRemarks.ifBlank { service.getString(R.string.app_display_name) })
            builder.setContentText(null)
            builder.setStyle(null)
        }
        getNotificationManager(service)?.notify(NOTIFICATION_ID, builder.build())
    }

    /**
     * Stops the speed notification.
     * @param currentConfig The current profile configuration.
     */
    fun stopSpeedNotification(currentConfig: ProfileItem?) {
        speedNotificationJob?.let {
            it.cancel()
            speedNotificationJob = null
            updateNotification(currentConfig?.remarks, 0, 0)
        }
    }

    /**
     * Creates a notification channel for Android O and above.
     * @return The channel ID.
     */
    @RequiresApi(Build.VERSION_CODES.O)
    private fun createNotificationChannel(providedContext: Context? = null): String {
        val channelId = AppConfig.RAY_NG_CHANNEL_ID
        val channelName = AppConfig.RAY_NG_CHANNEL_NAME
        val chan = NotificationChannel(
            channelId,
            channelName, NotificationManager.IMPORTANCE_HIGH
        )
        chan.lightColor = Color.DKGRAY
        chan.importance = NotificationManager.IMPORTANCE_NONE
        chan.lockscreenVisibility = Notification.VISIBILITY_PRIVATE
        getNotificationManager(providedContext)?.createNotificationChannel(chan)
        return channelId
    }

    /**
     * Updates the notification with the given content text and traffic data.
     * @param contentText The content text.
     * @param proxyTraffic The proxy traffic.
     * @param directTraffic The direct traffic.
     */
    private fun updateNotification(contentText: String?, proxyTraffic: Long, directTraffic: Long) {
        if (mBuilder != null) {
            if (proxyTraffic < NOTIFICATION_ICON_THRESHOLD && directTraffic < NOTIFICATION_ICON_THRESHOLD) {
                mBuilder?.setSmallIcon(R.drawable.ic_stat_name)
            } else if (proxyTraffic > directTraffic) {
                mBuilder?.setSmallIcon(R.drawable.ic_stat_proxy)
            } else {
                mBuilder?.setSmallIcon(R.drawable.ic_stat_direct)
            }
            mBuilder?.setStyle(NotificationCompat.BigTextStyle().bigText(contentText))
            mBuilder?.setContentText(contentText)
            getNotificationManager()?.notify(NOTIFICATION_ID, mBuilder?.build())
        }
    }

    /**
     * Gets the notification manager.
     * @return The notification manager.
     */
    private fun getNotificationManager(providedContext: Context? = null): NotificationManager? {
        if (mNotificationManager == null) {
            val context = providedContext ?: getService() ?: return null
            mNotificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        }
        return mNotificationManager
    }

    /**
     * Appends the speed string to the given text.
     * @param text The text to append to.
     * @param name The name of the tag.
     * @param up The uplink speed.
     * @param down The downlink speed.
     */
    private fun appendSpeedString(text: StringBuilder, name: String?, up: Double, down: Double) {
        var n = name ?: "no tag"
        n = n.take(min(n.length, 6))
        text.append(n)
        for (i in n.length..6 step 2) {
            text.append("\t")
        }
        text.append("•  ${up.toLong().toSpeedString()}↑  ${down.toLong().toSpeedString()}↓\n")
    }

    /**
     * Gets the service instance.
     * @return The service instance.
     */
    private fun getService(): Service? {
        return V2RayServiceManager.serviceControl?.get()?.getService()
    }

    /**
     * Shows a silent failover notification without sound or vibration.
     */
    fun showFailoverNotification() {
        val service = getService() ?: return
        val nm = getNotificationManager()
        val channelId = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val id = "failover_channel_silent_id"
            runCatching { nm?.deleteNotificationChannel("failover_channel_id") }
            if (nm?.getNotificationChannel(id) == null) {
                val chan = NotificationChannel(
                    id,
                    "Failover Alerts",
                    android.app.NotificationManager.IMPORTANCE_LOW
                ).apply {
                    setSound(null, null)
                    enableVibration(false)
                    setShowBadge(false)
                }
                nm?.createNotificationChannel(chan)
            }
            id
        } else {
            ""
        }

        val builder = NotificationCompat.Builder(service, channelId)
            .setSmallIcon(R.drawable.ic_stat_name)
            .setContentTitle(service.getString(R.string.failover_notification_title))
            .setContentText(service.getString(R.string.failover_notification_content))
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setSilent(true)
            .setSound(null)
            .setVibrate(null)
            .setAutoCancel(true)
            .setTimeoutAfter(10000) // Автоматически убирать через 10 секунд

        nm?.notify(NOTIFICATION_ID + 1, builder.build())
    }

    /**
     * Cancels the failover notification to prevent it from getting stuck on screen.
     */
    fun cancelFailoverNotification() {
        getNotificationManager()?.cancel(NOTIFICATION_ID + 1)
    }

    // ── Уведомление поиска SmartConnect ──────────────────────────────────────────

    /**
     * Показывает беззвучное уведомление о поиске лучшего сервера.
     * Канал IMPORTANCE_LOW — без звука, без вибрации.
     */
    fun showScanningNotification(context: Context, statusText: String? = null) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? android.app.NotificationManager
            ?: return

        val channelId = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val existing = nm.getNotificationChannel(AppConfig.SCANNING_CHANNEL_ID)
            if (existing == null) {
                val chan = NotificationChannel(
                    AppConfig.SCANNING_CHANNEL_ID,
                    AppConfig.SCANNING_CHANNEL_NAME,
                    android.app.NotificationManager.IMPORTANCE_LOW  // беззвучный!
                ).apply {
                    setSound(null, null)
                    enableVibration(false)
                    setShowBadge(false)
                }
                nm.createNotificationChannel(chan)
            }
            AppConfig.SCANNING_CHANNEL_ID
        } else {
            ""
        }

        val contentIntent = PendingIntent.getActivity(
            context, 0,
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val text = statusText ?: context.getString(R.string.status_starting_smart_connect)

        val builder = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(R.drawable.ic_stat_name)
            .setContentTitle(context.getString(R.string.app_display_name))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .setAutoCancel(false)
            .setShowWhen(false)
            .setOnlyAlertOnce(true)  // не трезвонить при каждом обновлении
            .setProgress(0, 0, true) // indeterminate прогресс
            .setContentIntent(contentIntent)
            .setSound(null)
            .setVibrate(null)

        nm.notify(AppConfig.NOTIFICATION_ID_SCANNING, builder.build())
    }

    /**
     * Обновляет текст уведомления поиска (без звука).
     */
    fun updateScanningNotification(context: Context, statusText: String) {
        // Повторный вызов showScanningNotification обновит уже показанное уведомление
        // благодаря setOnlyAlertOnce(true) — звука не будет
        showScanningNotification(context, statusText)
    }

    /**
     * Убирает уведомление поиска.
     */
    fun cancelScanningNotification(context: Context) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? android.app.NotificationManager
        nm?.cancel(AppConfig.NOTIFICATION_ID_SCANNING)
    }
}