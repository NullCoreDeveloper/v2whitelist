package com.kiktor.v2whitelist.ui

import android.app.Dialog
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.net.VpnService
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import android.view.KeyEvent
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.Window
import android.widget.ImageView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.SearchView
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.tabs.TabLayoutMediator
import com.kiktor.v2whitelist.AppConfig
import com.kiktor.v2whitelist.R
import com.kiktor.v2whitelist.core.model.theme.AppVisualTheme
import com.kiktor.v2whitelist.databinding.ActivityMainBinding
import com.kiktor.v2whitelist.enums.EConfigType
import com.kiktor.v2whitelist.enums.PermissionType
import com.kiktor.v2whitelist.extension.toast
import com.kiktor.v2whitelist.extension.toastError
import com.kiktor.v2whitelist.handler.AngConfigManager
import com.kiktor.v2whitelist.handler.FullScanManager
import com.kiktor.v2whitelist.handler.FullScanMode
import com.kiktor.v2whitelist.handler.FullScanUiState
import com.kiktor.v2whitelist.handler.MmkvManager
import com.kiktor.v2whitelist.handler.NotificationManager
import com.kiktor.v2whitelist.handler.PersonalServersManager
import com.kiktor.v2whitelist.handler.SettingsChangeManager
import com.kiktor.v2whitelist.handler.SettingsManager
import com.kiktor.v2whitelist.handler.SmartConnectManager
import com.kiktor.v2whitelist.handler.SmartFailoverManager
import com.kiktor.v2whitelist.handler.SpeedtestManager
import com.kiktor.v2whitelist.handler.V2RayServiceManager
import com.kiktor.v2whitelist.util.Utils
import com.kiktor.v2whitelist.viewmodel.MainViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.kiktor.v2whitelist.handler.SubscriptionHelper

class MainActivity : HelperBaseActivity() {
    companion object {
        const val EXTRA_START_YANDEX_UPDATE = "EXTRA_START_YANDEX_UPDATE"
        const val EXTRA_AUTO_CONNECT = "EXTRA_AUTO_CONNECT"
    }

    private val binding by lazy {
        ActivityMainBinding.inflate(layoutInflater)
    }

    val mainViewModel: MainViewModel by viewModels()
    private var activeJob: Job? = null
    private var isTaskRunning = false
    private var isSubscriptionUpdating = false
    // true пока мы показываем сообщение об ошибке после провала SmartConnect (2.5с задержка)
    private var isShowingError = false
    private var watchdogJob: Job? = null
    private var resumeSyncJob: Job? = null

    private val appUpdater: MainAppUpdater by lazy {
        MainAppUpdater(
            activity = this,
            onConnectButtonEnabledChanged = { enabled -> uiController.setConnectButtonEnabled(enabled) },
            onRequestInstallPermission = { intent -> requestInstallPackagesPermission.launch(intent) }
        )
    }

    private val importExportHelper: MainImportExportHelper by lazy {
        MainImportExportHelper(
            activity = this,
            isRunning = { mainViewModel.isRunning.value == true },
            onReloadServerList = { mainViewModel.reloadServerList() },
            onStartV2Ray = { startV2Ray() },
            onHandleConnectAction = { handleConnectAction() }
        )
    }

    private val uiController: MainUiController by lazy {
        MainUiController(
            activity = this,
            binding = binding,
            isRunning = { mainViewModel.isRunning.value == true },
            isTaskRunning = { isTaskRunning },
            onMarkTaskRunning = { isTaskRunning = true },
            isSubscriptionUpdating = { isSubscriptionUpdating },
            getUiStatus = { mainViewModel.uiStatus.value }
        )
    }

    private fun cancelWatchdog() {
        watchdogJob?.cancel()
        watchdogJob = null
    }

    private var isVpnPermissionPending = false
    private var pendingActionAfterVpnPermission: (() -> Unit)? = null
    private var lastNightMode: String? = null
    private var lastAmoled: Boolean = false
    private var lastPalette: String? = null
    private var lastVisualTheme: AppVisualTheme? = null
    private var activeModeBottomSheet: ModeSettingsBottomSheet? = null

    private val requestInstallPackagesPermission = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        appUpdater.onInstallPermissionResult()
    }

    private val serviceCheckLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        activeModeBottomSheet?.refreshServicesState()
        uiController.updateModeButtonUI()
    }

    private val requestVpnPermission = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        isVpnPermissionPending = false
        val action = pendingActionAfterVpnPermission
        pendingActionAfterVpnPermission = null
        if (it.resultCode == RESULT_OK) {
            action?.invoke() ?: startV2Ray()
        }
    }
    private val requestActivityLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (SettingsChangeManager.consumeRestartService() && mainViewModel.isRunning.value == true) {
            restartV2Ray()
        }
    }
    private val scannerLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK) {
            val scanResult = result.data?.getStringExtra("SCAN_RESULT") ?: return@registerForActivityResult
            importExportHelper.handleScanResult(scanResult)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(binding.root)
        uiController.initTheme()

        importExportHelper.processDeepLink(intent)
        if (intent?.getBooleanExtra(EXTRA_START_YANDEX_UPDATE, false) == true) {
            intent.removeExtra(EXTRA_START_YANDEX_UPDATE)
            handleUpdateSubscriptionViaYandex()
        }
        if (intent?.getBooleanExtra(EXTRA_AUTO_CONNECT, false) == true) {
            intent.removeExtra(EXTRA_AUTO_CONNECT)
            binding.root.post {
                if (mainViewModel.isRunning.value != true && !isTaskRunning) {
                    handleConnectAction()
                }
            }
        }

        if (!SettingsManager.getVisualTheme().isCustom) {
            com.kiktor.v2whitelist.util.PremiumUiHelper.applyPremiumEffects(
                this,
                binding.root,
                binding.statusCard,
                binding.btnBigConnect,
                binding.pulseConnectingView
            )
        }

        binding.btnBigConnect.setOnClickListener { handleConnectAction() }
        binding.themeHeroView.setOnClickListener { handleConnectAction() }
        binding.btnSwitchServer.setOnClickListener { handleSwitchServer() }
        binding.btnSettingsQuick.setOnClickListener { requestActivityLauncher.launch(Intent(this, SettingsActivity::class.java)) }
        binding.btnModeQuick.setOnClickListener {
            val sheet = ModeSettingsBottomSheet(
                activity = this,
                onOpenServiceCheck = { intent -> serviceCheckLauncher.launch(intent) },
                onStateChanged = { uiController.updateModeButtonUI() }
            )
            activeModeBottomSheet = sheet
            sheet.show()
        }
        binding.btnLogcatQuick.setOnClickListener { startActivity(Intent(this, GeekModeActivity::class.java)) }
        binding.btnUpdateSubQuick.setOnClickListener { handleUpdateSubscription() }
        binding.btnFilterQuick.setOnClickListener { startActivity(Intent(this, LocationFilterActivity::class.java)) }
        binding.btnShareQuick.setOnClickListener { importExportHelper.handleShareApp() }
        binding.btnOpenServerList.setOnClickListener { startActivity(Intent(this, ServerListActivity::class.java)) }
        findViewById<View>(R.id.layout_last_update)?.setOnClickListener {
            startActivity(Intent(this, CustomSubscriptionsActivity::class.java))
        }

        // QR-код текущего подключённого сервера
        binding.btnShowQr.setOnClickListener { importExportHelper.showCurrentServerQr() }

        // Сканирование QR для добавления сервера (когда отключён)
        binding.btnScanAdd.setOnClickListener {
            scannerLauncher.launch(Intent(this, ScannerActivity::class.java))
        }
        
        // Вставка из буфера обмена (по долгому нажатию на сканер)
        binding.btnScanAdd.setOnLongClickListener {
            importExportHelper.importConfigViaClipboard()
            true
        }

        binding.btnAboutQuick.setOnClickListener {
            val bottomSheetView = layoutInflater.inflate(R.layout.layout_about_bottom_sheet, null)
            bottomSheetView.findViewById<android.widget.TextView>(R.id.tv_version)?.text = getString(R.string.about_version_format, com.kiktor.v2whitelist.BuildConfig.VERSION_NAME)

            var dismissAction: () -> Unit = {}

            val tvLinkTg = bottomSheetView.findViewById<android.widget.TextView>(R.id.tv_link_tg)
            val tvLinkRepo = bottomSheetView.findViewById<android.widget.TextView>(R.id.tv_link_repo)
            val tvLinkProfile = bottomSheetView.findViewById<android.widget.TextView>(R.id.tv_link_profile)

            tvLinkTg?.setOnClickListener {
                com.kiktor.v2whitelist.util.Utils.openUri(this, "https://t.me/NullCoreDeveloper")
                dismissAction()
            }
            tvLinkRepo?.setOnClickListener {
                com.kiktor.v2whitelist.util.Utils.openUri(this, "https://github.com/NullCoreDeveloper/v2whitelist")
                dismissAction()
            }
            tvLinkProfile?.setOnClickListener {
                com.kiktor.v2whitelist.util.Utils.openUri(this, "https://github.com/NullCoreDeveloper")
                dismissAction()
            }

            if (com.kiktor.v2whitelist.util.Utils.isTv(this)) {
                listOfNotNull(tvLinkTg, tvLinkRepo, tvLinkProfile).forEach {
                    it.isFocusable = true
                    it.isFocusableInTouchMode = true
                }
                val dialog = com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
                    .setView(bottomSheetView)
                    .setPositiveButton(android.R.string.ok, null)
                    .create()
                dismissAction = { dialog.dismiss() }
                dialog.show()
                dialog.window?.let { window ->
                    val displayMetrics = resources.displayMetrics
                    val targetWidth = (displayMetrics.widthPixels * 0.7).toInt().coerceAtMost(com.kiktor.v2whitelist.util.Utils.dp2px(this, 600))
                    window.setLayout(targetWidth, android.view.ViewGroup.LayoutParams.WRAP_CONTENT)
                }
                bottomSheetView.post { tvLinkTg?.requestFocus() }
            } else {
                val bottomSheetDialog = com.google.android.material.bottomsheet.BottomSheetDialog(this)
                bottomSheetDialog.behavior.state = com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED
                bottomSheetDialog.behavior.skipCollapsed = true
                dismissAction = { bottomSheetDialog.dismiss() }
                bottomSheetDialog.setContentView(bottomSheetView)
                bottomSheetDialog.show()
            }
        }

        setupViewModel()
        mainViewModel.reloadServerList()

        SubscriptionHelper.migrateLegacyModeIfNeeded()
        uiController.updateModeButtonUI()

        checkAndRequestPermission(PermissionType.POST_NOTIFICATIONS) {
        }
        
        checkBatteryOptimization()
        appUpdater.checkAppUpdate()

        // Периодически обновляем отображение прошедшего времени ("прошло X мин") пока экран активен
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (true) {
                    uiController.updateSubscriptionStatusUI()
                    delay(30_000L)
                }
            }
        }
    }

    private fun handleUpdateSubscription() {
        if (FullScanManager.state.value.isScanning) {
            toast(R.string.status_full_scan_running)
            return
        }
        if (isTaskRunning || SmartConnectManager.isScanning.get()) {
            cancelActiveTask()
            return
        }
        isSubscriptionUpdating = true
        activeJob = lifecycleScope.launch {
            val updateViaYandexOnBs = MmkvManager.decodeSettingsBool(AppConfig.PREF_UPDATE_VIA_YANDEX_ON_BS, false)
            val isBs = com.kiktor.v2whitelist.handler.NetworkManager.checkInternetStatus() == 1
            val isVpnActive = com.kiktor.v2whitelist.handler.NetworkManager.isVpnActive(this@MainActivity)
            val isYandexMode = updateViaYandexOnBs && isBs && !isVpnActive

            val statusMsg = if (isYandexMode) getString(R.string.msg_yandex_update_started) else getString(R.string.status_updating_subscription)
            uiController.setConnectingState(statusMsg)
            if (isYandexMode) {
                binding.tvStatus.text = "Обновление через Яндекс"
            }
            try {
                SubscriptionHelper.updateSubscription(this@MainActivity)
                mainViewModel.reloadServerList()
            } finally {
                withContext(NonCancellable) {
                    isSubscriptionUpdating = false
                    isTaskRunning = false
                    activeJob = null
                    uiController.updateUIState(mainViewModel.isRunning.value == true)
                    uiController.updateSubscriptionStatusUI()
                }
            }
        }
    }

    fun handleUpdateSubscriptionViaYandex() {
        if (FullScanManager.state.value.isScanning) {
            toast(R.string.status_full_scan_running)
            return
        }
        if (MmkvManager.decodeSettingsBool(AppConfig.PREF_UPDATE_SUB_ONLY_VIA_VPN, false)) {
            toast("Обновление через Яндекс недоступно: включено обновление только через VPN")
            return
        }
        if (isTaskRunning || SmartConnectManager.isScanning.get()) {
            cancelActiveTask()
            return
        }
        isSubscriptionUpdating = true
        activeJob = lifecycleScope.launch {
            uiController.setConnectingState(getString(R.string.msg_yandex_update_started))
            binding.tvStatus.text = "Обновление через Яндекс"
            try {
                val count = com.kiktor.v2whitelist.handler.YandexTranslateUpdater.updateAllViaYandex(
                    context = this@MainActivity,
                    isDebug = true,
                    sequential = false
                )
                mainViewModel.reloadServerList()
                if (count > 0) {
                    toast(getString(R.string.msg_yandex_update_success, count))
                } else {
                    toast(R.string.msg_yandex_update_fail)
                }
            } finally {
                withContext(NonCancellable) {
                    isSubscriptionUpdating = false
                    isTaskRunning = false
                    activeJob = null
                    uiController.updateUIState(mainViewModel.isRunning.value == true)
                    uiController.updateSubscriptionStatusUI()
                }
            }
        }
    }

    private fun setupViewModel() {
        mainViewModel.isRunning.observe(this) { isRunning ->
            if (isRunning) {
                // Не сбрасываем состояние поиска, если в фоне всё ещё идёт сканирование (например, при switchServer)
                if (!SmartConnectManager.isScanning.get() && !isSubscriptionUpdating) {
                    cancelWatchdog()
                    isTaskRunning = false
                    isShowingError = false
                    uiController.updateUIState(true)
                }
            } else {
                if (activeJob == null && !SmartConnectManager.isScanning.get()) {
                    cancelWatchdog()
                    isTaskRunning = false
                }
                // Не сбрасываем UI пока идёт поиск ИЛИ пока сканирует ИЛИ пока показываем ошибку
                if (!isTaskRunning && !SmartConnectManager.isScanning.get() && !isShowingError) {
                    uiController.updateUIState(false)
                }
            }
        }
        mainViewModel.uiStatus.observe(this) { status ->
            // Показываем статус пока идёт задача ИЛИ пока сканирует ИЛИ пока показываем ошибку
            if (isTaskRunning || SmartConnectManager.isScanning.get() || isShowingError) {
                if (!isTaskRunning && SmartConnectManager.isScanning.get()) {
                    uiController.setConnectingState(status)
                    cancelWatchdog()
                    watchdogJob = lifecycleScope.launch {
                        while (SmartConnectManager.isScanning.get()) {
                            delay(200)
                        }
                        delay(300)
                        isTaskRunning = false
                        uiController.updateUIState(V2RayServiceManager.isRunning())
                        uiController.updateSubscriptionStatusUI()
                    }
                } else {
                    binding.tvStatusDetail.text = status
                }
                if (isSubscriptionUpdating) {
                    uiController.updateSubUpdatingHeader(status, ContextCompat.getColor(this, R.color.color_fab_active))
                }
            } else if (SmartConnectManager.isScanning.get()) {
                uiController.setConnectingState(status)
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    var wasFullScanning = false
                    FullScanManager.state.collect { scan ->
                        if (scan.isScanning) {
                            wasFullScanning = true
                            if (!SmartConnectManager.isScanning.get() && !isSubscriptionUpdating && !isTaskRunning) {
                                uiController.applyFullScanUiState(scan)
                            }
                        } else if (wasFullScanning) {
                            wasFullScanning = false
                            if (!SmartConnectManager.isScanning.get() && !isSubscriptionUpdating && !isTaskRunning) {
                                uiController.updateUIState(mainViewModel.isRunning.value == true)
                            }
                        }
                    }
                }
                launch {
                    SmartFailoverManager.isPhysicalNetworkOffline.collect {
                        if (!isTaskRunning && !SmartConnectManager.isScanning.get() && !FullScanManager.state.value.isScanning && !isShowingError) {
                            uiController.updateUIState(mainViewModel.isRunning.value == true)
                        }
                    }
                }
            }
        }
        mainViewModel.updateListAction.observe(this) {
            uiController.updateSubscriptionStatusUI()
        }
        mainViewModel.startListenBroadcast()
        mainViewModel.initAssets(assets)
    }

    private fun handleConnectAction() {
        if (appUpdater.isInteractionActive) return
        if (com.kiktor.v2whitelist.handler.MmkvManager.decodeSettingsBool(AppConfig.PREF_PREMIUM_HAPTIC, true)) {
            binding.btnBigConnect.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
        }
        if (FullScanManager.state.value.isScanning) {
            FullScanManager.stopFullScan()
            uiController.updateUIState(mainViewModel.isRunning.value == true)
            return
        }
        if (isTaskRunning || SmartConnectManager.isScanning.get()) {
            cancelActiveTask()
            return
        }
        if (mainViewModel.isRunning.value == true || V2RayServiceManager.isRunning()) {
            cancelWatchdog()
            isTaskRunning = false
            isShowingError = false
            V2RayServiceManager.stopVService(this)
            mainViewModel.isRunning.value = false
            uiController.updateUIState(false)
        } else {
            if (com.kiktor.v2whitelist.handler.NetworkManager.hasTunInterface() &&
                !V2RayServiceManager.isKillswitchHoldActive() &&
                V2RayServiceManager.isDaemonProcessAlive(this)
            ) {
                Log.w(AppConfig.TAG, "handleConnectAction: Cleaning up lingering zombie TUN interface before connect")
                V2RayServiceManager.forceCleanupZombieVpn(this)
            }
            if (SettingsManager.isVpnMode()) {
                val intent = android.net.VpnService.prepare(this)
                if (intent != null) {
                    if (!isVpnPermissionPending) {
                        isVpnPermissionPending = true
                        pendingActionAfterVpnPermission = { startConnectFlow() }
                        requestVpnPermission.launch(intent)
                    }
                    return
                }
            }
            startConnectFlow()
        }
    }

    private fun startConnectFlow() {
        cancelWatchdog()
        activeJob = lifecycleScope.launch {
            uiController.setConnectingState()
            var success = false
            try {
                success = SmartConnectManager.smartConnect(this@MainActivity)
            } catch (e: kotlinx.coroutines.CancellationException) {
                success = true // Предотвращаем показ красного экрана с ошибкой при отмене
                throw e
            } finally {
                // withContext(NonCancellable) гарантирует выполнение даже если job отменён
                withContext(NonCancellable) {
                    if (!success) {
                        // Показываем ошибку 2.5с, чтобы пользователь успел прочитать
                        isTaskRunning = false
                        isShowingError = true
                        delay(2500)
                        isShowingError = false
                        if (!SmartConnectManager.isScanning.get()) {
                            uiController.updateUIState(mainViewModel.isRunning.value == true)
                        }
                    } else {
                        if (mainViewModel.isRunning.value == true) {
                            isTaskRunning = false
                            uiController.updateUIState(true)
                        } else {
                            // Сервис еще запускается. Оставляем интерфейс оранжевым!
                            // Observer сам переведет его в зеленый, когда придет MSG_STATE_START_SUCCESS
                            // Предохранитель 30 секунд на случай тихого падения
                            cancelWatchdog()
                            watchdogJob = lifecycleScope.launch {
                                var waited = 0
                                while (waited < 7000 && !V2RayServiceManager.isRunning() && isTaskRunning && activeJob == null) {
                                    delay(250)
                                    waited += 250
                                }
                                if (isTaskRunning && activeJob == null && !SmartConnectManager.isScanning.get()) {
                                    isTaskRunning = false
                                    uiController.updateUIState(V2RayServiceManager.isRunning())
                                }
                            }
                        }
                    }
                    activeJob = null
                }
            }
        }
    }

    private fun handleSwitchServer() {
        if (FullScanManager.state.value.isScanning) {
            toast(R.string.status_full_scan_running)
            return
        }
        if (isTaskRunning || SmartConnectManager.isScanning.get()) {
            cancelActiveTask()
            return
        }
        cancelWatchdog()
        activeJob = lifecycleScope.launch {
            uiController.setConnectingState()
            var success = false
            try {
                success = SmartConnectManager.switchServer(this@MainActivity)
            } catch (e: kotlinx.coroutines.CancellationException) {
                success = true
                throw e
            } finally {
                withContext(NonCancellable) {
                    if (!success) {
                        isTaskRunning = false
                        isShowingError = true
                        delay(2500)
                        isShowingError = false
                        if (!SmartConnectManager.isScanning.get()) {
                            uiController.updateUIState(mainViewModel.isRunning.value == true)
                        }
                    } else {
                        if (mainViewModel.isRunning.value == true) {
                            isTaskRunning = false
                            uiController.updateUIState(true)
                        } else {
                            cancelWatchdog()
                            watchdogJob = lifecycleScope.launch {
                                var waited = 0
                                while (waited < 7000 && !V2RayServiceManager.isRunning() && isTaskRunning && activeJob == null) {
                                    delay(250)
                                    waited += 250
                                }
                                if (isTaskRunning && activeJob == null && !SmartConnectManager.isScanning.get()) {
                                    isTaskRunning = false
                                    uiController.updateUIState(V2RayServiceManager.isRunning())
                                }
                            }
                        }
                    }
                    activeJob = null
                }
            }
        }
    }

    private fun cancelActiveTask() {
        cancelWatchdog()
        val hadActiveJob = activeJob != null
        activeJob?.cancel()
        activeJob = null
        uiController.cancelCustomEndpointCheck()
        isSubscriptionUpdating = false
        isTaskRunning = false
        isShowingError = false
        if (!hadActiveJob) {
            SmartConnectManager.isScanning.forceReset()
        }
        NotificationManager.cancelScanningNotification(this)
        uiController.updateUIState(mainViewModel.isRunning.value == true)
        uiController.updateSubscriptionStatusUI()
    }

    override fun onPause() {
        uiController.setThemeAnimationsPaused(true)
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        val currentNightMode = MmkvManager.decodeSettingsString(AppConfig.PREF_UI_MODE_NIGHT)
        val currentAmoled = SettingsManager.isAmoledBlackEnabled()
        val currentPalette = MmkvManager.decodeSettingsString(AppConfig.PREF_THEME_PALETTE)
        val currentVisualTheme = SettingsManager.getVisualTheme()
        if (lastNightMode != null && (
            lastNightMode != currentNightMode ||
            lastAmoled != currentAmoled ||
            lastPalette != currentPalette ||
            lastVisualTheme != currentVisualTheme
        )) {
            recreate()
            return
        }
        lastNightMode = currentNightMode
        lastAmoled = currentAmoled
        lastPalette = currentPalette
        lastVisualTheme = currentVisualTheme
        uiController.setThemeAnimationsPaused(false)

        PersonalServersManager.sanitizeExitNode()
        uiController.updateSubscriptionStatusUI()
        uiController.updateModeButtonUI()
        activeModeBottomSheet?.refreshServicesState()

        if (SmartConnectManager.isScanning.get()) {
            uiController.setConnectingState(mainViewModel.uiStatus.value)
            cancelWatchdog()
            watchdogJob = lifecycleScope.launch {
                while (SmartConnectManager.isScanning.get()) {
                    delay(200)
                }
                delay(300)
                isTaskRunning = false
                val running = V2RayServiceManager.isRunningAsync()
                uiController.updateUIState(running)
                uiController.updateSubscriptionStatusUI()
            }
        }

        resumeSyncJob?.cancel()
        resumeSyncJob = lifecycleScope.launch {
            val isReallyRunning = V2RayServiceManager.isRunningAsync()
            if (!isReallyRunning) {
                if (mainViewModel.isRunning.value == true || MmkvManager.decodeSettingsBool(AppConfig.PREF_IS_SERVICE_RUNNING, false)) {
                    Log.w(AppConfig.TAG, "onResume: Desync detected! UI/MMKV thought VPN was running, but OS reports it is dead. Self-healing...")
                    MmkvManager.encodeSettings(AppConfig.PREF_IS_SERVICE_RUNNING, false)
                    mainViewModel.isRunning.value = false
                    NotificationManager.cancelNotification()
                }
                if (!isTaskRunning && !SmartConnectManager.isScanning.get() && !isShowingError) {
                    uiController.updateUIState(false)
                }
                val hasZombieTun = withContext(Dispatchers.IO) {
                    com.kiktor.v2whitelist.handler.NetworkManager.hasTunInterface()
                }
                if (hasZombieTun &&
                    !V2RayServiceManager.isKillswitchHoldActive() &&
                    V2RayServiceManager.isDaemonProcessAlive(this@MainActivity)
                ) {
                    Log.w(AppConfig.TAG, "onResume: Detected lingering zombie TUN interface! Cleaning up to restore internet...")
                    V2RayServiceManager.forceCleanupZombieVpn(this@MainActivity)
                }
            } else {
                if (mainViewModel.isRunning.value != true) {
                    mainViewModel.isRunning.value = true
                }
                if (!isTaskRunning && !SmartConnectManager.isScanning.get() && !isShowingError) {
                    uiController.updateUIState(true)
                }
                withContext(Dispatchers.IO) {
                    SmartFailoverManager.refreshPhysicalNetworkState(applicationContext)
                }
            }
        }
    }

    fun startV2Ray() {
        if (SettingsManager.isVpnMode()) {
            val intent = android.net.VpnService.prepare(this)
            if (intent != null) {
                if (!isVpnPermissionPending) {
                    isVpnPermissionPending = true
                    pendingActionAfterVpnPermission = { startV2Ray() }
                    requestVpnPermission.launch(intent)
                }
                return
            }
        }
        V2RayServiceManager.startVService(this)
    }

    fun restartV2Ray() {
        if (SettingsManager.isVpnMode()) {
            val intent = android.net.VpnService.prepare(this)
            if (intent != null) {
                if (!isVpnPermissionPending) {
                    isVpnPermissionPending = true
                    pendingActionAfterVpnPermission = { restartV2Ray() }
                    requestVpnPermission.launch(intent)
                }
                return
            }
        }
        if (mainViewModel.isRunning.value == true) {
            V2RayServiceManager.restartVService(this)
        } else {
            startV2Ray()
        }
    }

    private fun checkBatteryOptimization() {
        if (MmkvManager.getBatteryOptimizationAsked()) return

        val powerManager = getSystemService(POWER_SERVICE) as PowerManager
        if (!powerManager.isIgnoringBatteryOptimizations(packageName)) {
            com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
                .setTitle(R.string.dialog_battery_optimization_title)
                .setMessage(R.string.dialog_battery_optimization_message)
                .setPositiveButton(R.string.dialog_battery_optimization_ok) { _, _ ->
                    val intent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                    try {
                        startActivity(intent)
                    } catch (e: Exception) {
                        toast(R.string.toast_battery_settings_error)
                    }
                }
                .setNegativeButton(R.string.dialog_battery_optimization_no_remind) { _, _ ->
                    MmkvManager.setBatteryOptimizationAsked(true)
                }
                .setNeutralButton(R.string.btn_label_cancel, null)
                .show()
        }
    }


    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        importExportHelper.processDeepLink(intent)
        if (intent.getBooleanExtra(EXTRA_START_YANDEX_UPDATE, false)) {
            intent.removeExtra(EXTRA_START_YANDEX_UPDATE)
            handleUpdateSubscriptionViaYandex()
        }
        if (intent.getBooleanExtra(EXTRA_AUTO_CONNECT, false)) {
            intent.removeExtra(EXTRA_AUTO_CONNECT)
            binding.root.post {
                if (mainViewModel.isRunning.value != true && !isTaskRunning) {
                    handleConnectAction()
                }
            }
        }
    }

    override fun onDestroy() {
        uiController.onDestroy()
        super.onDestroy()
    }
}
