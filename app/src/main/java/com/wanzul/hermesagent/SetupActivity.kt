package com.wanzul.hermesagent

import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.wanzul.hermesagent.databinding.ActivitySetupBinding
import kotlinx.coroutines.launch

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
        b.editApiPort.setText(cfg.apiPort.toString())
        b.editApiKey.setText(cfg.apiKey)
        if (cfg.auth == "key") b.radioKey.isChecked = true else b.radioPassword.isChecked = true
        applyAuthVisibility()

        b.authGroup.setOnCheckedChangeListener { _, _ -> applyAuthVisibility() }

        showPin(cfg.host, cfg.port)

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
            apiPort = b.editApiPort.text?.toString()?.toIntOrNull() ?: 8642,
            apiKey = b.editApiKey.text?.toString()?.trim().orEmpty()
        )
    }
}