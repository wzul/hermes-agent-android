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
 * Holds the conversation state and the single live SSH-backed API client.
 * Lives at application scope so a rotation (or a trip to the background) never
 * kills a running turn.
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

    @Volatile
    var api: AgentApi? = null
        private set

    @Volatile
    var sessionId: String? = null
        private set

    private var nextKey = 1L
    private var assistantKey: Long? = null
    private val runningTools = LinkedHashMap<String, Long>()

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
            val outcome = SshTunnel.connect(cfg)
            if (!outcome.ok) {
                _link.value = Link.ERROR
                _detail.value = outcome.message
                onResult?.invoke(false, outcome.message)
                return@launch
            }
            val client = AgentApi("http://127.0.0.1:${SshTunnel.localPort}", cfg.apiKey)
            try {
                client.health()
                val models = runCatching { client.models() }.getOrDefault(emptyList())
                api = client
                _model.value = models.firstOrNull() ?: "hermes-agent"
                _link.value = Link.READY
                _detail.value = buildString {
                    append("${cfg.user}@${cfg.host}:${cfg.port}\n")
                    append("tunnel 127.0.0.1:${SshTunnel.localPort} → :${cfg.apiPort}\n")
                    append("host key ${SshTunnel.fingerprint.ifBlank { "unknown" }}")
                    if (SshTunnel.justPinned) append("\n(pinned on this connect — verify it)")
                }
                onResult?.invoke(true, "Connected")
                loadSessions()
                resumeLast()
            } catch (e: Exception) {
                SshTunnel.disconnect()
                api = null
                _link.value = Link.ERROR
                val msg = "SSH works, API did not answer: ${e.message}\n" +
                    "Is platforms.api_server enabled on the host and bound to 127.0.0.1:${cfg.apiPort}?"
                _detail.value = msg
                onResult?.invoke(false, msg)
            }
        }
    }

    fun disconnect() {
        api = null
        SshTunnel.disconnect()
        _link.value = Link.DISCONNECTED
        _detail.value = "disconnected"
    }

    // ---------------------------------------------------------------- sessions

    fun loadSessions() {
        val client = api ?: return
        scope.launch {
            runCatching { client.sessions() }
                .onSuccess { _sessions.value = it }
        }
    }

    private fun resumeLast() {
        val last = Prefs.lastSessionId ?: return
        val client = api ?: return
        scope.launch {
            runCatching { client.history(last) }
                .onSuccess { rows ->
                    synchronized(lock) {
                        sessionId = last
                        nextKey = 1L
                        val mapped = rows.map { it.copy(key = nextKey++) }
                        _messages.value = mapped
                    }
                }
        }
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

    fun openSession(id: String) {
        val client = api ?: return
        sessionId = id
        Prefs.lastSessionId = id
        scope.launch {
            runCatching { client.history(id) }
                .onSuccess { rows ->
                    synchronized(lock) {
                        nextKey = 1L
                        assistantKey = null
                        runningTools.clear()
                        _messages.value = rows.map { it.copy(key = nextKey++) }
                    }
                }
                .onFailure { note("Could not load history: ${it.message}") }
        }
    }

    // ------------------------------------------------------------------- turns

    fun send(text: String) {
        val client = api ?: run {
            note("Not connected.")
            return
        }
        val body = text.trim()
        if (body.isEmpty() || _busy.value) return

        synchronized(lock) {
            val list = _messages.value.toMutableList()
            list.add(UiMsg(nextKey++, MsgKind.USER, text = body))
            _messages.value = list
            assistantKey = null
        }
        _busy.value = true

        scope.launch {
            try {
                val sid = sessionId ?: client.createSession().let {
                    sessionId = it.id
                    Prefs.lastSessionId = it.id
                    loadSessions()
                    it.id
                }
                client.streamChat(sid, body) { event, payload -> handle(event, payload) }
            } catch (e: Exception) {
                val interrupted = e is java.io.IOException && e.message?.contains("Canceled", true) == true
                if (!interrupted) note("error: ${e.message}")
            } finally {
                synchronized(lock) {
                    assistantKey?.let { k -> update(k) { it.copy(streaming = false) } }
                    assistantKey = null
                    runningTools.clear()
                }
                _busy.value = false
                loadSessions()
            }
        }
    }

    fun stop() {
        api?.cancelStream()
    }

    fun approve(msg: UiMsg, choice: String) {
        val client = api ?: return
        scope.launch {
            runCatching { client.approve(msg.runId, choice, msg.requestId) }
                .onFailure { note("Approval failed: ${it.message}") }
            synchronized(lock) {
                _messages.value = _messages.value.map {
                    if (it.key == msg.key) it.copy(state = 1, choices = emptyList()) else it
                }
            }
        }
    }

    // ------------------------------------------------------------- event intake

    private fun handle(event: String, payload: JSONObject) {
        when (event) {
            "run.started" -> {
                payload.optJSONObject("runtime")?.optString("model")
                    ?.takeIf { it.isNotBlank() }?.let { _model.value = it }
            }
            "assistant.delta" -> appendDelta(payload.optString("delta"))
            "assistant.commentary" -> payload.optString("text").takeIf { it.isNotBlank() }?.let { note(it) }
            "tool.started" -> addTool(payload)
            "tool.completed", "tool.failed", "tool.error" -> finishTool(payload, event != "tool.completed")
            "approval.request" -> addApproval(payload)
            "assistant.completed" -> {
                val content = payload.optString("content")
                synchronized(lock) {
                    val key = assistantKey
                    assistantKey = null
                    if (key != null) update(key) { it.copy(text = content, streaming = false) }
                    else if (content.isNotBlank()) {
                        val list = _messages.value.toMutableList()
                        list.add(UiMsg(nextKey++, MsgKind.AGENT, text = content))
                        _messages.value = list
                    }
                }
            }
            "error" -> note("error: " + payload.optString("message").take(600))
            "done" -> Unit
            else -> if (event.startsWith("run.") && event != "run.started") {
                val reason = payload.optString("message").ifBlank { event.removePrefix("run.") }
                if (event == "run.failed") note("run failed: $reason")
                if (event == "run.cancelled") note("run cancelled")
            }
        }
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
        val name = payload.optString("tool_name").ifBlank { "tool" }
        val preview = payload.optString("preview").ifBlank {
            payload.opt("args")?.toString()?.take(120).orEmpty()
        }
        synchronized(lock) {
            val key = nextKey++
            runningTools[name] = key
            val list = _messages.value.toMutableList()
            list.add(UiMsg(key, MsgKind.TOOL, tool = name, preview = preview, state = 0))
            _messages.value = list
        }
    }

    private fun finishTool(payload: JSONObject, failed: Boolean) {
        val name = payload.optString("tool_name")
        synchronized(lock) {
            val key = runningTools.remove(name)
                ?: _messages.value.lastOrNull { it.kind == MsgKind.TOOL && it.state == 0 }?.key
                ?: return
            val preview = payload.optString("preview")
            update(key) {
                it.copy(state = if (failed) 2 else 1, preview = preview.ifBlank { it.preview })
            }
        }
    }

    private fun addApproval(payload: JSONObject) {
        val runId = payload.optString("run_id")
        val requestId = payload.optString("request_id")
        val cmd = payload.optString("command").ifBlank {
            payload.optString("description").ifBlank { "The agent needs approval to continue." }
        }
        val choices = payload.optJSONArray("choices")?.let { arr: JSONArray ->
            (0 until arr.length()).map { arr.optString(it) }.filter { it.isNotBlank() }
        } ?: listOf("once", "deny")
        synchronized(lock) {
            val list = _messages.value.toMutableList()
            list.add(
                UiMsg(
                    nextKey++, MsgKind.APPROVAL,
                    text = cmd, runId = runId, requestId = requestId, choices = choices
                )
            )
            _messages.value = list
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

    suspend fun probe(cfg: ConnConfig): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val outcome = SshTunnel.connect(cfg)
        if (!outcome.ok) return@withContext false to outcome.message
        try {
            val client = AgentApi("http://127.0.0.1:${SshTunnel.localPort}", cfg.apiKey)
            val health = client.health()
            val models = runCatching { client.models() }.getOrDefault(emptyList())
            val fp = SshTunnel.fingerprint
            true to buildString {
                append("SSH OK\n")
                append("host key $fp\n")
                append("health ${health.optString("status", "ok")}\n")
                append("models ${models.joinToString(", ").ifBlank { "(none listed)" }}")
            }
        } catch (e: Exception) {
            false to "SSH OK, API failed: ${e.message}"
        } finally {
            SshTunnel.disconnect()
        }
    }
}
