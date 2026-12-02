package com.wanzul.hermesagent

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.addCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.content.ContextCompat
import androidx.core.view.GravityCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.wanzul.hermesagent.databinding.ActivityMainBinding
import com.wanzul.hermesagent.ui.ChatScreen
import com.wanzul.hermesagent.ui.ChatUiState
import com.wanzul.hermesagent.ui.HermesTheme
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    private lateinit var b: ActivityMainBinding
    private lateinit var sessions: SessionAdapter
    private lateinit var bots: BotAdapter
    private var pendingImage: String? = null
    private var pendingImageName: String? = null

    /** The chat surface is Compose; the activity pushes values into it. */
    private val chatState = mutableStateOf(ChatUiState())

    private val notifPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    private val pickImage = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        val name = queryName(uri) ?: "image"
        update { it.copy(attachment = "uploading $name…") }
        lifecycleScope.launch {
            val uploaded = withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching {
                    val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() }
                        ?: error("could not read the file")
                    AgentController.uploadAttachment(bytes, name)
                }
            }
            uploaded.onSuccess { path ->
                pendingImage = path
                pendingImageName = name
                update { it.copy(attachment = name) }
            }.onFailure {
                pendingImage = null
                pendingImageName = null
                update { it.copy(attachment = null) }
                toast("Upload failed: ${it.message}")
            }
        }
    }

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

        b.chatView.setViewCompositionStrategy(
            ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed
        )
        b.chatView.setContent {
            HermesTheme {
                ChatScreen(
                    state = chatState.value,
                    onSend = { text -> submit(text) },
                    onStop = { AgentController.stop() },
                    onAttach = { pickImage.launch(arrayOf("image/*")) },
                    onClearAttachment = {
                        pendingImage = null
                        pendingImageName = null
                        update { it.copy(attachment = null) }
                    },
                    onSettings = { openSetup() },
                    onLongPress = { msg -> messageActions(msg) },
                    onDraftChange = { text -> update { it.copy(draft = text) } }
                )
            }
        }

        b.toolbar.setNavigationOnClickListener { b.drawer.openDrawer(GravityCompat.START) }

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
                    listOf("tools list", "skills list"),
                    listOf("Enable toolset", "Disable toolset"),
                    listOf("tools enable %s", "tools disable %s")
                )
            )
        }
        b.rowAgentConfig.setOnClickListener {
            b.drawer.closeDrawer(GravityCompat.START)
            startActivity(
                PanelActivity.intent(
                    this, "Agent config",
                    listOf("Version", "Model", "Config"),
                    listOf("--version", "config get model.default", "config show"),
                    listOf("Set model"),
                    listOf("config set model.default %s")
                )
            )
        }
        b.rowKanban.setOnClickListener {
            b.drawer.closeDrawer(GravityCompat.START)
            startActivity(
                PanelActivity.intent(
                    this, "Kanban",
                    listOf("Boards", "Tasks"),
                    listOf("kanban boards", "kanban list"),
                    listOf("Claim task", "Complete task", "Comment"),
                    listOf("kanban claim %s", "kanban complete %s", "kanban comment %s %s2")
                )
            )
        }
        b.btnSettings.setOnClickListener { openSetup() }
        b.btnReconnect.setOnClickListener {
            b.drawer.closeDrawer(GravityCompat.START)
            runCatching {
                AgentController.connect { ok, msg -> toast(if (ok) "Connected" else msg) }
            }.onFailure { toast("reconnect failed: ${it.javaClass.simpleName}: ${it.message}") }
        }

        showLastCrashIfAny()
        wireBackNavigation()
        observe()
        if (AgentController.link.value != Link.READY) {
            runCatching {
                AgentController.connect { ok, msg -> if (!ok) toast(msg) }
            }.onFailure { toast("connect failed: ${it.javaClass.simpleName}: ${it.message}") }
        }
    }

    /** A crash recorded on the previous run is shown here, with the frame that broke. */
    private fun showLastCrashIfAny() {
        val trace = CrashLog.read(this) ?: return
        val head = trace.lineSequence()
            .drop(1)
            .firstOrNull { it.isNotBlank() && !it.startsWith("thread=") }
            ?: trace.take(160)
        update {
            it.copy(
                messages = it.messages + UiMsg(
                    key = Long.MIN_VALUE + 1,
                    kind = MsgKind.NOTE,
                    text = "last crash · $head\n(long-press to copy the full trace)"
                )
            )
        }
    }

    private fun update(block: (ChatUiState) -> ChatUiState) {
        chatState.value = block(chatState.value)
    }

    private fun messageActions(msg: UiMsg) {
        val items = if (msg.kind == MsgKind.USER) {
            arrayOf("Copy", "Edit & resend", "Cancel")
        } else {
            arrayOf("Copy", "Cancel")
        }
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setItems(items) { _, which ->
                when (items[which]) {
                    "Copy" -> {
                        val cm = getSystemService(android.content.Context.CLIPBOARD_SERVICE)
                            as android.content.ClipboardManager
                        val body = CrashLog.read(this)
                            ?.takeIf { msg.kind == MsgKind.NOTE && msg.key == Long.MIN_VALUE + 1 }
                            ?: msg.text
                        cm.setPrimaryClip(
                            android.content.ClipData.newPlainText("Hermes", body)
                        )
                        toast("Copied")
                    }
                    "Edit & resend" -> update {
                        it.copy(draft = msg.text, draftTick = it.draftTick + 1)
                    }
                }
            }
            .show()
    }

    private fun queryName(uri: android.net.Uri): String? {
        val cursor = contentResolver.query(uri, null, null, null, null) ?: return null
        cursor.use {
            val idx = it.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && it.moveToFirst()) return it.getString(idx)
        }
        return null
    }

    private fun sessionActions(s: SessionInfo) {
        val choices = arrayOf("Rename", "Pin", "Unpin", "Delete", "Cancel")
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(s.title)
            .setItems(choices) { _, which ->
                when (which) {
                    0 -> renameDialog(s)
                    1 -> { AgentController.pinSession(s.id, true); toast("Pinned") }
                    2 -> { AgentController.pinSession(s.id, false); toast("Unpinned") }
                    3 -> confirmDelete(s)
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

    private fun submit(text: String) {
        if (text.isBlank()) return
        if (AgentController.link.value != Link.READY) {
            // Keep the draft: the user retries as soon as the tunnel is up.
            toast("Connecting…")
            AgentController.connect { ok, msg -> if (!ok) toast(msg) }
            return
        }
        update { it.copy(draft = "") }
        AgentController.send(text, pendingImage)
        pendingImage = null
        pendingImageName = null
        update { it.copy(attachment = null) }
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
                        update { it.copy(messages = list) }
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
                        update {
                            it.copy(
                                link = link,
                                statusLine = when (link) {
                                    Link.DISCONNECTED ->
                                        "offline · ${AgentController.model.value.ifBlank { "hermes" }}"
                                    Link.CONNECTING -> "connecting…"
                                    Link.READY -> AgentController.model.value.ifBlank { "hermes" }
                                    Link.ERROR -> "connection error"
                                },
                                error = if (link == Link.ERROR) {
                                    it.error ?: "connection failed"
                                } else null
                            )
                        }
                    }
                }
                launch {
                    AgentController.detail.collect { detail ->
                        update {
                            it.copy(
                                statusLine = detail.ifBlank { it.statusLine },
                                error = if (it.link == Link.ERROR) {
                                    detail.ifBlank { it.error }
                                } else null
                            )
                        }
                    }
                }
                launch {
                    AgentController.model.collect { model ->
                        update {
                            it.copy(
                                model = model,
                                statusLine = if (it.link == Link.READY) {
                                    model.ifBlank { "hermes" }
                                } else it.statusLine
                            )
                        }
                    }
                }
                launch {
                    AgentController.loading.collect { loading ->
                        update { it.copy(loading = loading) }
                    }
                }
                launch {
                    AgentController.activity.collect { act -> update { it.copy(activity = act) } }
                }
                launch {
                    AgentController.busySince.collect { since -> update { it.copy(busySince = since) } }
                }
                launch {
                    AgentController.busy.collect { busy ->
                        update { it.copy(busy = busy) }
                        if (busy) AgentService.start(this@MainActivity)
                        else AgentService.stop(this@MainActivity)
                    }
                }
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