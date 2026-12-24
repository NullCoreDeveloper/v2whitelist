package com.kiktor.v2whitelist.ui

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.widget.TextView
import android.widget.EditText
import android.widget.ImageView
import androidx.appcompat.app.AlertDialog
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.kiktor.v2whitelist.helper.LegacySubBackupRecovery
import com.kiktor.v2whitelist.helper.SimpleItemTouchHelperCallback
import com.kiktor.v2whitelist.AppConfig
import com.kiktor.v2whitelist.R
import com.kiktor.v2whitelist.core.subscription.defaults.SubscriptionDeduplicator
import com.kiktor.v2whitelist.core.subscription.model.CustomSubData
import com.kiktor.v2whitelist.extension.toast
import com.kiktor.v2whitelist.handler.MmkvManager
import com.kiktor.v2whitelist.handler.SmartConnectManager
import com.kiktor.v2whitelist.handler.SubscriptionHelper
import com.kiktor.v2whitelist.util.JsonUtil
import com.kiktor.v2whitelist.util.MessageUtil
import com.kiktor.v2whitelist.util.Utils
import com.kiktor.v2whitelist.dto.SubscriptionItem
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class CustomSubscriptionsActivity : BaseActivity() {

    private lateinit var tvEmpty: TextView
    private lateinit var rvSubscriptions: RecyclerView
    private lateinit var adapter: CustomSubscriptionAdapter
    private lateinit var tvCatalogMeta: TextView
    private lateinit var tvCatalogStatus: TextView
    private lateinit var btnSyncCatalog: com.google.android.material.button.MaterialButton

    private var customSubs = mutableListOf<CustomSubItem>()
    private var displayedSubs = mutableListOf<CustomSubItem>()
    private var searchQuery: String = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentViewWithToolbar(R.layout.activity_custom_subscriptions, showHomeAsUp = true, title = getString(R.string.title_custom_subscriptions))

        tvEmpty = findViewById(R.id.tv_empty)
        rvSubscriptions = findViewById(R.id.rv_subscriptions)
        tvCatalogMeta = findViewById(R.id.tv_catalog_meta)
        tvCatalogStatus = findViewById(R.id.tv_catalog_status)
        btnSyncCatalog = findViewById(R.id.btn_sync_catalog)

        setupAddButton()
        refreshCatalogMetaUi()
        setupCatalogSyncButton()
        loadCustomSubs()
        setupRecyclerView()
    }

    override fun onCreateOptionsMenu(menu: android.view.Menu): Boolean {
        menuInflater.inflate(R.menu.menu_search, menu)
        val searchItem = menu.findItem(R.id.search_view)
        val searchView = searchItem?.actionView as? androidx.appcompat.widget.SearchView
        searchView?.queryHint = getString(R.string.search_subs_hint)
        searchView?.setOnQueryTextListener(object : androidx.appcompat.widget.SearchView.OnQueryTextListener {
            override fun onQueryTextSubmit(query: String?): Boolean = false

            override fun onQueryTextChange(newText: String?): Boolean {
                searchQuery = newText.orEmpty()
                applySearchFilter()
                return true
            }
        })
        return super.onCreateOptionsMenu(menu)
    }

    private fun applySearchFilter() {
        val q = searchQuery.trim().lowercase()
        displayedSubs.clear()
        if (q.isEmpty()) {
            displayedSubs.addAll(customSubs)
        } else {
            displayedSubs.addAll(
                customSubs.filter {
                    it.name.lowercase().contains(q) || it.url.lowercase().contains(q)
                }
            )
        }
        adapter.notifyDataSetChanged()
        updateEmptyState()
    }

    private fun setupAddButton() {
        findViewById<View>(R.id.btn_add_sub).setOnClickListener {
            showAddDialog()
        }
    }

    private fun refreshCatalogMetaUi() {
        val version = SubscriptionHelper.getRemoteDefaultsManifestUpdatedAt()
        val lastSyncMs = SubscriptionHelper.getRemoteDefaultsLastSyncMs()
        val syncedText = if (lastSyncMs > 0L) {
            java.text.SimpleDateFormat("dd.MM.yyyy HH:mm", java.util.Locale.getDefault())
                .format(java.util.Date(lastSyncMs))
        } else {
            getString(R.string.sub_catalog_never_synced)
        }
        tvCatalogMeta.text = when {
            version.isNotBlank() && lastSyncMs > 0L ->
                "${getString(R.string.sub_catalog_version_prefix)} $version · ${getString(R.string.sub_catalog_synced_prefix)} $syncedText"
            version.isNotBlank() ->
                "${getString(R.string.sub_catalog_version_prefix)} $version · $syncedText"
            lastSyncMs > 0L ->
                "${getString(R.string.sub_catalog_synced_prefix)} $syncedText"
            else ->
                getString(R.string.sub_catalog_never_synced)
        }
    }

    private fun setupCatalogSyncButton() {
        btnSyncCatalog.setOnClickListener {
            lifecycleScope.launch {
                btnSyncCatalog.isEnabled = false
                btnSyncCatalog.setText(R.string.sub_catalog_refreshing_btn)
                tvCatalogStatus.visibility = View.GONE
                try {
                    val outcome = SubscriptionHelper.syncRemoteDefaultsWithOutcome(
                        this@CustomSubscriptionsActivity,
                        force = true
                    )
                    refreshCatalogMetaUi()
                    if (outcome.status == com.kiktor.v2whitelist.core.subscription.defaults.RemoteDefaultsSyncStatus.UPDATED) {
                        loadCustomSubs()
                        applySearchFilter()
                    }
                    val (statusText, isError) = when (outcome.status) {
                        com.kiktor.v2whitelist.core.subscription.defaults.RemoteDefaultsSyncStatus.UPDATED ->
                            getString(
                                R.string.sub_catalog_updated_fmt,
                                outcome.addedCount,
                                outcome.removedCount,
                                outcome.updatedCount
                            ) to false
                        com.kiktor.v2whitelist.core.subscription.defaults.RemoteDefaultsSyncStatus.UP_TO_DATE ->
                            getString(R.string.sub_catalog_up_to_date) to false
                        com.kiktor.v2whitelist.core.subscription.defaults.RemoteDefaultsSyncStatus.BLOCKED_BY_POLICY ->
                            getString(R.string.sub_catalog_blocked_by_policy) to true
                        com.kiktor.v2whitelist.core.subscription.defaults.RemoteDefaultsSyncStatus.ERROR ->
                            getString(R.string.sub_catalog_sync_failed) to true
                    }
                    tvCatalogStatus.text = statusText
                    tvCatalogStatus.setTextColor(
                        com.google.android.material.color.MaterialColors.getColor(
                            tvCatalogStatus,
                            if (isError) androidx.appcompat.R.attr.colorError else androidx.appcompat.R.attr.colorPrimary
                        )
                    )
                    tvCatalogStatus.visibility = View.VISIBLE
                } finally {
                    btnSyncCatalog.isEnabled = true
                    btnSyncCatalog.setText(R.string.sub_catalog_refresh_btn)
                }
            }
        }
    }

    private fun showAddDialog(existingItem: CustomSubItem? = null) {
        val dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_add_subscription, null)
        val etName = dialogView.findViewById<EditText>(R.id.et_sub_name)
        val etUrl = dialogView.findViewById<EditText>(R.id.et_sub_url)
        val etFilter = dialogView.findViewById<EditText>(R.id.et_sub_filter)
        val etGroupRegex = dialogView.findViewById<EditText>(R.id.et_sub_group_regex)
        val etSharePercent = dialogView.findViewById<EditText>(R.id.et_sub_share_percent)
        val cbWhitelist = dialogView.findViewById<com.google.android.material.checkbox.MaterialCheckBox>(R.id.cb_scenario_whitelist)
        val cbBlacklist = dialogView.findViewById<com.google.android.material.checkbox.MaterialCheckBox>(R.id.cb_scenario_blacklist)
        val cbSendHwid = dialogView.findViewById<com.google.android.material.checkbox.MaterialCheckBox>(R.id.cb_send_hwid)

        if (existingItem != null) {
            etName.setText(existingItem.name)
            etUrl.setText(existingItem.url)
            etFilter.setText(existingItem.filter)
            etGroupRegex.setText(existingItem.groupRegex)
            etSharePercent.setText(existingItem.sharePercent?.toString() ?: "")
            cbSendHwid.isChecked = existingItem.sendHwid

            val rawScenarios = if (existingItem.targetScenarios.isNotEmpty()) {
                existingItem.targetScenarios
            } else {
                val defaultMatch = com.kiktor.v2whitelist.handler.DefaultSubscriptions.PREPOPULATED_SUBS.find { it.id == existingItem.id }
                defaultMatch?.targetScenarios ?: emptyList()
            }
            val scenarios = com.kiktor.v2whitelist.core.subscription.model.CustomSubData.normalizeScenarios(rawScenarios)
            cbWhitelist.isChecked = scenarios.contains(com.kiktor.v2whitelist.handler.SubscriptionHelper.SCENARIO_WHITELIST)
            cbBlacklist.isChecked = scenarios.contains(com.kiktor.v2whitelist.handler.SubscriptionHelper.SCENARIO_BLACKLIST)
        } else {
            // Для новых подписок по умолчанию отмечаем БС и ЧС
            cbWhitelist.isChecked = true
            cbBlacklist.isChecked = true
            cbSendHwid.isChecked = false
        }

        val builder = AlertDialog.Builder(this)
            .setTitle(R.string.custom_sub_add)
            .setView(dialogView)
            
        if (existingItem != null) {
            builder.setNeutralButton(R.string.btn_label_share) { _, _ ->
                val sharedSub = com.kiktor.v2whitelist.handler.DeepLinkManager.SharedSubscription(
                    name = existingItem.name,
                    url = existingItem.url,
                    filter = existingItem.filter,
                    groupRegex = existingItem.groupRegex,
                    targetScenarios = existingItem.targetScenarios
                )
                val base64 = com.kiktor.v2whitelist.handler.DeepLinkManager.encodeToDeepLinkData(sharedSub)
                val link = "${com.kiktor.v2whitelist.handler.DeepLinkManager.SCHEME_SUB}://?data=$base64"
                
                // Show QR and Link
                com.kiktor.v2whitelist.util.Utils.setClipboard(this, link)
                toast(R.string.toast_link_copied)
                
                // Optionally we could show a QR code dialog, but for now we copy to clipboard.
                val qrBitmap = com.kiktor.v2whitelist.util.QRCodeDecoder.createQRCode(link)
                if (qrBitmap != null) {
                    val iv = ImageView(this).apply {
                        setImageBitmap(qrBitmap)
                        setPadding(32, 32, 32, 32)
                    }
                    AlertDialog.Builder(this)
                        .setTitle(R.string.title_sub_qr_code)
                        .setView(iv)
                        .setPositiveButton(android.R.string.ok, null)
                        .show()
                }
            }
        }

        builder.setPositiveButton(android.R.string.ok) { _, _ ->
                val name = etName.text.toString().trim()
                val url = etUrl.text.toString().trim()
                val filter = etFilter.text.toString().trim()
                val groupRegex = etGroupRegex.text.toString().trim()
                val sharePercentStr = etSharePercent.text.toString().trim()
                val sharePercent = if (sharePercentStr.isNotEmpty()) sharePercentStr.toIntOrNull() else null
                val sendHwid = cbSendHwid.isChecked

                val selectedScenarios = mutableListOf<String>()
                if (cbWhitelist.isChecked) selectedScenarios.add(com.kiktor.v2whitelist.handler.SubscriptionHelper.SCENARIO_WHITELIST)
                if (cbBlacklist.isChecked) selectedScenarios.add(com.kiktor.v2whitelist.handler.SubscriptionHelper.SCENARIO_BLACKLIST)

                if (name.isEmpty()) {
                    toast(R.string.sub_setting_remarks)
                    return@setPositiveButton
                }
                if (url.isEmpty() || !Utils.isValidUrl(url)) {
                    toast(R.string.toast_invalid_url)
                    return@setPositiveButton
                }

                if (existingItem != null) {
                    val newScenariosNorm = com.kiktor.v2whitelist.core.subscription.model.CustomSubData.normalizeScenarios(selectedScenarios)
                    val oldScenariosNorm = com.kiktor.v2whitelist.core.subscription.model.CustomSubData.normalizeScenarios(existingItem.targetScenarios)
                    val editedFieldsChanged = existingItem.name.trim() != name ||
                        existingItem.url.trim() != url ||
                        existingItem.filter.trim() != filter ||
                        existingItem.groupRegex.trim() != groupRegex ||
                        existingItem.sharePercent != sharePercent ||
                        existingItem.sendHwid != sendHwid ||
                        oldScenariosNorm != newScenariosNorm

                    existingItem.name = name
                    existingItem.url = url
                    existingItem.filter = filter
                    existingItem.groupRegex = groupRegex
                    existingItem.sharePercent = sharePercent
                    existingItem.sendHwid = sendHwid
                    existingItem.targetScenarios = selectedScenarios
                    existingItem.lastUpdateFailed = false
                    if (editedFieldsChanged && existingItem.id.startsWith("def_")) {
                        existingItem.userModified = true
                    }
                    val allSubs = MmkvManager.decodeSubscriptions()
                    allSubs.find { it.guid == "custom_sub_${existingItem.id}" }?.let {
                        it.subscription.remarks = name
                        it.subscription.url = url
                        it.subscription.filter = filter
                        it.subscription.sharePercent = sharePercent
                        it.subscription.sendHwid = sendHwid
                        it.subscription.lastUpdateFailed = false
                        MmkvManager.encodeSubscription(it.guid, it.subscription)
                    }
                    adapter.notifyDataSetChanged()
                } else {
                    val duplicate = customSubs.firstOrNull { SubscriptionDeduplicator.urlsOverlap(it.url, url) }
                    if (duplicate != null) {
                        showDuplicateSubDialog(
                            duplicate = duplicate,
                            name = name,
                            url = url,
                            filter = filter,
                            groupRegex = groupRegex,
                            sharePercent = sharePercent,
                            selectedScenarios = selectedScenarios,
                            sendHwid = sendHwid
                        )
                        return@setPositiveButton
                    }
                    val sub = CustomSubItem(
                        id = System.currentTimeMillis().toString(),
                        name = name,
                        url = url,
                        filter = filter,
                        groupRegex = groupRegex,
                        enabled = true,
                        sharePercent = sharePercent,
                        targetScenarios = selectedScenarios,
                        sendHwid = sendHwid
                    )
                    customSubs.add(sub)
                    adapter.notifyItemInserted(customSubs.size - 1)
                    toast(R.string.custom_sub_added)
                }

                saveCustomSubs()
                applySearchFilter()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showDuplicateSubDialog(
        duplicate: CustomSubItem,
        name: String,
        url: String,
        filter: String,
        groupRegex: String,
        sharePercent: Int?,
        selectedScenarios: List<String>,
        sendHwid: Boolean
    ) {
        AlertDialog.Builder(this)
            .setTitle(R.string.custom_sub_duplicate_title)
            .setMessage(getString(R.string.custom_sub_duplicate_msg, duplicate.name))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.custom_sub_duplicate_merge) { _, _ ->
                val merged = SubscriptionDeduplicator.mergeIntoExisting(
                    existing = CustomSubData(
                        id = duplicate.id,
                        name = duplicate.name,
                        url = duplicate.url,
                        filter = duplicate.filter,
                        groupRegex = duplicate.groupRegex,
                        enabled = duplicate.enabled,
                        lastUpdated = duplicate.lastUpdated,
                        sharePercent = duplicate.sharePercent,
                        lastUpdateFailed = duplicate.lastUpdateFailed,
                        targetScenarios = duplicate.targetScenarios,
                        userModified = duplicate.userModified,
                        sendHwid = duplicate.sendHwid || sendHwid
                    ),
                    incomingName = name,
                    incomingUrl = url,
                    incomingFilter = filter,
                    incomingGroupRegex = groupRegex,
                    incomingSharePercent = sharePercent,
                    incomingScenarios = selectedScenarios
                )
                duplicate.name = merged.name
                duplicate.url = merged.url
                duplicate.filter = merged.filter
                duplicate.groupRegex = merged.groupRegex
                duplicate.sharePercent = merged.sharePercent
                duplicate.enabled = merged.enabled
                duplicate.lastUpdateFailed = merged.lastUpdateFailed
                duplicate.targetScenarios = merged.targetScenarios
                duplicate.userModified = merged.userModified
                duplicate.sendHwid = merged.sendHwid

                val allSubs = MmkvManager.decodeSubscriptions()
                allSubs.find { it.guid == "custom_sub_${duplicate.id}" || it.guid == duplicate.id }?.let { cache ->
                    cache.subscription.remarks = duplicate.name
                    cache.subscription.url = duplicate.url
                    cache.subscription.filter = duplicate.filter
                    cache.subscription.sharePercent = duplicate.sharePercent
                    cache.subscription.sendHwid = duplicate.sendHwid
                    cache.subscription.enabled = true
                    cache.subscription.lastUpdateFailed = false
                    MmkvManager.encodeSubscription(cache.guid, cache.subscription)
                }

                val idx = customSubs.indexOf(duplicate)
                if (idx >= 0) adapter.notifyItemChanged(idx) else adapter.notifyDataSetChanged()
                saveCustomSubs()
                applySearchFilter()
                toast(R.string.custom_sub_merged)
            }
            .show()
    }

    private fun loadCustomSubs() {
        val json = MmkvManager.decodeSettingsString(AppConfig.PREF_CUSTOM_SUB_URLS)
        if (!json.isNullOrEmpty()) {
            try {
                val parsed = LegacySubBackupRecovery.parseCustomSubArray(json)
                customSubs = parsed.items.map { data ->
                    CustomSubItem(
                        id = data.id,
                        name = data.name,
                        url = data.url,
                        filter = data.filter,
                        groupRegex = data.groupRegex,
                        enabled = data.enabled,
                        lastUpdated = data.lastUpdated,
                        sharePercent = data.sharePercent,
                        lastUpdateFailed = data.lastUpdateFailed,
                        targetScenarios = data.targetScenarios,
                        userModified = data.userModified,
                        sendHwid = data.sendHwid
                    )
                }.toMutableList()
                var needsSave = parsed.modifiedOrSanitized

                // Обогащаем данными о последнем обновлении и сценариях
                val allSubs = MmkvManager.decodeSubscriptions()
                customSubs.forEach { sub ->
                    val realSub = allSubs.find { it.guid == "custom_sub_${sub.id}" || it.guid == sub.id }
                    if (!sub.enabled) {
                        if (sub.lastUpdated != 0L || sub.lastUpdateFailed) {
                            sub.lastUpdated = 0L
                            sub.lastUpdateFailed = false
                            needsSave = true
                        }
                        if (realSub != null && (realSub.subscription.lastUpdated != 0L || realSub.subscription.enabled)) {
                            realSub.subscription.lastUpdated = 0L
                            realSub.subscription.enabled = false
                            realSub.subscription.lastUpdateFailed = false
                            MmkvManager.encodeSubscription(realSub.guid, realSub.subscription)
                        }
                    } else {
                        sub.lastUpdated = realSub?.subscription?.lastUpdated ?: sub.lastUpdated
                        sub.lastUpdateFailed = (realSub?.subscription?.lastUpdateFailed ?: sub.lastUpdateFailed) && sub.enabled
                    }

                    if (sub.targetScenarios.isEmpty()) {
                        val defaultMatch = com.kiktor.v2whitelist.handler.DefaultSubscriptions.PREPOPULATED_SUBS.find { it.id == sub.id }
                        if (defaultMatch != null && defaultMatch.targetScenarios.isNotEmpty()) {
                            sub.targetScenarios = defaultMatch.targetScenarios
                            needsSave = true
                        }
                    }
                }

                // Авто-очистка призрачных подписок (удаленных до фикса бага или битых без URL)
                allSubs.forEach { sub ->
                    if (sub.guid.startsWith("custom_sub_")) {
                        val id = sub.guid.removePrefix("custom_sub_")
                        if (customSubs.none { it.id == id } || sub.subscription.url.isBlank()) {
                            MmkvManager.removeSubscription(sub.guid)
                        }
                    }
                }

                if (needsSave) {
                    if (customSubs.isNotEmpty()) {
                        saveCustomSubs()
                    } else {
                        MmkvManager.removeSettings(AppConfig.PREF_CUSTOM_SUB_URLS)
                    }
                }
            } catch (e: Exception) {
                customSubs = mutableListOf()
            }
        }
    }

    private fun saveCustomSubs() {
        val json = JsonUtil.toJson(customSubs)
        MmkvManager.encodeSettings(AppConfig.PREF_CUSTOM_SUB_URLS, json)
    }

    private fun setupRecyclerView() {
        displayedSubs.clear()
        displayedSubs.addAll(customSubs)
        adapter = CustomSubscriptionAdapter(
            items = displayedSubs,
            onToggle = { position, isEnabled ->
                val target = displayedSubs.getOrNull(position) ?: return@CustomSubscriptionAdapter
                target.enabled = isEnabled
                val subId = target.id
                val guid = "custom_sub_$subId"
                val allSubs = MmkvManager.decodeSubscriptions()
                val matchingSubs = allSubs.filter { it.guid == guid || it.guid == subId }

                if (!isEnabled) {
                    target.lastUpdateFailed = false
                    target.lastUpdated = 0L
                    MmkvManager.removeServerViaSubid(guid)
                    MmkvManager.removeServerViaSubid(subId)
                    
                    for (realSub in matchingSubs) {
                        realSub.subscription.lastUpdated = 0L
                        realSub.subscription.enabled = false
                        realSub.subscription.lastUpdateFailed = false
                        MmkvManager.encodeSubscription(realSub.guid, realSub.subscription)
                        MmkvManager.removeServerViaSubid(realSub.guid)
                    }

                    val directSub = MmkvManager.decodeSubscription(guid)
                    if (directSub != null) {
                        directSub.lastUpdated = 0L
                        directSub.enabled = false
                        directSub.lastUpdateFailed = false
                        MmkvManager.encodeSubscription(guid, directSub)
                    }
                    
                    // Обновляем UI, чтобы сразу сбросить "Обновлено N минут назад"
                    rvSubscriptions.post {
                        adapter.notifyItemChanged(position)
                    }
                    // Оповещаем главный экран о перезагрузке списка серверов и обновлении времени
                    MessageUtil.sendMsg2UI(this, AppConfig.MSG_STATE_RELOAD_SERVER_LIST, "")
                } else {
                    for (realSub in matchingSubs) {
                        realSub.subscription.enabled = true
                        realSub.subscription.sendHwid = target.sendHwid
                        MmkvManager.encodeSubscription(realSub.guid, realSub.subscription)
                    }
                    if (matchingSubs.isEmpty()) {
                        val subItem = SubscriptionItem().apply {
                            remarks = target.name
                            url = target.url
                            filter = target.filter
                            sharePercent = target.sharePercent
                            sendHwid = target.sendHwid
                            enabled = true
                        }
                        MmkvManager.encodeSubscription(guid, subItem)
                    }
                }
                saveCustomSubs()
            },
            onDelete = { position ->
                val target = displayedSubs.getOrNull(position) ?: return@CustomSubscriptionAdapter
                val subId = target.id
                val subGuid = "custom_sub_$subId"
                com.kiktor.v2whitelist.handler.SubscriptionHelper.markSubRemoved(subId)
                MmkvManager.removeSubscription(subGuid)
                MmkvManager.removeServerViaSubid(subGuid)
                customSubs.remove(target)
                displayedSubs.removeAt(position)
                saveCustomSubs()
                adapter.notifyItemRemoved(position)
                updateEmptyState()
                toast(R.string.custom_sub_removed)
            },
            onEdit = { position ->
                val target = displayedSubs.getOrNull(position) ?: return@CustomSubscriptionAdapter
                showAddDialog(target)
            },
            onUpdate = { position ->
                updateSingleSubscription(position)
            },
            onMoveCompleted = {
                if (searchQuery.isBlank()) {
                    customSubs.clear()
                    customSubs.addAll(displayedSubs)
                    saveCustomSubs()
                }
            }
        )

        rvSubscriptions.layoutManager = LinearLayoutManager(this)
        rvSubscriptions.adapter = adapter
        
        val itemTouchHelper = ItemTouchHelper(
            SimpleItemTouchHelperCallback(
                mAdapter = adapter,
                isDragEnabledProvider = { searchQuery.isBlank() }
            )
        )
        itemTouchHelper.attachToRecyclerView(rvSubscriptions)
        
        updateEmptyState()
    }

    private fun updateSingleSubscription(position: Int) {
        if (position !in displayedSubs.indices) return
        val sub = displayedSubs[position]
        if (adapter.updatingIds.contains(sub.id)) return

        adapter.updatingIds.add(sub.id)
        adapter.notifyItemChanged(position)

        lifecycleScope.launch {
            val count = withContext(Dispatchers.IO) {
                try {
                    val subId = "custom_sub_${sub.id}"
                    val allSubscriptions = MmkvManager.decodeSubscriptions()
                    val existing = allSubscriptions.find { it.guid == subId || it.guid == sub.id }
                    val cache = if (existing != null) {
                        existing.subscription.remarks = sub.name
                        existing.subscription.url = sub.url
                        existing.subscription.filter = sub.filter
                        existing.subscription.sharePercent = sub.sharePercent
                        existing.subscription.sendHwid = sub.sendHwid
                        existing.subscription.enabled = true
                        MmkvManager.encodeSubscription(subId, existing.subscription)
                        existing
                    } else {
                        val subItem = SubscriptionItem().apply {
                            remarks = sub.name
                            url = sub.url
                            filter = sub.filter
                            sharePercent = sub.sharePercent
                            sendHwid = sub.sendHwid
                            enabled = true
                        }
                        MmkvManager.encodeSubscription(subId, subItem)
                        com.kiktor.v2whitelist.dto.SubscriptionCache(subId, subItem)
                    }

                    val appContext = applicationContext
                    val onlyViaVpn = MmkvManager.decodeSettingsBool(AppConfig.PREF_UPDATE_SUB_ONLY_VIA_VPN, false)
                    com.kiktor.v2whitelist.handler.SubscriptionHelper.withSubscriptionProxy(appContext, isStartup = false) { proxy ->
                        val isVpnActive = com.kiktor.v2whitelist.handler.NetworkManager.isVpnActive(appContext)
                        if (onlyViaVpn && !com.kiktor.v2whitelist.handler.SubscriptionHelper.canProceedOnlyViaVpn(
                                isVpnActive = isVpnActive,
                                socksPort = proxy.socksPort,
                                allowDirectViaSystemVpn = proxy.allowDirectViaSystemVpn
                            )
                        ) {
                            0
                        } else {
                            com.kiktor.v2whitelist.handler.AngConfigManager.updateConfigViaSub(
                                cache,
                                socksPort = proxy.socksPort,
                                sequential = false,
                                httpPort = proxy.httpPort,
                                allowDirectViaSystemVpn = proxy.allowDirectViaSystemVpn
                            )
                        }
                    }
                } catch (e: Exception) {
                    0
                }
            }

            adapter.updatingIds.remove(sub.id)
            val allSubs = MmkvManager.decodeSubscriptions()
            val realSub = allSubs.find { it.guid == "custom_sub_${sub.id}" || it.guid == sub.id }
            sub.lastUpdated = realSub?.subscription?.lastUpdated ?: System.currentTimeMillis()
            sub.lastUpdateFailed = realSub?.subscription?.lastUpdateFailed ?: (count == 0)
            saveCustomSubs()
            adapter.notifyItemChanged(position)

            MessageUtil.sendMsg2UI(this@CustomSubscriptionsActivity, AppConfig.MSG_STATE_RELOAD_SERVER_LIST, "")
            val hwidErr = com.kiktor.v2whitelist.handler.AngConfigManager.consumeLastHwidError(sub.id)
            if (hwidErr != null) {
                val msgRes = when (hwidErr) {
                    com.kiktor.v2whitelist.core.subscription.network.HwidResponseError.MAX_DEVICES_REACHED ->
                        R.string.hwid_error_max_devices
                    com.kiktor.v2whitelist.core.subscription.network.HwidResponseError.NOT_SUPPORTED ->
                        R.string.hwid_error_not_supported
                }
                toast(msgRes)
            } else if (count > 0) {
                toast(getString(R.string.personal_sub_single_updated, sub.name, count))
            } else {
                toast(R.string.sub_update_failed)
            }
        }
    }

    private fun updateEmptyState() {
        if (displayedSubs.isEmpty()) {
            tvEmpty.text = if (customSubs.isEmpty()) getString(R.string.custom_sub_empty) else getString(R.string.search_no_matches)
            tvEmpty.visibility = View.VISIBLE
            rvSubscriptions.visibility = View.GONE
        } else {
            tvEmpty.visibility = View.GONE
            rvSubscriptions.visibility = View.VISIBLE
        }
    }

    data class CustomSubItem(
        val id: String,
        var name: String,
        var url: String,
        var filter: String = "",
        var groupRegex: String = "",
        var enabled: Boolean = true,
        var lastUpdated: Long = 0L,
        var sharePercent: Int? = null,
        var lastUpdateFailed: Boolean = false,
        var targetScenarios: List<String> = emptyList(),
        var userModified: Boolean = false,
        var sendHwid: Boolean = false
    )
}
