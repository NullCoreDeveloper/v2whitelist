package com.kiktor.v2whitelist.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.tabs.TabLayout
import com.kiktor.v2whitelist.AppConfig
import com.kiktor.v2whitelist.R
import com.kiktor.v2whitelist.core.model.logger.NetworkAuditEntry
import com.kiktor.v2whitelist.core.model.logger.NetworkAuditRoute
import com.kiktor.v2whitelist.core.model.logger.NetworkAuditStatus
import com.kiktor.v2whitelist.core.model.logger.ServiceNetworkAuditLog
import com.kiktor.v2whitelist.core.model.network.ExitIpPolicy
import com.kiktor.v2whitelist.core.model.network.NetworkActivityPolicy
import com.kiktor.v2whitelist.core.model.network.NetworkActivityPreset
import com.kiktor.v2whitelist.core.model.network.ServiceRoutePolicy
import com.kiktor.v2whitelist.databinding.ActivityNetworkControlBinding
import com.kiktor.v2whitelist.databinding.ItemNetworkAuditEntryBinding
import com.kiktor.v2whitelist.extension.toast
import com.kiktor.v2whitelist.handler.MmkvManager
import com.kiktor.v2whitelist.handler.NetworkControlManager
import kotlinx.coroutines.launch

class NetworkControlActivity : BaseActivity() {

    private lateinit var binding: ActivityNetworkControlBinding
    private var suppressPresetSync = false
    private var currentLogFilter = LogFilter.ALL
    private val logAdapter = AuditLogAdapter()
    private val expandedSections = mutableSetOf("routing", "updates", "failover", "network", "endpoints")

    private enum class LogFilter { ALL, DIRECT, VPN, BLOCKED, ERRORS }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityNetworkControlBinding.inflate(layoutInflater)
        setContentViewWithToolbar(
            binding.root,
            showHomeAsUp = true,
            title = getString(R.string.title_network_control_screen)
        )

        setupTabs()
        setupPresets()
        setupLogTab()
        renderPolicy()
        maybeShowDisclaimer()
    }

    private fun maybeShowDisclaimer() {
        if (NetworkControlManager.isDisclaimerAccepted()) return
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.network_control_disclaimer_title)
            .setMessage(R.string.network_control_disclaimer_msg)
            .setCancelable(false)
            .setPositiveButton(R.string.network_control_disclaimer_accept) { _, _ ->
                NetworkControlManager.setDisclaimerAccepted()
            }
            .setNegativeButton(R.string.network_control_disclaimer_cancel) { _, _ ->
                finish()
            }
            .show()
    }

    private fun setupTabs() {
        binding.tabLayoutNetworkControl.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab?) {
                val isLog = tab?.position == 1
                binding.scrollNetworkSettings.visibility = if (isLog) View.GONE else View.VISIBLE
                binding.layoutNetworkLog.visibility = if (isLog) View.VISIBLE else View.GONE
            }

            override fun onTabUnselected(tab: TabLayout.Tab?) = Unit
            override fun onTabReselected(tab: TabLayout.Tab?) = Unit
        })
    }

    private fun setupPresets() {
        binding.chipGroupPresets.setOnCheckedStateChangeListener { _, checkedIds ->
            if (suppressPresetSync) return@setOnCheckedStateChangeListener
            val checkedId = checkedIds.firstOrNull() ?: return@setOnCheckedStateChangeListener
            val selectedPreset = when (checkedId) {
                R.id.chip_preset_standard -> NetworkActivityPreset.STANDARD
                R.id.chip_preset_restrained -> NetworkActivityPreset.RESTRAINED
                R.id.chip_preset_minimum -> NetworkActivityPreset.MINIMUM
                else -> return@setOnCheckedStateChangeListener
            }
            NetworkControlManager.applyPreset(this, selectedPreset)
            renderPolicy()
        }

        binding.btnResetPreset.setOnClickListener {
            NetworkControlManager.applyPreset(this, NetworkActivityPreset.STANDARD)
            renderPolicy()
            toast(getString(R.string.network_preset_standard))
        }
    }

    private fun setupLogTab() {
        binding.rvNetworkLog.layoutManager = LinearLayoutManager(this)
        binding.rvNetworkLog.adapter = logAdapter

        binding.chipGroupLogFilter.setOnCheckedStateChangeListener { _, checkedIds ->
            currentLogFilter = when (checkedIds.firstOrNull()) {
                R.id.chip_log_direct -> LogFilter.DIRECT
                R.id.chip_log_vpn -> LogFilter.VPN
                R.id.chip_log_blocked -> LogFilter.BLOCKED
                R.id.chip_log_errors -> LogFilter.ERRORS
                else -> LogFilter.ALL
            }
            refreshLogList(ServiceNetworkAuditLog.snapshot())
        }

        binding.btnLogClear.setOnClickListener {
            ServiceNetworkAuditLog.clear()
        }

        binding.btnLogCopy.setOnClickListener {
            val text = ServiceNetworkAuditLog.exportText()
            if (text.isBlank()) {
                toast(getString(R.string.network_log_empty))
                return@setOnClickListener
            }
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.setPrimaryClip(ClipData.newPlainText("probel_network_audit", text))
            toast(getString(R.string.network_log_copied))
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                ServiceNetworkAuditLog.entries.collect { entries ->
                    refreshLogList(entries)
                }
            }
        }
    }

    private fun refreshLogList(allEntries: List<NetworkAuditEntry>) {
        val filtered = when (currentLogFilter) {
            LogFilter.ALL -> allEntries
            LogFilter.DIRECT -> allEntries.filter { it.route == NetworkAuditRoute.DIRECT }
            LogFilter.VPN -> allEntries.filter { it.route == NetworkAuditRoute.VPN }
            LogFilter.BLOCKED -> allEntries.filter {
                it.route == NetworkAuditRoute.BLOCKED || it.status == NetworkAuditStatus.BLOCKED_BY_POLICY
            }
            LogFilter.ERRORS -> allEntries.filter { it.status == NetworkAuditStatus.ERROR }
        }
        binding.tvLogCount.text = getString(R.string.network_log_count_format, filtered.size)
        binding.tvLogEmpty.visibility = if (filtered.isEmpty()) View.VISIBLE else View.GONE
        binding.rvNetworkLog.visibility = if (filtered.isEmpty()) View.GONE else View.VISIBLE
        logAdapter.submit(filtered)
    }

    private fun renderPolicy() {
        val policy = NetworkControlManager.getPolicy()
        suppressPresetSync = true
        val chipId = when (policy.preset) {
            NetworkActivityPreset.STANDARD -> R.id.chip_preset_standard
            NetworkActivityPreset.RESTRAINED -> R.id.chip_preset_restrained
            NetworkActivityPreset.MINIMUM -> R.id.chip_preset_minimum
            NetworkActivityPreset.CUSTOM -> R.id.chip_preset_custom
        }
        binding.chipGroupPresets.check(chipId)
        binding.chipPresetCustom.isEnabled = policy.preset == NetworkActivityPreset.CUSTOM
        suppressPresetSync = false

        binding.tvPresetDescription.text = when (policy.preset) {
            NetworkActivityPreset.STANDARD -> getString(R.string.network_preset_desc_standard)
            NetworkActivityPreset.RESTRAINED -> getString(R.string.network_preset_desc_restrained)
            NetworkActivityPreset.MINIMUM -> getString(R.string.network_preset_desc_minimum)
            NetworkActivityPreset.CUSTOM -> getString(R.string.network_preset_desc_custom)
        }

        buildSections(policy)
    }

    private fun updatePolicy(transform: (NetworkActivityPolicy) -> NetworkActivityPolicy) {
        NetworkControlManager.updatePolicy(this, transform)
        renderPolicy()
    }

    private fun buildSections(policy: NetworkActivityPolicy) {
        val root = binding.containerNetworkSections
        root.removeAllViews()

        // 1. Маршрутизация служебных запросов
        addSectionCard(
            id = "routing",
            title = getString(R.string.nc_sec1_title),
            subtitle = getString(R.string.nc_sec1_sub),
            builder = { content ->
                addRouteRow(content, getString(R.string.nc_route_subs), policy.subRoutePolicy) { r ->
                    updatePolicy { it.copy(subRoutePolicy = r) }
                }
                addRouteRow(content, getString(R.string.nc_route_app_update), policy.appUpdateRoutePolicy) { r ->
                    updatePolicy { it.copy(appUpdateRoutePolicy = r) }
                }
                addRouteRow(content, getString(R.string.nc_route_geo), policy.geoRoutePolicy) { r ->
                    updatePolicy { it.copy(geoRoutePolicy = r) }
                }
                addRouteRow(content, getString(R.string.nc_route_exit_ip), policy.exitIpRoutePolicy) { r ->
                    updatePolicy { it.copy(exitIpRoutePolicy = r) }
                }
                addRouteRow(content, getString(R.string.nc_route_other), policy.otherServiceRoutePolicy) { r ->
                    updatePolicy { it.copy(otherServiceRoutePolicy = r) }
                }
                addSwitchRow(
                    content,
                    getString(R.string.nc_allow_external_vpn_title),
                    getString(R.string.nc_allow_external_vpn_sub),
                    policy.allowExternalVpnForVpnOnly
                ) { checked ->
                    com.kiktor.v2whitelist.handler.ExternalVpnGuard.invalidateCache()
                    updatePolicy { it.copy(allowExternalVpnForVpnOnly = checked) }
                }
                addSwitchRow(
                    content,
                    getString(R.string.nc_dns_fallback_title),
                    getString(R.string.nc_dns_fallback_sub),
                    policy.whitelistDnsFallbackEnabled
                ) { checked ->
                    updatePolicy { it.copy(whitelistDnsFallbackEnabled = checked) }
                }
                addSwitchRow(
                    content,
                    getString(R.string.nc_net_cb_failover_title),
                    getString(R.string.nc_net_cb_failover_sub),
                    policy.networkCallbackOnlyWhenFailoverEnabled
                ) { checked ->
                    updatePolicy { it.copy(networkCallbackOnlyWhenFailoverEnabled = checked) }
                }
            }
        )

        // 2. Фоновые обновления и синхронизация
        addSectionCard(
            id = "updates",
            title = getString(R.string.nc_sec2_title),
            subtitle = getString(R.string.nc_sec2_sub),
            builder = { content ->
                addSwitchRow(
                    content,
                    getString(R.string.nc_sub_auto_title),
                    getString(R.string.nc_sub_auto_sub),
                    policy.subAutoUpdateEnabled
                ) { checked ->
                    updatePolicy { it.copy(subAutoUpdateEnabled = checked) }
                }
                val subIntDisplay = if (policy.subUpdateIntervalMinutes >= 60 && policy.subUpdateIntervalMinutes % 60 == 0) {
                    getString(R.string.nc_unit_hour, policy.subUpdateIntervalMinutes / 60)
                } else {
                    getString(R.string.nc_unit_min, policy.subUpdateIntervalMinutes)
                }
                addChoiceRow(
                    content,
                    getString(R.string.nc_sub_interval_title),
                    subIntDisplay,
                    listOf(
                        getString(R.string.nc_unit_min, 15) to 15,
                        getString(R.string.nc_unit_min, 30) to 30,
                        getString(R.string.nc_unit_hour, 1) to 60,
                        getString(R.string.nc_unit_hour, 3) to 180,
                        getString(R.string.nc_unit_hour, 6) to 360,
                        getString(R.string.nc_unit_hour, 12) to 720,
                        getString(R.string.nc_unit_hour, 24) to 1440
                    )
                ) { v ->
                    updatePolicy { it.copy(subUpdateIntervalMinutes = v) }
                }
                addSwitchRow(
                    content,
                    getString(R.string.nc_sub_bg_closed_title),
                    getString(R.string.nc_sub_bg_closed_sub),
                    policy.subBackgroundWhenAppClosed
                ) { checked ->
                    updatePolicy { it.copy(subBackgroundWhenAppClosed = checked) }
                }
                addSwitchRow(
                    content,
                    getString(R.string.nc_sub_startup_title),
                    getString(R.string.nc_sub_startup_sub),
                    policy.subUpdateOnStartup
                ) { checked ->
                    updatePolicy { it.copy(subUpdateOnStartup = checked) }
                }
                addSwitchRow(
                    content,
                    getString(R.string.nc_remote_defaults_title),
                    getString(R.string.nc_remote_defaults_sub),
                    policy.remoteDefaultsSyncEnabled
                ) { checked ->
                    updatePolicy { it.copy(remoteDefaultsSyncEnabled = checked) }
                }
                addChoiceRow(
                    content,
                    getString(R.string.nc_remote_defaults_interval_title),
                    getString(R.string.nc_unit_day, policy.remoteDefaultsSyncIntervalDays),
                    listOf(
                        getString(R.string.nc_unit_day, 1) to 1,
                        getString(R.string.nc_unit_day, 7) to 7,
                        getString(R.string.nc_unit_day, 30) to 30
                    )
                ) { v ->
                    updatePolicy { it.copy(remoteDefaultsSyncIntervalDays = v) }
                }
                addSwitchRow(
                    content,
                    getString(R.string.nc_app_update_title),
                    getString(R.string.nc_app_update_sub),
                    policy.appUpdateCheckEnabled
                ) { checked ->
                    updatePolicy { it.copy(appUpdateCheckEnabled = checked) }
                }
                addSwitchRow(
                    content,
                    getString(R.string.nc_app_update_startup_title),
                    getString(R.string.nc_app_update_startup_sub),
                    policy.appUpdateCheckOnStartup
                ) { checked ->
                    updatePolicy { it.copy(appUpdateCheckOnStartup = checked) }
                }
                addChoiceRow(
                    content,
                    getString(R.string.nc_geo_auto_title),
                    if (policy.geoAutoUpdateDays == 0) getString(R.string.nc_off) else getString(R.string.nc_geo_every_days, policy.geoAutoUpdateDays),
                    listOf(
                        getString(R.string.nc_off) to 0,
                        getString(R.string.nc_unit_day, 1) to 1,
                        getString(R.string.nc_unit_day, 7) to 7,
                        getString(R.string.nc_unit_day, 14) to 14,
                        getString(R.string.nc_unit_day, 30) to 30
                    )
                ) { v ->
                    updatePolicy { it.copy(geoAutoUpdateDays = v) }
                }
            }
        )

        // 3. Живучесть туннеля
        addSectionCard(
            id = "failover",
            title = getString(R.string.nc_sec3_title),
            subtitle = getString(R.string.nc_sec3_sub),
            builder = { content ->
                addSwitchRow(
                    content,
                    getString(R.string.nc_heartbeat_title),
                    getString(R.string.nc_heartbeat_sub),
                    policy.heartbeatEnabled
                ) { checked ->
                    updatePolicy { it.copy(heartbeatEnabled = checked) }
                }
                addChoiceRow(
                    content,
                    getString(R.string.nc_heartbeat_interval_title),
                    getString(R.string.nc_unit_sec, policy.heartbeatIntervalSec),
                    listOf(10, 30, 60, 120, 300).map { getString(R.string.nc_unit_sec, it) to it }
                ) { v ->
                    updatePolicy { it.copy(heartbeatIntervalSec = v) }
                }
                addSwitchRow(
                    content,
                    getString(R.string.nc_warm_probe_title),
                    getString(R.string.nc_warm_probe_sub),
                    policy.heartbeatWarmDoubleProbe
                ) { checked ->
                    updatePolicy { it.copy(heartbeatWarmDoubleProbe = checked) }
                }
                addSwitchRow(
                    content,
                    getString(R.string.nc_wakeup_title),
                    getString(R.string.nc_wakeup_sub),
                    policy.wakeupProbeEnabled
                ) { checked ->
                    updatePolicy { it.copy(wakeupProbeEnabled = checked) }
                }
                addSwitchRow(
                    content,
                    getString(R.string.nc_stall_title),
                    getString(R.string.nc_stall_sub),
                    policy.trafficStallEnabled
                ) { checked ->
                    updatePolicy { it.copy(trafficStallEnabled = checked) }
                }
                addChoiceRow(
                    content,
                    getString(R.string.nc_mt_interval_title),
                    getString(R.string.nc_unit_sec, policy.multiTunnelStandbyIntervalSec),
                    listOf(15, 25, 60, 90, 180).map { getString(R.string.nc_unit_sec, it) to it }
                ) { v ->
                    updatePolicy { it.copy(multiTunnelStandbyIntervalSec = v) }
                }
                addSwitchRow(
                    content,
                    getString(R.string.nc_mt_replenish_title),
                    getString(R.string.nc_mt_replenish_sub),
                    policy.multiTunnelAutoReplenish
                ) { checked ->
                    updatePolicy { it.copy(multiTunnelAutoReplenish = checked) }
                }
                addChoiceRow(
                    content,
                    getString(R.string.nc_observatory_title),
                    getString(R.string.nc_unit_sec, policy.xrayObservatoryIntervalSec),
                    listOf(60, 180, 300, 600).map { getString(R.string.nc_unit_sec, it) to it }
                ) { v ->
                    updatePolicy { it.copy(xrayObservatoryIntervalSec = v) }
                }
            }
        )

        // 4. Проверка сети, арбитраж и Exit IP
        addSectionCard(
            id = "network",
            title = getString(R.string.nc_sec4_title),
            subtitle = getString(R.string.nc_sec4_sub),
            builder = { content ->
                addSwitchRow(
                    content,
                    getString(R.string.nc_startup_net_title),
                    getString(R.string.nc_startup_net_sub),
                    policy.startupNetworkCheckEnabled
                ) { checked ->
                    updatePolicy { it.copy(startupNetworkCheckEnabled = checked) }
                }
                addSwitchRow(
                    content,
                    getString(R.string.nc_net_arb_title),
                    getString(R.string.nc_net_arb_sub),
                    policy.networkArbitrationEnabled
                ) { checked ->
                    updatePolicy { it.copy(networkArbitrationEnabled = checked) }
                }
                addChoiceRow(
                    content,
                    getString(R.string.nc_offline_rec_title),
                    getString(R.string.nc_unit_sec, policy.offlineRecoveryIntervalSec),
                    listOf(6, 20, 60).map { getString(R.string.nc_unit_sec, it) to it }
                ) { v ->
                    updatePolicy { it.copy(offlineRecoveryIntervalSec = v) }
                }
                addChoiceRow(
                    content,
                    getString(R.string.nc_ks_rec_title),
                    getString(R.string.nc_unit_sec, policy.killswitchRecoveryIntervalSec),
                    listOf(15, 45, 120).map { getString(R.string.nc_unit_sec, it) to it }
                ) { v ->
                    updatePolicy { it.copy(killswitchRecoveryIntervalSec = v) }
                }
                val exitIpLabel = when (policy.exitIpPolicy) {
                    ExitIpPolicy.AUTO -> getString(R.string.nc_exit_ip_auto)
                    ExitIpPolicy.ON_VPN_CONNECT -> getString(R.string.nc_exit_ip_vpn)
                    ExitIpPolicy.MANUAL_ONLY -> getString(R.string.nc_exit_ip_manual)
                    ExitIpPolicy.DISABLED -> getString(R.string.nc_off)
                }
                addChoiceRow(
                    content,
                    getString(R.string.nc_exit_ip_title),
                    exitIpLabel,
                    listOf(
                        getString(R.string.nc_exit_ip_auto) to ExitIpPolicy.AUTO,
                        getString(R.string.nc_exit_ip_vpn) to ExitIpPolicy.ON_VPN_CONNECT,
                        getString(R.string.nc_exit_ip_manual) to ExitIpPolicy.MANUAL_ONLY,
                        getString(R.string.nc_off) to ExitIpPolicy.DISABLED
                    )
                ) { v ->
                    updatePolicy { it.copy(exitIpPolicy = v) }
                }
            }
        )

        // 5. Фоновая верификация и эндпоинты
        addSectionCard(
            id = "endpoints",
            title = getString(R.string.nc_sec5_title),
            subtitle = getString(R.string.nc_sec5_sub),
            builder = { content ->
                addSwitchRow(
                    content,
                    getString(R.string.nc_vip_cache_title),
                    getString(R.string.nc_vip_cache_sub),
                    policy.vipBackgroundCacheEnabled
                ) { checked ->
                    updatePolicy { it.copy(vipBackgroundCacheEnabled = checked) }
                }
                addChoiceRow(
                    content,
                    getString(R.string.nc_vip_count_title),
                    "${policy.vipBackgroundCacheMaxCount}",
                    listOf("1" to 1, "2" to 2, "3" to 3, "5" to 5)
                ) { v ->
                    updatePolicy { it.copy(vipBackgroundCacheMaxCount = v) }
                }
                addSwitchRow(
                    content,
                    getString(R.string.nc_vip_speed_title),
                    getString(R.string.nc_vip_speed_sub),
                    policy.vipBackgroundCacheWithSpeedtest
                ) { checked ->
                    updatePolicy { it.copy(vipBackgroundCacheWithSpeedtest = checked) }
                }

                val delayUrl = MmkvManager.decodeSettingsString(AppConfig.PREF_DELAY_TEST_URL)
                    ?.takeIf { it.isNotBlank() } ?: AppConfig.DELAY_TEST_URL
                addEditRow(content, getString(R.string.nc_url_delay), delayUrl) { value ->
                    MmkvManager.encodeSettings(AppConfig.PREF_DELAY_TEST_URL, value)
                    renderPolicy()
                }
                val netUrl1 = MmkvManager.decodeSettingsString(AppConfig.PREF_NETWORK_CHECK_URL_1, "google.com")
                    ?.takeIf { it.isNotBlank() } ?: "google.com"
                addEditRow(content, getString(R.string.nc_url_net1), netUrl1) { value ->
                    MmkvManager.encodeSettings(AppConfig.PREF_NETWORK_CHECK_URL_1, value)
                    renderPolicy()
                }
                val netUrl2 = MmkvManager.decodeSettingsString(AppConfig.PREF_NETWORK_CHECK_URL_2, "ya.ru")
                    ?.takeIf { it.isNotBlank() } ?: "ya.ru"
                addEditRow(content, getString(R.string.nc_url_net2), netUrl2) { value ->
                    MmkvManager.encodeSettings(AppConfig.PREF_NETWORK_CHECK_URL_2, value)
                    renderPolicy()
                }
                val ipApiUrl = MmkvManager.decodeSettingsString(AppConfig.PREF_IP_API_URL)
                    ?.takeIf { it.isNotBlank() } ?: AppConfig.IP_API_URL
                addEditRow(content, getString(R.string.nc_url_exit_ip), ipApiUrl) { value ->
                    MmkvManager.encodeSettings(AppConfig.PREF_IP_API_URL, value)
                    renderPolicy()
                }
            }
        )
    }

    private fun addSectionCard(
        id: String,
        title: String,
        subtitle: String,
        builder: (LinearLayout) -> Unit
    ) {
        val card = MaterialCardView(this).apply {
            radius = dp(16).toFloat()
            cardElevation = 0f
            strokeWidth = dp(1)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(12)
            }
        }
        val wrapper = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        val isExpanded = expandedSections.contains(id)
        val tvTitle = TextView(this).apply {
            text = (if (isExpanded) "▾ " else "▸ ") + title
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_TitleSmall)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }
        val tvSub = TextView(this).apply {
            text = subtitle
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodySmall)
            alpha = 0.72f
        }
        header.addView(tvTitle)
        header.addView(tvSub)

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = if (isExpanded) View.VISIBLE else View.GONE
            setPadding(0, dp(8), 0, 0)
        }
        builder(content)

        header.setOnClickListener {
            if (expandedSections.contains(id)) {
                expandedSections.remove(id)
                content.visibility = View.GONE
                tvTitle.text = "▸ $title"
            } else {
                expandedSections.add(id)
                content.visibility = View.VISIBLE
                tvTitle.text = "▾ $title"
            }
        }

        wrapper.addView(header)
        wrapper.addView(content)
        card.addView(wrapper)
        binding.containerNetworkSections.addView(card)
    }

    private fun addSwitchRow(
        parent: LinearLayout,
        title: String,
        subtitle: String,
        checked: Boolean,
        onChanged: (Boolean) -> Unit
    ) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, dp(8))
        }
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(10)
            }
        }
        val tvTitle = TextView(this).apply {
            text = title
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyMedium)
        }
        val tvSub = TextView(this).apply {
            text = subtitle
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodySmall)
            alpha = 0.7f
        }
        texts.addView(tvTitle)
        texts.addView(tvSub)

        val sw = MaterialSwitch(this).apply {
            isChecked = checked
            setOnCheckedChangeListener { _, isChecked ->
                onChanged(isChecked)
            }
        }
        row.setOnClickListener { sw.toggle() }
        row.addView(texts)
        row.addView(sw)
        parent.addView(row)
    }

    private fun addRouteRow(
        parent: LinearLayout,
        title: String,
        current: ServiceRoutePolicy,
        onSelected: (ServiceRoutePolicy) -> Unit
    ) {
        val currentLabel = when (current) {
            ServiceRoutePolicy.AUTO -> getString(R.string.route_policy_auto)
            ServiceRoutePolicy.VPN_ONLY -> getString(R.string.route_policy_vpn_only)
            ServiceRoutePolicy.DIRECT_ONLY -> getString(R.string.route_policy_direct_only)
        }
        addChoiceRow(
            parent = parent,
            title = title,
            currentDisplay = currentLabel,
            options = listOf(
                getString(R.string.route_policy_auto) to ServiceRoutePolicy.AUTO,
                getString(R.string.route_policy_vpn_only) to ServiceRoutePolicy.VPN_ONLY,
                getString(R.string.route_policy_direct_only) to ServiceRoutePolicy.DIRECT_ONLY
            ),
            onSelected = onSelected
        )
    }

    private fun <T> addChoiceRow(
        parent: LinearLayout,
        title: String,
        currentDisplay: String,
        options: List<Pair<String, T>>,
        onSelected: (T) -> Unit
    ) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(8), 0, dp(8))
        }
        val tvTitle = TextView(this).apply {
            text = title
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyMedium)
        }
        val tvVal = TextView(this).apply {
            text = getString(R.string.nc_current_value, currentDisplay)
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodySmall)
            alpha = 0.78f
        }
        row.addView(tvTitle)
        row.addView(tvVal)
        row.setOnClickListener {
            val labels = options.map { it.first }.toTypedArray()
            val selectedIdx = options.indexOfFirst { it.first == currentDisplay }.coerceAtLeast(0)
            MaterialAlertDialogBuilder(this)
                .setTitle(title)
                .setSingleChoiceItems(labels, selectedIdx) { dialog, which ->
                    dialog.dismiss()
                    if (which in options.indices) {
                        onSelected(options[which].second)
                    }
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
        parent.addView(row)
    }

    private fun addEditRow(
        parent: LinearLayout,
        title: String,
        currentValue: String,
        onSaved: (String) -> Unit
    ) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(8), 0, dp(8))
        }
        val tvTitle = TextView(this).apply {
            text = title
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyMedium)
        }
        val tvVal = TextView(this).apply {
            text = currentValue
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodySmall)
            alpha = 0.78f
        }
        row.addView(tvTitle)
        row.addView(tvVal)
        row.setOnClickListener {
            val input = android.widget.EditText(this).apply {
                setText(currentValue)
                setSingleLine(true)
            }
            val box = LinearLayout(this).apply {
                setPadding(dp(20), dp(8), dp(20), 0)
                addView(input)
            }
            MaterialAlertDialogBuilder(this)
                .setTitle(title)
                .setView(box)
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    onSaved(input.text.toString().trim())
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
        parent.addView(row)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private class AuditLogAdapter : RecyclerView.Adapter<AuditLogAdapter.VH>() {
        private var items: List<NetworkAuditEntry> = emptyList()

        fun submit(newItems: List<NetworkAuditEntry>) {
            items = newItems
            notifyDataSetChanged()
        }

        class VH(val b: ItemNetworkAuditEntryBinding) : RecyclerView.ViewHolder(b.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val b = ItemNetworkAuditEntryBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            return VH(b)
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            val b = holder.b
            b.tvAuditTime.text = ServiceNetworkAuditLog.formatTime(item.timestampMs)
            b.tvAuditModule.text = item.module.label
            b.tvAuditRoute.text = item.route.label
            b.tvAuditStatus.text = item.status.label
            b.tvAuditHost.text = item.host

            val routeColor = when (item.route) {
                NetworkAuditRoute.VPN -> Color.parseColor("#2E7D32")
                NetworkAuditRoute.DIRECT -> Color.parseColor("#EF6C00")
                NetworkAuditRoute.BLOCKED -> Color.parseColor("#C62828")
            }
            b.tvAuditRoute.setTextColor(routeColor)

            val statusColor = when (item.status) {
                NetworkAuditStatus.OK -> Color.parseColor("#2E7D32")
                NetworkAuditStatus.ERROR -> Color.parseColor("#C62828")
                NetworkAuditStatus.BLOCKED_BY_POLICY -> Color.parseColor("#AD1457")
            }
            b.tvAuditStatus.setTextColor(statusColor)

            if (item.detail.isNotBlank()) {
                b.tvAuditDetail.visibility = View.VISIBLE
                b.tvAuditDetail.text = item.detail
            } else {
                b.tvAuditDetail.visibility = View.GONE
            }
        }
    }
}
