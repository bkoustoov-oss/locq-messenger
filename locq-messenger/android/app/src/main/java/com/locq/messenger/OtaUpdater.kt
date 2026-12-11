package com.locq.messenger

import android.content.Context
import android.content.Intent
import android.net.Uri
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

object OtaUpdater {
    private const val RELEASE_API =
        "https://api.github.com/repos/bkoustoov-oss/locq-messenger/releases/latest"

    private fun isNewer(remote: String, current: String): Boolean {
        val r = remote.split(".").map { it.toIntOrNull() ?: 0 }
        val c = current.split(".").map { it.toIntOrNull() ?: 0 }
        val len = maxOf(r.size, c.size)
        for (i in 0 until len) {
            val rv = r.getOrElse(i) { 0 }
            val cv = c.getOrElse(i) { 0 }
            if (rv > cv) return true
            if (rv < cv) return false
        }
        return false
    }

    fun checkAndInstall(
        context: Context,
        notifyOnlyIfAvailable: Boolean = false,
        onProgress: (Int) -> Unit = {},
        onStatus: (String) -> Unit
    ) {
        if (!notifyOnlyIfAvailable) {
            onStatus("Checking GitHub Releases for OTA update...")
        }
        thread(isDaemon = true) {
            try {
                val conn = (URL(RELEASE_API).openConnection() as HttpURLConnection).apply {
                    setRequestProperty("User-Agent", "LocQ-Android-OTA")
                    connectTimeout = 8000
                    readTimeout = 8000
                }
                if (conn.responseCode != 200) {
                    if (!notifyOnlyIfAvailable) onStatus("OTA check failed: HTTP ${conn.responseCode}")
                    return@thread
                }
                val json = JSONObject(conn.inputStream.bufferedReader().readText())
                val tag = json.optString("tag_name", "").removePrefix("v")
                val current = BuildConfig.VERSION_NAME
                if (tag.isEmpty() || !isNewer(tag, current)) {
                    if (!notifyOnlyIfAvailable) onStatus("Already on latest version (v$current)")
                    return@thread
                }

                NotificationHelper.show(
                    context,
                    "LocQ OTA Update Available (v$tag)",
                    "Tap OTA Update in LocQ Messenger to download v$tag from GitHub Releases."
                )
                if (notifyOnlyIfAvailable) {
                    onStatus("Update v$tag available (current v$current) — tap OTA Update")
                    return@thread
                }

                val assets = json.optJSONArray("assets")
                var apkUrl: String? = json.optString("html_url", "").takeIf { it.isNotEmpty() }
                if (assets != null) {
                    for (i in 0 until assets.length()) {
                        val a = assets.getJSONObject(i)
                        val name = a.optString("name")
                        if (name.endsWith(".apk")) {
                            apkUrl = a.optString("browser_download_url")
                            if (name.contains("locq-messenger")) break
                        }
                    }
                }
                if (apkUrl == null) {
                    onStatus("Release v$tag found, no APK asset attached.")
                    return@thread
                }

                onProgress(100)
                onStatus("Opening GitHub Release v$tag in browser for clean install...")
                try {
                    context.stopService(Intent(context, LocQMeshService::class.java))
                } catch (_: Exception) {}
                val browserIntent = Intent(Intent.ACTION_VIEW, Uri.parse(apkUrl)).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(browserIntent)
            } catch (e: Exception) {
                onStatus("OTA error: ${e.message}")
            }
        }
    }
}
