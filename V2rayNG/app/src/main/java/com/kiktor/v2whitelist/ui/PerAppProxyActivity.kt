package com.kiktor.v2whitelist.ui

import android.annotation.SuppressLint
import android.os.Bundle
import android.text.TextUtils
import android.util.Log
import android.view.Menu
import android.view.MenuItem
import android.widget.Toast
import androidx.activity.viewModels
import androidx.appcompat.widget.SearchView
import androidx.lifecycle.lifecycleScope
import com.kiktor.v2whitelist.AppConfig
import com.kiktor.v2whitelist.AppConfig.ANG_PACKAGE
import com.kiktor.v2whitelist.R
import com.kiktor.v2whitelist.databinding.ActivityBypassListBinding
import com.kiktor.v2whitelist.dto.AppInfo
import com.kiktor.v2whitelist.extension.toast
import com.kiktor.v2whitelist.extension.toastSuccess
import com.kiktor.v2whitelist.extension.v2RayApplication
import com.kiktor.v2whitelist.handler.MmkvManager
import com.kiktor.v2whitelist.handler.SettingsChangeManager
import com.kiktor.v2whitelist.handler.SettingsManager
import com.kiktor.v2whitelist.util.AppManagerUtil
import com.kiktor.v2whitelist.util.HttpUtil
import com.kiktor.v2whitelist.util.Utils
import com.kiktor.v2whitelist.viewmodel.PerAppProxyViewModel
import es.dmoral.toasty.Toasty
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.Collator

class PerAppProxyActivity : BaseActivity() {
    enum class AppFilterMode { ALL, USER, SYSTEM }

    private val binding by lazy { ActivityBypassListBinding.inflate(layoutInflater) }

    private var adapter: PerAppProxyAdapter? = null
    private var appsAll: List<AppInfo>? = null
    private var currentFilterMode: AppFilterMode = AppFilterMode.ALL
    private var currentSearchQuery: String = ""
    private val viewModel: PerAppProxyViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        //setContentView(binding.root)
        setContentViewWithToolbar(binding.root, showHomeAsUp = true, title = getString(R.string.per_app_proxy_settings))

        addCustomDividerToRecyclerView(binding.recyclerView, this, R.drawable.custom_divider)

        currentFilterMode = runCatching {
            AppFilterMode.valueOf(
                MmkvManager.decodeSettingsString(AppConfig.PREF_PER_APP_FILTER_MODE, AppFilterMode.ALL.name)
                    ?: AppFilterMode.ALL.name
            )
        }.getOrDefault(AppFilterMode.ALL)

        when (currentFilterMode) {
            AppFilterMode.ALL -> binding.chipFilterAll.isChecked = true
            AppFilterMode.USER -> binding.chipFilterUser.isChecked = true
            AppFilterMode.SYSTEM -> binding.chipFilterSystem.isChecked = true
        }

        binding.chipGroupAppFilter.setOnCheckedStateChangeListener { _, checkedIds ->
            val newMode = when (checkedIds.firstOrNull()) {
                R.id.chip_filter_user -> AppFilterMode.USER
                R.id.chip_filter_system -> AppFilterMode.SYSTEM
                else -> AppFilterMode.ALL
            }
            if (currentFilterMode != newMode) {
                currentFilterMode = newMode
                MmkvManager.encodeSettings(AppConfig.PREF_PER_APP_FILTER_MODE, newMode.name)
                applyFilters()
            }
        }

        initList()

        binding.switchPerAppProxy.setOnCheckedChangeListener { _, isChecked ->
            MmkvManager.encodeSettings(AppConfig.PREF_PER_APP_PROXY, isChecked)
        }
        binding.switchPerAppProxy.isChecked = MmkvManager.decodeSettingsBool(AppConfig.PREF_PER_APP_PROXY, false)

        binding.switchBypassApps.setOnCheckedChangeListener { _, isChecked ->
            MmkvManager.encodeSettings(AppConfig.PREF_BYPASS_APPS, isChecked)
        }
        binding.switchBypassApps.isChecked = MmkvManager.decodeSettingsBool(AppConfig.PREF_BYPASS_APPS, false)

        binding.layoutSwitchBypassAppsTips.setOnClickListener {
            Toasty.info(this, R.string.summary_pref_per_app_proxy, Toast.LENGTH_LONG, true).show()
        }
    }

    private fun initList() {
        showLoading()

        lifecycleScope.launch {
            try {
                val apps = withContext(Dispatchers.IO) {
                    val appsList = AppManagerUtil.loadNetworkAppList(this@PerAppProxyActivity)

                    val blacklistSet = viewModel.getAll()
                    if (blacklistSet.isNotEmpty()) {
                        appsList.forEach { app ->
                            app.isSelected = if (blacklistSet.contains(app.packageName)) 1 else 0
                        }
                        appsList.sortedWith { p1, p2 ->
                            when {
                                p1.isSelected > p2.isSelected -> -1
                                p1.isSelected < p2.isSelected -> 1
                                p1.isSystemApp > p2.isSystemApp -> 1
                                p1.isSystemApp < p2.isSystemApp -> -1
                                p1.appName.lowercase() > p2.appName.lowercase() -> 1
                                p1.appName.lowercase() < p2.appName.lowercase() -> -1
                                p1.packageName > p2.packageName -> 1
                                p1.packageName < p2.packageName -> -1
                                else -> 0
                            }
                        }
                    } else {
                        val collator = Collator.getInstance()
                        appsList.sortedWith(compareBy<AppInfo> { it.isSystemApp }.thenBy(collator) { it.appName })
                    }
                }

                appsAll = apps
                applyFilters()

            } catch (e: Exception) {
                Log.e(ANG_PACKAGE, "Error loading apps", e)
            } finally {
                hideLoading()
            }
        }
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.menu_bypass_list, menu)

        val searchItem = menu.findItem(R.id.search_view)
        if (searchItem != null) {
            val searchView = searchItem.actionView as SearchView
            searchView.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
                override fun onQueryTextSubmit(query: String?): Boolean = false

                override fun onQueryTextChange(newText: String?): Boolean {
                    filterProxyApp(newText.orEmpty())
                    return false
                }
            })
        }

        return super.onCreateOptionsMenu(menu)
    }


    @SuppressLint("NotifyDataSetChanged")
    override fun onOptionsItemSelected(item: MenuItem) = when (item.itemId) {
        R.id.select_all -> {
            selectAllApp()
            allowPerAppProxy()
            true
        }
        R.id.invert_selection -> {
            invertSelection()
            allowPerAppProxy()
            true
        }

        R.id.select_proxy_app -> {
            selectProxyAppAuto()
            allowPerAppProxy()
            true
        }

        R.id.import_proxy_app -> {
            importProxyApp()
            allowPerAppProxy()
            true
        }

        R.id.export_proxy_app -> {
            exportProxyApp()
            true
        }

        else -> super.onOptionsItemSelected(item)
    }

    private fun selectAllApp() {
        adapter?.let { adapter ->
            val pkgNames = adapter.apps.map { it.packageName }
            val allSelected = pkgNames.all { viewModel.contains(it) }

            if (allSelected) {
                viewModel.removeAll(pkgNames)
            } else {
                viewModel.addAll(pkgNames)
            }
            refreshData()
        }
    }

    private fun invertSelection() {
        adapter?.let { adapter ->
            adapter.apps.forEach { app ->
                viewModel.toggle(app.packageName)
            }
            refreshData()
        }
    }

    private fun selectProxyAppAuto() {
        toast(R.string.msg_downloading_content)
        showLoading()

        val url = AppConfig.ANDROID_PACKAGE_NAME_LIST_URL
        lifecycleScope.launch(Dispatchers.IO) {
            val policy = com.kiktor.v2whitelist.handler.NetworkControlManager.getPolicy()
            val isRunning = com.kiktor.v2whitelist.handler.V2RayServiceManager.isRunning()
            val httpPort = if (isRunning) SettingsManager.getHttpPort() else 0
            val (ports, usingExternalVpn) = com.kiktor.v2whitelist.handler.NetworkControlManager.resolvePortsWithExternalVpn(
                context = this@PerAppProxyActivity,
                routePolicy = policy.otherServiceRoutePolicy,
                proxyPort = httpPort,
                isVpnRunning = isRunning,
                preferDirectInAuto = true
            )
            if (ports.isEmpty()) {
                com.kiktor.v2whitelist.handler.NetworkControlManager.recordBlocked(
                    com.kiktor.v2whitelist.core.model.logger.ServiceNetworkModule.OTHER,
                    url,
                    "Blocked by otherServiceRoutePolicy=${policy.otherServiceRoutePolicy}"
                )
                launch(Dispatchers.Main) {
                    hideLoading()
                    toast(R.string.msg_network_control_blocked_vpn_only)
                }
                return@launch
            }
            var content = ""
            for (port in ports) {
                if (usingExternalVpn && !com.kiktor.v2whitelist.handler.ExternalVpnGuard.isExternalVpnStillAlive(this@PerAppProxyActivity)) {
                    com.kiktor.v2whitelist.handler.ExternalVpnGuard.invalidateCache()
                    com.kiktor.v2whitelist.handler.NetworkControlManager.recordBlocked(
                        com.kiktor.v2whitelist.core.model.logger.ServiceNetworkModule.OTHER,
                        url,
                        "Aborted: external VPN TUN dropped"
                    )
                    break
                }
                val res = HttpUtil.getUrlContent(url, 5000, port).orEmpty()
                com.kiktor.v2whitelist.handler.NetworkControlManager.recordAttempt(
                    com.kiktor.v2whitelist.core.model.logger.ServiceNetworkModule.OTHER,
                    url,
                    port,
                    res.isNotEmpty(),
                    "PerAppProxy list"
                )
                if (res.isNotEmpty()) {
                    content = res
                    break
                }
            }
            launch(Dispatchers.Main) {
                //Log.i(AppConfig.TAG, content)
                selectProxyApp(content, true)
                toastSuccess(R.string.toast_success)
                hideLoading()
            }
        }
    }

    private fun importProxyApp() {
        val content = Utils.getClipboard(applicationContext) ?: return
        if (content.isEmpty()) return
        
        if (content.startsWith(com.kiktor.v2whitelist.handler.DeepLinkManager.SCHEME_SPLIT) || content.startsWith(com.kiktor.v2whitelist.handler.DeepLinkManager.SCHEME)) {
            try {
                val uri = android.net.Uri.parse(content)
                val data = uri.getQueryParameter("data")
                if (data != null) {
                    val split = com.kiktor.v2whitelist.handler.DeepLinkManager.decodeFromDeepLinkData(data, com.kiktor.v2whitelist.handler.DeepLinkManager.SharedSplitTunneling::class.java)
                    if (split != null) {
                        viewModel.clear()
                        viewModel.addAll(split.packages)
                        binding.switchBypassApps.isChecked = split.bypassMode
                        refreshData()
                        toastSuccess(R.string.toast_success)
                        return
                    }
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
        
        selectProxyApp(content, false)
        toastSuccess(R.string.toast_success)
    }

    private fun exportProxyApp() {
        val sharedSplit = com.kiktor.v2whitelist.handler.DeepLinkManager.SharedSplitTunneling(
            name = getString(R.string.per_app_proxy_custom_preset),
            bypassMode = binding.switchBypassApps.isChecked,
            packages = viewModel.getAll().toList()
        )
        val base64 = com.kiktor.v2whitelist.handler.DeepLinkManager.encodeToDeepLinkData(sharedSplit)
        val link = "${com.kiktor.v2whitelist.handler.DeepLinkManager.SCHEME_SPLIT}://?data=$base64"
        
        Utils.setClipboard(applicationContext, link)
        
        val qrBitmap = com.kiktor.v2whitelist.util.QRCodeDecoder.createQRCode(link)
        if (qrBitmap != null) {
            val iv = android.widget.ImageView(this).apply {
                setImageBitmap(qrBitmap)
                setPadding(32, 32, 32, 32)
            }
            androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle(R.string.title_preset_qr_code)
                .setView(iv)
                .setPositiveButton(android.R.string.ok, null)
                .show()
        }
        toastSuccess(R.string.toast_success)
    }

    private fun allowPerAppProxy() {
        binding.switchPerAppProxy.isChecked = true
        SettingsChangeManager.makeRestartService()
    }

    @SuppressLint("NotifyDataSetChanged")
    private fun selectProxyApp(content: String, force: Boolean): Boolean {
        try {
            val proxyApps = if (TextUtils.isEmpty(content)) {
                Utils.readTextFromAssets(v2RayApplication, "proxy_package_name")
            } else {
                content
            }
            if (TextUtils.isEmpty(proxyApps)) return false

            viewModel.clear()

            if (binding.switchBypassApps.isChecked) {
                adapter?.let { adapter ->
                    adapter.apps.forEach { app ->
                        val packageName = app.packageName
                        if (!inProxyApps(proxyApps, packageName, force)) {
                            viewModel.add(packageName)
                        }
                    }
                    refreshData()
                }
            } else {
                adapter?.let { adapter ->
                    adapter.apps.forEach { app ->
                        val packageName = app.packageName
                        if (inProxyApps(proxyApps, packageName, force)) {
                            viewModel.add(packageName)
                        }
                    }
                    refreshData()
                }
            }
        } catch (e: Exception) {
            Log.e(AppConfig.TAG, "Error selecting proxy app", e)
            return false
        }
        return true
    }

    private fun inProxyApps(proxyApps: String, packageName: String, force: Boolean): Boolean {
        println(packageName)
        if (force) {
            if (packageName == "com.google.android.webview") return false
            if (packageName.startsWith("com.google")) return true
        }

        return proxyApps.indexOf(packageName) >= 0
    }

    private fun filterProxyApp(content: String): Boolean {
        currentSearchQuery = content
        applyFilters()
        return true
    }

    private fun applyFilters() {
        val all = appsAll ?: return
        val key = currentSearchQuery.trim().uppercase()
        val filtered = all.filter { app ->
            val matchesMode = when (currentFilterMode) {
                AppFilterMode.ALL -> true
                AppFilterMode.USER -> !app.isSystemApp
                AppFilterMode.SYSTEM -> app.isSystemApp
            }
            val matchesSearch = key.isEmpty() ||
                app.appName.uppercase().contains(key) ||
                app.packageName.uppercase().contains(key)
            matchesMode && matchesSearch
        }

        adapter = PerAppProxyAdapter(filtered, adapter?.viewModel ?: viewModel)
        binding.recyclerView.adapter = adapter
        refreshData()
    }

    @SuppressLint("NotifyDataSetChanged")
    fun refreshData() {
        adapter?.notifyDataSetChanged()
    }
}
