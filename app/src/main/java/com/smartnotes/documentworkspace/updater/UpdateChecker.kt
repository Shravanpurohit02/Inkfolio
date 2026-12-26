package com.smartnotes.documentworkspace.updater

import android.content.Context
import android.content.SharedPreferences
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
     * Checks for updates asynchronously.
     *
     * Safety guard: an update is only reported when the release version is
     * strictly newer than the installed version AND we have not already
     * handled (downloaded/installed) that exact release tag. This prevents
     * the app from re-downloading the same release in a loop.
     */
    suspend fun checkForUpdate(): UpdateResult {
        return try {
            val release = fetchLatestRelease()
            if (release == null) {
                UpdateResult(false, error = "No release found")
            } else {
                val downloadUrl = release.assets.firstOrNull { it.name.endsWith(".apk") }?.browserDownloadUrl
                    ?: return UpdateResult(false, error = "No APK asset found in release")

                // Derive the release version from the tag name (strip leading "v").
                val releaseVersion = release.tagName.removePrefix("v").trim()

                // Guard 1: never re-handle a release we have already seen.
                if (hasSeenVersion(context, release.tagName)) {
                    Log.i("UpdateChecker", "Release ${release.tagName} already handled; skipping")
                    return UpdateResult(false, latestVersionName = release.tagName)
                }

                // Guard 2: only treat as an update when strictly newer than installed.
                val isNewer = isVersionNewer(releaseVersion, currentVersionName)
                if (!isNewer) {
                    Log.i("UpdateChecker", "Release $releaseVersion is not newer than installed $currentVersionName")
                    return UpdateResult(false, latestVersionName = release.tagName)
                }

                val latestVersionCode = release.assets.firstOrNull { it.name.endsWith(".apk") }
                    ?.let { extractVersionCodeFromFilename(it.name) }
                    ?: releaseVersion.replace(".", "").toIntOrNull()
                    ?: 0

                UpdateResult(
                    hasUpdate = true,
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

    /**
     * Compares two dotted version strings (e.g. "1.10.2" vs "1.9.0").
     * Returns true only when [newVersion] is strictly newer than [currentVersion].
     */
    private fun isVersionNewer(newVersion: String, currentVersion: String): Boolean {
        val newParts = newVersion.split(".").map { it.trim().toIntOrNull() ?: 0 }
        val curParts = currentVersion.split(".").map { it.trim().toIntOrNull() ?: 0 }
        val size = maxOf(newParts.size, curParts.size)
        for (i in 0 until size) {
            val n = newParts.getOrElse(i) { 0 }
            val c = curParts.getOrElse(i) { 0 }
            if (n > c) return true
            if (n < c) return false
        }
        return false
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
        private const val PREFS_NAME = "inkfolio_update_prefs"
        private const val KEY_SEEN_VERSION_TAG = "seen_version_tag"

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

        /**
         * Returns true if we have already handled (downloaded/installed) the
         * given release tag. Used to prevent re-downloading the same release.
         */
        fun hasSeenVersion(context: Context, tag: String): Boolean {
            return seenPrefs(context).getString(KEY_SEEN_VERSION_TAG, null) == tag
        }

        /**
         * Records that the given release tag has been handled so it will not be
         * offered again. Called when a download is started.
         */
        fun markVersionAsSeen(context: Context, tag: String) {
            seenPrefs(context).edit().putString(KEY_SEEN_VERSION_TAG, tag).apply()
        }

        private fun seenPrefs(context: Context): SharedPreferences {
            return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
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