package com.wanzul.hermesagent

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Conversation state plus the SSH transport.
 *
 * Every turn is one remote command: `hermes chat --format stream-json --oneshot
 * --query-file -`, whose stdout is newline-delimited JSON events. Sessions,
 * history and the binary path all come from the CLI too — nothing on the host
 * has to be configured or exposed for the app to work.
 */
object AgentController {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()

    private val _messages = MutableStateFlow<List<UiMsg>>(emptyList())
    val messages: StateFlow<List<UiMsg>> = _messages

    private val _sessions = MutableStateFlow<List<SessionInfo>>(emptyList())
    val sessions: StateFlow<List<SessionInfo>> = _sessions

    private val _link = MutableStateFlow(Link.DISCONNECTED)
    val link: StateFlow<Link> = _link

    private val _detail = MutableStateFlow("")
    val detail: StateFlow<String> = _detail

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy

    private val _model = MutableStateFlow("")
    val model: StateFlow<String> = _model

    private val _profiles = MutableStateFlow<List<ProfileInfo>>(emptyList())
    val profiles: StateFlow<List<ProfileInfo>> = _profiles

    /** Non-null when the next turns run as `hermes -p <profile>` — a "bot". */
    @Volatile
    var activeProfile: String? = null
        private set

    @Volatile
    var sessionId: String? = null
        private set

    private var nextKey = 1L
    private var assistantKey: Long? = null
    private val runningTools = LinkedHashMap<String, Long>()
    private val stderrTail = ArrayDeque<String>()

    // ---------------------------------------------------------------- connect

    fun connect(onResult: ((Boolean, String) -> Unit)? = null) {
        val cfg = Prefs.config
        if (cfg.host.isBlank()) {
            _link.value = Link.ERROR
            _detail.value = "No profile configured"
            onResult?.invoke(false, "No profile configured")
            return
        }
        _link.value = Link.CONNECTING
        _detail.value = "ssh ${cfg.user}@${cfg.host}:${cfg.port}…"
        scope.launch {
            val outcome = SshClient.connect(cfg)
            if (!outcome.ok) {
                _link.value = Link.ERROR
                _detail.value = outcome.message
                onResult?.invoke(false, outcome.message)
                return@launch
            }
            try {
                val bin = resolveBinary(cfg)
                if (bin.isBlank()) {
                    _link.value = Link.ERROR
                    _detail.value = "SSH works, but no 'hermes' on PATH for ${cfg.user}@${cfg.host}.\n" +
                        "Install Hermes on that account, or set the binary path in Settings."
                    onResult?.invoke(false, _detail.value)
                    return@launch
                }
                if (bin != cfg.hermesBin) Prefs.config = cfg.copy(hermesBin = bin)
                val (code, out, _) = SshClient.capture("${SshClient.q(bin)} --version")
                _model.value = out.trim().lines().lastOrNull { it.isNotBlank() }?.take(60)
                    ?: if (code == 0) "hermes" else ""
                _link.value = Link.READY
                _detail.value = buildString {
                    append("${cfg.user}@${cfg.host}:${cfg.port}\n")
                    append("bin $bin\n")
                    append("host key ${SshClient.fingerprint.ifBlank { "unknown" }}")
                    if (SshClient.justPinned) append("\n(pinned on this connect — verify it)")
                }
                onResult?.invoke(true, "Connected")
                loadProfiles()
                loadSessions()
                resumeLast()
            } catch (e: Exception) {
                _link.value = Link.ERROR
                _detail.value = e.message ?: "connect failed"
                onResult?.invoke(false, _detail.value)
            }
        }
    }

    fun disconnect() {
        SshClient.disconnect()
        _link.value = Link.DISCONNECTED
        _detail.value = "disconnected"
    }

    private fun resolveBinary(cfg: ConnConfig): String {
        val hint = cfg.hermesBin.trim().ifBlank { "hermes" }
        // Absolute path already configured and present?
        if (hint.startsWith("/")) {
            val (code, _, _) = SshClient.capture("test -x ${SshClient.q(hint)}")
            if (code == 0) return hint
        }
        val (code, out, _) = SshClient.capture(
            "sh -lc 'command -v hermes 2>/dev/null || command -v hermes-agent 2>/dev/null'"
        )
        val found = out.trim().lines().firstOrNull { it.startsWith("/") }
        if (code == 0 && !found.isNullOrBlank()) return found
        // Last resort: the configured value, so the error message names it.
        return if (hint.startsWith("/")) hint else ""
    }

    private fun cmd(cfg: ConnConfig, sub: String): String {
        val bin = cfg.hermesBin.ifBlank { "hermes" }
        val profile = activeProfile?.let { " -p ${SshClient.q(it)}" } ?: ""
        return "${SshClient.q(bin)}$profile $sub"
    }

    // ---------------------------------------------------------------- sessions

    fun loadSessions() {
        val cfg = Prefs.config
        scope.launch {
            runCatching {
                val (code, out, err) = SshClient.capture(cmd(cfg, "sessions list --limit 40"))
                if (code != 0) throw IllegalStateException(err.take(300).ifBlank { "exit $code" })
                parseSessionList(out)
            }.onSuccess { _sessions.value = it }
        }
    }

    fun loadProfiles() {
        val cfg = Prefs.config
        scope.launch {
            runCatching {
                val (code, out, err) = SshClient.capture(cmd(cfg, "profile list"))
                if (code != 0) throw IllegalStateException(err.take(300).ifBlank { "exit $code" })
                parseProfiles(out)
            }.onSuccess { _profiles.value = it }
        }
    }

    private fun parseProfiles(text: String): List<ProfileInfo> {
        val out = ArrayList<ProfileInfo>()
        for (raw in text.lines()) {
            val line = raw.trimEnd()
            if (line.isBlank() || line.contains("Profile ") || line.startsWith("─")) continue
            val parts = line.trim().split(Regex("\\s{2,}")).filter { it.isNotBlank() }
            if (parts.size < 2) continue
            val name = parts[0].removePrefix("◆").trim()
            if (name.isBlank()) continue
            out.add(
                ProfileInfo(
                    name = name,
                    model = parts.getOrNull(1)?.trim().orEmpty(),
                    running = line.contains("running")
                )
            )
        }
        return out
    }

    fun openBot(profile: ProfileInfo) {
        activeProfile = profile.name
        clearConversation()
        val cfg = Prefs.config
        scope.launch {
            val rows = runCatching {
                val (code, out, _) = SshClient.capture(cmd(cfg, "sessions list --limit 40"))
                if (code != 0) emptyList() else parseSessionList(out)
            }.getOrDefault(emptyList())
            _sessions.value = rows
            val remembered = Prefs.lastSessionFor(activeProfile)
            val target = rows.firstOrNull { it.id == remembered }
                ?: rows.firstOrNull { it.title != "—" }
                ?: rows.firstOrNull()
            if (target != null) openSession(target.id, quiet = true) else note("No sessions for this bot yet.")
        }
    }

    fun useDefaultAgent() {
        activeProfile = null
        clearConversation()
        val remembered = Prefs.lastSessionFor(null)
        if (remembered != null) openSession(remembered, quiet = true) else loadSessions()
    }

    private fun clearConversation() {
        sessionId = null
        synchronized(lock) {
            assistantKey = null
            runningTools.clear()
            _messages.value = emptyList()
        }
    }

    /**
     * `hermes sessions list` prints a fixed-width table whose middle column is
     * "Workspace" for the default profile and "Preview" for named profiles, so the
     * column offsets are read from the header instead of assumed.
     */
    private fun parseSessionList(text: String): List<SessionInfo> {
        val lines = text.lines().filter { it.isNotBlank() }
        val header = lines.firstOrNull { it.trimStart().startsWith("Title") } ?: return emptyList()

        fun at(label: String): Int = header.indexOf(label).takeIf { it >= 0 } ?: -1
        val previewStart = listOf("Preview", "Workspace").map { at(it) }.maxOrNull()?.let {
            if (it >= 0) it else -1
        } ?: -1
        val lastActiveStart = at("Last Active")
        val idStart = header.lastIndexOf("ID").takeIf { it >= 0 } ?: -1
        val hasPreview = previewStart > 0

        val out = ArrayList<SessionInfo>()
        for (raw in lines) {
            val line = raw.trimEnd()
            if (line.startsWith("Title") || line.startsWith("─") || line.contains("more not shown")) continue
            val id: String
            val title: String
            val middle: String
            val whenText: String
            if (hasPreview && lastActiveStart > previewStart && idStart > lastActiveStart) {
                if (line.length <= idStart) continue
                id = line.substring(idStart).trim()
                title = line.substring(0, previewStart).trim()
                middle = line.substring(previewStart, lastActiveStart).trim()
                whenText = line.substring(lastActiveStart, idStart).trim()
            } else {
                val parts = line.trim().split(Regex("\\s{2,}")).filter { it.isNotBlank() }
                if (parts.size < 2) continue
                id = line.trim().split(Regex("\\s+")).last()
                title = parts[0]
                middle = parts.getOrNull(1).orEmpty()
                whenText = parts.getOrNull(2).orEmpty()
            }
            if (id.length < 6 || id.contains(" ")) continue
            if (id == "ID") continue
            out.add(
                SessionInfo(
                    id = id,
                    title = title.ifBlank { id },
                    subtitle = whenText.ifBlank { "session" },
                    lastActive = 0.0,
                    group = if (hasPreview) activeProfile ?: "sessions" else middle.ifBlank { "sessions" },
                    preview = if (hasPreview) middle else ""
                )
            )
        }
        return out
    }

    private fun resumeLast() {
        val last = Prefs.lastSessionId ?: return
        openSession(last, quiet = true)
    }

    fun newSession() {
        sessionId = null
        Prefs.lastSessionId = null
        synchronized(lock) {
            assistantKey = null
            runningTools.clear()
            _messages.value = emptyList()
        }
    }

    fun openSession(id: String, quiet: Boolean = false) {
        sessionId = id
        Prefs.lastSessionId = id
        Prefs.setLastSessionFor(activeProfile, id)
        val cfg = Prefs.config
        scope.launch {
            if (!quiet) note("loading history…")
            runCatching {
                val (code, out, err) = SshClient.capture(
                    cmd(cfg, "sessions export --session-id ${SshClient.q(id)} --format jsonl -")
                )
                if (code != 0) throw IllegalStateException(err.take(300).ifBlank { "exit $code" })
                parseHistory(out)
            }.onSuccess { rows ->
                synchronized(lock) {
                    nextKey = 1L
                    assistantKey = null
                    runningTools.clear()
                    _messages.value = rows.map { it.copy(key = nextKey++) }
                }
            }.onFailure { if (!quiet) note("Could not load history: ${it.message}") }
        }
    }

    private fun parseHistory(payload: String): List<UiMsg> {
        val line = payload.lineSequence().firstOrNull { it.trimStart().startsWith("{") } ?: return emptyList()
        if (line.length > 40_000_000) return emptyList()
        val root = runCatching { JSONObject(line) }.getOrNull() ?: return emptyList()
        val arr: JSONArray = root.optJSONArray("messages") ?: return emptyList()
        val rows = ArrayList<UiMsg>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val role = o.optString("role")
            val text = o.optString("content")
            if (text.isBlank()) continue
            when (role) {
                "user" -> rows.add(UiMsg(0, MsgKind.USER, text = text))
                "assistant" -> rows.add(UiMsg(0, MsgKind.AGENT, text = text))
            }
        }
        return rows.takeLast(60)
    }

    // ------------------------------------------------------------------- turns

    fun send(text: String, imagePath: String? = null) {
        if (_link.value != Link.READY) {
            note("Not connected.")
            return
        }
        val body = text.trim()
        if (body.isEmpty() || _busy.value) return
        val cfg = Prefs.config

        synchronized(lock) {
            val list = _messages.value.toMutableList()
            list.add(UiMsg(nextKey++, MsgKind.USER, text = body))
            _messages.value = list
            assistantKey = null
            runningTools.clear()
            stderrTail.clear()
        }
        _busy.value = true

        // NOTE: `--image` is refused by the headless CLI ("Unsupported gateway CLI
        // options: --image … use hermes --tui or the Desktop app"), so an attachment is
        // uploaded with SFTP and handed to the agent's own vision tool by path instead.
        var args = "chat --format stream-json --oneshot --query-file -"
        sessionId?.let { args += " --resume ${SshClient.q(it)}" }
        if (cfg.workdir.isNotBlank()) args += " --in ${SshClient.q(cfg.workdir)}"
        val command = cmd(cfg, args)

        scope.launch {
            var exit = -1
            try {
                val prompt = if (imagePath.isNullOrBlank()) body
                else "[attached image: $imagePath — inspect it with vision_analyze]\n\n$body"
                exit = SshClient.exec(
                    command,
                    stdin = prompt,
                    onOut = { line -> if (line.isNotBlank()) handleLine(line) },
                    onErr = { line ->
                        synchronized(lock) {
                            stderrTail.addLast(line)
                            while (stderrTail.size > 8) stderrTail.removeFirst()
                        }
                    }
                )
            } catch (e: Exception) {
                note("ssh error: ${e.message}")
            } finally {
                synchronized(lock) {
                    assistantKey?.let { k -> update(k) { it.copy(streaming = false) } }
                    assistantKey = null
                    runningTools.clear()
                }
                if (exit != 0 && exit != -1) {
                    val tail = synchronized(lock) { stderrTail.toList() }
                        .filter { !it.startsWith("Session:") && !it.startsWith("session_id:") }
                        .takeLast(3)
                        .joinToString("\n")
                    note("hermes exited $exit" + if (tail.isBlank()) "" else "\n$tail")
                }
                _busy.value = false
                loadSessions()
            }
        }
    }

    fun stop() {
        SshClient.cancelActive()
    }

    // ------------------------------------------------------------- event intake

    private fun handleLine(line: String) {
        val obj = runCatching { JSONObject(line) }.getOrNull() ?: return
        when (obj.optString("type")) {
            "system" -> {
                obj.optString("model").takeIf { it.isNotBlank() }?.let { _model.value = it }
                obj.optString("session_id").takeIf { it.isNotBlank() }?.let { adoptSession(it) }
            }
            "text" -> appendDelta(obj.optString("text"))
            "tool_use" -> addTool(obj)
            "tool_result" -> finishTool(obj)
            "result" -> {
                obj.optString("session_id").takeIf { it.isNotBlank() }?.let { adoptSession(it) }
                val finalText = obj.optString("text")
                synchronized(lock) {
                    val key = assistantKey
                    assistantKey = null
                    if (key != null) update(key) { it.copy(text = finalText, streaming = false) }
                    else if (finalText.isBlank()) {
                        update(0) { it }
                    } else {
                        val list = _messages.value.toMutableList()
                        list.add(UiMsg(nextKey++, MsgKind.AGENT, text = finalText))
                        _messages.value = list
                    }
                }
            }
        }
    }

    private fun adoptSession(id: String) {
        sessionId = id
        Prefs.lastSessionId = id
    }

    private fun appendDelta(delta: String) {
        if (delta.isEmpty()) return
        synchronized(lock) {
            val key = assistantKey
            if (key == null) {
                val newKey = nextKey++
                assistantKey = newKey
                val list = _messages.value.toMutableList()
                list.add(UiMsg(newKey, MsgKind.AGENT, text = delta, streaming = true))
                _messages.value = list
            } else {
                update(key) { it.copy(text = it.text + delta, streaming = true) }
            }
        }
    }

    private fun addTool(payload: JSONObject) {
        val name = payload.optString("name").ifBlank { "tool" }
        val preview = payload.opt("input")?.toString()?.take(140).orEmpty()
        synchronized(lock) {
            val key = nextKey++
            runningTools[name] = key
            val list = _messages.value.toMutableList()
            list.add(UiMsg(key, MsgKind.TOOL, tool = name, preview = preview, state = 0))
            _messages.value = list
        }
    }

    private fun finishTool(payload: JSONObject) {
        val name = payload.optString("name")
        val failed = payload.optBoolean("is_error", false)
        val output = payload.optString("output").replace("\n", " ").take(160)
        synchronized(lock) {
            val key = runningTools.remove(name)
                ?: _messages.value.lastOrNull { it.kind == MsgKind.TOOL && it.state == 0 }?.key
                ?: return
            update(key) {
                it.copy(state = if (failed) 2 else 1, preview = output.ifBlank { it.preview })
            }
        }
    }

    private fun note(text: String) {
        if (text.isBlank()) return
        synchronized(lock) {
            val list = _messages.value.toMutableList()
            list.add(UiMsg(nextKey++, MsgKind.NOTE, text = text))
            _messages.value = list
        }
    }

    private inline fun update(key: Long, crossinline f: (UiMsg) -> UiMsg) {
        _messages.value = _messages.value.map { if (it.key == key) f(it) else it }
    }

    fun uploadAttachment(bytes: ByteArray, name: String): String = SshClient.upload(bytes, name)

    fun pinSession(id: String, pinned: Boolean) {
        val cfg = Prefs.config
        scope.launch {
            val verb = if (pinned) "pin" else "unpin"
            runCatching { SshClient.capture(cmd(cfg, "sessions $verb ${SshClient.q(id)}")) }
                .onSuccess { loadSessions() }
        }
    }

    fun renameSession(id: String, title: String) {
        val cfg = Prefs.config
        scope.launch {
            runCatching {
                SshClient.capture(cmd(cfg, "sessions rename ${SshClient.q(id)} ${SshClient.q(title)}"))
            }.onSuccess { loadSessions() }
        }
    }

    fun deleteSession(id: String) {
        val cfg = Prefs.config
        scope.launch {
            runCatching { SshClient.capture(cmd(cfg, "sessions delete --yes ${SshClient.q(id)}")) }
                .onSuccess {
                    if (sessionId == id) newSession()
                    loadSessions()
                }
        }
    }

    /** Runs one CLI subcommand for a secondary pane; returns (ok, text). */
    suspend fun runPanel(sub: String): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        if (!SshClient.isConnected()) return@withContext false to "Not connected — open Settings and connect first."
        val (code, out, err) = SshClient.capture(cmd(Prefs.config, sub))
        val body = if (code == 0) out else err.ifBlank { out }
        (code == 0) to body.trim().ifBlank {
            if (code == 0) "(no output)" else "exit $code"
        }
    }

    // ------------------------------------------------------------------- probe

    suspend fun probe(cfg: ConnConfig): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val outcome = SshClient.connect(cfg)
        if (!outcome.ok) return@withContext false to outcome.message
        try {
            val bin = resolveBinary(cfg)
            if (bin.isBlank()) {
                return@withContext false to "SSH OK, but 'hermes' is not on PATH for this user."
            }
            val (vc, version, _) = SshClient.capture("${SshClient.q(bin)} --version")
            val (sc, listOut, listErr) =
                SshClient.capture("${SshClient.q(bin)} sessions list --limit 3")
            true to buildString {
                append("SSH OK\n")
                append("host key ${SshClient.fingerprint}\n")
                append("bin $bin\n")
                append("version ${version.trim().lines().lastOrNull() ?: "exit $vc"}\n")
                append(
                    if (sc == 0) "sessions: ${listOut.lines().count { it.isNotBlank() } - 2} visible"
                    else "sessions failed: ${listErr.take(120).ifBlank { "exit $sc" }}"
                )
            }
        } finally {
            SshClient.disconnect()
        }
    }
}