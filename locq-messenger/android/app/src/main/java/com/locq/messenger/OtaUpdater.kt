package com.locq.messenger

import android.content.Context
import android.content.Intent
import android.os.Environment
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

object OtaUpdater {
    private const val RELEASE_API =
        "https://api.github.com/repos/bkoustoov-oss/locq-messenger/releases/latest"

    fun checkAndInstall(context: Context, notifyOnlyIfAvailable: Boolean = false, onStatus: (String) -> Unit) {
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
                    if (!notifyOnlyIfAvailable) onStatus("OTA check: HTTP ${conn.responseCode}")
                    return@thread
                }
                val json = JSONObject(conn.inputStream.bufferedReader().readText())
                val tag = json.optString("tag_name", "").removePrefix("v")
                val current = BuildConfig.VERSION_NAME
                if (tag.isEmpty() || tag == current) {
                    if (!notifyOnlyIfAvailable) onStatus("Up to date (v$current)")
                    return@thread
                }

                NotificationHelper.show(
                    context,
                    "LocQ OTA Update Available (v$tag)",
                    "Tap OTA Update in LocQ Messenger to install v$tag."
                )
                if (notifyOnlyIfAvailable) {
                    onStatus("OTA Update v$tag available — tap OTA Update to install.")
                    return@thread
                }

                val assets = json.optJSONArray("assets")
                var apkUrl: String? = null
                if (assets != null) {
                    for (i in 0 until assets.length()) {
                        val a = assets.getJSONObject(i)
                        if (a.optString("name").endsWith(".apk")) {
                            apkUrl = a.optString("browser_download_url")
                            break
                        }
                    }
                }
                if (apkUrl == null) {
                    onStatus("Release v$tag found, no APK asset yet.")
                    return@thread
                }

                onStatus("Downloading v$tag APK...")
                val dlConn = (URL(apkUrl).openConnection() as HttpURLConnection).apply {
                    setRequestProperty("User-Agent", "LocQ-Android-OTA")
                }
                val outDir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.cacheDir
                val apkFile = File(outDir, "locq-update-$tag.apk")
                dlConn.inputStream.use { inp ->
                    FileOutputStream(apkFile).use { out -> inp.copyTo(out) }
                }

                val uri = FileProvider.getUriForFile(
                    context, "${context.packageName}.fileprovider", apkFile
                )
                val installIntent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                onStatus("Installing v$tag...")
                context.startActivity(installIntent)
            } catch (e: Exception) {
                onStatus("OTA error: ${e.message}")
            }
        }
    }
}
