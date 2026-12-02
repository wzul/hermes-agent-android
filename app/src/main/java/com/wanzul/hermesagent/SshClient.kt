package com.wanzul.hermesagent

import android.util.Base64
import com.jcraft.jsch.ChannelExec
import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.Session
import com.jcraft.jsch.UserInfo
import java.io.BufferedReader
import java.io.ByteArrayInputStream
import java.io.InputStreamReader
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

/**
 * One SSH connection, used purely as a transport: every Hermes operation is a
 * remote command whose stdout we stream back. No port forwarding, no extra
 * listener on either side — sshd is the only door and the only credential.
 */
object SshClient {

    private var session: Session? = null

    @Volatile
    var fingerprint: String = ""
        private set

    @Volatile
    var keyType: String = ""
        private set

    var justPinned: Boolean = false
        private set

    @Volatile
    private var active: ChannelExec? = null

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
            if (cfg.auth != "key") s.setPassword(cfg.password.toByteArray(Charsets.UTF_8))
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

            session = s
            fingerprint = pinnedRepo.observed
            keyType = s.hostKey?.type ?: pinnedRepo.type
            justPinned = pinnedRepo.pinnedNow
            if (pinnedRepo.pinnedNow && fingerprint.isNotBlank()) {
                Prefs.setHostPin(cfg.host, cfg.port, fingerprint)
            }
            Outcome(true, "SSH connected as ${cfg.user}@${cfg.host}")
        } catch (e: Throwable) {
            disconnect()
            val msg = e.message ?: e.javaClass.simpleName
            if (msg.contains("HostKey", ignoreCase = true) || msg.contains("changed", ignoreCase = true)) {
                val seen = repo?.observed?.takeIf { it.isNotBlank() } ?: "unknown"
                Outcome(
                    false,
                    "HOST KEY CHANGED — refusing the connection.\n" +
                        "Pinned: ${Prefs.hostPinFor(cfg.host, cfg.port)}\n" +
                        "Server offered: $seen\n" +
                        "Use 'Reset pinned host key' in Settings only if you know why it changed."
                )
            } else {
                val hint = when {
                    msg.contains("Auth fail", ignoreCase = true) && cfg.auth != "key" ->
                        "\n\nThe server refused password authentication. Most hosts disable it " +
                            "(PasswordAuthentication no) — use a private key: Settings → Generate key."
                    msg.contains("Auth fail", ignoreCase = true) ->
                        "\n\nThe server refused this key. In Settings tap \"Show public key of the key above\", " +
                            "then add that line to ~/.ssh/authorized_keys for ${cfg.user} on the server."
                    msg.contains("UnknownHost", ignoreCase = true) ||
                        msg.contains("Connection refused", ignoreCase = true) ||
                        msg.contains("timeout", ignoreCase = true) ->
                        "\n\nCheck the host, the SSH port, and that the phone can reach it (VPN up?)."
                    else -> ""
                }
                Outcome(false, msg + hint)
            }
        }
    }

    @Synchronized
    fun disconnect() {
        cancelActive()
        try {
            session?.disconnect()
        } catch (ignored: Throwable) {
        }
        session = null
    }

    /** Stops the running remote command; sshd then HUP's the process group. */
    fun cancelActive() {
        try {
            active?.disconnect()
        } catch (ignored: Throwable) {
        }
        active = null
    }

    /**
     * Runs [command] and streams stdout line by line. [stdin] is fed then closed
     * (used for `--query-file -`, so a prompt never touches shell quoting).
     * Blocking — call from an IO dispatcher.
     */
    fun exec(
        command: String,
        stdin: String? = null,
        onOut: (String) -> Unit,
        onErr: (String) -> Unit = {}
    ): Int {
        val s = session ?: throw IllegalStateException("SSH is not connected")
        if (!s.isConnected) throw IllegalStateException("SSH session dropped")

        val ch = s.openChannel("exec") as ChannelExec
        ch.setCommand(command)
        ch.setPty(false)
        if (stdin != null) {
            ch.setInputStream(ByteArrayInputStream(stdin.toByteArray(Charsets.UTF_8)))
        }
        val errStream = ch.errStream
        val outStream = ch.inputStream
        active = ch
        ch.connect(15_000)

        val errThread = Thread {
            runCatching {
                BufferedReader(InputStreamReader(errStream, Charsets.UTF_8)).use { r ->
                    r.forEachLine { line -> if (line.isNotBlank()) onErr(line) }
                }
            }
        }.apply { isDaemon = true; start() }

        try {
            BufferedReader(InputStreamReader(outStream, Charsets.UTF_8)).use { r ->
                r.forEachLine { line -> onOut(line) }
            }
            errThread.join(2_000)
            // JSch reports exit-status asynchronously: poll briefly after EOF instead of
            // reading -1 and mistaking a failed turn for a successful one.
            var code = ch.exitStatus
            val deadline = System.currentTimeMillis() + 3_000
            while (code < 0 && System.currentTimeMillis() < deadline) {
                Thread.sleep(50)
                code = ch.exitStatus
            }
            return code
        } finally {
            runCatching { ch.disconnect() }
            if (active === ch) active = null
        }
    }

    /** Same as [exec] but collects everything; for short control commands. */
    fun capture(command: String, stdin: String? = null): Triple<Int, String, String> {
        val out = StringBuilder()
        val err = StringBuilder()
        val code = exec(command, stdin, onOut = { out.appendLine(it) }, onErr = { err.appendLine(it) })
        return Triple(code, out.toString(), err.toString())
    }

    /** Uploads bytes over the same SSH connection; returns the remote path. */
    fun upload(bytes: ByteArray, fileName: String): String {
        val s = session ?: throw IllegalStateException("SSH is not connected")
        if (!s.isConnected) throw IllegalStateException("SSH session dropped")
        val safe = fileName.replace(Regex("[^A-Za-z0-9._-]"), "_").take(60).ifBlank { "upload" }
        val dir = "/tmp/hermes-uploads"
        val remote = "$dir/${System.currentTimeMillis()}-$safe"
        val sftp = s.openChannel("sftp") as ChannelSftp
        sftp.connect(15_000)
        try {
            runCatching { sftp.mkdir(dir) }
            sftp.put(ByteArrayInputStream(bytes), remote)
        } finally {
            runCatching { sftp.disconnect() }
        }
        return remote
    }

    /** POSIX-quotes a value for a remote shell. */
    fun q(value: String): String = "'" + value.replace("'", "'\\''") + "'"
}