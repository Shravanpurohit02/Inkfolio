package com.smartnotes.documentworkspace.updater

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.FileProvider
import com.smartnotes.documentworkspace.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit
import android.content.SharedPreferences
import android.preference.PreferenceManager

/**
 * Foreground service for downloading and installing app updates.
 * Shows progress notification and handles install after download.
 */
class UpdateDownloadService : Service() {

    private val scope = CoroutineScope(Dispatchers.IO)
    private var job: Job? = null
    private var wakeLock: android.os.PowerManager.WakeLock? = null
    private var notificationManager: NotificationManager? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        // Start foreground immediately so startForegroundService() does not time out.
        // The notification will be updated later by showProgressNotification().
        val initialNotification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Updating Inkfolio")
            .setContentText("Download started")
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .setChannelId(CHANNEL_ID)
            .build()
        startForeground(NOTIFICATION_ID, initialNotification)
        notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        acquireWakeLock()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val downloadUrl = intent?.getStringExtra(EXTRA_DOWNLOAD_URL)
        val versionName = intent?.getStringExtra(EXTRA_VERSION_NAME) ?: "Unknown"
        val versionCode = intent?.getIntExtra(EXTRA_VERSION_CODE, 0) ?: 0

        if (downloadUrl != null) {
            job = scope.launch {
                downloadAndInstall(downloadUrl, versionName, versionCode)
            }
        }

        return START_NOT_STICKY
    }

    private suspend fun downloadAndInstall(url: String, versionName: String, versionCode: Int) {
        val prefs = PreferenceManager.getDefaultSharedPreferences(this)
        val editor = prefs.edit()
        // Reset the completion flag so a stale "true" from a previous download
        // cannot make the UI show an install prompt for this (unfinished) one.
        editor.putBoolean("update_downloaded", false).apply()
        try {
            // Create temp file for APK
            val apkFile = File(filesDir, "update_apks/update-${versionCode}.apk")
            apkFile.parentFile?.mkdirs()

            // Download with progress updates
            downloadFile(url, apkFile) { progress ->
                updateProgressNotification(progress, versionName)
            }

            // Verify APK
            if (!isValidApk(apkFile)) {
                showErrorNotification("Downloaded APK is invalid")
                editor.putBoolean("update_downloaded", false).apply()
                return
            }

            // Install
            installApk(apkFile, versionName)
            editor.putBoolean("update_downloaded", true).apply()
        } catch (e: Exception) {
            android.util.Log.e("UpdateDownloadService", "Download failed", e)
            showErrorNotification("Download failed: ${e.message}")
            editor.putBoolean("update_downloaded", false).apply()
        } finally {
            stopSelf()
        }
    }

    private suspend fun downloadFile(urlString: String, destination: File, progressCallback: (Int) -> Unit) {
        val url = URL(urlString)
        val connection = url.openConnection() as HttpURLConnection
        connection.requestMethod = "GET"
        connection.connectTimeout = 30000
        connection.readTimeout = 30000
        connection.instanceFollowRedirects = true

        try {
            val responseCode = connection.responseCode
            if (responseCode != HttpURLConnection.HTTP_OK) {
                throw IOException("Server returned $responseCode")
            }

            val contentLength = connection.contentLengthLong
            val input = connection.inputStream
            val output = FileOutputStream(destination)

            val buffer = ByteArray(8192)
            var totalRead = 0L
            var lastProgress = -1

            while (true) {
                val read = input.read(buffer)
                if (read == -1) break
                output.write(buffer, 0, read)
                totalRead += read

                if (contentLength > 0) {
                    val progress = ((totalRead * 100) / contentLength).toInt()
                    if (progress != lastProgress && progress % 5 == 0) {
                        progressCallback(progress)
                        lastProgress = progress
                    }
                }
            }

            output.flush()
            output.close()
            input.close()
            connection.disconnect()

            progressCallback(100)
        } catch (e: Exception) {
            connection.disconnect()
            throw e
        }
    }

    private fun isValidApk(file: File): Boolean {
        try {
            val pm = packageManager
            val packageInfo = pm.getPackageArchiveInfo(file.absolutePath, PackageManager.GET_ACTIVITIES)
            return packageInfo != null
        } catch (e: Exception) {
            return false
        }
    }

    private fun installApk(apkFile: File, versionName: String) {
        val uri = FileProvider.getUriForFile(
            this,
            "${packageName}.files",
            apkFile
        )

        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            flags = Intent.FLAG_GRANT_READ_URI_PERMISSION
            putExtra(Intent.EXTRA_NOT_UNKNOWN_SOURCE, true)
            putExtra(Intent.EXTRA_RETURN_RESULT, true)
        }

        // Add pending intent for notification tap
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT
        )

        // Show install notification with action
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Update Ready")
            .setContentText("Inkfolio $versionName downloaded. Tap to install.")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .addAction(
                NotificationCompat.Action.Builder(
                    android.R.drawable.ic_menu_upload,
                    "Install",
                    pendingIntent
                ).build()
            )
            .build()

        notificationManager?.notify(NOTIFICATION_ID + 1, notification)

        // Also start install directly if permission granted
        if (canInstallPackages()) {
            startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    private fun canInstallPackages(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            return packageManager.canRequestPackageInstalls()
        }
        return true
    }

    private fun acquireWakeLock() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "UpdateDownloadService::wakeLock")
        wakeLock?.acquire()
    }

    private fun releaseWakeLock() {
        wakeLock?.release()
        wakeLock = null
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "App Updates",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Notifications for app update downloads"
                enableVibration(false)
                setShowBadge(false)
            }
            notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            notificationManager?.createNotificationChannel(channel)
        }
    }

    private fun showProgressNotification(progress: Int, versionName: String) {
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Updating Inkfolio")
            .setContentText("Downloading $versionName... $progress%")
            .setProgress(100, progress, false)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .setChannelId(CHANNEL_ID)
            .build()

        startForeground(NOTIFICATION_ID, notification)
    }

    private fun updateProgressNotification(progress: Int, versionName: String) {
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Updating Inkfolio")
            .setContentText("Downloading $versionName... $progress%")
            .setProgress(100, progress, false)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .setChannelId(CHANNEL_ID)
            .build()

        notificationManager?.notify(NOTIFICATION_ID, notification)
    }

    private fun showErrorNotification(message: String) {
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Update Failed")
            .setContentText(message)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setChannelId(CHANNEL_ID)
            .build()

        stopForeground(true)
        notificationManager?.notify(NOTIFICATION_ID, notification)
    }

    override fun onDestroy() {
        job?.cancel()
        releaseWakeLock()
        stopForeground(true)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val CHANNEL_ID = "inkfolio_update_channel"
        private const val NOTIFICATION_ID = 1001
        private const val ACTION_INSTALL = "com.smartnotes.documentworkspace.ACTION_INSTALL_UPDATE"
        private const val EXTRA_DOWNLOAD_URL = "download_url"
        private const val EXTRA_VERSION_NAME = "version_name"
        private const val EXTRA_VERSION_CODE = "version_code"

        /**
         * Starts the update download service
         */
        fun startDownload(
            context: Context,
            downloadUrl: String,
            versionName: String,
            versionCode: Int
        ) {
            val intent = Intent(context, UpdateDownloadService::class.java).apply {
                putExtra(EXTRA_DOWNLOAD_URL, downloadUrl)
                putExtra(EXTRA_VERSION_NAME, versionName)
                putExtra(EXTRA_VERSION_CODE, versionCode)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }
}