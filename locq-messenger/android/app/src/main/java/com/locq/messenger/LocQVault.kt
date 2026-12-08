package com.locq.messenger

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class TrustedDevice(
    val address: String,
    val name: String,
    val kind: String,
    val autoConnect: Boolean = true,
    val signedAt: Long = System.currentTimeMillis()
)

object LocQVault {
    private const val PREFS = "locq_signed_vault"
    private const val KEY_ALIAS = "LocQVaultAesKey"
    private const val ENTRY_BLOB = "vault_blob"

    var isTampered: Boolean = false
        private set

    private fun getOrCreateKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        kg.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return kg.generateKey()
    }

    fun saveDevice(context: Context, dev: TrustedDevice) {
        val list = loadDevices(context).filterNot { it.address == dev.address }.toMutableList()
        list.add(0, dev)
        persist(context, list)
    }

    fun removeDevice(context: Context, address: String) {
        val list = loadDevices(context).filterNot { it.address == address }
        persist(context, list)
    }

    fun loadDevices(context: Context): List<TrustedDevice> {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val blob = prefs.getString(ENTRY_BLOB, null) ?: return emptyList()
        return try {
            val parts = blob.split(":", limit = 2)
            if (parts.size != 2) {
                isTampered = true
                return emptyList()
            }
            val iv = Base64.decode(parts[0], Base64.NO_WRAP)
            val ct = Base64.decode(parts[1], Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
            cipher.updateAAD("locq-vault-v1".toByteArray())
            val plain = String(cipher.doFinal(ct), Charsets.UTF_8)
            val arr = JSONArray(plain)
            val out = mutableListOf<TrustedDevice>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                out.add(
                    TrustedDevice(
                        address = o.getString("address"),
                        name = o.optString("name", o.getString("address")),
                        kind = o.optString("kind", "bt_peer"),
                        autoConnect = o.optBoolean("autoConnect", true),
                        signedAt = o.optLong("signedAt", 0L)
                    )
                )
            }
            isTampered = false
            out
        } catch (_: Exception) {
            isTampered = true
            emptyList()
        }
    }

    private fun persist(context: Context, list: List<TrustedDevice>) {
        val arr = JSONArray()
        list.forEach { d ->
            arr.put(JSONObject().apply {
                put("address", d.address)
                put("name", d.name)
                put("kind", d.kind)
                put("autoConnect", d.autoConnect)
                put("signedAt", d.signedAt)
            })
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        cipher.updateAAD("locq-vault-v1".toByteArray())
        val ct = cipher.doFinal(arr.toString().toByteArray(Charsets.UTF_8))
        val ivB64 = Base64.encodeToString(cipher.iv, Base64.NO_WRAP)
        val ctB64 = Base64.encodeToString(ct, Base64.NO_WRAP)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(ENTRY_BLOB, "$ivB64:$ctB64")
            .apply()
    }
}
