package com.wanzul.hermesagent

import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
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

    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, e ->
            // A background failure must surface as a message, never as a process crash.
            _detail.value = "background failure: ${e.javaClass.simpleName}: ${e.message}"
            _link.value = Link.ERROR
        }
    )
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
    private val _activity = MutableStateFlow("")
    private val _busySince = MutableStateFlow(0L)
    val busy: StateFlow<Boolean> = _busy

    /** What the running turn is doing: thinking, tool · <name>, writing. */
    val activity: StateFlow<String> = _activity

    /** Start of the running turn, so the surface can count elapsed seconds. */
    val busySince: StateFlow<Long> = _busySince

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

    private val _loading = MutableStateFlow(false)
    val loading: StateFlow<Boolean> = _loading

    private val historyCache = HashMap<String, List<UiMsg>>()

    /** A turn that never starts, or goes silent, is killed and retried instead of hanging. */
    private val firstLineTimeoutMs = 45_000L
    private val silenceTimeoutMs = 180_000L

    @Volatile
    private var lastLineAt = 0L

    @Volatile
    private var firstLineSeen = false

    @Volatile
    private var lastTurnModel: String? = null

    private data class PendingTurn(
        val profile: String?,
        val session: String?,
        val text: String,
        val image: String?,
        val key: Long
    )

    private val queue = ArrayDeque<PendingTurn>()

    @Volatile
    private var networkUp = true

    /** Registers a network callback so a failed send is retried when data returns. */
    fun init(ctx: Context) {
        restoreOutbox()
        runCatching {
            val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    networkUp = true
                    retryPendingIfIdle()
                }

                override fun onLost(network: Network) {
                    networkUp = false
                }
            })
        }
    }

    fun retryPending() = retryPendingIfIdle()

    private fun retryPendingIfIdle() {
        if (synchronized(lock) { queue.isEmpty() }) return
        if (_busy.value) return
        if (_link.value != Link.READY) {
            connect { ok, _ -> if (ok) scope.launch { pump() } }
            return
        }
        scope.launch { pump() }
    }

    /** Sends queued turns one at a time; stops at the first failure so the order holds. */
    private suspend fun pump() {
        while (true) {
            val job = synchronized(lock) { queue.firstOrNull() } ?: return
            if (_busy.value) return
            val ok = deliver(job)
            if (ok) saveOutbox()
            synchronized(lock) { if (ok) queue.remove(job) else return }
        }
    }
    private var deltaBuffer = StringBuilder()
    private var flushJob: Job? = null
    private var retryAttempt = 0
    private var nextKey = 1L
    private var assistantKey: Long? = null
    private val runningTools = LinkedHashMap<String, Long>()
    /** Start time per running tool, so a finished row can show how long it took. */
    private val toolStarted = LinkedHashMap<String, Long>()
    private val stderrTail = ArrayDeque<String>()

    // ---------------------------------------------------------------- connect

    fun connect(onResult: ((Boolean, String) -> Unit)? = null) {
        // Reading the saved profile touches the keystore; a failure there must be a message,
        // not an exception on the thread that tapped the button.
        val cfg = runCatching { Prefs.config }.getOrElse {
            _link.value = Link.ERROR
            _detail.value = "could not read the saved profile: ${it.javaClass.simpleName}: ${it.message}"
            onResult?.invoke(false, _detail.value)
            return
        }
        if (cfg.host.isBlank()) {
            _link.value = Link.ERROR
            _detail.value = "No profile configured"
            onResult?.invoke(false, "No profile configured")
            return
        }
        _link.value = Link.CONNECTING
        _detail.value = "ssh ${cfg.user}@${cfg.host}:${cfg.port}…"
        scope.launch {
            val outcome = try {
                SshClient.connect(cfg)
            } catch (t: Throwable) {
                SshClient.Outcome(false, "connect failed: ${t.javaClass.simpleName}: ${t.message}")
            }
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
        scope.launch {
            runCatching { fetchSessions() }.onSuccess { _sessions.value = it }
        }
    }

    /**
     * Reads the profile's own state.db. The CLI table hides rows the webapp still
     * shows — a bot's own "Bot Chat" session is hidden=1 — so the sidebar would
     * claim "no sessions" for a bot that clearly has one. Falls back to the CLI
     * table when sqlite3 is unavailable.
     */
    private fun fetchSessions(): List<SessionInfo> {
        val cfg = Prefs.config
        val home = "\"${'$'}{HERMES_HOME:-${'$'}HOME/.hermes}\""
        val db = if (activeProfile == null) "$home/state.db" else "$home/profiles/${activeProfile}/state.db"
        val sql = "select id, coalesce(title,'') as title, coalesce(last_activity_description,'') as descr, " +
            "last_activity_at, hidden from sessions where coalesce(archived,0)=0 " +
            "order by last_activity_at desc limit 40;"
        val (code, out, _) = SshClient.capture("sqlite3 -readonly -json $db ${SshClient.q(sql)}")
        if (code == 0 && out.trimStart().startsWith("[")) {
            val rows = runCatching { org.json.JSONArray(out) }.getOrNull()
            if (rows != null) {
                val mapped = ArrayList<SessionInfo>()
                for (i in 0 until rows.length()) {
                    val o = rows.optJSONObject(i) ?: continue
                    val id = o.optString("id")
                    if (id.isBlank()) continue
                    val title = o.optString("title").ifBlank { id }
                    val ago = ago(o.optDouble("last_activity_at", 0.0))
                    val hidden = o.optInt("hidden", 0) == 1
                    mapped.add(
                        SessionInfo(
                            id = id,
                            title = title,
                            subtitle = listOf(if (hidden) "bot chat" else "", ago)
                                .filter { it.isNotBlank() }.joinToString(" · ").ifBlank { "session" },
                            lastActive = o.optDouble("last_activity_at", 0.0),
                            group = activeProfile ?: "sessions",
                            preview = o.optString("descr")
                        )
                    )
                }
                return mapped
            }
        }
        val (code2, out2, err2) = SshClient.capture(cmd(cfg, "sessions list --all --limit 40"))
        if (code2 != 0) throw IllegalStateException(err2.take(300).ifBlank { "exit $code2" })
        return parseSessionList(out2)
    }

    private fun ago(epoch: Double): String {
        if (epoch <= 0) return ""
        val diff = (System.currentTimeMillis() / 1000 - epoch).toLong()
        return when {
            diff < 90 -> "just now"
            diff < 3_600 -> "${diff / 60}m ago"
            diff < 86_400 -> "${diff / 3_600}h ago"
            diff < 604_800 -> "${diff / 86_400}d ago"
            else -> java.text.SimpleDateFormat("dd MMM", java.util.Locale.getDefault())
                .format(java.util.Date((epoch * 1000).toLong()))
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
        scope.launch {
            val rows = runCatching { fetchSessions() }.getOrDefault(emptyList())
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
        resetStream()
        synchronized(lock) {
            runningTools.clear()
            _messages.value = emptyList()
        }
    }

    private fun parseSessionList(text: String): List<SessionInfo> =
        SessionTable.parse(text, activeProfile ?: "sessions")

    private fun resumeLast() {
        val last = Prefs.lastSessionId ?: return
        openSession(last, quiet = true)
    }

    fun newSession() {
        sessionId = null
        Prefs.lastSessionId = null
        resetStream()
        synchronized(lock) {
            runningTools.clear()
            _messages.value = emptyList()
        }
    }

    fun openSession(id: String, quiet: Boolean = false) {
        sessionId = id
        Prefs.lastSessionId = id
        Prefs.setLastSessionFor(activeProfile, id)
        val key = cacheKey(id)
        val cached = historyCache[key]
        if (cached != null) {
            synchronized(lock) {
                nextKey = 1L
                assistantKey = null
                runningTools.clear()
                _messages.value = cached.map { it.copy(key = nextKey++) }
            }
            if (quiet) return
        } else if (!quiet || _messages.value.isEmpty()) {
            _loading.value = true
        }

        scope.launch {
            val rows = runCatching { readHistory(id) }.getOrDefault(emptyList())
            if (rows.isNotEmpty()) {
                historyCache[key] = rows
                val seenKey = "seen_$key"
                val seen = SecretStore.get(seenKey)?.toIntOrNull() ?: rows.size
                SecretStore.put(seenKey, rows.size.toString())
                synchronized(lock) {
                    nextKey = 1L
                    assistantKey = null
                    runningTools.clear()
                    val mapped = ArrayList<UiMsg>()
                    rows.forEachIndexed { index, row ->
                        if (index == seen && seen < rows.size) {
                            mapped.add(UiMsg(nextKey++, MsgKind.RULE, text = "new messages"))
                        }
                        mapped.add(row.copy(key = nextKey++))
                    }
                    _messages.value = mapped
                }
            } else if (cached == null && !quiet) {
                note("Could not load this transcript.")
            }
            appendQueuedForCurrentSession()
            _loading.value = false
        }
    }

    private fun appendQueuedForCurrentSession() {
        val sid = sessionId ?: return
        synchronized(lock) {
            val queued = queue.filter { it.session == sid }
            if (queued.isEmpty()) return
            val list = _messages.value.toMutableList()
            for (job in queued) {
                list.add(UiMsg(job.key, MsgKind.USER, text = job.text, state = 2))
            }
            _messages.value = list
        }
    }

    private fun cacheKey(sessionId: String) = "${activeProfile ?: "default"}|$sessionId"

    /** How many stored messages the session has right now — the "did the turn land?" probe. */
    private fun messageCount(sessionId: String?): Int {
        if (sessionId.isNullOrBlank()) return 0
        val home = "\"${'$'}{HERMES_HOME:-${'$'}HOME/.hermes}\""
        val db = if (activeProfile == null) "$home/state.db" else "$home/profiles/${activeProfile}/state.db"
        val sql = "select count(*) from messages where session_id=${SshClient.q(sessionId)};"
        val (code, out, _) = SshClient.capture("sqlite3 -readonly $db ${SshClient.q(sql)}")
        return if (code == 0) out.trim().toIntOrNull() ?: 0 else 0
    }

    /**
     * Reads the transcript straight out of the profile's state.db. `sessions export`
     * takes 7.3 s and moves ~860 KB for a 150-message session (it builds the whole
     * session object in Python first); the same 60 rows come back from SQLite in
     * 0.01 s. Export stays as the fallback when sqlite3 is not installed.
     */
    private fun readHistory(sessionId: String): List<UiMsg> {
        val home = "\"${'$'}{HERMES_HOME:-${'$'}HOME/.hermes}\""
        val db = if (activeProfile == null) "$home/state.db" else "$home/profiles/${activeProfile}/state.db"
        val sql = "select role, coalesce(content,'') as content, coalesce(tool_name,'') as tool_name " +
            "from messages where session_id=${SshClient.q(sessionId)} and coalesce(active,1)=1 " +
            "and role in ('user','assistant','tool') " +
            "and (length(trim(coalesce(content,'')))>0 or length(coalesce(tool_name,''))>0) " +
            "order by id desc limit 80;"
        val (code, out, _) = SshClient.capture("sqlite3 -readonly -json $db ${SshClient.q(sql)}")
        if (code != 0 || !out.trimStart().startsWith("[")) {
            return parseHistory(exportTranscript(sessionId))
        }
        val arr = runCatching { org.json.JSONArray(out) }.getOrNull() ?: return emptyList()
        val rows = ArrayList<UiMsg>()
        for (i in arr.length() - 1 downTo 0) {
            val o = arr.optJSONObject(i) ?: continue
            val role = o.optString("role")
            val content = o.optString("content")
            when (role) {
                "user" -> if (content.isNotBlank()) rows.add(UiMsg(0, MsgKind.USER, text = content))
                "assistant" -> if (content.isNotBlank()) rows.add(UiMsg(0, MsgKind.AGENT, text = content))
                "tool" -> rows.add(
                    UiMsg(
                        0, MsgKind.TOOL,
                        tool = o.optString("tool_name").ifBlank { "tool" },
                        preview = content.replace("\n", " ").take(160),
                        state = 1
                    )
                )
            }
        }
        return rows
    }

    private fun exportTranscript(sessionId: String): String {
        val (code, out, err) = SshClient.capture(
            cmd(Prefs.config, "sessions export --session-id ${SshClient.q(sessionId)} --format jsonl -")
        )
        if (code != 0) throw IllegalStateException(err.take(300).ifBlank { "exit $code" })
        return out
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
        val body = text.trim()
        if (body.isEmpty() || _busy.value) return

        val key: Long
        synchronized(lock) {
            key = nextKey++
            val list = _messages.value.toMutableList()
            list.add(UiMsg(key, MsgKind.USER, text = body, state = 1))
            _messages.value = list
            assistantKey = null
            runningTools.clear()
            stderrTail.clear()
        }
        synchronized(lock) {
            queue.add(PendingTurn(activeProfile, sessionId, body, imagePath, key))
        }
        saveOutbox()
        scope.launch { pump() }
    }

    fun retry(key: Long) {
        if (_busy.value) return
        val queued = synchronized(lock) { queue.any { it.key == key } }
        if (!queued) return
        scope.launch { pump() }
    }

    /**
     * One attempt at the queued turn. A send that dies offline leaves the message in
     * the thread marked as unsent and keeps the job queued; the network callback (or a
     * tap on the bubble) calls back in here.
     */
    /** Kills the exec channel when a turn never starts or stops producing lines. */
    private fun launchWatchdog() = scope.launch {
        while (true) {
            kotlinx.coroutines.delay(2_000)
            val age = System.currentTimeMillis() - lastLineAt
            val limit = if (firstLineSeen) silenceTimeoutMs else firstLineTimeoutMs
            if (age > limit) {
                SshClient.cancelActive()
                note("no output for ${age / 1000}s — cancelled, will retry")
                return@launch
            }
        }
    }

    private suspend fun deliver(job: PendingTurn): Boolean {
        if (_busy.value) return false
        val cfg = Prefs.config
        _busy.value = true
        if (job.session != null) sessionId = job.session

        var args = "chat --format stream-json --oneshot --query-file -"
        sessionId?.let { args += " --resume ${SshClient.q(it)}" }
        if (cfg.workdir.isNotBlank()) args += " --in ${SshClient.q(cfg.workdir)}"
        val command = cmd(cfg, args)
        val prompt = if (job.image.isNullOrBlank()) job.text
        else "[attached image: ${job.image} — inspect it with vision_analyze]\n\n${job.text}"

        var sent = false
        try {
            if (!SshClient.isConnected()) {
                val outcome = SshClient.connect(cfg)
                if (!outcome.ok) throw IllegalStateException(outcome.message)
                _link.value = Link.READY
            }
            mark(job.key, 1)
            _busySince.value = System.currentTimeMillis()
            _activity.value = "thinking"
            val before = messageCount(sessionId)
            lastLineAt = System.currentTimeMillis()
            firstLineSeen = false
            val watchdog = launchWatchdog()
            val exit = try {
                SshClient.exec(
                    command,
                    stdin = prompt,
                    onOut = { line ->
                        lastLineAt = System.currentTimeMillis()
                        firstLineSeen = true
                        if (line.isNotBlank()) handleLine(line)
                    },
                    onErr = { line ->
                        lastLineAt = System.currentTimeMillis()
                        synchronized(lock) {
                            stderrTail.addLast(line)
                            while (stderrTail.size > 8) stderrTail.removeFirst()
                        }
                    }
                )
            } finally {
                watchdog.cancel()
            }
            sent = exit == 0 || exit == -1
            if (!sent && messageCount(sessionId) > before) {
                // The turn reached the server even though this call reported failure: retrying
                // would duplicate it, so treat it as delivered and re-read the transcript.
                sent = true
                note("turn was accepted by the server — resynced instead of resending")
            } else if (!sent && System.currentTimeMillis() - lastLineAt > silenceTimeoutMs) {
                note("stream went silent — turn re-queued")
            }
            if (exit != 0 && exit != -1) {
                val tail = synchronized(lock) { stderrTail.toList() }
                    .filter { !it.startsWith("Session:") && !it.startsWith("session_id:") }
                    .takeLast(2).joinToString("\n")
                note("hermes exited $exit" + if (tail.isBlank()) "" else "\n$tail")
            }
        } catch (e: Exception) {
            // Keep it queued: the message stays visible as unsent.
            sent = false
            note(if (networkUp) "send failed: ${e.message}" else "offline — queued, will send when the network is back")
        } finally {
            synchronized(lock) {
                assistantKey?.let { k -> update(k) { it.copy(streaming = false) } }
                assistantKey = null
                runningTools.clear()
            }
            _busy.value = false
            _activity.value = ""
            _busySince.value = 0L
            if (sent) {
                retryAttempt = 0
                mark(job.key, 0)
                sessionId?.let { historyCache.remove(cacheKey(it)) }
                loadSessions()
            } else {
                mark(job.key, 2)
                if (networkUp) scheduleRetry()
            }
        }
        return sent
    }

    /**
     * opencode-android's `RetryPolicy.send`: unbounded attempts, exponential ceiling, jitter, and
     * no attempt spent while the phone is offline. Here that is 1s → 2s → 4s → 8s → 15s, ±20%.
     */
    private fun scheduleRetry() {
        if (synchronized(lock) { queue.isEmpty() }) return
        retryAttempt++
        val capped = minOf(1_000L shl minOf(retryAttempt - 1, 4), 15_000L)
        val jitter = (capped * 0.2 * (Math.random() - 0.5)).toLong()
        scope.launch {
            delay(capped + jitter)
            if (networkUp && !_busy.value) pump()
        }
    }

    /** The outbox survives a restart: an unsent turn is never silently dropped. */
    private fun saveOutbox() {
        val arr = org.json.JSONArray()
        synchronized(lock) {
            for (job in queue) {
                arr.put(
                    org.json.JSONObject()
                        .put("p", job.profile ?: "")
                        .put("s", job.session ?: "")
                        .put("t", job.text)
                        .put("i", job.image ?: "")
                )
            }
        }
        SecretStore.put("outbox", arr.toString())
    }

    private fun restoreOutbox() {
        val raw = SecretStore.get("outbox") ?: return
        val arr = runCatching { org.json.JSONArray(raw) }.getOrNull() ?: return
        synchronized(lock) {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val text = o.optString("t")
                if (text.isBlank()) continue
                queue.add(
                    PendingTurn(
                        profile = o.optString("p").ifBlank { null },
                        session = o.optString("s").ifBlank { null },
                        text = text,
                        image = o.optString("i").ifBlank { null },
                        key = nextKey++
                    )
                )
            }
        }
    }

    private fun mark(key: Long, state: Int) {
        synchronized(lock) {
            update(key) { it.copy(state = state) }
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
                obj.optString("model").takeIf { it.isNotBlank() }?.let {
                    _model.value = it
                    maybeModelRule(it)
                }
                obj.optString("session_id").takeIf { it.isNotBlank() }?.let { adoptSession(it) }
            }
            "text" -> {
                if (_activity.value != "writing") _activity.value = "writing"
                appendDelta(obj.optString("text"))
            }
            "tool_use" -> addTool(obj)
            "tool_result" -> finishTool(obj)
            "result" -> {
                flushDeltas()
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

    /** A visible rule when the turn runs on a different model than the previous one. */
    private fun maybeModelRule(model: String) {
        if (model.isBlank()) return
        if (lastTurnModel == model) return
        val first = lastTurnModel == null
        lastTurnModel = model
        if (first) return
        synchronized(lock) {
            val list = _messages.value.toMutableList()
            list.add(UiMsg(nextKey++, MsgKind.RULE, text = "model · $model"))
            _messages.value = list
        }
    }

    private fun adoptSession(id: String) {
        sessionId = id
        Prefs.lastSessionId = id
    }

    /**
     * Streaming deltas are coalesced and flushed 75 ms after the first one, the same shape as
     * opencode-android's EventBatcher. Appending every CLI line straight into the list made the
     * thread re-bind dozens of times a turn for no visible gain.
     */
    private fun appendDelta(delta: String) {
        if (delta.isEmpty()) return
        synchronized(lock) {
            if (assistantKey == null) {
                val newKey = nextKey++
                assistantKey = newKey
                val list = _messages.value.toMutableList()
                list.add(UiMsg(newKey, MsgKind.AGENT, text = "", streaming = true))
                _messages.value = list
            }
            deltaBuffer.append(delta)
            if (flushJob?.isActive != true) {
                flushJob = scope.launch {
                    delay(75)
                    flushDeltas()
                }
            }
        }
    }

    private fun flushDeltas() {
        synchronized(lock) {
            val key = assistantKey ?: return
            if (deltaBuffer.isEmpty()) return
            val text = deltaBuffer.toString()
            deltaBuffer.setLength(0)
            update(key) { it.copy(text = it.text + text, streaming = true) }
        }
    }

    private fun resetStream() {
        synchronized(lock) {
            flushJob?.cancel()
            flushJob = null
            deltaBuffer.setLength(0)
            assistantKey = null
        }
    }

    private fun addTool(payload: JSONObject) {
        val name = payload.optString("name").ifBlank { "tool" }
        val preview = payload.opt("input")?.toString()?.take(140).orEmpty()
        synchronized(lock) {
            val key = nextKey++
            runningTools[name] = key
            toolStarted[name] = System.currentTimeMillis()
            _activity.value = "tool · $name"
            val list = _messages.value.toMutableList()
            list.add(UiMsg(key, MsgKind.TOOL, tool = name, preview = preview, state = 0))
            _messages.value = list
        }
    }

    private fun finishTool(payload: JSONObject) {
        val name = payload.optString("name")
        val failed = payload.optBoolean("is_error", false)
        val output = payload.optString("output").replace("\n", " ").take(160)
        val took = synchronized(lock) {
            toolStarted.remove(name)?.let { System.currentTimeMillis() - it }
        }
        synchronized(lock) {
            val key = runningTools.remove(name)
                ?: _messages.value.lastOrNull { it.kind == MsgKind.TOOL && it.state == 0 }?.key
                ?: return
            update(key) {
                it.copy(
                    state = if (failed) 2 else 1,
                    preview = output.ifBlank { it.preview },
                    tool = name,
                    text = took?.let { ms -> "%.1fs".format(ms / 1000.0) }.orEmpty()
                )
            }
            _activity.value = "thinking"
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