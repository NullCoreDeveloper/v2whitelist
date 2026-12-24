package com.kiktor.v2whitelist.ui

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import android.view.View
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.kiktor.v2whitelist.AppConfig
import com.kiktor.v2whitelist.BuildConfig
import com.kiktor.v2whitelist.R
import com.kiktor.v2whitelist.dto.CheckUpdateResult
import com.kiktor.v2whitelist.extension.toast
import com.kiktor.v2whitelist.handler.MmkvManager
import com.kiktor.v2whitelist.handler.NetworkControlManager
import com.kiktor.v2whitelist.handler.UpdateCheckerManager
import com.kiktor.v2whitelist.util.MarkdownUtil
import kotlinx.coroutines.launch
import java.io.File

/**
 * Управляет проверкой, скачиванием, проверкой подписи и установкой обновлений APK
 * на главном экране, чтобы не перегружать [MainActivity].
 */
class MainAppUpdater(
    private val activity: AppCompatActivity,
    private val onConnectButtonEnabledChanged: (Boolean) -> Unit,
    private val onRequestInstallPermission: (Intent) -> Unit
) {
    var isInteractionActive: Boolean = false
        private set

    private var pendingInstallApkFile: File? = null

    fun checkAppUpdate() {
        val policy = NetworkControlManager.getPolicy()
        if (!policy.appUpdateCheckEnabled || !policy.appUpdateCheckOnStartup) return

        val includePreRelease = MmkvManager.decodeSettingsBool(AppConfig.PREF_CHECK_UPDATE_PRE_RELEASE, false)

        activity.lifecycleScope.launch {
            try {
                val result = UpdateCheckerManager.checkForUpdate(includePreRelease)
                if (result.hasUpdate && !result.downloadUrl.isNullOrEmpty()) {
                    showUpdateNotification(result)
                }
            } catch (e: Exception) {
                Log.d(AppConfig.TAG, "Auto update check failed: ${e.message}")
            }
        }
    }

    fun onInstallPermissionResult() {
        val pendingFile = pendingInstallApkFile
        if (pendingFile != null && pendingFile.exists()) {
            val canInstall = Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
                activity.packageManager.canRequestPackageInstalls()
            if (canInstall) {
                pendingInstallApkFile = null
                installApk(pendingFile)
            } else {
                activity.toast(R.string.update_install_permission_required)
            }
        }
    }

    private fun showUpdateNotification(result: CheckUpdateResult) {
        if (isInteractionActive || activity.isFinishing || activity.isDestroyed) return
        isInteractionActive = true
        onConnectButtonEnabledChanged(false)

        val dialogView = activity.layoutInflater.inflate(R.layout.layout_update_dialog, null)
        val tvTitle = dialogView.findViewById<TextView>(R.id.tv_update_title)
        val tvToggle = dialogView.findViewById<TextView>(R.id.tv_update_changelog_toggle)
        val scrollChangelog = dialogView.findViewById<View>(R.id.scroll_changelog)
        val tvChangelog = dialogView.findViewById<TextView>(R.id.tv_update_changelog)

        tvTitle.text = activity.getString(R.string.update_new_version_found, result.latestVersion)
        MarkdownUtil.applyToTextView(tvChangelog, result.releaseNotes)

        var isExpanded = false
        tvToggle.setOnClickListener {
            isExpanded = !isExpanded
            scrollChangelog.visibility = if (isExpanded) View.VISIBLE else View.GONE
            tvToggle.text = if (isExpanded) {
                activity.getString(R.string.changelog_hide)
            } else {
                activity.getString(R.string.changelog_show)
            }
        }

        var startingDownload = false
        val dialog = AlertDialog.Builder(activity)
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
                isInteractionActive = false
                onConnectButtonEnabledChanged(true)
            }
        }
        dialog.show()
    }

    private fun downloadAndInstall(result: CheckUpdateResult) {
        isInteractionActive = true
        onConnectButtonEnabledChanged(false)
        val progressBar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            val pad = (24 * activity.resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, pad)
        }
        val progressDialog = AlertDialog.Builder(activity)
            .setTitle(R.string.title_downloading_update)
            .setView(progressBar)
            .setCancelable(false)
            .create()
        progressDialog.show()

        activity.lifecycleScope.launch {
            try {
                val apkFile = UpdateCheckerManager.downloadApk(activity, result.downloadUrl!!) { progress ->
                    activity.runOnUiThread {
                        progressBar.progress = progress
                    }
                }
                progressDialog.dismiss()
                if (apkFile != null && apkFile.exists()) {
                    activity.toast(R.string.update_verifying_signature)
                    val isValid = UpdateCheckerManager.verifyDownloadedUpdate(
                        activity,
                        apkFile,
                        result.checksumUrl,
                        result.apkFileName
                    )
                    if (!isValid) {
                        apkFile.delete()
                        activity.toast(R.string.update_signature_failed)
                        return@launch
                    }
                    installApk(apkFile)
                } else {
                    activity.toast(R.string.update_failed_download)
                }
            } catch (e: Exception) {
                progressDialog.dismiss()
                Log.e(AppConfig.TAG, "Update failed: ${e.message}")
                activity.toast(e.message ?: activity.getString(R.string.update_failed_download))
            } finally {
                isInteractionActive = false
                onConnectButtonEnabledChanged(true)
            }
        }
    }

    private fun installApk(apkFile: File) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !activity.packageManager.canRequestPackageInstalls()) {
            pendingInstallApkFile = apkFile
            activity.toast(R.string.update_install_permission_required)
            val permIntent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${activity.packageName}")
            )
            onRequestInstallPermission(permIntent)
            return
        }
        try {
            val intent = Intent(Intent.ACTION_VIEW)
            val apkUri = FileProvider.getUriForFile(
                activity,
                "${BuildConfig.APPLICATION_ID}.cache",
                apkFile
            )
            intent.setDataAndType(apkUri, "application/vnd.android.package-archive")
            intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION
            activity.startActivity(intent)
        } catch (e: Exception) {
            Log.e(AppConfig.TAG, "Failed to start install intent: ${e.message}")
            activity.toast(R.string.update_failed_installer)
        }
    }
}
