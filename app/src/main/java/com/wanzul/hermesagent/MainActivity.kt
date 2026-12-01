package com.wanzul.hermesagent

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.inputmethod.EditorInfo
import android.widget.Toast
import androidx.activity.addCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.GravityCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.wanzul.hermesagent.databinding.ActivityMainBinding
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var b: ActivityMainBinding
    private lateinit var chat: ChatAdapter
    private lateinit var sessions: SessionAdapter
    private lateinit var bots: BotAdapter
    private var lastCount = 0

    private val notifPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)

        if (Prefs.config.host.isBlank()) {
            startActivity(android.content.Intent(this, SetupActivity::class.java))
            finish()
            return
        }
        askNotificationsIfNeeded()

        b.toolbar.setNavigationOnClickListener { b.drawer.openDrawer(GravityCompat.START) }
        b.modelChip.text = "connecting…"

        // SSH turns are non-interactive: Hermes has no human to ask, so approvals never surface here.
        chat = ChatAdapter { _, _ -> }
        b.messages.layoutManager = LinearLayoutManager(this).apply { stackFromEnd = true }
        b.messages.adapter = chat

        sessions = SessionAdapter(
            onClick = { s ->
                AgentController.openSession(s.id)
                b.drawer.closeDrawer(GravityCompat.START)
            },
            onLongClick = { s -> sessionActions(s) }
        )
        b.sessionList.layoutManager = LinearLayoutManager(this)
        b.sessionList.adapter = sessions

        bots = BotAdapter { profile ->
            AgentController.openBot(profile)
            b.drawer.closeDrawer(GravityCompat.START)
            toast("Bot: ${profile.name}")
        }
        b.botList.layoutManager = LinearLayoutManager(this)
        b.botList.adapter = bots

        b.rowNewSession.setOnClickListener {
            AgentController.newSession()
            b.drawer.closeDrawer(GravityCompat.START)
            b.input.requestFocus()
        }
        b.tabBots.setOnClickListener { showTab(bots = true) }
        b.tabSessions.setOnClickListener { showTab(bots = false) }
        b.tabBots.setOnLongClickListener {
            AgentController.useDefaultAgent()
            showTab(bots = false)
            toast("Kembali ke default agent")
            true
        }
        b.rowCapabilities.setOnClickListener {
            b.drawer.closeDrawer(GravityCompat.START)
            startActivity(
                PanelActivity.intent(
                    this, "Capabilities",
                    listOf("Toolsets", "Skills"),
                    listOf("tools list", "skills list")
                )
            )
        }
        b.rowAgentConfig.setOnClickListener {
            b.drawer.closeDrawer(GravityCompat.START)
            startActivity(
                PanelActivity.intent(
                    this, "Agent config",
                    listOf("Version", "Model", "Config"),
                    listOf("--version", "config get model.default", "config show")
                )
            )
        }
        b.rowKanban.setOnClickListener {
            b.drawer.closeDrawer(GravityCompat.START)
            startActivity(
                PanelActivity.intent(
                    this, "Kanban",
                    listOf("Boards", "Tasks"),
                    listOf("kanban boards", "kanban list")
                )
            )
        }
        b.btnSettings.setOnClickListener { openSetup() }
        b.errorBanner.setOnClickListener { openSetup() }
        b.btnReconnect.setOnClickListener {
            b.drawer.closeDrawer(GravityCompat.START)
            AgentController.connect { ok, msg -> toast(if (ok) "Connected" else msg) }
        }

        b.btnSend.setOnClickListener {
            if (AgentController.busy.value) AgentController.stop() else submit()
        }
        b.input.setOnEditorActionListener { v, action, _ ->
            if (action == EditorInfo.IME_ACTION_SEND) {
                submit(); v.text = ""; true
            } else false
        }

        wireBackNavigation()
        observe()
        if (AgentController.link.value != Link.READY) {
            AgentController.connect { ok, msg -> if (!ok) toast(msg) }
        }
    }

    private fun sessionActions(s: SessionInfo) {
        val choices = arrayOf("Rename", "Delete", "Cancel")
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(s.title)
            .setItems(choices) { _, which ->
                when (which) {
                    0 -> renameDialog(s)
                    1 -> confirmDelete(s)
                }
            }
            .show()
    }

    private fun renameDialog(s: SessionInfo) {
        val input = android.widget.EditText(this).apply {
            setText(s.title)
            setSelection(text.length)
        }
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Rename session")
            .setView(input)
            .setPositiveButton("Save") { _, _ ->
                val title = input.text?.toString()?.trim().orEmpty()
                if (title.isNotBlank()) {
                    AgentController.renameSession(s.id, title)
                    toast("Renamed")
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun confirmDelete(s: SessionInfo) {
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Delete session?")
            .setMessage("${s.title}\n\nThis removes the stored transcript on the host.")
            .setPositiveButton("Delete") { _, _ ->
                AgentController.deleteSession(s.id)
                toast("Deleted")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showTab(bots: Boolean) {
        b.sessionList.visibility = if (bots) android.view.View.GONE else android.view.View.VISIBLE
        b.botList.visibility = if (bots) android.view.View.VISIBLE else android.view.View.GONE
        b.tabBots.setTextColor(
            ContextCompat.getColor(this, if (bots) R.color.text else R.color.muted)
        )
        b.tabSessions.setTextColor(
            ContextCompat.getColor(this, if (bots) R.color.muted else R.color.text)
        )
        if (bots && AgentController.profiles.value.isEmpty()) AgentController.loadProfiles()
    }

    private fun submit() {
        val text = b.input.text?.toString().orEmpty()
        if (text.isBlank()) return
        if (AgentController.link.value != Link.READY) {
            // Keep the draft: the user retries as soon as the tunnel is up.
            toast("Connecting…")
            AgentController.connect { ok, msg -> if (!ok) toast(msg) }
            return
        }
        b.input.setText("")
        AgentController.send(text)
    }

    private fun openSetup() {
        startActivity(android.content.Intent(this, SetupActivity::class.java))
        b.drawer.closeDrawer(GravityCompat.START)
    }

    private fun observe() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    AgentController.messages.collect { list ->
                        chat.submitList(list)
                        if (list.size != lastCount) {
                            lastCount = list.size
                            if (list.isNotEmpty()) {
                                b.messages.post {
                                    b.messages.scrollToPosition(chat.itemCount - 1)
                                }
                            }
                        } else if (list.isNotEmpty()) {
                            b.messages.post {
                                val lm = b.messages.layoutManager as LinearLayoutManager
                                if (lm.findLastVisibleItemPosition() >= chat.itemCount - 3) {
                                    b.messages.scrollToPosition(chat.itemCount - 1)
                                }
                            }
                        }
                        b.emptyState.visibility = if (list.isEmpty()) android.view.View.VISIBLE
                        else android.view.View.GONE
                    }
                }
                launch {
                    AgentController.sessions.collect { sessions.submitList(SessionAdapter.build(it)) }
                }
                launch {
                    AgentController.profiles.collect { bots.submitList(it) }
                }
                launch {
                    AgentController.link.collect { link ->
                        b.modelChip.text = when (link) {
                            Link.DISCONNECTED -> "offline · ${AgentController.model.value.ifBlank { "hermes" }}"
                            Link.CONNECTING -> "connecting…"
                            Link.READY -> AgentController.model.value.ifBlank { "hermes" }
                            Link.ERROR -> "connection error"
                        }
                        b.linkDot.setTextColor(
                            ContextCompat.getColor(
                                this@MainActivity,
                                when (link) {
                                    Link.READY -> R.color.green
                                    Link.CONNECTING -> R.color.gold
                                    Link.ERROR -> R.color.red
                                    Link.DISCONNECTED -> R.color.muted
                                }
                            )
                        )
                        val failed = link == Link.ERROR
                        b.errorBanner.visibility =
                            if (failed) android.view.View.VISIBLE else android.view.View.GONE
                        if (failed) {
                            b.bannerText.text = AgentController.detail.value
                                .ifBlank { "connection failed" }
                        }
                    }
                }
                launch {
                    AgentController.detail.collect { detail ->
                        if (b.errorBanner.visibility == android.view.View.VISIBLE) {
                            b.bannerText.text = detail.ifBlank { "connection failed" }
                        }
                    }
                }
                launch {
                    AgentController.model.collect { model ->
                        if (AgentController.link.value == Link.READY) {
                            b.modelChip.text = model.ifBlank { "hermes" }
                        }
                    }
                }
                launch {
                    AgentController.busy.collect { busy ->
                        b.btnSend.alpha = if (busy) 0.55f else 1f
                        b.btnSend.contentDescription = if (busy) "Stop" else "Send"
                        if (busy) AgentService.start(this@MainActivity)
                        else AgentService.stop(this@MainActivity)
                    }
                }
                launch {
                    AgentController.detail.collect { b.connLabel.text = it.ifBlank { "disconnected" } }
                }
            }
        }

        b.toolbar.setOnClickListener {
            b.messages.post {
                if (chat.itemCount > 0) b.messages.scrollToPosition(chat.itemCount - 1)
            }
        }
    }

    private fun toast(s: String) = Toast.makeText(this, s.take(220), Toast.LENGTH_LONG).show()

    private fun askNotificationsIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun wireBackNavigation() {
        onBackPressedDispatcher.addCallback(this) {
            if (b.drawer.isDrawerOpen(GravityCompat.START)) {
                b.drawer.closeDrawer(GravityCompat.START)
            } else {
                isEnabled = false
                onBackPressedDispatcher.onBackPressed()
            }
        }
    }
}