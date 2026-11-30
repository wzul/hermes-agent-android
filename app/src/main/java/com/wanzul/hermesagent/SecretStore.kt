package com.wanzul.hermesagent

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Replacement for `androidx.security:security-crypto`, which Google deprecated
 * (EncryptedSharedPreferences and MasterKey are both marked deprecated in 1.1.0).
 *
 * One AES-256-GCM key lives in the Android Keystore and encrypts each value that
 * goes into ordinary SharedPreferences. The IV is prepended to the ciphertext.
 * If the Keystore is unavailable (some emulators), values are stored unencrypted
 * and [isEncrypted] reports false so the UI can say so.
 */
object SecretStore {
    private const val FILE = "hermes_store"
    private const val ALIAS = "hermes.prefs.v1"
    private const val IV_BYTES = 12

    private lateinit var sp: SharedPreferences
    private var key: SecretKey? = null

    fun init(ctx: Context) {
        if (::sp.isInitialized) return
        sp = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        key = runCatching { loadOrCreateKey() }.getOrNull()
    }

    fun isEncrypted(): Boolean = key != null

    fun get(name: String): String? {
        val raw = sp.getString(name, null) ?: return null
        if (raw.isEmpty()) return null
        val k = key ?: return raw
        return runCatching { decrypt(k, raw) }.getOrNull()
    }

    fun put(name: String, value: String?) {
        if (value == null) {
            sp.edit().remove(name).apply()
            return
        }
        val k = key
        sp.edit().putString(name, if (k != null) encrypt(k, value) else value).apply()
    }

    private fun loadOrCreateKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(
                ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return generator.generateKey()
    }

    private fun encrypt(k: SecretKey, plain: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, k)
        val iv = cipher.iv
        val body = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(iv + body, Base64.NO_WRAP)
    }

    private fun decrypt(k: SecretKey, data: String): String {
        val all = Base64.decode(data, Base64.NO_WRAP)
        require(all.size > IV_BYTES) { "ciphertext too short" }
        val iv = all.copyOfRange(0, IV_BYTES)
        val body = all.copyOfRange(IV_BYTES, all.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, k, GCMParameterSpec(128, iv))
        return String(cipher.doFinal(body), Charsets.UTF_8)
    }
}
