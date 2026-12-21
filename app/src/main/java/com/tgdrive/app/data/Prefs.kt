package com.tgdrive.app.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Encrypts short strings with an AES-GCM key that lives in the Android Keystore. */
class SecureStore(context: Context) {
    private val prefs = context.getSharedPreferences("tgdrive_secure", Context.MODE_PRIVATE)

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore")
        ks.load(null)
        val existing = ks.getKey(ALIAS, null)
        if (existing is SecretKey) return existing
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(
                ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }

    fun put(name: String, value: String?) {
        if (value == null) {
            prefs.edit().remove(name).commit()
            return
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val encrypted = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        val blob = Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" +
            Base64.encodeToString(encrypted, Base64.NO_WRAP)
        prefs.edit().putString(name, blob).commit()
    }

    fun get(name: String): String? {
        val blob = prefs.getString(name, null) ?: return null
        return try {
            val parts = blob.split(":")
            val iv = Base64.decode(parts[0], Base64.NO_WRAP)
            val data = Base64.decode(parts[1], Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv))
            String(cipher.doFinal(data), Charsets.UTF_8)
        } catch (e: Exception) {
            null
        }
    }

    fun clear() {
        prefs.edit().clear().commit()
    }

    private companion object {
        const val ALIAS = "tgdrive_secret_key"
    }
}

/** App settings. Secrets (api_hash, session) go through [SecureStore]; the rest is plain. */
class Prefs(context: Context) {
    private val secure = SecureStore(context)
    private val sp = context.getSharedPreferences("tgdrive_settings", Context.MODE_PRIVATE)

    var wifiOnly: Boolean
        get() = sp.getBoolean("wifi_only", true)
        set(v) { sp.edit().putBoolean("wifi_only", v).apply() }

    var autoSync: Boolean
        get() = sp.getBoolean("auto_sync", false)
        set(v) { sp.edit().putBoolean("auto_sync", v).apply() }

    /** True once the user has chosen which gallery folders to back up. */
    var backupConfigured: Boolean
        get() = sp.getBoolean("backup_configured", false)
        set(v) { sp.edit().putBoolean("backup_configured", v).apply() }

    /** Highest Telegram message id already indexed; the next refresh only fetches newer ones. */
    var lastMsgId: Long
        get() = sp.getLong("last_msg_id", 0L)
        set(v) { sp.edit().putLong("last_msg_id", v).apply() }

    var apiId: Int
        get() = sp.getInt("api_id", 0)
        set(v) { sp.edit().putInt("api_id", v).apply() }

    var storageId: Long
        get() = sp.getLong("storage_id", 0L)
        set(v) { sp.edit().putLong("storage_id", v).apply() }

    var storageHash: Long
        get() = sp.getLong("storage_hash", 0L)
        set(v) { sp.edit().putLong("storage_hash", v).apply() }

    var accountName: String?
        get() = sp.getString("account_name", null)
        set(v) { sp.edit().putString("account_name", v).apply() }

    var apiHash: String?
        get() = secure.get("api_hash")
        set(v) { secure.put("api_hash", v) }

    var session: String?
        get() = secure.get("session")
        set(v) { secure.put("session", v) }

    val hasSession: Boolean
        get() = apiId != 0 && !apiHash.isNullOrEmpty() && !session.isNullOrEmpty()

    fun clearAccount() {
        secure.clear()
        sp.edit()
            .remove("api_id").remove("storage_id").remove("storage_hash")
            .remove("last_msg_id").remove("account_name")
            .remove("auto_sync").remove("backup_configured")
            .apply()
    }
}
