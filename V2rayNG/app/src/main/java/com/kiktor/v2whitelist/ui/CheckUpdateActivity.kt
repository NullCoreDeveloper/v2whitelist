package com.kiktor.v2whitelist.ui

import android.os.Bundle
import android.util.Log
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import com.kiktor.v2whitelist.AppConfig
import com.kiktor.v2whitelist.BuildConfig
import com.kiktor.v2whitelist.R
import com.kiktor.v2whitelist.databinding.ActivityCheckUpdateBinding
import com.kiktor.v2whitelist.dto.CheckUpdateResult
import com.kiktor.v2whitelist.extension.toast
import com.kiktor.v2whitelist.extension.toastError
import com.kiktor.v2whitelist.extension.toastSuccess
import com.kiktor.v2whitelist.handler.MmkvManager
import com.kiktor.v2whitelist.handler.UpdateCheckerManager
import com.kiktor.v2whitelist.handler.V2RayNativeManager
import com.kiktor.v2whitelist.util.Utils
import kotlinx.coroutines.launch
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.View
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import java.io.File
import androidx.core.content.FileProvider

class CheckUpdateActivity : BaseActivity() {

    private val binding by lazy { ActivityCheckUpdateBinding.inflate(layoutInflater) }
    private var pendingInstallApkFile: File? = null

    private val requestInstallPackagesPermission = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        val pendingFile = pendingInstallApkFile
        if (pendingFile != null && pendingFile.exists()) {
            val canInstall = Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
                packageManager.canRequestPackageInstalls()
            if (canInstall) {
                pendingInstallApkFile = null
                installApk(pendingFile)
            } else {
                toastError(getString(R.string.update_install_permission_required))
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        //setContentView(binding.root)
        setContentViewWithToolbar(binding.root, showHomeAsUp = true, title = getString(R.string.update_check_for_update))

        binding.layoutCheckUpdate.setOnClickListener {
            checkForUpdates(binding.checkPreRelease.isChecked)
        }

        binding.checkPreRelease.setOnCheckedChangeListener { _, isChecked ->
            MmkvManager.encodeSettings(AppConfig.PREF_CHECK_UPDATE_PRE_RELEASE, isChecked)
        }
        binding.checkPreRelease.isChecked = MmkvManager.decodeSettingsBool(AppConfig.PREF_CHECK_UPDATE_PRE_RELEASE, false)

        "v${BuildConfig.VERSION_NAME} (${V2RayNativeManager.getLibVersion()})".also {
            binding.tvVersion.text = it
        }

        checkForUpdates(binding.checkPreRelease.isChecked)
    }

    private fun checkForUpdates(includePreRelease: Boolean) {
        toast(R.string.update_checking_for_update)
        showLoading()

        lifecycleScope.launch {
            try {
                val result = UpdateCheckerManager.checkForUpdate(includePreRelease)
                if (result.hasUpdate) {
                    showUpdateDialog(result)
                } else {
                    toastSuccess(R.string.update_already_latest_version)
                }
            } catch (e: Exception) {
                Log.e(AppConfig.TAG, "Failed to check for updates: ${e.message}")
                toastError(e.message ?: getString(R.string.toast_failure))
            }
            finally {
                hideLoading()
            }
        }
    }

    private fun showUpdateDialog(result: CheckUpdateResult) {
        val dialogView = layoutInflater.inflate(R.layout.layout_update_dialog, null)
        val tvTitle = dialogView.findViewById<TextView>(R.id.tv_update_title)
        val tvToggle = dialogView.findViewById<TextView>(R.id.tv_update_changelog_toggle)
        val scrollChangelog = dialogView.findViewById<View>(R.id.scroll_changelog)
        val tvChangelog = dialogView.findViewById<TextView>(R.id.tv_update_changelog)

        tvTitle.text = getString(R.string.update_new_version_found, result.latestVersion)
        com.kiktor.v2whitelist.util.MarkdownUtil.applyToTextView(tvChangelog, result.releaseNotes)

        var isExpanded = false
        tvToggle.setOnClickListener {
            isExpanded = !isExpanded
            scrollChangelog.visibility = if (isExpanded) View.VISIBLE else View.GONE
            tvToggle.text = if (isExpanded) getString(R.string.changelog_hide) else getString(R.string.changelog_show)
        }

        AlertDialog.Builder(this)
            .setView(dialogView)
            .setPositiveButton(R.string.update_now) { _, _ ->
                if (result.downloadUrl != null) {
                    downloadAndInstall(result)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun downloadAndInstall(result: CheckUpdateResult) {
        showLoading()
        toast(R.string.update_downloading)
        lifecycleScope.launch {
            try {
                val apkFile = UpdateCheckerManager.downloadApk(this@CheckUpdateActivity, result.downloadUrl!!)
                if (apkFile != null && apkFile.exists()) {
                    toast(R.string.update_verifying_signature)
                    val isValid = UpdateCheckerManager.verifyDownloadedUpdate(
                        this@CheckUpdateActivity,
                        apkFile,
                        result.checksumUrl,
                        result.apkFileName
                    )
                    if (!isValid) {
                        apkFile.delete()
                        toastError(getString(R.string.update_signature_failed))
                        return@launch
                    }
                    installApk(apkFile)
                } else {
                    toastError(getString(R.string.update_failed_download))
                }
            } catch (e: Exception) {
                Log.e(AppConfig.TAG, "Update failed: ${e.message}")
                toastError(e.message ?: getString(R.string.update_failed_download))
            } finally {
                hideLoading()
            }
        }
    }

    private fun installApk(apkFile: File) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !packageManager.canRequestPackageInstalls()) {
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
            val apkUri = FileProvider.getUriForFile(
                this,
                "${BuildConfig.APPLICATION_ID}.cache",
                apkFile
            )
            intent.setDataAndType(apkUri, "application/vnd.android.package-archive")
            intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION
            startActivity(intent)
        } catch (e: Exception) {
            Log.e(AppConfig.TAG, "Failed to start install intent: ${e.message}")
            toastError(getString(R.string.update_failed_installer))
        }
    }
}