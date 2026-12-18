package com.kiktor.v2whitelist.service

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.kiktor.v2whitelist.AppConfig
import com.kiktor.v2whitelist.R
import com.kiktor.v2whitelist.core.model.PersonalServersConfig
import com.kiktor.v2whitelist.handler.MmkvManager
import com.kiktor.v2whitelist.handler.NetworkManager
import com.kiktor.v2whitelist.handler.SettingsManager
import com.kiktor.v2whitelist.handler.SmartConnectManager
import com.kiktor.v2whitelist.handler.SubscriptionHelper
import com.kiktor.v2whitelist.handler.V2RayServiceManager
import java.util.concurrent.TimeUnit

/**
 * WorkManager задание для автообновления подписки раз в час.
 * Запускается в фоне даже когда приложение закрыто.
 * Показывает беззвучное уведомление пока обновляется.
 */
class SubscriptionUpdaterWorker(
    context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {

    private val notifManager = NotificationManagerCompat.from(applicationContext)
    private val notifId = 42

    @SuppressLint("MissingPermission")
    override suspend fun doWork(): Result {
        val isManual = inputData.getBoolean(KEY_IS_MANUAL, false)
        val policy = com.kiktor.v2whitelist.handler.NetworkControlManager.getPolicy()
        if (!isManual && (!policy.subAutoUpdateEnabled || !policy.subBackgroundWhenAppClosed)) {
            Log.i(AppConfig.TAG, "SubscriptionUpdaterWorker: skipped (disabled in NetworkControl policy)")
            return Result.success()
        }

        val hasCustomSubs = SubscriptionHelper.loadCustomSubs().any { it.enabled }
        val hasRegularSubs = MmkvManager.decodeSubscriptions().any {
            !it.guid.startsWith("custom_sub_") &&
                !PersonalServersConfig.isPersonalServer(it.guid) &&
                it.subscription.enabled
        }
        if (!hasCustomSubs && !hasRegularSubs) {
            Log.i(AppConfig.TAG, "SubscriptionUpdaterWorker: skipped (no enabled non-personal subscriptions)")
            return Result.success()
        }

        if (SmartConnectManager.isScanning.get()) {
            Log.i(AppConfig.TAG, "SubscriptionUpdaterWorker: skipped (SmartConnect scan/connect in progress)")
            return Result.success()
        }

        val onlyViaVpn = policy.subRoutePolicy == com.kiktor.v2whitelist.core.model.network.ServiceRoutePolicy.VPN_ONLY
        if (onlyViaVpn) {
            val isVpnActive = NetworkManager.isVpnActive(applicationContext)
            val socksPort = SettingsManager.getSocksPort()
            val hasActiveProxy = socksPort > 0 && SmartConnectManager.isProxyRunning(socksPort)
            val hasSystemVpn = policy.allowExternalVpnForVpnOnly &&
                com.kiktor.v2whitelist.handler.ExternalVpnGuard.isExternalVpnCarryingOurTraffic(applicationContext)
            val isVpnRunning = V2RayServiceManager.isRunning()
            if (!isVpnActive || (!hasActiveProxy && !hasSystemVpn && !isVpnRunning)) {
                com.kiktor.v2whitelist.handler.NetworkControlManager.recordBlocked(
                    com.kiktor.v2whitelist.core.model.logger.ServiceNetworkModule.SUBSCRIPTION,
                    "background-sub-worker",
                    "Skipped: VPN_ONLY and no active VPN"
                )
                Log.i(AppConfig.TAG, "SubscriptionUpdaterWorker: skipped (only-via-VPN enabled, no active VPN)")
                return Result.success()
            }
        }

        Log.i(AppConfig.TAG, "SubscriptionUpdaterWorker: starting background subscription update (sequential mode)")
        showNotification()
        return try {
            // sequential=true: перебираем зеркала по одному, без параллельных GlobalScope-корутин.
            // Ограничиваем таймаутом 2 минуты, чтобы воркер не зависал в фоне бесконечно
            val completed = kotlinx.coroutines.withTimeoutOrNull(120_000L) {
                SubscriptionHelper.updateSubscription(applicationContext, sequential = true, silent = true)
                true
            }
            if (completed == true) {
                Log.i(AppConfig.TAG, "SubscriptionUpdaterWorker: subscription updated successfully")
            } else {
                Log.w(AppConfig.TAG, "SubscriptionUpdaterWorker: update timed out after 120s")
            }
            Result.success()
        } catch (e: Exception) {
            // ВАЖНО: используем success() а не retry()!
            // У PeriodicWork retry накапливается и после N попыток WorkManager переводит задачу
            // в состояние FAILED — и она больше никогда не запустится.
            // Для фонового обновления подписки ошибка не критична: попробуем в следующий раз.
            Log.e(AppConfig.TAG, "SubscriptionUpdaterWorker: update failed, will retry on next schedule", e)
            Result.success()
        } finally {
            cancelNotification()
        }
    }

    private fun cancelNotification() {
        try {
            notifManager.cancel(notifId)
            val nm = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            nm?.cancel(notifId)
        } catch (e: Exception) {
            Log.e(AppConfig.TAG, "Failed to cancel notification", e)
        }
    }

    @SuppressLint("MissingPermission")
    private fun showNotification() {
        // Создаём тихий канал (IMPORTANCE_MIN = без звука, без вибрации, без иконки в статус-баре)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                AppConfig.SUBSCRIPTION_UPDATE_CHANNEL,
                AppConfig.SUBSCRIPTION_UPDATE_CHANNEL_NAME,
                NotificationManager.IMPORTANCE_MIN
            ).apply {
                setShowBadge(false)
            }
            notifManager.createNotificationChannel(channel)
        }

        val notification = NotificationCompat.Builder(applicationContext, AppConfig.SUBSCRIPTION_UPDATE_CHANNEL)
            .setContentTitle(applicationContext.getString(R.string.status_updating_subscription))
            .setSmallIcon(R.drawable.ic_stat_name)
            .setPriority(NotificationCompat.PRIORITY_MIN)   // минимальный приоритет = беззвучное
            .setOngoing(false)                              // НЕ ongoing, чтобы уведомление легко снималось системой и смахивалось
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setSilent(true)
            .build()

        try {
            notifManager.notify(notifId, notification)
        } catch (e: Exception) {
            Log.e(AppConfig.TAG, "Failed to show notification", e)
        }
    }

    companion object {
        private const val KEY_IS_MANUAL = "is_manual"

        /**
         * Регистрирует периодическое задание при старте приложения.
         * Использует KEEP: не трогает уже живую задачу, чтобы не сбивать таймер.
         * Если задача умерла (FAILED/CANCELLED) — WorkManager сам её пересоздаст.
         */
        fun schedule(context: Context) {
            val workManager = WorkManager.getInstance(context)

            val policy = com.kiktor.v2whitelist.handler.NetworkControlManager.getPolicy()
            if (!policy.subAutoUpdateEnabled || !policy.subBackgroundWhenAppClosed) {
                workManager.cancelUniqueWork(AppConfig.SUBSCRIPTION_UPDATE_TASK_NAME)
                Log.i(AppConfig.TAG, "SubscriptionUpdaterWorker: cancelled (disabled in NetworkControl policy)")
                return
            }

            val request = buildRequest(context)

            // KEEP: если задача уже работает — не трогаем её (не сбиваем таймер!).
            // Задача пересоздаётся только при первом запуске или после смерти.
            workManager.enqueueUniquePeriodicWork(
                AppConfig.SUBSCRIPTION_UPDATE_TASK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
            Log.i(AppConfig.TAG, "SubscriptionUpdaterWorker: schedule() called (KEEP policy)")
        }

        /**
         * Принудительно пересоздаёт задачу с новыми параметрами.
         * Вызывать когда пользователь изменил настройки (интервал, вкл/выкл).
         */
        fun reschedule(context: Context) {
            val workManager = WorkManager.getInstance(context)

            val policy = com.kiktor.v2whitelist.handler.NetworkControlManager.getPolicy()
            if (!policy.subAutoUpdateEnabled || !policy.subBackgroundWhenAppClosed) {
                workManager.cancelUniqueWork(AppConfig.SUBSCRIPTION_UPDATE_TASK_NAME)
                Log.i(AppConfig.TAG, "SubscriptionUpdaterWorker: cancelled (disabled in NetworkControl policy)")
                return
            }

            val request = buildRequest(context)

            // CANCEL_AND_REENQUEUE: применяем новые настройки немедленно.
            workManager.enqueueUniquePeriodicWork(
                AppConfig.SUBSCRIPTION_UPDATE_TASK_NAME,
                ExistingPeriodicWorkPolicy.CANCEL_AND_REENQUEUE,
                request
            )
            Log.i(AppConfig.TAG, "SubscriptionUpdaterWorker: rescheduled with new settings")
        }

        private fun buildRequest(context: Context): androidx.work.PeriodicWorkRequest {
            val intervalMinutes = com.kiktor.v2whitelist.handler.NetworkControlManager.getPolicy()
                .subUpdateIntervalMinutes.toLong()
            val finalInterval = if (intervalMinutes < 15) 15L else intervalMinutes

            val constraints = androidx.work.Constraints.Builder()
                .setRequiredNetworkType(androidx.work.NetworkType.CONNECTED)
                .build()

            return PeriodicWorkRequestBuilder<SubscriptionUpdaterWorker>(
                finalInterval, TimeUnit.MINUTES
            )
                .setConstraints(constraints)
                .build() // Убираем setBackoffCriteria — retry больше не используется
        }

        /**
         * Запускает обновление подписки немедленно (один раз).
         */
        fun runOnce(context: Context) {
            val request = androidx.work.OneTimeWorkRequestBuilder<SubscriptionUpdaterWorker>()
                .setInputData(workDataOf(KEY_IS_MANUAL to true))
                .build()
            WorkManager.getInstance(context).enqueue(request)
            Log.i(AppConfig.TAG, "SubscriptionUpdaterWorker: one-time update triggered manually")
        }
    }
}
