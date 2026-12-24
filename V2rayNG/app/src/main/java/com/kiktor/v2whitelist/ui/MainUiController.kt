package com.kiktor.v2whitelist.ui

import android.content.res.ColorStateList
import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.kiktor.v2whitelist.AppConfig
import com.kiktor.v2whitelist.R
import com.kiktor.v2whitelist.core.model.AppScenario
import com.kiktor.v2whitelist.core.model.PersonalServersConfig
import com.kiktor.v2whitelist.core.model.theme.ConnectVisualState
import com.kiktor.v2whitelist.core.subscription.status.SubStaleMode
import com.kiktor.v2whitelist.core.subscription.status.SubStatusDisplayConfig
import com.kiktor.v2whitelist.core.subscription.status.SubStatusKind
import com.kiktor.v2whitelist.core.subscription.status.SubscriptionStatusEvaluator
import com.kiktor.v2whitelist.databinding.ActivityMainBinding
import com.kiktor.v2whitelist.handler.AngConfigManager
import com.kiktor.v2whitelist.handler.FullScanManager
import com.kiktor.v2whitelist.handler.FullScanMode
import com.kiktor.v2whitelist.handler.FullScanUiState
import com.kiktor.v2whitelist.handler.MmkvManager
import com.kiktor.v2whitelist.handler.PersonalServersManager
import com.kiktor.v2whitelist.handler.SettingsManager
import com.kiktor.v2whitelist.handler.SmartConnectManager
import com.kiktor.v2whitelist.handler.SmartFailoverManager
import com.kiktor.v2whitelist.handler.SpeedtestManager
import com.kiktor.v2whitelist.handler.SubscriptionHelper
import com.kiktor.v2whitelist.handler.V2RayServiceManager
import com.kiktor.v2whitelist.ui.theme.AppThemeSpec
import com.kiktor.v2whitelist.ui.theme.ClassicThemeSpec
import com.kiktor.v2whitelist.ui.theme.ThemeHeroRenderer
import com.kiktor.v2whitelist.ui.theme.ThemeRegistry
import com.kiktor.v2whitelist.util.PremiumUiHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Контроллер рендера главного экрана.
 * Инкапсулирует обновление карточки статуса, кнопки подключения, режима и шапки подписки,
 * а в дальнейшем станет единой точкой уведомления движка тем оформления о состоянии UI.
 */
class MainUiController(
    private val activity: AppCompatActivity,
    private val binding: ActivityMainBinding,
    private val isRunning: () -> Boolean,
    private val isTaskRunning: () -> Boolean,
    private val onMarkTaskRunning: () -> Unit,
    private val isSubscriptionUpdating: () -> Boolean,
    private val getUiStatus: () -> String?
) {
    private var customEndpointCheckJob: Job? = null
    private var activeThemeSpec: AppThemeSpec = ClassicThemeSpec
    private var activeHeroRenderer: ThemeHeroRenderer? = null

    fun initTheme() {
        activeThemeSpec = ThemeRegistry.get(SettingsManager.getVisualTheme())
        val backdrop = activeThemeSpec.createBackdropRenderer(activity)
        binding.themeBackdropView.isVisible = backdrop != null
        binding.themeBackdropView.setRenderer(backdrop)

        val hero = if (activeThemeSpec.usesCustomHero) {
            activeThemeSpec.createHeroRenderer(activity)
        } else {
            null
        }
        activeHeroRenderer = hero
        binding.themeHeroView.isVisible = hero != null
        binding.themeHeroView.setRenderer(hero)
        binding.btnBigConnect.isVisible = hero?.replacesStandardButton != true
        binding.themeHeroView.setButtonLabel(binding.btnBigConnect.text?.toString().orEmpty())
    }

    fun setThemeAnimationsPaused(paused: Boolean) {
        binding.themeBackdropView.setPaused(paused)
        binding.themeHeroView.setPaused(paused)
    }

    fun setConnectButtonEnabled(enabled: Boolean) {
        binding.btnBigConnect.isEnabled = enabled
        binding.themeHeroView.isEnabled = enabled
    }

    private fun notifyThemeState(state: ConnectVisualState) {
        val replacesButton = activeHeroRenderer?.replacesStandardButton == true
        if (replacesButton) {
            binding.pulseConnectingView.stopAnimation()
            binding.btnBigConnect.isVisible = false
        } else {
            binding.btnBigConnect.isVisible = true
        }
        val label = binding.btnBigConnect.text?.toString().orEmpty()
        binding.themeBackdropView.setConnectState(state)
        binding.themeHeroView.setConnectState(state)
        binding.themeHeroView.setButtonLabel(label)
        activeThemeSpec.applyMainScreenStyle(activity, binding, state)
    }

    fun updateModeButtonUI() {
        val label = when (SubscriptionHelper.getCurrentScenario()) {
            AppScenario.WHITELIST -> activity.getString(R.string.mode_option_wl)
            AppScenario.VPN_BLACKLIST -> activity.getString(R.string.mode_option_bl)
            else -> activity.getString(R.string.mode_option_auto)
        }
        binding.btnModeQuick.text = activity.getString(R.string.btn_mode_label, label)
    }

    fun setConnectingState(message: String? = null) {
        onMarkTaskRunning()
        binding.btnBigConnect.isEnabled = true
        binding.btnBigConnect.text = activity.getString(R.string.btn_label_cancel)
        val orangeColor = ContextCompat.getColor(activity, R.color.color_fab_active)
        binding.btnBigConnect.backgroundTintList = ColorStateList.valueOf(orangeColor)
        binding.progressBar.isVisible = true
        binding.progressBarCircular.isVisible = false
        binding.pulseConnectingView.setColor(orangeColor)
        binding.pulseConnectingView.startAnimation()
        binding.tvStatus.text = activity.getString(R.string.connection_test_testing)
        binding.tvStatusDetail.text = message ?: activity.getString(R.string.connection_test_testing)
        binding.tvServerName.isVisible = false
        binding.tvConnectedServerBottom.isVisible = false
        binding.ivStatusIcon.setColorFilter(orangeColor)

        if (isSubscriptionUpdating() && message != null) {
            updateSubUpdatingHeader(message, orangeColor)
        }
        notifyThemeState(ConnectVisualState.CONNECTING)
    }

    fun applyFullScanUiState(scan: FullScanUiState) {
        val orangeColor = ContextCompat.getColor(activity, R.color.color_fab_active)
        binding.btnBigConnect.isEnabled = true
        binding.btnBigConnect.text = activity.getString(R.string.btn_label_cancel)
        binding.btnBigConnect.backgroundTintList = ColorStateList.valueOf(orangeColor)
        binding.progressBar.isVisible = true
        binding.progressBarCircular.isVisible = false
        binding.pulseConnectingView.setColor(orangeColor)
        binding.pulseConnectingView.startAnimation()
        binding.ivStatusIcon.setColorFilter(orangeColor)
        binding.tvServerName.isVisible = false
        binding.tvConnectedServerBottom.isVisible = false
        binding.btnSwitchServer.isVisible = false
        binding.tvStatus.setTextColor(orangeColor)
        binding.tvStatus.text = when (scan.mode) {
            FullScanMode.VIP_FIND -> activity.getString(R.string.server_list_finding_vip)
            FullScanMode.VIP_PING -> activity.getString(R.string.server_list_pinging_vip)
            FullScanMode.ALIVE_PING -> activity.getString(R.string.server_list_pinging_alive)
            FullScanMode.FULL -> activity.getString(R.string.status_full_scan_running)
        }
        binding.tvStatusDetail.text = if (scan.totalCount > 0) {
            activity.getString(
                R.string.status_full_scan_progress,
                scan.completedCount,
                scan.totalCount,
                scan.aliveCount
            )
        } else {
            activity.getString(R.string.connection_test_testing)
        }
        notifyThemeState(ConnectVisualState.CONNECTING)
    }

    fun updateUIState(isRunning: Boolean) {
        if (SmartConnectManager.isScanning.get() || isSubscriptionUpdating()) {
            setConnectingState(getUiStatus())
            return
        }
        if (FullScanManager.state.value.isScanning) {
            applyFullScanUiState(FullScanManager.state.value)
            return
        }
        PersonalServersManager.sanitizeExitNode()
        val isOffline = isRunning && SmartFailoverManager.isPhysicalNetworkOffline.value
        if (!activeThemeSpec.theme.isCustom) {
            PremiumUiHelper.updateGradientState(activity, binding.root, isRunning, isOffline)
        }
        // Не трогаем activeJob здесь — это делает caller (finally-блок).
        // Иначе observer может обнулить activeJob пока корутина ещё работает.
        binding.btnBigConnect.isEnabled = true
        binding.themeHeroView.isEnabled = true
        binding.progressBar.isVisible = false
        binding.progressBarCircular.isVisible = false
        binding.pulseConnectingView.stopAnimation()
        if (isRunning) {
            val greenColor = ContextCompat.getColor(activity, R.color.colorPing)
            binding.tvStatus.text = activity.getString(R.string.tv_status_protected)
            binding.tvStatus.setTextColor(greenColor)
            binding.btnBigConnect.text = activity.getString(R.string.btn_label_stop)
            binding.btnBigConnect.backgroundTintList = ColorStateList.valueOf(greenColor)
            binding.btnSwitchServer.isVisible = true
            binding.ivStatusIcon.setColorFilter(greenColor)

            // Показываем имя текущего сервера
            val runningConfig = if (V2RayServiceManager.isRunning()) {
                MmkvManager.decodeRunningServerConfig()
            } else null
            val selectedGuid = MmkvManager.getSelectServer()
            val serverName = runningConfig?.remarks?.takeIf { it.isNotEmpty() }
                ?: if (!selectedGuid.isNullOrBlank()) {
                    MmkvManager.decodeServerConfig(selectedGuid)?.remarks.orEmpty()
                } else {
                    V2RayServiceManager.getRunningServerName()
                }

            val personalConfig = PersonalServersManager.getConfig()
            val isCustomEndpointEnabled = personalConfig.exitNodeEnabled &&
                MmkvManager.decodeSettingsBool(AppConfig.PREF_CUSTOM_ENDPOINT_ENABLED, false)
            val endpointUrl = MmkvManager.decodeSettingsString(AppConfig.PREF_CUSTOM_ENDPOINT_URL)
            val endpointProfile = if (isCustomEndpointEnabled && !endpointUrl.isNullOrBlank()) {
                AngConfigManager.identifyConfigType(endpointUrl)
            } else null
            val endpointName = endpointProfile?.remarks?.takeIf { it.isNotBlank() } ?: "Конечный узел"

            val isPersonal = runningConfig?.let { PersonalServersConfig.isPersonalServer(it.subscriptionId) }
                ?: selectedGuid?.let { guid ->
                    val p = MmkvManager.decodeServerConfig(guid)
                    PersonalServersConfig.isPersonalServer(p?.subscriptionId)
                } ?: false
            val ignoreExitForCurrent = isPersonal && personalConfig.ignoreExitNodeForPersonal
            val isSelfLoop = endpointProfile != null && runningConfig != null &&
                endpointProfile.server == runningConfig.server && endpointProfile.serverPort == runningConfig.serverPort
            val effectiveEndpointEnabled = isCustomEndpointEnabled && !ignoreExitForCurrent && !isSelfLoop

            if (isOffline) {
                cancelCustomEndpointCheck()
                val warnColor = ContextCompat.getColor(activity, R.color.color_fab_active)
                binding.tvStatus.text = activity.getString(R.string.tv_status_no_internet)
                binding.tvStatus.setTextColor(warnColor)
                binding.ivStatusIcon.setColorFilter(warnColor)
                binding.btnBigConnect.backgroundTintList = ColorStateList.valueOf(warnColor)
                binding.tvStatusDetail.text = if (serverName.isNotEmpty()) {
                    activity.getString(R.string.notification_no_internet_content_with_server, serverName)
                } else {
                    activity.getString(R.string.tv_status_no_internet_detail)
                }
            } else if (effectiveEndpointEnabled && endpointUrl.isNullOrBlank()) {
                val warnColor = ContextCompat.getColor(activity, R.color.color_fab_active)
                binding.tvStatus.text = "⚠️ Конечный узел не настроен"
                binding.tvStatus.setTextColor(warnColor)
                binding.ivStatusIcon.setColorFilter(warnColor)
                binding.tvStatusDetail.text = "Опция включена, но URL узла пуст"
            } else if (effectiveEndpointEnabled) {
                binding.tvStatusDetail.text = if (serverName.isNotEmpty()) "$serverName ➔ $endpointName" else endpointName
                cancelCustomEndpointCheck()
                customEndpointCheckJob = activity.lifecycleScope.launch(Dispatchers.IO) {
                    delay(1000L)
                    if (!V2RayServiceManager.isRunning()) return@launch

                    val socksPort = SettingsManager.getSocksPort()
                    val hideTunnel = SettingsManager.isVpnMode() && !SettingsManager.isUsingHevTun() && SettingsManager.isHideTunnelEnabled()
                    var successfulDelay = -1L

                    // 1. Ретраи e2e проверки соединения через цепочку (до 3 попыток)
                    for (attempt in 1..3) {
                        if (!V2RayServiceManager.isRunning()) return@launch
                        val timeout = if (attempt == 1) 3500 else 4500
                        val delayMs = if (hideTunnel) {
                            V2RayServiceManager.measureDelayCrossProcess(activity, timeout.toLong())
                        } else {
                            SpeedtestManager.testConnection(activity, socksPort, timeout).first
                        }
                        if (delayMs > 0) {
                            successfulDelay = delayMs
                            break
                        }
                        if (attempt < 3) {
                            delay(1200L)
                        }
                    }

                    if (!V2RayServiceManager.isRunning()) return@launch

                    // 2. Если e2e проверка не прошла, проверяем доступность первого (входного) сервера
                    var firstServerAlive = true
                    if (successfulDelay <= 0) {
                        val selGuid = selectedGuid
                        val firstHost = runningConfig?.server
                            ?: (if (!selGuid.isNullOrBlank()) MmkvManager.decodeServerConfig(selGuid)?.server else null)
                        val firstPort = runningConfig?.serverPort?.toIntOrNull()
                            ?: (if (!selGuid.isNullOrBlank()) MmkvManager.decodeServerConfig(selGuid)?.serverPort?.toIntOrNull() else null)
                            ?: 443
                        if (!firstHost.isNullOrBlank()) {
                            val tcpPing = SpeedtestManager.socketConnectTime(firstHost, firstPort)
                            if (tcpPing <= 0) {
                                firstServerAlive = false
                            }
                        }
                    }

                    withContext(Dispatchers.Main) {
                        if (this@MainUiController.isRunning() && !this@MainUiController.isTaskRunning()) {
                            val warnColor = ContextCompat.getColor(activity, R.color.color_fab_active)
                            val baseName = if (serverName.isNotEmpty()) "$serverName ➔ " else ""
                            if (successfulDelay > 0) {
                                binding.tvStatus.text = activity.getString(R.string.tv_status_protected)
                                binding.tvStatus.setTextColor(greenColor)
                                binding.ivStatusIcon.setColorFilter(greenColor)
                                binding.tvStatusDetail.text = "$baseName$endpointName (${successfulDelay}ms)"
                            } else if (!firstServerAlive) {
                                binding.tvStatus.text = "⚠️ Входной сервер не отвечает"
                                binding.tvStatus.setTextColor(warnColor)
                                binding.ivStatusIcon.setColorFilter(warnColor)
                                binding.tvStatusDetail.text = "❌ $serverName ➔ $endpointName"
                            } else {
                                binding.tvStatus.text = "⚠️ Конечный узел не отвечает"
                                binding.tvStatus.setTextColor(warnColor)
                                binding.ivStatusIcon.setColorFilter(warnColor)
                                binding.tvStatusDetail.text = "$baseName❌ $endpointName"
                            }
                        }
                    }
                }
            } else {
                val activeProfile = runningConfig ?: (if (!selectedGuid.isNullOrBlank()) {
                    MmkvManager.decodeServerConfig(selectedGuid.orEmpty())
                } else null)
                val subName = SubscriptionHelper.getSubscriptionName(activeProfile)

                if (serverName.isNotEmpty()) {
                    val baseText = activity.getString(R.string.tv_server_name, serverName)
                    binding.tvStatusDetail.text = if (!subName.isNullOrBlank()) "$baseText • $subName" else baseText
                } else {
                    binding.tvStatusDetail.text = activity.getString(R.string.tv_status_protected)
                }
            }
            binding.tvServerName.isVisible = false
            binding.tvConnectedServerBottom.isVisible = false

            // Подключён: показываем QR кнопку, скрываем кнопку сканирования
            binding.btnShowQr.isVisible = true
            binding.btnScanAdd.isVisible = false
        } else {
            cancelCustomEndpointCheck()
            val grayColor = ContextCompat.getColor(activity, R.color.color_fab_inactive)
            binding.tvStatus.text = activity.getString(R.string.connection_not_connected)
            binding.tvStatus.setTextColor(grayColor)
            binding.tvStatusDetail.text = activity.getString(R.string.tv_status_disconnected_detail)
            binding.btnBigConnect.text = activity.getString(R.string.btn_label_start)
            binding.btnBigConnect.backgroundTintList = ColorStateList.valueOf(grayColor)
            binding.btnSwitchServer.isVisible = false
            binding.tvServerName.isVisible = false
            binding.tvConnectedServerBottom.isVisible = false
            binding.ivStatusIcon.setColorFilter(grayColor)

            // Отключён: скрываем QR кнопку, показываем кнопку сканирования
            binding.btnShowQr.isVisible = false
            binding.btnScanAdd.isVisible = true
        }

        notifyThemeState(
            when {
                !isRunning -> ConnectVisualState.DISCONNECTED
                isOffline -> ConnectVisualState.ERROR
                else -> ConnectVisualState.CONNECTED
            }
        )

        if (!isSubscriptionUpdating()) {
            updateSubscriptionStatusUI()
        }
    }

    private fun isSubTopStatusVisible(): Boolean =
        MmkvManager.decodeSettingsBool(AppConfig.PREF_SUB_SHOW_ELAPSED, true)

    fun updateSubUpdatingHeader(statusText: String, statusColor: Int) {
        val layoutLastUpdate = activity.findViewById<View>(R.id.layout_last_update)
        if (!isSubTopStatusVisible()) {
            layoutLastUpdate?.visibility = View.GONE
            return
        }
        layoutLastUpdate?.visibility = View.VISIBLE
        activity.findViewById<TextView>(R.id.tv_update_status)?.apply {
            text = "Обновление…"
            setTextColor(statusColor)
        }
        activity.findViewById<TextView>(R.id.tv_update_time)?.text = statusText
    }

    fun updateSubscriptionStatusUI() {
        val layoutLastUpdate = activity.findViewById<View>(R.id.layout_last_update)
        val showElapsed = isSubTopStatusVisible()
        if (!showElapsed) {
            layoutLastUpdate?.visibility = View.GONE
            return
        }
        if (isSubscriptionUpdating()) return
        layoutLastUpdate?.visibility = View.VISIBLE

        val subs = MmkvManager.decodeSubscriptions()
        val validCustomGuids = SubscriptionHelper.loadCustomSubs().map { "custom_sub_${it.id}" }.toSet()
        // minOf только по актуальным подпискам, которые ВКЛЮЧЕНЫ и хоть раз обновлялись.
        // Отключенные, доверенные и осиротевшие кастомные подписки не должны влиять на статус и время на главном экране.
        val enabledSubs = subs.filter {
            it.subscription.enabled &&
                !PersonalServersConfig.isPersonalServer(it.guid) &&
                (!it.guid.startsWith("custom_sub_") || it.guid in validCustomGuids)
        }
        val lastUpdateTime = enabledSubs.filter { it.subscription.lastUpdated > 0 }
            .minOfOrNull { it.subscription.lastUpdated } ?: 0L

        val tvStatus = activity.findViewById<TextView>(R.id.tv_update_status) ?: return
        val tvTime = activity.findViewById<TextView>(R.id.tv_update_time) ?: return

        // Проверяем подписки, обновление которых завершилось ошибкой (только среди включенных)
        val failedCount = enabledSubs.count { it.subscription.lastUpdateFailed }
        val showStaleness = MmkvManager.decodeSettingsBool(AppConfig.PREF_SUB_SHOW_STALENESS, false)
        val staleMode = SubStaleMode.fromString(
            MmkvManager.decodeSettingsString(AppConfig.PREF_SUB_STALE_MODE, "CALENDAR_HOUR")
        )
        val staleTimeoutMin = (MmkvManager.decodeSettingsString(AppConfig.PREF_SUB_STALE_TIMEOUT_MIN, "60")?.toIntOrNull() ?: 60)
            .coerceIn(
                SubscriptionStatusEvaluator.MIN_TIMEOUT_MINUTES,
                SubscriptionStatusEvaluator.MAX_TIMEOUT_MINUTES
            )
        val showFailed = MmkvManager.decodeSettingsBool(AppConfig.PREF_SUB_SHOW_FAILED, true)

        val config = SubStatusDisplayConfig(
            showStalenessStatus = showStaleness,
            staleMode = staleMode,
            staleTimeoutMinutes = staleTimeoutMin,
            showFailedStatus = showFailed,
            showElapsedTime = showElapsed
        )

        val eval = SubscriptionStatusEvaluator.evaluate(
            lastUpdateMs = lastUpdateTime,
            failedCount = failedCount,
            isUpdating = false,
            nowMs = System.currentTimeMillis(),
            isSameCalendarHour = { t1, t2 ->
                val c1 = Calendar.getInstance().apply { timeInMillis = t1 }
                val c2 = Calendar.getInstance().apply { timeInMillis = t2 }
                c1.get(Calendar.YEAR) == c2.get(Calendar.YEAR) &&
                    c1.get(Calendar.DAY_OF_YEAR) == c2.get(Calendar.DAY_OF_YEAR) &&
                    c1.get(Calendar.HOUR_OF_DAY) == c2.get(Calendar.HOUR_OF_DAY)
            },
            config = config
        )

        val formattedTime = if (lastUpdateTime > 0) {
            val formatter = SimpleDateFormat("HH:mm", Locale.getDefault())
            val updateTimeStr = formatter.format(Date(lastUpdateTime))
            if (!showElapsed) {
                updateTimeStr
            } else {
                val elapsedMins = eval.elapsedMinutes
                val timeStr = if (elapsedMins < 60) {
                    activity.getString(R.string.time_min, elapsedMins.toString())
                } else {
                    val h = elapsedMins / 60
                    val m = elapsedMins % 60
                    activity.getString(R.string.time_h_m, h.toString(), m.toString())
                }
                activity.getString(R.string.status_passed_time, updateTimeStr, timeStr)
            }
        } else {
            ""
        }

        when (eval.kind) {
            SubStatusKind.FAILED -> {
                tvStatus.text = activity.getString(R.string.status_update_failed, eval.failedCount)
                tvStatus.setTextColor(ContextCompat.getColor(activity, android.R.color.holo_red_light))
                tvTime.text = formattedTime
            }
            SubStatusKind.NO_SUBS -> {
                tvStatus.text = activity.getString(R.string.status_no_subscription)
                tvStatus.setTextColor(ContextCompat.getColor(activity, android.R.color.darker_gray))
                tvTime.text = ""
            }
            SubStatusKind.NEUTRAL_UPDATED -> {
                tvStatus.text = activity.getString(R.string.status_updated_neutral)
                tvStatus.setTextColor(ContextCompat.getColor(activity, android.R.color.holo_green_light))
                tvTime.text = formattedTime
            }
            SubStatusKind.ACTUAL -> {
                tvStatus.text = activity.getString(R.string.status_actual)
                tvStatus.setTextColor(ContextCompat.getColor(activity, android.R.color.holo_green_light))
                tvTime.text = formattedTime
            }
            SubStatusKind.OUTDATED -> {
                tvStatus.text = activity.getString(R.string.status_stale)
                tvStatus.setTextColor(ContextCompat.getColor(activity, android.R.color.holo_orange_light))
                tvTime.text = formattedTime
            }
            SubStatusKind.UPDATING -> Unit
        }
    }

    fun cancelCustomEndpointCheck() {
        customEndpointCheckJob?.cancel()
        customEndpointCheckJob = null
    }

    fun onDestroy() {
        cancelCustomEndpointCheck()
        binding.themeBackdropView.setRenderer(null)
        binding.themeHeroView.setRenderer(null)
    }
}
