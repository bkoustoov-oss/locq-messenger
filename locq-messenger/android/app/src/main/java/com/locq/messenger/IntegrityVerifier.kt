package com.locq.messenger

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import java.security.MessageDigest

object IntegrityVerifier {
    data class Report(val apkSignedOk: Boolean, val vaultOk: Boolean, val certShort: String) {
        val clean: Boolean get() = apkSignedOk && vaultOk
    }

    fun verify(context: Context): Report {
        val certHash = getApkCertSha256(context)
        LocQVault.loadDevices(context)
        val vaultOk = !LocQVault.isTampered
        val apkSignedOk = certHash.isNotEmpty()
        return Report(apkSignedOk, vaultOk, certHash.take(12))
    }

    @Suppress("DEPRECATION")
    private fun getApkCertSha256(context: Context): String {
        return try {
            val pm = context.packageManager
            val sigBytes = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val pi = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
                pi.signingInfo?.apkContentsSigners?.firstOrNull()?.toByteArray()
            } else {
                val pi = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES)
                pi.signatures?.firstOrNull()?.toByteArray()
            } ?: return ""
            val digest = MessageDigest.getInstance("SHA-256").digest(sigBytes)
            digest.joinToString("") { "%02X".format(it) }
        } catch (_: Exception) {
            ""
        }
    }
}
