package com.example.tbtnav

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.util.Log
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

object UpdateChecker {
    private const val TAG = "TBTUpdateChecker"
    private const val RELEASES_API = "https://api.github.com/repos/ghanshyam-pal/TBTNav/releases/latest"
    private const val PREF_SKIPPED_TAG = "skipped_release_tag"

    private val executor = Executors.newSingleThreadExecutor()

    fun checkForUpdates(activity: Activity, manualCheck: Boolean = false) {
        executor.execute {
            try {
                val conn = (URL(RELEASES_API).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 5000
                    readTimeout = 5000
                    setRequestProperty("Accept", "application/vnd.github+json")
                    setRequestProperty("User-Agent", "TBTNav-Android")
                }

                if (conn.responseCode != 200) {
                    conn.disconnect()
                    return@execute
                }

                val body = conn.inputStream.bufferedReader().use { it.readText() }
                conn.disconnect()

                val json = JSONObject(body)
                val latestTag = json.optString("tag_name", "").trim() // e.g., "v1.0.1"
                val releaseNotes = json.optString("body", "Bug fixes and improvements.").trim()
                val htmlUrl = json.optString("html_url", "")

                // Grab direct .apk download URL if you attached one to the GitHub Release
                var apkDownloadUrl = htmlUrl
                val assets = json.optJSONArray("assets")
                if (assets != null) {
                    for (i in 0 until assets.length()) {
                        val asset = assets.getJSONObject(i)
                        val name = asset.optString("name", "")
                        if (name.endsWith(".apk", ignoreCase = true)) {
                            apkDownloadUrl = asset.optString("browser_download_url", htmlUrl)
                            break
                        }
                    }
                }

                val currentVer = BuildConfig.VERSION_NAME
                if (isNewerVersion(latestTag, currentVer)) {
                    val prefs = activity.getSharedPreferences("tbtnav_prefs", Activity.MODE_PRIVATE)
                    val skippedTag = prefs.getString(PREF_SKIPPED_TAG, "")

                    if (!manualCheck && skippedTag == latestTag) {
                        return@execute
                    }

                    activity.runOnUiThread {
                        if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                        showUpdateDialog(activity, latestTag, currentVer, releaseNotes, apkDownloadUrl)
                    }
                }
            } catch (e: Exception) {
                Log.d(TAG, "Update check skipped: ${e.message}")
            }
        }
    }

    private fun showUpdateDialog(
        activity: Activity,
        latestTag: String,
        currentVer: String,
        changelog: String,
        downloadUrl: String
    ) {
        MaterialAlertDialogBuilder(activity)
            .setTitle("Update Available ($latestTag)")
            .setMessage("You are on v$currentVer.\n\nWhat's new:\n$changelog")
            .setPositiveButton("Download APK") { _, _ ->
                if (downloadUrl.isNotEmpty()) {
                    activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(downloadUrl)))
                }
            }
            .setNegativeButton("Later", null)
            .setNeutralButton("Skip Version") { _, _ ->
                activity.getSharedPreferences("tbtnav_prefs", Activity.MODE_PRIVATE)
                    .edit()
                    .putString(PREF_SKIPPED_TAG, latestTag)
                    .apply()
            }
            .show()
    }

    /**
     * Compares semantic versions like "v1.0.2" vs "1.0.0"
     */
    private fun isNewerVersion(remoteTag: String, localVersion: String): Boolean {
        val remoteParts = remoteTag.removePrefix("v").removePrefix("V").split(".").mapNotNull { it.toIntOrNull() }
        val localParts = localVersion.removePrefix("v").removePrefix("V").split(".").mapNotNull { it.toIntOrNull() }
        val maxLen = maxOf(remoteParts.size, localParts.size)

        for (i in 0 until maxLen) {
            val r = remoteParts.getOrElse(i) { 0 }
            val l = localParts.getOrElse(i) { 0 }
            if (r > l) return true
            if (r < l) return false
        }
        return false
    }
}