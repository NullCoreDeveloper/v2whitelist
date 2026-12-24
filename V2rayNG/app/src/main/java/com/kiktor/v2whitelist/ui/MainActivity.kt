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
    private var customEndpointCheckJob: Job? = null
    // true пока мы показываем сообщение об ошибке после провала SmartConnect (2.5с задержка)
    private var isShowingError = false
    private var watchdogJob: Job? = null
    private var resumeSyncJob: Job? = null
    private var pendingInstallApkFile: java.io.File? = null

    private fun cancelWatchdog() {
        watchdogJob?.cancel()
        watchdogJob = null
    }

    private var isVpnPermissionPending = false
    private var pendingActionAfterVpnPermission: (() -> Unit)? = null
    private var lastNightMode: String? = null
    private var lastAmoled: Boolean = false
    private var lastPalette: String? = null
    private var activeModeBottomSheet: ModeSettingsBottomSheet? = null

    private val requestInstallPackagesPermission = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        val pendingFile = pendingInstallApkFile
        if (pendingFile != null && pendingFile.exists()) {
            val canInstall = android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.O ||
                packageManager.canRequestPackageInstalls()
            if (canInstall) {
                pendingInstallApkFile = null
                installApk(pendingFile)
            } else {
                toast(R.string.update_install_permission_required)
            }
        }
    }

    private val serviceCheckLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        activeModeBottomSheet?.refreshServicesState()
        updateModeButtonUI()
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

            // Безопасный AI-патч настроек PROBEL-PATCH-V1
            if (com.kiktor.v2whitelist.core.model.diagnostics.AiSettingsPatchParser.containsPatch(scanResult)) {
                com.kiktor.v2whitelist.helper.AiDiagnosticsHelper.showApplyPatchDialog(this, scanResult)
                return@registerForActivityResult
            }

            // Если это наш диплинк на подписку или пресет
            if (processDeepLinkString(scanResult)) return@registerForActivityResult
            
            val oldServers = MmkvManager.decodeServerList()
            val (count, _) = com.kiktor.v2whitelist.handler.AngConfigManager.importBatchConfig(scanResult, "", true)
            if (count > 0) {
                toast(getString(R.string.title_import_config_count, count))
                mainViewModel.reloadServerList()
                
                // Авто-подключение после сканирования
                val newServers = MmkvManager.decodeServerList()
                val addedGuid = newServers.firstOrNull { !oldServers.contains(it) }

                if (addedGuid != null) {
                    MmkvManager.setSelectServer(addedGuid)
                    MmkvManager.saveLastConnectedServer(addedGuid)
                    if (mainViewModel.isRunning.value == true) {
                        com.kiktor.v2whitelist.util.MessageUtil.sendMsg2Service(this, AppConfig.MSG_STATE_SWITCH_SERVER, "")
                    } else {
                        startV2Ray()
                    }
                } else {
                    handleConnectAction()
                }
                
                // Умный догруз подписок: если обычных серверов почти нет, обновляем их через новый туннель
                val regularServers = MmkvManager.decodeServerList().count { guid ->
                    val profile = MmkvManager.decodeServerConfig(guid)
                    profile != null && !com.kiktor.v2whitelist.core.model.PersonalServersConfig.isPersonalServer(profile.subscriptionId)
                }
                if (regularServers <= count + 1) { // Если были пустыми или только этот сервер
                    lifecycleScope.launch {
                        delay(5000) // Ждем 5 сек, пока VPN поднимется
                        if (mainViewModel.isRunning.value == true) {
                            com.kiktor.v2whitelist.handler.SubscriptionHelper.updateSubscription(this@MainActivity)
                            mainViewModel.reloadServerList()
                        }
                    }
                }
            } else {
                toast(R.string.toast_incorrect_protocol)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(binding.root)

        processDeepLink(intent)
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

        com.kiktor.v2whitelist.util.PremiumUiHelper.applyPremiumEffects(
            this,
            binding.root,
            binding.statusCard,
            binding.btnBigConnect,
            binding.pulseConnectingView
        )

        binding.btnBigConnect.setOnClickListener { handleConnectAction() }
        binding.btnSwitchServer.setOnClickListener { handleSwitchServer() }
        binding.btnSettingsQuick.setOnClickListener { requestActivityLauncher.launch(Intent(this, SettingsActivity::class.java)) }
        binding.btnModeQuick.setOnClickListener {
            val sheet = ModeSettingsBottomSheet(
                activity = this,
                onOpenServiceCheck = { intent -> serviceCheckLauncher.launch(intent) },
                onStateChanged = { updateModeButtonUI() }
            )
            activeModeBottomSheet = sheet
            sheet.show()
        }
        binding.btnLogcatQuick.setOnClickListener { startActivity(Intent(this, GeekModeActivity::class.java)) }
        binding.btnUpdateSubQuick.setOnClickListener { handleUpdateSubscription() }
        binding.btnFilterQuick.setOnClickListener { startActivity(Intent(this, LocationFilterActivity::class.java)) }
        binding.btnShareQuick.setOnClickListener { handleShareApp() }
        binding.btnOpenServerList.setOnClickListener { startActivity(Intent(this, ServerListActivity::class.java)) }
        findViewById<View>(R.id.layout_last_update)?.setOnClickListener {
            startActivity(Intent(this, CustomSubscriptionsActivity::class.java))
        }

        // QR-код текущего подключённого сервера
        binding.btnShowQr.setOnClickListener { showCurrentServerQr() }

        // Сканирование QR для добавления сервера (когда отключён)
        binding.btnScanAdd.setOnClickListener {
            scannerLauncher.launch(Intent(this, ScannerActivity::class.java))
        }
        
        // Вставка из буфера обмена (по долгому нажатию на сканер)
        binding.btnScanAdd.setOnLongClickListener {
            importConfigViaClipboard()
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
        updateModeButtonUI()

        checkAndRequestPermission(PermissionType.POST_NOTIFICATIONS) {
        }
        
        checkBatteryOptimization()
        checkAppUpdate()

        // Периодически обновляем отображение прошедшего времени ("прошло X мин") пока экран активен
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (true) {
                    updateSubscriptionStatusUI()
                    delay(30_000L)
                }
            }
        }
    }

    private fun updateModeButtonUI() {
        val label = when (SubscriptionHelper.getCurrentScenario()) {
            com.kiktor.v2whitelist.core.model.AppScenario.WHITELIST -> getString(R.string.mode_option_wl)
            com.kiktor.v2whitelist.core.model.AppScenario.VPN_BLACKLIST -> getString(R.string.mode_option_bl)
            else -> getString(R.string.mode_option_auto)
        }
        binding.btnModeQuick.text = getString(R.string.btn_mode_label, label)
    }

    private fun checkAppUpdate() {
        val policy = com.kiktor.v2whitelist.handler.NetworkControlManager.getPolicy()
        if (!policy.appUpdateCheckEnabled || !policy.appUpdateCheckOnStartup) return
        
        val includePreRelease = com.kiktor.v2whitelist.handler.MmkvManager.decodeSettingsBool(AppConfig.PREF_CHECK_UPDATE_PRE_RELEASE, false)
        
        lifecycleScope.launch {
            try {
                val result = com.kiktor.v2whitelist.handler.UpdateCheckerManager.checkForUpdate(includePreRelease)
                if (result.hasUpdate && !result.downloadUrl.isNullOrEmpty()) {
                    showUpdateNotification(result)
                }
            } catch (e: Exception) {
                Log.d(AppConfig.TAG, "Auto update check failed: ${e.message}")
            }
        }
    }

    private fun showUpdateNotification(result: com.kiktor.v2whitelist.dto.CheckUpdateResult) {
        if (isUpdateInteractionActive || isFinishing || isDestroyed) return
        isUpdateInteractionActive = true
        binding.btnBigConnect.isEnabled = false

        val dialogView = layoutInflater.inflate(R.layout.layout_update_dialog, null)
        val tvTitle = dialogView.findViewById<android.widget.TextView>(R.id.tv_update_title)
        val tvToggle = dialogView.findViewById<android.widget.TextView>(R.id.tv_update_changelog_toggle)
        val scrollChangelog = dialogView.findViewById<android.view.View>(R.id.scroll_changelog)
        val tvChangelog = dialogView.findViewById<android.widget.TextView>(R.id.tv_update_changelog)

        tvTitle.text = getString(R.string.update_new_version_found, result.latestVersion)
        com.kiktor.v2whitelist.util.MarkdownUtil.applyToTextView(tvChangelog, result.releaseNotes)

        var isExpanded = false
        tvToggle.setOnClickListener {
            isExpanded = !isExpanded
            scrollChangelog.visibility = if (isExpanded) android.view.View.VISIBLE else android.view.View.GONE
            tvToggle.text = if (isExpanded) getString(R.string.changelog_hide) else getString(R.string.changelog_show)
        }

        var startingDownload = false
        val dialog = androidx.appcompat.app.AlertDialog.Builder(this)
            .setView(dialogView)
            .setCancelable(false)
            .setPositiveButton(R.string.update_now) { _, _ ->
                if (result.downloadUrl != null) {
                    startingDownload = true
                    downloadAndInstall(result)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        dialog.setCanceledOnTouchOutside(false)
        dialog.setOnDismissListener {
            if (!startingDownload) {
                isUpdateInteractionActive = false
                binding.btnBigConnect.isEnabled = true
            }
        }
        dialog.show()
    }

    private fun downloadAndInstall(result: com.kiktor.v2whitelist.dto.CheckUpdateResult) {
        isUpdateInteractionActive = true
        binding.btnBigConnect.isEnabled = false
        val progressBar = android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            val pad = (24 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, pad)
        }
        val progressDialog = androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(R.string.title_downloading_update)
            .setView(progressBar)
            .setCancelable(false)
            .create()
        progressDialog.show()

        lifecycleScope.launch {
            try {
                val apkFile = com.kiktor.v2whitelist.handler.UpdateCheckerManager.downloadApk(this@MainActivity, result.downloadUrl!!) { progress ->
                    runOnUiThread {
                        progressBar.progress = progress
                    }
                }
                progressDialog.dismiss()
                if (apkFile != null && apkFile.exists()) {
                    toast(R.string.update_verifying_signature)
                    val isValid = com.kiktor.v2whitelist.handler.UpdateCheckerManager.verifyDownloadedUpdate(
                        this@MainActivity,
                        apkFile,
                        result.checksumUrl,
                        result.apkFileName
                    )
                    if (!isValid) {
                        apkFile.delete()
                        toast(R.string.update_signature_failed)
                        return@launch
                    }
                    installApk(apkFile)
                } else {
                    toast(R.string.update_failed_download)
                }
            } catch (e: Exception) {
                progressDialog.dismiss()
                Log.e(AppConfig.TAG, "Update failed: ${e.message}")
                toast(e.message ?: getString(R.string.update_failed_download))
            } finally {
                isUpdateInteractionActive = false
                binding.btnBigConnect.isEnabled = true
            }
        }
    }

    private fun installApk(apkFile: java.io.File) {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O && !packageManager.canRequestPackageInstalls()) {
            pendingInstallApkFile = apkFile
            toast(R.string.update_install_permission_required)
            val permIntent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:$packageName")
            )
            requestInstallPackagesPermission.launch(permIntent)
            return
        }
        try {
            val intent = Intent(Intent.ACTION_VIEW)
            val apkUri = androidx.core.content.FileProvider.getUriForFile(
                this,
                "${com.kiktor.v2whitelist.BuildConfig.APPLICATION_ID}.cache",
                apkFile
            )
            intent.setDataAndType(apkUri, "application/vnd.android.package-archive")
            intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION
            startActivity(intent)
        } catch (e: Exception) {
            Log.e(AppConfig.TAG, "Failed to start install intent: ${e.message}")
            toast(R.string.update_failed_installer)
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
            setConnectingState(statusMsg)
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
                    updateUIState(mainViewModel.isRunning.value == true)
                    updateSubscriptionStatusUI()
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
            setConnectingState(getString(R.string.msg_yandex_update_started))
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
                    updateUIState(mainViewModel.isRunning.value == true)
                    updateSubscriptionStatusUI()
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
                    updateUIState(true)
                }
            } else {
                if (activeJob == null && !SmartConnectManager.isScanning.get()) {
                    cancelWatchdog()
                    isTaskRunning = false
                }
                // Не сбрасываем UI пока идёт поиск ИЛИ пока сканирует ИЛИ пока показываем ошибку
                if (!isTaskRunning && !SmartConnectManager.isScanning.get() && !isShowingError) {
                    updateUIState(false)
                }
            }
        }
        mainViewModel.uiStatus.observe(this) { status ->
            // Показываем статус пока идёт задача ИЛИ пока сканирует ИЛИ пока показываем ошибку
            if (isTaskRunning || SmartConnectManager.isScanning.get() || isShowingError) {
                if (!isTaskRunning && SmartConnectManager.isScanning.get()) {
                    setConnectingState(status)
                    cancelWatchdog()
                    watchdogJob = lifecycleScope.launch {
                        while (SmartConnectManager.isScanning.get()) {
                            delay(200)
                        }
                        delay(300)
                        isTaskRunning = false
                        updateUIState(V2RayServiceManager.isRunning())
                        updateSubscriptionStatusUI()
                    }
                } else {
                    binding.tvStatusDetail.text = status
                }
                if (isSubscriptionUpdating) {
                    updateSubUpdatingHeader(status, ContextCompat.getColor(this, R.color.color_fab_active))
                }
            } else if (SmartConnectManager.isScanning.get()) {
                setConnectingState(status)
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
                                applyFullScanUiState(scan)
                            }
                        } else if (wasFullScanning) {
                            wasFullScanning = false
                            if (!SmartConnectManager.isScanning.get() && !isSubscriptionUpdating && !isTaskRunning) {
                                updateUIState(mainViewModel.isRunning.value == true)
                            }
                        }
                    }
                }
                launch {
                    SmartFailoverManager.isPhysicalNetworkOffline.collect {
                        if (!isTaskRunning && !SmartConnectManager.isScanning.get() && !FullScanManager.state.value.isScanning && !isShowingError) {
                            updateUIState(mainViewModel.isRunning.value == true)
                        }
                    }
                }
            }
        }
        mainViewModel.updateListAction.observe(this) {
            updateSubscriptionStatusUI()
        }
        mainViewModel.startListenBroadcast()
        mainViewModel.initAssets(assets)
    }

    private var isUpdateInteractionActive = false

    private fun handleConnectAction() {
        if (isUpdateInteractionActive) return
        if (com.kiktor.v2whitelist.handler.MmkvManager.decodeSettingsBool(AppConfig.PREF_PREMIUM_HAPTIC, true)) {
            binding.btnBigConnect.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
        }
        if (FullScanManager.state.value.isScanning) {
            FullScanManager.stopFullScan()
            updateUIState(mainViewModel.isRunning.value == true)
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
            updateUIState(false)
        } else {
            if (com.kiktor.v2whitelist.handler.NetworkManager.hasTunInterface()) {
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
            setConnectingState()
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
                            updateUIState(mainViewModel.isRunning.value == true)
                        }
                    } else {
                        if (mainViewModel.isRunning.value == true) {
                            isTaskRunning = false
                            updateUIState(true)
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
                                    updateUIState(V2RayServiceManager.isRunning())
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
            setConnectingState()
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
                            updateUIState(mainViewModel.isRunning.value == true)
                        }
                    } else {
                        if (mainViewModel.isRunning.value == true) {
                            isTaskRunning = false
                            updateUIState(true)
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
                                    updateUIState(V2RayServiceManager.isRunning())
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
        activeJob?.cancel()
        activeJob = null
        customEndpointCheckJob?.cancel()
        isSubscriptionUpdating = false
        isTaskRunning = false
        isShowingError = false
        SmartConnectManager.isScanning.set(false)
        NotificationManager.cancelScanningNotification(this)
        updateUIState(mainViewModel.isRunning.value == true)
        updateSubscriptionStatusUI()
    }

    private fun setConnectingState(message: String? = null) {
        isTaskRunning = true
        binding.btnBigConnect.isEnabled = true
        binding.btnBigConnect.text = getString(R.string.btn_label_cancel)
        val orangeColor = ContextCompat.getColor(this, R.color.color_fab_active)
        binding.btnBigConnect.backgroundTintList = ColorStateList.valueOf(orangeColor)
        binding.progressBar.isVisible = true
        binding.progressBarCircular.isVisible = false
        binding.pulseConnectingView.setColor(orangeColor)
        binding.pulseConnectingView.startAnimation()
        binding.tvStatus.text = getString(R.string.connection_test_testing)
        binding.tvStatusDetail.text = message ?: getString(R.string.connection_test_testing)
        binding.tvServerName.isVisible = false
        binding.tvConnectedServerBottom.isVisible = false
        binding.ivStatusIcon.setColorFilter(orangeColor)

        if (isSubscriptionUpdating && message != null) {
            updateSubUpdatingHeader(message, orangeColor)
        }
    }

    private fun showCurrentServerQr() {
        val runningConfig = if (V2RayServiceManager.isRunning()) {
            MmkvManager.decodeRunningServerConfig()
        } else null

        val selectedGuid = MmkvManager.getSelectServer()
        val config = runningConfig
            ?: (!selectedGuid.isNullOrBlank()).let { MmkvManager.decodeServerConfig(selectedGuid.orEmpty()) }
            ?: run {
                toast(R.string.toast_none_data)
                return
            }

        val serverName = config.remarks.ifEmpty { V2RayServiceManager.getRunningServerName() }
        val subName = com.kiktor.v2whitelist.handler.SubscriptionHelper.getSubscriptionName(config)
        lifecycleScope.launch(Dispatchers.IO) {
            val bitmap: Bitmap? = AngConfigManager.share2QRCode(config)
            val configUrl: String = AngConfigManager.shareConfig(config)
            withContext(Dispatchers.Main) {
                if (bitmap == null) {
                    toast(R.string.toast_failure)
                    return@withContext
                }
                val dialogView = layoutInflater.inflate(R.layout.dialog_qr_code, null)
                val tvSubtitle = dialogView.findViewById<android.widget.TextView>(R.id.tv_qr_subtitle)
                val ivQrCode = dialogView.findViewById<ImageView>(R.id.iv_qr_code)
                val btnCopy = dialogView.findViewById<com.google.android.material.button.MaterialButton>(R.id.btn_copy_clipboard)
                val btnClose = dialogView.findViewById<com.google.android.material.button.MaterialButton>(R.id.btn_qr_close)

                if (!serverName.isNullOrEmpty()) {
                    val formattedSub = if (!subName.isNullOrBlank()) "\n${getString(R.string.subscription_label_prefix, subName)}" else ""
                    tvSubtitle.text = "$serverName$formattedSub"
                    tvSubtitle.visibility = View.VISIBLE
                } else {
                    tvSubtitle.visibility = View.GONE
                }

                ivQrCode.setImageBitmap(bitmap)
                if (!serverName.isNullOrEmpty()) {
                    ivQrCode.contentDescription = serverName
                }

                val dialog = com.google.android.material.dialog.MaterialAlertDialogBuilder(this@MainActivity)
                    .setView(dialogView)
                    .create()

                btnCopy.setOnClickListener {
                    if (configUrl.isNotEmpty()) {
                        Utils.setClipboard(this@MainActivity, configUrl)
                        toast(R.string.toast_link_copied)
                        dialog.dismiss()
                    }
                }

                btnClose.setOnClickListener {
                    dialog.dismiss()
                }

                dialog.show()
            }
        }
    }

    private fun applyFullScanUiState(scan: FullScanUiState) {
        val orangeColor = ContextCompat.getColor(this, R.color.color_fab_active)
        binding.btnBigConnect.isEnabled = true
        binding.btnBigConnect.text = getString(R.string.btn_label_cancel)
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
            FullScanMode.VIP_FIND -> getString(R.string.server_list_finding_vip)
            FullScanMode.VIP_PING -> getString(R.string.server_list_pinging_vip)
            FullScanMode.ALIVE_PING -> getString(R.string.server_list_pinging_alive)
            FullScanMode.FULL -> getString(R.string.status_full_scan_running)
        }
        binding.tvStatusDetail.text = if (scan.totalCount > 0) {
            getString(
                R.string.status_full_scan_progress,
                scan.completedCount,
                scan.totalCount,
                scan.aliveCount
            )
        } else {
            getString(R.string.connection_test_testing)
        }
    }

    private fun updateUIState(isRunning: Boolean) {
        if (SmartConnectManager.isScanning.get() || isSubscriptionUpdating) {
            setConnectingState(mainViewModel.uiStatus.value)
            return
        }
        if (FullScanManager.state.value.isScanning) {
            applyFullScanUiState(FullScanManager.state.value)
            return
        }
        PersonalServersManager.sanitizeExitNode()
        val isOffline = isRunning && SmartFailoverManager.isPhysicalNetworkOffline.value
        com.kiktor.v2whitelist.util.PremiumUiHelper.updateGradientState(this, binding.root, isRunning, isOffline)
        // Не трогаем activeJob здесь — это делает caller (finally-блок).
        // Иначе observer может обнулить activeJob пока корутина ещё работает.
        binding.btnBigConnect.isEnabled = true
        binding.progressBar.isVisible = false
        binding.progressBarCircular.isVisible = false
        binding.pulseConnectingView.stopAnimation()
        if (isRunning) {
            val greenColor = ContextCompat.getColor(this, R.color.colorPing)
            binding.tvStatus.text = getString(R.string.tv_status_protected)
            binding.tvStatus.setTextColor(greenColor)
            binding.btnBigConnect.text = getString(R.string.btn_label_stop)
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
            val isCustomEndpointEnabled = personalConfig.exitNodeEnabled && MmkvManager.decodeSettingsBool(AppConfig.PREF_CUSTOM_ENDPOINT_ENABLED, false)
            val endpointUrl = MmkvManager.decodeSettingsString(AppConfig.PREF_CUSTOM_ENDPOINT_URL)
            val endpointProfile = if (isCustomEndpointEnabled && !endpointUrl.isNullOrBlank()) {
                AngConfigManager.identifyConfigType(endpointUrl)
            } else null
            val endpointName = endpointProfile?.remarks?.takeIf { it.isNotBlank() } ?: "Конечный узел"

            val isPersonal = runningConfig?.let { com.kiktor.v2whitelist.core.model.PersonalServersConfig.isPersonalServer(it.subscriptionId) }
                ?: selectedGuid?.let { guid ->
                    val p = MmkvManager.decodeServerConfig(guid)
                    com.kiktor.v2whitelist.core.model.PersonalServersConfig.isPersonalServer(p?.subscriptionId)
                } ?: false
            val ignoreExitForCurrent = isPersonal && personalConfig.ignoreExitNodeForPersonal
            val isSelfLoop = endpointProfile != null && runningConfig != null &&
                endpointProfile.server == runningConfig.server && endpointProfile.serverPort == runningConfig.serverPort
            val effectiveEndpointEnabled = isCustomEndpointEnabled && !ignoreExitForCurrent && !isSelfLoop

            if (isOffline) {
                customEndpointCheckJob?.cancel()
                customEndpointCheckJob = null
                val warnColor = ContextCompat.getColor(this, R.color.color_fab_active)
                binding.tvStatus.text = getString(R.string.tv_status_no_internet)
                binding.tvStatus.setTextColor(warnColor)
                binding.ivStatusIcon.setColorFilter(warnColor)
                binding.btnBigConnect.backgroundTintList = ColorStateList.valueOf(warnColor)
                binding.tvStatusDetail.text = if (serverName.isNotEmpty()) {
                    getString(R.string.notification_no_internet_content_with_server, serverName)
                } else {
                    getString(R.string.tv_status_no_internet_detail)
                }
            } else if (effectiveEndpointEnabled && endpointUrl.isNullOrBlank()) {
                val warnColor = ContextCompat.getColor(this, R.color.color_fab_active)
                binding.tvStatus.text = "⚠️ Конечный узел не настроен"
                binding.tvStatus.setTextColor(warnColor)
                binding.ivStatusIcon.setColorFilter(warnColor)
                binding.tvStatusDetail.text = "Опция включена, но URL узла пуст"
            } else if (effectiveEndpointEnabled) {
                binding.tvStatusDetail.text = if (serverName.isNotEmpty()) "$serverName ➔ $endpointName" else endpointName
                customEndpointCheckJob?.cancel()
                customEndpointCheckJob = lifecycleScope.launch(Dispatchers.IO) {
                    delay(1000L)
                    if (!V2RayServiceManager.isRunning()) return@launch

                    val socksPort = SettingsManager.getSocksPort()
                    val hideTunnel = SettingsManager.isVpnMode() && !SettingsManager.isUsingHevTun() && SettingsManager.isHideTunnelEnabled()
                    var successfulDelay = -1L

                    // 1. Ретраи e2e проверки соединения через цепочку (до 3 попыток)
                    for (attempt in 1..3) {
                        if (!V2RayServiceManager.isRunning()) return@launch
                        val timeout = if (attempt == 1) 3500 else 4500
                        val delay = if (hideTunnel) {
                            V2RayServiceManager.measureDelayCrossProcess(this@MainActivity, timeout.toLong())
                        } else {
                            SpeedtestManager.testConnection(this@MainActivity, socksPort, timeout).first
                        }
                        if (delay > 0) {
                            successfulDelay = delay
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
                        if (mainViewModel.isRunning.value == true && !isTaskRunning) {
                            val warnColor = ContextCompat.getColor(this@MainActivity, R.color.color_fab_active)
                            val baseName = if (serverName.isNotEmpty()) "$serverName ➔ " else ""
                            if (successfulDelay > 0) {
                                binding.tvStatus.text = getString(R.string.tv_status_protected)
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
                val subName = com.kiktor.v2whitelist.handler.SubscriptionHelper.getSubscriptionName(activeProfile)

                if (serverName.isNotEmpty()) {
                    val baseText = getString(R.string.tv_server_name, serverName)
                    binding.tvStatusDetail.text = if (!subName.isNullOrBlank()) "$baseText • $subName" else baseText
                } else {
                    binding.tvStatusDetail.text = getString(R.string.tv_status_protected)
                }
            }
            binding.tvServerName.isVisible = false
            binding.tvConnectedServerBottom.isVisible = false

            // Подключён: показываем QR кнопку, скрываем кнопку сканирования
            binding.btnShowQr.isVisible = true
            binding.btnScanAdd.isVisible = false
        } else {
            customEndpointCheckJob?.cancel()
            customEndpointCheckJob = null
            val grayColor = ContextCompat.getColor(this, R.color.color_fab_inactive)
            binding.tvStatus.text = getString(R.string.connection_not_connected)
            binding.tvStatus.setTextColor(grayColor)
            binding.tvStatusDetail.text = getString(R.string.tv_status_disconnected_detail)
            binding.btnBigConnect.text = getString(R.string.btn_label_start)
            binding.btnBigConnect.backgroundTintList = ColorStateList.valueOf(grayColor)
            binding.btnSwitchServer.isVisible = false
            binding.tvServerName.isVisible = false
            binding.tvConnectedServerBottom.isVisible = false
            binding.ivStatusIcon.setColorFilter(grayColor)

            // Отключён: скрываем QR кнопку, показываем кнопку сканирования
            binding.btnShowQr.isVisible = false
            binding.btnScanAdd.isVisible = true
        }

        if (!isSubscriptionUpdating) {
            updateSubscriptionStatusUI()
        }
    }

    override fun onResume() {
        super.onResume()
        val currentNightMode = MmkvManager.decodeSettingsString(AppConfig.PREF_UI_MODE_NIGHT)
        val currentAmoled = SettingsManager.isAmoledBlackEnabled()
        val currentPalette = MmkvManager.decodeSettingsString(AppConfig.PREF_THEME_PALETTE)
        if (lastNightMode != null && (
            lastNightMode != currentNightMode ||
            lastAmoled != currentAmoled ||
            lastPalette != currentPalette
        )) {
            recreate()
            return
        }
        lastNightMode = currentNightMode
        lastAmoled = currentAmoled
        lastPalette = currentPalette

        PersonalServersManager.sanitizeExitNode()
        updateSubscriptionStatusUI()
        updateModeButtonUI()
        activeModeBottomSheet?.refreshServicesState()

        if (SmartConnectManager.isScanning.get()) {
            setConnectingState(mainViewModel.uiStatus.value)
            cancelWatchdog()
            watchdogJob = lifecycleScope.launch {
                while (SmartConnectManager.isScanning.get()) {
                    delay(200)
                }
                delay(300)
                isTaskRunning = false
                val running = V2RayServiceManager.isRunningAsync()
                updateUIState(running)
                updateSubscriptionStatusUI()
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
                    updateUIState(false)
                }
                val hasZombieTun = withContext(Dispatchers.IO) {
                    com.kiktor.v2whitelist.handler.NetworkManager.hasTunInterface()
                }
                if (hasZombieTun && !V2RayServiceManager.isKillswitchHoldActive()) {
                    Log.w(AppConfig.TAG, "onResume: Detected lingering zombie TUN interface! Cleaning up to restore internet...")
                    V2RayServiceManager.forceCleanupZombieVpn(this@MainActivity)
                }
            } else {
                if (mainViewModel.isRunning.value != true) {
                    mainViewModel.isRunning.value = true
                }
                if (!isTaskRunning && !SmartConnectManager.isScanning.get() && !isShowingError) {
                    updateUIState(true)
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

    private fun isSubTopStatusVisible(): Boolean =
        MmkvManager.decodeSettingsBool(AppConfig.PREF_SUB_SHOW_ELAPSED, true)

    private fun updateSubUpdatingHeader(statusText: String, statusColor: Int) {
        val layoutLastUpdate = findViewById<android.view.View>(R.id.layout_last_update)
        if (!isSubTopStatusVisible()) {
            layoutLastUpdate?.visibility = android.view.View.GONE
            return
        }
        layoutLastUpdate?.visibility = android.view.View.VISIBLE
        findViewById<android.widget.TextView>(R.id.tv_update_status)?.apply {
            text = "Обновление…"
            setTextColor(statusColor)
        }
        findViewById<android.widget.TextView>(R.id.tv_update_time)?.text = statusText
    }

    private fun updateSubscriptionStatusUI() {
        val layoutLastUpdate = findViewById<android.view.View>(R.id.layout_last_update)
        val showElapsed = isSubTopStatusVisible()
        if (!showElapsed) {
            layoutLastUpdate?.visibility = android.view.View.GONE
            return
        }
        if (isSubscriptionUpdating) return
        layoutLastUpdate?.visibility = android.view.View.VISIBLE

        val subs = MmkvManager.decodeSubscriptions()
        val validCustomGuids = SubscriptionHelper.loadCustomSubs().map { "custom_sub_${it.id}" }.toSet()
        // minOf только по актуальным подпискам, которые ВКЛЮЧЕНЫ и хоть раз обновлялись.
        // Отключенные, доверенные и осиротевшие кастомные подписки не должны влиять на статус и время на главном экране.
        val enabledSubs = subs.filter {
            it.subscription.enabled &&
                !com.kiktor.v2whitelist.core.model.PersonalServersConfig.isPersonalServer(it.guid) &&
                (!it.guid.startsWith("custom_sub_") || it.guid in validCustomGuids)
        }
        val lastUpdateTime = enabledSubs.filter { it.subscription.lastUpdated > 0 }
            .minOfOrNull { it.subscription.lastUpdated } ?: 0L

        val tvStatus = findViewById<android.widget.TextView>(R.id.tv_update_status) ?: return
        val tvTime = findViewById<android.widget.TextView>(R.id.tv_update_time) ?: return

        // Проверяем подписки, обновление которых завершилось ошибкой (только среди включенных)
        val failedCount = enabledSubs.count { it.subscription.lastUpdateFailed }
        val showStaleness = MmkvManager.decodeSettingsBool(AppConfig.PREF_SUB_SHOW_STALENESS, false)
        val staleMode = com.kiktor.v2whitelist.core.subscription.status.SubStaleMode.fromString(
            MmkvManager.decodeSettingsString(AppConfig.PREF_SUB_STALE_MODE, "CALENDAR_HOUR")
        )
        val staleTimeoutMin = (MmkvManager.decodeSettingsString(AppConfig.PREF_SUB_STALE_TIMEOUT_MIN, "60")?.toIntOrNull() ?: 60)
            .coerceIn(
                com.kiktor.v2whitelist.core.subscription.status.SubscriptionStatusEvaluator.MIN_TIMEOUT_MINUTES,
                com.kiktor.v2whitelist.core.subscription.status.SubscriptionStatusEvaluator.MAX_TIMEOUT_MINUTES
            )
        val showFailed = MmkvManager.decodeSettingsBool(AppConfig.PREF_SUB_SHOW_FAILED, true)

        val config = com.kiktor.v2whitelist.core.subscription.status.SubStatusDisplayConfig(
            showStalenessStatus = showStaleness,
            staleMode = staleMode,
            staleTimeoutMinutes = staleTimeoutMin,
            showFailedStatus = showFailed,
            showElapsedTime = showElapsed
        )

        val eval = com.kiktor.v2whitelist.core.subscription.status.SubscriptionStatusEvaluator.evaluate(
            lastUpdateMs = lastUpdateTime,
            failedCount = failedCount,
            isUpdating = false,
            nowMs = System.currentTimeMillis(),
            isSameCalendarHour = { t1, t2 ->
                val c1 = java.util.Calendar.getInstance().apply { timeInMillis = t1 }
                val c2 = java.util.Calendar.getInstance().apply { timeInMillis = t2 }
                c1.get(java.util.Calendar.YEAR) == c2.get(java.util.Calendar.YEAR) &&
                    c1.get(java.util.Calendar.DAY_OF_YEAR) == c2.get(java.util.Calendar.DAY_OF_YEAR) &&
                    c1.get(java.util.Calendar.HOUR_OF_DAY) == c2.get(java.util.Calendar.HOUR_OF_DAY)
            },
            config = config
        )

        val formattedTime = if (lastUpdateTime > 0) {
            val formatter = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault())
            val updateTimeStr = formatter.format(java.util.Date(lastUpdateTime))
            if (!showElapsed) {
                updateTimeStr
            } else {
                val elapsedMins = eval.elapsedMinutes
                val timeStr = if (elapsedMins < 60) {
                    getString(R.string.time_min, elapsedMins.toString())
                } else {
                    val h = elapsedMins / 60
                    val m = elapsedMins % 60
                    getString(R.string.time_h_m, h.toString(), m.toString())
                }
                getString(R.string.status_passed_time, updateTimeStr, timeStr)
            }
        } else {
            ""
        }

        when (eval.kind) {
            com.kiktor.v2whitelist.core.subscription.status.SubStatusKind.FAILED -> {
                tvStatus.text = getString(R.string.status_update_failed, eval.failedCount)
                tvStatus.setTextColor(ContextCompat.getColor(this, android.R.color.holo_red_light))
                tvTime.text = formattedTime
            }
            com.kiktor.v2whitelist.core.subscription.status.SubStatusKind.NO_SUBS -> {
                tvStatus.text = getString(R.string.status_no_subscription)
                tvStatus.setTextColor(ContextCompat.getColor(this, android.R.color.darker_gray))
                tvTime.text = ""
            }
            com.kiktor.v2whitelist.core.subscription.status.SubStatusKind.NEUTRAL_UPDATED -> {
                tvStatus.text = getString(R.string.status_updated_neutral)
                tvStatus.setTextColor(ContextCompat.getColor(this, android.R.color.holo_green_light))
                tvTime.text = formattedTime
            }
            com.kiktor.v2whitelist.core.subscription.status.SubStatusKind.ACTUAL -> {
                tvStatus.text = getString(R.string.status_actual)
                tvStatus.setTextColor(ContextCompat.getColor(this, android.R.color.holo_green_light))
                tvTime.text = formattedTime
            }
            com.kiktor.v2whitelist.core.subscription.status.SubStatusKind.OUTDATED -> {
                tvStatus.text = getString(R.string.status_stale)
                tvStatus.setTextColor(ContextCompat.getColor(this, android.R.color.holo_orange_light))
                tvTime.text = formattedTime
            }
            com.kiktor.v2whitelist.core.subscription.status.SubStatusKind.UPDATING -> Unit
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


    private fun handleShareApp() {
        val isFdroid = com.kiktor.v2whitelist.BuildConfig.APPLICATION_ID.endsWith(".fdroid")
        val version = com.kiktor.v2whitelist.BuildConfig.VERSION_NAME

        val apkName = if (isFdroid) {
            "v2whitelist_${version}-fdroid_universal.apk"
        } else {
            "v2whitelist_${version}_universal.apk"
        }
        val directUrl = "https://github.com/NullCoreDeveloper/v2whitelist/releases/download/v$version/$apkName"
        
        val shareIntent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
            type = "text/plain"
            val shareText = getString(com.kiktor.v2whitelist.R.string.share_app_text, directUrl)
            putExtra(android.content.Intent.EXTRA_SUBJECT, getString(com.kiktor.v2whitelist.R.string.app_name))
            putExtra(android.content.Intent.EXTRA_TEXT, shareText)
        }
        startActivity(android.content.Intent.createChooser(shareIntent, getString(com.kiktor.v2whitelist.R.string.btn_label_share)))
    }

    private fun importConfigViaClipboard() {
        try {
            val content = com.kiktor.v2whitelist.util.Utils.getClipboard(this)
            if (content.isNullOrEmpty()) {
                toast(R.string.toast_none_data_clipboard)
                return
            }
            if (com.kiktor.v2whitelist.core.model.diagnostics.AiSettingsPatchParser.containsPatch(content)) {
                com.kiktor.v2whitelist.helper.AiDiagnosticsHelper.showApplyPatchDialog(this, content)
                return
            }
            if (processDeepLinkString(content)) return

            val oldServers = MmkvManager.decodeServerList()
            val (count, _) = com.kiktor.v2whitelist.handler.AngConfigManager.importBatchConfig(content, "", true)
            if (count > 0) {
                toast(getString(R.string.title_import_config_count, count))
                mainViewModel.reloadServerList()
                
                // Авто-подключение
                val newServers = MmkvManager.decodeServerList()
                val addedGuid = newServers.firstOrNull { !oldServers.contains(it) }
                if (addedGuid != null) {
                    MmkvManager.setSelectServer(addedGuid)
                    MmkvManager.saveLastConnectedServer(addedGuid)
                    if (mainViewModel.isRunning.value == true) {
                        com.kiktor.v2whitelist.util.MessageUtil.sendMsg2Service(this, AppConfig.MSG_STATE_SWITCH_SERVER, "")
                    } else {
                        startV2Ray()
                    }
                } else {
                    handleConnectAction()
                }
            } else {
                toast(R.string.toast_incorrect_protocol)
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        processDeepLink(intent)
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

    private fun processDeepLink(intent: Intent?) {
        val dataString = intent?.dataString ?: return
        processDeepLinkString(dataString)
    }

    private fun processDeepLinkString(dataString: String): Boolean {
        if (!dataString.startsWith(com.kiktor.v2whitelist.handler.DeepLinkManager.SCHEME) &&
            !dataString.startsWith(com.kiktor.v2whitelist.handler.DeepLinkManager.SCHEME_SUB) &&
            !dataString.startsWith(com.kiktor.v2whitelist.handler.DeepLinkManager.SCHEME_SPLIT)
        ) {
            return false
        }

        try {
            val uri = android.net.Uri.parse(dataString)
            val data = uri.getQueryParameter("data") ?: return false
            val host = uri.host

            if (dataString.startsWith(com.kiktor.v2whitelist.handler.DeepLinkManager.SCHEME_SUB) || host == com.kiktor.v2whitelist.handler.DeepLinkManager.HOST_SUB) {
                val sub = com.kiktor.v2whitelist.handler.DeepLinkManager.decodeFromDeepLinkData(data, com.kiktor.v2whitelist.handler.DeepLinkManager.SharedSubscription::class.java)
                if (sub != null && com.kiktor.v2whitelist.handler.DeepLinkManager.validateSharedSubscription(sub)) {
                    androidx.appcompat.app.AlertDialog.Builder(this)
                        .setTitle(R.string.dialog_add_custom_sub_title)
                        .setMessage(getString(R.string.dialog_add_custom_sub_msg, sub.name, sub.url))
                        .setPositiveButton(android.R.string.ok) { _, _ ->
                            val newItem = com.kiktor.v2whitelist.ui.CustomSubscriptionsActivity.CustomSubItem(
                                id = System.currentTimeMillis().toString(),
                                name = sub.name,
                                url = sub.url,
                                filter = sub.filter,
                                groupRegex = sub.groupRegex,
                                enabled = true,
                                targetScenarios = sub.targetScenarios
                            )
                            // Читаем текущие подписки
                            val json = MmkvManager.decodeSettingsString(AppConfig.PREF_CUSTOM_SUB_URLS)
                            val customSubs = if (!json.isNullOrEmpty()) {
                                com.kiktor.v2whitelist.util.JsonUtil.fromJson(json, Array<com.kiktor.v2whitelist.ui.CustomSubscriptionsActivity.CustomSubItem>::class.java)?.toMutableList() ?: mutableListOf()
                            } else {
                                mutableListOf()
                            }
                            customSubs.add(newItem)
                            MmkvManager.encodeSettings(AppConfig.PREF_CUSTOM_SUB_URLS, com.kiktor.v2whitelist.util.JsonUtil.toJson(customSubs))
                            toast(R.string.dialog_add_custom_sub_success)
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                    return true
                }
            } else if (dataString.startsWith(com.kiktor.v2whitelist.handler.DeepLinkManager.SCHEME_SPLIT) || host == com.kiktor.v2whitelist.handler.DeepLinkManager.HOST_SPLIT) {
                val split = com.kiktor.v2whitelist.handler.DeepLinkManager.decodeFromDeepLinkData(data, com.kiktor.v2whitelist.handler.DeepLinkManager.SharedSplitTunneling::class.java)
                if (split != null && com.kiktor.v2whitelist.handler.DeepLinkManager.validateSharedSplitTunneling(split)) {
                    androidx.appcompat.app.AlertDialog.Builder(this)
                        .setTitle(R.string.dialog_apply_routing_preset_title)
                        .setMessage(getString(R.string.dialog_apply_routing_preset_msg, split.name, split.packages.size))
                        .setPositiveButton(android.R.string.ok) { _, _ ->
                            MmkvManager.encodeSettings(AppConfig.PREF_PER_APP_PROXY, true)
                            MmkvManager.encodeSettings(AppConfig.PREF_BYPASS_APPS, split.bypassMode)
                            MmkvManager.encodeSettings(AppConfig.PREF_PER_APP_PROXY_SET, split.packages.toMutableSet())
                            toast(R.string.dialog_apply_routing_preset_success)
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                    return true
                }
            }
        } catch(e: Exception) {
            e.printStackTrace()
        }
        return false
    }

    override fun onDestroy() {
        customEndpointCheckJob?.cancel()
        super.onDestroy()
    }
}
