package com.kiktor.v2whitelist.ui

import android.os.Build
import android.os.Bundle
import android.view.View
import androidx.preference.CheckBoxPreference
import androidx.preference.EditTextPreference
import androidx.preference.ListPreference
import androidx.preference.PreferenceFragmentCompat
import com.kiktor.v2whitelist.AngApplication
import com.kiktor.v2whitelist.AppConfig
import com.kiktor.v2whitelist.AppConfig.VPN
import com.kiktor.v2whitelist.R
import com.kiktor.v2whitelist.extension.toLongEx
import com.kiktor.v2whitelist.extension.toast
import androidx.activity.result.contract.ActivityResultContracts
import com.kiktor.v2whitelist.handler.MmkvManager
import com.kiktor.v2whitelist.handler.SettingsManager
import com.kiktor.v2whitelist.helper.BackupManager
import com.kiktor.v2whitelist.helper.MmkvPreferenceDataStore
import com.kiktor.v2whitelist.util.Utils
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.kiktor.v2whitelist.core.model.ProfileItem
import com.kiktor.v2whitelist.core.model.theme.AppVisualTheme
import com.kiktor.v2whitelist.core.subscription.endpoint.CustomEndpointManager
import com.kiktor.v2whitelist.handler.AngConfigManager

class SettingsActivity : BaseActivity(), PreferenceFragmentCompat.OnPreferenceStartScreenCallback {
    private var lastNightMode: String? = null
    private var lastAmoled: Boolean = false
    private var lastPalette: String? = null
    private var lastVisualTheme: AppVisualTheme? = null

    private data class PreferenceSearchEntry(
        val key: String,
        val title: String,
        val summary: String,
        val parentScreenKey: String?,
        val categoryTitle: String
    )

    private var searchRecyclerView: androidx.recyclerview.widget.RecyclerView? = null
    private var searchEmptyView: android.widget.TextView? = null
    private var searchMenuItem: android.view.MenuItem? = null
    private var searchAdapter: SettingsSearchAdapter? = null
    private val searchIndex: List<PreferenceSearchEntry> by lazy { buildPreferenceSearchIndex() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lastNightMode = MmkvManager.decodeSettingsString(AppConfig.PREF_UI_MODE_NIGHT)
        lastAmoled = SettingsManager.isAmoledBlackEnabled()
        lastPalette = MmkvManager.decodeSettingsString(AppConfig.PREF_THEME_PALETTE)
        lastVisualTheme = SettingsManager.getVisualTheme()
        setContentViewWithToolbar(R.layout.activity_settings, showHomeAsUp = true, title = getString(R.string.title_settings))

        searchRecyclerView = findViewById(R.id.rv_settings_search)
        searchEmptyView = findViewById(R.id.tv_settings_search_empty)
        searchAdapter = SettingsSearchAdapter { entry ->
            navigateToSearchResult(entry)
        }
        searchRecyclerView?.layoutManager = androidx.recyclerview.widget.LinearLayoutManager(this)
        searchRecyclerView?.adapter = searchAdapter

        supportFragmentManager.addOnBackStackChangedListener {
            syncToolbarTitle()
        }
    }

    override fun onCreateOptionsMenu(menu: android.view.Menu): Boolean {
        menuInflater.inflate(R.menu.menu_search, menu)
        val item = menu.findItem(R.id.search_view)
        searchMenuItem = item
        val searchView = item?.actionView as? androidx.appcompat.widget.SearchView
        searchView?.queryHint = getString(R.string.search_settings_hint)
        searchView?.setOnQueryTextListener(object : androidx.appcompat.widget.SearchView.OnQueryTextListener {
            override fun onQueryTextSubmit(query: String?): Boolean = false

            override fun onQueryTextChange(newText: String?): Boolean {
                filterSettingsSearch(newText.orEmpty())
                return true
            }
        })
        item?.setOnActionExpandListener(object : android.view.MenuItem.OnActionExpandListener {
            override fun onMenuItemActionExpand(item: android.view.MenuItem): Boolean = true

            override fun onMenuItemActionCollapse(item: android.view.MenuItem): Boolean {
                hideSettingsSearchOverlay()
                return true
            }
        })
        return super.onCreateOptionsMenu(menu)
    }

    private fun hideSettingsSearchOverlay() {
        searchRecyclerView?.visibility = View.GONE
        searchEmptyView?.visibility = View.GONE
    }

    private fun filterSettingsSearch(query: String) {
        val tokens = query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) {
            hideSettingsSearchOverlay()
            return
        }
        val matches = searchIndex.filter { entry ->
            val hay = "${entry.title} ${entry.summary} ${entry.categoryTitle} ${entry.key}".lowercase()
            tokens.all { hay.contains(it) }
        }
        searchAdapter?.submitList(matches)
        if (matches.isEmpty()) {
            searchRecyclerView?.visibility = View.GONE
            searchEmptyView?.visibility = View.VISIBLE
        } else {
            searchEmptyView?.visibility = View.GONE
            searchRecyclerView?.visibility = View.VISIBLE
        }
    }

    private fun navigateToSearchResult(entry: PreferenceSearchEntry) {
        searchMenuItem?.collapseActionView()
        hideSettingsSearchOverlay()

        if (entry.key == "pref_network_control_screen") {
            startActivity(android.content.Intent(this, NetworkControlActivity::class.java))
            return
        }

        val targetScreenKey = entry.parentScreenKey
        val fm = supportFragmentManager
        val count = fm.backStackEntryCount
        val currentScreenKey = if (count > 0) fm.getBackStackEntryAt(count - 1).name else null

        if (targetScreenKey == null) {
            if (count > 0) {
                fm.popBackStack(null, androidx.fragment.app.FragmentManager.POP_BACK_STACK_INCLUSIVE)
                fm.executePendingTransactions()
            }
            val rootFrag = fm.findFragmentById(R.id.fragment_settings) as? SettingsFragment
            rootFrag?.scrollToKey(entry.key)
        } else if (currentScreenKey == targetScreenKey) {
            val frag = fm.findFragmentByTag(targetScreenKey) as? SettingsFragment
            frag?.scrollToKey(entry.key)
        } else {
            if (count > 0) {
                fm.popBackStack(null, androidx.fragment.app.FragmentManager.POP_BACK_STACK_INCLUSIVE)
            }
            val fragment = SettingsFragment().apply {
                arguments = Bundle().apply {
                    putString(PreferenceFragmentCompat.ARG_PREFERENCE_ROOT, targetScreenKey)
                    putString(ARG_SCROLL_TO_KEY, entry.key)
                }
            }
            fm.beginTransaction()
                .replace(R.id.fragment_settings, fragment, targetScreenKey)
                .addToBackStack(targetScreenKey)
                .commit()
            supportActionBar?.title = entry.categoryTitle.ifBlank { getString(R.string.title_settings) }
            supportActionBar?.subtitle = null
        }
    }

    private fun buildPreferenceSearchIndex(): List<PreferenceSearchEntry> {
        val androidNs = "http://schemas.android.com/apk/res/android"
        val entries = mutableListOf<PreferenceSearchEntry>()
        val screenKeyStack = ArrayDeque<String?>()
        val screenTitleStack = ArrayDeque<String>()
        var currentCategoryTitle = ""
        var rootSeen = false

        fun readAttrString(parser: android.content.res.XmlResourceParser, attr: String): String {
            val resId = parser.getAttributeResourceValue(androidNs, attr, 0)
            if (resId != 0) {
                return runCatching { getString(resId) }.getOrDefault("")
            }
            return parser.getAttributeValue(androidNs, attr).orEmpty()
        }

        val parser = resources.getXml(R.xml.pref_settings)
        try {
            var event = parser.eventType
            while (event != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
                when (event) {
                    org.xmlpull.v1.XmlPullParser.START_TAG -> {
                        val tag = parser.name
                        if (tag == "PreferenceScreen") {
                            if (!rootSeen) {
                                rootSeen = true
                                screenKeyStack.addLast(null)
                                screenTitleStack.addLast("")
                            } else {
                                val key = readAttrString(parser, "key")
                                val title = readAttrString(parser, "title")
                                val summary = readAttrString(parser, "summary").replace("%s", "").trim()
                                val parentKey = screenKeyStack.lastOrNull()
                                if (key.isNotEmpty() && title.isNotEmpty()) {
                                    entries.add(
                                        PreferenceSearchEntry(
                                            key = key,
                                            title = title,
                                            summary = summary,
                                            parentScreenKey = parentKey,
                                            categoryTitle = screenTitleStack.lastOrNull().orEmpty()
                                        )
                                    )
                                }
                                screenKeyStack.addLast(key.ifEmpty { parentKey })
                                screenTitleStack.addLast(title)
                            }
                        } else if (tag == "PreferenceCategory") {
                            currentCategoryTitle = readAttrString(parser, "title")
                        } else if (tag != "Preference" || readAttrString(parser, "key").isNotEmpty()) {
                            val key = readAttrString(parser, "key")
                            val title = readAttrString(parser, "title")
                            val summary = readAttrString(parser, "summary").replace("%s", "").trim()
                            if (key.isNotEmpty() && title.isNotEmpty()) {
                                val parentScreenKey = screenKeyStack.lastOrNull()
                                val sectionLabel = screenTitleStack.lastOrNull().orEmpty().ifBlank { currentCategoryTitle }
                                entries.add(
                                    PreferenceSearchEntry(
                                        key = key,
                                        title = title,
                                        summary = summary,
                                        parentScreenKey = parentScreenKey,
                                        categoryTitle = sectionLabel
                                    )
                                )
                            }
                        }
                    }
                    org.xmlpull.v1.XmlPullParser.END_TAG -> {
                        if (parser.name == "PreferenceScreen" && screenKeyStack.isNotEmpty()) {
                            screenKeyStack.removeLast()
                            screenTitleStack.removeLast()
                        } else if (parser.name == "PreferenceCategory") {
                            currentCategoryTitle = ""
                        }
                    }
                }
                event = parser.next()
            }
        } catch (_: Exception) {
        } finally {
            parser.close()
        }
        val netControlCat = getString(R.string.title_network_control_screen)
        listOf(
            "heartbeat" to getString(R.string.nc_heartbeat_title),
            "sub_auto_update" to getString(R.string.nc_sub_auto_title),
            "remote_defaults" to getString(R.string.nc_remote_defaults_title),
            "app_update_check" to getString(R.string.nc_app_update_title),
            "geo_auto_update" to getString(R.string.nc_geo_auto_title),
            "network_check" to getString(R.string.nc_startup_net_title),
            "exit_ip" to getString(R.string.nc_exit_ip_title),
            "network_audit_log" to getString(R.string.network_control_tab_log)
        ).forEach { (vKey, label) ->
            entries.add(
                PreferenceSearchEntry(
                    key = "pref_network_control_screen",
                    title = label,
                    summary = netControlCat,
                    parentScreenKey = null,
                    categoryTitle = vKey
                )
            )
        }
        return entries
    }

    private class SettingsSearchAdapter(
        private val onClick: (PreferenceSearchEntry) -> Unit
    ) : androidx.recyclerview.widget.RecyclerView.Adapter<SettingsSearchAdapter.VH>() {

        private val items = mutableListOf<PreferenceSearchEntry>()

        fun submitList(newItems: List<PreferenceSearchEntry>) {
            items.clear()
            items.addAll(newItems)
            notifyDataSetChanged()
        }

        class VH(
            view: View,
            val titleView: android.widget.TextView,
            val subtitleView: android.widget.TextView
        ) : androidx.recyclerview.widget.RecyclerView.ViewHolder(view)

        override fun onCreateViewHolder(parent: android.view.ViewGroup, viewType: Int): VH {
            val view = android.view.LayoutInflater.from(parent.context)
                .inflate(android.R.layout.simple_list_item_2, parent, false)
            return VH(
                view,
                view.findViewById(android.R.id.text1),
                view.findViewById(android.R.id.text2)
            )
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            holder.titleView.text = item.title
            holder.subtitleView.text = buildString {
                if (item.categoryTitle.isNotBlank()) {
                    append(item.categoryTitle)
                }
                if (item.summary.isNotBlank()) {
                    if (isNotEmpty()) append(" • ")
                    append(item.summary)
                }
            }
            holder.itemView.setOnClickListener { onClick(item) }
        }
    }

    companion object {
        private const val ARG_SCROLL_TO_KEY = "arg_scroll_to_key"
    }

    private fun syncToolbarTitle() {
        val count = supportFragmentManager.backStackEntryCount
        val title: CharSequence = if (count == 0) {
            getString(R.string.title_settings)
        } else {
            val key = supportFragmentManager.getBackStackEntryAt(count - 1).name
            val frag = key?.let { supportFragmentManager.findFragmentByTag(it) } as? PreferenceFragmentCompat
            frag?.preferenceScreen?.title ?: getString(R.string.title_settings)
        }
        supportActionBar?.title = title
        supportActionBar?.subtitle = null
    }

    override fun onPreferenceStartScreen(caller: PreferenceFragmentCompat, pref: androidx.preference.PreferenceScreen): Boolean {
        val fragment = SettingsFragment().apply {
            arguments = Bundle().apply {
                putString(PreferenceFragmentCompat.ARG_PREFERENCE_ROOT, pref.key)
            }
        }
        supportFragmentManager.beginTransaction()
            .replace(R.id.fragment_settings, fragment, pref.key)
            .addToBackStack(pref.key)
            .commit()
        supportActionBar?.title = pref.title
        supportActionBar?.subtitle = null
        return true
    }

    override fun onOptionsItemSelected(item: android.view.MenuItem): Boolean {
        if (item.itemId == android.R.id.home) {
            if (supportFragmentManager.backStackEntryCount > 0) {
                supportFragmentManager.popBackStack()
                return true
            }
            finish()
            return true
        }
        return super.onOptionsItemSelected(item)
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
    }

    class SettingsFragment : PreferenceFragmentCompat() {

        private val localDns get() = findPreference<CheckBoxPreference>(AppConfig.PREF_LOCAL_DNS_ENABLED)
        private val fakeDns get() = findPreference<CheckBoxPreference>(AppConfig.PREF_FAKE_DNS_ENABLED)
        private val appendHttpProxy get() = findPreference<CheckBoxPreference>(AppConfig.PREF_APPEND_HTTP_PROXY)

        private val exportDataLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
            if (uri != null) {
                val success = BackupManager.exportData(requireContext(), uri)
                if (success) {
                    requireContext().toast(getString(R.string.msg_export_success))
                } else {
                    requireContext().toast(getString(R.string.msg_export_fail))
                }
            }
        }

        private val importDataLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                val success = BackupManager.importData(requireContext(), uri)
                if (success) {
                    requireContext().toast(getString(R.string.msg_import_success))
                    activity?.recreate()
                } else {
                    requireContext().toast(getString(R.string.msg_import_fail))
                }
            }
        }


        //        private val localDnsPort by lazy { findPreference<EditTextPreference>(AppConfig.PREF_LOCAL_DNS_PORT) }
        private val vpnDns get() = findPreference<EditTextPreference>(AppConfig.PREF_VPN_DNS)
        private val vpnBypassLan get() = findPreference<ListPreference>(AppConfig.PREF_VPN_BYPASS_LAN)
        private val vpnInterfaceAddress get() = findPreference<ListPreference>(AppConfig.PREF_VPN_INTERFACE_ADDRESS_CONFIG_INDEX)
        private val vpnMtu get() = findPreference<EditTextPreference>(AppConfig.PREF_VPN_MTU)

        private val mux get() = findPreference<CheckBoxPreference>(AppConfig.PREF_MUX_ENABLED)
        private val muxConcurrency get() = findPreference<EditTextPreference>(AppConfig.PREF_MUX_CONCURRENCY)
        private val muxXudpConcurrency get() = findPreference<EditTextPreference>(AppConfig.PREF_MUX_XUDP_CONCURRENCY)
        private val muxXudpQuic get() = findPreference<ListPreference>(AppConfig.PREF_MUX_XUDP_QUIC)

        private val fragment get() = findPreference<CheckBoxPreference>(AppConfig.PREF_FRAGMENT_ENABLED)
        private val fragmentPackets get() = findPreference<ListPreference>(AppConfig.PREF_FRAGMENT_PACKETS)
        private val fragmentLength get() = findPreference<EditTextPreference>(AppConfig.PREF_FRAGMENT_LENGTH)
        private val fragmentInterval get() = findPreference<EditTextPreference>(AppConfig.PREF_FRAGMENT_INTERVAL)

        private val autoUpdateCheck get() = findPreference<CheckBoxPreference>(AppConfig.SUBSCRIPTION_AUTO_UPDATE)
        private val autoUpdateInterval get() = findPreference<EditTextPreference>(AppConfig.SUBSCRIPTION_AUTO_UPDATE_INTERVAL)
        private val mode get() = findPreference<ListPreference>(AppConfig.PREF_MODE)

        override fun onResume() {
            super.onResume()
            updateLanSharingSummary()
            updatePersonalServersSummary()
            updateNetworkControlSummary()
            val policy = com.kiktor.v2whitelist.handler.NetworkControlManager.getPolicy()
            updateYandexUpdatePreferences(
                policy.subRoutePolicy == com.kiktor.v2whitelist.core.model.network.ServiceRoutePolicy.VPN_ONLY
            )
        }

        private fun updateNetworkControlSummary() {
            findPreference<androidx.preference.Preference>("pref_network_control_screen")?.let { pref ->
                val preset = com.kiktor.v2whitelist.handler.NetworkControlManager.getPolicy().preset
                val presetLabel = when (preset) {
                    com.kiktor.v2whitelist.core.model.network.NetworkActivityPreset.STANDARD -> getString(R.string.network_preset_standard)
                    com.kiktor.v2whitelist.core.model.network.NetworkActivityPreset.RESTRAINED -> getString(R.string.network_preset_restrained)
                    com.kiktor.v2whitelist.core.model.network.NetworkActivityPreset.MINIMUM -> getString(R.string.network_preset_minimum)
                    com.kiktor.v2whitelist.core.model.network.NetworkActivityPreset.CUSTOM -> getString(R.string.network_preset_custom)
                }
                pref.summary = "${getString(R.string.summary_network_control_screen)} ($presetLabel)"
            }
        }

        private fun updatePersonalServersSummary() {
            findPreference<androidx.preference.Preference>("pref_personal_servers_screen")?.let {
                val cfg = com.kiktor.v2whitelist.handler.PersonalServersManager.getConfig()
                if (cfg.enabled) {
                    val count = com.kiktor.v2whitelist.handler.PersonalServersManager.getPersonalServers().size
                    val selGuid = cfg.selectedServerGuid
                    it.summary = if (!selGuid.isNullOrBlank()) {
                        val name = MmkvManager.decodeServerConfig(selGuid)?.remarks ?: "Выбран сервер"
                        "Включено: $name"
                    } else {
                        "Включено: Автовыбор ($count узлов)"
                    }
                } else {
                    it.summary = getString(R.string.summary_pref_personal_servers)
                }
            }
        }

        private fun updateLanSharingSummary() {
            findPreference<androidx.preference.Preference>("pref_lan_proxy_sharing_screen")?.let {
                val isSharing = MmkvManager.decodeSettingsBool(AppConfig.PREF_PROXY_SHARING, false)
                it.summary = if (isSharing) {
                    getString(R.string.lan_sharing_summary_active, SettingsManager.getSocksPort())
                } else {
                    getString(R.string.summary_lan_sharing)
                }
            }
        }

        private fun updateGeoUpdateSummary() {
            findPreference<androidx.preference.Preference>("pref_geo_update_now")?.let { pref ->
                val lastMs = com.kiktor.v2whitelist.handler.GeoAssetsAutoUpdater.getLastUpdatedMillis(requireContext())
                pref.summary = if (lastMs > 0L) {
                    val formatted = java.text.SimpleDateFormat("dd.MM.yyyy HH:mm", java.util.Locale.getDefault())
                        .format(java.util.Date(lastMs))
                    getString(R.string.summary_geo_last_update, formatted)
                } else {
                    getString(R.string.summary_geo_last_update_never)
                }
            }
        }

        override fun onCreatePreferences(bundle: Bundle?, s: String?) {
            // Use MMKV as the storage backend for all Preferences
            // This prevents inconsistencies between SharedPreferences and MMKV
            preferenceManager.preferenceDataStore = MmkvPreferenceDataStore()

            SettingsManager.sanitizeSpeedCheckSettings()
            setPreferencesFromResource(R.xml.pref_settings, s)

            initPreferenceSummaries()
            updateLanSharingSummary()

            localDns?.setOnPreferenceChangeListener { _, any ->
                updateLocalDns(any as Boolean)
                true
            }

            mux?.setOnPreferenceChangeListener { _, newValue ->
                updateMux(newValue as Boolean)
                true
            }
            muxConcurrency?.setOnPreferenceChangeListener { _, newValue ->
                updateMuxConcurrency(newValue as String)
                true
            }
            muxXudpConcurrency?.setOnPreferenceChangeListener { _, newValue ->
                updateMuxXudpConcurrency(newValue as String)
                true
            }

            fragment?.setOnPreferenceChangeListener { _, newValue ->
                updateFragment(newValue as Boolean)
                true
            }

            autoUpdateCheck?.setOnPreferenceChangeListener { _, newValue ->
                val value = newValue as Boolean
                autoUpdateCheck?.isChecked = value
                autoUpdateInterval?.isEnabled = value
                // Пересоздаём задачу с новыми настройками
                view?.post {
                    com.kiktor.v2whitelist.service.SubscriptionUpdaterWorker.reschedule(requireContext())
                }
                true
            }
            autoUpdateInterval?.setOnPreferenceChangeListener { _, newValue ->
                autoUpdateInterval?.summary = newValue as String
                view?.post {
                    com.kiktor.v2whitelist.service.SubscriptionUpdaterWorker.reschedule(requireContext())
                }
                true
            }
            findPreference<CheckBoxPreference>(AppConfig.PREF_UPDATE_SUB_ONLY_VIA_VPN)?.setOnPreferenceChangeListener { _, newValue ->
                val onlyViaVpn = newValue as Boolean
                updateYandexUpdatePreferences(onlyViaVpn)
                true
            }
            findPreference<androidx.preference.Preference>("pref_lan_proxy_sharing_screen")?.setOnPreferenceClickListener {
                startActivity(android.content.Intent(requireContext(), LanProxySharingActivity::class.java))
                true
            }
            findPreference<androidx.preference.Preference>("pref_personal_servers_screen")?.setOnPreferenceClickListener {
                startActivity(android.content.Intent(requireContext(), PersonalServersActivity::class.java))
                true
            }
            findPreference<androidx.preference.Preference>("pref_add_qs_tile")?.setOnPreferenceClickListener {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    val sbm = requireContext().getSystemService(android.app.StatusBarManager::class.java)
                    sbm?.requestAddTileService(
                        android.content.ComponentName(requireContext(), com.kiktor.v2whitelist.service.QSTileService::class.java),
                        getString(R.string.app_tile_name),
                        android.graphics.drawable.Icon.createWithResource(requireContext(), R.drawable.ic_qs_probel),
                        requireContext().mainExecutor
                    ) { _ -> }
                } else {
                    requireContext().toast(getString(R.string.msg_qs_tile_manual_hint))
                }
                true
            }
            findPreference<androidx.preference.Preference>("pref_check_update_now")?.setOnPreferenceClickListener {
                com.kiktor.v2whitelist.service.SubscriptionUpdaterWorker.runOnce(requireContext())
                requireContext().toast(getString(R.string.status_updating_subscription))
                true
            }
            findPreference<androidx.preference.Preference>("pref_test_update_via_yandex")?.setOnPreferenceClickListener {
                val intent = android.content.Intent(requireContext(), MainActivity::class.java).apply {
                    flags = android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP
                    putExtra(MainActivity.EXTRA_START_YANDEX_UPDATE, true)
                }
                startActivity(intent)
                activity?.finish()
                true
            }
            findPreference<androidx.preference.Preference>("pref_clear_yandex_cookies")?.setOnPreferenceClickListener {
                com.kiktor.v2whitelist.handler.YandexCaptchaSolver.clearCookies()
                requireContext().toast(getString(R.string.toast_yandex_cookies_cleared))
                true
            }
            findPreference<androidx.preference.Preference>(AppConfig.PREF_DEVICE_HWID)?.setOnPreferenceClickListener {
                showDeviceHwidDialog()
                true
            }
            findPreference<androidx.preference.Preference>("pref_appearance_settings")?.setOnPreferenceClickListener {
                startActivity(android.content.Intent(requireContext(), AppearanceActivity::class.java))
                true
            }
            val openNetworkControl = androidx.preference.Preference.OnPreferenceClickListener {
                startActivity(android.content.Intent(requireContext(), NetworkControlActivity::class.java))
                true
            }
            listOf(
                "pref_network_control_screen",
                "pref_moved_network_control_failover",
                "pref_moved_network_control_updates",
                "pref_moved_network_control_routing",
                "pref_moved_network_control_system"
            ).forEach { key ->
                findPreference<androidx.preference.Preference>(key)?.onPreferenceClickListener = openNetworkControl
            }
            findPreference<androidx.preference.Preference>("pref_per_app_proxy_settings")?.setOnPreferenceClickListener {
                startActivity(android.content.Intent(requireContext(), PerAppProxyActivity::class.java))
                true
            }
            findPreference<androidx.preference.Preference>("pref_domain_split_tunneling_settings")?.setOnPreferenceClickListener {
                val currentDomains = MmkvManager.decodeSettingsString(AppConfig.PREF_DIRECT_DOMAIN_LIST) ?: ""
                val editText = android.widget.EditText(requireContext()).apply {
                    setText(currentDomains)
                    hint = getString(R.string.hint_pref_domain_split_tunneling_settings)
                    minLines = 4
                    gravity = android.view.Gravity.TOP
                    inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
                }
                val padding = (16 * resources.displayMetrics.density).toInt()
                val editorHeight = (resources.displayMetrics.heightPixels / resources.displayMetrics.density * 0.42f)
                    .toInt()
                    .coerceAtMost((320 * resources.displayMetrics.density).toInt())
                val editorScrollView = android.widget.ScrollView(requireContext()).apply {
                    isFillViewport = true
                    layoutParams = android.view.ViewGroup.LayoutParams(
                        android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                        editorHeight
                    )
                    addView(editText.also {
                        it.setPadding(padding, padding / 2, padding, padding / 2)
                    })
                }
                android.app.AlertDialog.Builder(requireContext())
                    .setTitle(getString(R.string.title_pref_domain_split_tunneling_settings))
                    .setMessage(getString(R.string.summary_pref_domain_split_tunneling_settings))
                    .setView(editorScrollView)
                    .setPositiveButton(android.R.string.ok) { _, _ ->
                        val value = editText.text.toString().trim()
                        MmkvManager.encodeSettings(AppConfig.PREF_DIRECT_DOMAIN_LIST, value)
                        updateDomainSummaries()
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
                true
            }
            findPreference<androidx.preference.Preference>("pref_proxy_domain_list_settings")?.setOnPreferenceClickListener {
                val currentDomains = MmkvManager.decodeSettingsString(AppConfig.PREF_PROXY_DOMAIN_LIST) ?: ""
                val editText = android.widget.EditText(requireContext()).apply {
                    setText(currentDomains)
                    hint = getString(R.string.hint_pref_proxy_domain_list_settings)
                    minLines = 4
                    gravity = android.view.Gravity.TOP
                    inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
                }
                val padding = (16 * resources.displayMetrics.density).toInt()
                val editorHeight = (resources.displayMetrics.heightPixels / resources.displayMetrics.density * 0.42f)
                    .toInt()
                    .coerceAtMost((320 * resources.displayMetrics.density).toInt())
                val editorScrollView = android.widget.ScrollView(requireContext()).apply {
                    isFillViewport = true
                    layoutParams = android.view.ViewGroup.LayoutParams(
                        android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                        editorHeight
                    )
                    addView(editText.also {
                        it.setPadding(padding, padding / 2, padding, padding / 2)
                    })
                }
                android.app.AlertDialog.Builder(requireContext())
                    .setTitle(getString(R.string.title_pref_proxy_domain_list_settings))
                    .setMessage(getString(R.string.summary_pref_proxy_domain_list_settings))
                    .setView(editorScrollView)
                    .setPositiveButton(android.R.string.ok) { _, _ ->
                        val value = editText.text.toString().trim()
                        MmkvManager.encodeSettings(AppConfig.PREF_PROXY_DOMAIN_LIST, value)
                        updateDomainSummaries()
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
                true
            }
            findPreference<androidx.preference.Preference>("pref_domain_geo_files")?.setOnPreferenceClickListener {
                startActivity(android.content.Intent(requireContext(), UserAssetActivity::class.java))
                true
            }
            findPreference<androidx.preference.Preference>("pref_geo_update_now")?.setOnPreferenceClickListener { pref ->
                pref.isEnabled = false
                requireContext().toast(getString(R.string.toast_geo_updating))
                lifecycleScope.launch {
                    val res = withContext(Dispatchers.IO) {
                        com.kiktor.v2whitelist.handler.GeoAssetsAutoUpdater.updateNow(requireContext())
                    }
                    pref.isEnabled = true
                    updateGeoUpdateSummary()
                    val msg = if (res.failureCount == 0 && res.successCount > 0) {
                        getString(R.string.toast_geo_update_success)
                    } else {
                        getString(R.string.toast_geo_update_failed, res.failedAssets.joinToString(", "))
                    }
                    requireContext().toast(msg)
                }
                true
            }
            updateGeoUpdateSummary()

            mode?.setOnPreferenceChangeListener { pref, newValue ->
                val valueStr = newValue.toString()
                (pref as? ListPreference)?.let { lp ->
                    val idx = lp.findIndexOfValue(valueStr)
                    lp.summary = if (idx >= 0) lp.entries[idx] else valueStr
                }
                updateMode(valueStr)
                true
            }
            mode?.dialogLayoutResource = R.layout.preference_with_help_link

            // Управление кастомными подписками
            findPreference<androidx.preference.Preference>("pref_manage_custom_subs")?.setOnPreferenceClickListener {
                startActivity(android.content.Intent(requireContext(), CustomSubscriptionsActivity::class.java))
                true
            }

            // Внешнее управление (Tasker / MacroDroid)
            findPreference<androidx.preference.Preference>("pref_external_control_help")?.setOnPreferenceClickListener {
                val ctx = requireContext()
                val pkg = ctx.packageName
                val hasToken = com.kiktor.v2whitelist.handler.ExternalControlAuth.hasToken(ctx)
                val tokenStatus = if (hasToken) {
                    "Токен авторизации уже создан (при перевыпуске старые триггеры потребуют обновления)."
                } else {
                    "Токен ещё не создан. Создаётся автоматически при сохранении действия Tasker или кнопкой ниже."
                }
                val commandsText = buildString {
                    appendLine("Package: $pkg")
                    appendLine("Receiver: com.kiktor.v2whitelist.receiver.TaskerReceiver")
                    appendLine("Extra token key: ${AppConfig.EXTRA_EXTERNAL_TOKEN}")
                    appendLine()
                    appendLine("Actions:")
                    appendLine("• ${AppConfig.ACTION_EXTERNAL_CONNECT}")
                    appendLine("• ${AppConfig.ACTION_EXTERNAL_DISCONNECT}")
                    appendLine("• ${AppConfig.ACTION_EXTERNAL_TOGGLE}")
                    appendLine("• ${AppConfig.ACTION_EXTERNAL_SWITCH_SERVER}")
                    appendLine()
                    append(tokenStatus)
                }
                com.google.android.material.dialog.MaterialAlertDialogBuilder(ctx)
                    .setTitle(R.string.external_control_dialog_title)
                    .setMessage(commandsText)
                    .setPositiveButton(android.R.string.ok, null)
                    .setNegativeButton("Выпустить токен") { _, _ ->
                        val newToken = com.kiktor.v2whitelist.handler.ExternalControlAuth.issue(ctx)
                        val cm = ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                        cm?.setPrimaryClip(android.content.ClipData.newPlainText("v2whitelist_external_token", newToken))
                        ctx.toast(R.string.external_control_copied)
                    }
                    .setNeutralButton(R.string.external_control_copy_all) { _, _ ->
                        val cm = ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                        cm?.setPrimaryClip(android.content.ClipData.newPlainText("v2whitelist_intents", commandsText))
                        ctx.toast(R.string.external_control_copied)
                    }
                    .show()
                true
            }

            // Логи
            findPreference<androidx.preference.Preference>("pref_logcat")?.setOnPreferenceClickListener {
                startActivity(android.content.Intent(requireContext(), LogcatActivity::class.java))
                true
            }

            // Backup & Restore
            findPreference<androidx.preference.Preference>("pref_export_data")?.setOnPreferenceClickListener {
                val dateStr = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.getDefault()).format(java.util.Date())
                exportDataLauncher.launch("ProBel_Backup_$dateStr.json")
                true
            }
            findPreference<androidx.preference.Preference>("pref_import_data")?.setOnPreferenceClickListener {
                importDataLauncher.launch(arrayOf("application/json", "application/zip", "application/octet-stream", "*/*"))
                true
            }
        }

        private fun initPreferenceSummaries() {
            fun updateSummary(pref: androidx.preference.Preference) {
                when (pref) {
                    is EditTextPreference -> {
                        when (pref.key) {
                            AppConfig.PREF_PROFILE_SPEED_CHECK_BYTES -> {
                                fun formatBytes(raw: String?): String {
                                    val bytes = raw?.toLongOrNull() ?: 2_000_000L
                                    val formattedNum = String.format(java.util.Locale.getDefault(), "%,d", bytes).replace(',', ' ')
                                    val formattedMb = String.format(java.util.Locale.US, "%.1f", bytes / 1_000_000.0)
                                    return getString(R.string.pref_speed_bytes_summary, formattedNum, formattedMb)
                                }
                                pref.summary = formatBytes(pref.text)
                                pref.setOnPreferenceChangeListener { p, newValue ->
                                    val raw = newValue as? String
                                    val bytes = raw?.toLongOrNull()
                                    if (bytes == null || bytes < 10_000L) {
                                        requireContext().toast(getString(R.string.toast_invalid_value))
                                        false
                                    } else {
                                        p.summary = formatBytes(raw)
                                        true
                                    }
                                }
                            }
                            AppConfig.PREF_PROFILE_SPEED_CHECK_TIMEOUT -> {
                                fun formatTimeout(raw: String?): String {
                                    val ms = raw?.toLongOrNull() ?: 3000L
                                    val formattedNum = String.format(java.util.Locale.getDefault(), "%,d", ms).replace(',', ' ')
                                    val formattedSec = String.format(java.util.Locale.US, "%.1f", ms / 1000.0)
                                    return getString(R.string.pref_speed_timeout_summary, formattedNum, formattedSec)
                                }
                                pref.summary = formatTimeout(pref.text)
                                pref.setOnPreferenceChangeListener { p, newValue ->
                                    val raw = newValue as? String
                                    val ms = raw?.toLongOrNull()
                                    if (ms == null || ms < 500L) {
                                        requireContext().toast(getString(R.string.toast_invalid_value))
                                        false
                                    } else {
                                        p.summary = formatTimeout(raw)
                                        true
                                    }
                                }
                            }
                            AppConfig.PREF_VIP_CACHE_LIMIT -> {
                                fun formatVipLimit(raw: String?): String {
                                    val limit = raw?.toIntOrNull() ?: 5
                                    return getString(R.string.pref_vip_cache_limit_summary, limit)
                                }
                                pref.summary = formatVipLimit(pref.text)
                                pref.setOnPreferenceChangeListener { p, newValue ->
                                    val raw = newValue as? String
                                    val limit = raw?.toIntOrNull()
                                    if (limit == null || limit <= 0 || limit > 100) {
                                        requireContext().toast(getString(R.string.toast_invalid_value))
                                        false
                                    } else {
                                        p.summary = formatVipLimit(raw)
                                        true
                                    }
                                }
                            }
                            "pref_chunk_size" -> {
                                val size = pref.text?.toIntOrNull() ?: 20
                                pref.summary = getString(R.string.pref_chunk_size_summary, size)
                                pref.setOnPreferenceChangeListener { p, newValue ->
                                    val raw = newValue as? String
                                    val s = raw?.toIntOrNull()
                                    if (s == null || s <= 0 || s > 500) {
                                        requireContext().toast(getString(R.string.toast_invalid_value))
                                        false
                                    } else {
                                        p.summary = getString(R.string.pref_chunk_size_summary, s)
                                        true
                                    }
                                }
                            }
                            "pref_v2w_core_concurrency" -> {
                                val conc = pref.text?.toIntOrNull() ?: 35
                                pref.summary = getString(R.string.pref_concurrency_summary, conc)
                                pref.setOnPreferenceChangeListener { p, newValue ->
                                    val raw = newValue as? String
                                    val c = raw?.toIntOrNull()
                                    if (c == null || c <= 0 || c > 200) {
                                        requireContext().toast(getString(R.string.toast_invalid_value))
                                        false
                                    } else {
                                        p.summary = getString(R.string.pref_concurrency_summary, c)
                                        true
                                    }
                                }
                            }
                            "pref_v2w_tcp_concurrency" -> {
                                val conc = pref.text?.toIntOrNull() ?: 100
                                pref.summary = getString(R.string.pref_concurrency_summary, conc)
                                pref.setOnPreferenceChangeListener { p, newValue ->
                                    val raw = newValue as? String
                                    val c = raw?.toIntOrNull()
                                    if (c == null || c <= 0 || c > 200) {
                                        requireContext().toast(getString(R.string.toast_invalid_value))
                                        false
                                    } else {
                                        p.summary = getString(R.string.pref_concurrency_summary, c)
                                        true
                                    }
                                }
                            }
                            AppConfig.PREF_TOKEN_GITHUB,
                            AppConfig.PREF_TOKEN_GITLAB,
                            AppConfig.PREF_TOKEN_CODEBERG -> {
                                val mask = { value: String? ->
                                    if (value.isNullOrBlank()) getString(R.string.summary_pref_token_unset)
                                    else "••••"
                                }
                                pref.summary = mask(pref.text)
                                pref.setOnBindEditTextListener { editText ->
                                    editText.inputType = android.text.InputType.TYPE_CLASS_TEXT or
                                        android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
                                }
                                pref.setOnPreferenceChangeListener { p, newValue ->
                                    val cleaned = (newValue as? String)?.trim().orEmpty()
                                    p.summary = mask(cleaned)
                                    true
                                }
                            }
                            else -> {
                                pref.summary = pref.text.orEmpty()
                                pref.setOnPreferenceChangeListener { p, newValue ->
                                    p.summary = (newValue as? String).orEmpty()
                                    true
                                }
                            }
                        }
                    }

                    is ListPreference -> {
                        pref.summary = pref.entry ?: ""
                        pref.setOnPreferenceChangeListener { p, newValue ->
                            val lp = p as ListPreference
                            val idx = lp.findIndexOfValue(newValue as? String)
                            lp.summary = (if (idx >= 0) lp.entries[idx] else newValue) as CharSequence?
                            true
                        }
                    }

                    is CheckBoxPreference, is androidx.preference.SwitchPreferenceCompat -> {
                    }
                }
            }

            fun traverse(group: androidx.preference.PreferenceGroup) {
                for (i in 0 until group.preferenceCount) {
                    when (val p = group.getPreference(i)) {
                        is androidx.preference.PreferenceGroup -> traverse(p)
                        else -> updateSummary(p)
                    }
                }
            }

            preferenceScreen?.let { traverse(it) }
        }

        override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
            super.onViewCreated(view, savedInstanceState)
            val scrollTarget = arguments?.getString(ARG_SCROLL_TO_KEY)
            if (!scrollTarget.isNullOrBlank()) {
                arguments?.remove(ARG_SCROLL_TO_KEY)
                scrollToKey(scrollTarget)
            }
        }

        fun scrollToKey(key: String) {
            view?.post {
                runCatching { scrollToPreference(key) }
            }
        }

        override fun onStart() {
            super.onStart()

            // Initialize mode-dependent UI states
            updateMode(MmkvManager.decodeSettingsString(AppConfig.PREF_MODE, VPN))

            // Initialize mux-dependent UI states
            updateMux(MmkvManager.decodeSettingsBool(AppConfig.PREF_MUX_ENABLED, false))

            // Initialize fragment-dependent UI states
            updateFragment(MmkvManager.decodeSettingsBool(AppConfig.PREF_FRAGMENT_ENABLED, false))

            // Initialize auto-update interval state
            autoUpdateInterval?.isEnabled = MmkvManager.decodeSettingsBool(AppConfig.SUBSCRIPTION_AUTO_UPDATE, true)

            // Initialize Yandex update preferences state
            val onlyViaVpn = com.kiktor.v2whitelist.handler.NetworkControlManager.getPolicy().subRoutePolicy ==
                com.kiktor.v2whitelist.core.model.network.ServiceRoutePolicy.VPN_ONLY
            updateYandexUpdatePreferences(onlyViaVpn)

            // Update domain split tunneling summaries
            updateDomainSummaries()

            // Отключаем проверку сервисов при активном конечном узле
            val isExitNodeActive = MmkvManager.decodeSettingsBool(AppConfig.PREF_CUSTOM_ENDPOINT_ENABLED, false) &&
                !MmkvManager.decodeSettingsString(AppConfig.PREF_CUSTOM_ENDPOINT_URL).isNullOrBlank()
            findPreference<CheckBoxPreference>(AppConfig.PREF_SERVICE_CHECK_ENABLED)?.isEnabled = !isExitNodeActive
        }

        private fun updateDomainSummaries() {
            val proxyDomains = MmkvManager.decodeSettingsString(AppConfig.PREF_PROXY_DOMAIN_LIST).orEmpty()
            val directDomains = MmkvManager.decodeSettingsString(AppConfig.PREF_DIRECT_DOMAIN_LIST).orEmpty()

            val proxyCount = proxyDomains.split(Regex("[,\\r\\n]+")).map { it.trim() }.filter { it.isNotEmpty() }.size
            val directCount = directDomains.split(Regex("[,\\r\\n]+")).map { it.trim() }.filter { it.isNotEmpty() }.size

            findPreference<androidx.preference.Preference>("pref_proxy_domain_list_settings")?.summary =
                if (proxyCount > 0) "Настроено доменов: $proxyCount"
                else getString(R.string.summary_pref_proxy_domain_list_settings)

            findPreference<androidx.preference.Preference>("pref_domain_split_tunneling_settings")?.summary =
                if (directCount > 0) "Настроено доменов: $directCount"
                else getString(R.string.summary_pref_domain_split_tunneling_settings)
        }

        private fun updateYandexUpdatePreferences(onlyViaVpn: Boolean) {
            val yandexCheck = findPreference<CheckBoxPreference>(AppConfig.PREF_UPDATE_VIA_YANDEX_ON_BS)
            val testYandex = findPreference<androidx.preference.Preference>("pref_test_update_via_yandex")
            val clearYandexCookies = findPreference<androidx.preference.Preference>("pref_clear_yandex_cookies")

            yandexCheck?.isEnabled = !onlyViaVpn
            testYandex?.isEnabled = !onlyViaVpn
            clearYandexCookies?.isEnabled = !onlyViaVpn
        }

        private fun updateMode(value: String?) {
            val vpn = value == VPN
            localDns?.isEnabled = vpn
            fakeDns?.isEnabled = vpn
            appendHttpProxy?.isEnabled = vpn
//            localDnsPort?.isEnabled = vpn
            vpnDns?.isEnabled = vpn
            vpnBypassLan?.isEnabled = vpn
            vpnInterfaceAddress?.isEnabled = vpn
            vpnMtu?.isEnabled = vpn
            if (vpn) {
                updateLocalDns(
                    MmkvManager.decodeSettingsBool(
                        AppConfig.PREF_LOCAL_DNS_ENABLED,
                        false
                    )
                )
            }
        }

        private fun updateLocalDns(enabled: Boolean) {
            fakeDns?.isEnabled = enabled
//            localDnsPort?.isEnabled = enabled
            vpnDns?.isEnabled = !enabled
        }

        private fun updateMux(enabled: Boolean) {
            muxConcurrency?.isEnabled = enabled
            muxXudpConcurrency?.isEnabled = enabled
            muxXudpQuic?.isEnabled = enabled
            if (enabled) {
                updateMuxConcurrency(MmkvManager.decodeSettingsString(AppConfig.PREF_MUX_CONCURRENCY, "8"))
                updateMuxXudpConcurrency(MmkvManager.decodeSettingsString(AppConfig.PREF_MUX_XUDP_CONCURRENCY, "8"))
            }
        }

        private fun updateMuxConcurrency(value: String?) {
            val concurrency = value?.toIntOrNull() ?: 8
            muxConcurrency?.summary = concurrency.toString()
        }


        private fun updateMuxXudpConcurrency(value: String?) {
            if (value == null) {
                muxXudpQuic?.isEnabled = true
            } else {
                val concurrency = value.toIntOrNull() ?: 8
                muxXudpConcurrency?.summary = concurrency.toString()
                muxXudpQuic?.isEnabled = concurrency >= 0
            }
        }

        private fun updateFragment(enabled: Boolean) {
            fragmentPackets?.isEnabled = enabled
            fragmentLength?.isEnabled = enabled
            fragmentInterval?.isEnabled = enabled
        }

        private fun showDeviceHwidDialog() {
            val hwid = MmkvManager.getOrCreateDeviceHwid()
            android.app.AlertDialog.Builder(requireContext())
                .setTitle(R.string.title_pref_device_hwid)
                .setMessage(hwid)
                .setPositiveButton(R.string.hwid_copy) { _, _ ->
                    Utils.setClipboard(requireContext(), hwid)
                    requireContext().toast(getString(R.string.hwid_copied))
                }
                .setNeutralButton(R.string.hwid_regenerate) { _, _ ->
                    android.app.AlertDialog.Builder(requireContext())
                        .setTitle(R.string.hwid_regenerate_confirm_title)
                        .setMessage(R.string.hwid_regenerate_confirm_msg)
                        .setPositiveButton(R.string.hwid_regenerate) { _, _ ->
                            MmkvManager.regenerateDeviceHwid()
                            requireContext().toast(getString(R.string.hwid_regenerated))
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                }
                .setNegativeButton(android.R.string.ok, null)
                .show()
        }

        private fun showServerSelectionDialog(servers: List<ProfileItem>, onSelected: (ProfileItem) -> Unit) {
            val names = servers.map { CustomEndpointManager.getDisplayName(it) }.toTypedArray()
            val currentUrl = MmkvManager.decodeSettingsString(AppConfig.PREF_CUSTOM_ENDPOINT_URL)
            var selectedIndex = -1
            if (!currentUrl.isNullOrBlank()) {
                val currentProfile = AngConfigManager.identifyConfigType(currentUrl)
                if (currentProfile != null) {
                    selectedIndex = servers.indexOfFirst { 
                        it.remarks == currentProfile.remarks && it.server == currentProfile.server && it.serverPort == currentProfile.serverPort 
                    }
                }
            }

            android.app.AlertDialog.Builder(requireContext())
                .setTitle(getString(R.string.title_pref_custom_endpoint_select_server))
                .setSingleChoiceItems(names, selectedIndex) { dialog, which ->
                    dialog.dismiss()
                    if (which in servers.indices) {
                        onSelected(servers[which])
                    }
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }

    fun onModeHelpClicked(view: View) {
        Utils.openUri(this, AppConfig.APP_WIKI_MODE)
    }
}
