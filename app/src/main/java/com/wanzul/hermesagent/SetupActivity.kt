package com.wanzul.hermesagent

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.jcraft.jsch.JSch
import com.jcraft.jsch.KeyPair
import com.wanzul.hermesagent.databinding.ActivitySetupBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

class SetupActivity : AppCompatActivity() {

    private lateinit var b: ActivitySetupBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivitySetupBinding.inflate(layoutInflater)
        setContentView(b.root)

        val cfg = Prefs.config
        b.editAlias.setText(cfg.alias)
        b.editHost.setText(cfg.host)
        b.editPort.setText(cfg.port.toString())
        b.editUser.setText(cfg.user)
        b.editPassword.setText(cfg.password)
        b.editKey.setText(cfg.privateKey)
        b.editPassphrase.setText(cfg.passphrase)
        b.editWorkdir.setText(cfg.workdir)
        if (cfg.auth == "key") b.radioKey.isChecked = true else b.radioPassword.isChecked = true
        applyAuthVisibility()

        b.authGroup.setOnCheckedChangeListener { _, _ -> applyAuthVisibility() }

        showPin(cfg.host, cfg.port)

        b.btnGenKey.setOnClickListener { generateKey() }
        b.btnShowPub.setOnClickListener { showPublicOfPastedKey() }
        b.btnCopyPub.setOnClickListener { copyPubKey() }

        b.btnResetHostKey.setOnClickListener {
            val host = b.editHost.text?.toString()?.trim().orEmpty()
            val port = b.editPort.text?.toString()?.toIntOrNull() ?: 22
            Prefs.clearHostPin(host, port)
            showPin(host, port, cleared = true)
        }

        b.btnTest.setOnClickListener {
            val cfg2 = readForm()
            if (cfg2 == null) {
                b.textStatus.text = "Host is required."
                return@setOnClickListener
            }
            b.btnTest.isEnabled = false
            b.textStatus.text = "Connecting…"
            lifecycleScope.launch {
                val (ok, msg) = AgentController.probe(cfg2)
                b.textStatus.text = msg
                b.btnTest.isEnabled = true
                if (ok) Prefs.config = cfg2.copy()
                showPin(cfg2.host, cfg2.port)
            }
        }

        b.btnSave.setOnClickListener {
            val cfg2 = readForm() ?: run {
                b.textStatus.text = "Host is required."
                return@setOnClickListener
            }
            Prefs.config = cfg2
            b.textStatus.text = "Saved. Connecting…"
            AgentController.disconnect()
            AgentController.connect { ok, msg ->
                runOnUiThread {
                    b.textStatus.text = msg
                    if (ok) {
                        startActivity(Intent(this@SetupActivity, MainActivity::class.java))
                        finish()
                    }
                }
            }
        }
    }

    private fun generateKey() {
        b.btnGenKey.isEnabled = false
        b.textStatus.text = "Generating an ed25519 key…"
        lifecycleScope.launch {
            val generated = withContext(Dispatchers.IO) {
                runCatching {
                    val jsch = JSch()
                    // EdDSA needs Bouncy Castle at runtime; if a device still cannot
                    // provide it, an RSA key works everywhere instead of dead-ending.
                    val kp = runCatching { KeyPair.genKeyPair(jsch, KeyPair.ED25519) }
                        .getOrElse { KeyPair.genKeyPair(jsch, KeyPair.RSA, 3072) }
                    // PEM writePrivateKey() throws UnsupportedOperationException for
                    // EdDSA; the OpenSSH v1 form is the one ssh-keygen itself writes.
                    val priv = ByteArrayOutputStream().use { os ->
                        kp.writeOpenSSHv1PrivateKey(os, null)
                        os.toString("UTF-8")
                    }
                    val pub = ByteArrayOutputStream().use { os ->
                        kp.writePublicKey(os, "hermes-android@${Build.MODEL}")
                        os.toString("UTF-8").trim()
                    }
                    priv to pub
                }
            }
            b.btnGenKey.isEnabled = true
            generated.onSuccess { (priv, pub) ->
                b.radioKey.isChecked = true
                b.editKey.setText(priv)
                applyAuthVisibility()
                b.textPubKey.text = pub
                b.textPubKey.visibility = View.VISIBLE
                b.btnCopyPub.visibility = View.VISIBLE
                b.textStatus.text =
                    "Key ready. Add the public key to ~/.ssh/authorized_keys on the server, then Test."
            }.onFailure {
                b.textStatus.text = "Key generation failed: ${it.message}"
            }
        }
    }

    private fun showPublicOfPastedKey() {
        val priv = b.editKey.text?.toString().orEmpty()
        if (priv.isBlank()) {
            b.textStatus.text = "Paste a private key first."
            return
        }
        val pass = b.editPassphrase.text?.toString()?.takeIf { it.isNotBlank() }
        val derived = runCatching {
            val jsch = JSch()
            val kp = KeyPair.load(
                jsch,
                priv.toByteArray(Charsets.UTF_8),
                if (pass != null) pass.toByteArray(Charsets.UTF_8) else null
            )
            val blob = kp.publicKeyBlob
            val type = kp.keyTypeString.ifBlank { "ssh-ed25519" }
            val b64 = android.util.Base64.encodeToString(blob, android.util.Base64.NO_WRAP)
            "${type} $b64 hermes-android@${Build.MODEL}" to
                PinnedHostKeys.fingerprint(blob)
        }
        derived.onSuccess { (pub, fp) ->
            b.textPubKey.text = "$fp" + "\n\n" + pub
            b.textPubKey.visibility = View.VISIBLE
            b.btnCopyPub.visibility = View.VISIBLE
            b.textStatus.text =
                "This is the public half of the key above. It must be a line in " +
                    "~/.ssh/authorized_keys on the server before the connection can succeed."
        }.onFailure {
            b.textStatus.text = "Could not read that private key: ${it.message}"
        }
    }

    private fun copyPubKey() {
        val pub = b.textPubKey.text?.toString().orEmpty()
            .lines().lastOrNull { it.startsWith("ssh-") || it.startsWith("ecdsa-") }
            .orEmpty()
        if (pub.isBlank()) return
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("Hermes public key", pub))
        b.textStatus.text = "Public key copied."
    }

    private fun showPin(host: String, port: Int, cleared: Boolean = false) {
        val pin = Prefs.hostPinFor(host, port)
        b.textFingerprint.text = when {
            cleared -> "Pin cleared for $host:$port. The next connection pins the key it sees."
            pin != null -> "Pinned host key for $host:$port\n$pin\nA changed key is refused before any credential is sent."
            else -> "No host key pinned yet for $host:$port. The first successful connection pins it."
        }
    }

    private fun applyAuthVisibility() {
        val keyMode = b.radioKey.isChecked
        b.layPassword.visibility = if (keyMode) View.GONE else View.VISIBLE
        b.layKey.visibility = if (keyMode) View.VISIBLE else View.GONE
        b.layPassphrase.visibility = if (keyMode) View.VISIBLE else View.GONE
    }

    private fun readForm(): ConnConfig? {
        val host = b.editHost.text?.toString()?.trim().orEmpty()
        if (host.isBlank()) return null
        return ConnConfig(
            alias = b.editAlias.text?.toString()?.trim().orEmpty().ifBlank { "home" },
            host = host,
            port = b.editPort.text?.toString()?.toIntOrNull() ?: 22,
            user = b.editUser.text?.toString()?.trim().orEmpty().ifBlank { "root" },
            auth = if (b.radioKey.isChecked) "key" else "password",
            password = b.editPassword.text?.toString().orEmpty(),
            privateKey = b.editKey.text?.toString().orEmpty(),
            passphrase = b.editPassphrase.text?.toString().orEmpty(),
            workdir = b.editWorkdir.text?.toString()?.trim().orEmpty(),
            hermesBin = Prefs.config.hermesBin.ifBlank { "hermes" }
        )
    }
}