package com.smartnotes.documentworkspace.updater

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.util.Log
import com.google.gson.Gson
import com.google.gson.annotations.SerializedName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit

/**
 * Checks GitHub releases for app updates.
 * Uses GitHub REST API: https://api.github.com/repos/{owner}/{repo}/releases/latest
 */
class UpdateChecker(
    private val context: Context,
    private val githubRepoOwner: String,
    private val githubRepoName: String,
    val currentVersionCode: Int,
    val currentVersionName: String
) {

    private val gson = Gson()
    private val apiUrl = "https://api.github.com/repos/$githubRepoOwner/$githubRepoName/releases/latest"
    private val userAgent = "Inkfolio-UpdateChecker/$currentVersionName"

    /**
     * Result of update check
     */
    data class UpdateResult(
        val hasUpdate: Boolean,
        val latestVersionName: String? = null,
        val latestVersionCode: Int? = null,
        val downloadUrl: String? = null,
        val releaseNotes: String? = null,
        val error: String? = null
    )

    /**
     * Checks for updates asynchronously
     */
    suspend fun checkForUpdate(): UpdateResult {
        return try {
            val release = fetchLatestRelease()
            if (release == null) {
                UpdateResult(false, error = "No release found")
            } else {
                val latestVersionCode = release.assets.firstOrNull { it.name.endsWith(".apk") }
                    ?.let { extractVersionCodeFromFilename(it.name) }
                    ?: release.tagName.replace("v", "").replace(".", "").toIntOrNull()
                    ?: return UpdateResult(false, error = "Could not determine version code")

                val hasUpdate = latestVersionCode > currentVersionCode

                val downloadUrl = release.assets.firstOrNull { it.name.endsWith(".apk") }?.browserDownloadUrl
                    ?: return UpdateResult(false, error = "No APK asset found in release")

                UpdateResult(
                    hasUpdate = hasUpdate,
                    latestVersionName = release.tagName,
                    latestVersionCode = latestVersionCode,
                    downloadUrl = downloadUrl,
                    releaseNotes = release.body
                )
            }
        } catch (e: Exception) {
            Log.e("UpdateChecker", "Update check failed", e)
            UpdateResult(false, error = e.message ?: "Unknown error")
        }
    }

    private suspend fun fetchLatestRelease(): GitHubRelease? {
        return withContext(Dispatchers.IO) {
            try {
                val url = URL(apiUrl)
                val connection = url.openConnection() as HttpURLConnection
                connection.requestMethod = "GET"
                connection.connectTimeout = 10000
                connection.readTimeout = 10000
                connection.addRequestProperty("User-Agent", userAgent)
                connection.addRequestProperty("Accept", "application/vnd.github.v3+json")

                val responseCode = connection.responseCode
                if (responseCode != HttpURLConnection.HTTP_OK) {
                    Log.w("UpdateChecker", "GitHub API returned $responseCode")
                    null
                } else {
                    val inputStream = connection.inputStream
                    val json = inputStream.reader().use { it.readText() }
                    inputStream.close()
                    connection.disconnect()

                    gson.fromJson(json, GitHubRelease::class.java)
                }
            } catch (e: IOException) {
                Log.e("UpdateChecker", "Network error", e)
                null
            }
        }
    }

    private fun extractVersionCodeFromFilename(filename: String): Int? {
        // Try to extract version code from filename like "app-v1.2.3-42.apk"
        val patterns = listOf(
            "-(\\d+)\\.apk\$".toRegex(),           // ...-42.apk
            "v\\d+\\.\\d+\\.\\d+-(\\d+)\\.apk\$".toRegex(), // v1.2.3-42.apk
            "(\\d+)\\.apk\$".toRegex()             // 42.apk
        )
        for (pattern in patterns) {
            val match = pattern.matchEntire(filename)
            if (match != null) {
                return match.groupValues[1].toIntOrNull()
            }
        }
        return null
    }

    /**
     * Gets current app version info
     */
    companion object {
        fun getCurrentVersion(context: Context): Pair<Int, String> {
            try {
                val pm = context.packageManager
                val info: PackageInfo = pm.getPackageInfo(context.packageName, 0)
                return info.versionCode to (info.versionName ?: "1.0")
            } catch (e: PackageManager.NameNotFoundException) {
                return 1 to "1.0"
            }
        }

        fun create(context: Context, githubRepoOwner: String, githubRepoName: String): UpdateChecker {
            val (versionCode, versionName) = getCurrentVersion(context)
            return UpdateChecker(context, githubRepoOwner, githubRepoName, versionCode, versionName)
        }
    }
}

/**
 * GitHub Release API response model
 */
data class GitHubRelease(
    @SerializedName("tag_name") val tagName: String,
    @SerializedName("name") val name: String?,
    @SerializedName("body") val body: String?,
    @SerializedName("published_at") val publishedAt: String?,
    @SerializedName("assets") val assets: List<GitHubAsset>
)

data class GitHubAsset(
    @SerializedName("name") val name: String,
    @SerializedName("browser_download_url") val browserDownloadUrl: String,
    @SerializedName("size") val size: Long,
    @SerializedName("content_type") val contentType: String?
)