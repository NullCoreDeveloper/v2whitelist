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
            title = "1. Маршрутизация служебных запросов (DIRECT / VPN)",
            subtitle = "Управляет тем, куда идут фоновые и служебные запросы",
            builder = { content ->
                addRouteRow(content, "Подписки и subscriptions.json", policy.subRoutePolicy) { r ->
                    updatePolicy { it.copy(subRoutePolicy = r) }
                }
                addRouteRow(content, "Обновления приложения (GitHub)", policy.appUpdateRoutePolicy) { r ->
                    updatePolicy { it.copy(appUpdateRoutePolicy = r) }
                }
                addRouteRow(content, "Обновление Geo-баз (geoip / geosite)", policy.geoRoutePolicy) { r ->
                    updatePolicy { it.copy(geoRoutePolicy = r) }
                }
                addRouteRow(content, "Определение Exit IP", policy.exitIpRoutePolicy) { r ->
                    updatePolicy { it.copy(exitIpRoutePolicy = r) }
                }
                addRouteRow(content, "Прочее служебное (WARP, PerApp список)", policy.otherServiceRoutePolicy) { r ->
                    updatePolicy { it.copy(otherServiceRoutePolicy = r) }
                }
                addSwitchRow(
                    content,
                    "Прямой DNS-fallback на DNS оператора и IP Яндекса",
                    "Обходит блокировку DoT/Private DNS при проверке БС (UDP:53 + TLS:443)",
                    policy.whitelistDnsFallbackEnabled
                ) { checked ->
                    updatePolicy { it.copy(whitelistDnsFallbackEnabled = checked) }
                }
                addSwitchRow(
                    content,
                    "NetworkCallback только при вкл. Heartbeat",
                    "Не слушать события смены сети, если Heartbeat Failover выключен",
                    policy.networkCallbackOnlyWhenFailoverEnabled
                ) { checked ->
                    updatePolicy { it.copy(networkCallbackOnlyWhenFailoverEnabled = checked) }
                }
            }
        )

        // 2. Фоновые обновления и синхронизация
        addSectionCard(
            id = "updates",
            title = "2. Фоновые обновления и синхронизация",
            subtitle = "Подписки, манифест дефолтных серверов, релизы и geo-базы",
            builder = { content ->
                addSwitchRow(
                    content,
                    "Автообновление подписок",
                    "Периодическая загрузка активных подписок",
                    policy.subAutoUpdateEnabled
                ) { checked ->
                    updatePolicy { it.copy(subAutoUpdateEnabled = checked) }
                }
                addChoiceRow(
                    content,
                    "Интервал обновления подписок",
                    "${policy.subUpdateIntervalMinutes} мин",
                    listOf("15 мин" to 15, "30 мин" to 30, "1 час" to 60, "3 часа" to 180, "6 часов" to 360, "12 часов" to 720, "24 часа" to 1440)
                ) { v ->
                    updatePolicy { it.copy(subUpdateIntervalMinutes = v) }
                }
                addSwitchRow(
                    content,
                    "Обновление при закрытом приложении (WorkManager)",
                    "Разрешить фонового воркера Android, когда UI закрыт",
                    policy.subBackgroundWhenAppClosed
                ) { checked ->
                    updatePolicy { it.copy(subBackgroundWhenAppClosed = checked) }
                }
                addSwitchRow(
                    content,
                    "Подкачка новых/изменённых подписок при старте",
                    "Автозагрузка дефолтных подписок при запуске приложения",
                    policy.subUpdateOnStartup
                ) { checked ->
                    updatePolicy { it.copy(subUpdateOnStartup = checked) }
                }
                addSwitchRow(
                    content,
                    "Синхронизация списка дефолтных подписок (subscriptions.json)",
                    "Загрузка актуального списка встроенных подписок из репозитория",
                    policy.remoteDefaultsSyncEnabled
                ) { checked ->
                    updatePolicy { it.copy(remoteDefaultsSyncEnabled = checked) }
                }
                addChoiceRow(
                    content,
                    "Интервал синхронизации subscriptions.json",
                    "${policy.remoteDefaultsSyncIntervalDays} дн.",
                    listOf("1 день" to 1, "7 дней" to 7, "30 дней" to 30)
                ) { v ->
                    updatePolicy { it.copy(remoteDefaultsSyncIntervalDays = v) }
                }
                addSwitchRow(
                    content,
                    "Проверка обновлений приложения",
                    "Уведомление о новых версиях ProBel",
                    policy.appUpdateCheckEnabled
                ) { checked ->
                    updatePolicy { it.copy(appUpdateCheckEnabled = checked) }
                }
                addSwitchRow(
                    content,
                    "Проверять обновления при старте",
                    "Запрос к GitHub Releases при открытии главного экрана",
                    policy.appUpdateCheckOnStartup
                ) { checked ->
                    updatePolicy { it.copy(appUpdateCheckOnStartup = checked) }
                }
                addChoiceRow(
                    content,
                    "Автообновление Geo-баз (geoip / geosite)",
                    if (policy.geoAutoUpdateDays == 0) "Выключено" else "Раз в ${policy.geoAutoUpdateDays} дн.",
                    listOf("Выкл" to 0, "1 день" to 1, "7 дней" to 7, "14 дней" to 14, "30 дней" to 30)
                ) { v ->
                    updatePolicy { it.copy(geoAutoUpdateDays = v) }
                }
            }
        )

        // 3. Живучесть туннеля
        addSectionCard(
            id = "failover",
            title = "3. Живучесть туннеля (Heartbeat и Failover)",
            subtitle = "Контроль обрывов, пробуждение и фоновые пробы слотов",
            builder = { content ->
                addSwitchRow(
                    content,
                    "Heartbeat (Auto-Failover)",
                    "Периодическая проверка живости туннеля и автопереключение",
                    policy.heartbeatEnabled
                ) { checked ->
                    updatePolicy { it.copy(heartbeatEnabled = checked) }
                }
                addChoiceRow(
                    content,
                    "Интервал Heartbeat",
                    "${policy.heartbeatIntervalSec} сек",
                    listOf("10 сек" to 10, "30 сек" to 30, "60 сек" to 60, "120 сек" to 120, "300 сек" to 300)
                ) { v ->
                    updatePolicy { it.copy(heartbeatIntervalSec = v) }
                }
                addSwitchRow(
                    content,
                    "Двойной «прогретый» запрос 204",
                    "Делает 2-й запрос для точного RTT (отключение экономит 50% проб)",
                    policy.heartbeatWarmDoubleProbe
                ) { checked ->
                    updatePolicy { it.copy(heartbeatWarmDoubleProbe = checked) }
                }
                addSwitchRow(
                    content,
                    "Wakeup-пробы (экран / разблокировка / Doze)",
                    "Мгновенная проверка туннеля при включении экрана",
                    policy.wakeupProbeEnabled
                ) { checked ->
                    updatePolicy { it.copy(wakeupProbeEnabled = checked) }
                }
                addSwitchRow(
                    content,
                    "Детектор затыка трафика (Traffic Stall)",
                    "Экспресс-проверка при наличии исходящего и отсутствии входящего трафика",
                    policy.trafficStallEnabled
                ) { checked ->
                    updatePolicy { it.copy(trafficStallEnabled = checked) }
                }
                addChoiceRow(
                    content,
                    "Multi-Tunnel: интервал проверки резервов",
                    "${policy.multiTunnelStandbyIntervalSec} сек",
                    listOf("15 сек" to 15, "25 сек" to 25, "60 сек" to 60, "90 сек" to 90, "180 сек" to 180)
                ) { v ->
                    updatePolicy { it.copy(multiTunnelStandbyIntervalSec = v) }
                }
                addSwitchRow(
                    content,
                    "Multi-Tunnel: автопополнение резервов",
                    "Автоматический подбор замены при падении standby-слота",
                    policy.multiTunnelAutoReplenish
                ) { checked ->
                    updatePolicy { it.copy(multiTunnelAutoReplenish = checked) }
                }
                addChoiceRow(
                    content,
                    "Xray Observatory (PolicyGroup)",
                    "${policy.xrayObservatoryIntervalSec} сек",
                    listOf("60 сек" to 60, "180 сек" to 180, "300 сек" to 300, "600 сек" to 600)
                ) { v ->
                    updatePolicy { it.copy(xrayObservatoryIntervalSec = v) }
                }
            }
        )

        // 4. Проверка сети, арбитраж и Exit IP
        addSectionCard(
            id = "network",
            title = "4. Проверка сети, арбитраж и Exit IP",
            subtitle = "Детектор БС/ЧС, восстановление при обрывах и определение IP",
            builder = { content ->
                addSwitchRow(
                    content,
                    "⚠️ Стартовая проверка сети (БС / ЧС)",
                    "Критично: отключение ломает автоопределение БС/ЧС и половину сценариев",
                    policy.startupNetworkCheckEnabled
                ) { checked ->
                    updatePolicy { it.copy(startupNetworkCheckEnabled = checked) }
                }
                addSwitchRow(
                    content,
                    "⚠️ Арбитраж физической сети при сбоях",
                    "Проверяет реальный интернет мимо VPN перед переключением сервера",
                    policy.networkArbitrationEnabled
                ) { checked ->
                    updatePolicy { it.copy(networkArbitrationEnabled = checked) }
                }
                addChoiceRow(
                    content,
                    "Интервал Offline Recovery",
                    "${policy.offlineRecoveryIntervalSec} сек",
                    listOf("6 сек" to 6, "20 сек" to 20, "60 сек" to 60)
                ) { v ->
                    updatePolicy { it.copy(offlineRecoveryIntervalSec = v) }
                }
                addChoiceRow(
                    content,
                    "Интервал Killswitch Recovery",
                    "${policy.killswitchRecoveryIntervalSec} сек",
                    listOf("15 сек" to 15, "45 сек" to 45, "120 сек" to 120)
                ) { v ->
                    updatePolicy { it.copy(killswitchRecoveryIntervalSec = v) }
                }
                val exitIpLabel = when (policy.exitIpPolicy) {
                    ExitIpPolicy.AUTO -> "Авто (всегда)"
                    ExitIpPolicy.ON_VPN_CONNECT -> "Только при активном VPN"
                    ExitIpPolicy.MANUAL_ONLY -> "Только вручную (GeekMode)"
                    ExitIpPolicy.DISABLED -> "Выключено"
                }
                addChoiceRow(
                    content,
                    "Запрос Exit IP (флаг и IP туннеля)",
                    exitIpLabel,
                    listOf(
                        "Авто (всегда)" to ExitIpPolicy.AUTO,
                        "Только при активном VPN" to ExitIpPolicy.ON_VPN_CONNECT,
                        "Только вручную" to ExitIpPolicy.MANUAL_ONLY,
                        "Выключено" to ExitIpPolicy.DISABLED
                    )
                ) { v ->
                    updatePolicy { it.copy(exitIpPolicy = v) }
                }
            }
        )

        // 5. Фоновая верификация и эндпоинты
        addSectionCard(
            id = "endpoints",
            title = "5. Фоновая верификация и эндпоинты",
            subtitle = "Докеширование VIP-серверов и адреса проверочных серверов",
            builder = { content ->
                addSwitchRow(
                    content,
                    "Фоновое докеширование VIP-серверов после подключения",
                    "Подбирает запасные серверы сразу после коннекта SmartConnect",
                    policy.vipBackgroundCacheEnabled
                ) { checked ->
                    updatePolicy { it.copy(vipBackgroundCacheEnabled = checked) }
                }
                addChoiceRow(
                    content,
                    "Кол-во кандидатов докеширования",
                    "${policy.vipBackgroundCacheMaxCount}",
                    listOf("1" to 1, "2" to 2, "3" to 3, "5" to 5)
                ) { v ->
                    updatePolicy { it.copy(vipBackgroundCacheMaxCount = v) }
                }
                addSwitchRow(
                    content,
                    "Speedtest при докешировании",
                    "Если выкл — проверяется только лёгкий 204 без скачивания 2 МБ",
                    policy.vipBackgroundCacheWithSpeedtest
                ) { checked ->
                    updatePolicy { it.copy(vipBackgroundCacheWithSpeedtest = checked) }
                }

                val delayUrl = MmkvManager.decodeSettingsString(AppConfig.PREF_DELAY_TEST_URL)
                    ?.takeIf { it.isNotBlank() } ?: AppConfig.DELAY_TEST_URL
                addEditRow(content, "URL 204-пробы задержки", delayUrl) { value ->
                    MmkvManager.encodeSettings(AppConfig.PREF_DELAY_TEST_URL, value)
                    renderPolicy()
                }
                val netUrl1 = MmkvManager.decodeSettingsString(AppConfig.PREF_NETWORK_CHECK_URL_1, "google.com")
                    ?.takeIf { it.isNotBlank() } ?: "google.com"
                addEditRow(content, "URL проверки сети №1 (зарубежный)", netUrl1) { value ->
                    MmkvManager.encodeSettings(AppConfig.PREF_NETWORK_CHECK_URL_1, value)
                    renderPolicy()
                }
                val netUrl2 = MmkvManager.decodeSettingsString(AppConfig.PREF_NETWORK_CHECK_URL_2, "ya.ru")
                    ?.takeIf { it.isNotBlank() } ?: "ya.ru"
                addEditRow(content, "URL проверки сети №2 (белый список)", netUrl2) { value ->
                    MmkvManager.encodeSettings(AppConfig.PREF_NETWORK_CHECK_URL_2, value)
                    renderPolicy()
                }
                val ipApiUrl = MmkvManager.decodeSettingsString(AppConfig.PREF_IP_API_URL)
                    ?.takeIf { it.isNotBlank() } ?: AppConfig.IP_API_URL
                addEditRow(content, "URL API определения Exit IP", ipApiUrl) { value ->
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
            text = "Текущее: $currentDisplay"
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
