package com.locq.messenger

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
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
                    "Tap OTA Update in LocQ Messenger to upgrade from v$current to v$tag."
                )
                if (notifyOnlyIfAvailable) {
                    onStatus("Update v$tag available (current v$current) — tap OTA Update")
                    return@thread
                }

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                    !context.packageManager.canRequestPackageInstalls()
                ) {
                    onStatus("Enable 'Install unknown apps' for LocQ, then tap OTA Update again.")
                    val permIntent = Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:${context.packageName}")
                    ).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
                    context.startActivity(permIntent)
                    return@thread
                }

                val assets = json.optJSONArray("assets")
                var apkUrl: String? = null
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

                onStatus("Downloading v$tag APK...")
                val dlConn = (URL(apkUrl).openConnection() as HttpURLConnection).apply {
                    setRequestProperty("User-Agent", "LocQ-Android-OTA")
                    instanceFollowRedirects = true
                    connectTimeout = 10000
                    readTimeout = 20000
                }
                val total = dlConn.contentLength
                val outDir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.cacheDir
                outDir.listFiles()?.filter { it.name.endsWith(".apk") }?.forEach { it.delete() }
                val apkFile = File(outDir, "locq-messenger-$tag.apk")
                dlConn.inputStream.use { inp ->
                    FileOutputStream(apkFile).use { out ->
                        val buf = ByteArray(65536)
                        var copied = 0L
                        while (true) {
                            val n = inp.read(buf)
                            if (n <= 0) break
                            out.write(buf, 0, n)
                            copied += n
                            if (total > 0) {
                                onProgress(((copied * 100) / total).toInt().coerceIn(0, 100))
                            }
                        }
                        out.flush()
                        out.fd.sync()
                    }
                }
                onProgress(100)

                val uri = FileProvider.getUriForFile(
                    context, "${context.packageName}.fileprovider", apkFile
                )
                val installIntent = Intent(Intent.ACTION_INSTALL_PACKAGE).apply {
                    data = uri
                    putExtra(Intent.EXTRA_NOT_UNKNOWN_SOURCE, true)
                    putExtra(Intent.EXTRA_RETURN_RESULT, true)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                onStatus("Launching installer for v$tag...")
                try {
                    context.startActivity(installIntent)
                } catch (_: Exception) {
                    val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, "application/vnd.android.package-archive")
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    context.startActivity(viewIntent)
                }
            } catch (e: Exception) {
                onStatus("OTA error: ${e.message}")
            }
        }
    }
}
