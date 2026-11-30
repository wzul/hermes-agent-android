package com.wanzul.hermesagent

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import org.json.JSONObject

data class ConnConfig(
    val alias: String = "home",
    val host: String = "",
    val port: Int = 22,
    val user: String = "root",
    val auth: String = "password",
    val password: String = "",
    val privateKey: String = "",
    val passphrase: String = "",
    val apiPort: Int = 8642,
    val apiKey: String = ""
) {
    fun toJson(): String = JSONObject()
        .put("alias", alias).put("host", host).put("port", port).put("user", user)
        .put("auth", auth).put("password", password).put("key", privateKey)
        .put("passphrase", passphrase).put("apiPort", apiPort).put("apiKey", apiKey)
        .toString()

    companion object {
        fun fromJson(raw: String?): ConnConfig {
            if (raw.isNullOrBlank()) return ConnConfig()
            return try {
                val o = JSONObject(raw)
                ConnConfig(
                    alias = o.optString("alias", "home"),
                    host = o.optString("host", ""),
                    port = o.optInt("port", 22),
                    user = o.optString("user", "root"),
                    auth = o.optString("auth", "password"),
                    password = o.optString("password", ""),
                    privateKey = o.optString("key", ""),
                    passphrase = o.optString("passphrase", ""),
                    apiPort = o.optInt("apiPort", 8642),
                    apiKey = o.optString("apiKey", "")
                )
            } catch (t: Throwable) {
                ConnConfig()
            }
        }
    }
}

/**
 * Credentials and connection settings live in EncryptedSharedPreferences.
 * Falls back to private-mode prefs only if the keystore backend is unusable
 * (some emulators), so the app still starts instead of crashing.
 */
object Prefs {
    private lateinit var sp: SharedPreferences
    private var encrypted = false

    fun init(ctx: Context) {
        if (::sp.isInitialized) return
        sp = try {
            val master = MasterKey.Builder(ctx)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            val e = EncryptedSharedPreferences.create(
                ctx,
                "hermes_secure",
                master,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
            encrypted = true
            e
        } catch (t: Throwable) {
            ctx.getSharedPreferences("hermes_local", Context.MODE_PRIVATE)
        }
    }

    fun isEncrypted(): Boolean = encrypted

    var config: ConnConfig
        get() = ConnConfig.fromJson(sp.getString("config", null))
        set(value) = sp.edit().putString("config", value.toJson()).apply()

    var hostPin: String?
        get() = sp.getString("host_pin", null)?.takeIf { it.isNotBlank() }
        set(value) = sp.edit().putString("host_pin", value ?: "").apply()

    var lastSessionId: String?
        get() = sp.getString("last_session", null)?.takeIf { it.isNotBlank() }
        set(value) = sp.edit().putString("last_session", value ?: "").apply()

    /** Pins are per endpoint: switching to another server must not inherit the old key. */
    fun hostPinFor(host: String, port: Int): String? =
        sp.getString(pinKey(host, port), null)?.takeIf { it.isNotBlank() }

    fun setHostPin(host: String, port: Int, fp: String?) {
        sp.edit().putString(pinKey(host, port), fp ?: "").apply()
    }

    fun clearHostPin(host: String, port: Int) {
        sp.edit().remove(pinKey(host, port)).apply()
    }

    private fun pinKey(host: String, port: Int) = "pin_${host.trim().lowercase()}_$port"
}
