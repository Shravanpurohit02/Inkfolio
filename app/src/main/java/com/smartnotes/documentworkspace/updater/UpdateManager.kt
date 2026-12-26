package com.smartnotes.documentworkspace.updater

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.preference.PreferenceManager
import android.os.Build
import android.os.Handler
import android.os.Looper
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
     * Starts downloading and installing the update.
     *
     * Safety guard: refuses to download a release we have already handled,
     * so the app can never re-download the same version in a loop.
     */
    fun startUpdate(result: UpdateChecker.UpdateResult) {
        val downloadUrl = result.downloadUrl ?: return
        val versionName = result.latestVersionName ?: "Unknown"
        val versionCode = result.latestVersionCode ?: 0

        // Guard: skip if this exact release was already downloaded/installed.
        if (UpdateChecker.hasSeenVersion(context, versionName)) {
            Log.i("UpdateManager", "Release $versionName already handled; skipping download")
            return
        }

        if (!canInstallPackages()) {
            requestInstallPermission()
            return
        }

        // Show initial dialog that will be updated as download progresses
        val downloadDialog = AlertDialog.Builder(context)
            .setTitle("Downloading Update")
            .setMessage("Version $versionName is being downloaded...")
            .setCancelable(false)
            .setPositiveButton("Cancel") { _, _ -> }
            .create()
        downloadDialog.show()

        // Mark as seen immediately so a repeat check cannot trigger another download.
        UpdateChecker.markVersionAsSeen(context, versionName)

        UpdateDownloadService.startDownload(context, downloadUrl, versionName, versionCode)

        // Check after a short delay if download completed via shared prefs
        Handler(Looper.getMainLooper()).postDelayed({
            val prefs = PreferenceManager.getDefaultSharedPreferences(context)
            val downloaded = prefs.getBoolean("update_downloaded", false)
            downloadDialog.dismiss()
            if (downloaded) {
                showInstallDialog(versionName, versionCode)
            } else {
                showToast("Download failed or was cancelled")
            }
        }, 2000)
    }

    private fun canInstallPackages(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            return context.packageManager.canRequestPackageInstalls()
        }
        return true
    }

    private fun showInstallDialog(versionName: String, versionCode: Int) {
        val dialog = AlertDialog.Builder(context)
            .setTitle("Update Downloaded")
            .setMessage("Version $versionName ($versionCode) has been downloaded.\n\nTap Install to install the update now?")
            .setPositiveButton("Install") { _, _ ->
                val installIntent = Intent(context, UpdateDownloadService::class.java).apply {
                    action = "com.smartnotes.documentworkspace.action.INSTALL"
                }
                context.startActivity(installIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            .setNegativeButton("Later") { _, _ -> }
            .setCancelable(true)
            .create()
        dialog.show()
    }

    private fun requestInstallPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val intent = Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                data = android.net.Uri.parse("package:${context.packageName}")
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