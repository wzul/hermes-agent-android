package com.wanzul.hermesagent

import android.util.Base64
import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.Session
import com.jcraft.jsch.UserInfo
import java.security.MessageDigest

/**
 * Trust-on-first-use host key pinning.
 *
 * JSch consults the repository during key exchange, BEFORE any credential is sent,
 * so a changed host key refuses the connection instead of leaking the password to
 * whoever is in the middle.
 */
class PinnedHostKeys(private val pinned: String?) : HostKeyRepository {

    var observed: String = ""
        private set
    var type: String = ""
        private set
    var pinnedNow: Boolean = false
        private set
    val checkedPin: String? = pinned

    override fun check(host: String, key: ByteArray?): Int {
        if (key == null) return HostKeyRepository.NOT_INCLUDED
        val fp = fingerprint(key)
        observed = fp
        if (pinned.isNullOrBlank()) {
            pinnedNow = true
            return HostKeyRepository.OK
        }
        return if (pinned == fp) HostKeyRepository.OK else HostKeyRepository.CHANGED
    }

    override fun add(hostkey: HostKey?, ui: UserInfo?) {
        hostkey ?: return
        type = hostkey.type ?: ""
        if (observed.isBlank()) {
            // HostKey.key is the base64 wire blob; hashing the decoded bytes is the
            // same value OpenSSH prints as SHA256:…
            runCatching { observed = fingerprint(Base64.decode(hostkey.key, Base64.DEFAULT)) }
        }
    }

    override fun remove(host: String?, type: String?) = Unit
    override fun remove(host: String?, type: String?, key: ByteArray?) = Unit
    override fun getKnownHostsRepositoryID(): String = "hermes-pinned"
    override fun getHostKey(): Array<HostKey> = emptyArray()
    override fun getHostKey(host: String?, type: String?): Array<HostKey> = emptyArray()

    companion object {
        fun fingerprint(key: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(key)
            val b64 = Base64.encodeToString(digest, Base64.NO_WRAP).trimEnd('=')
            return "SHA256:$b64"
        }
    }
}

object SshTunnel {

    private var session: Session? = null

    @Volatile
    var localPort: Int = 0
        private set

    @Volatile
    var fingerprint: String = ""
        private set

    @Volatile
    var keyType: String = ""
        private set

    var justPinned: Boolean = false
        private set

    data class Outcome(val ok: Boolean, val message: String)

    fun isConnected(): Boolean = session?.isConnected == true

    @Synchronized
    fun connect(cfg: ConnConfig): Outcome {
        disconnect()
        if (cfg.host.isBlank()) return Outcome(false, "Host is empty")

        val jsch = JSch()
        var repo: PinnedHostKeys? = null
        return try {
            if (cfg.auth == "key") {
                if (cfg.privateKey.isBlank()) return Outcome(false, "Private key is empty")
                jsch.addIdentity(
                    "hermes-${cfg.alias}",
                    cfg.privateKey.toByteArray(Charsets.UTF_8),
                    null,
                    cfg.passphrase.toByteArray(Charsets.UTF_8)
                )
            }

            val pinnedRepo = PinnedHostKeys(Prefs.hostPinFor(cfg.host, cfg.port))
            repo = pinnedRepo
            jsch.hostKeyRepository = pinnedRepo

            val s = jsch.getSession(cfg.user, cfg.host, cfg.port)
            if (cfg.auth != "key") s.setPassword(cfg.password)
            // With "no", JSch accepts a CHANGED host key even when the repository says
            // otherwise, so once a pin exists we must run in "yes" mode: an unexpected
            // key then throws during KEX, before any credential is sent.
            s.setConfig("StrictHostKeyChecking", if (pinnedRepo.checkedPin == null) "no" else "yes")
            s.setConfig(
                "PreferredAuthentications",
                if (cfg.auth == "key") "publickey,password,keyboard-interactive"
                else "password,keyboard-interactive,publickey"
            )
            s.serverAliveInterval = 20_000
            s.serverAliveCountMax = 3
            s.connect(15_000)

            var port = -1
            val candidates = listOf(0, cfg.apiPort, 18642, 18643, 18644, 18645)
            for (candidate in candidates) {
                try {
                    port = s.setPortForwardingL("127.0.0.1", candidate, "127.0.0.1", cfg.apiPort)
                    break
                } catch (ignored: Exception) {
                    // port busy on the phone — try the next candidate
                }
            }
            if (port <= 0) {
                s.disconnect()
                return Outcome(false, "Could not bind a loopback port for the tunnel")
            }

            session = s
            localPort = port
            fingerprint = pinnedRepo.observed
            keyType = s.hostKey?.type ?: pinnedRepo.type
            justPinned = pinnedRepo.pinnedNow
            if (pinnedRepo.pinnedNow && fingerprint.isNotBlank()) Prefs.setHostPin(cfg.host, cfg.port, fingerprint)
            Outcome(true, "SSH up, 127.0.0.1:$port -> 127.0.0.1:${cfg.apiPort}")
        } catch (e: Exception) {
            disconnect()
            val msg = e.message ?: e.javaClass.simpleName
            if (msg.contains("HostKey", ignoreCase = true) || msg.contains("changed", ignoreCase = true)) {
                val seen = repo?.observed?.takeIf { it.isNotBlank() } ?: "unknown"
                Outcome(
                    false,
                    "HOST KEY CHANGED — refusing the connection.\nPinned: ${Prefs.hostPinFor(cfg.host, cfg.port)}\nServer offered: $seen\n" +
                        "Use 'Reset pinned host key' in Settings only if you know why it changed."
                )
            } else {
                Outcome(false, msg)
            }
        }
    }

    @Synchronized
    fun disconnect() {
        try {
            session?.disconnect()
        } catch (ignored: Throwable) {
        }
        session = null
        localPort = 0
    }
}