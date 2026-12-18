package com.kiktor.v2whitelist.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.kiktor.v2whitelist.AppConfig
import com.kiktor.v2whitelist.R
import com.kiktor.v2whitelist.handler.MmkvManager
import com.kiktor.v2whitelist.handler.NotificationManager
import com.kiktor.v2whitelist.handler.V2RayServiceManager
import com.kiktor.v2whitelist.util.MessageUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

class NotificationReceiver : BroadcastReceiver() {
    companion object {
        const val ACTION_NEXT = "com.kiktor.v2whitelist.action.notification.next"
        const val ACTION_RESUME = "com.kiktor.v2whitelist.action.notification.resume"
        const val ACTION_STOP = "com.kiktor.v2whitelist.action.notification.stop"
        const val ACTION_RESTART = "com.kiktor.v2whitelist.action.notification.restart"

        private val receiverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val isSwitching = AtomicBoolean(false)
    }

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        Log.i(AppConfig.TAG, "NotificationReceiver received action: $action")
        when (action) {
            ACTION_NEXT -> {
                Log.i(AppConfig.TAG, "NotificationReceiver: ACTION_NEXT triggered from notification shade")
                if (!isSwitching.compareAndSet(false, true)) {
                    Log.d(AppConfig.TAG, "NotificationReceiver: ACTION_NEXT ignored (switch already in progress)")
                    return
                }
                // Не удерживаем goAsync(): на Android BroadcastReceiver убивается по ANR (signal 3) через ~10с,
                // а поиск следующего рабочего сервера может идти до 30с. Процесс :RunSoLibV2RayDaemon живёт как ForegroundService.
                val appContext = context.applicationContext
                receiverScope.launch {
                    try {
                        kotlinx.coroutines.withTimeout(30_000L) {
                            MessageUtil.sendMsg2UI(appContext, AppConfig.MSG_UI_STATUS_UPDATE, appContext.getString(R.string.status_switching_server))
                            if (com.kiktor.v2whitelist.handler.SmartConnectManager.isScanning.get()) {
                                Log.w(AppConfig.TAG, "NotificationReceiver: isScanning was true, force resetting lock for user manual request")
                                com.kiktor.v2whitelist.handler.SmartConnectManager.isScanning.forceReset()
                            }
                            com.kiktor.v2whitelist.handler.SmartConnectManager.switchServer(appContext)
                        }
                    } catch (e: Exception) {
                        Log.e(AppConfig.TAG, "NotificationReceiver: switchServer failed", e)
                        com.kiktor.v2whitelist.handler.SmartConnectManager.isScanning.forceReset()
                    } finally {
                        isSwitching.set(false)
                    }
                }
            }
            ACTION_RESUME -> {
                NotificationManager.cancelPausedNotification(context)
                MmkvManager.encodeSettings(AppConfig.PREF_IS_PAUSED, false)
                val pausedGuid = MmkvManager.decodeSettingsString(AppConfig.PREF_PAUSED_SERVER_GUID)
                if (!pausedGuid.isNullOrBlank()) {
                    MmkvManager.setSelectServer(pausedGuid)
                }
                V2RayServiceManager.startVService(context)
            }
            ACTION_STOP -> {
                NotificationManager.cancelPausedNotification(context)
                MmkvManager.encodeSettings(AppConfig.PREF_IS_PAUSED, false)
                V2RayServiceManager.stopVService(context.applicationContext)
            }
            ACTION_RESTART -> {
                NotificationManager.cancelPausedNotification(context)
                MmkvManager.encodeSettings(AppConfig.PREF_IS_PAUSED, false)
                V2RayServiceManager.restartVService(context.applicationContext)
            }
        }
    }
}
