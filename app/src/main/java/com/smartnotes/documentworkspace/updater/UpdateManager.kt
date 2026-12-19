package com.smartnotes.documentworkspace.updater

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

/**
 * High-level update manager that coordinates checking, downloading, and installing updates.
 */
class UpdateManager(
    private val context: Context,
    private val githubRepoOwner: String = "Shravanpurohit02",
    private val githubRepoName: String = "Inkfolio"
) {

    private val updateChecker = UpdateChecker.create(context, githubRepoOwner, githubRepoName)
    private var isChecking = false

    /**
     * Checks for updates and shows appropriate UI
     */
    fun checkAndPromptUpdate(owner: LifecycleOwner, showNoUpdateMessage: Boolean = true) {
        if (isChecking) return
        isChecking = true

        owner.lifecycleScope.launch {
            val result = updateChecker.checkForUpdate()
            isChecking = false

            if (result.error != null) {
                if (showNoUpdateMessage) {
                    showToast("Update check failed: ${result.error}")
                }
                return@launch
            }

            if (result.hasUpdate) {
                showUpdateDialog(result)
            } else if (showNoUpdateMessage) {
                showToast("You're on the latest version (${updateChecker.currentVersionName})")
            }
        }
    }

    /**
     * Silently checks for updates (for background/startup checks)
     */
    fun checkSilent(owner: LifecycleOwner, onUpdateAvailable: (UpdateChecker.UpdateResult) -> Unit) {
        if (isChecking) return
        isChecking = true

        owner.lifecycleScope.launch {
            val result = updateChecker.checkForUpdate()
            isChecking = false

            if (result.hasUpdate && result.error == null) {
                onUpdateAvailable(result)
            }
        }
    }

    /**
     * Starts downloading and installing the update
     */
    fun startUpdate(result: UpdateChecker.UpdateResult) {
        val downloadUrl = result.downloadUrl ?: return
        val versionName = result.latestVersionName ?: "Unknown"
        val versionCode = result.latestVersionCode ?: 0

        if (!canInstallPackages()) {
            requestInstallPermission()
            return
        }

        UpdateDownloadService.startDownload(context, downloadUrl, versionName, versionCode)
        showToast("Downloading update $versionName...")
    }

    private fun canInstallPackages(): Boolean {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            return context.packageManager.canRequestPackageInstalls()
        }
        return true
    }

    private fun requestInstallPermission() {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                data = Uri.parse("package:${context.packageName}")
            }
            if (context is Activity) {
                context.startActivityForResult(intent, 1001)
            } else {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
            }
        }
    }

    private fun showUpdateDialog(result: UpdateChecker.UpdateResult) {
        val versionName = result.latestVersionName ?: "Unknown"
        val notes = result.releaseNotes?.take(500) ?: "No release notes available"

        val dialog = AlertDialog.Builder(context)
            .setTitle("Update Available")
            .setMessage("Version $versionName is available.\n\n$notes")
            .setPositiveButton("Download & Install") { _, _ ->
                startUpdate(result)
            }
            .setNegativeButton("Later", null)
            .setCancelable(true)
            .create()

        dialog.show()
    }

    private fun showToast(message: String) {
        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
    }
}