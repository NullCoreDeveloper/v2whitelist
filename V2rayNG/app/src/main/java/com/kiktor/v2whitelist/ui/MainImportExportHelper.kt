package com.kiktor.v2whitelist.ui

import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.kiktor.v2whitelist.AppConfig
import com.kiktor.v2whitelist.BuildConfig
import com.kiktor.v2whitelist.R
import com.kiktor.v2whitelist.core.model.PersonalServersConfig
import com.kiktor.v2whitelist.core.model.diagnostics.AiSettingsPatchParser
import com.kiktor.v2whitelist.extension.toast
import com.kiktor.v2whitelist.handler.AngConfigManager
import com.kiktor.v2whitelist.handler.DeepLinkManager
import com.kiktor.v2whitelist.handler.MmkvManager
import com.kiktor.v2whitelist.handler.SubscriptionHelper
import com.kiktor.v2whitelist.handler.V2RayServiceManager
import com.kiktor.v2whitelist.helper.AiDiagnosticsHelper
import com.kiktor.v2whitelist.util.JsonUtil
import com.kiktor.v2whitelist.util.MessageUtil
import com.kiktor.v2whitelist.util.Utils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Управляет QR-кодом текущего сервера, шарингом приложения, импортом конфигов
 * из буфера обмена / сканера и обработкой диплинков на главном экране.
 */
class MainImportExportHelper(
    private val activity: AppCompatActivity,
    private val isRunning: () -> Boolean,
    private val onReloadServerList: () -> Unit,
    private val onStartV2Ray: () -> Unit,
    private val onHandleConnectAction: () -> Unit
) {
    fun showCurrentServerQr() {
        val runningConfig = if (V2RayServiceManager.isRunning()) {
            MmkvManager.decodeRunningServerConfig()
        } else null

        val selectedGuid = MmkvManager.getSelectServer()
        val config = runningConfig
            ?: (!selectedGuid.isNullOrBlank()).let { MmkvManager.decodeServerConfig(selectedGuid.orEmpty()) }
            ?: run {
                activity.toast(R.string.toast_none_data)
                return
            }

        val serverName = config.remarks.ifEmpty { V2RayServiceManager.getRunningServerName() }
        val subName = SubscriptionHelper.getSubscriptionName(config)
        activity.lifecycleScope.launch(Dispatchers.IO) {
            val bitmap: Bitmap? = AngConfigManager.share2QRCode(config)
            val configUrl: String = AngConfigManager.shareConfig(config)
            withContext(Dispatchers.Main) {
                if (bitmap == null) {
                    activity.toast(R.string.toast_failure)
                    return@withContext
                }
                val dialogView = activity.layoutInflater.inflate(R.layout.dialog_qr_code, null)
                val tvSubtitle = dialogView.findViewById<TextView>(R.id.tv_qr_subtitle)
                val ivQrCode = dialogView.findViewById<ImageView>(R.id.iv_qr_code)
                val btnCopy = dialogView.findViewById<MaterialButton>(R.id.btn_copy_clipboard)
                val btnClose = dialogView.findViewById<MaterialButton>(R.id.btn_qr_close)

                if (!serverName.isNullOrEmpty()) {
                    val formattedSub = if (!subName.isNullOrBlank()) {
                        "\n${activity.getString(R.string.subscription_label_prefix, subName)}"
                    } else ""
                    tvSubtitle.text = "$serverName$formattedSub"
                    tvSubtitle.visibility = View.VISIBLE
                } else {
                    tvSubtitle.visibility = View.GONE
                }

                ivQrCode.setImageBitmap(bitmap)
                if (!serverName.isNullOrEmpty()) {
                    ivQrCode.contentDescription = serverName
                }

                val dialog = MaterialAlertDialogBuilder(activity)
                    .setView(dialogView)
                    .create()

                btnCopy.setOnClickListener {
                    if (configUrl.isNotEmpty()) {
                        Utils.setClipboard(activity, configUrl)
                        activity.toast(R.string.toast_link_copied)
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

    fun handleShareApp() {
        val isFdroid = BuildConfig.APPLICATION_ID.endsWith(".fdroid")
        val version = BuildConfig.VERSION_NAME

        val apkName = if (isFdroid) {
            "v2whitelist_${version}-fdroid_universal.apk"
        } else {
            "v2whitelist_${version}_universal.apk"
        }
        val directUrl = "https://github.com/NullCoreDeveloper/v2whitelist/releases/download/v$version/$apkName"

        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            val shareText = activity.getString(R.string.share_app_text, directUrl)
            putExtra(Intent.EXTRA_SUBJECT, activity.getString(R.string.app_name))
            putExtra(Intent.EXTRA_TEXT, shareText)
        }
        activity.startActivity(Intent.createChooser(shareIntent, activity.getString(R.string.btn_label_share)))
    }

    fun importConfigViaClipboard() {
        try {
            val content = Utils.getClipboard(activity)
            if (content.isNullOrEmpty()) {
                activity.toast(R.string.toast_none_data_clipboard)
                return
            }
            importRawConfig(content, autoRefreshSubscriptionsAfterConnect = false)
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    fun handleScanResult(scanResult: String) {
        importRawConfig(scanResult, autoRefreshSubscriptionsAfterConnect = true)
    }

    private fun importRawConfig(content: String, autoRefreshSubscriptionsAfterConnect: Boolean) {
        // Безопасный AI-патч настроек PROBEL-PATCH-V1
        if (AiSettingsPatchParser.containsPatch(content)) {
            AiDiagnosticsHelper.showApplyPatchDialog(activity, content)
            return
        }

        // Если это наш диплинк на подписку или пресет
        if (processDeepLinkString(content)) return

        val oldServers = MmkvManager.decodeServerList()
        val (count, _) = AngConfigManager.importBatchConfig(content, "", true)
        if (count > 0) {
            activity.toast(activity.getString(R.string.title_import_config_count, count))
            onReloadServerList()

            // Авто-подключение после импорта
            val newServers = MmkvManager.decodeServerList()
            val addedGuid = newServers.firstOrNull { !oldServers.contains(it) }
            if (addedGuid != null) {
                MmkvManager.setSelectServer(addedGuid)
                MmkvManager.saveLastConnectedServer(addedGuid)
                if (isRunning()) {
                    MessageUtil.sendMsg2Service(activity, AppConfig.MSG_STATE_SWITCH_SERVER, "")
                } else {
                    onStartV2Ray()
                }
            } else {
                onHandleConnectAction()
            }

            if (autoRefreshSubscriptionsAfterConnect) {
                // Умный догруз подписок: если обычных серверов почти нет, обновляем их через новый туннель
                val regularServers = MmkvManager.decodeServerList().count { guid ->
                    val profile = MmkvManager.decodeServerConfig(guid)
                    profile != null && !PersonalServersConfig.isPersonalServer(profile.subscriptionId)
                }
                if (regularServers <= count + 1) { // Если были пустыми или только этот сервер
                    activity.lifecycleScope.launch {
                        delay(5000) // Ждем 5 сек, пока VPN поднимется
                        if (isRunning()) {
                            SubscriptionHelper.updateSubscription(activity)
                            onReloadServerList()
                        }
                    }
                }
            }
        } else {
            activity.toast(R.string.toast_incorrect_protocol)
        }
    }

    fun processDeepLink(intent: Intent?) {
        val dataString = intent?.dataString ?: return
        processDeepLinkString(dataString)
    }

    fun processDeepLinkString(dataString: String): Boolean {
        if (!dataString.startsWith(DeepLinkManager.SCHEME) &&
            !dataString.startsWith(DeepLinkManager.SCHEME_SUB) &&
            !dataString.startsWith(DeepLinkManager.SCHEME_SPLIT)
        ) {
            return false
        }

        try {
            val uri = Uri.parse(dataString)
            val data = uri.getQueryParameter("data") ?: return false
            val host = uri.host

            if (dataString.startsWith(DeepLinkManager.SCHEME_SUB) || host == DeepLinkManager.HOST_SUB) {
                val sub = DeepLinkManager.decodeFromDeepLinkData(data, DeepLinkManager.SharedSubscription::class.java)
                if (sub != null && DeepLinkManager.validateSharedSubscription(sub)) {
                    AlertDialog.Builder(activity)
                        .setTitle(R.string.dialog_add_custom_sub_title)
                        .setMessage(activity.getString(R.string.dialog_add_custom_sub_msg, sub.name, sub.url))
                        .setPositiveButton(android.R.string.ok) { _, _ ->
                            val newItem = CustomSubscriptionsActivity.CustomSubItem(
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
                                JsonUtil.fromJson(json, Array<CustomSubscriptionsActivity.CustomSubItem>::class.java)?.toMutableList() ?: mutableListOf()
                            } else {
                                mutableListOf()
                            }
                            customSubs.add(newItem)
                            MmkvManager.encodeSettings(AppConfig.PREF_CUSTOM_SUB_URLS, JsonUtil.toJson(customSubs))
                            activity.toast(R.string.dialog_add_custom_sub_success)
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                    return true
                }
            } else if (dataString.startsWith(DeepLinkManager.SCHEME_SPLIT) || host == DeepLinkManager.HOST_SPLIT) {
                val split = DeepLinkManager.decodeFromDeepLinkData(data, DeepLinkManager.SharedSplitTunneling::class.java)
                if (split != null && DeepLinkManager.validateSharedSplitTunneling(split)) {
                    AlertDialog.Builder(activity)
                        .setTitle(R.string.dialog_apply_routing_preset_title)
                        .setMessage(activity.getString(R.string.dialog_apply_routing_preset_msg, split.name, split.packages.size))
                        .setPositiveButton(android.R.string.ok) { _, _ ->
                            MmkvManager.encodeSettings(AppConfig.PREF_PER_APP_PROXY, true)
                            MmkvManager.encodeSettings(AppConfig.PREF_BYPASS_APPS, split.bypassMode)
                            MmkvManager.encodeSettings(AppConfig.PREF_PER_APP_PROXY_SET, split.packages.toMutableSet())
                            activity.toast(R.string.dialog_apply_routing_preset_success)
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                    return true
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        return false
    }
}
