package com.wanzul.hermesagent

import android.content.Context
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
    val workdir: String = "",
    val hermesBin: String = "hermes"
) {
    fun toJson(): String = JSONObject()
        .put("alias", alias).put("host", host).put("port", port).put("user", user)
        .put("auth", auth).put("password", password).put("key", privateKey)
        .put("passphrase", passphrase).put("workdir", workdir).put("bin", hermesBin)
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
                    workdir = o.optString("workdir", ""),
                    hermesBin = o.optString("bin", "hermes")
                )
            } catch (t: Throwable) {
                ConnConfig()
            }
        }
    }
}

/**
 * Connection settings live in [SecretStore] — a Keystore-backed AES-GCM store —
 * so the SSH password and private key never sit in plain SharedPreferences.
 * (androidx.security:security-crypto is deprecated, hence the hand-rolled store.)
 */
object Prefs {
    fun init(ctx: Context) = SecretStore.init(ctx)

    fun isEncrypted(): Boolean = SecretStore.isEncrypted()

    var config: ConnConfig
        get() = ConnConfig.fromJson(SecretStore.get("config"))
        set(value) = SecretStore.put("config", value.toJson())

    var lastSessionId: String?
        get() = SecretStore.get("last_session")?.takeIf { it.isNotBlank() }
        set(value) = SecretStore.put("last_session", value ?: "")

    fun lastSessionFor(profile: String?): String? =
        SecretStore.get("last_session_${profile ?: "default"}")?.takeIf { it.isNotBlank() }

    fun setLastSessionFor(profile: String?, id: String?) {
        SecretStore.put("last_session_${profile ?: "default"}", id ?: "")
    }

    /** Pins are per endpoint: switching to another server must not inherit the old key. */
    fun hostPinFor(host: String, port: Int): String? =
        SecretStore.get(pinKey(host, port))?.takeIf { it.isNotBlank() }

    fun setHostPin(host: String, port: Int, fp: String?) {
        SecretStore.put(pinKey(host, port), fp ?: "")
    }

    fun clearHostPin(host: String, port: Int) {
        SecretStore.put(pinKey(host, port), null)
    }

    private fun pinKey(host: String, port: Int) = "pin_${host.trim().lowercase()}_$port"
}